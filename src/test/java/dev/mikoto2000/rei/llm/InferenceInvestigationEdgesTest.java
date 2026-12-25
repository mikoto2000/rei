package dev.mikoto2000.rei.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.openai.errors.OpenAIRetryableException;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.BoundedToolLoop;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.LlmResponseCompletedPayload;
import dev.mikoto2000.rei.timing.TimingRecorder.Category;
import dev.mikoto2000.rei.timing.TimingRecorder.Status;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

class InferenceInvestigationEdgesTest {
  @TempDir Path root;
  private final AgentEventFactory events = new AgentEventFactory(Clock.systemUTC());
  private final InferenceInvestigationCapture capture = new InferenceInvestigationCapture();

  @Test
  void retryAttemptsShareLogicalIdentity() throws IOException {
    var owner = begin("bounded-retry", null);
    var prompt = prompt(owner);
    var fake = mock(ChatModel.class);
    when(fake.stream(any(Prompt.class)))
        .thenReturn(Flux.error(new OpenAIRetryableException("fixture")))
        .thenReturn(Flux.just(reply()));
    var wrapped = capture.wrap(fake, events, capture::accept);
    var steps = new AtomicInteger(2);
    var retries = new BoundedToolLoop.ModelRetries(1);
    var result =
        new BoundedToolLoop()
            .runWithHistory(wrapped, prompt, steps, owner, () -> {}, null, retries)
            .block(Duration.ofSeconds(5));
    assertThat(result.output()).isEqualTo("ok");
    assertThat(steps).hasValue(0);
    assertThat(retries.attempts()).isEqualTo(1);
    assertThat(capture.starts(owner.runId())).isEqualTo(2);
    var spans = finish(owner, Status.SUCCESS, Map.of("budgetSteps", 2, "retries", 1)).spans();
    var llm = spans.stream().filter(span -> span.category() == Category.LLM).toList();
    assertThat(llm).hasSize(2);
    assertThat(llm.getFirst().requestId()).isEqualTo(llm.getLast().requestId());
    assertThat(llm.getFirst().attemptId()).isNotEqualTo(llm.getLast().attemptId());
  }

  @Test
  void overlappingStreamsAndExplicitChildKeepTheirOwnObservations() throws IOException {
    var parent = begin("edges-parent", null);
    var child = begin("edges-child", parent.runId());
    var subscribed = new AtomicInteger();
    var stop = new AtomicBoolean();
    var first = Sinks.<ChatResponse>one();
    var firstFake = mock(ChatModel.class);
    when(firstFake.stream(any(Prompt.class)))
        .thenAnswer(call -> {
          subscribed.incrementAndGet();
          return first.asMono().flux();
        });
    var never = mock(ChatModel.class);
    when(never.stream(any(Prompt.class)))
        .thenAnswer(call -> {
          subscribed.incrementAndGet();
          return Flux.never();
        });
    var chat =
        capture.wrap(
            firstFake,
            events,
            event -> {
              capture.accept(event);
              if (event.payload() instanceof LlmResponseCompletedPayload) capture.accept(event);
            });
    var auxiliary =
        capture.wrap(LlmFeature.AGENT_SKILLS, never, events, capture::accept, runId -> stop.get());
    var finished = chat.stream(prompt(parent)).collectList().toFuture();
    var pending = auxiliary.stream(prompt(parent)).subscribe();
    try {
      assertThat(subscribed).hasValue(2);
      first.emitValue(reply(), Sinks.EmitFailureHandler.FAIL_FAST);
      assertThat(finished.orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join()).hasSize(1);
      stop.set(true);
    } finally {
      pending.dispose();
    }

    // Guard cancellation before delegation yields a failure row without a start.
    assertThatThrownBy(() -> auxiliary.stream(prompt(parent)).blockLast())
        .isInstanceOf(CancellationException.class);
    assertThat(subscribed).hasValue(2);
    assertThat(capture.starts(parent.runId())).isEqualTo(2);
    var spans = finish(parent, Status.CANCELLED, Map.of("fakeCalls", subscribed.get())).spans();
    var firstSpan = spans.getFirst();
    var cancelled = spans.get(1);
    assertThat(cancelled.startNanos()).isLessThan(firstSpan.endNanos());
    assertThat(cancelled.status()).isEqualTo(Status.CANCELLED);

    var childFake = mock(ChatModel.class);
    when(childFake.call(any(Prompt.class))).thenReturn(reply());
    var result = capture.wrap(childFake, events, capture::accept).call(prompt(child));
    assertThat(result.getResult().getOutput().getText()).isEqualTo("ok");
    verify(childFake, never()).stream(any(Prompt.class));
    assertThat(capture.starts(child.runId())).isEqualTo(1);
    finish(child, Status.SUCCESS, Map.of("fakeCalls", 1));
  }

  private AgentRunContext begin(String runId, String parentRunId) {
    var owner = new AgentRunContext(runId, "synthetic-session", root, "synthetic-project");
    capture.store().beginRun(runId, owner.projectId(), owner.conversationId());
    capture.accept(events.runStarted(runId, "fixture", parentRunId).withOwnership(owner));
    return owner;
  }

  private dev.mikoto2000.rei.timing.TimingRecorder.Run finish(
      AgentRunContext owner, Status status, Map<String, Integer> counters) throws IOException {
    capture.store().finishRun(owner.runId(), status);
    var run =
        capture
            .store()
            .snapshot(owner.projectId(), owner.conversationId(), owner.runId())
            .orElseThrow();
    capture.save(owner.runId(), run, counters);
    return run;
  }

  private static Prompt prompt(AgentRunContext owner) {
    return new Prompt(
        "fixture",
        OpenAiChatOptions.builder()
            .model("fixture-requested")
            .toolContext(Map.of(AgentRunContext.class.getName(), owner))
            .build());
  }

  private static ChatResponse reply() {
    return new ChatResponse(
        List.of(new Generation(new AssistantMessage("ok"))),
        ChatResponseMetadata.builder().model("fixture-responded").build());
  }
}
