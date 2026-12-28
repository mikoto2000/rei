package dev.mikoto2000.rei.subagent;

import dev.mikoto2000.rei.modeloptions.LlmModelName;
import dev.mikoto2000.rei.modeloptions.LocalDelegationModels;
import dev.mikoto2000.rei.subagent.delegation.AgentBackend;
import dev.mikoto2000.rei.subagent.delegation.AuthorizedRequest;
import dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/** Runs the existing bounded tool and result pipeline against a fixed local connection. */
@Component
public final class LocalAgentBackend implements AgentBackend<LocalAgentBackend.Config> {
  private static final Set<String> LOCAL_READ_TOOLS =
      Set.of(
          "readMultiFile",
          "grepMultiQuery",
          "searchAndRead",
          "readPdfFile",
          "searchFilePage",
          "readRawToolResult");

  public record Config(LocalDelegationModels.Bound connection) implements BackendConfig {
    @Override
    public Set<String> capabilities() {
      return connection.capabilities();
    }

    @Override
    public String selectedModel() {
      return connection.selectedModel();
    }
  }

  private final SubAgentRunner runner;
  private final LocalDelegationModels models;

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "The injected runner is the shared execution service and owns cancellation.")
  public LocalAgentBackend(SubAgentRunner runner, LocalDelegationModels models) {
    this.runner = runner;
    this.models = models;
  }

  @Override
  public Descriptor<Config> descriptor() {
    return new Descriptor<>("rei", Config.class);
  }

  public boolean knowsConnection(String id) {
    return models.knowsConnection(id);
  }

  public LocalDelegationModels.Bound connection(String id, String model) {
    return models.bindLocalModel(id, model);
  }

  public Config resolve(DelegationDefinitions.Profile profile, String model) {
    if (!"rei".equals(profile.type())) throw new DelegationProblem(Code.BACKEND_UNSUPPORTED);
    return new Config(connection(profile.connection(), model));
  }

  public void requireInstalledLocal() {
    if (!runner.installed()) throw new DelegationProblem(Code.DELEGATION_UNAVAILABLE);
    runner.checkLocal();
  }

  public SubAgentRunner.ShellCancellation prepareShellCancellation(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner) {
    return runner.prepareShellCancellation(owner);
  }

  public static boolean supportsLocalTool(String tool) {
    return LOCAL_READ_TOOLS.contains(tool);
  }

  @Override
  public CompletionStage<Run> start(AuthorizedRequest<Config> request, ObservationSink sink) {
    runner.checkLocal();
    request.checkActive();
    if (!request.definition().requestedTools().stream()
        .allMatch(LocalAgentBackend::supportsLocalTool))
      throw new DelegationProblem(Code.LOCAL_TOOL_DENIED);
    var connection = request.pinned().connection();
    var observed = new AtomicReference<>(LlmModelName.UNKNOWN);
    var result = new CompletableFuture<SubAgentResult>();
    Thread worker =
        Thread.startVirtualThread(() -> {
          try {
            request.checkActive();
            sink.observe("RUNNING");
            var response =
                runner.runPinned(
                    request,
                    observeModel(
                        connection.model().get(),
                        value -> {
                          if (connection.capabilities().contains("parent-model-proof"))
                            observed.updateAndGet(previous ->
                                LlmModelName.UNKNOWN.equals(previous) || previous.equals(value)
                                    ? value
                                    : "[CONFLICT]");
                          else observed.set(value);
                        },
                        request),
                    connection.options());
            sink.observe(response.status().name());
            result.complete(response);
          } catch (RuntimeException | Error failed) {
            result.completeExceptionally(failed);
          }
        });
    return CompletableFuture.completedFuture(
        new Run(result.minimalCompletionStage(), worker::interrupt, observed::get));
  }

  private ChatModel observeModel(
      ChatModel delegate, Consumer<String> observation, AuthorizedRequest<Config> request) {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    return new ChatModel() {
      private void check(Prompt prompt) {
        var tools =
            prompt.getInstructions().stream()
                .filter(org.springframework.ai.chat.messages.ToolResponseMessage.class::isInstance)
                .map(org.springframework.ai.chat.messages.ToolResponseMessage.class::cast)
                .flatMap(message -> message.getResponses().stream())
                .map(org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse::name)
                .distinct()
                .toList();
        runner.checkLocal();
        request.checkModel(tools, calls.incrementAndGet());
      }

      @Override
      public ChatOptions getOptions() {
        return delegate.getOptions();
      }

      @Override
      public ChatResponse call(Prompt prompt) {
        if (request.childId() != null) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
        check(prompt);
        var response = delegate.call(prompt);
        observed(response);
        return response;
      }

      @Override
      public Flux<ChatResponse> stream(Prompt prompt) {
        if (request.childId() != null) {
          return new Flux<ChatResponse>() {
            private void observeUsage(ChatResponse response) {
              dev.mikoto2000.rei.modelmessage.ModelTokenUsage usage;
              try {
                usage = dev.mikoto2000.rei.modelmessage.ModelTokenUsage.from(response);
              } catch (IllegalArgumentException malformed) {
                usage = null;
              }
              request.usage(
                  response.getMetadata() == null ? null : response.getMetadata().getId(), usage);
            }

            @Override
            public void subscribe(reactor.core.CoreSubscriber<? super ChatResponse> subscriber) {
              try {
                check(prompt);
                request.subscribe(() ->
                    delegate.stream(prompt)
                        .publishOn(reactor.core.scheduler.Schedulers.parallel())
                        .doOnNext(response -> {
                          observeUsage(response);
                          if (response.hasToolCalls())
                            throw new DelegationProblem(Code.LOCAL_TOOL_DENIED);
                          observed(response);
                        })
                        .doOnComplete(() -> request.endUsage(true))
                        .doOnCancel(() -> request.endUsage(false))
                        .doOnError(ignored -> request.endUsage(false))
                        .doOnDiscard(ChatResponse.class, this::observeUsage)
                        .subscribe(subscriber));
              } catch (RuntimeException failure) {
                reactor.core.publisher.Operators.error(subscriber, failure);
              }
            }
          };
        }
        return Flux.defer(() -> {
          check(prompt);
          return delegate.stream(prompt).doOnNext(this::observed);
        });
      }

      private void observed(ChatResponse response) {
        if (response == null || response.getMetadata() == null) return;
        String model = LlmModelName.normalize(response.getMetadata().getModel());
        if (!LlmModelName.UNKNOWN.equals(model)) observation.accept(model);
        else if (request.pinned().connection().capabilities().contains("parent-model-proof"))
          observation.accept("[MISSING]");
      }
    };
  }
}
