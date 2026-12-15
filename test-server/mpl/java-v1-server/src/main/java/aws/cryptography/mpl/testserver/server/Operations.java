package aws.cryptography.mpl.testserver.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import software.amazon.awssdk.services.kms.KmsClientBuilder;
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
import software.amazon.cryptography.materialproviders.model.CreateAwsKmsDiscoveryKeyringInput;
import software.amazon.cryptography.materialproviders.model.CreateAwsKmsHierarchicalKeyringInput;
import software.amazon.cryptography.materialproviders.model.CreateAwsKmsKeyringInput;
import software.amazon.cryptography.materialproviders.model.CreateCryptographicMaterialsCacheInput;
import software.amazon.cryptography.materialproviders.model.CreateDefaultCryptographicMaterialsManagerInput;
import software.amazon.cryptography.materialproviders.model.CreateRawAesKeyringInput;
import software.amazon.cryptography.materialproviders.model.DecryptMaterialsInput;
import software.amazon.cryptography.materialproviders.model.DecryptionMaterials;
import software.amazon.cryptography.materialproviders.model.DefaultCache;
import software.amazon.cryptography.materialproviders.model.DiscoveryFilter;
import software.amazon.cryptography.materialproviders.model.EncryptedDataKey;
import software.amazon.cryptography.materialproviders.model.EncryptionMaterials;
import software.amazon.cryptography.materialproviders.model.GetBranchKeyIdInput;
import software.amazon.cryptography.materialproviders.model.GetBranchKeyIdOutput;
import software.amazon.cryptography.materialproviders.model.GetEncryptionMaterialsInput;
import software.amazon.cryptography.materialproviders.model.InitializeDecryptionMaterialsInput;
import software.amazon.cryptography.materialproviders.model.InitializeEncryptionMaterialsInput;
import software.amazon.cryptography.materialproviders.model.OnDecryptInput;
import software.amazon.cryptography.materialproviders.model.OnDecryptOutput;
import software.amazon.cryptography.materialproviders.model.OnEncryptInput;
import software.amazon.cryptography.materialproviders.model.OnEncryptOutput;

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
      case "CreateAwsKmsHierarchicalKeyring":
        return createAwsKmsHierarchicalKeyring(request);
      case "CreateAwsKmsKeyring":
        return createAwsKmsKeyring(request);
      case "CreateAwsKmsDiscoveryKeyring":
        return createAwsKmsDiscoveryKeyring(request);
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

  private ObjectNode createCryptographicMaterialsCache(JsonNode request) {
    ICryptographicMaterialsCache cache =
      materialProviders.CreateCryptographicMaterialsCache(
        CreateCryptographicMaterialsCacheInput
          .builder()
          .cache(
            CacheType
              .builder()
              .Default(
                DefaultCache
                  .builder()
                  .entryCapacity(intValue(request, "entryCapacity"))
                  .build()
              )
              .build()
          )
          .build()
      );
    ObjectNode response = Cbor.object();
    response.put("cacheId", register(caches, cache));
    return response;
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

  private ObjectNode createAwsKmsKeyring(JsonNode request) {
    CreateAwsKmsKeyringInput.Builder input = CreateAwsKmsKeyringInput.builder();
    if (Cbor.present(request, "kmsKeyId")) {
      input.kmsKeyId(Cbor.string(request, "kmsKeyId"));
    }
    if (Cbor.present(request, "kmsClient")) {
      input.kmsClient(kmsClientFromWire(Cbor.member(request, "kmsClient")));
    }
    if (Cbor.present(request, "grantTokens")) {
      input.grantTokens(Cbor.stringList(request, "grantTokens"));
    }
    IKeyring keyring = materialProviders.CreateAwsKmsKeyring(input.build());
    ObjectNode response = Cbor.object();
    response.put("keyringId", register(keyrings, keyring));
    return response;
  }

  private ObjectNode createAwsKmsDiscoveryKeyring(JsonNode request) {
    CreateAwsKmsDiscoveryKeyringInput.Builder input =
      CreateAwsKmsDiscoveryKeyringInput.builder();
    if (Cbor.present(request, "kmsClient")) {
      input.kmsClient(kmsClientFromWire(Cbor.member(request, "kmsClient")));
    }
    if (Cbor.present(request, "discoveryFilter")) {
      input.discoveryFilter(
        discoveryFilterFromWire(Cbor.member(request, "discoveryFilter"))
      );
    }
    if (Cbor.present(request, "grantTokens")) {
      input.grantTokens(Cbor.stringList(request, "grantTokens"));
    }
    IKeyring keyring = materialProviders.CreateAwsKmsDiscoveryKeyring(
      input.build()
    );
    ObjectNode response = Cbor.object();
    response.put("keyringId", register(keyrings, keyring));
    return response;
  }

  /** The model's DiscoveryFilter: optional account IDs and partition. */
  private static DiscoveryFilter discoveryFilterFromWire(JsonNode wire) {
    DiscoveryFilter.Builder filter = DiscoveryFilter.builder();
    if (Cbor.present(wire, "accountIds")) {
      filter.accountIds(Cbor.stringList(wire, "accountIds"));
    }
    if (Cbor.present(wire, "partition")) {
      filter.partition(Cbor.string(wire, "partition"));
    }
    return filter.build();
  }

  /** The model's KmsClientConfig: a region and an optional endpoint. */
  private static KmsClient kmsClientFromWire(JsonNode wire) {
    KmsClientBuilder client = KmsClient
      .builder()
      .region(Region.of(Cbor.string(wire, "region")));
    if (Cbor.present(wire, "endpoint")) {
      client.endpointOverride(URI.create(Cbor.string(wire, "endpoint")));
    }
    return client.build();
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
