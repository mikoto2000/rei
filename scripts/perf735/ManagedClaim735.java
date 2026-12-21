package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.GrantBook.rows;

import dev.mikoto2000.rei.storage.SqliteDelegationLedger.Attempt;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger.GrantRequest;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger.Lease;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger.Operation;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger.Plan;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger.Scope;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger.StandingGrant;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger.State;
import dev.mikoto2000.rei.subagent.StandaloneSubAgentBudget;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class ManagedClaim735 {
  static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  static final Scope OWNER = new Scope("fixture-project", "fixture-session", "local-shell");
  static final String PAYER = "plan-" + "b".repeat(64);
  static final String PAYLOAD = "a".repeat(64);
  private static final String ADMISSION = "claim735";
  static final int CEILING = 128;
  private static final int EXPOSURE = 32;

  private record Fixture(StorageDatabase db, SqliteDelegationLedger ledger, Lease lease, String lineage) {}
  private record Snapshot(String fingerprint, Map<String, Object> state) {}
  private record Arm(Snapshot before, Snapshot after) {}

  static void require(boolean condition, String message) {
    if (!condition) throw new IllegalStateException(message);
  }

  record Authority(StorageDatabase db, SqliteDelegationLedger ledger, GrantBook book,
      PlanShellActivations routes, GrantBook.Candidate draft, GrantBook.Selection selection,
      String approval) {}

  static Authority authority(StorageDatabase db) {
    var ledger = new SqliteDelegationLedger(db);
    var book = new GrantBook(db);
    var routes = new PlanShellActivations(db);
    require(db.parentBoot().get() == null, "parent installed in parentless fixture");
    ledger.registerExposureLimit(PAYER, EXPOSURE);
    routes.activate(PAYER, "registration", "verified");
    book.publishPolicy(PAYER, 1, CEILING, NOW);
    var draft = new GrantBook.Candidate(OWNER, PAYER, "synthetic-profile", "config",
        "{\"purposes\":[\"fixture\"]}", EXPOSURE);
    long serial = ((Number) book.compare(draft).get("serial")).longValue();
    var review = book.review(draft, "independent", null, serial, 0, "fixture-manager",
        "synthetic review", CEILING, NOW);
    var selection = book.select(draft, "single", (String) review.get("receipt"), true, "boot", NOW);
    var request = ledger.grantRequest(OWNER,
        new GrantRequest(selection.lineage(), "synthetic-profile", "config", selection.digest(),
            "fixture-grant", NOW.plusSeconds(90)), "boot", true, selection);
    String approval = "standing-fixture-human";
    ledger.confirmGrant(new StandingGrant(selection.lineage(), selection.digest(), approval, 1,
        EXPOSURE, request.deadline()), request.run(), NOW, Runnable::run);

    return new Authority(db, ledger, book, routes, draft, selection, approval);
  }

  static Lease reserve(Authority fixture, String admission, boolean standing) {
    var ledger = fixture.ledger();
    var selection = fixture.selection();
    var snapshot = new ProtectedDelegationSnapshots(fixture.db()).save(OWNER, new byte[]{1, 2, 3});
    var plan = new Plan(admission, snapshot.id(), snapshot.sha256(), snapshot.id(), "revision",
        "registration", PAYER, "model", NOW.plusSeconds(100), List.of(PAYLOAD));
    Attempt attempt = ledger.prepareProtected(OWNER, plan);
    var activation = new PlanShellActivations.Activation(attempt.id(), admission, "agent", "profile",
        standing ? "standing-" + attempt.id() : "manual-" + admission);
    if (standing) fixture.book().pin(attempt.id(), selection.lineage(), fixture.approval(), admission);
    fixture.routes().record(activation, null);
    var budget = StandaloneSubAgentBudget.forFixedPlan(1, 1, 0);
    var run = fixture.routes().reserve(activation, 1, budget);
    if (standing) {
      ledger.prepareGranted(OWNER, attempt.id(), attempt.digest(), selection.lineage(),
          selection.digest(), run, run, NOW);
    } else {
      ledger.approveProtected(OWNER, attempt.id(), attempt.digest(), activation.approval(), run,
          NOW.plusSeconds(90), NOW);
    }
    return ledger.acquire(OWNER, attempt.id(), "fixture-worker", NOW, Duration.ofSeconds(5));
  }

  static void finish(SqliteDelegationLedger ledger, Lease lease, Operation op) {
    require(ledger.observeTerminal(lease, op.id(), "synthetic-result", 0L, NOW),
        "terminal evidence refused");
    ledger.adoptProtected(lease, op.id(), "synthetic-validation", CLOCK, Runnable::run);
    var attempt = ledger.inspect(OWNER, lease.attempt()).orElseThrow();
    require(attempt.state() == State.COMPLETE && attempt.operations().size() == 1
        && Long.valueOf(0).equals(attempt.operations().getFirst().observedTokens()),
        "known-zero adoption differs");
  }

  private static Fixture seed(StorageDatabase db) {
    var authority = authority(db);
    return new Fixture(db, authority.ledger(), reserve(authority, ADMISSION, true),
        authority.selection().lineage());
  }

  private static Snapshot snapshot(Fixture fixture) throws Exception {
    var db = fixture.db();
    db.transaction(conn -> {
      GrantBook.verify(db, conn, PAYER);
      return null;
    });
    var state = db.read(conn -> {
      var fields = new TreeMap<String, Object>();
      fields.put("businessTime", NOW.toString());
      fields.put("jdbc", conn.getMetaData().getDriverVersion());
      fields.put("schema", GrantBook.count(conn, "PRAGMA user_version"));
      fields.put("ceiling", GrantBook.limit(conn, PAYER));
      fields.put("exposure", rows(conn,
          "SELECT max_active,denied FROM delegation_exposure WHERE scope=?", PAYER));
      fields.put("grant", rows(conn,
          "SELECT decision,per_activation,lifetime,expires,revoked FROM delegation_grants WHERE lineage=?",
          fixture.lineage()));
      fields.put("attempts", rows(conn, """
          SELECT project,session,principal,admission,state,epoch,worker,lease_until,deadline,
            payload_digests,approval_consumed,grant_lineage IS NOT NULL,profile_revision,registration,model
          FROM delegation_attempts WHERE exposure_scope=? ORDER BY admission
          """, PAYER));
      fields.put("operations", rows(conn, """
          SELECT ordinal,o.epoch,o.state,observed_tokens,validated_ref IS NOT NULL
          FROM delegation_operations o JOIN delegation_attempts a ON a.id=o.attempt_id
          WHERE exposure_scope=? ORDER BY admission,ordinal
          """, PAYER));
      fields.put("history", rows(conn,
          "SELECT serial,action FROM delegation_grant_history WHERE scope=? ORDER BY serial", PAYER));
      fields.put("debits", GrantBook.count(conn,
          "SELECT count(*) FROM delegation_grant_debits WHERE lineage=?", fixture.lineage()));
      return fields;
    });
    try (var entries = Files.list(db.planWitnessDirectory().resolve(PAYER))) {
      var names = entries.map(path -> path.getFileName().toString())
          .filter(name -> name.matches("grant-[0-9]+")).sorted().toList();
      require(names.size() == count(state, "history"), "witness and journal counts differ");
      state.put("witness", names);
    }
    byte[] canonical = StorageDatabase.JSON.writeValueAsBytes(state);
    return new Snapshot(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical)),
        state);
  }

  private static int count(Map<String, Object> state, String key) {
    return ((List<?>) state.get(key)).size();
  }

  private static Arm runArm(Path runRoot, String name, Arm expected) throws Exception {
    var arm = Files.createDirectory(runRoot.resolve(name));
    var storage = Files.createDirectory(arm.resolve("storage"));
    var independent = Files.createDirectory(arm.resolve("independent"));
    boolean coarse = name.equals("coarse");
    raw(runRoot, "arm-start", name, Map.of("S", storage.toString(), "independent", independent.toString()));
    try (var gate = new StorageMigrationCoordinator(storage)) {
      gate.prepare();
      var db = new StorageDatabase(storage);
      require(db.usePlanCredentialDirectory(independent), "independent witness path rejected");
      try (var wal = db.keepWalOpen()) {
        var fixture = seed(db);
        Snapshot before = snapshot(fixture);
        var state = before.state();
        require(count(state, "attempts") == 1 && count(state, "operations") == 0
            && count(state, "grant") == 1 && (long) state.get("debits") == 0
            && (long) state.get("ceiling") > 0 && count(state, "history") > 0,
            "unexpected pre-claim cardinality");
        require(fixture.ledger().inspect(OWNER, fixture.lease().attempt()).orElseThrow().state()
            == State.ACTIVE, "prepared attempt is not active");
        raw(runRoot, "pre-claim", name, before);
        require(expected == null || expected.before().state().equals(state),
            "isolated fixture fingerprint differs; no second claim");

        long start;
        long returned;
        Operation op;
        var timing = coarse ? ClaimTiming.begin() : null;
        try (timing) {
          start = System.nanoTime();
          op = fixture.ledger().claim(fixture.lease(), 1, PAYLOAD, NOW);
          returned = System.nanoTime();
        }
        raw(runRoot, "claim-return", name, Map.of("elapsedNs", returned - start,
            "operation", op.id(), "timingMissing", coarse ? timing.missing() : 0,
            "timingDropped", coarse ? timing.dropped() : 0));
        var claimed = snapshot(fixture).state();
        require((long) claimed.get("debits") == 1 && count(claimed, "operations") == 1
            && count(claimed, "history") == count(state, "history") + 1,
            "claim did not create exactly one debit, operation and journal event");
        finish(fixture.ledger(), fixture.lease(), op);
        var after = snapshot(fixture);
        require((long) after.state().get("debits") == 1
            && count(after.state(), "history") == count(state, "history") + 3,
            "terminal/adopt accounting differs");
        raw(runRoot, "post-claim", name, after);
        require(expected == null || expected.after().state().equals(after.state()),
            "post-claim logical state differs between arms");
        writeWave(runRoot, name, op.id(), start, returned, timing);
        return new Arm(before, after);
      }
    }
  }

  private static void writeWave(Path root, String name, String op, long start, long end,
      ClaimTiming timing) throws Exception {
    long duration = end - start;
    var call = new LinkedHashMap<String, Object>();
    call.put("id", name);
    call.put("submit_ns", 0);
    call.put("begin_ns", 0);
    call.put("end_ns", duration);
    call.put("outcome", "ok");
    call.put("outer_checked", true);
    call.put("business_completed", 1);
    call.put("issued", List.of(Map.of("id", op, "at_ns", duration)));
    call.put("stop", null);
    boolean traceComplete = timing != null && timing.missing() == 0 && timing.dropped() == 0;
    call.put("trace", timing == null ? null : (traceComplete ? "complete" : "missing"));
    call.put("spans", traceComplete ? timing.spans(start) : List.of());
    var entry = Map.of("id", name, "route", "managed-claim", "operation", "claim");
    var wave = Map.of("mode", timing == null ? "outer" : "detailed",
        "wall_ns", List.of(0, Math.max(duration, System.nanoTime() - start)),
        "lanes", Map.of("writer", List.of(entry)), "calls", List.of(call));
    Files.writeString(root.resolve(name + "-wave.json"), StorageDatabase.JSON.writeValueAsString(wave),
        StandardOpenOption.CREATE_NEW);
    require(timing == null || traceComplete, "coarse timing incomplete");
  }

  static void raw(Path root, String phase, String arm, Object data) throws Exception {
    var line = StorageDatabase.JSON.writeValueAsString(Map.of("phase", phase, "arm", arm, "data", data));
    Files.writeString(root.resolve("events.jsonl"), line + "\n",
        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
  }

  public static void main(String[] args) throws Exception {
    require(args.length == 1 || (args.length == 2 && args[1].equals("history733")),
        "expected a new supervised run directory and optional history733 profile");
    Path root = Path.of(args[0]).toRealPath();
    require(Files.isRegularFile(root.resolve("plan.json"))
        && !Files.exists(root.resolve("events.jsonl")), "run directory already used or unplanned");
    if (args.length == 2) {
      HistoryClaim733.run(root);
      return;
    }
    raw(root, "environment", "pair", Map.of("os", System.getProperty("os.name"),
        "arch", System.getProperty("os.arch"), "java", System.getProperty("java.version"),
        "jdbc", org.sqlite.SQLiteJDBCLoader.getVersion(), "preset", "one-parentless-claim-per-arm"));
    Arm expected = runArm(root, "outer", null);
    runArm(root, "coarse", expected);
    raw(root, "complete", "pair", Map.of("preClaimFingerprint", expected.before().fingerprint(),
        "postClaimFingerprint", expected.after().fingerprint()));
  }
}
