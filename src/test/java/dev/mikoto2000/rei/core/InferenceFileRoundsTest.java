package dev.mikoto2000.rei.core;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration;
import dev.mikoto2000.rei.core.policy.ActionCapability;
import dev.mikoto2000.rei.core.policy.ToolPermissionGuard;
import dev.mikoto2000.rei.core.policy.ToolPermissionPolicy;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.core.stagnation.ProgressEvaluator;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.core.stagnation.StagnationChatModel;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.llm.InferenceInvestigationCapture;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import dev.mikoto2000.rei.timing.TimingRecorder.Status;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;

/** Compares tool rounds with the same real read callback, permissions and budget. */
class InferenceFileRoundsTest {
  @TempDir Path root;
  private final InferenceInvestigationCapture capture = new InferenceInvestigationCapture();
  private final AgentEventFactory events = new AgentEventFactory(Clock.systemUTC());

  @Test
  void fileRoundCountDependsOnTheAssistantBatch() throws IOException {
    Files.writeString(root.resolve("a.txt"), "fixture alpha\n");
    Files.writeString(root.resolve("b.txt"), "fixture beta\n");
    var a = read("a", "{\"path\":\"a.txt\"}");
    var b = read("b", "{\"path\":\"b.txt\"}");
    var both = read("ab", "{\"path\":\"a.txt\"},{\"path\":\"b.txt\"}");
    var split = run("files-split", List.of(List.of(a), List.of(b)));
    assertThat(run("files-siblings", List.of(List.of(a, b)))).containsExactlyElementsOf(split);
    assertThat(run("files-multi", List.of(List.of(both)))).containsExactlyElementsOf(split);
    assertThat(run("files-repeat", List.of(List.of(both), List.of(a))))
        .containsExactly(split.get(0), split.get(1), split.get(0));
  }

  private List<Tools.ReadFileResult> run(String label, List<List<AssistantMessage.ToolCall>> rounds)
      throws IOException {
    var reads = new AtomicInteger();
    var observedFiles = new ArrayList<Tools.ReadFileResult>();
    var owner = new AgentRunContext(label, "files", root, "fixture");
    var budget = new OutputLimitRunBudget(2, 5);
    var context =
        new RunExecutionContext(
            label, budget, new ProgressEvaluator(root, null), events, capture::accept);
    context.setRunContext(owner);
    context.setToolPermissionGuard(
        new ToolPermissionGuard(
            new ToolPermissionPolicy(
                new ToolPermissionProperties(
                    true, Set.of(ActionCapability.READ), Set.of(), Map.of())),
            events,
            capture::accept));
    var tools =
        new Tools() {
          @Override
          List<ReadFileResult> readMultiFile(List<ReadFileRequest> files) throws IOException {
            reads.incrementAndGet();
            var result = super.readMultiFile(files, root);
            assertThat(result)
                .allSatisfy(file -> {
                  assertThat(file.error()).isNull();
                  assertThat(file.version()).isNotBlank();
                  assertThat(file.nextRead()).isNull();
                  assertThat(file.truncated()).isFalse();
                });
            observedFiles.addAll(result);
            return result;
          }
        };
    var callback =
        Arrays.stream(DeliveryToolRegistration.provider(tools).getToolCallbacks())
            .filter(c -> c.getToolDefinition().name().equals("readMultiFile"))
            .findFirst()
            .orElseThrow();
    var calls = new AtomicInteger();
    var fake =
        new ChatModel() {
          @Override
          public ChatResponse call(Prompt prompt) {
            throw new AssertionError("Expected streaming");
          }

          @Override
          public Flux<ChatResponse> stream(Prompt prompt) {
            int round = calls.getAndIncrement();
            var output = AssistantMessage.builder();
            if (round < rounds.size()) {
              output.content("").toolCalls(rounds.get(round));
            } else {
              String delivered =
                  prompt.getInstructions().stream()
                      .filter(ToolResponseMessage.class::isInstance)
                      .map(ToolResponseMessage.class::cast)
                      .flatMap(message -> message.getResponses().stream())
                      .map(ToolResponseMessage.ToolResponse::responseData)
                      .collect(java.util.stream.Collectors.joining());
              assertThat(delivered).contains("a.txt", "b.txt", "fixture alpha", "fixture beta");
              output.content("both verified");
            }
            return Flux.just(new ChatResponse(List.of(new Generation(output.build()))));
          }
        };
    capture.store().beginRun(label, owner.projectId(), owner.conversationId());
    context.consumeNextLlmCall();
    var options =
        OpenAiChatOptions.builder()
            .model("fixture-read")
            .toolCallbacks(List.of(callback))
            .toolContext(Map.of(RunExecutionContext.KEY, context))
            .build();
    var result =
        new StagnationChatModel(capture.wrap(fake, events, capture::accept))
            .call(new Prompt("Compare both files", options));
    assertThat(result.getResult().getOutput().getText()).isEqualTo("both verified");
    assertThat(calls).hasValue(rounds.size() + 1);
    assertThat(reads).hasValue(rounds.stream().mapToInt(List::size).sum());
    assertThat(capture.starts(label)).isEqualTo(calls.get());
    assertThat(budget.snapshot().llmCalls()).isEqualTo(calls.get());
    capture.store().finishRun(label, Status.SUCCESS);
    capture.save(
        label,
        capture.store().snapshot("fixture", "files", label).orElseThrow(),
        Map.of(
            "fakeCalls",
            calls.get(),
            "toolCallbacks",
            reads.get(),
            "budgetCalls",
            budget.snapshot().llmCalls()));
    return observedFiles;
  }

  private static AssistantMessage.ToolCall read(String id, String files) {
    return new AssistantMessage.ToolCall(
        id, "function", "readMultiFile", "{\"files\":[" + files + "]}");
  }
}
