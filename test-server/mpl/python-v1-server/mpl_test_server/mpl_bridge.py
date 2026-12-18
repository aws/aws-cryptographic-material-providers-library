# Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
# SPDX-License-Identifier: Apache-2.0
"""Delegates each MPL TestServer operation to the Python MaterialProviders client
(``aws-cryptographic-material-providers``) built from this repository's source.

Each handler takes the decoded rpcv2Cbor request map, calls the client, and
returns the response member map. A malformed request or bad handle raises
``ServerError`` (serialized as ``GenericServerError``); a failure raised by the
MPL raises ``MplError`` (serialized as ``MPLClientError``); anything else the MPL
raises, such as an AttributeError, raises ``LibraryCrash``.

Keyrings and CMMs live in typed registries behind UUID handles. A handle is only
looked up in the registry of the kind the operation expects, so a wrong-kind
handle is simply unknown there.
"""

import threading
import time
import uuid

import boto3

from aws_cryptographic_material_providers.smithygenerated.aws_cryptography_keystore.client import (
    KeyStore,
)
from aws_cryptographic_material_providers.smithygenerated.aws_cryptography_keystore.config import (
    KeyStoreConfig,
)
from aws_cryptographic_material_providers.smithygenerated.aws_cryptography_keystore import (
    models as keystore_models,
)
from aws_cryptographic_material_providers.smithygenerated.aws_cryptography_materialproviders.client import (
    AwsCryptographicMaterialProviders,
)
from aws_cryptographic_material_providers.smithygenerated.aws_cryptography_materialproviders.config import (
    MaterialProvidersConfig,
)
from aws_cryptographic_material_providers.smithygenerated.aws_cryptography_materialproviders import (
    models,
)
from aws_cryptographic_material_providers.smithygenerated.aws_cryptography_materialproviders.errors import (
    AwsCryptographicMaterialProvidersException,
    EntryDoesNotExist,
)
from aws_cryptographic_material_providers.smithygenerated.aws_cryptography_materialproviders.references import (
    IBranchKeyIdSupplier,
    IKeyring,
)


class ServerError(Exception):
    """Framework-side failure: malformed request, unknown enum, bad handle."""


class MplError(Exception):
    """Failure raised by the Material Providers Library."""


class LibraryCrash(Exception):
    """The MPL raised something that is not one of its errors, such as a TypeError."""


# Errors from these packages are the MPL's own, or the AWS SDK's for a client it called.
_LIBRARY_PACKAGES = {
    "aws_cryptographic_material_providers",
    "aws_cryptography_primitives",
    "smithy_dafny_standard_library",
    "botocore",
    "boto3",
}


def _is_library_error(exc):
    """Whether the MPL raised `exc` on purpose: one of its errors, an AWS SDK error, or a
    ValueError from one of its input checks. Anything else is a crash.

    The generated client raises ``ServiceError(e) from e`` for any exception its Dafny
    code raises, so a library error caused by a crash in that code (an IndexError, say)
    is a crash."""
    if type(exc).__module__.split(".")[0] in _LIBRARY_PACKAGES:
        return not _crashed_in_dafny_code(exc.__cause__)
    if isinstance(exc, ValueError) and exc.__traceback__ is not None:
        frame = exc.__traceback__
        while frame.tb_next is not None:
            frame = frame.tb_next
        return frame.tb_frame.f_globals.get("__name__", "").split(".")[0] in _LIBRARY_PACKAGES
    return False


def _crashed_in_dafny_code(cause):
    """Whether `cause` is an error that is not the library's, raised in its Dafny-generated code.

    The client's input conversion raises an AttributeError for a missing required input;
    that is how it rejects the input, not a crash."""
    if cause is None or _is_library_error(cause):
        return False
    # The innermost frame can be in the Dafny runtime (_dafny), so look at every frame.
    frame = cause.__traceback__
    while frame is not None:
        if ".internaldafny." in frame.tb_frame.f_globals.get("__name__", ""):
            return True
        frame = frame.tb_next
    return False


_ESDK_POLICY_PREFIX = "ESDK_"

_CLIENT = AwsCryptographicMaterialProviders(MaterialProvidersConfig())

# The wire names ESDK suites by the MPL's constant name; the generated class
# maps each name to its two-byte hex id.
_SUITE_HEX_BY_NAME = {
    name: value
    for name, value in vars(models.ESDKAlgorithmSuiteId).items()
    if isinstance(value, str) and value in models.ESDKAlgorithmSuiteId.values
}
_SUITE_NAME_BY_HEX = {value: name for name, value in _SUITE_HEX_BY_NAME.items()}


def _call(function, *args):
    """Run an MPL call; what it raises is the MPL's rejection or a crash."""
    try:
        return function(*args)
    except (ServerError, MplError, LibraryCrash):
        raise
    except Exception as exc:  # noqa: BLE001
        if _is_library_error(exc):
            raise MplError(str(exc)) from exc
        raise LibraryCrash("%s: %s" % (type(exc).__name__, exc)) from exc


_SUITE_INFO = {
    name: _call(_CLIENT.get_algorithm_suite_info, bytes.fromhex(hex_id[2:]))
    for name, hex_id in _SUITE_HEX_BY_NAME.items()
}

_LOCK = threading.Lock()
_KEYRINGS = {}
_CMMS = {}
_KEY_STORES = {}
_CACHES = {}


# ---------------------------------------------------------------------------
# Request accessors
# ---------------------------------------------------------------------------


def _present(request, name):
    return isinstance(request, dict) and request.get(name) is not None


def _require(request, name, kind):
    if not _present(request, name) or not isinstance(request[name], kind):
        raise ServerError(f"missing or mistyped required member: {name}")
    return request[name]


def _string(request, name):
    return _require(request, name, str)


def _blob(request, name):
    return bytes(_require(request, name, (bytes, bytearray)))


def _optional_blob(request, name):
    return _blob(request, name) if _present(request, name) else None


def _string_map(request, name):
    if not _present(request, name):
        return {}
    value = _require(request, name, dict)
    if not all(isinstance(k, str) and isinstance(v, str) for k, v in value.items()):
        raise ServerError(f"map is not string-to-string: {name}")
    return dict(value)


def _string_list(request, name):
    if not _present(request, name):
        return []
    value = _require(request, name, list)
    if not all(isinstance(item, str) for item in value):
        raise ServerError(f"list is not a list of strings: {name}")
    return list(value)


def _optional_blob_list(request, name):
    if not _present(request, name):
        return None
    value = _require(request, name, list)
    if not all(isinstance(item, (bytes, bytearray)) for item in value):
        raise ServerError(f"list is not a list of blobs: {name}")
    return [bytes(item) for item in value]


# ---------------------------------------------------------------------------
# Enums
# ---------------------------------------------------------------------------


def _suite_id(name):
    hex_id = _SUITE_HEX_BY_NAME.get(name)
    if hex_id is None:
        raise ServerError(f"unknown algorithm suite: {name}")
    return models.AlgorithmSuiteIdESDK(hex_id)


def _suite_info(name):
    info = _SUITE_INFO.get(name)
    if info is None:
        raise ServerError(f"unknown algorithm suite: {name}")
    return info


def _suite_to_wire(suite_id):
    if not isinstance(suite_id, models.AlgorithmSuiteIdESDK):
        raise ServerError("the MPL returned a non-ESDK algorithm suite, which the model cannot carry")
    name = _SUITE_NAME_BY_HEX.get(suite_id.value)
    if name is None:
        raise ServerError(f"unrecognized ESDK algorithm suite {suite_id.value}")
    return name


def _commitment_policy(name):
    policy = name[len(_ESDK_POLICY_PREFIX):] if name.startswith(_ESDK_POLICY_PREFIX) else None
    if policy not in models.ESDKCommitmentPolicy.values:
        raise ServerError(f"unknown commitment policy: {name}")
    return models.CommitmentPolicyESDK(policy)


def _aes_wrapping_alg(name):
    if name not in models.AesWrappingAlg.values:
        raise ServerError(f"unknown AES wrapping algorithm: {name}")
    return name


# ---------------------------------------------------------------------------
# Registry
# ---------------------------------------------------------------------------


def _register(registry, resource):
    handle = str(uuid.uuid4())
    with _LOCK:
        registry[handle] = resource
    return handle


def _lookup(registry, request, member):
    handle = _string(request, member)
    if not handle:
        raise ServerError(f"{member} must be non-empty")
    with _LOCK:
        resource = registry.get(handle)
    if resource is None:
        raise ServerError(f"unknown {member}: {handle}")
    return resource


# ---------------------------------------------------------------------------
# Materials conversion
# ---------------------------------------------------------------------------


def _edks_from_wire(request, name):
    edks = []
    for edk in _require(request, name, list):
        if not isinstance(edk, dict):
            raise ServerError(f"list element is not a structure: {name}")
        edks.append(
            models.EncryptedDataKey(
                key_provider_id=_string(edk, "keyProviderId"),
                key_provider_info=_blob(edk, "keyProviderInfo"),
                ciphertext=_blob(edk, "ciphertext"),
            )
        )
    return edks


def _edks_to_wire(edks):
    return [
        {
            "keyProviderId": edk.key_provider_id,
            "keyProviderInfo": bytes(edk.key_provider_info),
            "ciphertext": bytes(edk.ciphertext),
        }
        for edk in edks or []
    ]


def _without_none(members):
    """Absent optional members are omitted rather than sent as null."""
    return {k: v for k, v in members.items() if v is not None}


def _bytes_or_none(value):
    return bytes(value) if value is not None else None


def _encryption_materials_from_wire(wire):
    return models.EncryptionMaterials(
        algorithm_suite=_suite_info(_string(wire, "algorithmSuiteId")),
        encryption_context=_string_map(wire, "encryptionContext"),
        encrypted_data_keys=_edks_from_wire(wire, "encryptedDataKeys"),
        required_encryption_context_keys=_string_list(wire, "requiredEncryptionContextKeys"),
        plaintext_data_key=_optional_blob(wire, "plaintextDataKey"),
        signing_key=_optional_blob(wire, "signingKey"),
        symmetric_signing_keys=_optional_blob_list(wire, "symmetricSigningKeys"),
    )


def _decryption_materials_from_wire(wire):
    return models.DecryptionMaterials(
        algorithm_suite=_suite_info(_string(wire, "algorithmSuiteId")),
        encryption_context=_string_map(wire, "encryptionContext"),
        required_encryption_context_keys=_string_list(wire, "requiredEncryptionContextKeys"),
        plaintext_data_key=_optional_blob(wire, "plaintextDataKey"),
        verification_key=_optional_blob(wire, "verificationKey"),
        symmetric_signing_key=_optional_blob(wire, "symmetricSigningKey"),
    )


def _encryption_materials_to_wire(materials):
    return _without_none(
        {
            "algorithmSuiteId": _suite_to_wire(materials.algorithm_suite.id),
            "encryptionContext": dict(materials.encryption_context or {}),
            "encryptedDataKeys": _edks_to_wire(materials.encrypted_data_keys),
            "requiredEncryptionContextKeys": list(materials.required_encryption_context_keys or []),
            "plaintextDataKey": _bytes_or_none(materials.plaintext_data_key),
            "signingKey": _bytes_or_none(materials.signing_key),
            "symmetricSigningKeys": (
                [bytes(k) for k in materials.symmetric_signing_keys]
                if materials.symmetric_signing_keys is not None
                else None
            ),
        }
    )


def _decryption_materials_to_wire(materials):
    return _without_none(
        {
            "algorithmSuiteId": _suite_to_wire(materials.algorithm_suite.id),
            "encryptionContext": dict(materials.encryption_context or {}),
            "requiredEncryptionContextKeys": list(materials.required_encryption_context_keys or []),
            "plaintextDataKey": _bytes_or_none(materials.plaintext_data_key),
            "verificationKey": _bytes_or_none(materials.verification_key),
            "symmetricSigningKey": _bytes_or_none(materials.symmetric_signing_key),
        }
    )


# ---------------------------------------------------------------------------
# Operations
# ---------------------------------------------------------------------------


def create_raw_aes_keyring(request):
    keyring = _call(
        _CLIENT.create_raw_aes_keyring,
        models.CreateRawAesKeyringInput(
            key_namespace=_string(request, "keyNamespace"),
            key_name=_string(request, "keyName"),
            wrapping_key=_blob(request, "wrappingKey"),
            wrapping_alg=_aes_wrapping_alg(_string(request, "wrappingAlg")),
        ),
    )
    return {"keyringId": _register(_KEYRINGS, keyring)}


class _StaticKeyring(IKeyring):
    """The model's static keyring: on_encrypt and on_decrypt return the fixed
    materials, or the input materials when none were given."""

    def __init__(self, encryption_materials, decryption_materials):
        self._encryption_materials = encryption_materials
        self._decryption_materials = decryption_materials

    def on_encrypt(self, param):
        materials = self._encryption_materials
        if materials is None:
            materials = param.materials
        return models.OnEncryptOutput(materials=materials)

    def on_decrypt(self, param):
        materials = self._decryption_materials
        if materials is None:
            materials = param.materials
        return models.OnDecryptOutput(materials=materials)


def create_static_keyring(request):
    encryption_materials = (
        _encryption_materials_from_wire(_require(request, "encryptionMaterials", dict))
        if _present(request, "encryptionMaterials")
        else None
    )
    decryption_materials = (
        _decryption_materials_from_wire(_require(request, "decryptionMaterials", dict))
        if _present(request, "decryptionMaterials")
        else None
    )
    keyring = _StaticKeyring(encryption_materials, decryption_materials)
    return {"keyringId": _register(_KEYRINGS, keyring)}


def create_default_cmm(request):
    keyring = _lookup(_KEYRINGS, request, "keyringId")
    cmm = _call(
        _CLIENT.create_default_cryptographic_materials_manager,
        models.CreateDefaultCryptographicMaterialsManagerInput(keyring=keyring),
    )
    return {"cmmId": _register(_CMMS, cmm)}


def _integer(request, name):
    # bool is an int subclass; the wire never sends one for an Integer member.
    value = _require(request, name, int)
    if isinstance(value, bool):
        raise ServerError(f"missing or mistyped required member: {name}")
    return value


def _kms_configuration_from_wire(wire):
    """The model's KmsConfiguration union: exactly one member is set."""
    if not isinstance(wire, dict) or len(wire) != 1:
        raise ServerError("kmsConfiguration must set exactly one member")
    if _present(wire, "kmsKeyArn"):
        return keystore_models.KMSConfigurationKmsKeyArn(_string(wire, "kmsKeyArn"))
    if _present(wire, "kmsMRKeyArn"):
        return keystore_models.KMSConfigurationKmsMRKeyArn(_string(wire, "kmsMRKeyArn"))
    if _present(wire, "discovery"):
        return keystore_models.KMSConfigurationDiscovery(keystore_models.Discovery())
    if _present(wire, "mrDiscovery"):
        mr_discovery = _require(wire, "mrDiscovery", dict)
        return keystore_models.KMSConfigurationMrDiscovery(
            keystore_models.MRDiscovery(region=_string(mr_discovery, "region"))
        )
    raise ServerError("unknown kmsConfiguration member")


def create_key_store_client(request):
    config = KeyStoreConfig(
        ddb_table_name=_string(request, "ddbTableName"),
        logical_key_store_name=_string(request, "logicalKeyStoreName"),
        kms_configuration=_kms_configuration_from_wire(
            _require(request, "kmsConfiguration", dict)
        ),
        kms_client=boto3.client(
            "kms", region_name=_string(request, "kmsClientRegion")
        ),
        ddb_client=boto3.client(
            "dynamodb",
            region_name=_string(request, "ddbClientRegion"),
            endpoint_url=(
                _string(request, "ddbEndpoint")
                if _present(request, "ddbEndpoint")
                else None
            ),
        ),
    )
    key_store = _call(KeyStore, config)
    return {"keyStoreId": _register(_KEY_STORES, key_store)}


def create_cryptographic_materials_cache(request):
    """The model's CacheType when the request has one, or else a Default cache of entryCapacity."""
    if _present(request, "cache"):
        cache_type = _cache_type_from_wire(_require(request, "cache", dict))
    else:
        cache_type = models.CacheTypeDefault(
            models.DefaultCache(entry_capacity=_integer(request, "entryCapacity"))
        )
    cache = _call(
        _CLIENT.create_cryptographic_materials_cache,
        models.CreateCryptographicMaterialsCacheInput(cache=cache_type),
    )
    return {"cacheId": _register(_CACHES, cache)}


def _optional_integer(request, name):
    return _integer(request, name) if _present(request, name) else None


def _cache_type_from_wire(wire):
    """The model's CacheType union: exactly one member is set."""
    if len(wire) != 1:
        raise ServerError("cache must set exactly one member")
    if _present(wire, "Default"):
        c = _require(wire, "Default", dict)
        return models.CacheTypeDefault(
            models.DefaultCache(entry_capacity=_integer(c, "entryCapacity"))
        )
    if _present(wire, "No"):
        return models.CacheTypeNo(models.NoCache())
    if _present(wire, "SingleThreaded"):
        c = _require(wire, "SingleThreaded", dict)
        return models.CacheTypeSingleThreaded(
            models.SingleThreadedCache(
                entry_capacity=_integer(c, "entryCapacity"),
                entry_pruning_tail_size=_optional_integer(c, "entryPruningTailSize"),
            )
        )
    if _present(wire, "MultiThreaded"):
        c = _require(wire, "MultiThreaded", dict)
        return models.CacheTypeMultiThreaded(
            models.MultiThreadedCache(
                entry_capacity=_integer(c, "entryCapacity"),
                entry_pruning_tail_size=_optional_integer(c, "entryPruningTailSize"),
            )
        )
    if _present(wire, "StormTracking"):
        c = _require(wire, "StormTracking", dict)
        time_units = _string(c, "timeUnits") if _present(c, "timeUnits") else None
        if time_units is not None and time_units not in models.TimeUnits.values:
            raise ServerError(f"unknown time units: {time_units}")
        return models.CacheTypeStormTracking(
            models.StormTrackingCache(
                entry_capacity=_integer(c, "entryCapacity"),
                entry_pruning_tail_size=_optional_integer(c, "entryPruningTailSize"),
                grace_period=_integer(c, "gracePeriod"),
                grace_interval=_integer(c, "graceInterval"),
                fan_out=_integer(c, "fanOut"),
                in_flight_ttl=_integer(c, "inFlightTTL"),
                sleep_milli=_integer(c, "sleepMilli"),
                time_units=time_units,
            )
        )
    raise ServerError("unknown cache member")


def put_cache_entry(request):
    cache = _lookup(_CACHES, request, "cacheId")
    materials = _require(request, "materials", dict)
    entry = models.PutCacheEntryInput(
        identifier=_blob(request, "identifier"),
        materials=models.MaterialsEncryption(
            _encryption_materials_from_wire(_require(materials, "Encryption", dict))
        ),
        creation_time=_integer(request, "creationTime"),
        expiry_time=_integer(request, "expiryTime"),
        messages_used=_optional_integer(request, "messagesUsed"),
        bytes_used=_optional_integer(request, "bytesUsed"),
    )
    _call(cache.put_cache_entry, entry)
    return {}


def get_cache_entry(request):
    """A miss, which the MPL reports as EntryDoesNotExist, is a response with no entry."""
    cache = _lookup(_CACHES, request, "cacheId")
    get = models.GetCacheEntryInput(identifier=_blob(request, "identifier"))
    def get_or_miss():
        try:
            return cache.get_cache_entry(get)
        except EntryDoesNotExist:
            return None

    output = _call(get_or_miss)
    if output is None:
        return {}
    if not isinstance(output.materials, models.MaterialsEncryption):
        raise ServerError("the cache entry holds materials other than encryption materials")
    return {
        "entry": {
            "materials": {"Encryption": _encryption_materials_to_wire(output.materials.value)},
            "creationTime": output.creation_time,
            "expiryTime": output.expiry_time,
            "messagesUsed": output.messages_used,
            "bytesUsed": output.bytes_used,
        }
    }


def get_process_cpu_time(request):
    """The user plus system CPU time that this server process has used."""
    return {"cpuTimeMillis": round(time.process_time() * 1000)}


def delete_cache_entry(request):
    cache = _lookup(_CACHES, request, "cacheId")
    _call(
        cache.delete_cache_entry,
        models.DeleteCacheEntryInput(identifier=_blob(request, "identifier")),
    )
    return {}


def update_usage_metadata(request):
    cache = _lookup(_CACHES, request, "cacheId")
    _call(
        cache.update_usage_metadata,
        models.UpdateUsageMetadataInput(
            identifier=_blob(request, "identifier"),
            bytes_used=_integer(request, "bytesUsed"),
        ),
    )
    return {}


class _StaticBranchKeyIdSupplier(IBranchKeyIdSupplier):
    """The model's StaticBranchKeyIdSupplier: the branch key id mapped to the
    encryption context value under encryptionContextKey, or a failure."""

    def __init__(self, encryption_context_key, branch_key_ids):
        self._encryption_context_key = encryption_context_key
        self._branch_key_ids = branch_key_ids

    def get_branch_key_id(self, param):
        value = param.encryption_context.get(self._encryption_context_key)
        branch_key_id = self._branch_key_ids.get(value) if value is not None else None
        if branch_key_id is None:
            raise AwsCryptographicMaterialProvidersException(
                message="no branch key id for encryption context key "
                + self._encryption_context_key
            )
        return models.GetBranchKeyIdOutput(branch_key_id=branch_key_id)


def create_aws_kms_hierarchical_keyring(request):
    key_store = _lookup(_KEY_STORES, request, "keyStoreId")
    supplier = None
    if _present(request, "branchKeyIdSupplier"):
        wire = _require(request, "branchKeyIdSupplier", dict)
        supplier = _StaticBranchKeyIdSupplier(
            _string(wire, "encryptionContextKey"),
            _string_map(wire, "branchKeyIds"),
        )
    cache = None
    if _present(request, "cacheId"):
        cache = models.CacheTypeShared(_lookup(_CACHES, request, "cacheId"))
    keyring = _call(
        _CLIENT.create_aws_kms_hierarchical_keyring,
        models.CreateAwsKmsHierarchicalKeyringInput(
            key_store=key_store,
            branch_key_id=request.get("branchKeyId"),
            branch_key_id_supplier=supplier,
            ttl_seconds=_integer(request, "ttlSeconds"),
            cache=cache,
            partition_id=request.get("partitionId"),
        ),
    )
    return {"keyringId": _register(_KEYRINGS, keyring)}


def initialize_encryption_materials(request):
    materials = _call(
        _CLIENT.initialize_encryption_materials,
        models.InitializeEncryptionMaterialsInput(
            algorithm_suite_id=_suite_id(_string(request, "algorithmSuiteId")),
            encryption_context=_string_map(request, "encryptionContext"),
            required_encryption_context_keys=_string_list(request, "requiredEncryptionContextKeys"),
        ),
    )
    return {"materials": _encryption_materials_to_wire(materials)}


def initialize_decryption_materials(request):
    materials = _call(
        _CLIENT.initialize_decryption_materials,
        models.InitializeDecryptionMaterialsInput(
            algorithm_suite_id=_suite_id(_string(request, "algorithmSuiteId")),
            encryption_context=_string_map(request, "encryptionContext"),
            required_encryption_context_keys=_string_list(request, "requiredEncryptionContextKeys"),
        ),
    )
    return {"materials": _decryption_materials_to_wire(materials)}


def on_encrypt(request):
    keyring = _lookup(_KEYRINGS, request, "keyringId")
    materials = _encryption_materials_from_wire(_require(request, "materials", dict))
    output = _call(keyring.on_encrypt, models.OnEncryptInput(materials=materials))
    return {"materials": _encryption_materials_to_wire(output.materials)}


def on_decrypt(request):
    keyring = _lookup(_KEYRINGS, request, "keyringId")
    input = models.OnDecryptInput(
        materials=_decryption_materials_from_wire(_require(request, "materials", dict)),
        encrypted_data_keys=_edks_from_wire(request, "encryptedDataKeys"),
    )
    output = _call(keyring.on_decrypt, input)
    return {"materials": _decryption_materials_to_wire(output.materials)}


def get_encryption_materials(request):
    cmm = _lookup(_CMMS, request, "cmmId")
    input = models.GetEncryptionMaterialsInput(
        encryption_context=_string_map(request, "encryptionContext"),
        commitment_policy=_commitment_policy(_string(request, "commitmentPolicy")),
        algorithm_suite_id=(
            _suite_id(_string(request, "algorithmSuiteId"))
            if _present(request, "algorithmSuiteId")
            else None
        ),
        max_plaintext_length=(
            _require(request, "maxPlaintextLength", int)
            if _present(request, "maxPlaintextLength")
            else None
        ),
    )
    materials = _call(cmm.get_encryption_materials, input).encryption_materials
    if materials.plaintext_data_key is None:
        raise MplError("no plaintext data key in materials")
    return _without_none(
        {
            "algorithmSuiteId": _suite_to_wire(materials.algorithm_suite.id),
            "encryptionContext": dict(materials.encryption_context or {}),
            "encryptedDataKeys": _edks_to_wire(materials.encrypted_data_keys),
            "plaintextDataKey": bytes(materials.plaintext_data_key),
            "signingKey": _bytes_or_none(materials.signing_key),
            "symmetricSigningKeys": (
                [bytes(k) for k in materials.symmetric_signing_keys]
                if materials.symmetric_signing_keys is not None
                else None
            ),
        }
    )


def decrypt_materials(request):
    cmm = _lookup(_CMMS, request, "cmmId")
    input = models.DecryptMaterialsInput(
        algorithm_suite_id=_suite_id(_string(request, "algorithmSuiteId")),
        commitment_policy=_commitment_policy(_string(request, "commitmentPolicy")),
        encrypted_data_keys=_edks_from_wire(request, "encryptedDataKeys"),
        encryption_context=_string_map(request, "encryptionContext"),
        reproduced_encryption_context=(
            _string_map(request, "reproducedEncryptionContext")
            if _present(request, "reproducedEncryptionContext")
            else None
        ),
    )
    materials = _call(cmm.decrypt_materials, input).decryption_materials
    if materials.plaintext_data_key is None:
        raise MplError("no plaintext data key in materials")
    return _without_none(
        {
            "plaintextDataKey": bytes(materials.plaintext_data_key),
            "encryptionContext": dict(materials.encryption_context or {}),
            "verificationKey": _bytes_or_none(materials.verification_key),
            "symmetricSigningKey": _bytes_or_none(materials.symmetric_signing_key),
        }
    )


OPERATIONS = {
    "CreateRawAesKeyring": create_raw_aes_keyring,
    "CreateStaticKeyring": create_static_keyring,
    "CreateDefaultCmm": create_default_cmm,
    "CreateKeyStoreClient": create_key_store_client,
    "CreateCryptographicMaterialsCache": create_cryptographic_materials_cache,
    "PutCacheEntry": put_cache_entry,
    "GetCacheEntry": get_cache_entry,
    "DeleteCacheEntry": delete_cache_entry,
    "UpdateUsageMetadata": update_usage_metadata,
    "CreateAwsKmsHierarchicalKeyring": create_aws_kms_hierarchical_keyring,
    "InitializeEncryptionMaterials": initialize_encryption_materials,
    "InitializeDecryptionMaterials": initialize_decryption_materials,
    "OnEncrypt": on_encrypt,
    "OnDecrypt": on_decrypt,
    "GetEncryptionMaterials": get_encryption_materials,
    "DecryptMaterials": decrypt_materials,
    "GetProcessCpuTime": get_process_cpu_time,
}
