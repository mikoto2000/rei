package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.subagent.DurableSubAgentRepository;
import dev.mikoto2000.rei.subagent.LocalAgentBackend;
import dev.mikoto2000.rei.subagent.ParallelSubAgentDelegator;
import dev.mikoto2000.rei.subagent.SubAgentDagService;
import dev.mikoto2000.rei.subagent.SubAgentDagSpec;
import dev.mikoto2000.rei.subagent.SubAgentDefinitionLoader;
import dev.mikoto2000.rei.subagent.SubAgentProperties;
import dev.mikoto2000.rei.subagent.SubAgentRegistry;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

final class DagFixture implements AutoCloseable {
  final ParentBoot boot;
  final JdbcClient m, c;
  final ParallelSubAgentDelegator workers;
  final SubAgentDagService graphs;
  final DurableSubAgentRepository memory;
  final RunExecutionContext run;
  final StorageDatabase db;
  private final Path proof;
  private final PersistentCheckpointRepository checkpoints;

  DagFixture(Path root, StorageDatabase db, RunExecutionContext run) throws Exception {
    this.db = db;
    this.run = run;
    var owner = run.runContext();
    var clock = Clock.systemUTC();
    var data = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("c.db"));
    c = JdbcClient.create(data);
    checkpoints = new PersistentCheckpointRepository(data, new CheckpointProperties());
    checkpoints.save(
        PersistentCheckpoint.initial(
            "task",
            owner.projectId(),
            owner.conversationId(),
            owner.runId(),
            owner.projectRoot(),
            "graph"),
        0,
        "start");
    assertThat(checkpoints.acquire(owner.projectId(), "task", owner.runId())).isTrue();
    var source = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("m.db"));
    m = JdbcClient.create(source);
    memory = new DurableSubAgentRepository(source, clock);
    var props = new SubAgentProperties();
    props.setDagEnabled(true);
    props.setDurableEnabled(true);
    workers = new ParallelSubAgentDelegator(null, null, new CommandCancellationService(clock));
    graphs = new SubAgentDagService(props, memory, null, null, workers, clock);
    proof = Files.createDirectory(root.resolve("owner-proof"));
    boot = new ParentBoot(db, checkpoints.parentOrigin(), proof);
  }

  void changeOwner() throws java.io.IOException {
    boot.close();
    try (var next = new ParentBoot(db, checkpoints.parentOrigin(), proof)) {
      assertThat(next.installed()).isTrue();
      assertThat(
              count(
                  "SELECT count(*) FROM delegation_parent_roots WHERE state='CLOSED' AND stop_version=1"))
          .isOne();
    }
  }

  int count(String sql) {
    return db.read(connection -> {
      try (var s = connection.createStatement();
          var rows = s.executeQuery(sql)) {
        rows.next();
        return rows.getInt(1);
      }
    });
  }

  static SubAgentDagSpec.Node node(String id, String agent, String task, String... after) {
    return new SubAgentDagSpec.Node(id, agent, task, null, List.of(after));
  }

  public void close() throws java.io.IOException {
    workers.close();
    boot.close();
  }

  static LocalAgentBackend local(Path dir, SubAgentToolPolicy tools, Clock clock) {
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
                "fixed",
                "fixture",
                Set.of("local-only", "parent-single-subscription", "cancel", "structured-result"),
                () ->
                    new org.springframework.ai.chat.model.ChatModel() {
                      public org.springframework.ai.chat.model.ChatResponse call(
                          org.springframework.ai.chat.prompt.Prompt p) {
                        throw new AssertionError();
                      }

                      public reactor.core.publisher.Flux<
                              org.springframework.ai.chat.model.ChatResponse>
                          stream(org.springframework.ai.chat.prompt.Prompt p) {
                        return reactor.core.publisher.Flux.just(
                            new org.springframework.ai.chat.model.ChatResponse(
                                List.of(
                                    new org.springframework.ai.chat.model.Generation(
                                        new org.springframework.ai.chat.messages.AssistantMessage(
                                            "{\"status\":\"SUCCESS\",\"summary\":\"LOCAL-ONLY-716\",\"result\":{},\"warnings\":[]}")))));
                      }
                    },
                ignored ->
                    org.springframework.ai.model.tool.ToolCallingChatOptions.builder()
                        .model("fixed")
                        .build(),
                List::of);
          }
        });
  }
}
