package aws.cryptography.mpl.testserver.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClientBuilder;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.cryptography.keystore.KeyStore;
import software.amazon.cryptography.keystore.model.Discovery;
import software.amazon.cryptography.keystore.model.KMSConfiguration;
import software.amazon.cryptography.keystore.model.KeyStoreConfig;
import software.amazon.cryptography.keystore.model.MRDiscovery;
import software.amazon.cryptography.materialproviders.IBranchKeyIdSupplier;
import software.amazon.cryptography.materialproviders.ICryptographicMaterialsCache;
import software.amazon.cryptography.materialproviders.ICryptographicMaterialsManager;
import software.amazon.cryptography.materialproviders.IKeyring;
import software.amazon.cryptography.materialproviders.MaterialProviders;
import software.amazon.cryptography.materialproviders.model.AwsCryptographicMaterialProvidersException;
import software.amazon.cryptography.materialproviders.model.CacheType;
import software.amazon.cryptography.materialproviders.model.CreateAwsKmsHierarchicalKeyringInput;
import software.amazon.cryptography.materialproviders.model.CreateCryptographicMaterialsCacheInput;
import software.amazon.cryptography.materialproviders.model.CreateDefaultCryptographicMaterialsManagerInput;
import software.amazon.cryptography.materialproviders.model.CreateRawAesKeyringInput;
import software.amazon.cryptography.materialproviders.model.DecryptMaterialsInput;
import software.amazon.cryptography.materialproviders.model.DecryptionMaterials;
import software.amazon.cryptography.materialproviders.model.DefaultCache;
import software.amazon.cryptography.materialproviders.model.DeleteCacheEntryInput;
import software.amazon.cryptography.materialproviders.model.EncryptedDataKey;
import software.amazon.cryptography.materialproviders.model.EncryptionMaterials;
import software.amazon.cryptography.materialproviders.model.EntryDoesNotExist;
import software.amazon.cryptography.materialproviders.model.GetBranchKeyIdInput;
import software.amazon.cryptography.materialproviders.model.GetBranchKeyIdOutput;
import software.amazon.cryptography.materialproviders.model.GetCacheEntryInput;
import software.amazon.cryptography.materialproviders.model.GetCacheEntryOutput;
import software.amazon.cryptography.materialproviders.model.GetEncryptionMaterialsInput;
import software.amazon.cryptography.materialproviders.model.InitializeDecryptionMaterialsInput;
import software.amazon.cryptography.materialproviders.model.InitializeEncryptionMaterialsInput;
import software.amazon.cryptography.materialproviders.model.Materials;
import software.amazon.cryptography.materialproviders.model.MultiThreadedCache;
import software.amazon.cryptography.materialproviders.model.NoCache;
import software.amazon.cryptography.materialproviders.model.OnDecryptInput;
import software.amazon.cryptography.materialproviders.model.OnDecryptOutput;
import software.amazon.cryptography.materialproviders.model.OnEncryptInput;
import software.amazon.cryptography.materialproviders.model.OnEncryptOutput;
import software.amazon.cryptography.materialproviders.model.PutCacheEntryInput;
import software.amazon.cryptography.materialproviders.model.SingleThreadedCache;
import software.amazon.cryptography.materialproviders.model.StormTrackingCache;
import software.amazon.cryptography.materialproviders.model.TimeUnits;
import software.amazon.cryptography.materialproviders.model.UpdateUsageMetadataInput;

/**
 * Maps each TestServer operation to the Java MaterialProviders client. Keyrings
 * and CMMs live in typed registries keyed by an opaque UUID handle; a handle is
 * only ever looked up in the registry of the kind the operation expects, so a
 * wrong-kind handle is simply unknown there.
 */
final class Operations {

  private final MaterialProviders materialProviders;
  private final Enums enums;
  private final Map<String, IKeyring> keyrings = new ConcurrentHashMap<>();
  private final Map<String, ICryptographicMaterialsManager> cmms =
    new ConcurrentHashMap<>();
  private final Map<String, KeyStore> keyStores = new ConcurrentHashMap<>();
  private final Map<String, ICryptographicMaterialsCache> caches =
    new ConcurrentHashMap<>();

  Operations(MaterialProviders materialProviders) {
    this.materialProviders = materialProviders;
    this.enums = new Enums(materialProviders);
  }

  ObjectNode dispatch(String operation, JsonNode request) {
    switch (operation) {
      case "CreateRawAesKeyring":
        return createRawAesKeyring(request);
      case "CreateStaticKeyring":
        return createStaticKeyring(request);
      case "CreateDefaultCmm":
        return createDefaultCmm(request);
      case "CreateKeyStoreClient":
        return createKeyStoreClient(request);
      case "CreateCryptographicMaterialsCache":
        return createCryptographicMaterialsCache(request);
      case "PutCacheEntry":
        return putCacheEntry(request);
      case "GetCacheEntry":
        return getCacheEntry(request);
      case "DeleteCacheEntry":
        return deleteCacheEntry(request);
      case "UpdateUsageMetadata":
        return updateUsageMetadata(request);
      case "CreateAwsKmsHierarchicalKeyring":
        return createAwsKmsHierarchicalKeyring(request);
      case "InitializeEncryptionMaterials":
        return initializeEncryptionMaterials(request);
      case "InitializeDecryptionMaterials":
        return initializeDecryptionMaterials(request);
      case "OnEncrypt":
        return onEncrypt(request);
      case "OnDecrypt":
        return onDecrypt(request);
      case "GetEncryptionMaterials":
        return getEncryptionMaterials(request);
      case "DecryptMaterials":
        return decryptMaterials(request);
      case "GetProcessCpuTime":
        return getProcessCpuTime();
      default:
        throw ModeledError.generic("unknown operation: " + operation);
    }
  }

  // ---------------------------------------------------------------------
  // Construction
  // ---------------------------------------------------------------------

  private ObjectNode createRawAesKeyring(JsonNode request) {
    IKeyring keyring = materialProviders.CreateRawAesKeyring(
      CreateRawAesKeyringInput
        .builder()
        .keyNamespace(Cbor.string(request, "keyNamespace"))
        .keyName(Cbor.string(request, "keyName"))
        .wrappingKey(ByteBuffer.wrap(Cbor.blob(request, "wrappingKey")))
        .wrappingAlg(Enums.aesWrappingAlg(Cbor.string(request, "wrappingAlg")))
        .build()
    );
    ObjectNode response = Cbor.object();
    response.put("keyringId", register(keyrings, keyring));
    return response;
  }

  private ObjectNode createStaticKeyring(JsonNode request) {
    EncryptionMaterials encryptionMaterials = Cbor.present(
        request,
        "encryptionMaterials"
      )
      ? encryptionMaterialsFromWire(Cbor.member(request, "encryptionMaterials"))
      : null;
    DecryptionMaterials decryptionMaterials = Cbor.present(
        request,
        "decryptionMaterials"
      )
      ? decryptionMaterialsFromWire(Cbor.member(request, "decryptionMaterials"))
      : null;
    IKeyring keyring = new StaticKeyring(
      encryptionMaterials,
      decryptionMaterials
    );
    ObjectNode response = Cbor.object();
    response.put("keyringId", register(keyrings, keyring));
    return response;
  }

  /**
   * The model's static keyring: OnEncrypt and OnDecrypt return the fixed
   * materials, or the input materials when none were given.
   */
  private static final class StaticKeyring implements IKeyring {

    private final EncryptionMaterials encryptionMaterials;
    private final DecryptionMaterials decryptionMaterials;

    StaticKeyring(
      EncryptionMaterials encryptionMaterials,
      DecryptionMaterials decryptionMaterials
    ) {
      this.encryptionMaterials = encryptionMaterials;
      this.decryptionMaterials = decryptionMaterials;
    }

    @Override
    public OnEncryptOutput OnEncrypt(OnEncryptInput input) {
      EncryptionMaterials materials = encryptionMaterials == null
        ? input.materials()
        : encryptionMaterials;
      return OnEncryptOutput.builder().materials(materials).build();
    }

    @Override
    public OnDecryptOutput OnDecrypt(OnDecryptInput input) {
      DecryptionMaterials materials = decryptionMaterials == null
        ? input.materials()
        : decryptionMaterials;
      return OnDecryptOutput.builder().materials(materials).build();
    }
  }

  private ObjectNode createDefaultCmm(JsonNode request) {
    IKeyring keyring = keyring(Cbor.string(request, "keyringId"));
    ICryptographicMaterialsManager cmm =
      materialProviders.CreateDefaultCryptographicMaterialsManager(
        CreateDefaultCryptographicMaterialsManagerInput
          .builder()
          .keyring(keyring)
          .build()
      );
    ObjectNode response = Cbor.object();
    response.put("cmmId", register(cmms, cmm));
    return response;
  }

  private ObjectNode createKeyStoreClient(JsonNode request) {
    DynamoDbClientBuilder ddbClient = DynamoDbClient
      .builder()
      .region(Region.of(Cbor.string(request, "ddbClientRegion")));
    if (Cbor.present(request, "ddbEndpoint")) {
      ddbClient.endpointOverride(
        URI.create(Cbor.string(request, "ddbEndpoint"))
      );
    }
    KeyStore keyStore = KeyStore
      .builder()
      .KeyStoreConfig(
        KeyStoreConfig
          .builder()
          .ddbTableName(Cbor.string(request, "ddbTableName"))
          .logicalKeyStoreName(Cbor.string(request, "logicalKeyStoreName"))
          .kmsConfiguration(
            kmsConfigurationFromWire(Cbor.member(request, "kmsConfiguration"))
          )
          .kmsClient(
            KmsClient
              .builder()
              .region(Region.of(Cbor.string(request, "kmsClientRegion")))
              .build()
          )
          .ddbClient(ddbClient.build())
          .build()
      )
      .build();
    ObjectNode response = Cbor.object();
    response.put("keyStoreId", register(keyStores, keyStore));
    return response;
  }

  /** The model's KmsConfiguration union: exactly one member is set. */
  private static KMSConfiguration kmsConfigurationFromWire(JsonNode wire) {
    if (wire.size() != 1) {
      throw ModeledError.generic(
        "kmsConfiguration must set exactly one member"
      );
    }
    if (Cbor.present(wire, "kmsKeyArn")) {
      return KMSConfiguration
        .builder()
        .kmsKeyArn(Cbor.string(wire, "kmsKeyArn"))
        .build();
    }
    if (Cbor.present(wire, "kmsMRKeyArn")) {
      return KMSConfiguration
        .builder()
        .kmsMRKeyArn(Cbor.string(wire, "kmsMRKeyArn"))
        .build();
    }
    if (Cbor.present(wire, "discovery")) {
      return KMSConfiguration
        .builder()
        .discovery(Discovery.builder().build())
        .build();
    }
    if (Cbor.present(wire, "mrDiscovery")) {
      return KMSConfiguration
        .builder()
        .mrDiscovery(
          MRDiscovery
            .builder()
            .region(Cbor.string(Cbor.member(wire, "mrDiscovery"), "region"))
            .build()
        )
        .build();
    }
    throw ModeledError.generic("unknown kmsConfiguration member");
  }

  /**
   * The model's CacheType when the request has one, or else a Default cache of
   * entryCapacity.
   */
  private ObjectNode createCryptographicMaterialsCache(JsonNode request) {
    CacheType cache = Cbor.present(request, "cache")
      ? cacheTypeFromWire(Cbor.member(request, "cache"))
      : CacheType
        .builder()
        .Default(
          DefaultCache
            .builder()
            .entryCapacity(intValue(request, "entryCapacity"))
            .build()
        )
        .build();
    ICryptographicMaterialsCache created =
      materialProviders.CreateCryptographicMaterialsCache(
        CreateCryptographicMaterialsCacheInput.builder().cache(cache).build()
      );
    ObjectNode response = Cbor.object();
    response.put("cacheId", register(caches, created));
    return response;
  }

  /** The model's CacheType union: exactly one member is set. */
  private static CacheType cacheTypeFromWire(JsonNode wire) {
    if (wire.size() != 1) {
      throw ModeledError.generic("cache must set exactly one member");
    }
    if (Cbor.present(wire, "Default")) {
      JsonNode c = Cbor.member(wire, "Default");
      return CacheType
        .builder()
        .Default(
          DefaultCache
            .builder()
            .entryCapacity(intValue(c, "entryCapacity"))
            .build()
        )
        .build();
    }
    if (Cbor.present(wire, "No")) {
      return CacheType.builder().No(NoCache.builder().build()).build();
    }
    if (Cbor.present(wire, "SingleThreaded")) {
      JsonNode c = Cbor.member(wire, "SingleThreaded");
      SingleThreadedCache.Builder cache = SingleThreadedCache
        .builder()
        .entryCapacity(intValue(c, "entryCapacity"));
      if (Cbor.present(c, "entryPruningTailSize")) {
        cache.entryPruningTailSize(intValue(c, "entryPruningTailSize"));
      }
      return CacheType.builder().SingleThreaded(cache.build()).build();
    }
    if (Cbor.present(wire, "MultiThreaded")) {
      JsonNode c = Cbor.member(wire, "MultiThreaded");
      MultiThreadedCache.Builder cache = MultiThreadedCache
        .builder()
        .entryCapacity(intValue(c, "entryCapacity"));
      if (Cbor.present(c, "entryPruningTailSize")) {
        cache.entryPruningTailSize(intValue(c, "entryPruningTailSize"));
      }
      return CacheType.builder().MultiThreaded(cache.build()).build();
    }
    if (Cbor.present(wire, "StormTracking")) {
      JsonNode c = Cbor.member(wire, "StormTracking");
      StormTrackingCache.Builder cache = StormTrackingCache
        .builder()
        .entryCapacity(intValue(c, "entryCapacity"))
        .gracePeriod(intValue(c, "gracePeriod"))
        .graceInterval(intValue(c, "graceInterval"))
        .fanOut(intValue(c, "fanOut"))
        .inFlightTTL(intValue(c, "inFlightTTL"))
        .sleepMilli(intValue(c, "sleepMilli"));
      if (Cbor.present(c, "entryPruningTailSize")) {
        cache.entryPruningTailSize(intValue(c, "entryPruningTailSize"));
      }
      if (Cbor.present(c, "timeUnits")) {
        cache.timeUnits(TimeUnits.valueOf(Cbor.string(c, "timeUnits")));
      }
      return CacheType.builder().StormTracking(cache.build()).build();
    }
    throw ModeledError.generic("unknown cache member");
  }

  private ObjectNode putCacheEntry(JsonNode request) {
    PutCacheEntryInput.Builder input = PutCacheEntryInput
      .builder()
      .identifier(ByteBuffer.wrap(Cbor.blob(request, "identifier")))
      .materials(
        Materials
          .builder()
          .Encryption(
            encryptionMaterialsFromWire(
              Cbor.member(Cbor.member(request, "materials"), "Encryption")
            )
          )
          .build()
      )
      .creationTime(Cbor.longValue(request, "creationTime"))
      .expiryTime(Cbor.longValue(request, "expiryTime"));
    if (Cbor.present(request, "messagesUsed")) {
      input.messagesUsed(intValue(request, "messagesUsed"));
    }
    if (Cbor.present(request, "bytesUsed")) {
      input.bytesUsed(intValue(request, "bytesUsed"));
    }
    cache(Cbor.string(request, "cacheId")).PutCacheEntry(input.build());
    return Cbor.object();
  }

  /** A miss, which the MPL reports as EntryDoesNotExist, is a response with no entry. */
  private ObjectNode getCacheEntry(JsonNode request) {
    ICryptographicMaterialsCache cache = cache(Cbor.string(request, "cacheId"));
    GetCacheEntryOutput output;
    try {
      output =
        cache.GetCacheEntry(
          GetCacheEntryInput
            .builder()
            .identifier(ByteBuffer.wrap(Cbor.blob(request, "identifier")))
            .build()
        );
    } catch (EntryDoesNotExist miss) {
      return Cbor.object();
    }
    if (output.materials().Encryption() == null) {
      throw ModeledError.generic(
        "the cache entry holds materials other than encryption materials"
      );
    }
    ObjectNode materials = Cbor.object();
    materials.set(
      "Encryption",
      encryptionMaterialsToWire(output.materials().Encryption())
    );
    ObjectNode entry = Cbor.object();
    entry.set("materials", materials);
    entry.put("creationTime", output.creationTime());
    entry.put("expiryTime", output.expiryTime());
    entry.put("messagesUsed", output.messagesUsed());
    entry.put("bytesUsed", output.bytesUsed());
    ObjectNode response = Cbor.object();
    response.set("entry", entry);
    return response;
  }

  /** The user plus system CPU time that this server process has used. */
  private ObjectNode getProcessCpuTime() {
    com.sun.management.OperatingSystemMXBean os =
      (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    ObjectNode response = Cbor.object();
    response.put("cpuTimeMillis", os.getProcessCpuTime() / 1_000_000);
    return response;
  }

  private ObjectNode deleteCacheEntry(JsonNode request) {
    cache(Cbor.string(request, "cacheId"))
      .DeleteCacheEntry(
        DeleteCacheEntryInput
          .builder()
          .identifier(ByteBuffer.wrap(Cbor.blob(request, "identifier")))
          .build()
      );
    return Cbor.object();
  }

  private ObjectNode updateUsageMetadata(JsonNode request) {
    cache(Cbor.string(request, "cacheId"))
      .UpdateUsageMetadata(
        UpdateUsageMetadataInput
          .builder()
          .identifier(ByteBuffer.wrap(Cbor.blob(request, "identifier")))
          .bytesUsed(intValue(request, "bytesUsed"))
          .build()
      );
    return Cbor.object();
  }

  private ObjectNode createAwsKmsHierarchicalKeyring(JsonNode request) {
    CreateAwsKmsHierarchicalKeyringInput.Builder input =
      CreateAwsKmsHierarchicalKeyringInput
        .builder()
        .keyStore(keyStore(Cbor.string(request, "keyStoreId")))
        .ttlSeconds(Cbor.longValue(request, "ttlSeconds"));
    if (Cbor.present(request, "branchKeyId")) {
      input.branchKeyId(Cbor.string(request, "branchKeyId"));
    }
    if (Cbor.present(request, "branchKeyIdSupplier")) {
      JsonNode supplier = Cbor.member(request, "branchKeyIdSupplier");
      input.branchKeyIdSupplier(
        new StaticBranchKeyIdSupplier(
          Cbor.string(supplier, "encryptionContextKey"),
          Cbor.stringMap(supplier, "branchKeyIds")
        )
      );
    }
    if (Cbor.present(request, "cacheId")) {
      input.cache(
        CacheType
          .builder()
          .Shared(cache(Cbor.string(request, "cacheId")))
          .build()
      );
    }
    if (Cbor.present(request, "partitionId")) {
      input.partitionId(Cbor.string(request, "partitionId"));
    }
    IKeyring keyring = materialProviders.CreateAwsKmsHierarchicalKeyring(
      input.build()
    );
    ObjectNode response = Cbor.object();
    response.put("keyringId", register(keyrings, keyring));
    return response;
  }

  /**
   * The model's StaticBranchKeyIdSupplier: the branch key id mapped to the
   * encryption context value under encryptionContextKey, or a failure.
   */
  private static final class StaticBranchKeyIdSupplier
    implements IBranchKeyIdSupplier {

    private final String encryptionContextKey;
    private final Map<String, String> branchKeyIds;

    StaticBranchKeyIdSupplier(
      String encryptionContextKey,
      Map<String, String> branchKeyIds
    ) {
      this.encryptionContextKey = encryptionContextKey;
      this.branchKeyIds = branchKeyIds;
    }

    @Override
    public GetBranchKeyIdOutput GetBranchKeyId(GetBranchKeyIdInput input) {
      String value = input.encryptionContext().get(encryptionContextKey);
      String branchKeyId = value == null ? null : branchKeyIds.get(value);
      if (branchKeyId == null) {
        throw AwsCryptographicMaterialProvidersException
          .builder()
          .message(
            "no branch key id for encryption context key " +
            encryptionContextKey
          )
          .build();
      }
      return GetBranchKeyIdOutput.builder().branchKeyId(branchKeyId).build();
    }
  }

  private static int intValue(JsonNode node, String field) {
    long value = Cbor.longValue(node, field);
    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
      throw ModeledError.generic("member is not an Integer: " + field);
    }
    return (int) value;
  }

  // ---------------------------------------------------------------------
  // Materials initialization + keyring interface
  // ---------------------------------------------------------------------

  private ObjectNode initializeEncryptionMaterials(JsonNode request) {
    EncryptionMaterials materials =
      materialProviders.InitializeEncryptionMaterials(
        InitializeEncryptionMaterialsInput
          .builder()
          .algorithmSuiteId(
            Enums.suiteId(Cbor.string(request, "algorithmSuiteId"))
          )
          .encryptionContext(Cbor.stringMap(request, "encryptionContext"))
          .requiredEncryptionContextKeys(
            Cbor.stringList(request, "requiredEncryptionContextKeys")
          )
          .build()
      );
    ObjectNode response = Cbor.object();
    response.set("materials", encryptionMaterialsToWire(materials));
    return response;
  }

  private ObjectNode initializeDecryptionMaterials(JsonNode request) {
    DecryptionMaterials materials =
      materialProviders.InitializeDecryptionMaterials(
        InitializeDecryptionMaterialsInput
          .builder()
          .algorithmSuiteId(
            Enums.suiteId(Cbor.string(request, "algorithmSuiteId"))
          )
          .encryptionContext(Cbor.stringMap(request, "encryptionContext"))
          .requiredEncryptionContextKeys(
            Cbor.stringList(request, "requiredEncryptionContextKeys")
          )
          .build()
      );
    ObjectNode response = Cbor.object();
    response.set("materials", decryptionMaterialsToWire(materials));
    return response;
  }

  private ObjectNode onEncrypt(JsonNode request) {
    IKeyring keyring = keyring(Cbor.string(request, "keyringId"));
    EncryptionMaterials materials = encryptionMaterialsFromWire(
      Cbor.member(request, "materials")
    );
    EncryptionMaterials out = keyring
      .OnEncrypt(OnEncryptInput.builder().materials(materials).build())
      .materials();
    ObjectNode response = Cbor.object();
    response.set("materials", encryptionMaterialsToWire(out));
    return response;
  }

  private ObjectNode onDecrypt(JsonNode request) {
    IKeyring keyring = keyring(Cbor.string(request, "keyringId"));
    DecryptionMaterials materials = decryptionMaterialsFromWire(
      Cbor.member(request, "materials")
    );
    DecryptionMaterials out = keyring
      .OnDecrypt(
        OnDecryptInput
          .builder()
          .materials(materials)
          .encryptedDataKeys(edksFromWire(request, "encryptedDataKeys"))
          .build()
      )
      .materials();
    ObjectNode response = Cbor.object();
    response.set("materials", decryptionMaterialsToWire(out));
    return response;
  }

  // ---------------------------------------------------------------------
  // CMM
  // ---------------------------------------------------------------------

  private ObjectNode getEncryptionMaterials(JsonNode request) {
    ICryptographicMaterialsManager cmm = cmm(Cbor.string(request, "cmmId"));
    GetEncryptionMaterialsInput.Builder input = GetEncryptionMaterialsInput
      .builder()
      .encryptionContext(Cbor.stringMap(request, "encryptionContext"))
      .commitmentPolicy(
        Enums.commitmentPolicy(Cbor.string(request, "commitmentPolicy"))
      );
    if (Cbor.present(request, "algorithmSuiteId")) {
      input.algorithmSuiteId(
        Enums.suiteId(Cbor.string(request, "algorithmSuiteId"))
      );
    }
    if (Cbor.present(request, "maxPlaintextLength")) {
      input.maxPlaintextLength(Cbor.longValue(request, "maxPlaintextLength"));
    }
    EncryptionMaterials materials = cmm
      .GetEncryptionMaterials(input.build())
      .encryptionMaterials();
    if (materials.plaintextDataKey() == null) {
      throw ModeledError.mpl("no plaintext data key in materials");
    }

    ObjectNode response = Cbor.object();
    response.put(
      "algorithmSuiteId",
      Enums.suiteToWire(materials.algorithmSuite().id())
    );
    Cbor.putMap(response, "encryptionContext", materials.encryptionContext());
    response.set(
      "encryptedDataKeys",
      edksToWire(materials.encryptedDataKeys())
    );
    response.put("plaintextDataKey", Cbor.bytes(materials.plaintextDataKey()));
    Cbor.putOptionalBlob(response, "signingKey", materials.signingKey());
    Cbor.putOptionalBlobList(
      response,
      "symmetricSigningKeys",
      materials.symmetricSigningKeys()
    );
    return response;
  }

  private ObjectNode decryptMaterials(JsonNode request) {
    ICryptographicMaterialsManager cmm = cmm(Cbor.string(request, "cmmId"));
    DecryptMaterialsInput.Builder input = DecryptMaterialsInput
      .builder()
      .algorithmSuiteId(Enums.suiteId(Cbor.string(request, "algorithmSuiteId")))
      .commitmentPolicy(
        Enums.commitmentPolicy(Cbor.string(request, "commitmentPolicy"))
      )
      .encryptedDataKeys(edksFromWire(request, "encryptedDataKeys"))
      .encryptionContext(Cbor.stringMap(request, "encryptionContext"));
    if (Cbor.present(request, "reproducedEncryptionContext")) {
      input.reproducedEncryptionContext(
        Cbor.stringMap(request, "reproducedEncryptionContext")
      );
    }
    DecryptionMaterials materials = cmm
      .DecryptMaterials(input.build())
      .decryptionMaterials();
    if (materials.plaintextDataKey() == null) {
      throw ModeledError.mpl("no plaintext data key in materials");
    }

    ObjectNode response = Cbor.object();
    response.put("plaintextDataKey", Cbor.bytes(materials.plaintextDataKey()));
    Cbor.putMap(response, "encryptionContext", materials.encryptionContext());
    Cbor.putOptionalBlob(
      response,
      "verificationKey",
      materials.verificationKey()
    );
    Cbor.putOptionalBlob(
      response,
      "symmetricSigningKey",
      materials.symmetricSigningKey()
    );
    return response;
  }

  // ---------------------------------------------------------------------
  // Registry
  // ---------------------------------------------------------------------

  private static <T> String register(Map<String, T> registry, T resource) {
    String id = UUID.randomUUID().toString();
    registry.put(id, resource);
    return id;
  }

  private IKeyring keyring(String id) {
    return lookup(keyrings, id, "keyringId");
  }

  private ICryptographicMaterialsManager cmm(String id) {
    return lookup(cmms, id, "cmmId");
  }

  private KeyStore keyStore(String id) {
    return lookup(keyStores, id, "keyStoreId");
  }

  private ICryptographicMaterialsCache cache(String id) {
    return lookup(caches, id, "cacheId");
  }

  private static <T> T lookup(
    Map<String, T> registry,
    String id,
    String member
  ) {
    if (id.isEmpty()) {
      throw ModeledError.generic(member + " must be non-empty");
    }
    T resource = registry.get(id);
    if (resource == null) {
      throw ModeledError.generic("unknown " + member + ": " + id);
    }
    return resource;
  }

  // ---------------------------------------------------------------------
  // Materials conversion
  // ---------------------------------------------------------------------

  private EncryptionMaterials encryptionMaterialsFromWire(JsonNode wire) {
    EncryptionMaterials.Builder builder = EncryptionMaterials
      .builder()
      .algorithmSuite(enums.suiteInfo(Cbor.string(wire, "algorithmSuiteId")))
      .encryptionContext(Cbor.stringMap(wire, "encryptionContext"))
      .encryptedDataKeys(edksFromWire(wire, "encryptedDataKeys"))
      .requiredEncryptionContextKeys(
        Cbor.stringList(wire, "requiredEncryptionContextKeys")
      );
    ByteBuffer plaintextDataKey = Cbor.optionalBlob(wire, "plaintextDataKey");
    if (plaintextDataKey != null) {
      builder.plaintextDataKey(plaintextDataKey);
    }
    ByteBuffer signingKey = Cbor.optionalBlob(wire, "signingKey");
    if (signingKey != null) {
      builder.signingKey(signingKey);
    }
    List<ByteBuffer> symmetricSigningKeys = Cbor.optionalBlobList(
      wire,
      "symmetricSigningKeys"
    );
    if (symmetricSigningKeys != null) {
      builder.symmetricSigningKeys(symmetricSigningKeys);
    }
    return builder.build();
  }

  private DecryptionMaterials decryptionMaterialsFromWire(JsonNode wire) {
    DecryptionMaterials.Builder builder = DecryptionMaterials
      .builder()
      .algorithmSuite(enums.suiteInfo(Cbor.string(wire, "algorithmSuiteId")))
      .encryptionContext(Cbor.stringMap(wire, "encryptionContext"))
      .requiredEncryptionContextKeys(
        Cbor.stringList(wire, "requiredEncryptionContextKeys")
      );
    ByteBuffer plaintextDataKey = Cbor.optionalBlob(wire, "plaintextDataKey");
    if (plaintextDataKey != null) {
      builder.plaintextDataKey(plaintextDataKey);
    }
    ByteBuffer verificationKey = Cbor.optionalBlob(wire, "verificationKey");
    if (verificationKey != null) {
      builder.verificationKey(verificationKey);
    }
    ByteBuffer symmetricSigningKey = Cbor.optionalBlob(
      wire,
      "symmetricSigningKey"
    );
    if (symmetricSigningKey != null) {
      builder.symmetricSigningKey(symmetricSigningKey);
    }
    return builder.build();
  }

  private static ObjectNode encryptionMaterialsToWire(
    EncryptionMaterials materials
  ) {
    ObjectNode wire = Cbor.object();
    wire.put(
      "algorithmSuiteId",
      Enums.suiteToWire(materials.algorithmSuite().id())
    );
    Cbor.putMap(wire, "encryptionContext", materials.encryptionContext());
    wire.set("encryptedDataKeys", edksToWire(materials.encryptedDataKeys()));
    Cbor.putStringList(
      wire,
      "requiredEncryptionContextKeys",
      materials.requiredEncryptionContextKeys()
    );
    Cbor.putOptionalBlob(
      wire,
      "plaintextDataKey",
      materials.plaintextDataKey()
    );
    Cbor.putOptionalBlob(wire, "signingKey", materials.signingKey());
    Cbor.putOptionalBlobList(
      wire,
      "symmetricSigningKeys",
      materials.symmetricSigningKeys()
    );
    return wire;
  }

  private static ObjectNode decryptionMaterialsToWire(
    DecryptionMaterials materials
  ) {
    ObjectNode wire = Cbor.object();
    wire.put(
      "algorithmSuiteId",
      Enums.suiteToWire(materials.algorithmSuite().id())
    );
    Cbor.putMap(wire, "encryptionContext", materials.encryptionContext());
    Cbor.putStringList(
      wire,
      "requiredEncryptionContextKeys",
      materials.requiredEncryptionContextKeys()
    );
    Cbor.putOptionalBlob(
      wire,
      "plaintextDataKey",
      materials.plaintextDataKey()
    );
    Cbor.putOptionalBlob(wire, "verificationKey", materials.verificationKey());
    Cbor.putOptionalBlob(
      wire,
      "symmetricSigningKey",
      materials.symmetricSigningKey()
    );
    return wire;
  }

  private static List<EncryptedDataKey> edksFromWire(
    JsonNode node,
    String field
  ) {
    List<EncryptedDataKey> edks = new ArrayList<>();
    for (JsonNode edk : Cbor.list(node, field)) {
      edks.add(
        EncryptedDataKey
          .builder()
          .keyProviderId(Cbor.string(edk, "keyProviderId"))
          .keyProviderInfo(ByteBuffer.wrap(Cbor.blob(edk, "keyProviderInfo")))
          .ciphertext(ByteBuffer.wrap(Cbor.blob(edk, "ciphertext")))
          .build()
      );
    }
    return edks;
  }

  private static ArrayNode edksToWire(List<EncryptedDataKey> edks) {
    ArrayNode wire = Cbor.object().arrayNode();
    if (edks != null) {
      for (EncryptedDataKey edk : edks) {
        ObjectNode entry = wire.addObject();
        entry.put("keyProviderId", edk.keyProviderId());
        entry.put("keyProviderInfo", Cbor.bytes(edk.keyProviderInfo()));
        entry.put("ciphertext", Cbor.bytes(edk.ciphertext()));
      }
    }
    return wire;
  }
}
