//! Native Rust mirror of the MPL TestServer operation shapes, with serde
//! renames matching each model member name and `serde_bytes` on blob members.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

// ─── Enums ──────────────────────────────────────────────────────────────────

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
pub enum AesWrappingAlg {
    #[serde(rename = "ALG_AES128_GCM_IV12_TAG16")]
    Aes128,
    #[serde(rename = "ALG_AES192_GCM_IV12_TAG16")]
    Aes192,
    #[serde(rename = "ALG_AES256_GCM_IV12_TAG16")]
    Aes256,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
pub enum CommitmentPolicy {
    #[serde(rename = "ESDK_FORBID_ENCRYPT_ALLOW_DECRYPT")]
    EsdkForbidEncryptAllowDecrypt,
    #[serde(rename = "ESDK_REQUIRE_ENCRYPT_ALLOW_DECRYPT")]
    EsdkRequireEncryptAllowDecrypt,
    #[serde(rename = "ESDK_REQUIRE_ENCRYPT_REQUIRE_DECRYPT")]
    EsdkRequireEncryptRequireDecrypt,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
pub enum AlgorithmSuiteId {
    #[serde(rename = "ALG_AES_128_GCM_IV12_TAG16_NO_KDF")]
    AlgAes128GcmIv12Tag16NoKdf,
    #[serde(rename = "ALG_AES_192_GCM_IV12_TAG16_NO_KDF")]
    AlgAes192GcmIv12Tag16NoKdf,
    #[serde(rename = "ALG_AES_256_GCM_IV12_TAG16_NO_KDF")]
    AlgAes256GcmIv12Tag16NoKdf,
    #[serde(rename = "ALG_AES_128_GCM_IV12_TAG16_HKDF_SHA256")]
    AlgAes128GcmIv12Tag16HkdfSha256,
    #[serde(rename = "ALG_AES_192_GCM_IV12_TAG16_HKDF_SHA256")]
    AlgAes192GcmIv12Tag16HkdfSha256,
    #[serde(rename = "ALG_AES_256_GCM_IV12_TAG16_HKDF_SHA256")]
    AlgAes256GcmIv12Tag16HkdfSha256,
    #[serde(rename = "ALG_AES_128_GCM_IV12_TAG16_HKDF_SHA256_ECDSA_P256")]
    AlgAes128GcmIv12Tag16HkdfSha256EcdsaP256,
    #[serde(rename = "ALG_AES_192_GCM_IV12_TAG16_HKDF_SHA384_ECDSA_P384")]
    AlgAes192GcmIv12Tag16HkdfSha384EcdsaP384,
    #[serde(rename = "ALG_AES_256_GCM_IV12_TAG16_HKDF_SHA384_ECDSA_P384")]
    AlgAes256GcmIv12Tag16HkdfSha384EcdsaP384,
    #[serde(rename = "ALG_AES_256_GCM_HKDF_SHA512_COMMIT_KEY")]
    AlgAes256GcmHkdfSha512CommitKey,
    #[serde(rename = "ALG_AES_256_GCM_HKDF_SHA512_COMMIT_KEY_ECDSA_P384")]
    AlgAes256GcmHkdfSha512CommitKeyEcdsaP384,
}

// ─── CreateRawAesKeyring ────────────────────────────────────────────────────

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateRawAesKeyringRequest {
    #[serde(rename = "keyNamespace")]
    pub key_namespace: String,
    #[serde(rename = "keyName")]
    pub key_name: String,
    #[serde(rename = "wrappingKey", with = "serde_bytes")]
    pub wrapping_key: Vec<u8>,
    #[serde(rename = "wrappingAlg")]
    pub wrapping_alg: AesWrappingAlg,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateRawAesKeyringResponse {
    #[serde(rename = "keyringId")]
    pub keyring_id: String,
}

// ─── CreateStaticKeyring ────────────────────────────────────────────────────

/// A keyring whose OnEncrypt and OnDecrypt return fixed materials.
/// An absent member returns the input materials unchanged.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateStaticKeyringRequest {
    #[serde(
        rename = "encryptionMaterials",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub encryption_materials: Option<EncryptionMaterialsShape>,
    #[serde(
        rename = "decryptionMaterials",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub decryption_materials: Option<DecryptionMaterialsShape>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateStaticKeyringResponse {
    #[serde(rename = "keyringId")]
    pub keyring_id: String,
}

// ─── CreateDefaultCmm ───────────────────────────────────────────────────────

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateDefaultCmmRequest {
    #[serde(rename = "keyringId")]
    pub keyring_id: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateDefaultCmmResponse {
    #[serde(rename = "cmmId")]
    pub cmm_id: String,
}

// ─── CreateKeyStoreClient ───────────────────────────────────────────────────

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateKeyStoreClientRequest {
    #[serde(rename = "ddbTableName")]
    pub ddb_table_name: String,
    #[serde(rename = "logicalKeyStoreName")]
    pub logical_key_store_name: String,
    #[serde(rename = "kmsConfiguration")]
    pub kms_configuration: KmsConfiguration,
    #[serde(rename = "kmsClientRegion")]
    pub kms_client_region: String,
    #[serde(rename = "ddbClientRegion")]
    pub ddb_client_region: String,
    #[serde(
        rename = "ddbEndpoint",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub ddb_endpoint: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateKeyStoreClientResponse {
    #[serde(rename = "keyStoreId")]
    pub key_store_id: String,
}

/// The `KmsConfiguration` union: a CBOR map with exactly one member.
///
/// Decoded through [`KmsConfigurationWire`] rather than serde's enum support,
/// because the smithy-java client writes indefinite-length maps and ciborium
/// decodes an enum only from a definite one-entry map.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(try_from = "KmsConfigurationWire")]
pub enum KmsConfiguration {
    #[serde(rename = "kmsKeyArn")]
    KmsKeyArn(String),
    #[serde(rename = "kmsMRKeyArn")]
    KmsMrKeyArn(String),
    #[serde(rename = "discovery")]
    Discovery(Discovery),
    #[serde(rename = "mrDiscovery")]
    MrDiscovery(MrDiscovery),
}

#[derive(Deserialize)]
struct KmsConfigurationWire {
    #[serde(rename = "kmsKeyArn", default)]
    kms_key_arn: Option<String>,
    #[serde(rename = "kmsMRKeyArn", default)]
    kms_mr_key_arn: Option<String>,
    #[serde(default)]
    discovery: Option<Discovery>,
    #[serde(rename = "mrDiscovery", default)]
    mr_discovery: Option<MrDiscovery>,
}

impl TryFrom<KmsConfigurationWire> for KmsConfiguration {
    type Error = String;

    fn try_from(wire: KmsConfigurationWire) -> Result<Self, Self::Error> {
        match (
            wire.kms_key_arn,
            wire.kms_mr_key_arn,
            wire.discovery,
            wire.mr_discovery,
        ) {
            (Some(arn), None, None, None) => Ok(Self::KmsKeyArn(arn)),
            (None, Some(arn), None, None) => Ok(Self::KmsMrKeyArn(arn)),
            (None, None, Some(discovery), None) => Ok(Self::Discovery(discovery)),
            (None, None, None, Some(mr_discovery)) => Ok(Self::MrDiscovery(mr_discovery)),
            _ => Err("kmsConfiguration must set exactly one member".to_owned()),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Discovery {}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MrDiscovery {
    pub region: String,
}

// ─── CreateCryptographicMaterialsCache ──────────────────────────────────────

/// `cache` picks the cache type; with only `entryCapacity`, the cache is a Default cache.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateCryptographicMaterialsCacheRequest {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cache: Option<CacheType>,
    #[serde(
        rename = "entryCapacity",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub entry_capacity: Option<i32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateCryptographicMaterialsCacheResponse {
    #[serde(rename = "cacheId")]
    pub cache_id: String,
}

/// The `CacheType` union, decoded through [`CacheTypeWire`] like [`KmsConfiguration`].
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(try_from = "CacheTypeWire")]
pub enum CacheType {
    Default(DefaultCache),
    No(NoCache),
    SingleThreaded(LocalCache),
    MultiThreaded(LocalCache),
    StormTracking(StormTrackingCache),
}

#[derive(Deserialize)]
struct CacheTypeWire {
    #[serde(rename = "Default", default)]
    default: Option<DefaultCache>,
    #[serde(rename = "No", default)]
    no: Option<NoCache>,
    #[serde(rename = "SingleThreaded", default)]
    single_threaded: Option<LocalCache>,
    #[serde(rename = "MultiThreaded", default)]
    multi_threaded: Option<LocalCache>,
    #[serde(rename = "StormTracking", default)]
    storm_tracking: Option<StormTrackingCache>,
}

impl TryFrom<CacheTypeWire> for CacheType {
    type Error = String;

    fn try_from(wire: CacheTypeWire) -> Result<Self, Self::Error> {
        match (
            wire.default,
            wire.no,
            wire.single_threaded,
            wire.multi_threaded,
            wire.storm_tracking,
        ) {
            (Some(c), None, None, None, None) => Ok(Self::Default(c)),
            (None, Some(c), None, None, None) => Ok(Self::No(c)),
            (None, None, Some(c), None, None) => Ok(Self::SingleThreaded(c)),
            (None, None, None, Some(c), None) => Ok(Self::MultiThreaded(c)),
            (None, None, None, None, Some(c)) => Ok(Self::StormTracking(c)),
            _ => Err("cache must set exactly one member".to_owned()),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DefaultCache {
    #[serde(rename = "entryCapacity")]
    pub entry_capacity: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NoCache {}

/// `SingleThreadedCache` and `MultiThreadedCache`, which have the same members.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LocalCache {
    #[serde(rename = "entryCapacity")]
    pub entry_capacity: i32,
    #[serde(
        rename = "entryPruningTailSize",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub entry_pruning_tail_size: Option<i32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StormTrackingCache {
    #[serde(rename = "entryCapacity")]
    pub entry_capacity: i32,
    #[serde(
        rename = "entryPruningTailSize",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub entry_pruning_tail_size: Option<i32>,
    #[serde(rename = "gracePeriod")]
    pub grace_period: i32,
    #[serde(rename = "graceInterval")]
    pub grace_interval: i32,
    #[serde(rename = "fanOut")]
    pub fan_out: i32,
    #[serde(rename = "inFlightTTL")]
    pub in_flight_ttl: i32,
    #[serde(rename = "sleepMilli")]
    pub sleep_milli: i32,
    #[serde(rename = "timeUnits", default, skip_serializing_if = "Option::is_none")]
    pub time_units: Option<TimeUnits>,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
pub enum TimeUnits {
    Seconds,
    Milliseconds,
}

// ─── PutCacheEntry / GetCacheEntry / DeleteCacheEntry / UpdateUsageMetadata ─

/// The `CacheMaterials` union, whose one member is `Encryption`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CacheMaterials {
    #[serde(rename = "Encryption")]
    pub encryption: EncryptionMaterialsShape,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PutCacheEntryRequest {
    #[serde(rename = "cacheId")]
    pub cache_id: String,
    #[serde(with = "serde_bytes")]
    pub identifier: Vec<u8>,
    pub materials: CacheMaterials,
    /// Epoch seconds.
    #[serde(rename = "creationTime")]
    pub creation_time: i64,
    /// Epoch seconds.
    #[serde(rename = "expiryTime")]
    pub expiry_time: i64,
    #[serde(
        rename = "messagesUsed",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub messages_used: Option<i32>,
    #[serde(rename = "bytesUsed", default, skip_serializing_if = "Option::is_none")]
    pub bytes_used: Option<i32>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct EmptyResponse {}

// ─── GetProcessCpuTime ──────────────────────────────────────────────────────

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct GetProcessCpuTimeRequest {}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GetProcessCpuTimeResponse {
    #[serde(rename = "cpuTimeMillis")]
    pub cpu_time_millis: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GetCacheEntryRequest {
    #[serde(rename = "cacheId")]
    pub cache_id: String,
    #[serde(with = "serde_bytes")]
    pub identifier: Vec<u8>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GetCacheEntryResponse {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub entry: Option<CacheEntryShape>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CacheEntryShape {
    pub materials: CacheMaterials,
    #[serde(rename = "creationTime")]
    pub creation_time: i64,
    #[serde(rename = "expiryTime")]
    pub expiry_time: i64,
    #[serde(rename = "messagesUsed")]
    pub messages_used: i32,
    #[serde(rename = "bytesUsed")]
    pub bytes_used: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DeleteCacheEntryRequest {
    #[serde(rename = "cacheId")]
    pub cache_id: String,
    #[serde(with = "serde_bytes")]
    pub identifier: Vec<u8>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UpdateUsageMetadataRequest {
    #[serde(rename = "cacheId")]
    pub cache_id: String,
    #[serde(with = "serde_bytes")]
    pub identifier: Vec<u8>,
    #[serde(rename = "bytesUsed")]
    pub bytes_used: i32,
}

// ─── CreateAwsKmsHierarchicalKeyring ────────────────────────────────────────

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateAwsKmsHierarchicalKeyringRequest {
    #[serde(rename = "keyStoreId")]
    pub key_store_id: String,
    #[serde(
        rename = "branchKeyId",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub branch_key_id: Option<String>,
    #[serde(
        rename = "branchKeyIdSupplier",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub branch_key_id_supplier: Option<StaticBranchKeyIdSupplier>,
    #[serde(rename = "ttlSeconds")]
    pub ttl_seconds: i32,
    #[serde(rename = "cacheId", default, skip_serializing_if = "Option::is_none")]
    pub cache_id: Option<String>,
    #[serde(
        rename = "partitionId",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub partition_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateAwsKmsHierarchicalKeyringResponse {
    #[serde(rename = "keyringId")]
    pub keyring_id: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StaticBranchKeyIdSupplier {
    #[serde(rename = "encryptionContextKey")]
    pub encryption_context_key: String,
    #[serde(rename = "branchKeyIds")]
    pub branch_key_ids: BTreeMap<String, String>,
}

// ─── GetEncryptionMaterials ─────────────────────────────────────────────────

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GetEncryptionMaterialsRequest {
    #[serde(rename = "cmmId")]
    pub cmm_id: String,
    #[serde(rename = "encryptionContext", default)]
    pub encryption_context: BTreeMap<String, String>,
    #[serde(rename = "commitmentPolicy")]
    pub commitment_policy: CommitmentPolicy,
    #[serde(
        rename = "algorithmSuiteId",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub algorithm_suite_id: Option<AlgorithmSuiteId>,
    #[serde(
        rename = "maxPlaintextLength",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub max_plaintext_length: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GetEncryptionMaterialsResponse {
    #[serde(rename = "algorithmSuiteId")]
    pub algorithm_suite_id: AlgorithmSuiteId,
    #[serde(rename = "encryptionContext")]
    pub encryption_context: BTreeMap<String, String>,
    #[serde(rename = "encryptedDataKeys")]
    pub encrypted_data_keys: Vec<EncryptedDataKeyShape>,
    #[serde(rename = "plaintextDataKey", with = "serde_bytes")]
    pub plaintext_data_key: Vec<u8>,
    #[serde(
        rename = "signingKey",
        default,
        skip_serializing_if = "Option::is_none",
        with = "serde_bytes_opt"
    )]
    pub signing_key: Option<Vec<u8>>,
    #[serde(
        rename = "symmetricSigningKeys",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub symmetric_signing_keys: Option<Vec<serde_bytes::ByteBuf>>,
}

// ─── DecryptMaterials ───────────────────────────────────────────────────────

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DecryptMaterialsRequest {
    #[serde(rename = "cmmId")]
    pub cmm_id: String,
    #[serde(rename = "algorithmSuiteId")]
    pub algorithm_suite_id: AlgorithmSuiteId,
    #[serde(rename = "encryptedDataKeys")]
    pub encrypted_data_keys: Vec<EncryptedDataKeyShape>,
    #[serde(rename = "encryptionContext", default)]
    pub encryption_context: BTreeMap<String, String>,
    #[serde(rename = "commitmentPolicy")]
    pub commitment_policy: CommitmentPolicy,
    #[serde(
        rename = "reproducedEncryptionContext",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub reproduced_encryption_context: Option<BTreeMap<String, String>>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DecryptMaterialsResponse {
    #[serde(rename = "plaintextDataKey", with = "serde_bytes")]
    pub plaintext_data_key: Vec<u8>,
    #[serde(rename = "encryptionContext")]
    pub encryption_context: BTreeMap<String, String>,
    #[serde(
        rename = "verificationKey",
        default,
        skip_serializing_if = "Option::is_none",
        with = "serde_bytes_opt"
    )]
    pub verification_key: Option<Vec<u8>>,
    #[serde(
        rename = "symmetricSigningKey",
        default,
        skip_serializing_if = "Option::is_none",
        with = "serde_bytes_opt"
    )]
    pub symmetric_signing_key: Option<Vec<u8>>,
}

// ─── Materials ──────────────────────────────────────────────────────────────

/// Wire form of the MPL's `EncryptionMaterials`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EncryptionMaterialsShape {
    #[serde(rename = "algorithmSuiteId")]
    pub algorithm_suite_id: AlgorithmSuiteId,
    #[serde(rename = "encryptionContext")]
    pub encryption_context: BTreeMap<String, String>,
    #[serde(rename = "encryptedDataKeys")]
    pub encrypted_data_keys: Vec<EncryptedDataKeyShape>,
    #[serde(rename = "requiredEncryptionContextKeys")]
    pub required_encryption_context_keys: Vec<String>,
    #[serde(
        rename = "plaintextDataKey",
        default,
        skip_serializing_if = "Option::is_none",
        with = "serde_bytes_opt"
    )]
    pub plaintext_data_key: Option<Vec<u8>>,
    #[serde(
        rename = "signingKey",
        default,
        skip_serializing_if = "Option::is_none",
        with = "serde_bytes_opt"
    )]
    pub signing_key: Option<Vec<u8>>,
    #[serde(
        rename = "symmetricSigningKeys",
        default,
        skip_serializing_if = "Option::is_none"
    )]
    pub symmetric_signing_keys: Option<Vec<serde_bytes::ByteBuf>>,
}

/// Wire form of the MPL's `DecryptionMaterials`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DecryptionMaterialsShape {
    #[serde(rename = "algorithmSuiteId")]
    pub algorithm_suite_id: AlgorithmSuiteId,
    #[serde(rename = "encryptionContext")]
    pub encryption_context: BTreeMap<String, String>,
    #[serde(rename = "requiredEncryptionContextKeys")]
    pub required_encryption_context_keys: Vec<String>,
    #[serde(
        rename = "plaintextDataKey",
        default,
        skip_serializing_if = "Option::is_none",
        with = "serde_bytes_opt"
    )]
    pub plaintext_data_key: Option<Vec<u8>>,
    #[serde(
        rename = "verificationKey",
        default,
        skip_serializing_if = "Option::is_none",
        with = "serde_bytes_opt"
    )]
    pub verification_key: Option<Vec<u8>>,
    #[serde(
        rename = "symmetricSigningKey",
        default,
        skip_serializing_if = "Option::is_none",
        with = "serde_bytes_opt"
    )]
    pub symmetric_signing_key: Option<Vec<u8>>,
}

// ─── InitializeEncryptionMaterials / InitializeDecryptionMaterials ──────────

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct InitializeEncryptionMaterialsRequest {
    #[serde(rename = "algorithmSuiteId")]
    pub algorithm_suite_id: AlgorithmSuiteId,
    #[serde(rename = "encryptionContext")]
    pub encryption_context: BTreeMap<String, String>,
    #[serde(rename = "requiredEncryptionContextKeys")]
    pub required_encryption_context_keys: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct InitializeEncryptionMaterialsResponse {
    pub materials: EncryptionMaterialsShape,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct InitializeDecryptionMaterialsRequest {
    #[serde(rename = "algorithmSuiteId")]
    pub algorithm_suite_id: AlgorithmSuiteId,
    #[serde(rename = "encryptionContext")]
    pub encryption_context: BTreeMap<String, String>,
    #[serde(rename = "requiredEncryptionContextKeys")]
    pub required_encryption_context_keys: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct InitializeDecryptionMaterialsResponse {
    pub materials: DecryptionMaterialsShape,
}

// ─── OnEncrypt / OnDecrypt ──────────────────────────────────────────────────

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OnEncryptRequest {
    #[serde(rename = "keyringId")]
    pub keyring_id: String,
    pub materials: EncryptionMaterialsShape,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OnEncryptResponse {
    pub materials: EncryptionMaterialsShape,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OnDecryptRequest {
    #[serde(rename = "keyringId")]
    pub keyring_id: String,
    pub materials: DecryptionMaterialsShape,
    #[serde(rename = "encryptedDataKeys")]
    pub encrypted_data_keys: Vec<EncryptedDataKeyShape>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OnDecryptResponse {
    pub materials: DecryptionMaterialsShape,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EncryptedDataKeyShape {
    #[serde(rename = "keyProviderId")]
    pub key_provider_id: String,
    #[serde(rename = "keyProviderInfo", with = "serde_bytes")]
    pub key_provider_info: Vec<u8>,
    #[serde(with = "serde_bytes")]
    pub ciphertext: Vec<u8>,
}

/// `serde_bytes` for `Option<Vec<u8>>` blob members.
mod serde_bytes_opt {
    use serde::{Deserialize, Deserializer, Serializer};

    pub fn serialize<S: Serializer>(v: &Option<Vec<u8>>, s: S) -> Result<S::Ok, S::Error> {
        match v {
            Some(bytes) => s.serialize_bytes(bytes),
            None => s.serialize_none(),
        }
    }

    pub fn deserialize<'de, D: Deserializer<'de>>(d: D) -> Result<Option<Vec<u8>>, D::Error> {
        let opt: Option<serde_bytes::ByteBuf> = Option::deserialize(d)?;
        Ok(opt.map(serde_bytes::ByteBuf::into_vec))
    }
}
