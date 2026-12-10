package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.subagent.SubAgentDefinition;
import dev.mikoto2000.rei.subagent.SubAgentResult;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DelegationServiceTest {
  record Config(String selectedModel, Set<String> capabilities)
      implements AgentBackend.BackendConfig {}

  private final AtomicInteger starts = new AtomicInteger();

  private final AgentBackend<Config> backend =
      new AgentBackend<>() {
        @Override
        public Descriptor<Config> descriptor() {
          return new Descriptor<>("rei", Config.class);
        }

        @Override
        public CompletionStage<Run> start(AuthorizedRequest<Config> request, ObservationSink sink) {
          request.checkActive();
          starts.incrementAndGet();
          assertThat(request.definition().requestedTools()).containsExactly("readMultiFile");
          assertThat(request.pinned().selectedModel()).isEqualTo("configured");
          assertThat(request.definition().maxSteps()).isEqualTo(3);
          sink.observe("runner-finished");
          return CompletableFuture.completedFuture(
              new Run(
                  CompletableFuture.completedFuture(
                      new SubAgentResult(
                          "agent",
                          "child",
                          SubAgentResult.Status.COMPLETED,
                          "fixture",
                          Instant.EPOCH,
                          Instant.EPOCH)),
                  () -> {}));
        }
      };

  private final DelegationService service =
      new DelegationService(
          new BackendRegistry(List.of(backend)),
          (profile, model) ->
              new Config("configured", Set.of("structured-result", "tool-callback")),
          new SubAgentToolPolicy(Set.of("readMultiFile", "webSearchAndRead")));

  @Test
  void previewIsPassiveAndDispatchUsesTheSameNarrowedDefinition() {
    var observations = new java.util.ArrayList<String>();
    var plan =
        service.plan(
            snapshot(true, Set.of("structured-result", "tool-callback")),
            "agent",
            "read",
            null,
            null);
    assertThat(starts).hasValue(0);
    assertThat(plan.summary().model()).isEqualTo("configured");
    assertThat(plan.summary().tools()).containsExactly("readMultiFile");
    assertThat(
            service
                .start(plan, null, null, null, () -> {}, observations::add)
                .toCompletableFuture()
                .join()
                .result()
                .toCompletableFuture()
                .join()
                .subAgentRunId())
        .isEqualTo("child");
    assertThat(starts).hasValue(1);
    assertThat(observations).containsExactly("runner-finished");
    assertThatThrownBy(() -> service.start(plan, null, null, null, () -> {}, ignored -> {}))
        .hasMessageContaining("already submitted");
  }

  @Test
  void refusesOverrideDisabledProfileAndUnknownCapabilitiesWithoutStarting() {
    var definitions = snapshot(true, Set.of());
    assertThatThrownBy(() -> service.plan(definitions, "agent", "read", "other", null))
        .hasMessageContaining("PROFILE_DENIED");
    assertThatThrownBy(() -> service.plan(definitions, "agent", "read", null, "other"))
        .hasMessageContaining("MODEL_DENIED");
    assertThatThrownBy(() -> service.plan(snapshot(false, Set.of()), "agent", "read", null, null))
        .hasMessageContaining("DISABLED");
    assertThatThrownBy(
            () -> service.plan(snapshot(true, Set.of("unverified")), "agent", "read", null, null))
        .hasMessageContaining("CAPABILITY_UNVERIFIED");
    assertThat(starts).hasValue(0);
  }

  @Test
  void rejectsDuplicateUnknownAndMismatchedBackendTypes() {
    assertThatThrownBy(() -> new BackendRegistry(List.of(backend, backend)))
        .hasMessageContaining("DUPLICATE_BACKEND");
    assertThatThrownBy(() ->
            new BackendRegistry(List.of(backend)).validate("missing", new Config("x", Set.of())))
        .hasMessageContaining("BACKEND_UNSUPPORTED");
    AgentBackend.BackendConfig wrong =
        new AgentBackend.BackendConfig() {
          public String selectedModel() {
            return "x";
          }

          public Set<String> capabilities() {
            return Set.of();
          }
        };
    assertThatThrownBy(() -> new BackendRegistry(List.of(backend)).validate("rei", wrong))
        .hasMessageContaining("BACKEND_CONFIG_MISMATCH");
  }

  private static DelegationDefinitions snapshot(boolean enabled, Set<String> required) {
    var definition =
        new SubAgentDefinition(
            "role",
            "Role",
            "Fixture",
            "Read",
            List.of("readMultiFile", "webSearchAndRead"),
            null,
            8,
            Duration.ofMinutes(1),
            Path.of("."));
    return new DelegationDefinitions(
        "fixture",
        Map.of("role", new DelegationDefinitions.Role(definition, required, true, false, null)),
        Map.of(
            "profile",
            new DelegationDefinitions.Profile("profile", "rei", "local", null, Set.of(), enabled)),
        Map.of(
            "policy",
            new DelegationDefinitions.Policy(
                "policy", Set.of("readMultiFile"), 3, Duration.ofSeconds(20), false, true)),
        Map.of(
            "agent",
            new DelegationDefinitions.Agent(
                "agent", "role", "policy", "profile", Set.of("profile"), false, true)));
  }
}
