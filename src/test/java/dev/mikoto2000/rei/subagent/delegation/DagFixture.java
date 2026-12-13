package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.checkpoint.*;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.storage.*;
import dev.mikoto2000.rei.subagent.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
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

  DagFixture(Path root, StorageDatabase db, RunExecutionContext run) throws Exception {
    this.db = db;
    this.run = run;
    var owner = run.runContext();
    var clock = Clock.systemUTC();
    var data = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("c.db"));
    c = JdbcClient.create(data);
    var checkpoints = new PersistentCheckpointRepository(data, new CheckpointProperties());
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
    boot =
        new ParentBoot(
            db, checkpoints.parentOrigin(), Files.createDirectory(root.resolve("owner-proof")));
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
}
