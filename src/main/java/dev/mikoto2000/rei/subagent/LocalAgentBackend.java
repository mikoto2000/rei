package dev.mikoto2000.rei.subagent;

import dev.mikoto2000.rei.modeloptions.LlmModelName;
import dev.mikoto2000.rei.modeloptions.LocalDelegationModels;
import dev.mikoto2000.rei.subagent.delegation.AgentBackend;
import dev.mikoto2000.rei.subagent.delegation.AuthorizedRequest;
import dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions;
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
    if (!"rei".equals(profile.type())) throw new IllegalArgumentException("BACKEND_UNSUPPORTED");
    return new Config(connection(profile.connection(), model));
  }

  public static boolean supportsLocalTool(String tool) {
    return LOCAL_READ_TOOLS.contains(tool);
  }

  @Override
  public CompletionStage<Run> start(AuthorizedRequest<Config> request, ObservationSink sink) {
    request.checkActive();
    if (!request.definition().requestedTools().stream()
        .allMatch(LocalAgentBackend::supportsLocalTool))
      throw new IllegalArgumentException("LOCAL_TOOL_DENIED");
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
                    observeModel(connection.model().get(), observed::set),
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

  private static ChatModel observeModel(ChatModel delegate, Consumer<String> observation) {
    return new ChatModel() {
      @Override
      public ChatOptions getOptions() {
        return delegate.getOptions();
      }

      @Override
      public ChatResponse call(Prompt prompt) {
        var response = delegate.call(prompt);
        observed(response);
        return response;
      }

      @Override
      public Flux<ChatResponse> stream(Prompt prompt) {
        return delegate.stream(prompt).doOnNext(this::observed);
      }

      private void observed(ChatResponse response) {
        if (response == null || response.getMetadata() == null) return;
        String model = LlmModelName.normalize(response.getMetadata().getModel());
        if (!LlmModelName.UNKNOWN.equals(model)) observation.accept(model);
      }
    };
  }
}
