package dev.mikoto2000.rei.subagent;

import dev.mikoto2000.rei.llm.ChatConnectionService;
import dev.mikoto2000.rei.llm.LlmEndpointCapabilities;
import dev.mikoto2000.rei.llm.RunLlmConnection;
import dev.mikoto2000.rei.subagent.delegation.AgentBackend;
import dev.mikoto2000.rei.subagent.delegation.AuthorizedRequest;
import dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.springframework.stereotype.Component;

/** Runs the existing bounded tool and result pipeline against a fixed local connection. */
@Component
public final class LocalAgentBackend implements AgentBackend<LocalAgentBackend.Config> {
  private static final Set<String> LOCAL_READ_TOOLS = Set.of(
      "readMultiFile", "grepMultiQuery", "searchAndRead", "readPdfFile", "searchFilePage",
      "readRawToolResult");

  public record Config(RunLlmConnection connection, Set<String> capabilities)
      implements BackendConfig {
    public Config { capabilities = Set.copyOf(capabilities); }
    @Override public String selectedModel() { return connection.endpoint().model(); }
  }

  private final SubAgentRunner runner;
  private final ChatConnectionService connections;

  public LocalAgentBackend(SubAgentRunner runner, ChatConnectionService connections) {
    this.runner = runner;
    this.connections = connections;
  }

  @Override
  public Descriptor<Config> descriptor() {
    return new Descriptor<>("rei", Config.class);
  }

  public Config resolve(DelegationDefinitions.Profile profile, String model) {
    if (!"rei".equals(profile.type())) throw new IllegalArgumentException("BACKEND_UNSUPPORTED");
    var connection = connections.captureLocalDelegation(profile.connection(), model);
    var capabilities = new HashSet<>(Set.of("local-only", "structured-result", "cancel"));
    if (supported(connection, LlmEndpointCapabilities.Capability.FUNCTION_CALLING))
      capabilities.add("tool-callback");
    return new Config(connection, capabilities);
  }

  private static boolean supported(
      RunLlmConnection connection, LlmEndpointCapabilities.Capability capability) {
    return connection.capabilities().get(capability) == LlmEndpointCapabilities.Support.SUPPORTED;
  }

  public static boolean supportsLocalTool(String tool) {
    return LOCAL_READ_TOOLS.contains(tool);
  }

  @Override
  public CompletionStage<Run> start(AuthorizedRequest<Config> request, ObservationSink sink) {
    request.checkActive();
    if (!request.definition().requestedTools().stream().allMatch(LocalAgentBackend::supportsLocalTool))
      throw new IllegalArgumentException("LOCAL_TOOL_DENIED");
    var connection = request.pinned().connection();
    var result = new CompletableFuture<SubAgentResult>();
    Thread worker = Thread.startVirtualThread(() -> {
      try {
        request.checkActive();
        sink.observe("RUNNING");
        var response =
            runner.runPinned(
                request,
                connections.localDelegationModel(connection),
                owner -> connections.localDelegationOptions(connection, owner));
        sink.observe(response.status().name());
        result.complete(response);
      } catch (RuntimeException | Error failed) {
        result.completeExceptionally(failed);
      }
    });
    return CompletableFuture.completedFuture(new Run(result.minimalCompletionStage(), worker::interrupt));
  }
}
