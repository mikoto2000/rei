package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.subagent.LocalAgentBackend;
import dev.mikoto2000.rei.subagent.SubAgentDefinitionLoader;
import dev.mikoto2000.rei.subagent.SubAgentRegistry;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Set;

public final class ImplementationLocal {
  private ImplementationLocal() {}

  public static DelegationAdministration create(
      Path root,
      Clock clock,
      java.util.function.BiFunction<String, String, String> response,
      java.util.function.UnaryOperator<String> actual)
      throws Exception {
    var dir = Files.createDirectory(root.resolve("config"));
    Files.writeString(
        dir.resolve("roles.yaml"),
        """
        api-version: rei.delegation/v1
        roles:
          - {id: writer, name: Writer, system-prompt: Propose one text edit}
          - {id: evaluator, name: Evaluator, system-prompt: Evaluate each criterion}
        profiles:
          - {id: pro, type: rei, settings: {connection-ref: loopback}, model: {mode: explicit, id: author}}
          - {id: eval, type: rei, settings: {connection-ref: loopback}, model: {mode: explicit, id: auditor}}
        policies:
          - {id: readonly, access: {data-mode: local-only, tool-allow: []}}
        agents:
          - {id: write, role: writer, policy: readonly, backend: {default: pro}}
          - {id: judge, role: evaluator, policy: readonly, backend: {default: eval}}
        """);
    var tools = new SubAgentToolPolicy(Set.of());
    var config =
        new DelegationConfiguration(new DelegationConfigLoader(dir, tools, "loopback"::equals));
    var load = config.reload();
    if (!load.valid()) throw new IllegalArgumentException(load.toString());
    var local = local(root, tools, clock, response, actual);
    var backends = new BackendRegistry(List.of(local));
    return new DelegationAdministration(
        config,
        new DelegationService(backends, local::resolve, tools),
        backends,
        local::connection,
        clock);
  }

  static LocalAgentBackend local(
      Path dir,
      SubAgentToolPolicy tools,
      Clock clock,
      java.util.function.BiFunction<String, String, String> response,
      java.util.function.UnaryOperator<String> actual) {
    var registry =
        new SubAgentRegistry(
            dir.resolve("legacy"), new SubAgentDefinitionLoader(tools, ignored -> false));
    var runner =
        new SubAgentRunner(
            registry,
            tools,
            ignored -> {
              throw new AssertionError();
            },
            ignored -> {
              throw new AssertionError();
            },
            List::of,
            new CommandCancellationService(clock),
            new dev.mikoto2000.rei.event.AgentEventFactory(clock),
            ignored -> {},
            clock);
    return new LocalAgentBackend(
        runner,
        new dev.mikoto2000.rei.modeloptions.LocalDelegationModels() {
          public boolean knowsConnection(String id) {
            return id.equals("loopback");
          }

          public Bound bindLocalModel(String id, String model) {
            return new Bound(
                id,
                model,
                "fixture-" + model,
                Set.of(
                    "local-only",
                    "parent-model-proof",
                    "parent-usage-final",
                    "parent-single-subscription",
                    "cancel",
                    "structured-result"),
                () ->
                    new org.springframework.ai.chat.model.ChatModel() {
                      public org.springframework.ai.chat.model.ChatResponse call(
                          org.springframework.ai.chat.prompt.Prompt p) {
                        throw new AssertionError();
                      }

                      public reactor.core.publisher.Flux<
                              org.springframework.ai.chat.model.ChatResponse>
                          stream(org.springframework.ai.chat.prompt.Prompt p) {
                        return reactor.core.publisher.Mono.fromCallable(() ->
                                new org.springframework.ai.chat.model.ChatResponse(
                                    List.of(
                                        new org.springframework.ai.chat.model.Generation(
                                            new org.springframework.ai.chat.messages
                                                .AssistantMessage(
                                                response.apply(
                                                    model, p.getUserMessage().getText())))),
                                    org.springframework.ai.chat.metadata.ChatResponseMetadata
                                        .builder()
                                        .model(actual.apply(model))
                                        .usage(
                                            new org.springframework.ai.chat.metadata.DefaultUsage(
                                                4, 6))
                                        .build()))
                            .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())
                            .flux();
                      }
                    },
                ignored ->
                    org.springframework.ai.model.tool.ToolCallingChatOptions.builder()
                        .model(model)
                        .build(),
                List::of);
          }
        });
  }
}
