package dev.mikoto2000.rei.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.externalagent.ExternalReviewRepository;
import dev.mikoto2000.rei.externalagent.ImplementationRequestRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class DirectCutoverTest {
  public static Runnable prepareShell(Path site, dev.mikoto2000.rei.subagent.SubAgentRunner runner)
      throws Exception {
    var fixture = new DirectCutoverTest();
    fixture.root = site;
    fixture.install();
    runner.install(new InstalledDelegationAccess(site));
    var pin = fixture.plan();
    return () -> {
      try {
        fixture.apply(pin);
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    };
  }

  @TempDir Path root;
  static final String C = "memory-consolidation.db";
  static final String M = "memory.db";
  static final String S = "storage.db";
  static final String REVIEW = "92e04fa2-31fd-4621-92ac-b6f66450a979";
  static final String REQUEST = "514ea49a-8709-4211-8f81-d1c70ef5124f";

  @BeforeEach
  void install() throws Exception {
    try (var coordinator = new StorageMigrationCoordinator(root)) {
      coordinator.prepare();
    }
    var ds = new org.sqlite.SQLiteDataSource();
    ds.setUrl(url(root.resolve(C)));
    new ExternalReviewRepository(ds, Clock.systemUTC());
    new ImplementationRequestRepository(ds, Clock.systemUTC());
    sql(M, "create table subagent_checkpoints(id text primary key,revision integer,snapshot text)");
    sql(C, "create table tool_discovery_runs(metadata text)");
    sql(C, "create table tool_approvals(status text)");
    sql(C, "create table text_change_sets(id text,status text,body blob)");
    sql(C, "insert into text_change_sets values('shared','PROPOSED',x'120034')");
    sql(C, "insert into tool_approvals values('APPROVED')");
    Files.writeString(root.resolve("knowledge"), "private");
  }

  private static String url(Path p) {
    return "jdbc:sqlite:" + p.toUri().toASCIIString();
  }

  private void sql(String db, String q) throws Exception {
    if (db.equals(S)) {
      new StorageDatabase(root)
          .transaction(c -> {
            try (var s = c.createStatement()) {
              s.execute(q);
            }
            return null;
          });
      return;
    }
    try (var c = DriverManager.getConnection(url(root.resolve(db)));
        var s = c.createStatement()) {
      s.execute(q);
    }
  }

  private String value(Path db, String q) throws Exception {
    try (var c = DriverManager.getConnection(url(db) + "?immutable=1&mode=ro");
        var s = c.createStatement();
        var r = s.executeQuery(q)) {
      assertTrue(r.next());
      return r.getString(1);
    }
  }

  private void legacy() throws Exception {
    sql(
        C,
        "insert into external_reviews values('"
            + REVIEW
            + "','p','root','s','run','file',null,'SUCCESS',1,2,'{\"status\":\"SUCCESS\",\"reviewId\":\""
            + REVIEW
            + "\",\"changeSetId\":\"shared\"}','codex')");
    sql(
        C,
        "insert into implementation_requests values('"
            + REQUEST
            + "',1,'"
            + "a".repeat(64)
            + "','p','root','s','run','message','user','codex','',null,'{}','','NOT_EVALUATED',null,'NEEDS_CLARIFICATION',null,null,1,1,null)");
  }

  private String plan() throws Exception {
    return DirectCutover.inspect(root).digest();
  }

  private void apply(String digest) throws Exception {
    DirectCutover.apply(root, digest, stage -> {});
  }

  @Test
  void firstInstallationAndReplay() throws Exception {
    assertFalse(DirectCutover.allowed(root, false));
    var pin = plan();
    apply(pin);
    assertTrue(DirectCutover.allowed(root, false));
    assertTrue(DirectCutover.allowed(root, true));
    Files.writeString(root.resolve("knowledge"), "newer");
    apply(pin);
    assertThrows(Exception.class, () -> apply("b".repeat(64)));
    assertEquals("newer", Files.readString(root.resolve("knowledge")));
  }

  @Test
  void deletesOnlyProvenLegacyRowsAndKeepsExposure() throws Exception {
    legacy();
    var before = Files.readAllBytes(root.resolve(C));
    var s = Files.readAllBytes(root.resolve(S));
    var m = Files.readAllBytes(root.resolve(M));
    var pin = plan();
    assertArrayEquals(before, Files.readAllBytes(root.resolve(C)));
    apply(pin);
    assertTrue(DirectCutover.allowed(root, false));
    assertFalse(DirectCutover.allowed(root, true));
    var installed = new SqliteDelegationLedger(new StorageObjectRegistry(root));
    assertThrows(
        IllegalStateException.class,
        () ->
            installed.requireAdmission(new SqliteDelegationLedger.Scope("p", "s", "me"), "scope"));
    assertEquals("0", value(root.resolve(C), "select count(*) from external_reviews"));
    assertEquals("0", value(root.resolve(C), "select count(*) from implementation_requests"));
    assertEquals("120034", value(root.resolve(C), "select hex(body) from text_change_sets"));
    assertEquals("APPROVED", value(root.resolve(C), "select status from tool_approvals"));
    assertArrayEquals(s, Files.readAllBytes(root.resolve(S)));
    assertArrayEquals(m, Files.readAllBytes(root.resolve(M)));
    assertArrayEquals(
        before, Files.readAllBytes(root.resolve(".storage/phase9-cutover/backup").resolve(C)));
    assertEquals("private", Files.readString(root.resolve("knowledge")));
  }

  @Test
  void pendingAndActiveAreNotErased() throws Exception {
    legacy();
    sql(C, "update external_reviews set status='STARTED',result=null,completed=null");
    var p = DirectCutover.inspect(root);
    assertEquals("UNSETTLED", p.facts().stop());
    assertThrows(Exception.class, () -> apply(p.digest()));
    assertEquals("STARTED", value(root.resolve(C), "select status from external_reviews"));
  }

  @Test
  void oldModelAndLooseReceiptBlockBeforeDescent() throws Exception {
    sql(M, "insert into subagent_checkpoints values('job',1,'UNKNOWN')");
    assertEquals("UNSETTLED", DirectCutover.inspect(root).facts().stop());
    Files.createDirectories(root.resolve("isolated-implementations"));
    Files.writeString(root.resolve("isolated-implementations/receipt.json"), "pending");
    assertThrows(Exception.class, this::plan);
  }

  @Test
  void approvalReservationAndExposureSurvive() throws Exception {
    sql(S, "insert into delegation_exposure(scope,max_active,denied) values('scope',1,1)");
    sql(S, "insert into delegation_decisions values('approved','attempt','ATTEMPT')");
    sql(
        S,
        "insert into delegation_attempts(id,project,session,principal,admission,digest,plan_ref,snapshot_ref,snapshot_digest,profile_revision,registration,model,exposure_scope,deadline,payload_digests,binding_digest,approval,approval_consumed,state) values('attempt','p','s','user','a','d','pr','sr','sd','r','reg','model','scope',10,'[]','bind','approved',1,'UNKNOWN')");
    sql(
        S,
        "insert into delegation_operations(id,attempt_id,ordinal,epoch,payload_digest,intent_at,state) values('op','attempt',1,1,'x',1,'POSSIBLE')");
    var before = Files.readAllBytes(root.resolve(S));
    var p = DirectCutover.inspect(root);
    assertEquals(1L, p.facts().counts().get("possible"));
    assertEquals(1L, p.facts().counts().get("approvalConsumed"));
    assertThrows(Exception.class, () -> apply(p.digest()));
    assertArrayEquals(before, Files.readAllBytes(root.resolve(S)));
    sql(S, "update delegation_operations set state='TERMINAL',observed_tokens=14");
    sql(S, "update delegation_attempts set state='COMPLETE'");
    assertEquals("INDEPENDENT_REQUIRED", DirectCutover.inspect(root).facts().stop());
    assertEquals("14", value(root.resolve(S), "select observed_tokens from delegation_operations"));
  }

  @Test
  void sharedAndAmbiguousStay() throws Exception {
    legacy();
    sql(C, "update implementation_requests set project=''");
    sql(C, "insert into tool_discovery_runs values('" + REVIEW + "')");
    apply(plan());
    assertEquals(REVIEW, value(root.resolve(C), "select id from external_reviews"));
    assertEquals(REQUEST, value(root.resolve(C), "select id from implementation_requests"));
  }

  @Test
  void changingTheSourceInvalidatesConsent() throws Exception {
    var pin = plan();
    legacy();
    assertThrows(Exception.class, () -> apply(pin));
    assertEquals("NOT_STARTED", DirectCutover.status(root));
    sql(
        C,
        "create trigger unexpected after delete on external_reviews begin delete from text_change_sets;end");
    assertThrows(Exception.class, this::plan);
    assertEquals("shared", value(root.resolve(C), "select id from text_change_sets"));
  }

  @Test
  void coordinatorAndSqliteWritersFenceDeletion() throws Exception {
    var pin = plan();
    try (var lease = new StorageMigrationCoordinator(root)) {
      assertThrows(Exception.class, () -> apply(pin));
    }
    try (var db = DriverManager.getConnection(url(root.resolve(C)));
        var s = db.createStatement()) {
      s.execute("BEGIN IMMEDIATE");
      assertThrows(Exception.class, () -> apply(pin));
    }
    assertEquals("NOT_STARTED", DirectCutover.status(root));
    Files.createFile(root.resolve(".parent-owner"));
    assertThrows(Exception.class, this::plan);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"INTENT", "BACKED_UP", "BEFORE_COMMIT", "COMMITTED"})
  void interrupted(String fail) throws Exception {
    legacy();
    var pin = plan();
    assertThrows(
        IllegalStateException.class,
        () ->
            DirectCutover.apply(
                root,
                pin,
                stage -> {
                  if (fail.equals(stage)) throw new IllegalStateException("power loss");
                }));
    assertTrue(DirectCutover.status(root).startsWith("HOLD"));
    assertThrows(Exception.class, () -> DirectCutover.startup(root));
    assertThrows(Exception.class, () -> apply(pin));
    assertEquals(
        fail.equals("COMMITTED") ? "0" : "1",
        value(root.resolve(C), "select count(*) from external_reviews"));
    assertFalse(DirectCutover.allowed(root, false));
  }

  @Test
  void backupFailureBeforeDeletion() throws Exception {
    legacy();
    var pin = plan();
    assertThrows(
        java.io.IOException.class,
        () ->
            DirectCutover.apply(
                root,
                pin,
                stage -> {
                  if (stage.equals("INTENT"))
                    try {
                      Files.createFile(root.resolve(".storage/phase9-cutover/backup"));
                    } catch (java.io.IOException e) {
                      throw new AssertionError(e);
                    }
                }));
    assertEquals("HOLD_INTENT", DirectCutover.status(root));
    assertEquals(REVIEW, value(root.resolve(C), "select id from external_reviews"));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {".storage/phase9-cutover", ".phase9-fence"})
  void lossOfOneWitnessCannotLiftHold(String missing) throws Exception {
    legacy();
    var pin = plan();
    apply(pin);
    Files.move(root.resolve(missing), root.resolve("detached"));
    assertFalse(DirectCutover.allowed(root, true));
    assertFalse(DirectCutover.allowed(root, false));
    assertThrows(Exception.class, this::plan);
    assertThrows(Exception.class, () -> apply(pin));
  }

  @Test
  void diagnosticRequiresExplicitOfflineConfirmation() throws Exception {
    var buffer = new java.io.ByteArrayOutputStream();
    try (var out = new java.io.PrintStream(buffer, true, java.nio.charset.StandardCharsets.UTF_8)) {
      var pin = plan();
      assertEquals(
          0, DirectCutover.run(root, new String[] {"--delegation-cutover", "dry-run"}, out));
      assertTrue(buffer.toString(java.nio.charset.StandardCharsets.UTF_8).contains(pin));
      assertEquals(
          2,
          DirectCutover.run(
              root, new String[] {"--delegation-cutover", "apply", "--confirm-reset", pin}, out));
      assertEquals(
          0,
          DirectCutover.run(
              root,
              new String[] {
                "--delegation-cutover", "apply", "--offline-exclusive", "--confirm-reset", pin
              },
              out));
      assertEquals(
          0, DirectCutover.run(root, new String[] {"--delegation-cutover", "status"}, out));
      assertTrue(buffer.toString(java.nio.charset.StandardCharsets.UTF_8).contains("COMPLETE"));
    }
  }

  @Test
  void disabledDurableHasNoCheckpointTable() throws Exception {
    sql(M, "drop table subagent_checkpoints");
    sql(M, "create table chat_history(id text primary key,body text)");
    sql(M, "insert into chat_history values ('normal','kept')");
    var before = Files.readAllBytes(root.resolve(M));
    apply(plan());
    assertArrayEquals(before, Files.readAllBytes(root.resolve(M)));
  }

  @Test
  void damagedBackupBlocksRestartStatusAndReplay() throws Exception {
    legacy();
    var pin = plan();
    apply(pin);
    Files.writeString(root.resolve(".storage/phase9-cutover/backup/knowledge"), "other");
    assertThrows(java.io.IOException.class, () -> DirectCutover.startup(root));
    assertThrows(java.io.IOException.class, () -> apply(pin));
    var out = new java.io.ByteArrayOutputStream();
    try (var report = new java.io.PrintStream(out, true, java.nio.charset.StandardCharsets.UTF_8)) {
      assertEquals(
          4, DirectCutover.run(root, new String[] {"--delegation-cutover", "status"}, report));
      assertTrue(out.toString(java.nio.charset.StandardCharsets.UTF_8).contains("HOLD"));
    }
    assertEquals("0", value(root.resolve(C), "select count(*) from external_reviews"));
  }

  @Test
  void unexpectedTypeAndNullableOwnerAreNotTheProductionSchema() throws Exception {
    legacy();
    sql(C, "alter table external_reviews rename to original");
    sql(
        C,
        "create table external_reviews(id TEXT PRIMARY KEY,project TEXT,root TEXT,session TEXT,run TEXT,target TEXT,previous TEXT,status TEXT,created TEXT,completed TEXT,result TEXT,agent TEXT)");
    sql(C, "insert into external_reviews select * from original");
    sql(C, "drop table original");
    assertThrows(java.io.IOException.class, this::plan);
  }

  @Test
  void sharedReferenceOutsideLegacyTablesPreservesTheProjection() throws Exception {
    legacy();
    sql(C, "create table shared_ref(projection text)");
    sql(C, "insert into shared_ref values('ref-" + REVIEW + "')");
    apply(plan());
    assertEquals(REVIEW, value(root.resolve(C), "select id from external_reviews"));
    assertEquals("ref-" + REVIEW, value(root.resolve(C), "select projection from shared_ref"));
  }

  @Test
  void legacyWitnessWithoutSqliteOwnerBlocksCutover() throws Exception {
    legacy();
    var pin = plan();
    // permitLegacy writes a witness before the SQLite ownership transaction commits.
    var witness = root.resolve(".storage/plan-route-witnesses/plan-" + "a".repeat(64) + "/legacy");
    Files.createDirectories(witness.getParent());
    Files.writeString(witness, "legacy");
    var before = Files.readAllBytes(root.resolve(C));
    var report = new java.io.ByteArrayOutputStream();
    try (var out = new java.io.PrintStream(report, true, java.nio.charset.StandardCharsets.UTF_8)) {
      assertEquals(
          4, DirectCutover.run(root, new String[] {"--delegation-cutover", "dry-run"}, out));
      assertTrue(report.toString(java.nio.charset.StandardCharsets.UTF_8).contains("witness"));
    }
    assertThrows(java.io.IOException.class, this::plan);
    assertThrows(java.io.IOException.class, () -> apply(pin));
    assertFalse(DirectCutover.allowed(root, true));
    assertEquals("NOT_STARTED", DirectCutover.status(root));
    assertEquals("legacy", Files.readString(witness));
    assertArrayEquals(before, Files.readAllBytes(root.resolve(C)));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "DELETE FROM storage_migrations WHERE version=43",
        "DELETE FROM delegation_rollout_origin"
      })
  void userVersionAloneCannotAuthorizeReset(String corruption) throws Exception {
    legacy();
    var pin = plan();
    sql(S, corruption);
    var before = Files.readAllBytes(root.resolve(C));
    var buffer = new java.io.ByteArrayOutputStream();
    try (var out = new java.io.PrintStream(buffer, true, java.nio.charset.StandardCharsets.UTF_8)) {
      assertEquals(
          4, DirectCutover.run(root, new String[] {"--delegation-cutover", "dry-run"}, out));
      assertFalse(buffer.toString(java.nio.charset.StandardCharsets.UTF_8).contains("digest="));
    }
    assertThrows(Exception.class, () -> apply(pin));
    assertEquals("NOT_STARTED", DirectCutover.status(root));
    assertArrayEquals(before, Files.readAllBytes(root.resolve(C)));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "project=char(9), session=char(10)",
    "completed='unknown', hash='zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz'",
    "run=char(0), origin_message=char(160)",
    "root=x'61', updated='unknown'"
  })
  void ambiguousLegacyRecordsAreRetained(String review, String request) throws Exception {
    legacy();
    sql(C, "UPDATE external_reviews SET " + review);
    sql(C, "UPDATE implementation_requests SET " + request);
    var p = DirectCutover.inspect(root);
    assertEquals(0L, p.facts().counts().get("deleteReviews"));
    assertEquals(0L, p.facts().counts().get("deleteRequests"));
    apply(p.digest());
    assertEquals(REVIEW, value(root.resolve(C), "select id from external_reviews"));
    assertEquals(REQUEST, value(root.resolve(C), "select id from implementation_requests"));
    assertFalse(DirectCutover.allowed(root, true));
  }
}
