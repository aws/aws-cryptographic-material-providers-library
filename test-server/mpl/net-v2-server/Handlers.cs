// Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

// Operation handlers: decode the rpcv2Cbor request, delegate to the .NET
// MaterialProviders client, and encode the response. Keyrings and CMMs are
// held in typed registries behind UUID handles; a handle is only looked up in
// the registry of the kind the operation expects. A library failure becomes an
// MPLClientError; a malformed request or bad handle a GenericServerError; and
// anything else the library throws, such as a NullReferenceException, a LibraryCrash.

using System.Collections.Concurrent;
using System.Globalization;
using System.Reflection;
using Amazon;
using Amazon.DynamoDBv2;
using Amazon.KeyManagementService;
using AWS.Cryptography.KeyStore;
using AWS.Cryptography.MaterialProviders;

namespace MplTestServer;

internal sealed class Handlers
{
    private const string EsdkPolicyPrefix = "ESDK_";

    private readonly MaterialProviders _mpl = new(new MaterialProvidersConfig());
    private readonly ConcurrentDictionary<string, IKeyring> _keyrings = new();
    private readonly ConcurrentDictionary<string, ICryptographicMaterialsManager> _cmms = new();
    private readonly ConcurrentDictionary<string, KeyStore> _keyStores = new();
    private readonly ConcurrentDictionary<string, ICryptographicMaterialsCache> _caches = new();
    private readonly Dictionary<string, AlgorithmSuiteInfo> _suiteInfo = new();

    internal Handlers()
    {
        // The wire names suites by the MPL's constant name; resolve each one's
        // AlgorithmSuiteInfo once from its two-byte id.
        foreach (var field in ConstantFields<ESDKAlgorithmSuiteId>())
        {
            var suite = (ESDKAlgorithmSuiteId)field.GetValue(null);
            var hex = suite.Value.Substring(2);
            var binary = new byte[hex.Length / 2];
            for (var i = 0; i < binary.Length; i++)
            {
                binary[i] = byte.Parse(hex.Substring(i * 2, 2), NumberStyles.HexNumber);
            }
            _suiteInfo[field.Name] = _mpl.GetAlgorithmSuiteInfo(new MemoryStream(binary));
        }
    }

    internal byte[] Dispatch(string operation, Dictionary<string, object> request) => operation switch
    {
        "CreateRawAesKeyring" => CreateRawAesKeyring(request),
        "CreateStaticKeyring" => CreateStaticKeyring(request),
        "CreateDefaultCmm" => CreateDefaultCmm(request),
        "CreateKeyStoreClient" => CreateKeyStoreClient(request),
        "CreateCryptographicMaterialsCache" => CreateCryptographicMaterialsCache(request),
        "PutCacheEntry" => PutCacheEntry(request),
        "GetCacheEntry" => GetCacheEntry(request),
        "DeleteCacheEntry" => DeleteCacheEntry(request),
        "UpdateUsageMetadata" => UpdateUsageMetadata(request),
        "CreateAwsKmsHierarchicalKeyring" => CreateAwsKmsHierarchicalKeyring(request),
        "InitializeEncryptionMaterials" => InitializeEncryptionMaterials(request),
        "InitializeDecryptionMaterials" => InitializeDecryptionMaterials(request),
        "OnEncrypt" => OnEncrypt(request),
        "OnDecrypt" => OnDecrypt(request),
        "GetEncryptionMaterials" => GetEncryptionMaterials(request),
        "DecryptMaterials" => DecryptMaterials(request),
        "GetProcessCpuTime" => GetProcessCpuTime(),
        _ => throw ServerErrorException.Generic($"unknown operation: {operation}"),
    };

    // ------------------------------------------------------------------
    // Construction
    // ------------------------------------------------------------------

    private byte[] CreateRawAesKeyring(Dictionary<string, object> request)
    {
        var input = new CreateRawAesKeyringInput
        {
            KeyNamespace = Model.Str(request, "keyNamespace"),
            KeyName = Model.Str(request, "keyName"),
            WrappingKey = new MemoryStream(Model.Bytes(request, "wrappingKey")),
            WrappingAlg = Constant<AesWrappingAlg>(Model.Str(request, "wrappingAlg"), "AES wrapping algorithm"),
        };
        var keyring = Call(() => _mpl.CreateRawAesKeyring(input));
        return Model.Write(new Dictionary<string, object> { ["keyringId"] = Register(_keyrings, keyring) });
    }

    private byte[] CreateStaticKeyring(Dictionary<string, object> request)
    {
        var encryptionMaterials = Model.Present(request, "encryptionMaterials")
            ? EncryptionMaterialsFromWire(Model.Map(request, "encryptionMaterials"))
            : null;
        var decryptionMaterials = Model.Present(request, "decryptionMaterials")
            ? DecryptionMaterialsFromWire(Model.Map(request, "decryptionMaterials"))
            : null;
        var keyring = new StaticKeyring(encryptionMaterials, decryptionMaterials);
        return Model.Write(new Dictionary<string, object> { ["keyringId"] = Register<IKeyring>(_keyrings, keyring) });
    }

    /// The model's static keyring: OnEncrypt and OnDecrypt return the fixed
    /// materials, or the input materials when none were given.
    private sealed class StaticKeyring : KeyringBase
    {
        private readonly EncryptionMaterials _encryptionMaterials;
        private readonly DecryptionMaterials _decryptionMaterials;

        internal StaticKeyring(EncryptionMaterials encryptionMaterials, DecryptionMaterials decryptionMaterials)
        {
            _encryptionMaterials = encryptionMaterials;
            _decryptionMaterials = decryptionMaterials;
        }

        protected override OnEncryptOutput _OnEncrypt(OnEncryptInput input) =>
            new() { Materials = _encryptionMaterials ?? input.Materials };

        protected override OnDecryptOutput _OnDecrypt(OnDecryptInput input) =>
            new() { Materials = _decryptionMaterials ?? input.Materials };
    }

    private byte[] CreateDefaultCmm(Dictionary<string, object> request)
    {
        var keyring = Lookup(_keyrings, Model.Str(request, "keyringId"), "keyringId");
        var cmm = Call(() => _mpl.CreateDefaultCryptographicMaterialsManager(
            new CreateDefaultCryptographicMaterialsManagerInput { Keyring = keyring }));
        return Model.Write(new Dictionary<string, object> { ["cmmId"] = Register(_cmms, cmm) });
    }

    private byte[] CreateKeyStoreClient(Dictionary<string, object> request)
    {
        var config = new KeyStoreConfig
        {
            DdbTableName = Model.Str(request, "ddbTableName"),
            LogicalKeyStoreName = Model.Str(request, "logicalKeyStoreName"),
            KmsConfiguration = KmsConfigurationFromWire(Model.Map(request, "kmsConfiguration")),
            KmsClient = new AmazonKeyManagementServiceClient(
                RegionEndpoint.GetBySystemName(Model.Str(request, "kmsClientRegion"))),
            DdbClient = new AmazonDynamoDBClient(DdbClientConfig(request)),
        };
        var keyStore = Call(() => new KeyStore(config));
        return Model.Write(new Dictionary<string, object> { ["keyStoreId"] = Register(_keyStores, keyStore) });
    }

    private static AmazonDynamoDBConfig DdbClientConfig(Dictionary<string, object> request)
    {
        var config = new AmazonDynamoDBConfig
        {
            RegionEndpoint = RegionEndpoint.GetBySystemName(Model.Str(request, "ddbClientRegion")),
        };
        if (Model.Present(request, "ddbEndpoint"))
        {
            // Setting ServiceURL clears RegionEndpoint, so AuthenticationRegion
            // keeps the region requests are signed for.
            config.ServiceURL = Model.Str(request, "ddbEndpoint");
            config.AuthenticationRegion = Model.Str(request, "ddbClientRegion");
        }
        return config;
    }

    /// The model's KmsConfiguration union: exactly one member is set.
    private static KMSConfiguration KmsConfigurationFromWire(Dictionary<string, object> wire)
    {
        if (wire.Count != 1)
        {
            throw ServerErrorException.Generic("kmsConfiguration must set exactly one member");
        }
        if (Model.Present(wire, "kmsKeyArn"))
        {
            return new KMSConfiguration { KmsKeyArn = Model.Str(wire, "kmsKeyArn") };
        }
        if (Model.Present(wire, "kmsMRKeyArn"))
        {
            return new KMSConfiguration { KmsMRKeyArn = Model.Str(wire, "kmsMRKeyArn") };
        }
        if (Model.Present(wire, "discovery"))
        {
            return new KMSConfiguration { Discovery = new Discovery() };
        }
        if (Model.Present(wire, "mrDiscovery"))
        {
            var mrDiscovery = Model.Map(wire, "mrDiscovery");
            return new KMSConfiguration { MrDiscovery = new MRDiscovery { Region = Model.Str(mrDiscovery, "region") } };
        }
        throw ServerErrorException.Generic("unknown kmsConfiguration member");
    }

    /// The model's CacheType when the request has one, or else a Default cache of entryCapacity.
    private byte[] CreateCryptographicMaterialsCache(Dictionary<string, object> request)
    {
        var input = new CreateCryptographicMaterialsCacheInput
        {
            Cache = Model.Present(request, "cache")
                ? CacheTypeFromWire(Model.Map(request, "cache"))
                : new CacheType { Default = new DefaultCache { EntryCapacity = Int(request, "entryCapacity") } },
        };
        var cache = Call(() => _mpl.CreateCryptographicMaterialsCache(input));
        return Model.Write(new Dictionary<string, object> { ["cacheId"] = Register(_caches, cache) });
    }

    /// The model's CacheType union: exactly one member is set.
    private static CacheType CacheTypeFromWire(Dictionary<string, object> wire)
    {
        if (wire.Count != 1)
        {
            throw ServerErrorException.Generic("cache must set exactly one member");
        }
        if (Model.Present(wire, "Default"))
        {
            var c = Model.Map(wire, "Default");
            return new CacheType { Default = new DefaultCache { EntryCapacity = Int(c, "entryCapacity") } };
        }
        if (Model.Present(wire, "No"))
        {
            return new CacheType { No = new NoCache() };
        }
        if (Model.Present(wire, "SingleThreaded"))
        {
            var c = Model.Map(wire, "SingleThreaded");
            var cache = new SingleThreadedCache { EntryCapacity = Int(c, "entryCapacity") };
            if (Model.Present(c, "entryPruningTailSize"))
            {
                cache.EntryPruningTailSize = Int(c, "entryPruningTailSize");
            }
            return new CacheType { SingleThreaded = cache };
        }
        if (Model.Present(wire, "MultiThreaded"))
        {
            var c = Model.Map(wire, "MultiThreaded");
            var cache = new MultiThreadedCache { EntryCapacity = Int(c, "entryCapacity") };
            if (Model.Present(c, "entryPruningTailSize"))
            {
                cache.EntryPruningTailSize = Int(c, "entryPruningTailSize");
            }
            return new CacheType { MultiThreaded = cache };
        }
        if (Model.Present(wire, "StormTracking"))
        {
            var c = Model.Map(wire, "StormTracking");
            var cache = new StormTrackingCache
            {
                EntryCapacity = Int(c, "entryCapacity"),
                GracePeriod = Int(c, "gracePeriod"),
                GraceInterval = Int(c, "graceInterval"),
                FanOut = Int(c, "fanOut"),
                InFlightTTL = Int(c, "inFlightTTL"),
                SleepMilli = Int(c, "sleepMilli"),
            };
            if (Model.Present(c, "entryPruningTailSize"))
            {
                cache.EntryPruningTailSize = Int(c, "entryPruningTailSize");
            }
            if (Model.Present(c, "timeUnits"))
            {
                cache.TimeUnits = Constant<TimeUnits>(Model.Str(c, "timeUnits"), "time units");
            }
            return new CacheType { StormTracking = cache };
        }
        throw ServerErrorException.Generic("unknown cache member");
    }

    private ICryptographicMaterialsCache Cache(Dictionary<string, object> request) =>
        Lookup(_caches, Model.Str(request, "cacheId"), "cacheId");

    private byte[] PutCacheEntry(Dictionary<string, object> request)
    {
        var cache = Cache(request);
        var input = new PutCacheEntryInput
        {
            Identifier = new MemoryStream(Model.Bytes(request, "identifier")),
            Materials = new Materials
            {
                Encryption = EncryptionMaterialsFromWire(Model.Map(Model.Map(request, "materials"), "Encryption")),
            },
            CreationTime = Model.Long(request, "creationTime"),
            ExpiryTime = Model.Long(request, "expiryTime"),
        };
        if (Model.Present(request, "messagesUsed"))
        {
            input.MessagesUsed = Int(request, "messagesUsed");
        }
        if (Model.Present(request, "bytesUsed"))
        {
            input.BytesUsed = Int(request, "bytesUsed");
        }
        Call(() =>
        {
            cache.PutCacheEntry(input);
            return 0;
        });
        return Model.Write(new Dictionary<string, object>());
    }

    /// A miss, which the MPL reports as EntryDoesNotExist, is a response with no entry.
    private byte[] GetCacheEntry(Dictionary<string, object> request)
    {
        var cache = Cache(request);
        var input = new GetCacheEntryInput { Identifier = new MemoryStream(Model.Bytes(request, "identifier")) };
        var output = Call(() =>
        {
            try
            {
                return cache.GetCacheEntry(input);
            }
            catch (EntryDoesNotExist)
            {
                return null;
            }
        });
        if (output == null)
        {
            return Model.Write(new Dictionary<string, object>());
        }
        if (output.Materials.Encryption == null)
        {
            throw ServerErrorException.Generic("the cache entry holds materials other than encryption materials");
        }
        return Model.Write(new Dictionary<string, object>
        {
            ["entry"] = new Dictionary<string, object>
            {
                ["materials"] = new Dictionary<string, object>
                {
                    ["Encryption"] = EncryptionMaterialsToWire(output.Materials.Encryption),
                },
                ["creationTime"] = output.CreationTime,
                ["expiryTime"] = output.ExpiryTime,
                ["messagesUsed"] = (long)output.MessagesUsed,
                ["bytesUsed"] = (long)output.BytesUsed,
            },
        });
    }

    // The user plus system CPU time that this server process has used.
    private static byte[] GetProcessCpuTime()
    {
        var millis = (long)System.Diagnostics.Process.GetCurrentProcess().TotalProcessorTime.TotalMilliseconds;
        return Model.Write(new Dictionary<string, object> { ["cpuTimeMillis"] = millis });
    }

    private byte[] DeleteCacheEntry(Dictionary<string, object> request)
    {
        var cache = Cache(request);
        var input = new DeleteCacheEntryInput { Identifier = new MemoryStream(Model.Bytes(request, "identifier")) };
        Call(() =>
        {
            cache.DeleteCacheEntry(input);
            return 0;
        });
        return Model.Write(new Dictionary<string, object>());
    }

    private byte[] UpdateUsageMetadata(Dictionary<string, object> request)
    {
        var cache = Cache(request);
        var input = new UpdateUsageMetadataInput
        {
            Identifier = new MemoryStream(Model.Bytes(request, "identifier")),
            BytesUsed = Int(request, "bytesUsed"),
        };
        Call(() =>
        {
            cache.UpdateUsageMetadata(input);
            return 0;
        });
        return Model.Write(new Dictionary<string, object>());
    }

    private byte[] CreateAwsKmsHierarchicalKeyring(Dictionary<string, object> request)
    {
        var input = new CreateAwsKmsHierarchicalKeyringInput
        {
            KeyStore = Lookup(_keyStores, Model.Str(request, "keyStoreId"), "keyStoreId"),
            TtlSeconds = Model.Long(request, "ttlSeconds"),
        };
        if (Model.Present(request, "branchKeyId"))
        {
            input.BranchKeyId = Model.Str(request, "branchKeyId");
        }
        if (Model.Present(request, "branchKeyIdSupplier"))
        {
            var supplier = Model.Map(request, "branchKeyIdSupplier");
            input.BranchKeyIdSupplier = new StaticBranchKeyIdSupplier(
                Model.Str(supplier, "encryptionContextKey"),
                Model.StringMap(supplier, "branchKeyIds"));
        }
        if (Model.Present(request, "cacheId"))
        {
            input.Cache = new CacheType { Shared = Lookup(_caches, Model.Str(request, "cacheId"), "cacheId") };
        }
        if (Model.Present(request, "partitionId"))
        {
            input.PartitionId = Model.Str(request, "partitionId");
        }
        var keyring = Call(() => _mpl.CreateAwsKmsHierarchicalKeyring(input));
        return Model.Write(new Dictionary<string, object> { ["keyringId"] = Register(_keyrings, keyring) });
    }

    /// The model's StaticBranchKeyIdSupplier: the branch key id mapped to the
    /// encryption context value under encryptionContextKey, or a failure.
    private sealed class StaticBranchKeyIdSupplier : BranchKeyIdSupplierBase
    {
        private readonly string _encryptionContextKey;
        private readonly Dictionary<string, string> _branchKeyIds;

        internal StaticBranchKeyIdSupplier(string encryptionContextKey, Dictionary<string, string> branchKeyIds)
        {
            _encryptionContextKey = encryptionContextKey;
            _branchKeyIds = branchKeyIds;
        }

        protected override GetBranchKeyIdOutput _GetBranchKeyId(GetBranchKeyIdInput input)
        {
            if (input.EncryptionContext.TryGetValue(_encryptionContextKey, out var value)
                && _branchKeyIds.TryGetValue(value, out var branchKeyId))
            {
                return new GetBranchKeyIdOutput { BranchKeyId = branchKeyId };
            }
            throw new AwsCryptographicMaterialProvidersException(
                $"no branch key id for encryption context key {_encryptionContextKey}");
        }
    }

    private static int Int(Dictionary<string, object> map, string member)
    {
        var value = Model.Long(map, member);
        return value is >= int.MinValue and <= int.MaxValue
            ? (int)value
            : throw ServerErrorException.Generic($"member is not an Integer: {member}");
    }

    // ------------------------------------------------------------------
    // Materials initialization + keyring interface
    // ------------------------------------------------------------------

    private byte[] InitializeEncryptionMaterials(Dictionary<string, object> request)
    {
        var input = new InitializeEncryptionMaterialsInput
        {
            AlgorithmSuiteId = SuiteId(Model.Str(request, "algorithmSuiteId")),
            EncryptionContext = Model.StringMap(request, "encryptionContext"),
            RequiredEncryptionContextKeys = Model.StringList(request, "requiredEncryptionContextKeys"),
        };
        var materials = Call(() => _mpl.InitializeEncryptionMaterials(input));
        return Model.Write(new Dictionary<string, object> { ["materials"] = EncryptionMaterialsToWire(materials) });
    }

    private byte[] InitializeDecryptionMaterials(Dictionary<string, object> request)
    {
        var input = new InitializeDecryptionMaterialsInput
        {
            AlgorithmSuiteId = SuiteId(Model.Str(request, "algorithmSuiteId")),
            EncryptionContext = Model.StringMap(request, "encryptionContext"),
            RequiredEncryptionContextKeys = Model.StringList(request, "requiredEncryptionContextKeys"),
        };
        var materials = Call(() => _mpl.InitializeDecryptionMaterials(input));
        return Model.Write(new Dictionary<string, object> { ["materials"] = DecryptionMaterialsToWire(materials) });
    }

    private byte[] OnEncrypt(Dictionary<string, object> request)
    {
        var keyring = Lookup(_keyrings, Model.Str(request, "keyringId"), "keyringId");
        var materials = EncryptionMaterialsFromWire(Model.Map(request, "materials"));
        var output = Call(() => keyring.OnEncrypt(new OnEncryptInput { Materials = materials }));
        return Model.Write(new Dictionary<string, object> { ["materials"] = EncryptionMaterialsToWire(output.Materials) });
    }

    private byte[] OnDecrypt(Dictionary<string, object> request)
    {
        var keyring = Lookup(_keyrings, Model.Str(request, "keyringId"), "keyringId");
        var input = new OnDecryptInput
        {
            Materials = DecryptionMaterialsFromWire(Model.Map(request, "materials")),
            EncryptedDataKeys = EdksFromWire(request, "encryptedDataKeys"),
        };
        var output = Call(() => keyring.OnDecrypt(input));
        return Model.Write(new Dictionary<string, object> { ["materials"] = DecryptionMaterialsToWire(output.Materials) });
    }

    // ------------------------------------------------------------------
    // CMM
    // ------------------------------------------------------------------

    private byte[] GetEncryptionMaterials(Dictionary<string, object> request)
    {
        var cmm = Lookup(_cmms, Model.Str(request, "cmmId"), "cmmId");
        var input = new GetEncryptionMaterialsInput
        {
            EncryptionContext = Model.StringMap(request, "encryptionContext"),
            CommitmentPolicy = Policy(Model.Str(request, "commitmentPolicy")),
        };
        if (Model.Present(request, "algorithmSuiteId"))
        {
            input.AlgorithmSuiteId = SuiteId(Model.Str(request, "algorithmSuiteId"));
        }
        if (Model.Present(request, "maxPlaintextLength"))
        {
            input.MaxPlaintextLength = Model.Long(request, "maxPlaintextLength");
        }
        var materials = Call(() => cmm.GetEncryptionMaterials(input)).EncryptionMaterials;
        if (materials.PlaintextDataKey == null)
        {
            throw ServerErrorException.Mpl("no plaintext data key in materials");
        }
        return Model.Write(new Dictionary<string, object>
        {
            ["algorithmSuiteId"] = SuiteToWire(materials.AlgorithmSuite.Id),
            ["encryptionContext"] = materials.EncryptionContext,
            ["encryptedDataKeys"] = EdksToWire(materials.EncryptedDataKeys),
            ["plaintextDataKey"] = materials.PlaintextDataKey,
            ["signingKey"] = materials.SigningKey,
            ["symmetricSigningKeys"] = materials.SymmetricSigningKeys?.Cast<object>().ToList(),
        });
    }

    private byte[] DecryptMaterials(Dictionary<string, object> request)
    {
        var cmm = Lookup(_cmms, Model.Str(request, "cmmId"), "cmmId");
        var input = new DecryptMaterialsInput
        {
            AlgorithmSuiteId = SuiteId(Model.Str(request, "algorithmSuiteId")),
            CommitmentPolicy = Policy(Model.Str(request, "commitmentPolicy")),
            EncryptedDataKeys = EdksFromWire(request, "encryptedDataKeys"),
            EncryptionContext = Model.StringMap(request, "encryptionContext"),
        };
        if (Model.Present(request, "reproducedEncryptionContext"))
        {
            input.ReproducedEncryptionContext = Model.StringMap(request, "reproducedEncryptionContext");
        }
        var materials = Call(() => cmm.DecryptMaterials(input)).DecryptionMaterials;
        if (materials.PlaintextDataKey == null)
        {
            throw ServerErrorException.Mpl("no plaintext data key in materials");
        }
        return Model.Write(new Dictionary<string, object>
        {
            ["plaintextDataKey"] = materials.PlaintextDataKey,
            ["encryptionContext"] = materials.EncryptionContext,
            ["verificationKey"] = materials.VerificationKey,
            ["symmetricSigningKey"] = materials.SymmetricSigningKey,
        });
    }

    // ------------------------------------------------------------------
    // Materials conversion
    // ------------------------------------------------------------------

    private EncryptionMaterials EncryptionMaterialsFromWire(Dictionary<string, object> wire)
    {
        var materials = new EncryptionMaterials
        {
            AlgorithmSuite = SuiteInfo(Model.Str(wire, "algorithmSuiteId")),
            EncryptionContext = Model.StringMap(wire, "encryptionContext"),
            EncryptedDataKeys = EdksFromWire(wire, "encryptedDataKeys"),
            RequiredEncryptionContextKeys = Model.StringList(wire, "requiredEncryptionContextKeys"),
        };
        if (Model.Present(wire, "plaintextDataKey"))
        {
            materials.PlaintextDataKey = Model.OptionalBlob(wire, "plaintextDataKey");
        }
        if (Model.Present(wire, "signingKey"))
        {
            materials.SigningKey = Model.OptionalBlob(wire, "signingKey");
        }
        if (Model.Present(wire, "symmetricSigningKeys"))
        {
            materials.SymmetricSigningKeys = Model.OptionalBlobList(wire, "symmetricSigningKeys");
        }
        return materials;
    }

    private DecryptionMaterials DecryptionMaterialsFromWire(Dictionary<string, object> wire)
    {
        var materials = new DecryptionMaterials
        {
            AlgorithmSuite = SuiteInfo(Model.Str(wire, "algorithmSuiteId")),
            EncryptionContext = Model.StringMap(wire, "encryptionContext"),
            RequiredEncryptionContextKeys = Model.StringList(wire, "requiredEncryptionContextKeys"),
        };
        if (Model.Present(wire, "plaintextDataKey"))
        {
            materials.PlaintextDataKey = Model.OptionalBlob(wire, "plaintextDataKey");
        }
        if (Model.Present(wire, "verificationKey"))
        {
            materials.VerificationKey = Model.OptionalBlob(wire, "verificationKey");
        }
        if (Model.Present(wire, "symmetricSigningKey"))
        {
            materials.SymmetricSigningKey = Model.OptionalBlob(wire, "symmetricSigningKey");
        }
        return materials;
    }

    private static Dictionary<string, object> EncryptionMaterialsToWire(EncryptionMaterials materials) => new()
    {
        ["algorithmSuiteId"] = SuiteToWire(materials.AlgorithmSuite.Id),
        ["encryptionContext"] = materials.EncryptionContext ?? new Dictionary<string, string>(),
        ["encryptedDataKeys"] = EdksToWire(materials.EncryptedDataKeys),
        ["requiredEncryptionContextKeys"] =
            (materials.RequiredEncryptionContextKeys ?? new List<string>()).Cast<object>().ToList(),
        ["plaintextDataKey"] = materials.PlaintextDataKey,
        ["signingKey"] = materials.SigningKey,
        ["symmetricSigningKeys"] = materials.SymmetricSigningKeys?.Cast<object>().ToList(),
    };

    private static Dictionary<string, object> DecryptionMaterialsToWire(DecryptionMaterials materials) => new()
    {
        ["algorithmSuiteId"] = SuiteToWire(materials.AlgorithmSuite.Id),
        ["encryptionContext"] = materials.EncryptionContext ?? new Dictionary<string, string>(),
        ["requiredEncryptionContextKeys"] =
            (materials.RequiredEncryptionContextKeys ?? new List<string>()).Cast<object>().ToList(),
        ["plaintextDataKey"] = materials.PlaintextDataKey,
        ["verificationKey"] = materials.VerificationKey,
        ["symmetricSigningKey"] = materials.SymmetricSigningKey,
    };

    private static List<EncryptedDataKey> EdksFromWire(Dictionary<string, object> map, string member)
    {
        var edks = new List<EncryptedDataKey>();
        foreach (var element in Model.List(map, member))
        {
            var edk = element as Dictionary<string, object>
                ?? throw ServerErrorException.Generic($"list element is not a structure: {member}");
            edks.Add(new EncryptedDataKey
            {
                KeyProviderId = Model.Str(edk, "keyProviderId"),
                KeyProviderInfo = new MemoryStream(Model.Bytes(edk, "keyProviderInfo")),
                Ciphertext = new MemoryStream(Model.Bytes(edk, "ciphertext")),
            });
        }
        return edks;
    }

    private static List<object> EdksToWire(List<EncryptedDataKey> edks) =>
        (edks ?? new List<EncryptedDataKey>())
            .Select(edk => (object)new Dictionary<string, object>
            {
                ["keyProviderId"] = edk.KeyProviderId,
                ["keyProviderInfo"] = edk.KeyProviderInfo,
                ["ciphertext"] = edk.Ciphertext,
            })
            .ToList();

    // ------------------------------------------------------------------
    // Enums
    // ------------------------------------------------------------------

    private static AlgorithmSuiteId SuiteId(string wire) =>
        new() { ESDK = Constant<ESDKAlgorithmSuiteId>(wire, "algorithm suite") };

    private AlgorithmSuiteInfo SuiteInfo(string wire) =>
        _suiteInfo.TryGetValue(wire, out var info)
            ? info
            : throw ServerErrorException.Generic($"unknown algorithm suite: {wire}");

    private static string SuiteToWire(AlgorithmSuiteId id)
    {
        if (id.ESDK == null)
        {
            throw ServerErrorException.Generic("the MPL returned a non-ESDK algorithm suite, which the model cannot carry");
        }
        foreach (var field in ConstantFields<ESDKAlgorithmSuiteId>())
        {
            if (((ESDKAlgorithmSuiteId)field.GetValue(null)).Value == id.ESDK.Value)
            {
                return field.Name;
            }
        }
        throw ServerErrorException.Generic($"unrecognized ESDK algorithm suite {id.ESDK.Value}");
    }

    private static CommitmentPolicy Policy(string wire)
    {
        if (!wire.StartsWith(EsdkPolicyPrefix, StringComparison.Ordinal))
        {
            throw ServerErrorException.Generic($"unknown commitment policy: {wire}");
        }
        return new CommitmentPolicy
        {
            ESDK = Constant<ESDKCommitmentPolicy>(wire.Substring(EsdkPolicyPrefix.Length), "commitment policy"),
        };
    }

    /// The generated MPL enums are ConstantClass subclasses with one static
    /// field per constant, named exactly as the model (and the wire) names it.
    private static T Constant<T>(string name, string kind) where T : class
    {
        var field = typeof(T).GetField(name, BindingFlags.Public | BindingFlags.Static);
        return field?.FieldType == typeof(T)
            ? (T)field.GetValue(null)
            : throw ServerErrorException.Generic($"unknown {kind}: {name}");
    }

    private static IEnumerable<FieldInfo> ConstantFields<T>() =>
        typeof(T).GetFields(BindingFlags.Public | BindingFlags.Static).Where(f => f.FieldType == typeof(T));

    // ------------------------------------------------------------------
    // Registry + error boundary
    // ------------------------------------------------------------------

    private static string Register<T>(ConcurrentDictionary<string, T> registry, T resource)
    {
        var id = Guid.NewGuid().ToString();
        registry[id] = resource;
        return id;
    }

    private static T Lookup<T>(ConcurrentDictionary<string, T> registry, string id, string member)
    {
        if (string.IsNullOrEmpty(id))
        {
            throw ServerErrorException.Generic($"{member} must be non-empty");
        }
        return registry.TryGetValue(id, out var resource)
            ? resource
            : throw ServerErrorException.Generic($"unknown {member}: {id}");
    }

    /// What the MPL throws is its rejection, or a crash.
    private static T Call<T>(Func<T> call)
    {
        try
        {
            return call();
        }
        catch (ServerErrorException)
        {
            throw;
        }
        catch (Exception e) when (IsLibraryError(e))
        {
            throw ServerErrorException.Mpl(e.Message);
        }
        catch (Exception e)
        {
            throw ServerErrorException.Crash(e);
        }
    }

    /// Whether the MPL threw this on purpose: one of its own exceptions, an AWS
    /// SDK exception from a client it called, or an ArgumentException from one of
    /// its input checks.
    private static bool IsLibraryError(Exception e)
    {
        static bool Library(string ns) =>
            ns != null && (ns.StartsWith("AWS.Cryptography", StringComparison.Ordinal)
                || ns.StartsWith("Amazon", StringComparison.Ordinal));
        // The MPL's generated code can wrap an AWS SDK exception in a SystemException, with the SDK
        // exception as its inner exception or only in its message.
        for (var x = e; x != null; x = x.InnerException)
        {
            if (Library(x.GetType().Namespace)
                || (x is ArgumentException && Library(x.TargetSite?.DeclaringType?.Namespace))
                || (x.GetType() == typeof(SystemException) && Library(x.Message)))
            {
                return true;
            }
        }
        return false;
    }
}
