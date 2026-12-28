package dev.mikoto2000.rei.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.llm.LlmApiType;
import dev.mikoto2000.rei.llm.LlmAuthentication;
import dev.mikoto2000.rei.llm.LlmCapabilities;
import dev.mikoto2000.rei.llm.LlmProvider;
import dev.mikoto2000.rei.llm.ReasoningReplayMode;
import dev.mikoto2000.rei.llm.ResolvedLlmEndpoint;
import dev.mikoto2000.rei.llm.RunLlmConnection;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CheckpointResumeRouteTest {
  @Test
  void timeoutOnlyPreservesExactSavedConnectionForReplayAndApproval() {
    var saved = connection("fixture-model", "registration", 25, Map.of());
    var current = connection("fixture-model", "registration", 40, Map.of());
    var decision = CheckpointResumeRoute.decide(() -> current, saved, true);
    assertTrue(decision.canRestore());
    assertSame(saved, decision.connection());
    assertNotEquals(saved.fingerprint(), current.fingerprint());
  }

  @Test
  void differentiatesModelAccountAndLimitsFromTimeouts() {
    var saved = connection("old-model", "registration", 25, Map.of());
    var model = connection("new-model", "registration", 25, Map.of());
    var account = connection("old-model", "different-registration", 25, Map.of());
    var limits = connection("old-model", "registration", 25, Map.of("request_limit_bytes", "256"));
    for (var current : java.util.List.of(model, account, limits)) {
      var decision = CheckpointResumeRoute.decide(() -> current, saved, true);
      assertEquals(CheckpointResumeRoute.Reason.INCOMPATIBLE_CONNECTION, decision.reason());
      assertSame(current, decision.connection());
    }
    assertTrue(model.sameIdentifiedResumeDestination(saved));
    assertFalse(account.sameIdentifiedResumeDestination(saved));
    assertEquals(CheckpointResumeRoute.Reason.MISSING_CONNECTION_PROOF,
        CheckpointResumeRoute.decide(() -> model, null, true).reason());
  }

  static RunLlmConnection connection(
      String model, String registration, int timeout, Map<String, String> transport) {
    return new RunLlmConnection("plan", true, LlmProvider.CHATGPT_PLAN, LlmAuthentication.CHATGPT_OAUTH,
        "fixture-account", registration,
        new ResolvedLlmEndpoint("plan", 1, LlmApiType.RESPONSES, "https://api.openai.com/v1",
            "chat-endpoint:plan", model, new LlmCapabilities(ReasoningReplayMode.ENCRYPTED, null),
            null, null, Duration.ofSeconds(timeout)),
        Map.of(), Map.of(), transport);
  }
}
