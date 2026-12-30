package dev.mikoto2000.rei.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunService;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.ErrorInformation;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.event.ReplayBuffer;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Diagnostic;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Stage;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** イベント配信受付窓口の結果と状態の契約を検証するテスト。 */
class SseControllerTest {
  @Test
  void streamsFileOutputBudgetGuidanceForANewUserRequest() throws Exception {
    var registry = new RunRegistry(Clock.systemUTC());
    var run = RunRegistryTest.context("run");
    registry.register(run);
    var bus = new InMemoryAgentEventBus();
    var events = new AgentEventFactory(Clock.systemUTC());
    try (var bridge = new SseBridge(bus, new RunService(registry), "")) {
      var mvc = MockMvcBuilders.standaloneSetup(new SseController(bridge)).build();
      var result =
          mvc.perform(get("/api/v1/runs/run/events"))
              .andExpect(request().asyncStarted())
              .andReturn();
      var error =
          new ErrorInformation("PRIVATE_CLASS", "PRIVATE_BODY", "file_result_budget_exceeded");
      bus.publish(events.toolFailed("call", "grepMultiQuery", error).withOwnership(run));
      bus.publish(events.runCompleted("run", 1));
      result.getAsyncResult(5000);
      mvc.perform(asyncDispatch(result)).andExpect(status().isOk());
      assertThat(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
          .contains("event:tool.failed", "file_result_budget_exceeded", "maxMatches", "新しいメッセージ")
          .doesNotContain("PRIVATE");
    }
  }

  /** Web APIによる操作で、再送や重複を、受付と実行の規則に従って扱うことを確認する。 */
  @Test
  void lastEventIdResumesAndReplayGapIsRejectedBeforeStreaming() throws Exception {
    var registry = new RunRegistry(Clock.systemUTC());
    registry.register(RunRegistryTest.context("run"));
    var bus = InMemoryAgentEventBus.withReplayBuffer(new ReplayBuffer(2, Clock.systemUTC()));
    var events = new AgentEventFactory(Clock.systemUTC());
    bus.publish(events.runStarted("run", "one", null));
    bus.publish(events.runStarted("run", "two", null));
    bus.publish(events.runCompleted("run", 1));
    try (var bridge = new SseBridge(bus, new RunService(registry), "")) {
      var mvc =
          MockMvcBuilders.standaloneSetup(new SseController(bridge))
              .setControllerAdvice(new ApiExceptionHandler())
              .build();
      mvc.perform(get("/api/v1/runs/run/events").header("Last-Event-ID", "0"))
          .andExpect(status().isConflict())
          .andExpect(request().asyncNotStarted());
      mvc.perform(get("/api/v1/runs/run/events").header("Last-Event-ID", "invalid"))
          .andExpect(status().isBadRequest())
          .andExpect(request().asyncNotStarted());
      var result =
          mvc.perform(get("/api/v1/runs/run/events").header("Last-Event-ID", "2"))
              .andExpect(request().asyncStarted())
              .andReturn();
      result.getAsyncResult(5000);
      mvc.perform(asyncDispatch(result)).andExpect(status().isOk());
      assertThat(result.getResponse().getContentAsString()).contains("id:3").doesNotContain("id:2");
    }
  }

  /** Web APIによる操作で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void streamsSseFramesAndUnknownRunIs404BeforeStartingStream() throws Exception {
    var registry = new RunRegistry(Clock.systemUTC());
    var owner = RunRegistryTest.context("run");
    registry.register(owner);
    var bus = new InMemoryAgentEventBus();
    try (var bridge = new SseBridge(bus, new RunService(registry), "")) {
      var mvc =
          MockMvcBuilders.standaloneSetup(new SseController(bridge))
              .setControllerAdvice(new ApiExceptionHandler())
              .build();
      mvc.perform(get("/api/v1/runs/unknown/events")).andExpect(status().isNotFound());
      var result =
          mvc.perform(get("/api/v1/runs/run/events"))
              .andExpect(request().asyncStarted())
              .andReturn();
      var factory = new AgentEventFactory(Clock.systemUTC());
      bus.publish(
          factory
              .toolFailed(
                  "too-wide",
                  "readMultiFile",
                  new ErrorInformation("internal", "PRIVATE_BODY", "file_result_budget_exceeded"),
                  new Diagnostic(Stage.READ_SYMBOL_BATCH, 65536, 36789, 8000, 9451, 2))
              .withOwnership(owner));
      bus.publish(factory.runCompleted("run", 1));
      result.getAsyncResult(5000);
      mvc.perform(asyncDispatch(result))
          .andExpect(status().isOk())
          .andExpect(content().contentTypeCompatibleWith("text/event-stream"));
      assertThat(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8))
          .contains(
              "event:tool.failed",
              "too-wide",
              "\"limit\":\"tokens\"",
              "行範囲",
              "event:agent.run.completed",
              "id:1",
              "id:2",
              "data:")
          .doesNotContain("PRIVATE_BODY", "36789", "READ_SYMBOL_BATCH");
    }
  }
}
