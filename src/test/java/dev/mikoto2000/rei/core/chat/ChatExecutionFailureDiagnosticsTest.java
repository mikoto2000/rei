package dev.mikoto2000.rei.core.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.service.ModelHolderService;
import dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.AgentRunFailedPayload;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/** チャット実行失敗情報診断情報の結果と状態の契約を検証するテスト。 */
class ChatExecutionFailureDiagnosticsTest {
  /** 検証に使う所有者。 */
  private final AgentRunContext owner =
      new AgentRunContext("run", "session", Path.of("."), "project");

  /** 通知された出来事と順序を検証するための記録。 */
  private final List<AgentEvent> events = new ArrayList<>();

  /** 検証に使うモデル呼び出し回数。 */
  private final AtomicInteger modelCalls = new AtomicInteger();

  /** 検証で使用するサービスを、指定された条件に合わせて用意する。 */
  private ChatExecutionService service(Throwable failure) {
    ChatModel model =
        new ChatModel() {
          /** 検証用に、会話の実行で参照する選択可能な設定を返す。 */
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build();
          }

          /** 検証用に、会話の実行の要求を実行し、呼び出し元へ結果を返す。 */
          public ChatResponse call(Prompt prompt) {
            throw new UnsupportedOperationException();
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public Flux<ChatResponse> stream(Prompt prompt) {
            modelCalls.incrementAndGet();
            return Flux.error(failure);
          }
        };
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    return new ChatExecutionService(
        ChatClient.builder(model).build(),
        holder,
        new CommandCancellationService(),
        Optional.empty(),
        new AgentEventFactory(Clock.systemUTC()),
        events::add);
  }

  /** {@code terminals} の条件を再現するための補助情報を返す。 */
  private List<AgentEvent> terminals() {
    return events.stream()
        .filter(e ->
            e.type() == AgentEventType.AGENT_RUN_FAILED
                || e.type() == AgentEventType.AGENT_RUN_COMPLETED)
        .toList();
  }

  @Test
  void checkpointResumeLogsPreStartExceptionAndKeepsTerminalSanitized() {
    var checkpoints = mock(dev.mikoto2000.rei.checkpoint.PersistentCheckpointService.class);
    when(checkpoints.hasProgressHistory(owner)).thenReturn(true);
    var failure =
        new IllegalStateException("resume setup failed", new IllegalStateException("saved state"));
    org.mockito.Mockito.doThrow(failure).when(checkpoints).start(owner, "work");
    var chat = service(new AssertionError("model should not run"));
    chat.setCheckpoints(checkpoints);
    var logger =
        (ch.qos.logback.classic.Logger)
            org.slf4j.LoggerFactory.getLogger(ChatExecutionService.class);
    var capture =
        new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
    capture.start();
    logger.addAppender(capture);
    try {
      var result = chat.execute(owner, "work", new UserInterventionQueue());

      assertThat(modelCalls).hasValue(0);
      assertThat(result.stopCode()).isEqualTo("invalid_state");
      assertThat(terminals()).hasSize(1);
      assertThat(terminals().getFirst().payload().toString()).doesNotContain(failure.getMessage());
      assertThat(capture.list)
          .filteredOn(event -> event.getFormattedMessage().contains("Checkpoint resume failed"))
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage()).endsWith("runId=" + owner.runId());
            var trace = event.getThrowableProxy();
            assertThat(trace.getMessage()).isEqualTo(failure.getMessage());
            assertThat(trace.getStackTraceElementProxyArray()).isNotEmpty();
            assertThat(trace.getCause().getMessage()).isEqualTo("saved state");
          });
    } finally {
      logger.detachAppender(capture);
      capture.stop();
    }
  }

  @Test
  void unsupportedResponsesConfigurationBeforeStartHasAnActionableTerminal() {
    var checkpoints = mock(dev.mikoto2000.rei.checkpoint.PersistentCheckpointService.class);
    org.mockito.Mockito.doThrow(
            new dev.mikoto2000.rei.modeloptions.ResponsesConfigurationException())
        .when(checkpoints)
        .start(owner, "work");
    var service = service(new IllegalStateException("unused"));
    service.setCheckpoints(checkpoints);
    var result = service.execute(owner, "work", new UserInterventionQueue());
    assertThat(modelCalls).hasValue(0);
    assertThat(result.stopCode()).isEqualTo("responses_configuration_unsupported");
    assertThat(result.errorMessage()).contains("rei.llm.features", "再起動");
    assertThat(terminals()).hasSize(1);
    var error = ((AgentRunFailedPayload) terminals().getFirst().payload()).error();
    assertThat(error.code()).isEqualTo(result.stopCode());
    assertThat(error.message()).isEqualTo(result.errorMessage());
  }

  /** 会話の実行で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @ParameterizedTest
  @CsvSource({
    "401,authentication_failed",
    "403,permission_denied",
    "413,provider_request_too_large",
    "429,rate_limited",
    "503,provider_unavailable"
  })
  void wrappedHttpFailureHasOneSpecificTerminalAndDoesNotRetryOrExposeProviderContent(
      int status, String code) {
    var headers = new org.springframework.http.HttpHeaders();
    headers.set("Authorization", "Bearer PRIVATE_HEADER");
    var failure =
        org.springframework.web.reactive.function.client.WebClientResponseException.create(
            status,
            "PRIVATE_STATUS",
            headers,
            "PRIVATE_PROVIDER_BODY".getBytes(java.nio.charset.StandardCharsets.UTF_8),
            java.nio.charset.StandardCharsets.UTF_8);
    var result =
        service(new IllegalStateException("PRIVATE_WRAPPER", failure))
            .execute(owner, "work", new UserInterventionQueue());
    assertThat(result.success()).isFalse();
    assertThat(result.stopCode()).isEqualTo(code);
    assertThat(result.errorMessage())
        .contains("HTTP " + status)
        .doesNotContain("PRIVATE", "chat run failed");
    assertThat(modelCalls).hasValue(1);
    assertThat(terminals()).hasSize(1);
    var error = ((AgentRunFailedPayload) terminals().getFirst().payload()).error();
    assertThat(error.code()).isEqualTo(code);
    assertThat(error.message()).isEqualTo(result.errorMessage());
    assertThat(events.toString()).doesNotContain("PRIVATE");
  }

  /** 会話の実行で、競合する要求でも、実行順序と作業の分離を守ることを確認する。 */
  @Test
  void providerFailureLogsOnlyFixedClassifiedDetailsWithoutBodiesOrStackTraces() {
    var logger =
        (ch.qos.logback.classic.Logger)
            org.slf4j.LoggerFactory.getLogger(ChatExecutionService.class);
    var capture =
        new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
    capture.start();
    logger.addAppender(capture);
    try {
      var provider =
          org.springframework.web.reactive.function.client.WebClientResponseException.create(
              429,
              "PRIVATE_STATUS",
              org.springframework.http.HttpHeaders.EMPTY,
              "PRIVATE_PROVIDER_BODY".getBytes(java.nio.charset.StandardCharsets.UTF_8),
              java.nio.charset.StandardCharsets.UTF_8);
      service(new RuntimeException("PRIVATE_WRAPPER", provider))
          .execute(owner, "work", new UserInterventionQueue());
      var failures =
          capture.list.stream()
              .filter(e -> e.getFormattedMessage().startsWith("Chat response failed"))
              .toList();
      assertThat(failures).hasSize(1);
      assertThat(failures.getFirst().getFormattedMessage())
          .contains("rate_limited", "HTTP 429")
          .doesNotContain("PRIVATE", "responseBody");
      assertThat(failures.getFirst().getThrowableProxy()).isNull();
    } finally {
      logger.detachAppender(capture);
      capture.stop();
    }
  }

  /** 安全性コードを利用することを確認する。 */
  @Test
  void wrappedSdkContextFailureUsesItsSafeCodeAndTimeoutKeepsOutcomeVerificationGuidance() {
    var sdk =
        com.openai.errors.BadRequestException.builder()
            .headers(com.openai.core.http.Headers.builder().build())
            .error(
                com.openai.models.ErrorObject.builder()
                    .code("context_length_exceeded")
                    .message("PRIVATE_BODY")
                    .param("PRIVATE_PARAM")
                    .type("PRIVATE_TYPE")
                    .build())
            .build();
    var result =
        service(new RuntimeException("PRIVATE_OUTER", sdk))
            .execute(owner, "work", new UserInterventionQueue());
    assertThat(result.stopCode()).isEqualTo("provider_context_limit");
    assertThat(result.errorMessage()).doesNotContain("PRIVATE");
    events.clear();
    modelCalls.set(0);
    result =
        service(
                new RuntimeException(
                    "PRIVATE_OUTER", new java.net.SocketTimeoutException("PRIVATE_URL")))
            .execute(
                new AgentRunContext("run2", "session2", Path.of("."), "project"),
                "work",
                new UserInterventionQueue());
    assertThat(result.stopCode()).isEqualTo("timeout");
    assertThat(result.errorMessage()).contains("実行結果を確認").doesNotContain("PRIVATE");
    assertThat(modelCalls).hasValue(1);
    assertThat(terminals()).hasSize(1);
  }

  /** 会話の実行で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void cyclicGenericCauseTerminatesAndNeverEchoesItsMessages() {
    var outer = new RuntimeException("PRIVATE_OUTER");
    var inner = new RuntimeException("PRIVATE_INNER", outer);
    outer.initCause(inner);
    var result = service(outer).execute(owner, "work", new UserInterventionQueue());
    assertThat(result.stopCode()).isEqualTo("invalid_state");
    assertThat(result.errorMessage()).doesNotContain("PRIVATE");
    assertThat(modelCalls).hasValue(1);
    assertThat(terminals()).hasSize(1);
  }

  /** 会話の実行の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void budgetsAndPartialReviewRemainControlStopsAndCancellationRemainsCancelled() {
    var budget =
        service(
                new RuntimeException(
                    "PRIVATE",
                    new ExecutionStoppedException(
                        ExecutionStoppedException.Reason.LLM_CALL_BUDGET_EXCEEDED)))
            .execute(owner, "work", new UserInterventionQueue());
    assertThat(budget.stopCode()).isEqualTo("llm_call_budget_exceeded");
    assertThat(modelCalls).hasValue(1);
    events.clear();
    modelCalls.set(0);
    var review =
        service(new ExecutionStoppedException(ExecutionStoppedException.Reason.REVIEW_PARTIAL))
            .execute(
                new AgentRunContext("review", "review-session", Path.of("."), "project"),
                "work",
                new UserInterventionQueue());
    assertThat(review.stopCode()).isEqualTo("review_partial");
    assertThat(review.errorMessage()).contains("未完了");
    assertThat(modelCalls).hasValue(1);
    assertThat(terminals()).hasSize(1);
    events.clear();
    modelCalls.set(0);
    var cancelled =
        service(
                new RuntimeException(
                    "PRIVATE", new java.util.concurrent.CancellationException("PRIVATE_CANCEL")))
            .execute(
                new AgentRunContext("cancel", "cancel-session", Path.of("."), "project"),
                "work",
                new UserInterventionQueue());
    assertThat(cancelled.status()).isEqualTo(ChatExecutionResult.Status.CANCELLED);
    assertThat(modelCalls).hasValue(1);
    assertThat(terminals()).hasSize(1);
    assertThat(events.toString()).doesNotContain("PRIVATE");
  }

  @Test
  void unexpectedStructuredCommandFailureProducesOneSanitizedRunFailure() {
    var chat = service(new AssertionError("model should not run"));
    var doctor = mock(dev.mikoto2000.rei.doctor.DoctorActiveService.class);
    when(doctor.execute(
            org.mockito.ArgumentMatchers.eq("/doctor"), org.mockito.ArgumentMatchers.any()))
        .thenThrow(new IllegalStateException("PRIVATE_DIAGNOSTIC"));
    chat.setDoctor(doctor);

    var result = chat.execute(owner, "/doctor", new UserInterventionQueue());

    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).doesNotContain("PRIVATE_DIAGNOSTIC");
    assertThat(modelCalls).hasValue(0);
    assertThat(terminals()).hasSize(1);
    assertThat(((AgentRunFailedPayload) terminals().getFirst().payload()).error().code())
        .isEqualTo(result.stopCode());
  }

  @Test
  void exhaustedResumeCommitExposesItsOwnCauseAndRecovery() {
    var result =
        service(
                new ExecutionStoppedException(
                    ExecutionStoppedException.Reason.RESUME_BATCH_COMMIT_EXHAUSTED,
                    "PRIVATE_PATH secret"))
            .execute(owner, "work", new UserInterventionQueue());
    assertThat(result.stopCode()).isEqualTo("resume_batch_commit_exhausted");
    var dto = dev.mikoto2000.rei.web.WebApiEventDto.from(terminals().getFirst(), false, "");
    assertThat(dto.payload().get("error").toString())
        .contains("type=resume_batch_commit_exhausted", "部分成果保存", "/resume", "同じタスク", "再試行")
        .doesNotContain("再計画回数", "PRIVATE_PATH", "secret");
  }

  @Test
  void repairExhaustionHasSafeSpecificResumeGuidanceInsteadOfOperationFailed() {
    var result =
        service(
                new ExecutionStoppedException(
                    ExecutionStoppedException.Reason.TOOL_ARGUMENT_REPAIR_EXHAUSTED))
            .execute(owner, "work", new UserInterventionQueue());
    assertThat(result.stopCode()).isEqualTo("tool_argument_repair_exhausted");
    var dto = dev.mikoto2000.rei.web.WebApiEventDto.from(terminals().getFirst(), false, "");
    assertThat(dto.payload().get("error").toString())
        .contains("tool_argument_repair_exhausted", "/resume", "同じタスク", "修正枠")
        .doesNotContain("Operation failed.");
  }

  @Test
  void detailedStagnationStopKeepsPublicBudgetErrorType() {
    var result =
        service(
                new ExecutionStoppedException(
                    ExecutionStoppedException.Reason.REPLAN_BUDGET_EXCEEDED, "reason=STEP_STALLED"))
            .execute(owner, "work", new UserInterventionQueue());
    assertThat(result.stopCode()).isEqualTo("replan_budget_exceeded");
    var dto = dev.mikoto2000.rei.web.WebApiEventDto.from(terminals().getFirst(), false, "");
    assertThat(dto.payload().get("error").toString())
        .contains("type=replan_budget_exceeded")
        .doesNotContain("Operation failed.", "STEP_STALLED");
  }
}
