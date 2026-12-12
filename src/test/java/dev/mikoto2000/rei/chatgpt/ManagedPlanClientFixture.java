package dev.mikoto2000.rei.chatgpt;

import dev.mikoto2000.rei.toolcontract.PlanDispatchOwnership;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** A registered Plan client with fixture credentials, catalog and guarded wire bytes. */
public final class ManagedPlanClientFixture {
  private ManagedPlanClientFixture() {}

  public static PlanClient create(
      Path root, Clock clock, PlanDispatchOwnership ownership, Consumer<byte[]> capture) {
    var store = new ProtectedCredentialStore(root, ProtectedCredentialStoreTest.TEST_PROTECTION);
    store.locked(s -> {
      s.save("default", ProtectedCredentialStoreTest.tokens("mock-access", "mock-refresh"));
      return null;
    });
    PlanTransport.Guarded transport =
        new PlanTransport.Guarded() {
          @Override
          public Response send(
              URI uri,
              String method,
              Map<String, String> headers,
              byte[] body,
              Duration timeout,
              BooleanSupplier cancelled) {
            if (!uri.getPath().equals("/v1/models"))
              throw new AssertionError("Only guarded requests can dispatch inference");
            return response(PlanClientTest.MODELS, "application/json");
          }

          @Override
          public Response sendGuarded(
              URI uri,
              String method,
              Map<String, String> headers,
              byte[] body,
              Duration timeout,
              BooleanSupplier cancelled,
              Consumer<Runnable> handoff) {
            if (!uri.getPath().equals("/v1/responses")
                || !"POST".equals(method)
                || !"Bearer mock-access".equals(headers.get("Authorization")))
              throw new AssertionError("Unexpected Plan transport request");
            handoff.accept(() -> capture.accept(body.clone()));
            String stream =
                PlanSseAssemblerTest.delta("Fixture result")
                    + PlanSseAssemblerTest.event(
                        "response.completed", PlanSseAssemblerTest.EMPTY_COMPLETED);
            return response(stream, "text/event-stream");
          }
        };
    var client =
        new PlanClient(
            new PlanOAuth(store, transport, (i, c, n) -> null, clock),
            transport,
            clock,
            1,
            ownership);
    client.models("default", true);
    return client;
  }

  /** Invalidate only the local test registration, as after token removal on logout. */
  public static void clearFixtureTokens(Path root) {
    var store = new ProtectedCredentialStore(root, ProtectedCredentialStoreTest.TEST_PROTECTION);
    store.locked(s -> {
      s.save("default", s.load("default").withoutTokens());
      return null;
    });
  }

  /** Redirects only the fixture client's whitelisted endpoints to a loopback HTTP server. */
  public static PlanClient loopback(
      Path root, Clock clock, PlanDispatchOwnership ownership, int port) {
    var store = new ProtectedCredentialStore(root, ProtectedCredentialStoreTest.TEST_PROTECTION);
    store.locked(s -> {
      s.save("default", ProtectedCredentialStoreTest.tokens("mock-access", "mock-refresh"));
      return null;
    });
    PlanTransport.Guarded transport =
        new PlanTransport.Guarded() {
          private final PlanTransport.Http http = new PlanTransport.Http();

          @Override
          public Response send(
              URI uri,
              String method,
              Map<String, String> headers,
              byte[] body,
              Duration timeout,
              BooleanSupplier cancelled) {
            return sendGuarded(uri, method, headers, body, timeout, cancelled, Runnable::run);
          }

          @Override
          public Response sendGuarded(
              URI uri,
              String method,
              Map<String, String> headers,
              byte[] body,
              Duration timeout,
              BooleanSupplier cancelled,
              Consumer<Runnable> handoff) {
            if (!java.util.Set.of("/v1/models", "/v1/responses").contains(uri.getPath()))
              throw new AssertionError("Unexpected fixture request");
            URI target = URI.create("http://127.0.0.1:" + port + uri.getPath());
            return http.sendGuarded(target, method, headers, body, timeout, cancelled, handoff);
          }
        };
    return new PlanClient(
        new PlanOAuth(store, transport, (i, c, n) -> null, clock), transport, clock, 1, ownership);
  }

  public static String stream(String text) {
    String encoded =
        tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(text);
    return PlanSseAssemblerTest.delta(encoded.substring(1, encoded.length() - 1))
        + PlanSseAssemblerTest.event("response.completed", PlanSseAssemblerTest.EMPTY_COMPLETED);
  }

  private static PlanTransport.Response response(String body, String type) {
    return new PlanTransport.Response(
        200, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)), null, type);
  }
}
