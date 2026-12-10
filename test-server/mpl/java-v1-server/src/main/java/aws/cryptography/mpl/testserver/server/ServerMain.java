package aws.cryptography.mpl.testserver.server;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import software.amazon.cryptography.materialproviders.MaterialProviders;
import software.amazon.cryptography.materialproviders.model.CollectionOfErrors;
import software.amazon.cryptography.materialproviders.model.MaterialProvidersConfig;

/**
 * rpcv2Cbor HTTP Language_Server for the MPL TestServer. Binds loopback only:
 * unwrapped data keys cross this connection.
 */
public final class ServerMain {

  private static final String SERVICE = "MPLTestServer";
  private static final String PROTOCOL = "rpc-v2-cbor";
  private static final String CONTENT_TYPE = "application/cbor";
  private static final int DEFAULT_PORT = 8101;

  private final Operations operations;

  private ServerMain(Operations operations) {
    this.operations = operations;
  }

  public static void main(String[] args)
    throws IOException, InterruptedException {
    int port = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_PORT;
    MaterialProviders materialProviders = MaterialProviders
      .builder()
      .MaterialProvidersConfig(MaterialProvidersConfig.builder().build())
      .build();
    ServerMain server = new ServerMain(new Operations(materialProviders));

    HttpServer http = HttpServer.create(
      new InetSocketAddress("127.0.0.1", port),
      0
    );
    http.createContext("/", server::handle);
    http.setExecutor(Executors.newFixedThreadPool(4));
    http.start();
    System.out.println(
      "MPL TestServer (java) listening on http://127.0.0.1:" + port
    );
    Thread.currentThread().join();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try {
      byte[] body = exchange.getRequestBody().readAllBytes();
      try {
        String operation = route(exchange.getRequestURI().getPath());
        requireHeaders(exchange);
        ObjectNode response = operations.dispatch(operation, Cbor.decode(body));
        write(exchange, 200, Cbor.encode(response));
      } catch (ModeledError e) {
        writeError(exchange, e);
      } catch (RuntimeException e) {
        if (isMplError(e)) {
          writeError(
            exchange,
            ModeledError.mpl(messageOf(e), collectedErrors(e))
          );
        } else {
          writeError(exchange, ModeledError.crash(e));
        }
      } catch (Error e) {
        // For example a StackOverflowError.
        writeError(exchange, ModeledError.crash(e));
      }
    } finally {
      exchange.close();
    }
  }

  private static String route(String path) {
    String[] parts = path.split("/");
    if (
      parts.length != 5 ||
      !"service".equals(parts[1]) ||
      !"operation".equals(parts[3])
    ) {
      throw ModeledError.generic("unexpected path: " + path);
    }
    if (!SERVICE.equals(parts[2])) {
      throw ModeledError.generic(
        "unknown service: " + parts[2] + "; expected " + SERVICE
      );
    }
    return parts[4];
  }

  private static void requireHeaders(HttpExchange exchange) {
    String protocol = exchange.getRequestHeaders().getFirst("smithy-protocol");
    if (!PROTOCOL.equals(protocol)) {
      throw ModeledError.generic(
        "missing or invalid smithy-protocol header; expected " + PROTOCOL
      );
    }
    String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
    if (!CONTENT_TYPE.equals(contentType)) {
      throw ModeledError.generic(
        "missing or invalid content-type; expected " + CONTENT_TYPE
      );
    }
  }

  private static void write(HttpExchange exchange, int status, byte[] body)
    throws IOException {
    exchange.getResponseHeaders().set("smithy-protocol", PROTOCOL);
    exchange.getResponseHeaders().set("Content-Type", CONTENT_TYPE);
    exchange.sendResponseHeaders(status, body.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(body);
    }
  }

  private static void writeError(HttpExchange exchange, ModeledError error)
    throws IOException {
    ObjectNode body = Cbor.object();
    body.put("__type", error.typeId());
    body.put("message", error.getMessage() == null ? "" : error.getMessage());
    if (error.collectedErrors != null) {
      Cbor.putStringList(body, "collectedErrors", error.collectedErrors);
    }
    write(exchange, 400, Cbor.encode(body));
  }

  /**
   * The messages of the errors in a Dafny CollectionOfErrors, from the MPL or
   * its key store, or null for any other error or an empty collection.
   */
  private static List<String> collectedErrors(RuntimeException e) {
    List<RuntimeException> collected;
    if (e instanceof CollectionOfErrors) {
      collected = ((CollectionOfErrors) e).list();
    } else if (
      e instanceof
      software.amazon.cryptography.keystore.model.CollectionOfErrors
    ) {
      collected =
        ((software.amazon.cryptography.keystore.model.CollectionOfErrors) e).list();
    } else {
      return null;
    }
    if (collected == null || collected.isEmpty()) {
      return null;
    }
    List<String> messages = new ArrayList<>();
    for (RuntimeException error : collected) {
      messages.add(messageOf(error));
    }
    return messages;
  }

  /**
   * Whether the MPL raised this on purpose: one of its own exceptions, an AWS
   * SDK exception from a client it called, or an IllegalArgumentException from
   * one of its input builders. Anything else, such as a NullPointerException or
   * a ClassCastException in the Dafny-generated code, is a crash.
   */
  private static boolean isMplError(RuntimeException e) {
    String type = e.getClass().getName();
    if (
      type.startsWith("software.amazon.cryptography.") ||
      type.startsWith("software.amazon.awssdk.")
    ) {
      return true;
    }
    if (!(e instanceof IllegalArgumentException)) {
      return false;
    }
    StackTraceElement[] stack = e.getStackTrace();
    if (stack.length == 0) {
      return false;
    }
    // Dafny-generated classes sit in *_Compile packages or under .internaldafny.
    String thrower = stack[0].getClassName();
    return (
      thrower.startsWith("software.amazon.cryptography.") &&
      !thrower.contains(".internaldafny.")
    );
  }

  private static String messageOf(RuntimeException e) {
    return e.getMessage() == null ? e.toString() : e.getMessage();
  }
}
