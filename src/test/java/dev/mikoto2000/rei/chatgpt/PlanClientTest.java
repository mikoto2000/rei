package dev.mikoto2000.rei.chatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 計画クライアントの結果と状態の契約を検証するテスト。 */
class PlanClientTest {
  /** 利用できないモデル一覧を受け付けないことを確認する。 */
  @Test
  void ownAccountLeaseIsInvalidatedByLogoutGenerationAndRejectsUnavailableModels() {
    PlanTransport transport = (u, m, h, b, t, c) -> PlanOAuthTest.reply(200, MODELS);
    var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
    var lease = client.lease("default", "allowed");
    assertTrue(lease.valid().getAsBoolean());
    assertEquals("access-secret", lease.tokens().accessToken());
    assertFalse(lease.toString().contains("access-secret"));
    client.stop("default");
    assertFalse(lease.valid().getAsBoolean());
    assertEquals(
        ChatGptException.Code.MODEL_UNAVAILABLE,
        assertThrows(ChatGptException.class, () -> client.lease("default", "unknown")).code());
  }

  /** ChatGPTとの連携で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void explicitHistoryUsesOnlySupportedInputAndNoServerContinuation() {
    PlanTransport transport =
        (u, m, h, b, t, c) -> {
          if (m.equals("GET")) return PlanOAuthTest.reply(200, MODELS);
          var body = parse(b);
          assertFalse(body.has("previous_response_id"));
          assertFalse(body.has("conversation"));
          assertEquals(3, body.path("input").size());
          assertEquals("assistant", body.at("/input/1/role").asText());
          assertEquals("previous answer", body.at("/input/1/content").asText());
          return new PlanTransport.Response(
              200,
              PlanSseAssemblerTest.stream(
                  PlanSseAssemblerTest.event("response.completed", PlanSseAssemblerTest.COMPLETED)),
              "req",
              "text/event-stream");
        };
    var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
    var history =
        List.of(
            new PlanClient.Input("user", "task"),
            new PlanClient.Input("assistant", "previous answer"),
            new PlanClient.Input("user", "repair"));
    assertEquals(
        "hello",
        client
            .inferHistory(
                "default",
                "allowed",
                "instructions",
                history,
                Duration.ofSeconds(1),
                262144,
                1048576,
                () -> false,
                () -> {})
            .text());
    assertThrows(
        IllegalArgumentException.class,
        () -> new PlanClient.Input("system", "injected instructions"));
  }

  @Test
  void fixedInferenceUsesPinnedRegistrationAndStartsOnlyInsideTheGuard() {
    var posts = new AtomicInteger();
    var encoded = new java.util.concurrent.atomic.AtomicReference<byte[]>();
    PlanTransport.Guarded transport =
        new PlanTransport.Guarded() {
          @Override
          public PlanTransport.Response send(
              java.net.URI uri,
              String method,
              java.util.Map<String, String> headers,
              byte[] body,
              Duration timeout,
              java.util.function.BooleanSupplier cancelled) {
            assertEquals("GET", method);
            return PlanOAuthTest.reply(200, MODELS);
          }

          @Override
          public PlanTransport.Response sendGuarded(
              java.net.URI uri,
              String method,
              java.util.Map<String, String> headers,
              byte[] body,
              Duration timeout,
              java.util.function.BooleanSupplier cancelled,
              java.util.function.Consumer<Runnable> guard) {
            assertEquals("POST", method);
            guard.accept(() -> {
              encoded.set(body.clone());
              posts.incrementAndGet();
            });
            return new PlanTransport.Response(
                200,
                PlanSseAssemblerTest.stream(
                    PlanSseAssemblerTest.event(
                        "response.completed", PlanSseAssemblerTest.COMPLETED)),
                "request",
                "text/event-stream");
          }
        };
    var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
    var registration = client.registration("default");
    client.models("default", registration);
    var fixed =
        PlanClient.fixRequest(
            "default",
            registration,
            "allowed",
            "instructions",
            List.of(new PlanClient.Input("user", "fixed material")),
            4096);
    assertThrows(
        IllegalStateException.class,
        () ->
            client.inferFixed(
                fixed,
                Duration.ofSeconds(5),
                65536,
                () -> false,
                start -> {
                  throw new IllegalStateException("claim denied");
                }));
    assertEquals(0, posts.get());
    assertEquals(
        "hello",
        client.inferFixed(fixed, Duration.ofSeconds(5), 65536, () -> false, Runnable::run).text());
    assertEquals(1, posts.get());
    assertEquals("fixed material", parse(encoded.get()).at("/input/0/content").asText());
    var wrong =
        PlanClient.fixRequest(
            "default",
            "old-registration",
            "allowed",
            "instructions",
            List.of(new PlanClient.Input("user", "fixed material")),
            4096);
    assertEquals(
        ChatGptException.Code.AUTH_REQUIRED,
        assertThrows(
                ChatGptException.class,
                () ->
                    client.inferFixed(
                        wrong, Duration.ofSeconds(5), 65536, () -> false, Runnable::run))
            .code());
    assertEquals(1, posts.get());
  }

  @Test
  void failedDispatchGuardPreventsTheInferencePost() {
    var posts = new AtomicInteger();
    PlanTransport transport =
        (uri, method, headers, body, timeout, stopped) -> {
          if (method.equals("GET")) return PlanOAuthTest.reply(200, MODELS);
          posts.incrementAndGet();
          throw new AssertionError("A rejected operation reached the transport");
        };
    var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
    var denied = new IllegalStateException("fixture dispatch declined");
    assertEquals(
        denied,
        assertThrows(
            IllegalStateException.class,
            () ->
                client.infer(
                    "default",
                    "allowed",
                    "approved instructions",
                    "approved snapshot",
                    Duration.ofSeconds(5),
                    262144,
                    1048576,
                    () -> false,
                    () -> {
                      throw denied;
                    })));
    assertEquals(0, posts.get());
  }

  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path root;

  /** {@code oauth} の条件を再現するための補助情報を返す。 */
  PlanOAuth oauth(PlanTransport transport) {
    var store = new ProtectedCredentialStore(root, ProtectedCredentialStoreTest.TEST_PROTECTION);
    store.locked(s -> {
      s.save("default", ProtectedCredentialStoreTest.tokens("access-secret", "refresh-secret"));
      return null;
    });
    return new PlanOAuth(store, transport, (i, c, n) -> null, Clock.systemUTC());
  }

  /** 検証用に、受け取った入力を解釈し、機能内で扱える情報へ変換する。 */
  static com.fasterxml.jackson.databind.JsonNode parse(byte[] bytes) {
    try {
      return new com.fasterxml.jackson.databind.ObjectMapper().readTree(bytes);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  /** 検証に使うモデル一覧。 */
  static final String MODELS =
      "{\"models\":[{\"slug\":\"hidden\",\"display_name\":\"Hidden\",\"visibility\":\"hidden\"},{\"slug\":\"allowed\",\"display_name\":\"Allowed\",\"visibility\":\"list\"}]}";

  /** 利用可能な項目について、表示対象モデル一覧を保持することを確認する。 */
  @Test
  void catalogPreservesVisibleModelsAndRefreshes() {
    var calls = new AtomicInteger();
    PlanTransport transport =
        (u, m, h, b, t, c) -> {
          calls.incrementAndGet();
          assertEquals("Bearer access-secret", h.get("Authorization"));
          return PlanOAuthTest.reply(200, MODELS);
        };
    var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
    assertEquals(
        List.of(new PlanClient.Model("allowed", "Allowed")), client.models("default", false));
    client.models("default", false);
    assertEquals(1, calls.get());
    client.models("default", true);
    assertEquals(2, calls.get());
  }

  /** ChatGPTとの連携で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void delegationDiscoveryUsesOnlyTheCurrentRegistrationCacheOffline() {
    var calls = new AtomicInteger();
    PlanTransport transport =
        (uri, method, headers, body, timeout, cancelled) -> {
          assertEquals("GET", method);
          calls.incrementAndGet();
          return PlanOAuthTest.reply(200, MODELS);
        };
    var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
    assertEquals("UNVERIFIED", client.discover("default", false, true).state());
    assertEquals(0, calls.get());
    assertEquals(List.of("allowed"), client.discover("default", false, false).models());
    assertEquals("CACHE", client.discover("default", false, true).source());
    assertEquals("CACHE", client.discover("default", false, false).source());
    assertEquals(1, calls.get());
    assertEquals("RUNTIME_METADATA", client.discover("default", true, false).source());
    assertEquals(2, calls.get());
  }

  @Test
  void unknownModelNeverSendsInference() {
    AtomicInteger calls = new AtomicInteger();
    PlanTransport transport =
        (u, m, h, b, t, c) -> {
          calls.incrementAndGet();
          return PlanOAuthTest.reply(200, MODELS);
        };
    var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
    assertEquals(
        ChatGptException.Code.MODEL_UNAVAILABLE,
        assertThrows(
                ChatGptException.class,
                () ->
                    client.infer(
                        "default",
                        "bad",
                        "instructions",
                        "task",
                        Duration.ofSeconds(1),
                        262144,
                        1048576,
                        () -> false))
            .code());
    assertEquals(1, calls.get());
  }

  /** ChatGPTとの連携で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void responsesBodyContainsOnlyAllowedParameters() {
    PlanTransport transport =
        (u, m, h, b, t, c) -> {
          if (m.equals("GET")) return PlanOAuthTest.reply(200, MODELS);
          var node = parse(b);
          Set<String> fields = new HashSet<>();
          node.fieldNames().forEachRemaining(fields::add);
          assertEquals(Set.of("model", "instructions", "input", "store", "stream"), fields);
          assertFalse(node.get("store").asBoolean());
          assertTrue(node.get("stream").asBoolean());
          return new PlanTransport.Response(
              200,
              PlanSseAssemblerTest.stream(
                  PlanSseAssemblerTest.event("response.completed", PlanSseAssemblerTest.COMPLETED)),
              "req",
              "text/event-stream");
        };
    var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
    assertEquals(
        "hello",
        client
            .infer(
                "default",
                "allowed",
                "instructions",
                "task",
                Duration.ofSeconds(1),
                262144,
                1048576,
                () -> false)
            .text());
  }

  /** ChatGPTとの連携で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void admissionErrorsAreSanitizedAndClassified() {
    for (int status : new int[] {401, 403, 429, 503}) {
      PlanTransport transport =
          (u, m, h, b, t, c) ->
              PlanOAuthTest.reply(status, "{\"detail\":\"Authorization: Bearer access-secret\"}");
      var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
      var error = assertThrows(ChatGptException.class, () -> client.models("default", true));
      assertFalse(error.toString().contains("secret"));
      assertNull(error.getCause());
      assertEquals(
          status == 401
              ? ChatGptException.Code.AUTH_INVALID
              : status == 403
                  ? ChatGptException.Code.PERMISSION_DENIED
                  : status == 429
                      ? ChatGptException.Code.USAGE_LIMIT
                      : ChatGptException.Code.ROUTE_UNAVAILABLE,
          error.code());
    }
  }

  /** ChatGPTとの連携で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void emptyCatalogIsValidAndMalformedCatalogFails() {
    PlanTransport empty = (u, m, h, b, t, c) -> PlanOAuthTest.reply(200, "{\"models\":[]}");
    assertTrue(
        new PlanClient(oauth(empty), empty, Clock.systemUTC()).models("default", false).isEmpty());
    PlanTransport bad = (u, m, h, b, t, c) -> PlanOAuthTest.reply(200, "{\"data\":[]}");
    assertThrows(
        ChatGptException.class,
        () -> new PlanClient(oauth(bad), bad, Clock.systemUTC()).models("default", true));
  }

  /** 上限確認済みを送信することを確認する。 */
  @Test
  void sendLimitIsCheckedBeforeInference() {
    AtomicInteger calls = new AtomicInteger();
    PlanTransport transport =
        (u, m, h, b, t, c) -> {
          calls.incrementAndGet();
          return PlanOAuthTest.reply(200, MODELS);
        };
    var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
    assertEquals(
        ChatGptException.Code.SEND_LIMIT,
        assertThrows(
                ChatGptException.class,
                () ->
                    client.infer(
                        "default",
                        "allowed",
                        "instructions",
                        "task",
                        Duration.ofSeconds(1),
                        1,
                        1048576,
                        () -> false))
            .code());
    assertEquals(1, calls.get());
  }

  /** ChatGPTとの連携の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void cancelledProbeDoesNotStart() {
    PlanTransport transport =
        (u, m, h, b, t, c) -> {
          throw new AssertionError();
        };
    var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
    assertEquals(
        ChatGptException.Code.CANCELLED,
        assertThrows(
                ChatGptException.class,
                () ->
                    client.infer(
                        "default",
                        "allowed",
                        "instructions",
                        "task",
                        Duration.ofSeconds(1),
                        262144,
                        1048576,
                        () -> true))
            .code());
  }

  /** 大きすぎるHTTP通信エラー一覧について、状態を維持することを確認する。 */
  @Test
  void oversizedHttpErrorsKeepStatusInsteadOfReceiveLimit() {
    for (int status : new int[] {401, 403, 429, 500, 503}) {
      PlanTransport transport =
          (u, m, h, b, t, c) ->
              PlanOAuthTest.reply(
                  status, "{\"detail\":\"access-secret" + "x".repeat(262144) + "\"}");
      var error =
          assertThrows(
              ChatGptException.class,
              () ->
                  new PlanClient(oauth(transport), transport, Clock.systemUTC())
                      .models("default", true));
      assertEquals(
          status == 500 ? ChatGptException.Code.TRANSPORT : PlanSseAssembler.classify("", status),
          error.code());
      assertFalse(error.toString().contains("access-secret"));
    }
  }

  /** ChatGPTとの連携で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void incorrectContentTypeIsProtocolEvenForOversizedBody() {
    PlanTransport transport =
        (u, m, h, b, t, c) ->
            new PlanTransport.Response(
                200,
                new java.io.ByteArrayInputStream("x".repeat(262145).getBytes()),
                "secret-request",
                "text/html");
    assertEquals(
        ChatGptException.Code.PROTOCOL,
        assertThrows(
                ChatGptException.class,
                () ->
                    new PlanClient(oauth(transport), transport, Clock.systemUTC())
                        .models("default", true))
            .code());
  }

  /** ChatGPTとの連携で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void catalogBoundariesCountUtf8BytesAndExposeOnlyObservedMetadata() {
    String base = MODELS.replace("Allowed", "日本語");
    base =
        base.substring(0, base.length() - 1)
            + ",\"ignored_metadata\":\""
            + "x".repeat(300000)
            + "\"}";
    int baseBytes = base.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    for (int size : new int[] {baseBytes, 1048576, 2097151, 2097152, 2097153}) {
      String body = base + " ".repeat(size - baseBytes);
      PlanTransport transport =
          (u, m, h, b, t, c) -> {
            assertEquals("https://api.openai.com/v1/models", u.toString());
            assertEquals("GET", m);
            assertEquals("application/json", h.get("Accept"));
            return PlanOAuthTest.reply(200, body);
          };
      var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
      if (size <= 2097152) assertEquals("日本語", client.models("default", true).getFirst().name());
      else {
        var error = assertThrows(ChatGptException.class, () -> client.models("default", true));
        assertEquals(ChatGptException.Code.RECEIVE_LIMIT, error.code());
        assertTrue(error.getMessage().contains("operation=models, httpStatus=200"));
        assertTrue(error.getMessage().contains("receivedBytes=2097153, receiveLimitBytes=2097152"));
        assertTrue(error.getMessage().contains("bodyTruncated=true"));
        assertFalse(error.getMessage().contains("日本語"));
      }
    }
  }

  /** API分類を維持することを確認する。 */
  @Test
  void responseAdmissionHasSeparateBoundedErrorReadAndKeepsApiClassification() {
    for (String errorBody :
        new String[] {
          "{\"error\":{\"code\":\"subscription_sharing_usage_unavailable\",\"message\":\"access-secret"
              + " refresh-secret id-secret\"}}",
          "{\"detail\":\"" + "x".repeat(65537) + "\"}"
        }) {
      PlanTransport transport =
          (u, m, h, b, t, c) ->
              m.equals("GET")
                  ? PlanOAuthTest.reply(200, MODELS)
                  : PlanOAuthTest.reply(429, errorBody);
      var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
      var error =
          assertThrows(
              ChatGptException.class,
              () ->
                  client.infer(
                      "default",
                      "allowed",
                      "instructions",
                      "task",
                      Duration.ofSeconds(5),
                      262144,
                      1048576,
                      () -> false));
      assertEquals(
          errorBody.length() > 65536
              ? ChatGptException.Code.USAGE_LIMIT
              : ChatGptException.Code.USAGE_UNAVAILABLE,
          error.code());
      assertTrue(error.getMessage().contains("operation=responses, httpStatus=429"));
      assertTrue(error.getMessage().contains("receiveLimitBytes=65536"));
      assertFalse(error.toString().contains("secret"));
      assertNull(error.getCause());
      if (errorBody.length() <= 65536)
        assertTrue(
            error.getMessage().contains("apiErrorCode=subscription_sharing_usage_unavailable"));
    }
  }

  /** ChatGPTとの連携で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void malformedJsonAndEncodedOrMissingMediaTypeFailSafely() {
    for (String body : new String[] {"{", MODELS + " {}"}) {
      PlanTransport transport = (u, m, h, b, t, c) -> PlanOAuthTest.reply(200, body);
      assertEquals(
          ChatGptException.Code.PROTOCOL,
          assertThrows(
                  ChatGptException.class,
                  () ->
                      new PlanClient(oauth(transport), transport, Clock.systemUTC())
                          .models("default", true))
              .code());
    }
    for (String type : new String[] {"", "application/json-access-secret", "text/event-stream"}) {
      PlanTransport transport =
          (u, m, h, b, t, c) ->
              new PlanTransport.Response(
                  200, new java.io.ByteArrayInputStream(MODELS.getBytes()), "request-secret", type);
      var error =
          assertThrows(
              ChatGptException.class,
              () ->
                  new PlanClient(oauth(transport), transport, Clock.systemUTC())
                      .models("default", true));
      assertEquals(ChatGptException.Code.PROTOCOL, error.code());
      assertFalse(error.toString().contains("secret"));
      assertFalse(error.toString().contains("receivedBytes="));
    }
    PlanTransport encoded =
        (u, m, h, b, t, c) ->
            new PlanTransport.Response(
                200,
                new java.io.ByteArrayInputStream(MODELS.getBytes()),
                null,
                "application/json",
                "gzip");
    assertEquals(
        ChatGptException.Code.PROTOCOL,
        assertThrows(
                ChatGptException.class,
                () ->
                    new PlanClient(oauth(encoded), encoded, Clock.systemUTC())
                        .models("default", true))
            .code());
  }

  /** ChatGPTとの連携で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void statusMasksRegistrationAndSubjectWithoutNetwork() {
    PlanTransport transport =
        (u, m, h, b, t, c) -> {
          throw new AssertionError("No HTTP for status");
        };
    var oauth = oauth(transport);
    String status = oauth.status().getFirst();
    assertTrue(status.contains("ChatGPT plan authorized"));
    assertFalse(status.contains("oaiapp_test"));
    assertFalse(status.contains("access-secret"));
    assertFalse(status.contains("refresh-secret"));
    assertTrue(status.contains("[masked]"));
    assertEquals(java.util.Set.of("default"), oauth.authorizedAccounts());
  }

  /** ChatGPTとの連携で、秘密情報の保護と利用範囲が契約に従うことを確認する。 */
  @Test
  void receiveLimitBeforeModelsIdentifiesOAuthRefreshWithoutClearingCredentials() {
    var store = new ProtectedCredentialStore(root, ProtectedCredentialStoreTest.TEST_PROTECTION);
    store.locked(s -> {
      s.save(
          "default",
          new TokenSet(
              "oaiapp_test",
              "subject",
              null,
              "id-secret",
              "expired-secret",
              "refresh-secret",
              Set.of("chatgpt.tokens.use.direct"),
              0));
      return null;
    });
    PlanTransport transport =
        (u, m, h, b, t, c) -> {
          assertTrue(u.getPath().endsWith("/oauth/token"));
          return PlanOAuthTest.reply(200, "x".repeat(65537));
        };
    var oauth = new PlanOAuth(store, transport, (i, c, n) -> null, Clock.systemUTC());
    var error =
        assertThrows(
            ChatGptException.class,
            () -> new PlanClient(oauth, transport, Clock.systemUTC()).models("default", true));
    assertEquals(ChatGptException.Code.RECEIVE_LIMIT, error.code());
    assertTrue(error.getMessage().contains("operation=oauth-token"));
    assertTrue(error.getMessage().contains("receivedBytes=65537, receiveLimitBytes=65536"));
    assertFalse(error.toString().contains("secret"));
    assertEquals("refresh-secret", store.locked(s -> s.load("default")).refreshToken());
  }

  /** ChatGPTとの連携で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void twoMiBCatalogLimitDoesNotRelaxHttpErrorOrSseLimits() {
    String apiError = "{\"error\":{\"code\":\"subscription_sharing_usage_unavailable\"}}";
    for (int size : new int[] {65536, 65537}) {
      PlanTransport transport =
          (u, m, h, b, t, c) ->
              PlanOAuthTest.reply(503, apiError + " ".repeat(size - apiError.length()));
      var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
      var error = assertThrows(ChatGptException.class, () -> client.models("default", true));
      assertEquals(
          size == 65536
              ? ChatGptException.Code.USAGE_UNAVAILABLE
              : ChatGptException.Code.ROUTE_UNAVAILABLE,
          error.code());
      assertTrue(
          error.getMessage().contains("receivedBytes=" + size + ", receiveLimitBytes=65536"));
    }
    String terminal =
        PlanSseAssemblerTest.event("response.completed", PlanSseAssemblerTest.COMPLETED);
    for (String contentType : new String[] {"text/event-stream", ""}) {
      for (int size : new int[] {1048576, 1048577}) {
        int padding = size - terminal.length();
        String sse = ":\n".repeat(padding / 2) + (padding % 2 == 0 ? "" : "\n") + terminal;
        PlanTransport transport =
            (u, m, h, b, t, c) ->
                m.equals("GET")
                    ? PlanOAuthTest.reply(200, MODELS)
                    : new PlanTransport.Response(
                        200, PlanSseAssemblerTest.stream(sse), "mock-request", contentType);
        var client = new PlanClient(oauth(transport), transport, Clock.systemUTC());
        if (size == 1048576)
          assertEquals(
              "hello",
              client
                  .infer(
                      "default",
                      "allowed",
                      "instructions",
                      "task",
                      Duration.ofSeconds(10),
                      262144,
                      1048576,
                      () -> false)
                  .text());
        else
          assertEquals(
              ChatGptException.Code.RECEIVE_LIMIT,
              assertThrows(
                      ChatGptException.class,
                      () ->
                          client.infer(
                              "default",
                              "allowed",
                              "instructions",
                              "task",
                              Duration.ofSeconds(10),
                              262144,
                              1048576,
                              () -> false))
                  .code());
      }
    }
  }

  /** 未指定応答一覧メディア種別引き続きについて、検証済み終端イベント配信を必要とすることを確認する。 */
  @Test
  void missingResponsesMediaTypeStillRequiresValidatedTerminalSse() {
    for (String header : new String[] {"", "   "}) {
      PlanTransport transport =
          (u, m, h, b, t, c) ->
              m.equals("GET")
                  ? PlanOAuthTest.reply(200, MODELS)
                  : new PlanTransport.Response(
                      200,
                      PlanSseAssemblerTest.stream(
                          ":heartbeat\n\n"
                              + PlanSseAssemblerTest.event(
                                  "response.completed", PlanSseAssemblerTest.COMPLETED)),
                      null,
                      header);
      var result =
          new PlanClient(oauth(transport), transport, Clock.systemUTC())
              .infer(
                  "default",
                  "allowed",
                  "instructions",
                  "task",
                  Duration.ofSeconds(5),
                  262144,
                  1048576,
                  () -> false);
      assertEquals(PlanSseAssembler.State.COMPLETED, result.state());
      assertEquals("hello", result.text());
      assertEquals(17, result.totalTokens());
    }
  }

  /** ChatGPTとの連携で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void missingMediaTypeDoesNotConvertFailedOrPartialStreamToSuccess() {
    for (String type :
        new String[] {"response.failed", "response.incomplete", "response.output_text.delta"}) {
      String response = "{\"error\":{\"code\":\"subscription_sharing_usage_limit_exceeded\"}}";
      PlanTransport transport =
          (u, m, h, b, t, c) ->
              m.equals("GET")
                  ? PlanOAuthTest.reply(200, MODELS)
                  : new PlanTransport.Response(
                      200,
                      PlanSseAssemblerTest.stream(
                          type.equals("response.output_text.delta")
                              ? PlanSseAssemblerTest.delta("partial")
                              : PlanSseAssemblerTest.event(type, response)),
                      null,
                      "");
      var result =
          new PlanClient(oauth(transport), transport, Clock.systemUTC())
              .infer(
                  "default",
                  "allowed",
                  "instructions",
                  "task",
                  Duration.ofSeconds(5),
                  262144,
                  1048576,
                  () -> false);
      assertNotEquals(PlanSseAssembler.State.COMPLETED, result.state());
      assertEquals("", result.text());
      if (type.equals("response.failed"))
        assertEquals(ChatGptException.Code.USAGE_LIMIT, result.error());
    }
  }

  /** 未指定メディア種別について、以外イベント配信を受け付けないことを確認する。 */
  @Test
  void missingMediaTypeRejectsNonSseWithoutLeakingBodyAndReportsObservedBytes() {
    for (String body :
        new String[] {
          "",
          "{\"secret\":\"access-secret\"}\n",
          "<html>access-secret</html>\n",
          "data: not-json-access-secret\n\n",
          ":heartbeat\n\n"
        }) {
      PlanTransport transport =
          (u, m, h, b, t, c) ->
              m.equals("GET")
                  ? PlanOAuthTest.reply(200, MODELS)
                  : new PlanTransport.Response(
                      200, PlanSseAssemblerTest.stream(body), "request-secret", "");
      var error =
          assertThrows(
              ChatGptException.class,
              () ->
                  new PlanClient(oauth(transport), transport, Clock.systemUTC())
                      .infer(
                          "default",
                          "allowed",
                          "instructions",
                          "task",
                          Duration.ofSeconds(5),
                          262144,
                          1048576,
                          () -> false));
      assertEquals(ChatGptException.Code.PROTOCOL, error.code());
      assertTrue(
          error
              .getMessage()
              .contains(
                  "operation=responses, httpStatus=200, contentType=missing, receivedBytes="));
      assertFalse(error.toString().contains("secret"));
    }
  }

  /** ChatGPTとの連携で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void explicitWrongMediaTypeAndEncodedMissingTypeStayRejectedBeforeBodyRead() {
    for (String type :
        new String[] {"text/html", "application/json", "text/event-stream-untrusted"}) {
      PlanTransport transport =
          (u, m, h, b, t, c) ->
              m.equals("GET")
                  ? PlanOAuthTest.reply(200, MODELS)
                  : new PlanTransport.Response(
                      200,
                      PlanSseAssemblerTest.stream(
                          PlanSseAssemblerTest.event(
                              "response.completed", PlanSseAssemblerTest.COMPLETED)),
                      null,
                      type);
      var error =
          assertThrows(
              ChatGptException.class,
              () ->
                  new PlanClient(oauth(transport), transport, Clock.systemUTC())
                      .infer(
                          "default",
                          "allowed",
                          "instructions",
                          "task",
                          Duration.ofSeconds(5),
                          262144,
                          1048576,
                          () -> false));
      assertEquals(ChatGptException.Code.PROTOCOL, error.code());
      assertFalse(error.getMessage().contains("receivedBytes="));
    }
    PlanTransport encoded =
        (u, m, h, b, t, c) ->
            m.equals("GET")
                ? PlanOAuthTest.reply(200, MODELS)
                : new PlanTransport.Response(
                    200, PlanSseAssemblerTest.stream(""), null, "", "gzip");
    assertEquals(
        ChatGptException.Code.PROTOCOL,
        assertThrows(
                ChatGptException.class,
                () ->
                    new PlanClient(oauth(encoded), encoded, Clock.systemUTC())
                        .infer(
                            "default",
                            "allowed",
                            "instructions",
                            "task",
                            Duration.ofSeconds(5),
                            262144,
                            1048576,
                            () -> false))
            .code());
  }
}
