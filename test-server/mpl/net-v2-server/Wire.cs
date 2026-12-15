// Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

// rpcv2Cbor HTTP wire layer: routes POST
// /service/MPLTestServer/operation/{Operation}, validates the protocol
// headers, decodes the CBOR request body, dispatches to a handler, and encodes
// the CBOR response or a modeled error. Any exception escaping a handler
// becomes a modeled error so the server never leaks a bare HTTP error.

using System.Net;

namespace MplTestServer;

// One of the modeled TestServer errors: GenericServerError for framework
// failures (bad headers, unknown operation, malformed input, bad handle),
// MPLClientError for a failure raised by the Material Providers Library, and
// LibraryCrash when the MPL throws something that is not one of its errors.
internal sealed class ServerErrorException : Exception
{
    internal const string GenericType = "aws.cryptography.mpl.testserver#GenericServerError";
    internal const string MplType = "aws.cryptography.mpl.testserver#MPLClientError";
    internal const string CrashType = "aws.cryptography.mpl.testserver#LibraryCrash";

    internal string TypeId { get; }

    // MPLClientError's collectedErrors, or null when the error collected none.
    internal List<string> CollectedErrors { get; }

    private ServerErrorException(string typeId, string message, List<string> collectedErrors = null)
        : base(message)
    {
        TypeId = typeId;
        CollectedErrors = collectedErrors;
    }

    internal static ServerErrorException Generic(string message) => new(GenericType, message);

    internal static ServerErrorException Mpl(string message) => new(MplType, message);

    // The MPL's own failure. A Dafny CollectionOfErrors, from the MPL or its
    // key store, also carries the message of each error it collected.
    internal static ServerErrorException Mpl(Exception e)
    {
        var collected = e switch
        {
            AWS.Cryptography.MaterialProviders.CollectionOfErrors c => c.list,
            AWS.Cryptography.KeyStore.CollectionOfErrors c => c.list,
            _ => null,
        };
        var messages = collected is { Count: > 0 } ? collected.Select(error => error.Message).ToList() : null;
        return new(MplType, e.Message, messages);
    }

    internal static ServerErrorException Crash(Exception thrown) => new(CrashType, $"{thrown.GetType().FullName}: {thrown.Message}");
}

internal sealed class WireServer : IDisposable
{
    private const string SmithyProtocol = "rpc-v2-cbor";
    private const string CborContentType = "application/cbor";
    private const string ServiceName = "MPLTestServer";

    private readonly HttpListener _listener = new();
    private readonly Handlers _handlers;
    private Task _acceptLoop = Task.CompletedTask;

    internal WireServer(int port, Handlers handlers)
    {
        _handlers = handlers;
        _listener.Prefixes.Add($"http://127.0.0.1:{port}/");
    }

    // Completes when the listener stops.
    internal Task AcceptLoop => _acceptLoop;

    internal void Start()
    {
        _listener.Start();
        _acceptLoop = Task.Run(AcceptLoopAsync);
    }

    public void Dispose() => _listener.Close();

    private async Task AcceptLoopAsync()
    {
        while (_listener.IsListening)
        {
            HttpListenerContext context;
            try
            {
                context = await _listener.GetContextAsync();
            }
            catch (HttpListenerException)
            {
                break;
            }
            catch (ObjectDisposedException)
            {
                break;
            }
            // Each request runs on a worker so parallel clients aren't serialized.
            _ = Task.Run(() => Handle(context));
        }
    }

    private void Handle(HttpListenerContext context)
    {
        var (status, body) = context.Request.Url?.AbsolutePath == "/control/mutant"
            ? SetMutant(context.Request)
            : Dispatch(context.Request);
        var response = context.Response;
        try
        {
            response.KeepAlive = true;
            response.StatusCode = status;
            response.Headers["smithy-protocol"] = SmithyProtocol;
            response.ContentType = CborContentType;
            // An explicit Content-Length keeps every response eligible for
            // HTTP/1.1 keep-alive (the generated Test_Client pools connections).
            response.ContentLength64 = body.Length;
            response.OutputStream.Write(body, 0, body.Length);
            response.Close();
        }
        catch (Exception)
        {
            response.Abort();
        }
    }

    // Answers POST /control/mutant: turns on the mutant whose id is the body. The mutation tool adds
    // TestServerMutant.MutantSwitch to its copy of the library, so this server finds it by name and has
    // no switch otherwise.
    private static (int Status, byte[] Body) SetMutant(HttpListenerRequest request)
    {
        var type = AppDomain.CurrentDomain.GetAssemblies()
            .Select(a => a.GetType("TestServerMutant.MutantSwitch"))
            .FirstOrDefault(t => t != null);
        if (type == null)
        {
            return (404, System.Text.Encoding.UTF8.GetBytes("this server has no mutant switch"));
        }
        using var reader = new StreamReader(request.InputStream);
        if (!int.TryParse(reader.ReadToEnd().Trim(), out var id))
        {
            return (400, System.Text.Encoding.UTF8.GetBytes("bad mutant id"));
        }
        type.GetMethod("Set")!.Invoke(null, new object[] { id });
        return (200, Array.Empty<byte>());
    }

    // Runs one operation and returns the HTTP status and CBOR body. Every
    // outcome is a modeled success response, a GenericServerError, an
    // MPLClientError, or a LibraryCrash.
    private (int Status, byte[] Body) Dispatch(HttpListenerRequest request)
    {
        try
        {
            return (200, DispatchOperation(request));
        }
        catch (ServerErrorException e)
        {
            return (400, Model.WriteError(e.TypeId, e.Message, e.CollectedErrors));
        }
        catch (Exception e)
        {
            return (400, Model.WriteError(ServerErrorException.GenericType, $"unexpected server error: {e.Message}"));
        }
    }

    private byte[] DispatchOperation(HttpListenerRequest request)
    {
        if (request.HttpMethod != "POST")
        {
            throw ServerErrorException.Generic($"unsupported method {request.HttpMethod}; expected POST");
        }
        var path = request.Url?.AbsolutePath ?? "";
        var parts = path.Trim('/').Split('/');
        if (parts.Length != 4 || parts[0] != "service" || parts[2] != "operation")
        {
            throw ServerErrorException.Generic($"unknown operation: {path}");
        }
        if (parts[1] != ServiceName)
        {
            throw ServerErrorException.Generic($"unknown service: {parts[1]}; expected {ServiceName}");
        }
        if (request.Headers["smithy-protocol"] != SmithyProtocol)
        {
            throw ServerErrorException.Generic($"missing or invalid smithy-protocol header; expected {SmithyProtocol}");
        }
        if (request.Headers["Content-Type"] != CborContentType)
        {
            throw ServerErrorException.Generic($"missing or invalid content-type; expected {CborContentType}");
        }
        using var buffer = new MemoryStream();
        request.InputStream.CopyTo(buffer);
        var payload = buffer.ToArray();

        return _handlers.Dispatch(parts[3], Model.ReadMap(payload));
    }
}
