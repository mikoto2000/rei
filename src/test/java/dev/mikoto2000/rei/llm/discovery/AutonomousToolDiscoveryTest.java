package dev.mikoto2000.rei.llm.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.stagnation.ProgressEvaluator;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class AutonomousToolDiscoveryTest {
  private List<ToolCallback> definitions(Class<?>... types) {
    var callbacks = new ArrayList<ToolCallback>();
    for (var type : types)
      callbacks.addAll(
          List.of(
              MethodToolCallbackProvider.builder()
                  .toolObjects(org.mockito.Mockito.mock(type))
                  .build()
                  .getToolCallbacks()));
    return callbacks;
  }

  private ToolDiscovery.Session session(List<ToolCallback> callbacks, AgentRunContext.Mode mode) {
    var execution =
        new RunExecutionContext(
            "draft",
            new OutputLimitRunBudget(0, 8),
            new ProgressEvaluator(Path.of(".")),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    execution.setRunContext(
        new AgentRunContext(
            "draft",
            "conversation",
            Path.of("."),
            "project",
            AgentRunContext.RequestSource.SHELL,
            mode));
    var properties = new ToolDiscoveryProperties();
    properties.setEnabled(true);
    var discovery =
        new ToolDiscovery(
            properties, new DefaultListableBeanFactory().getBeanProvider(ToolDiscoveryStore.class));
    return discovery.start(prompt(callbacks), execution, callback -> callback);
  }

  private Prompt prompt(List<ToolCallback> callbacks) {
    return new Prompt(
        "投稿案を考える", OpenAiChatOptions.builder().model("fixture").toolCallbacks(callbacks).build());
  }

  private List<ToolCallback> visible(ToolDiscovery.Session session, List<ToolCallback> callbacks) {
    return ((ToolCallingChatOptions) session.project(prompt(callbacks)).getOptions())
        .getToolCallbacks();
  }

  private String search(ToolDiscovery.Session session, List<ToolCallback> callbacks, String name) {
    return visible(session, callbacks).stream()
        .filter(callback -> callback.getToolDefinition().name().equals("searchTools"))
        .findFirst()
        .orElseThrow()
        .call("{\"query\":\"" + name + "\"}");
  }

  @Test
  void readOnlyDraftResearchCanDiscoverConversationHistoryWithoutPublicationTools() {
    var callbacks =
        definitions(
            dev.mikoto2000.rei.conversation.ConversationHistoryTools.class,
            dev.mikoto2000.rei.activity.ActivityTools.class,
            dev.mikoto2000.rei.feed.FeedTools.class,
            dev.mikoto2000.rei.websearch.WebSearchTools.class,
            dev.mikoto2000.rei.urlfetch.UrlContentFetchTools.class);
    callbacks.removeIf(callback ->
        !dev.mikoto2000.rei.core.policy.ToolPermissionPolicy.intrinsicallyReadOnly(
            callback.getToolDefinition().name()));
    var session = session(callbacks, AgentRunContext.Mode.READ_ONLY);
    assertThat(search(session, callbacks, "getConversationHistory"))
        .contains("\"status\":\"added\"");
    assertThat(visible(session, callbacks))
        .extracting(callback -> callback.getToolDefinition().name())
        .contains("getConversationHistory", "searchConversationHistory")
        .doesNotContain("saveBlueskyDraft", "blueskyPost", "feedAdd");
  }

  @Test
  void ordinaryReiCanDiscoverDraftSavingWithoutLoadingDirectPublication() throws Exception {
    var callbacks = new ArrayList<>(ToolCatalogTest.all());
    callbacks.removeIf(callback ->
        java.util.Set.of(
                "blueskyPost",
                "saveBlueskyDraft",
                "getConversationHistory",
                "searchConversationHistory")
            .contains(callback.getToolDefinition().name()));
    callbacks.addAll(
        definitions(
            dev.mikoto2000.rei.autonomous.AutonomousDraftTools.class,
            dev.mikoto2000.rei.conversation.ConversationHistoryTools.class));
    var session = session(callbacks, AgentRunContext.Mode.EXCLUSIVE);
    assertThat(search(session, callbacks, "saveBlueskyDraft")).contains("\"status\":\"added\"");
    assertThat(visible(session, callbacks))
        .extracting(callback -> callback.getToolDefinition().name())
        .contains("saveBlueskyDraft")
        .doesNotContain("blueskyPost");
  }
}
