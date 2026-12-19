package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.toolcontract.ParentOrigin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
            command.requireProjection(() -> {});
            assertThat(command.reserveLocal(() -> true)).isTrue();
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
      var report =
          ParentDiagnostics.show(
              db,
              new SqliteDelegationLedger.Scope("project", "session", "local-shell"),
              run.root());
      assertThat(report).containsEntry("stopAcceptance", "REQUESTED");
      assertThat(report)
          .containsEntry(
              "stopFence",
              java.util.Set.of("pending", "intent").contains(failure)
                  ? "NOT_CONFIRMED"
                  : "COMMITTED");
      assertThat(report.get("commands").toString()).contains("CLAIMED");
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

  @Test
  void preRegistrationStopIsDurableAndCannotBeReopened() throws Exception {
    var path = java.nio.file.Files.createDirectory(base.resolve("lock"));
    try (var boot = new ParentBoot(db, origin, path)) {
      boot.stopBeforeOpen("project", "session", "parent", "task", "policy");
      assertThatThrownBy(
              () -> boot.open("project", "session", "parent", "task", "policy", () -> {}))
          .isInstanceOf(IllegalStateException.class);
    }
    try (var next = new ParentBoot(db, origin, path)) {
      assertThatThrownBy(
              () -> next.open("project", "session", "parent", "task", "policy", () -> {}))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"storage", "checkpoint", "witness"})
  void partialRestoreNeverRecreatesAuthority(String side) throws Exception {
    var path = java.nio.file.Files.createDirectory(base.resolve("lock"));
    try (var boot = new ParentBoot(db, origin, path)) {
      boot.open("project", "session", "parent", "task", "policy", () -> {}).stop();
    }
    switch (side) {
      case "storage" ->
          db.transaction(c -> {
            try (var st = c.createStatement()) {
              st.executeUpdate("DELETE FROM delegation_parent_stops");
              st.executeUpdate("DELETE FROM delegation_parent_roots");
            }
            return null;
          });
      case "checkpoint" ->
          sql.sql("UPDATE checkpoint_parent_origins SET confirmed=NULL,intent=NULL").update();
      case "witness" ->
          java.nio.file.Files.writeString(path.resolve("installation"), "another root");
      default -> throw new AssertionError();
    }
    assertThatThrownBy(() -> new ParentBoot(db, origin, path))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void stopBetweenWorkerAndSubscriptionFencesAdoptionAndLeavesUsageWritable() throws Exception {
    var path = java.nio.file.Files.createDirectory(base.resolve("lock"));
    try (var boot = new ParentBoot(db, origin, path);
        var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      run.beforeModel();
      run.accept("protected", java.util.List.of(local("1")), java.util.List.of());
      var ready = new java.util.concurrent.CountDownLatch(1);
      var resume = new java.util.concurrent.CountDownLatch(1);
      var starts = new java.util.concurrent.atomic.AtomicInteger();
      var future =
          pool.submit(() ->
              run.invoke(
                  0,
                  () -> {
                    var child = ParentActivation.current();
                    child.local("inspect", "local", "fixture");
                    assertThat(child.reserveLocal(() -> true)).isTrue();
                    ready.countDown();
                    try {
                      assertThat(resume.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                    } catch (InterruptedException e) {
                      throw new AssertionError(e);
                    }
                    child.startLocal(starts::incrementAndGet);
                    return "impossible";
                  }));
      try {
        assertThat(ready.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        run.stop();
      } finally {
        resume.countDown();
      }
      assertThatThrownBy(() -> future.get(10, java.util.concurrent.TimeUnit.SECONDS))
          .hasCauseInstanceOf(IllegalStateException.class);
      assertThat(starts).hasValue(0);
    }
  }

  @Test
  void earlierChildMayReportUsageButCannotAdoptAfterStop() throws Exception {
    try (var boot =
        new ParentBoot(db, origin, java.nio.file.Files.createDirectory(base.resolve("lock")))) {
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      run.beforeModel();
      run.accept("protected", java.util.List.of(local("1")), java.util.List.of());
      assertThatThrownBy(() ->
              run.invoke(
                  0,
                  () -> {
                    var c = ParentActivation.current();
                    c.local("inspect", "profile", "frozen");
                    assertThat(c.reserveLocal(() -> true)).isTrue();
                    c.startLocal(() -> {});
                    run.stop();
                    c.usage(5);
                    c.usage(17);
                    c.usage(5);
                    c.usage(17);
                    c.adopt();
                    return "denied";
                  }))
          .isInstanceOf(IllegalStateException.class);
      int usage =
          db.read(c -> {
            try (var q = c.createStatement();
                var row =
                    q.executeQuery(
                        "SELECT local_tokens FROM delegation_parent_admissions WHERE adopted=0 AND version=0 AND local_unknown=1")) {
              row.next();
              return row.getInt(1);
            }
          });
      assertThat(usage).isEqualTo(17);
      assertThatThrownBy(() ->
              ParentDiagnostics.show(
                  db,
                  new SqliteDelegationLedger.Scope("project", "other", "local-shell"),
                  run.root()))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void upgradeFrom35BacksUpAndRetainsProtectedSnapshotAndUnresolvedOperation() throws Exception {
    var data = base.resolve("data");
    var ledger = new SqliteDelegationLedger(db);
    var scope = new SqliteDelegationLedger.Scope("project", "session", "local-shell");
    var snapshot = ledger.protectedContents().save(scope, new byte[] {1, 2, 3});
    var now = java.time.Instant.parse("2026-01-01T00:00:00Z");
    var payload = "a".repeat(64);
    ledger.registerExposureLimit("billing", 1);
    var saved =
        ledger.prepare(
            scope,
            new SqliteDelegationLedger.Plan(
                "legacy",
                "legacy",
                snapshot.sha256(),
                snapshot.id(),
                "profile",
                "registration",
                "billing",
                "model",
                now.plusSeconds(100),
                java.util.List.of(payload)));
    ledger.approve(scope, saved.id(), saved.digest(), "decision", now);
    var lease = ledger.acquire(scope, saved.id(), "worker", now, java.time.Duration.ofSeconds(30));
    String op = ledger.claim(lease, 1, payload, now).id();
    ledger.stop(scope, saved.id());
    try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + data.resolve("storage.db"));
        var st = c.createStatement()) {
      st.execute("DROP TABLE delegation_parent_delivery");
      st.execute("DROP TABLE delegation_parent_stops");
      st.execute("DROP TABLE delegation_parent_admissions");
      st.execute("DROP TABLE delegation_parent_roots");
      st.execute("DELETE FROM storage_migrations WHERE version>35");
      st.execute("PRAGMA user_version=35");
    }
    try (var migration = new StorageMigrationCoordinator(data)) {
      assertThat(migration.prepare().backup()).isNotNull();
    }
    var restored = new SqliteDelegationLedger(new StorageDatabase(data));
    assertThat(restored.protectedContents().read(scope, snapshot)).containsExactly(1, 2, 3);
    var old = restored.inspect(scope, saved.id()).orElseThrow();
    assertThat(old.state()).isEqualTo(SqliteDelegationLedger.State.UNKNOWN);
    assertThat(old.operations().getFirst().id()).isEqualTo(op);
    assertThat(old.operations().getFirst().observedTokens()).isNull();
    try (var migration = new StorageMigrationCoordinator(data)) {
      assertThat(migration.prepare().backup()).isNull();
    }
  }

  @Test
  void duplicateDeliveryAndTwoChildrenContendForOneParentSlot() throws Exception {
    try (var boot =
            new ParentBoot(db, origin, java.nio.file.Files.createDirectory(base.resolve("lock")));
        var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      run.beforeModel();
      run.accept("ref", java.util.List.of(local("a"), local("b")), java.util.List.of());
      var parent = new dev.mikoto2000.rei.llm.OutputLimitRunBudget(0, 1);
      var callbacks = new java.util.concurrent.atomic.AtomicInteger();
      var barrier = new java.util.concurrent.CyclicBarrier(2);
      var starts = new java.util.concurrent.atomic.AtomicInteger();
      java.util.function.Supplier<String> invoke =
          () -> {
            var child = ParentActivation.current();
            callbacks.incrementAndGet();
            child.local("inspect", "local", "locked");
            child.requireProjection(() -> {});
            try {
              barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception e) {
              throw new AssertionError(e);
            }
            if (!child.reserveLocal(parent::tryConsumeLlmCall))
              throw new IllegalStateException("exhausted");
            child.startLocal(starts::incrementAndGet);
            child.adopt();
            return "answer";
          };
      var tasks =
          java.util.List.of(0, 0, 1).stream()
              .map(ordinal ->
                  executor.submit(() -> {
                    try {
                      return run.invoke(ordinal, invoke);
                    } catch (IllegalStateException denied) {
                      return "closed";
                    }
                  }))
              .toList();
      for (var task : tasks)
        assertThat(task.get(15, java.util.concurrent.TimeUnit.SECONDS)).isIn("answer", "closed");
      assertThat(callbacks).hasValue(2);
      assertThat(starts).hasValue(1);
      assertThat(parent.remainingLlmCalls()).isZero();
    }
  }

  @Test
  void projectionRechecksOriginalAuthorityAndNeverSubstitutesAnotherAnswer() throws Exception {
    try (var boot =
        new ParentBoot(db, origin, java.nio.file.Files.createDirectory(base.resolve("lock")))) {
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      run.beforeModel();
      run.accept("ref", java.util.List.of(local("x")), java.util.List.of());
      var revoked = new java.util.concurrent.atomic.AtomicBoolean();
      assertThat(
              run.invoke(
                  0,
                  () -> {
                    var child = ParentActivation.current();
                    child.local("inspect", "local", "fixed");
                    child.requireProjection(() -> {
                      if (revoked.get()) throw new IllegalStateException("revoked");
                    });
                    assertThat(child.reserveLocal(() -> true)).isTrue();
                    child.startLocal(() -> {});
                    child.adopt();
                    return "original";
                  }))
          .isEqualTo("original");
      revoked.set(true);
      assertThatThrownBy(() -> run.invoke(0, () -> "other")).hasMessage("revoked");
      assertThatThrownBy(() ->
              run.checkpoint(
                  java.util.List.of("original"),
                  () -> {
                    throw new AssertionError();
                  }))
          .hasMessage("revoked");
      assertThatThrownBy(() -> run.waitForApproval(0)).isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() ->
              run.accept(
                  "ref",
                  java.util.List.of(
                      new dev.mikoto2000.rei.toolcontract.ParentCommands.Call(
                          "x", "delegateTask", local("x").arguments().replace("same", "other"))),
                  java.util.List.of()))
          .isInstanceOf(IllegalStateException.class);
      run.stop();
    }
  }

  @Test
  void aMissingOwnershipFileCannotBeReinitializedOverAnInstallation() throws Exception {
    var independent = java.nio.file.Files.createDirectory(base.resolve("independent"));
    try (var boot = new ParentBoot(db, origin, independent)) {
      boot.verify();
    }
    java.nio.file.Files.move(base.resolve("data/.parent-owner"), base.resolve("old"));
    assertThatThrownBy(
            () -> {
              try (var boot = new ParentBoot(db, origin, independent)) {
                boot.verify();
              }
            })
        .isInstanceOf(IllegalStateException.class);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"owner", "identity", "owner-copy", "identity-copy", "both"})
  void replacingOwnershipNamesDoesNotTransferTheLiveLock(String variant) throws Exception {
    var independent = Files.createDirectory(base.resolve("independent"));
    var owner = base.resolve("data/.parent-owner");
    var identity = base.resolve("data/.parent-owner.identity");
    var saved = base.resolve("saved");
    try (var boot = new ParentBoot(db, origin, independent)) {
      boot.verify();
    }
    Files.copy(owner, saved);
    try (var boot = new ParentBoot(db, origin, independent)) {
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      run.beforeModel();
      run.accept("protected", List.of(local("one")), List.of());
      var first = variant.startsWith("identity") ? identity : owner;
      try {
        Files.move(first, base.resolve("retired"));
      } catch (java.nio.file.FileSystemException refused) {
        assertThat(java.io.File.separatorChar).isEqualTo('\\');
        System.out.println(
            "R63 denied by Windows: " + variant + " " + refused.getClass().getSimpleName());
        boot.verify();
        peer(LockPeer.class, owner);
        return;
      }
      if (variant.endsWith("-copy") || variant.equals("both")) Files.copy(saved, first);
      if (variant.equals("both")) {
        Files.move(identity, base.resolve("retired-identity"));
        Files.createLink(identity, owner);
        assertThat(Files.isSameFile(owner, identity)).isTrue();
        peer(BootPeer.class, base);
      }
      System.out.println("R63 changed while open: " + variant);
      assertThatThrownBy(() ->
              run.invoke(
                  0,
                  () -> {
                    throw new AssertionError("issued");
                  }))
          .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(boot::verify).isInstanceOf(IllegalStateException.class);
    }
  }

  @Test
  void evenWithMatchingBytesANewPairIsNotTheInstalledOwner() throws Exception {
    var independent = Files.createDirectory(base.resolve("independent"));
    try (var boot = new ParentBoot(db, origin, independent)) {
      boot.verify();
    }
    var owner = base.resolve("data/.parent-owner");
    var identity = base.resolve("data/.parent-owner.identity");
    Files.move(owner, base.resolve("retired"));
    Files.move(identity, base.resolve("retired-identity"));
    Files.copy(base.resolve("retired"), owner);
    Files.createLink(identity, owner);
    assertThatThrownBy(
            () -> {
              try (var boot = new ParentBoot(db, origin, independent)) {
                boot.verify();
              }
            })
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void doesNotAcceptAnUnverifiedFileSystemProvider() throws Exception {
    try (var archive =
        java.nio.file.FileSystems.newFileSystem(
            base.resolve("unknown.zip"), java.util.Map.of("create", "true"))) {
      var file = Files.createFile(archive.getPath("/owner"));
      assertThatThrownBy(
              () -> {
                try (var lock = new ParentOwnerLock(file)) {
                  lock.verify();
                }
              })
          .isInstanceOf(IllegalStateException.class);
    }
  }

  @Test
  void anotherJvmCannotAcquireTheBootLock() throws Exception {
    var independent = Files.createDirectory(base.resolve("independent"));
    try (var boot = new ParentBoot(db, origin, independent)) {
      for (int i = 0; i < 5; i++) boot.verify();
      peer(LockPeer.class, base.resolve("data/.parent-owner"));
      peer(BootPeer.class, base);
      boot.verify();
    }
  }

  private void peer(Class<?> type, Path argument) throws Exception {
    var file = base.resolve("peer.args");
    String cp =
        System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    Files.writeString(file, "-cp \"" + cp.replace('\\', '/') + "\"");
    var probe =
        new ProcessBuilder(
                Path.of(
                        System.getProperty("java.home"),
                        "bin",
                        java.io.File.separatorChar == '\\' ? "java.exe" : "java")
                    .toString(),
                "--enable-native-access=ALL-UNNAMED",
                "@" + file,
                type.getName(),
                argument.toString())
            .inheritIO()
            .start();
    try {
      assertThat(probe.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      assertThat(probe.exitValue()).isZero();
    } finally {
      if (probe.isAlive()) probe.destroyForcibly();
    }
  }

  public static class BootPeer {
    public static void main(String[] args) throws Exception {
      var root = Path.of(args[0]);
      var storage = new StorageDatabase(root.resolve("data"));
      var data =
          new org.springframework.jdbc.datasource.DriverManagerDataSource(
              "jdbc:sqlite:" + root.resolve("memory.db"));
      var repo =
          new dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository(
              data, new dev.mikoto2000.rei.checkpoint.CheckpointProperties());
      try (var boot = new ParentBoot(storage, repo.parentOrigin(), root.resolve("independent"))) {
        throw new AssertionError("Foreign boot installed " + boot.installed());
      } catch (IllegalStateException denied) {
        if (!denied.getMessage().startsWith("Parent ")) throw denied;
      }
    }
  }

  public static class LockPeer {
    public static void main(String[] args) throws Exception {
      try (var file =
              java.nio.channels.FileChannel.open(
                  Path.of(args[0]), java.nio.file.StandardOpenOption.WRITE);
          var held = file.tryLock()) {
        if (held != null) throw new IllegalStateException("Conflicting JVM acquired parent lock");
      }
    }
  }

  @Test
  void authorityChangeFencesRegisteredChildrenBeforePublishingAndPreventsNewRoots()
      throws Exception {
    var independent = java.nio.file.Files.createDirectory(base.resolve("independent"));
    try (var boot = new ParentBoot(db, origin, independent)) {
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      run.beforeModel();
      run.accept("protected", java.util.List.of(local("a")), java.util.List.of());
      var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
      var published = new java.util.concurrent.atomic.AtomicBoolean();
      assertThatThrownBy(() ->
              run.invoke(
                  0,
                  () -> {
                    var command = ParentActivation.current();
                    command.local("inspect", "default", "fixed");
                    command.cancelWith(() -> cancelled.set(true));
                    command
                        .authority()
                        .change(() -> {
                          var report =
                              ParentDiagnostics.show(
                                  db,
                                  new SqliteDelegationLedger.Scope(
                                      "project", "session", "local-shell"),
                                  run.root());
                          assertThat(report).containsEntry("stopFence", "COMMITTED");
                          assertThat(cancelled).isTrue();
                          assertThatThrownBy(() ->
                                  boot.open(
                                      "project", "session", "another", "next", "changed", () -> {}))
                              .isInstanceOf(IllegalStateException.class);
                          published.set(true);
                          return null;
                        });
                    command.reserveLocal(() -> {
                      throw new AssertionError("Charged after policy update");
                    });
                    return "unexpected";
                  }))
          .isInstanceOf(IllegalStateException.class);
      assertThat(published).isTrue();
    }
  }

  @Test
  void faultAfterChildRegistrationIsNeverASecondCallbackOrReservation() throws Exception {
    var independent = java.nio.file.Files.createDirectory(base.resolve("independent"));
    try (var boot = new ParentBoot(db, origin, independent)) {
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      run.beforeModel();
      run.accept("ref", java.util.List.of(local("a")), java.util.List.of());
      var calls = new java.util.concurrent.atomic.AtomicInteger();
      java.util.function.Supplier<String> callback =
          () -> {
            var child = ParentActivation.current();
            calls.incrementAndGet();
            child.local("inspect", "default", "fixed");
            child.reserveLocal(() -> {
              throw new IllegalStateException("lost counter");
            });
            return "never";
          };
      assertThatThrownBy(() -> run.invoke(0, callback)).hasMessage("lost counter");
      assertThatThrownBy(() -> run.invoke(0, callback)).isInstanceOf(IllegalStateException.class);
      assertThat(calls).hasValue(1);
      assertThat(
              ParentDiagnostics.show(
                      db,
                      new SqliteDelegationLedger.Scope("project", "session", "local-shell"),
                      run.root())
                  .get("children")
                  .toString())
          .contains("reserved=2", "localCalls=0", "RECONCILE_ONLY");
    }
  }

  @Test
  void unrelatedCloseOfSameInodeCannotLeaveAnApparentlyValidAuthority() throws Exception {
    var independent = Files.createDirectory(base.resolve("independent"));
    try (var boot = new ParentBoot(db, origin, independent)) {
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      boot.verify();
      // Deliberate interference in the test only. A POSIX lock can die while isValid stays true.
      try (var other =
          java.nio.channels.FileChannel.open(base.resolve("data/.parent-owner.identity"))) {
        assertThat(other.size()).isEqualTo(64);
      }
      if (java.io.File.separatorChar == '/')
        assertThatThrownBy(run::beforeModel).isInstanceOf(IllegalStateException.class);
      else {
        boot.verify();
        peer(LockPeer.class, base.resolve("data/.parent-owner"));
      }
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"installation", "ownership-v1", "independent", "data", "root", "child"})
  void replacedIdentityFencesAdoptionButKeepsUsage(String changed) throws Exception {
    var independent = Files.createDirectory(base.resolve("independent"));
    try (var boot = new ParentBoot(db, origin, independent)) {
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      run.beforeModel();
      run.accept("protected", List.of(local("one")), List.of());
      var child = new java.util.concurrent.atomic.AtomicReference<ParentActivation.Command>();
      assertThatThrownBy(() ->
              run.invoke(
                  0,
                  () -> {
                    var c = ParentActivation.current();
                    child.set(c);
                    c.local("inspect", "profile", "fixed");
                    assertThat(c.reserveLocal(() -> true)).isTrue();
                    c.startLocal(() -> {});
                    throw new IllegalStateException("pending");
                  }))
          .hasMessage("pending");
      if (changed.equals("data") || changed.equals("independent")) {
        Path original = base.resolve(changed);
        Path retired = base.resolve("retired");
        try {
          Files.move(original, retired);
        } catch (java.nio.file.FileSystemException denied) {
          assertThat(java.io.File.separatorChar).isEqualTo('\\');
          boot.verify();
          return;
        }
        Files.createDirectory(original);
        assertThatThrownBy(child.get()::adopt).isInstanceOf(IllegalStateException.class);
        Files.move(original, base.resolve("abandoned"));
        Files.move(retired, original);
      } else {
        Path witness = independent.resolve(changed);
        if (changed.equals("root") || changed.equals("child")) {
          try (var files = Files.list(independent)) {
            witness =
                files
                    .filter(f -> f.getFileName().toString().startsWith(changed + "-"))
                    .findFirst()
                    .orElseThrow();
          }
        }
        Files.move(witness, base.resolve("previous"));
        if ("installation".equals(changed)) Files.copy(base.resolve("previous"), witness);
      }
      assertThatThrownBy(child.get()::adopt).isInstanceOf(IllegalStateException.class);
      child.get().usage(14);
      int rows =
          db.read(c -> {
            try (var st = c.createStatement();
                var r =
                    st.executeQuery(
                        "SELECT count(*) FROM delegation_parent_admissions WHERE adopted=0 AND local_tokens=14 AND local_reserved=1")) {
              r.next();
              return r.getInt(1);
            }
          });
      assertThat(rows).isOne();
    }
  }

  @Test
  void callbacksCannotBorrowAnotherRootOrReplaceTheAuthority() throws Exception {
    var path = Files.createDirectory(base.resolve("independent"));
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    try (var boot = new ParentBoot(db, origin, path)) {
      var run =
          boot.open(
              "project",
              "session",
              "parent",
              "task",
              "policy",
              () -> {
                assertThatThrownBy(() -> boot.guard(key, () -> {}, calls::incrementAndGet))
                    .isInstanceOf(IllegalStateException.class);
              });
      var original =
          new ParentOrigin.Key(
              run.root(), "project", "session", "local-shell", "parent", "task", "policy");
      assertThatThrownBy(() -> boot.guard(original, () -> {}, calls::incrementAndGet))
          .isInstanceOf(IllegalStateException.class);
      run.beforeModel();
      run.accept("protected", List.of(local("x")), List.of());
      assertThatThrownBy(() ->
              run.invoke(
                  0,
                  () -> {
                    var cmd = ParentActivation.current();
                    cmd.local("inspect", "local", "pin");
                    assertThat(cmd.reserveLocal(() -> true)).isTrue();
                    cmd.startLocal(() -> {
                      assertThatThrownBy(
                              () -> boot.guard(original, () -> {}, calls::incrementAndGet))
                          .isInstanceOf(IllegalStateException.class);
                      assertThatThrownBy(() -> boot.guard(key, () -> {}, calls::incrementAndGet))
                          .isInstanceOf(IllegalStateException.class);
                      assertThatThrownBy(cmd::adopt).isInstanceOf(IllegalStateException.class);
                      assertThatThrownBy(run::stop).isInstanceOf(IllegalStateException.class);
                    });
                    throw new IllegalStateException("checked");
                  }))
          .hasMessage("checked");
      assertThat(calls).hasValue(0);
      run.stop();
    }
  }

  @Test
  void stopProbeAndFailedAuthorityUpdateCannotDispatchOrRevive() throws Exception {
    var path = Files.createDirectory(base.resolve("independent"));
    var active = new java.util.concurrent.atomic.AtomicReference<ParentActivation>();
    var checked = new java.util.concurrent.atomic.AtomicInteger();
    try (var boot =
        new ParentBoot(
            db,
            origin,
            path,
            stage -> {
              if ("pending".equals(stage)) {
                assertThatThrownBy(active.get()::beforeModel)
                    .isInstanceOf(IllegalStateException.class);
                checked.incrementAndGet();
              }
            })) {
      var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
      active.set(run);
      assertThatThrownBy(() ->
              boot.change(() -> {
                assertThatThrownBy(run::beforeModel).isInstanceOf(IllegalStateException.class);
                throw new IllegalArgumentException("update failed");
              }))
          .hasMessage("update failed");
      assertThat(checked).hasValue(1);
      assertThatThrownBy(run::beforeModel).isInstanceOf(IllegalStateException.class);
      assertThat(
              sql.sql("SELECT count(*) FROM checkpoint_parent_steps").query(Integer.class).single())
          .isZero();
    }
  }

  private ParentActivation twoChildren(ParentBoot boot) {
    var run = boot.open("project", "session", "parent", "task", "policy", () -> {});
    run.beforeModel();
    run.accept("ref", List.of(local("one"), local("two")), List.of());
    return run;
  }

  private ParentActivation.Command registered(ParentActivation run, int ordinal) {
    var current = new java.util.concurrent.atomic.AtomicReference<ParentActivation.Command>();
    assertThatThrownBy(() ->
            run.invoke(
                ordinal,
                () -> {
                  var command = ParentActivation.current();
                  command.local("inspect", "local", "pin");
                  current.set(command);
                  throw new IllegalStateException("lost before handle");
                }))
        .hasMessage("lost before handle");
    return current.get();
  }

  private int number(String query) {
    return db.read(c -> {
      try (var st = c.createStatement();
          var r = st.executeQuery(query)) {
        r.next();
        return r.getInt(1);
      }
    });
  }

  private void ddl(String query) {
    db.transaction(c -> {
      try (var st = c.createStatement()) {
        st.execute(query);
        return null;
      }
    });
  }

  private static void blocked(ParentActivation.Command command) {
    assertThatThrownBy(() ->
            command.reserveLocal(() -> {
              throw new AssertionError("reserved");
            }))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() ->
            command.startLocal(() -> {
              throw new AssertionError("launched");
            }))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(command::adopt).isInstanceOf(IllegalStateException.class);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"enumerating", "delivered"})
  void recoveryUsesTheSameFenceAndOnlyPendingChildren(String failure) throws Exception {
    var dir = Files.createDirectory(base.resolve("independent"));
    boolean enumerate = failure.equals("enumerating");
    var request = new java.util.concurrent.atomic.AtomicReference<String>();
    try (var boot =
        new ParentBoot(
            db,
            origin,
            dir,
            point -> {
              if (point.equals(failure)) throw new IllegalStateException("after first delivery");
            })) {
      var run = twoChildren(boot);
      request.set(ParentActivation.digest(List.of("stop/v1", run.root())));
      var first = registered(run, 0);
      var second = registered(run, 1);
      if (enumerate)
        ddl(
            """
            CREATE TRIGGER fail_child BEFORE INSERT ON delegation_parent_delivery
            WHEN (SELECT count(*) FROM delegation_parent_delivery)=1
            BEGIN SELECT RAISE(ABORT,'fail second');END
            """);
      assertThatThrownBy(run::stop).isInstanceOf(RuntimeException.class);
      blocked(first);
      blocked(second);
      assertThat(number("SELECT count(*) FROM delegation_parent_stops WHERE version=1")).isOne();
      if (enumerate) {
        assertThat(number("SELECT count(*) FROM delegation_parent_delivery")).isZero();
        ddl("DROP TRIGGER fail_child");
      } else {
        assertThat(number("SELECT count(*) FROM delegation_parent_delivery WHERE state='PENDING'"))
            .isOne();
        assertThat(number("SELECT count(*) FROM delegation_parent_delivery WHERE state='FENCED'"))
            .isOne();
      }
    }
    var delivered = new java.util.concurrent.atomic.AtomicInteger();
    try (var boot =
        new ParentBoot(
            db,
            origin,
            dir,
            point -> {
              if ("delivered".equals(point)) delivered.incrementAndGet();
            })) {
      assertThat(boot.installed()).isTrue();
      assertThat(delivered).hasValue(enumerate ? 2 : 1);
      assertThat(number("SELECT count(*) FROM delegation_parent_stops")).isOne();
      assertThat(
              number(
                  """
                  SELECT count(*) FROM delegation_parent_delivery JOIN delegation_parent_stops s USING(request)
                  JOIN delegation_parent_admissions a USING(receipt)
                  WHERE s.version=1 AND state='FENCED' AND a.local_calls=0 AND a.local_reserved=0 AND a.adopted=0
                  AND request='\
                  """
                      + request.get()
                      + "'"))
          .isEqualTo(2);
      assertThat(number("SELECT count(*) FROM delegation_operations")).isZero();
    }
  }

  @Test
  void replayRepairsOnlyCheckpointAfterSavedResponse() throws Exception {
    var dir = Files.createDirectory(base.resolve("independent"));
    try (var boot = new ParentBoot(db, origin, dir)) {
      var run = twoChildren(boot);
      sql.sql(
              """
              CREATE TRIGGER refuse_save BEFORE UPDATE OF response ON checkpoint_parent_commands
              BEGIN SELECT RAISE(ABORT,'response not written');END
              """)
          .update();
      var launched = new java.util.concurrent.atomic.AtomicInteger();
      var reserved = new java.util.concurrent.atomic.AtomicInteger();
      var current = new java.util.concurrent.atomic.AtomicBoolean(true);
      assertThatThrownBy(() ->
              run.invoke(
                  0,
                  () -> {
                    var child = ParentActivation.current();
                    child.local("inspect", "local", "pin");
                    child.requireProjection(() -> {
                      if (!current.get()) throw new IllegalStateException("revoked");
                    });
                    assertThat(child.reserveLocal(() -> reserved.incrementAndGet() == 1)).isTrue();
                    child.startLocal(launched::incrementAndGet);
                    child.usage(7);
                    child.adopt();
                    return "saved";
                  }))
          .isInstanceOf(RuntimeException.class);
      assertThat(
              number(
                  "SELECT count(*) FROM delegation_parent_admissions WHERE version=1 AND adopted=1"))
          .isOne();
      assertThat(
              sql.sql("SELECT count(*) FROM checkpoint_parent_commands WHERE response IS NOT NULL")
                  .query(Integer.class)
                  .single())
          .isZero();
      sql.sql("DROP TRIGGER refuse_save").update();
      run.accept("ref", List.of(local("one"), local("two")), List.of());
      java.util.function.Supplier<String> unexpected =
          () -> {
            throw new AssertionError("reissued");
          };
      assertThat(run.invoke(0, unexpected)).isEqualTo("saved");
      assertThat(
              sql.sql("SELECT count(*) FROM checkpoint_parent_commands WHERE state='SAVED'")
                  .query(Integer.class)
                  .single())
          .isOne();
      assertThatThrownBy(
              () -> run.accept("ref", List.of(local("regenerated"), local("two")), List.of()))
          .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(
              () -> run.accept("ref", List.of(local("one"), local("two")), List.of("different")))
          .isInstanceOf(IllegalStateException.class);
      current.set(false);
      assertThatThrownBy(() -> run.invoke(0, unexpected)).hasMessage("revoked");
      assertThat(launched).hasValue(1);
      assertThat(reserved).hasValue(1);
      assertThat(
              number(
                  "SELECT count(*) FROM delegation_parent_admissions WHERE local_tokens=7 AND version=1"))
          .isOne();
      assertThat(number("SELECT count(*) FROM delegation_operations")).isZero();
      assertThat(number("SELECT count(*) FROM delegation_grant_debits")).isZero();
    }
  }

  @Test
  void lateHandleIsCancelledExactlyOnceWithoutSubscription() throws Exception {
    var dir = Files.createDirectory(base.resolve("independent"));
    try (var boot = new ParentBoot(db, origin, dir)) {
      var run = twoChildren(boot);
      var child = registered(run, 0);
      run.stop();
      var cancelled = new java.util.concurrent.atomic.AtomicInteger();
      assertThatThrownBy(() -> child.cancelWith(cancelled::incrementAndGet))
          .isInstanceOf(IllegalStateException.class);
      blocked(child);
      run.stop();
      assertThat(cancelled).hasValue(1);
      assertThat(
              number(
                  "SELECT count(*) FROM delegation_parent_admissions WHERE local_calls=0 AND adopted=0"))
          .isOne();
    }
  }

  @Test
  void missingPendingWriteCannotMintAReceiptOrReopen() throws Exception {
    var dir = Files.createDirectory(base.resolve("independent"));
    Path pending;
    try (var boot = new ParentBoot(db, origin, dir)) {
      var run = twoChildren(boot);
      var child = registered(run, 0);
      pending =
          Files.createDirectory(
              dir.resolve("root-" + ParentActivation.digest(run.root()) + ".pending"));
      assertThatThrownBy(run::stop).isInstanceOf(RuntimeException.class);
      assertThat(number("SELECT count(*) FROM delegation_parent_stops")).isZero();
      blocked(child);
      assertThatThrownBy(() ->
              run.invoke(
                  1,
                  () -> {
                    throw new AssertionError("reissued");
                  }))
          .isInstanceOf(IllegalStateException.class);
      assertThat(number("SELECT count(*) FROM delegation_parent_admissions WHERE adopted=0"))
          .isOne();
    }
    Files.delete(pending);
    try (var recovered = new ParentBoot(db, origin, dir)) {
      assertThatThrownBy(() -> twoChildren(recovered)).isInstanceOf(IllegalStateException.class);
      assertThat(
              number(
                  "SELECT count(*) FROM delegation_parent_roots WHERE stop_version=1 AND state='CLOSED'"))
          .isOne();
    }
  }

  @Test
  void graphSlotsSurviveRedeliveryAndFenceOneBranchWithoutClosingItsSibling() throws Exception {
    try (var boot =
        new ParentBoot(db, origin, java.nio.file.Files.createDirectory(base.resolve("dag")))) {
      var graph =
          boot.openDag("project", "session", "parent", "task", "graph", "revision", () -> {});
      var calls = java.util.List.of(local("a"), local("b"));
      graph.registerNodes(calls);
      assertThat(
              sql.sql("SELECT count(*) FROM checkpoint_parent_commands WHERE state='READY'")
                  .query(Integer.class)
                  .single())
          .isEqualTo(2);
      var count = new java.util.concurrent.atomic.AtomicInteger();
      java.util.function.Supplier<String> invoke =
          () -> {
            var c = ParentActivation.current();
            assertThat(c.subject()).isEqualTo("dag");
            c.local("inspect", "local", "fixed");
            c.requireProjection(() -> {});
            assertThat(c.reserveLocal(() -> true)).isTrue();
            c.startLocal(count::incrementAndGet);
            c.adopt();
            return "fixed";
          };
      graph.stopNodes(() -> java.util.List.of(0));
      assertThatThrownBy(() -> graph.invoke(0, invoke)).isInstanceOf(IllegalStateException.class);
      assertThat(graph.invoke(1, invoke)).isEqualTo("fixed");
      assertThat(graph.invoke(1, invoke)).isEqualTo("fixed");
      assertThat(count).hasValue(1);
      assertThatThrownBy(() -> graph.registerNodes(java.util.List.of(local("b"), local("a"))))
          .isInstanceOf(IllegalStateException.class);
      graph.stop();
      assertThatThrownBy(() -> graph.invoke(1, invoke)).isInstanceOf(IllegalStateException.class);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"lost", "wrong", "reset", "child", "witness"})
  void dagVerifiesDurableAdmissionAgainBeforeTheFirstSubscription(String damage) throws Exception {
    var independent = java.nio.file.Files.createDirectory(base.resolve("proof"));
    var starts = new java.util.concurrent.atomic.AtomicInteger();
    try (var boot = new ParentBoot(db, origin, independent)) {
      var graph =
          boot.openDag("project", "session", "parent", "task", "graph", "revision", () -> {});
      graph.registerNodes(java.util.List.of(local("A"), local("B")));
      assertThatThrownBy(() ->
              graph.invoke(
                  0,
                  () -> {
                    var c = ParentActivation.current();
                    c.local("inspect", "local", "fixed");
                    c.requireProjection(() -> {});
                    assertThat(c.reserveLocal(() -> true)).isTrue();
                    switch (damage) {
                      case "lost" ->
                          sql.sql("DELETE FROM checkpoint_parent_commands WHERE call_id='A'")
                              .update();
                      case "wrong" ->
                          sql.sql(
                                  "UPDATE checkpoint_parent_commands SET input='other' WHERE call_id='A'")
                              .update();
                      case "reset" ->
                          sql.sql(
                                  "UPDATE checkpoint_parent_commands SET state='READY',admission=NULL WHERE call_id='A'")
                              .update();
                      case "child" ->
                          db.transaction(d -> {
                            try (var s = d.createStatement()) {
                              return s.executeUpdate(
                                  "UPDATE delegation_parent_admissions SET input='other'");
                            }
                          });
                      case "witness" -> {
                        try {
                          java.nio.file.Files.delete(
                              independent.resolve("child-" + graph.receipt(0)));
                        } catch (java.io.IOException e) {
                          throw new AssertionError(e);
                        }
                      }
                      default -> throw new AssertionError();
                    }
                    c.startLocal(starts::incrementAndGet);
                    return "unused";
                  }))
          .isInstanceOf(IllegalStateException.class);
      assertThat(starts).hasValue(0);
      int calls =
          db.read(d -> {
            try (var s = d.createStatement();
                var rows = s.executeQuery("SELECT local_calls FROM delegation_parent_admissions")) {
              rows.next();
              return rows.getInt(1);
            }
          });
      assertThat(calls).isZero();
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"reserve", "start", "adopt", "receipt"})
  void dagStopPrecedesDelayedWorkerEvenWhenItIgnoresInterrupt(String point) throws Exception {
    try (var boot =
            new ParentBoot(db, origin, java.nio.file.Files.createDirectory(base.resolve("late")));
        var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var run = boot.openDag("project", "session", "parent", "task", "g", "fixed", () -> {});
      run.registerNodes(java.util.List.of(local("A")));
      var paused = new java.util.concurrent.CountDownLatch(1);
      var gate = new java.util.concurrent.CountDownLatch(1);
      var starts = new java.util.concurrent.atomic.AtomicInteger();
      var result =
          pool.submit(() ->
              run.invoke(
                  0,
                  () -> {
                    var cmd = ParentActivation.current();
                    cmd.local("review", "local", "usage-v2/fixed");
                    cmd.requireProjection(() -> {});
                    java.util.function.Consumer<String> waitAt =
                        name -> {
                          if (!point.equals(name)) return;
                          paused.countDown();
                          try {
                            if (!gate.await(15, java.util.concurrent.TimeUnit.SECONDS))
                              throw new AssertionError();
                          } catch (InterruptedException ignored) {
                            Thread.interrupted();
                          }
                        };
                    waitAt.accept("reserve");
                    assertThat(cmd.reserveLocal(() -> true)).isTrue();
                    waitAt.accept("start");
                    cmd.startLocal(starts::incrementAndGet);
                    waitAt.accept("adopt");
                    if ("adopt".equals(point)) cmd.usage(17);
                    cmd.adopt();
                    waitAt.accept("receipt");
                    return "response";
                  }));
      try {
        assertThat(paused.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        run.stop();
      } finally {
        gate.countDown();
      }
      assertThatThrownBy(() -> result.get(10, java.util.concurrent.TimeUnit.SECONDS))
          .isInstanceOf(java.util.concurrent.ExecutionException.class)
          .hasCauseInstanceOf(IllegalStateException.class);
      assertThat(starts).hasValue(java.util.Set.of("reserve", "start").contains(point) ? 0 : 1);
      assertThat(number("SELECT local_reserved FROM delegation_parent_admissions"))
          .isEqualTo("reserve".equals(point) ? 0 : 1);
      assertThat(number("SELECT adopted FROM delegation_parent_admissions"))
          .isEqualTo("receipt".equals(point) ? 1 : 0);
      assertThat(number("SELECT version FROM delegation_parent_admissions")).isZero();
      assertThat(number("SELECT count(*) FROM delegation_operations")).isZero();
      if ("adopt".equals(point))
        assertThat(number("SELECT local_tokens FROM delegation_parent_admissions")).isEqualTo(17);
    }
  }
}
