package dev.mikoto2000.rei.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.api.client.auth.oauth2.RefreshTokenRequest;
import com.google.api.client.auth.oauth2.TokenResponseException;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Axis;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Diagnostic;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Limit;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Stage;
import dev.mikoto2000.rei.tooldelivery.FileReadContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;

/** ツールイベント完了時の処理Decoratorの結果と状態の契約を検証するテスト。 */
class ToolEventCallbackDecoratorTest {

  /** Google のトークン拒否を、レスポンス本文を公開せず再認可の案内にする。 */
  @Test
  void calendarTokenRejectionStopsTheToolAndReportsReauthorization() {
    var response =
        new MockLowLevelHttpResponse()
            .setStatusCode(400)
            .setContentType("application/json")
            .setContent(
                """
                {"error":"invalid_grant","error_description":"PRIVATE_PROVIDER_BODY"}
                """);
    var refresh =
        new RefreshTokenRequest(
            new MockHttpTransport.Builder().setLowLevelHttpResponse(response).build(),
            GsonFactory.getDefaultInstance(),
            new GenericUrl("https://oauth2.googleapis.com/token"),
            "test-token");
    var provider = assertThrows(TokenResponseException.class, refresh::execute);
    var failure = new IllegalStateException("PRIVATE_WRAPPER", provider);
    var callback = delegate("googleCalendarListEventsForDate", "unused");
    when(callback.call("{}")).thenThrow(failure);
    bus.subscribe(received::add);

    var decorated = new ToolEventCallbackDecorator(callback, factory, bus);
    assertSame(failure, assertThrows(IllegalStateException.class, () -> decorated.call("{}")));
    assertEquals(
        List.of(AgentEventType.TOOL_STARTED, AgentEventType.TOOL_FAILED),
        received.stream().map(AgentEvent::type).toList());
    var error = ((ToolFailedPayload) received.getLast().payload()).error();
    assertEquals("google_reauthorization_required", error.code());
    assertTrue(error.message().contains("/schedule auth"));
    assertTrue(!error.message().contains("PRIVATE"));
  }

  @Test
  void fileReadDiagnosticsKeepPagesAndVersionsWithoutSourceText() throws Exception {
    bus.subscribe(received::add);
    String input =
        """
        {"files":[{"path":"docs/教材.md","startLine":20,"endLine":80,"offset":7,
          "expectedVersion":"v1"},{"path":"docs/empty.md"}]}
        """;
    String result =
        """
        [{"path":"docs/教材.md","startLine":20,"endLine":22,"version":"v1",
          "content":["PRIVATE SOURCE","more","partial"],"truncated":true,
          "truncationReason":"RESULT_TOKEN_BUDGET","returnedBytes":40,
          "nextRead":{"path":"docs/教材.md","startLine":22,"endLine":80,
            "offset":9,"expectedVersion":"v1"}},
         {"path":"docs/empty.md","startLine":99,"endLine":200,"content":[],
          "truncated":false,"version":"v2"}]
        """;
    var callback = delegate("readMultiFile", result);
    when(callback.call(input)).thenReturn(result);
    assertEquals(result, new ToolEventCallbackDecorator(callback, factory, bus).call(input));
    var completed = (ToolCompletedPayload) received.get(1).payload();
    String summary = completed.resultSummary();
    assertTrue(!summary.contains("PRIVATE SOURCE"));
    var pages =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(summary.substring("[readMultiFile] ".length()));
    var page = pages.get(0);
    assertEquals("docs/教材.md", page.path("request").path("path").asText());
    assertEquals(20, page.path("request").path("startLine").asInt());
    assertEquals(80, page.path("request").path("endLine").asInt());
    assertEquals(7, page.path("request").path("offset").asInt());
    assertEquals("v1", page.path("returned").path("version").asText());
    assertEquals(22, page.path("returned").path("endLine").asInt());
    assertEquals(3, page.path("returned").path("lineCount").asInt());
    assertEquals("RESULT_TOKEN_BUDGET", page.path("returned").path("truncationReason").asText());
    assertEquals(22, page.path("nextRead").path("startLine").asInt());
    assertEquals(9, page.path("nextRead").path("offset").asInt());
    assertEquals("v1", page.path("nextRead").path("expectedVersion").asText());
    assertTrue(pages.get(1).path("returned").path("startLine").isNull());
    assertEquals(0, pages.get(1).path("returned").path("lineCount").asInt());
  }

  @Test
  void fileReadDiagnosticsIncludeTheActualResultLimitWithoutTheSource() throws Exception {
    try (var scope =
        FileReadContext.open(
            new org.springframework.ai.chat.prompt.Prompt("Read synthetic fixture"), 1, "")) {
      FileReadContext.selected("BULK", 400000);
      FileReadContext.constrainedBy(new Limit(Axis.JSON_BYTES, 1048576, 1048579));
      String summary =
          ReadMultiFileLogSummary.summarize(
              "{\"files\":[{\"path\":\"synthetic.txt\"}]}",
              "[{\"content\":[\"PRIVATE SOURCE\"],\"truncationReason\":\"RESULT_BYTE_BUDGET\"}]");
      assertTrue(!summary.contains("PRIVATE SOURCE"));
      var page =
          new com.fasterxml.jackson.databind.ObjectMapper()
              .readTree(summary.substring("[readMultiFile] ".length()))
              .get(0);
      var limit = page.path("resultBudgetLimit");
      assertEquals("JSON_BYTES", limit.path("axis").asText());
      assertEquals(1048576, limit.path("limit").asInt());
      assertEquals(1048579, limit.path("measured").asInt());
    }
  }

  @Test
  void fileReadDiagnosticsDoNotFallBackToRawResultsOrErrors() {
    assertEquals(
        "[readMultiFile] metadata unavailable",
        ReadMultiFileLogSummary.summarize("{}", "PRIVATE SOURCE"));
    assertEquals(
        "[readMultiFile] metadata unavailable",
        ReadMultiFileLogSummary.summarize("{\"files\":[{},{}]}", "[]"));
    String summary =
        ReadMultiFileLogSummary.summarize(
            "{\"files\":[{\"path\":\"docs/a.md\"}]}",
            "[{\"path\":\"docs/a.md\",\"error\":\"PRIVATE ERROR\",\"content\":null}]");
    assertTrue(summary.contains("\"errorPresent\":true"));
    assertTrue(!summary.contains("PRIVATE ERROR"));
  }

  @Test
  void fileSearchBudgetFailureAllowsNarrowerSearchAndPublishesSafeDiagnostic() {
    bus.subscribe(received::add);
    var callback = delegate("searchAndRead", "unused");
    when(callback.call("broad"))
        .thenThrow(
            new IllegalStateException(
                "PRIVATE_WRAPPER",
                new dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException()));
    when(callback.call("narrow")).thenReturn("[{\"path\":\"Target.java\"}]");
    var decorated = new ToolEventCallbackDecorator(callback, factory, bus);
    String result = decorated.call("broad");
    var json = new tools.jackson.databind.json.JsonMapper().readTree(result);
    assertEquals("file_result_budget_exceeded", json.path("error").asString());
    assertTrue(json.path("guidance").asString().contains("baseDir"));
    assertTrue(dev.mikoto2000.rei.core.stagnation.ProgressEvaluator.failedResult(result));
    assertTrue(!result.contains("PRIVATE"));
    assertTrue(decorated.call("narrow").contains("Target.java"));
    var failed = (ToolFailedPayload) received.get(1).payload();
    assertEquals("file_result_budget_exceeded", failed.error().code());
    assertTrue(failed.error().message().contains("出力上限"));
    assertEquals(
        List.of(
            AgentEventType.TOOL_STARTED,
            AgentEventType.TOOL_FAILED,
            AgentEventType.TOOL_STARTED,
            AgentEventType.TOOL_COMPLETED),
        received.stream().map(AgentEvent::type).toList());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "readMultiFile,シンボル",
    "readSkillResource,同じスキル",
    "searchAndRead,maxFiles",
    "grepMultiQuery,maxMatches",
    "searchFilePage,カーソル"
  })
  void localFileBudgetFailureAllowsANewNarrowerRequestAndPublishesSafeDiagnostic(
      String tool, String guidance) throws Exception {
    bus.subscribe(received::add);
    var callback = delegate(tool, "unused");
    var diagnostic = new Diagnostic(Stage.FINAL_JSON, 1_048_576, 1_048_577, null, null, 1);
    when(callback.call("broad"))
        .thenThrow(
            new IllegalStateException(
                "PRIVATE_WRAPPER", new FileResultBudgetExceededException(diagnostic)));
    when(callback.call("narrow")).thenReturn("[{\"path\":\"Target.java\"}]");
    var decorated = new ToolEventCallbackDecorator(callback, factory, bus);
    String result = decorated.call("broad");
    var json = new tools.jackson.databind.json.JsonMapper().readTree(result);
    assertEquals("file_result_budget_exceeded", json.path("error").asString());
    assertEquals(tool, json.path("tool").asString());
    assertEquals("bytes", json.path("limit").asString());
    assertTrue(json.path("guidance").asString().contains(guidance));
    assertTrue(dev.mikoto2000.rei.core.stagnation.ProgressEvaluator.failedResult(result));
    assertTrue(!result.contains("PRIVATE"));
    assertTrue(decorated.call("narrow").contains("Target.java"));
    var failed = (ToolFailedPayload) received.get(1).payload();
    assertEquals("file_result_budget_exceeded", failed.error().code());
    assertTrue(failed.error().message().contains("出力上限（バイト）"));
    assertTrue(failed.error().message().contains(guidance));
    assertEquals(diagnostic, failed.fileResultBudget());
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    String stored = mapper.writeValueAsString(failed);
    assertTrue(!stored.contains("PRIVATE") && !stored.contains("Target.java"));
    assertEquals(failed, mapper.readValue(stored, ToolFailedPayload.class));
    assertEquals(
        null,
        mapper
            .readValue(
                "{\"toolCallId\":\"old\",\"toolName\":\"readMultiFile\",\"error\":null}",
                ToolFailedPayload.class)
            .fileResultBudget());
    assertEquals(
        List.of(
            AgentEventType.TOOL_STARTED,
            AgentEventType.TOOL_FAILED,
            AgentEventType.TOOL_STARTED,
            AgentEventType.TOOL_COMPLETED),
        received.stream().map(AgentEvent::type).toList());
  }

  @Test
  void fileSearchRecoveryDoesNotSwallowCancellationOrUnrelatedIoFailures() {
    var callback = delegate("readMultiFile", "unused");
    var exceeded =
        new FileResultBudgetExceededException(
            new Diagnostic(Stage.READ_SYMBOL_BATCH, 65536, 65000, 8000, 16250, 2));
    var cancelled = new java.util.concurrent.CancellationException();
    cancelled.initCause(exceeded);
    var deadline = new java.util.concurrent.TimeoutException("Run deadline");
    deadline.initCause(exceeded);
    var stopped =
        new dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException(
            dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.STAGNATED);
    stopped.initCause(exceeded);
    for (var failure :
        List.of(
            new IllegalStateException(cancelled),
            new IllegalStateException(deadline),
            new IllegalStateException(stopped),
            new java.io.UncheckedIOException(new java.io.IOException(exceeded.getMessage())))) {
      org.mockito.Mockito.doThrow(failure).when(callback).call("input");
      assertSame(
          failure,
          assertThrows(
              RuntimeException.class,
              () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input")));
    }
    org.mockito.Mockito.doAnswer(
            invocation -> {
              Thread.currentThread().interrupt();
              throw new java.io.UncheckedIOException(exceeded);
            })
        .when(callback)
        .call("input");
    try {
      assertThrows(
          RuntimeException.class,
          () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input"));
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void fileBudgetRecoveryStillRequiresTheFailedEventToBeRecorded() {
    var callback = delegate("readMultiFile", "unused");
    var exceeded =
        new FileResultBudgetExceededException(
            new Diagnostic(Stage.READ_SYMBOL_BATCH, 65536, 65000, 8000, 16250, 2));
    when(callback.call("input")).thenThrow(new java.io.UncheckedIOException(exceeded));
    var recording = new IllegalStateException("store write");
    bus.subscribePersistence(event -> {
      if (event.type() == AgentEventType.TOOL_FAILED) throw recording;
    });
    assertSame(
        recording,
        assertThrows(
            IllegalStateException.class,
            () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input")));
  }

  @Test
  void cancellationWrappingAccessDenialStillStopsExecution() {
    var callback = delegate("reviewStatus", "unused");
    var cancelled = new java.util.concurrent.CancellationException();
    cancelled.initCause(
        new dev.mikoto2000.rei.toolcontract.ToolAccessDeniedException(
            "REVIEW_ACCESS_DENIED", "Not allowed", "Start an authorized review"));
    var failure = new IllegalStateException("cancelled", cancelled);
    when(callback.call("input")).thenThrow(failure);
    assertSame(
        failure,
        assertThrows(
            RuntimeException.class,
            () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input")));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "webSearch,401,authentication_failed", "webSearchAndRead,402,payment_required",
    "webSearch,429,rate_limited", "webSearchAndRead,503,provider_unavailable"
  })
  void searchHttpFailureReturnsModelResultAndAllowsNextLocalTool(
      String toolName, int status, String code) {
    bus.subscribe(received::add);
    var callback = delegate(toolName, "unused");
    when(callback.call(eq("input"), any(ToolContext.class)))
        .thenThrow(
            new IllegalStateException(
                "PRIVATE_WRAPPER",
                new dev.mikoto2000.rei.websearch.WebSearchHttpException(status)));
    var context = new ToolContext(java.util.Map.of("toolCallId", "search-call"));
    String result = new ToolEventCallbackDecorator(callback, factory, bus).call("input", context);
    var json = new tools.jackson.databind.json.JsonMapper().readTree(result);
    assertTrue(!json.path("success").asBoolean());
    assertEquals(code, json.path("error").asString());
    assertEquals(status, json.path("httpStatus").asInt());
    assertTrue(json.path("message").asString().contains("HTTP " + status));
    assertTrue(json.path("guidance").asString().contains("ローカル"));
    assertTrue(dev.mikoto2000.rei.core.stagnation.ProgressEvaluator.failedResult(result));
    assertTrue(!result.contains("PRIVATE"));
    assertEquals("search-call", received.get(1).correlationId());
    var failed = (ToolFailedPayload) received.get(1).payload();
    assertEquals(code, failed.error().code());
    assertTrue(failed.error().message().contains("HTTP " + status));
    assertTrue(!failed.error().message().contains("PRIVATE"));
    assertEquals(
        "fixed",
        new ToolEventCallbackDecorator(delegate("applyTextDiff", "fixed"), factory, bus)
            .call("input"));
    assertEquals(
        List.of(
            AgentEventType.TOOL_STARTED,
            AgentEventType.TOOL_FAILED,
            AgentEventType.TOOL_STARTED,
            AgentEventType.TOOL_COMPLETED),
        received.stream().map(AgentEvent::type).toList());
  }

  @Test
  void searchNetworkFailureReturnsSafeFailure() {
    var callback = delegate("webSearchAndRead", "unused");
    for (var failure :
        List.of(
            new java.io.UncheckedIOException(new java.io.IOException("PRIVATE_URL")),
            new dev.mikoto2000.rei.http.HttpFetchException(
                dev.mikoto2000.rei.http.HttpFetchException.Code.TOTAL_TIMEOUT),
            new dev.mikoto2000.rei.http.HttpFetchException(
                dev.mikoto2000.rei.http.HttpFetchException.Code.NETWORK_ERROR))) {
      org.mockito.Mockito.doThrow(failure).when(callback).call("input");
      String result = new ToolEventCallbackDecorator(callback, factory, bus).call("input");
      assertTrue(dev.mikoto2000.rei.core.stagnation.ProgressEvaluator.failedResult(result));
      assertTrue(!result.contains("PRIVATE"));
      assertTrue(!result.contains("invalid_state"));
    }
  }

  @Test
  void searchCancellationAndProgrammingErrorsStillPropagate() {
    var callback = delegate("webSearchAndRead", "unused");
    for (var failure :
        List.of(
            new IllegalStateException("internal bug"),
            new IllegalArgumentException("invalid request"),
            new java.io.UncheckedIOException(
                new java.io.IOException(
                    new dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException(
                        dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason
                            .LLM_CALL_BUDGET_EXCEEDED))),
            new IllegalStateException(new java.util.concurrent.CancellationException()),
            new IllegalStateException(new InterruptedException()),
            new java.io.UncheckedIOException(
                new java.io.IOException(new java.util.concurrent.CancellationException())))) {
      org.mockito.Mockito.doThrow(failure).when(callback).call("input");
      assertSame(
          failure,
          assertThrows(
              RuntimeException.class,
              () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input")));
    }
  }

  @Test
  void interruptedSearchDoesNotReturnRecoverableFailure() {
    var callback = delegate("webSearch", "unused");
    var failure = new dev.mikoto2000.rei.websearch.WebSearchHttpException(402);
    when(callback.call("input"))
        .thenAnswer(invocation -> {
          Thread.currentThread().interrupt();
          throw failure;
        });
    try {
      assertSame(
          failure,
          assertThrows(
              RuntimeException.class,
              () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input")));
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void httpFailureInUnrelatedToolStillPropagates() {
    var callback = delegate("updateTaskState", "unused");
    var failure = new dev.mikoto2000.rei.websearch.WebSearchHttpException(402);
    when(callback.call("input")).thenThrow(failure);
    assertSame(
        failure,
        assertThrows(
            RuntimeException.class,
            () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input")));
  }

  /** 日時や期限の条件を再現するために使う検証時刻。 */
  private final Clock clock =
      Clock.fixed(Instant.parse("2026-08-16T16:30:20Z"), ZoneId.of("Asia/Tokyo"));

  /** 検証に使う生成元。 */
  private final AgentEventFactory factory = new AgentEventFactory(clock);

  /** 検証に使う通知の連携先。 */
  private final InMemoryAgentEventBus bus = new InMemoryAgentEventBus();

  /** 検証に使う受信。 */
  private final List<AgentEvent> received = new ArrayList<>();

  /** {@code delegate} の条件を再現するための補助情報を返す。 */
  private ToolCallback delegate(String toolName, String result) {
    ToolDefinition definition = mock(ToolDefinition.class);
    when(definition.name()).thenReturn(toolName);
    ToolCallback callback = mock(ToolCallback.class);
    when(callback.getToolDefinition()).thenReturn(definition);
    when(callback.call("input")).thenReturn(result);
    return callback;
  }

  /** 実行状況の通知で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void callEmitsStartedThenCompleted() {
    bus.subscribe(received::add);
    ToolCallback delegate = delegate("readMultiFile", "2 files");
    ToolCallback decorated = new ToolEventCallbackDecorator(delegate, factory, bus);

    String result = decorated.call("input");

    assertEquals("2 files", result);
    assertEquals(2, received.size());
    assertEquals(AgentEventType.TOOL_STARTED, received.get(0).type());
    assertEquals(AgentEventType.TOOL_COMPLETED, received.get(1).type());
    assertEquals("readMultiFile", ((ToolStartedPayload) received.get(0).payload()).toolName());
    assertEquals("readMultiFile", ((ToolCompletedPayload) received.get(1).payload()).toolName());
    // 同一 correlationId で関連付く
    assertEquals(received.get(0).correlationId(), received.get(1).correlationId());
  }

  /** 呼び出しについて、失敗を通知することを確認する。 */
  @Test
  void callEmitsFailedWhenDelegateThrows() {
    bus.subscribe(received::add);
    ToolDefinition definition = mock(ToolDefinition.class);
    when(definition.name()).thenReturn("readMultiFile");
    ToolCallback delegate = mock(ToolCallback.class);
    when(delegate.getToolDefinition()).thenReturn(definition);
    when(delegate.call("input")).thenThrow(new RuntimeException("boom"));
    ToolCallback decorated = new ToolEventCallbackDecorator(delegate, factory, bus);

    try {
      decorated.call("input");
    } catch (RuntimeException expected) {
      // expected
    }

    assertEquals(2, received.size());
    assertEquals(AgentEventType.TOOL_STARTED, received.get(0).type());
    assertEquals(AgentEventType.TOOL_FAILED, received.get(1).type());
    ToolFailedPayload failed = (ToolFailedPayload) received.get(1).payload();
    assertEquals("RuntimeException", failed.error().errorType());
    assertEquals("boom", failed.error().message());
    assertEquals(received.get(0).correlationId(), received.get(1).correlationId());
  }

  @Test
  void fatalToolFailurePublishesTerminalEventAndPropagates() {
    bus.subscribe(received::add);
    var callback = delegate("readMultiFile", "unused");
    var fatal = new AssertionError("tool failed");
    fatal.initCause(new java.nio.file.NoSuchFileException("missing"));
    when(callback.call("input")).thenThrow(fatal);

    assertSame(
        fatal,
        assertThrows(
            AssertionError.class,
            () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input")));
    assertEquals(
        List.of(AgentEventType.TOOL_STARTED, AgentEventType.TOOL_FAILED),
        received.stream().map(AgentEvent::type).toList());
    assertEquals(received.getFirst().correlationId(), received.getLast().correlationId());
  }

  /** 未指定ファイルについて、失敗情報を返すことを確認する。 */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"readBinaryFile", "readPdfFile", "copyFile", "searchFilePage"})
  void missingFileReturnsFailureAndPreservesFailedEvent(String toolName) {
    bus.subscribe(received::add);
    var callback = delegate(toolName, "unused");
    when(callback.call("input"))
        .thenThrow(
            new IllegalStateException(new java.nio.file.NoSuchFileException("PRIVATE_PATH")));
    String result = new ToolEventCallbackDecorator(callback, factory, bus).call("input");

    assertTrue(dev.mikoto2000.rei.core.stagnation.ProgressEvaluator.failedResult(result));
    assertTrue(result.contains("source_missing"));
    assertTrue(result.contains("findFile"));
    assertTrue(!result.contains("PRIVATE_PATH"));
    assertEquals(
        List.of(AgentEventType.TOOL_STARTED, AgentEventType.TOOL_FAILED),
        received.stream().map(AgentEvent::type).toList());
    assertEquals(received.get(0).correlationId(), received.get(1).correlationId());
  }

  /** 未指定ファイル付き文脈について、失敗情報を返すことを確認する。 */
  @Test
  void missingFileWithContextReturnsFailure() {
    bus.subscribe(received::add);
    var callback = delegate("readBinaryFile", "unused");
    when(callback.call(eq("input"), any(ToolContext.class)))
        .thenThrow(
            new java.io.UncheckedIOException(new java.io.FileNotFoundException("PRIVATE_PATH")));
    String result =
        new ToolEventCallbackDecorator(callback, factory, bus)
            .call("input", new ToolContext(java.util.Map.of("toolCallId", "missing-file-call")));

    assertTrue(dev.mikoto2000.rei.core.stagnation.ProgressEvaluator.failedResult(result));
    assertTrue(result.contains("file_unavailable"));
    assertEquals("missing-file-call", received.get(1).correlationId());
    assertEquals(AgentEventType.TOOL_FAILED, received.get(1).type());
  }

  /** 実行状況の通知で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void internalMissingResourceStillPropagates() {
    var callback = delegate("updateTaskState", "unused");
    var failure = new IllegalStateException(new java.nio.file.NoSuchFileException("storage"));
    when(callback.call("input")).thenThrow(failure);
    assertSame(
        failure,
        assertThrows(
            IllegalStateException.class,
            () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input")));
  }

  /** 実行状況の通知で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void unrelatedFailuresStillPropagate() {
    var callback = delegate("readBinaryFile", "unused");
    for (var failure :
        List.of(
            new java.io.UncheckedIOException(new java.nio.file.AccessDeniedException("denied")),
            new IllegalStateException(new java.io.IOException("disk failure")),
            new SecurityException("denied"),
            new IllegalStateException(new java.util.concurrent.CancellationException()))) {
      org.mockito.Mockito.doThrow(failure).when(callback).call("input");
      assertSame(
          failure,
          assertThrows(
              RuntimeException.class,
              () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input")));
    }
  }

  /** 実行状況の通知の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void cancellationDuringMissingFileReadStillPropagates() {
    var callback = delegate("readBinaryFile", "unused");
    var failure =
        new java.io.UncheckedIOException(new java.nio.file.NoSuchFileException("missing"));
    when(callback.call("input"))
        .thenAnswer(invocation -> {
          Thread.currentThread().interrupt();
          throw failure;
        });
    try {
      assertSame(
          failure,
          assertThrows(
              RuntimeException.class,
              () -> new ToolEventCallbackDecorator(callback, factory, bus).call("input")));
    } finally {
      Thread.interrupted();
    }
  }

  /** 実行状況の通知で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void delegatesToolDefinition() {
    ToolCallback delegate = delegate("readMultiFile", "2 files");
    ToolCallback decorated = new ToolEventCallbackDecorator(delegate, factory, bus);

    assertSame(delegate.getToolDefinition(), decorated.getToolDefinition());
  }

  /** 実行状況の通知で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void completedDoesNotContainFullResult() {
    bus.subscribe(received::add);
    ToolCallback delegate = delegate("readFile", "2 files");
    ToolCallback decorated = new ToolEventCallbackDecorator(delegate, factory, bus);

    decorated.call("input");

    ToolCompletedPayload completed = (ToolCompletedPayload) received.get(1).payload();
    assertEquals("2 files", completed.resultSummary());
    assertTrue(received.get(1).payload().toString().length() < 200);
  }

  /** 実行状況の通知で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void providerWrapsAllCallbacks() {
    bus.subscribe(received::add);
    ToolCallback a = delegate("toolA", "a");
    ToolCallback b = delegate("toolB", "b");
    ToolCallbackProvider provider = mock(ToolCallbackProvider.class);
    when(provider.getToolCallbacks()).thenReturn(new ToolCallback[] {a, b});
    ToolCallbackProvider decoratedProvider = new ToolEventCallbackProvider(provider, factory, bus);

    ToolCallback[] callbacks = decoratedProvider.getToolCallbacks();

    assertEquals(2, callbacks.length);
    callbacks[0].call("input");
    callbacks[1].call("input");
    assertEquals(4, received.size());
    assertEquals("toolA", ((ToolStartedPayload) received.get(0).payload()).toolName());
    assertEquals("toolB", ((ToolStartedPayload) received.get(2).payload()).toolName());
  }

  /** 呼び出し付きツール呼び出し時の文脈について、イベント一覧を通知することを確認する。 */
  @Test
  void callWithToolContextEmitsEvents() {
    bus.subscribe(received::add);
    ToolDefinition definition = mock(ToolDefinition.class);
    when(definition.name()).thenReturn("readMultiFile");
    ToolCallback delegate = mock(ToolCallback.class);
    when(delegate.getToolDefinition()).thenReturn(definition);
    when(delegate.call(eq("input"), any(ToolContext.class))).thenReturn("ok");
    ToolCallback decorated = new ToolEventCallbackDecorator(delegate, factory, bus);

    String result = decorated.call("input", new ToolContext(java.util.Map.of()));

    assertEquals("ok", result);
    assertEquals(2, received.size());
    assertEquals(AgentEventType.TOOL_STARTED, received.get(0).type());
    assertEquals(AgentEventType.TOOL_COMPLETED, received.get(1).type());
  }

  /** 実行状況の通知で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void suppliedToolCallIdIsUsedForStartedAndCompleted() {
    bus.subscribe(received::add);
    ToolCallback delegate = delegate("readMultiFile", "ok");
    ToolCallback decorated = new ToolEventCallbackDecorator(delegate, factory, bus);

    decorated.call("input", new ToolContext(java.util.Map.of("toolCallId", "call-from-model")));

    assertEquals("call-from-model", received.get(0).correlationId());
    assertEquals("call-from-model", received.get(1).correlationId());
  }

  /** 実行状況の通知で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void methodToolProviderCallbacksAreObserved() {
    bus.subscribe(received::add);
    MethodToolCallbackProvider provider =
        MethodToolCallbackProvider.builder().toolObjects(new SampleMethodTools()).build();
    ToolCallback decorated =
        new ToolEventCallbackProvider(provider, factory, bus).getToolCallbacks()[0];

    assertEquals("\"hello Rei\"", decorated.call("{\"name\":\"Rei\"}"));
    assertEquals(AgentEventType.TOOL_STARTED, received.get(0).type());
    assertEquals(AgentEventType.TOOL_COMPLETED, received.get(1).type());
    assertEquals("hello", ((ToolStartedPayload) received.get(0).payload()).toolName());
  }

  /** 実行状況の通知で、秘密情報の保護と利用範囲が契約に従うことを確認する。 */
  @Test
  void argumentsSummaryRedactsObviousCredentials() {
    bus.subscribe(received::add);
    ToolCallback delegate = delegate("remoteCall", "ok");

    new ToolEventCallbackDecorator(delegate, factory, bus)
        .call("{\"apiKey\":\"super-secret-value\",\"query\":\"hello\"}");

    String summary = ((ToolStartedPayload) received.get(0).payload()).argumentsSummary();
    assertTrue(summary.contains("[REDACTED]"));
    assertTrue(!summary.contains("super-secret-value"));
  }

  /** 検証条件を再現するためのサンプルメソッドツール一覧。 */
  public static class SampleMethodTools {
    /** {@code hello} の条件を再現するための補助情報を返す。 */
    @Tool(name = "hello", description = "returns a greeting")
    public String hello(String name) {
      return "hello " + name;
    }
  }
}
