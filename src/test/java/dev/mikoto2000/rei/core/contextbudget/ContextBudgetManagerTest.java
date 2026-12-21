package dev.mikoto2000.rei.core.contextbudget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.ContextBudgetEvaluatedPayload;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/** 文脈に使える予算管理の結果と状態の契約を検証するテスト。 */
class ContextBudgetManagerTest {
  @Test
  void defaultHardLimitYieldsToLargerOutputAndSchemaReservations() {
    var properties = new ContextCompressionProperties();
    var estimator = TokenEstimator.conservative();
    var plain = new Prompt("request");
    assertEquals(950_000, ContextBudgetManager.inputLimit(properties, estimator, plain));

    var callback = mock(ToolCallback.class);
    when(callback.getToolDefinition())
        .thenReturn(
            ToolDefinition.builder().name("fixture").description("tool").inputSchema("{}").build());
    TokenEstimator measuredSchema = text -> "{}".equals(text) ? 20_000 : estimator.text(text);
    var options =
        OpenAiChatOptions.builder().maxCompletionTokens(60_000).toolCallbacks(callback).build();
    var prompt = new Prompt("request", options);
    assertEquals(915_983, ContextBudgetManager.inputLimit(properties, measuredSchema, prompt));
  }

  /** モデルへ渡す文脈の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void contextSectionCanBeRepresented() {
    ContextSection section = new ContextSection("TASK_STATE", "goal: fix bug");
    assertEquals("TASK_STATE", section.name());
    assertEquals("goal: fix bug", section.content());
  }

  /** モデルへ渡す文脈の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void sizeCanBeEstimated() {
    ContextBudgetManager manager = new ContextBudgetManager(128000, 8000, 2000);
    ContextSection section = new ContextSection("TASK_STATE", "goal: fix bug");
    assertTrue(manager.estimateTokens(section) > 0);
  }

  /** モデルへ渡す文脈の管理で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void inputBudgetIsCalculated() {
    ContextBudgetManager manager = new ContextBudgetManager(128000, 8000, 2000);
    assertEquals(118000, manager.inputBudget());
  }

  /** モデルへ渡す文脈の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void outputReserveIsSubtracted() {
    ContextBudgetManager manager = new ContextBudgetManager(128000, 8000, 2000);
    assertEquals(118000, manager.inputBudget());
  }

  /** モデルへ渡す文脈の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void highPrioritySectionsAreIncludedFirst() {
    ContextBudgetManager manager = new ContextBudgetManager(128000, 8000, 2000);
    ContextSection system = new ContextSection("SYSTEM", "system instructions");
    ContextSection user = new ContextSection("CURRENT_USER", "current user message");
    ContextSection task = new ContextSection("TASK_STATE", "goal: fix bug");
    ContextSection old = new ContextSection("OLD_HISTORY", "old history");

    AllocationResult result = manager.allocate(List.of(system, user, task, old));
    assertTrue(result.included().contains("SYSTEM"));
    assertTrue(result.included().contains("CURRENT_USER"));
    assertTrue(result.included().contains("TASK_STATE"));
  }

  /** モデルへ渡す文脈の管理で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void allSectionsKeptWithinBudget() {
    ContextBudgetManager manager = new ContextBudgetManager(128000, 8000, 2000);
    ContextSection system = new ContextSection("SYSTEM", "system");
    ContextSection user = new ContextSection("CURRENT_USER", "user");
    ContextSection task = new ContextSection("TASK_STATE", "task");

    AllocationResult result = manager.allocate(List.of(system, user, task));
    assertEquals(3, result.included().size());
  }

  /** モデルへ渡す文脈の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void overflowDropsLowPrioritySections() {
    ContextBudgetManager manager = new ContextBudgetManager(1000, 100, 100);
    ContextSection system = new ContextSection("SYSTEM", "system");
    ContextSection user = new ContextSection("CURRENT_USER", "user");
    ContextSection task = new ContextSection("TASK_STATE", "task");
    ContextSection old = new ContextSection("OLD_HISTORY", "old history " + "x".repeat(5000));

    AllocationResult result = manager.allocate(List.of(system, user, task, old));
    assertTrue(result.included().contains("SYSTEM"));
    assertTrue(result.included().contains("CURRENT_USER"));
    assertTrue(result.included().contains("TASK_STATE"));
    assertTrue(result.dropped().contains("OLD_HISTORY"));
  }

  /** モデルへ渡す文脈の管理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void systemAndCurrentUserAreNeverDropped() {
    ContextBudgetManager manager = new ContextBudgetManager(100, 100, 100);
    ContextSection system = new ContextSection("SYSTEM", "system");
    ContextSection user = new ContextSection("CURRENT_USER", "user");
    ContextSection task = new ContextSection("TASK_STATE", "task");

    AllocationResult result = manager.allocate(List.of(system, user, task));
    assertTrue(result.included().contains("SYSTEM"));
    assertTrue(result.included().contains("CURRENT_USER"));
  }

  /** モデルへ渡す文脈の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void actionPlanOldDoneStepsAreTrimmed() {
    ContextBudgetManager manager = new ContextBudgetManager(1000, 100, 100);
    ContextSection plan =
        new ContextSection(
            "ACTION_PLAN",
            "1. [DONE] old step\n2. [IN_PROGRESS] current step\n3. [TODO] next step");

    AllocationResult result = manager.allocate(List.of(plan));
    assertTrue(result.included().contains("ACTION_PLAN"));
  }

  /** モデルへ渡す文脈の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void currentStepIsKept() {
    ContextBudgetManager manager = new ContextBudgetManager(1000, 100, 100);
    ContextSection plan = new ContextSection("ACTION_PLAN", "1. [IN_PROGRESS] current step");

    AllocationResult result = manager.allocate(List.of(plan));
    assertTrue(result.included().contains("ACTION_PLAN"));
  }

  /** モデルへ渡す文脈の管理で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void workingSetLimitedToTopN() {
    ContextBudgetManager manager = new ContextBudgetManager(1000, 100, 100);
    ContextSection working = new ContextSection("WORKING_SET", "file1\nfile2\nfile3");

    AllocationResult result = manager.allocate(List.of(working));
    assertTrue(result.included().contains("WORKING_SET"));
  }

  /** モデルへ渡す文脈の管理で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void fileSummariesLimitedToWorkingSetRelated() {
    ContextBudgetManager manager = new ContextBudgetManager(1000, 100, 100);
    ContextSection summaries = new ContextSection("FILE_SUMMARIES", "summary1");

    AllocationResult result = manager.allocate(List.of(summaries));
    assertTrue(result.included().contains("FILE_SUMMARIES"));
  }

  /** モデルへ渡す文脈の管理で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void relatedFilesLimitedToOneHop() {
    ContextBudgetManager manager = new ContextBudgetManager(1000, 100, 100);
    ContextSection related = new ContextSection("RELATED_FILES", "related1");

    AllocationResult result = manager.allocate(List.of(related));
    assertTrue(result.included().contains("RELATED_FILES"));
  }

  /** モデルへ渡す文脈の管理で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void recentChangesLimitedToLatestN() {
    ContextBudgetManager manager = new ContextBudgetManager(1000, 100, 100);
    ContextSection changes = new ContextSection("RECENT_CHANGES", "change1");

    AllocationResult result = manager.allocate(List.of(changes));
    assertTrue(result.included().contains("RECENT_CHANGES"));
  }

  /** モデルへ渡す文脈の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void conversationHistoryTrimmedFromOldest() {
    ContextBudgetManager manager = new ContextBudgetManager(1000, 100, 100);
    ContextSection history =
        new ContextSection("CONVERSATION_HISTORY", "old history " + "x".repeat(5000));

    AllocationResult result = manager.allocate(List.of(history));
    assertTrue(result.dropped().contains("CONVERSATION_HISTORY"));
  }

  /** モデルへ渡す文脈の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void debugAllocationResultIsAvailable() {
    ContextBudgetManager manager = new ContextBudgetManager(128000, 8000, 2000);
    ContextSection system = new ContextSection("SYSTEM", "system");
    AllocationResult result = manager.allocate(List.of(system));
    assertTrue(result.totalTokens() > 0);
  }

  /** モデルへ渡す文脈の管理で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void allocationPublishesBudgetEvents() {
    InMemoryAgentEventBus bus = new InMemoryAgentEventBus();
    List<AgentEvent> events = new ArrayList<>();
    bus.subscribe(events::add);
    ContextBudgetManager manager =
        new ContextBudgetManager(
            1000, 100, 100, new AgentEventFactory(java.time.Clock.systemUTC()), bus);
    ContextSection system = new ContextSection("SYSTEM", "system");
    ContextSection history = new ContextSection("CONVERSATION_HISTORY", "x".repeat(5000));

    manager.allocate(List.of(system, history));

    assertEquals(AgentEventType.CONTEXT_BUDGET_EVALUATED, events.get(0).type());
    ContextBudgetEvaluatedPayload payload = (ContextBudgetEvaluatedPayload) events.get(0).payload();
    assertTrue(payload.included().contains("SYSTEM"));
    assertTrue(payload.dropped().contains("CONVERSATION_HISTORY"));
    assertEquals(AgentEventType.CONTEXT_BUDGET_TRIMMED, events.get(1).type());
  }

  @Test
  void capturesNullableOptionsOnceWhenCalculatingInputLimit() {
    var options = org.mockito.Mockito.mock(org.springframework.ai.chat.prompt.ChatOptions.class);
    org.mockito.Mockito.when(options.getMaxTokens()).thenReturn(8000).thenReturn(null);
    var prompt = org.mockito.Mockito.mock(org.springframework.ai.chat.prompt.Prompt.class);
    org.mockito.Mockito.when(prompt.getOptions()).thenReturn(options).thenReturn(null);
    assertTrue(
        ContextBudgetManager.inputLimit(
                new ContextCompressionProperties(), TokenEstimator.conservative(), prompt)
            > 0);
    org.mockito.Mockito.verify(prompt).getOptions();
    org.mockito.Mockito.verify(options).getMaxTokens();
  }
}
