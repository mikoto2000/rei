package dev.mikoto2000.rei.core.stagnation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.contextbudget.ContextAssembler;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.test.util.ReflectionTestUtils;

/** Recovery must preserve available authority and reject missing tool options safely. */
class StagnationReviewRecoveryOptionsTest {
  private static final String RECOVERY = "rei.incompleteReviewRecovery";

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void unsupportedOptionsCannotContinueAnIncompleteReviewOrSpendItsReplanBudget(boolean absent) {
    var context = context();
    var model = model();
    var prompt =
        new Prompt("review", absent ? null : ChatOptions.builder().model("plain-model").build());

    assertThat(recovery(model, prompt, context)).isSameAs(prompt);
    assertThatThrownBy(() ->
            ReflectionTestUtils.invokeMethod(
                model, "continueIncompleteReview", prompt, null, context, 0L))
        .isInstanceOf(ExecutionStoppedException.class)
        .hasMessageContaining("REVIEW_PARTIAL");
    assertThat(context.progressSnapshot().budget().stagnationReplans()).isZero();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void missingRecoveryContextOrCallbacksLeavesThePromptUnchanged(boolean missingContext) {
    var options = mock(ToolCallingChatOptions.class);
    if (!missingContext) when(options.getToolContext()).thenReturn(Map.of(RECOVERY, true));
    var prompt = new Prompt("review", options);

    assertThat(recovery(model(), prompt, context())).isSameAs(prompt);
  }

  @ParameterizedTest
  @ValueSource(strings = {"auto", "none"})
  void recoveryRestrictsCallbacksAndPreservesConnectionOptionsAndExplicitToolChoice(String choice) {
    var required = tool("submitReviewWorkItem");
    var unrelated = tool("rewriteReport");
    var context = context();
    var configuredContext = Map.<String, Object>of(RECOVERY, true, "retained", "value");
    var options =
        OpenAiChatOptions.builder()
            .model("accepted-model")
            .temperature(0.2)
            .extraBody(Map.of("enable_thinking", false))
            .toolCallbacks(List.of(required, unrelated))
            .toolContext(configuredContext)
            .build();
    options = options.mutate().toolChoice(choice).build();
    var prompt = new Prompt("review", options);

    var recovered = recovery(model(), prompt, context);

    assertThat(recovered).isNotSameAs(prompt);
    assertThat(recovered.getOptions())
        .isInstanceOfSatisfying(
            OpenAiChatOptions.class,
            actual -> {
              assertThat(actual.getToolCallbacks()).containsExactly(required);
              assertThat(actual.getToolChoice())
                  .isEqualTo(choice.equals("auto") ? "required" : choice);
              assertThat(actual.getModel()).isEqualTo("accepted-model");
              assertThat(actual.getTemperature()).isEqualTo(0.2);
              assertThat(actual.getExtraBody()).containsEntry("enable_thinking", false);
              assertThat(actual.getToolContext()).containsAllEntriesOf(configuredContext);
            });
    assertThat(options.getToolCallbacks()).containsExactly(required, unrelated);
    assertThat(options.getToolChoice()).isEqualTo(choice);
  }

  @Test
  void recoveryUsesTheObservedNullableContextAndCallbackSnapshots() {
    var required = tool("submitReviewWorkItem");
    var unrelated = tool("rewriteReport");
    var configuredContext = Map.<String, Object>of(RECOVERY, true, "retained", "value");
    var options = mock(ToolCallingChatOptions.class);
    when(options.getToolContext()).thenReturn(configuredContext).thenReturn(null);
    when(options.getToolCallbacks()).thenReturn(List.of(required, unrelated)).thenReturn(null);
    when(options.mutate())
        .thenAnswer(invocation ->
            ToolCallingChatOptions.builder()
                .model("accepted-model")
                .toolContext(configuredContext));
    var prompt = new Prompt("review", options);

    var recovered = recovery(model(), prompt, context());

    assertThat(recovered.getOptions())
        .isInstanceOfSatisfying(
            ToolCallingChatOptions.class,
            actual -> {
              assertThat(actual.getToolCallbacks()).containsExactly(required);
              assertThat(actual.getToolContext()).containsAllEntriesOf(configuredContext);
              assertThat(actual.getModel()).isEqualTo("accepted-model");
            });
  }

  private static StagnationChatModel model() {
    var assembler = mock(ContextAssembler.class);
    when(assembler.reviewRecoveryTools(any())).thenReturn(Set.of("submitReviewWorkItem"));
    when(assembler.reviewContinuation(any())).thenReturn("pending review");
    return new StagnationChatModel(mock(ChatModel.class), assembler);
  }

  private static Prompt recovery(
      StagnationChatModel model, Prompt prompt, RunExecutionContext context) {
    return ReflectionTestUtils.invokeMethod(model, "reviewRecoveryPrompt", prompt, context);
  }

  private static RunExecutionContext context() {
    var context =
        new RunExecutionContext(
            "test-run",
            new OutputLimitRunBudget(2, 10),
            new ProgressEvaluator(Path.of(".")),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    context.setRunContext(
        new AgentRunContext("test-run", "session", Path.of(".").toAbsolutePath(), "project"));
    return context;
  }

  private static ToolCallback tool(String name) {
    var callback = mock(ToolCallback.class);
    when(callback.getToolDefinition())
        .thenReturn(
            ToolDefinition.builder()
                .name(name)
                .description("review tool")
                .inputSchema("{}")
                .build());
    return callback;
  }
}
