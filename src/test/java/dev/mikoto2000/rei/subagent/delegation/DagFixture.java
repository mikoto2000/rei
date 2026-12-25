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
  private final boolean ownsBoot;
  private final PersistentCheckpointRepository checkpoints;

  DagFixture(Path root, StorageDatabase db, RunExecutionContext run) throws Exception {
    this(root, db, run, new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("c.db")), null);
  }

  DagFixture(
      Path root,
      StorageDatabase db,
      RunExecutionContext run,
      DriverManagerDataSource data,
      ParentBoot shared)
      throws Exception {
    this.db = db;
    this.run = run;
    var owner = run.runContext();
    var clock = Clock.systemUTC();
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
    ownsBoot = shared == null;
    proof = ownsBoot ? Files.createDirectory(root.resolve("owner-proof")) : null;
    boot = ownsBoot ? new ParentBoot(db, checkpoints.parentOrigin(), proof) : shared;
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
    if (ownsBoot) boot.close();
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

  private void change(String sql) {
    db.transaction(c -> {
      try (var st = c.createStatement()) {
        st.executeUpdate(sql);
        return null;
      }
    });
  }

  void checkHistory(SubAgentDagService.Outcome outcome) throws Exception {
    var owner = run.runContext();
    var graph = outcome.graphId();
    var root = outcome.progress().root();
    var scope =
        new dev.mikoto2000.rei.storage.SqliteDelegationLedger.Scope(
            owner.projectId(), owner.conversationId(), "local-shell");
    java.util.function.Supplier<String> integrity =
        () ->
            tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .valueToTree(graphs.get(owner, graph))
                .path("integrity")
                .asString();
    java.util.function.Supplier<Object> diagnostic =
        () ->
            dev.mikoto2000.rei.storage.ParentDiagnostics.show(db, scope, root)
                .get("admissionIntegrity");
    change("CREATE TABLE historical AS SELECT * FROM delegation_parent_admissions");
    for (var failure :
        List.of(
            "version=0,response=NULL",
            "digest='wrong'",
            "adopted=0",
            "child='different'",
            "plan='other'",
            "local_reserved=0")) {
      change("UPDATE delegation_parent_admissions SET " + failure + " WHERE slot='dag/v1/0/A'");
      assertThat(integrity.get()).as(failure).isEqualTo("INCONSISTENT");
      assertThat(diagnostic.get()).isEqualTo("INCONSISTENT");
      change(
          """
          UPDATE delegation_parent_admissions SET (version,response,digest,adopted,child,plan,local_reserved)=
          (SELECT version,response,digest,adopted,child,plan,local_reserved FROM historical WHERE slot='dag/v1/0/A')
          WHERE slot='dag/v1/0/A'
          """);
      assertThat(integrity.get()).isEqualTo("MATCHED");
    }
    change("UPDATE delegation_parent_stops SET version=2");
    assertThat(integrity.get()).isEqualTo("INCONSISTENT");
    change("UPDATE delegation_parent_stops SET version=1");
    c.sql("CREATE TABLE saved AS SELECT * FROM checkpoint_parent_commands").update();
    for (var damage :
        List.of(
            "DELETE FROM checkpoint_parent_commands",
            "UPDATE checkpoint_parent_commands SET slot='wrong'",
            "UPDATE checkpoint_parent_commands SET admission=(SELECT receipt FROM saved WHERE call_id='B')",
            "UPDATE checkpoint_parent_commands SET input='earlier'",
            "UPDATE checkpoint_parent_commands SET version=NULL",
            "UPDATE checkpoint_parent_commands SET digest='changed'")) {
      c.sql(damage + " WHERE call_id='A'").update();
      assertThat(integrity.get()).as(damage).isEqualTo("INCONSISTENT");
      assertThat(diagnostic.get()).isEqualTo("INCONSISTENT");
      c.sql("INSERT OR REPLACE INTO checkpoint_parent_commands SELECT * FROM saved").update();
    }
    m.sql("CREATE TABLE saved AS SELECT * FROM subagent_checkpoints").update();
    for (var damage :
        List.of(
            "revision=revision-1",
            "snapshot=json_set(snapshot,'$.consumedCalls',0)",
            "snapshot=json_set(snapshot,'$.status','RUNNING','$.result',NULL,'$.resultHash',NULL)")) {
      m.sql("UPDATE subagent_checkpoints SET " + damage + " WHERE id=?").param(graph).update();
      assertThat(integrity.get()).as(damage).isEqualTo("INCONSISTENT");
      m.sql("INSERT OR REPLACE INTO subagent_checkpoints SELECT * FROM saved").update();
    }
    var child = outcome.nodes().get(2).childId();
    var receipt = memory.get(owner, child).result();
    var altered = receipt.replace("\"A\":", "\"B\":");
    assertThat(altered).isNotEqualTo(receipt);
    m.sql(
            "UPDATE subagent_checkpoints SET snapshot=json_set(snapshot,'$.result',?,'$.resultHash',?) WHERE id=?")
        .params(
            altered,
            java.util.HexFormat.of()
                .formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                        .digest(altered.getBytes(java.nio.charset.StandardCharsets.UTF_8))),
            child)
        .update();
    assertThat(integrity.get()).isEqualTo("INCONSISTENT");
    m.sql("INSERT OR REPLACE INTO subagent_checkpoints SELECT * FROM saved").update();
    var file = proof.resolve("child-" + outcome.progress().nodes().get("A").receipt());
    var backup = Files.readAllBytes(file);
    Files.delete(file);
    assertThat(integrity.get()).isEqualTo("INCONSISTENT");
    assertThat(file).doesNotExist();
    Files.write(file, backup);
    assertThat(integrity.get()).isEqualTo("MATCHED");
    assertThat(diagnostic.get()).isEqualTo("MATCHED");
    boot.close();
    assertThat(integrity.get()).isEqualTo("UNVERIFIED");
    try (var next = new ParentBoot(db, checkpoints.parentOrigin(), proof)) {
      graphs.bindHistory(next);
      assertThat(integrity.get()).isEqualTo("MATCHED");
      var other = java.util.UUID.randomUUID().toString();
      var reader =
          new RunExecutionContext(
              other,
              new dev.mikoto2000.rei.llm.OutputLimitRunBudget(0, 8),
              null,
              new dev.mikoto2000.rei.event.AgentEventFactory(Clock.systemUTC()),
              ignored -> {});
      reader.setRunContext(
          new dev.mikoto2000.rei.core.chat.AgentRunContext(
              other, owner.conversationId(), owner.projectRoot(), owner.projectId()));
      reader.setUserRequest("subagent graph resume " + graph + " " + outcome.revision());
      assertThat(graphs.resume(reader, graph, outcome.revision())).isEqualTo(outcome);
      change("UPDATE delegation_parent_admissions SET version=0");
      assertThat(graphs.resume(reader, graph, outcome.revision()).integrity())
          .isEqualTo("INCONSISTENT");
      assertThat(reader.sharedLlmReservation().remaining()).isEqualTo(8);
      change("UPDATE delegation_parent_admissions SET version=1");
    }
    java.nio.file.Path pending;
    try (var files = Files.list(proof)) {
      pending = files.filter(p -> p.toString().endsWith(".pending")).findFirst().orElseThrow();
    }
    Files.delete(pending);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> {
              try (var damaged = new ParentBoot(db, checkpoints.parentOrigin(), proof)) {
                damaged.installed();
              }
            })
        .isInstanceOf(IllegalStateException.class);
    assertThat(pending).doesNotExist();
  }
}
