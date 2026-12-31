package dev.mikoto2000.rei.llm.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.durable.DurableTaskStore;
import dev.mikoto2000.rei.llm.LlmApiType;
import dev.mikoto2000.rei.llm.LlmAuthentication;
import dev.mikoto2000.rei.llm.LlmCapabilities;
import dev.mikoto2000.rei.llm.LlmProvider;
import dev.mikoto2000.rei.llm.ReasoningReplayMode;
import dev.mikoto2000.rei.llm.ResolvedLlmEndpoint;
import dev.mikoto2000.rei.llm.RunLlmConnection;
import dev.mikoto2000.rei.modeloptions.ToolReplayCompatibility;
import dev.mikoto2000.rei.review.ReviewCoverageLedger;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.sqlite.SQLiteDataSource;

/** #808: saved discovery visibility is only reused for the exact accepted destination. */
class ToolDiscoveryResumeCompatibilityTest {
  @TempDir Path dir;

  @Test
  void timeoutOnlyDifferenceStillMatchesSavedDiscovery() {
    var store = store();
    var owner = owner("run");
    var saved = connection("fixture-model", "account", 17);
    store.save(
        owner,
        new ToolDiscoveryStore.Saved(
            new RunToolAvailability.Saved(Map.of(), 0, 0),
            Map.of(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).fingerprint(),
            Map.of(),
            Set.of(),
            Map.of(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).diagnostics(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).replayBinding()));
    var discovery = discovery(store, true);
    assertThat(discovery.resumeCompatibility(owner, connection("fixture-model", "account", 40)))
        .isEqualTo(ToolReplayCompatibility.MATCH);
  }

  @Test
  void differentModelOrAccountIsAConnectionMismatchWhenNothingWasRetained() {
    var store = store();
    var owner = owner("run");
    var saved = connection("fixture-model", "account", 17);
    store.save(
        owner,
        new ToolDiscoveryStore.Saved(
            new RunToolAvailability.Saved(Map.of(), 0, 0),
            Map.of(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).fingerprint(),
            Map.of(),
            Set.of(),
            Map.of(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).diagnostics(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).replayBinding()));
    var discovery = discovery(store, true);
    assertThat(discovery.resumeCompatibility(owner, connection("other-model", "account", 17)))
        .isEqualTo(ToolReplayCompatibility.CONNECTION_MISMATCH);
    assertThat(discovery.resumeCompatibility(owner, connection("fixture-model", "other", 17)))
        .isEqualTo(ToolReplayCompatibility.CONNECTION_MISMATCH);
  }

  @Test
  void retainedOperationsNeverReplayAcrossAChangedConnection() {
    var store = store();
    var owner = owner("run");
    var saved = connection("fixture-model", "account", 17);
    store.save(
        owner,
        new ToolDiscoveryStore.Saved(
            new RunToolAvailability.Saved(Map.of(), 0, 0),
            Map.of(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).fingerprint(),
            Map.of("review-durable", Set.of("task")),
            Set.of(),
            Map.of(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).diagnostics(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).replayBinding()));
    var discovery = discovery(store, true);
    assertThat(discovery.resumeCompatibility(owner, connection("other-model", "account", 17)))
        .isEqualTo(ToolReplayCompatibility.RETAINED_OPERATIONS);
  }

  @Test
  void missingSavedVisibilityAndConversationModeCannotReplayDiscovery() {
    var store = store();
    var owner = owner("run");
    var discovery = discovery(store, true);
    assertThat(discovery.resumeCompatibility(owner, connection("fixture-model", "account", 17)))
        .isEqualTo(ToolReplayCompatibility.NO_SAVED_VISIBILITY);
    var conversation =
        new AgentRunContext(
            "conversation",
            "session",
            dir,
            "project",
            AgentRunContext.RequestSource.SHELL,
            AgentRunContext.Mode.CONVERSATION);
    assertThat(
            discovery.resumeCompatibility(conversation, connection("fixture-model", "account", 17)))
        .isEqualTo(ToolReplayCompatibility.NO_SAVED_VISIBILITY);
  }

  @Test
  void disabledDiscoveryDoesNotReuseSavedVisibility() {
    var store = store();
    var owner = owner("run");
    var saved = connection("fixture-model", "account", 17);
    store.save(
        owner,
        new ToolDiscoveryStore.Saved(
            new RunToolAvailability.Saved(Map.of(), 0, 0),
            Map.of(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).fingerprint(),
            Map.of(),
            Set.of(),
            Map.of(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).diagnostics(),
            ToolDiscoveryEndpoint.forCheckpoint(saved, owner.mode()).replayBinding()));
    assertThat(
            discovery(store, false)
                .resumeCompatibility(owner, connection("fixture-model", "account", 17)))
        .isEqualTo(ToolReplayCompatibility.CONNECTION_MISMATCH);
  }

  private AgentRunContext owner(String run) {
    return new AgentRunContext(
        run,
        "session",
        dir,
        "project",
        AgentRunContext.RequestSource.SHELL,
        AgentRunContext.Mode.EXCLUSIVE);
  }

  private ToolDiscoveryStore store() {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + dir.resolve("discovery-" + java.util.UUID.randomUUID() + ".db"));
    var beans = new DefaultListableBeanFactory();
    return new ToolDiscoveryStore(
        source,
        beans.getBeanProvider(ReviewCoverageLedger.class),
        beans.getBeanProvider(DurableTaskStore.class));
  }

  private static ToolDiscovery discovery(ToolDiscoveryStore store, boolean enabled) {
    var beans = new DefaultListableBeanFactory();
    beans.registerSingleton("store", store);
    var properties = new ToolDiscoveryProperties();
    properties.setEnabled(enabled);
    return new ToolDiscovery(properties, beans.getBeanProvider(ToolDiscoveryStore.class));
  }

  private static RunLlmConnection connection(String model, String account, int timeoutSeconds) {
    return new RunLlmConnection(
        "plan",
        true,
        LlmProvider.CHATGPT_PLAN,
        LlmAuthentication.CHATGPT_OAUTH,
        account,
        "registration",
        new ResolvedLlmEndpoint(
            "plan",
            1,
            LlmApiType.RESPONSES,
            "https://api.openai.com/v1",
            "chat-endpoint:plan",
            model,
            new LlmCapabilities(ReasoningReplayMode.ENCRYPTED, null),
            null,
            null,
            Duration.ofSeconds(timeoutSeconds)),
        Map.of(),
        Map.of());
  }
}
