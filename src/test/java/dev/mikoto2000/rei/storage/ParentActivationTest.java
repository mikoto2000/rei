package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.toolcontract.ParentOrigin;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ParentActivationTest {
  @TempDir Path base;
  StorageDatabase db;

  @BeforeEach
  void prepare() throws Exception {
    var root = base.resolve("data");
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    db = new StorageDatabase(root);
  }

  @Test
  void activationTablesSurviveReopen() throws Exception {
    try (var migration = new StorageMigrationCoordinator(base.resolve("data"))) {
      assertThat(migration.prepare().schemaVersion()).isGreaterThanOrEqualTo(36);
    }
    int count =
        db.read(c -> {
          try (var q = c.createStatement();
              var r =
                  q.executeQuery(
                      "SELECT count(*) FROM sqlite_schema WHERE type='table' AND name LIKE 'delegation_parent_%'")) {
            r.next();
            return r.getInt(1);
          }
        });
    assertThat(count).isGreaterThanOrEqualTo(4);
  }

  private ParentOrigin origin;
  private ParentOrigin.Key key;
  private org.springframework.jdbc.core.simple.JdbcClient sql;

  @BeforeEach
  void checkpoint() {
    var data =
        new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:sqlite:" + base.resolve("memory.db"));
    var repo =
        new dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository(
            data, new dev.mikoto2000.rei.checkpoint.CheckpointProperties());
    sql = org.springframework.jdbc.core.simple.JdbcClient.create(data);
    sql.sql("INSERT INTO checkpoint_heads(project,task,revision) VALUES('project','task',1)")
        .update();
    sql.sql(
            "INSERT INTO checkpoint_revisions(project,task,revision,event,snapshot,created) VALUES('project','task',1,'start',?,'now')")
        .param(
            """
            {"sessionId":"session","runId":"parent","originalRunId":"parent","status":"RUNNING"}
            """)
        .update();
    assertThat(repo.acquire("project", "task", "parent")).isTrue();
    key =
        new ParentOrigin.Key(
            "root", "project", "session", "local-shell", "parent", "task", "policy");
    origin = repo.parentOrigin();
  }

  @Test
  void lostStepAndPartialBatchCannotBeReplaced() {
    origin.register(key);
    long step = origin.begin(key);
    assertThatThrownBy(() -> origin.begin(key)).isInstanceOf(IllegalStateException.class);
    var a = new ParentOrigin.Slot("v1:1:0", "a", "same", "id-1");
    var b = new ParentOrigin.Slot("v1:1:1", "b", "same", "id-2");
    assertThatThrownBy(() -> origin.accept(key, step, "ref", "digest", java.util.List.of(a, a)))
        .isInstanceOf(RuntimeException.class);
    assertThat(
            sql.sql("SELECT count(*) FROM checkpoint_parent_commands")
                .query(Integer.class)
                .single())
        .isZero();
    origin.accept(key, step, "ref", "digest", java.util.List.of(a, b));
    assertThat(origin.claim(key, a)).isTrue();
    assertThat(origin.claim(key, a)).isFalse();
    assertThat(origin.claim(key, b)).isTrue();
    assertThatThrownBy(() -> origin.accept(key, step, "other", "changed", java.util.List.of(a)))
        .isInstanceOf(IllegalStateException.class);
    assertThat(origin.intent(key, "stop")).isOne();
    assertThatThrownBy(() -> origin.current(key)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void responseReplayDoesNotReenterCallbackAndStopWinsBeforeProjection() throws Exception {
    var independent = java.nio.file.Files.createDirectory(base.resolve("independent"));
    try (var boot = new ParentBoot(db, origin, independent)) {
      assertThatThrownBy(() -> new ParentBoot(db, origin, independent))
          .isInstanceOf(RuntimeException.class);
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      run.beforeModel();
      var calls = java.util.List.of(local("a"), local("b"));
      run.accept("protected", calls, java.util.List.of());
      var launches = new java.util.concurrent.atomic.AtomicInteger();
      java.util.function.Supplier<String> invoke =
          () -> {
            var command = ParentActivation.current();
            command.local("inspect", "default", "pinned");
            command.startLocal(launches::incrementAndGet);
            command.usage(7);
            command.adopt();
            return "answer";
          };
      assertThat(run.invoke(0, invoke)).isEqualTo("answer");
      run.accept("protected", calls, java.util.List.of("answer"));
      assertThat(run.invoke(0, invoke)).isEqualTo("answer");
      assertThatThrownBy(
              () -> run.accept("other", java.util.List.of(local("changed")), java.util.List.of()))
          .isInstanceOf(IllegalStateException.class);
      assertThat(run.invoke(1, invoke)).isEqualTo("answer");
      assertThat(launches).hasValue(2);
      run.stop();
      assertThatThrownBy(() -> run.invoke(1, invoke)).isInstanceOf(IllegalStateException.class);
      assertThat(launches).hasValue(2);
    }
    try (var recovered = new ParentBoot(db, origin, independent)) {
      assertThatThrownBy(
              () -> recovered.open("project", "session", "parent", "task", "policy", () -> {}))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  private static dev.mikoto2000.rei.toolcontract.ParentCommands.Call local(String id) {
    return new dev.mikoto2000.rei.toolcontract.ParentCommands.Call(
        id,
        "delegateTask",
        "{\"backendId\":\"rei-local\",\"agent\":\"inspect\",\"task\":\"same\"}");
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"pending", "intent", "closed", "enumerated", "delivered"})
  void unfinishedStopClosesOnReopen(String failure) throws Exception {
    var independent = java.nio.file.Files.createDirectory(base.resolve("independent"));
    ParentActivation run;
    try (var boot =
        new ParentBoot(
            db,
            origin,
            independent,
            stage -> {
              if (stage.equals(failure)) throw new IllegalStateException("injected");
            })) {
      run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      run.beforeModel();
      run.accept("ref", java.util.List.of(local("a")), java.util.List.of());
      assertThatThrownBy(() ->
              run.invoke(
                  0,
                  () -> {
                    ParentActivation.current().local("inspect", "default", "pinned");
                    throw new IllegalStateException("worker lost");
                  }))
          .hasMessage("worker lost");
      assertThatThrownBy(run::stop).hasMessage("injected");
      assertThatThrownBy(run::beforeModel).isInstanceOf(IllegalStateException.class);
    }
    try (var recovered = new ParentBoot(db, origin, independent)) {
      recovered.verify();
      assertThatThrownBy(run::beforeModel).isInstanceOf(IllegalStateException.class);
      int closed =
          db.read(c -> {
            try (var q = c.createStatement();
                var row =
                    q.executeQuery(
                        "SELECT count(*) FROM delegation_parent_stops JOIN delegation_parent_delivery USING(request) WHERE state='FENCED'")) {
              row.next();
              return row.getInt(1);
            }
          });
      assertThat(closed).isOne();
    }
  }
}
