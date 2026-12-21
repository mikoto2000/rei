package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.ManagedClaim735.*;
import static dev.mikoto2000.rei.storage.GrantBook.count;

import dev.mikoto2000.rei.storage.SqliteDelegationLedger.Lease;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger.State;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Managed-claim history profile. Used only by the isolated #735 runner. */
final class HistoryClaim733 {
  private static final int WARMUPS = 2;
  private static final int SAMPLES = 8;
  private static final int ROUNDS = WARMUPS + SAMPLES;
  private static final List<Cell> CELLS = List.of(
      new Cell("thin", 0, 0, 192), new Cell("terminal", 24, 0, 192),
      new Cell("possible", 24, 8, 192), new Cell("long-witness", 24, 8, 272));

  private record Cell(String name, int operations, int possible, int history) {}
  private record Input(long attempts, long operations, long possible, long history, long debits,
      long witnesses) {}

  private HistoryClaim733() {}

  private static final class Arm implements AutoCloseable {
    private final Cell cell;
    private final StorageMigrationCoordinator gate;
    private final StorageDatabase.WalLease wal;
    private final Authority fixture;
    private final List<Lease> leases = new ArrayList<>();

    private Arm(Path root, Cell cell) throws Exception {
      this.cell = cell;
      var directory = Files.createDirectory(root.resolve(cell.name()));
      var storage = Files.createDirectory(directory.resolve("storage"));
      var independent = Files.createDirectory(directory.resolve("independent"));
      gate = new StorageMigrationCoordinator(storage);
      try {
        gate.prepare();
        var db = new StorageDatabase(storage);
        require(db.usePlanCredentialDirectory(independent), "independent witness path rejected");
        wal = db.keepWalOpen();
        try {
          fixture = authority(db);
        } catch (RuntimeException | Error failure) {
          wal.close();
          throw failure;
        }
      } catch (Exception | Error failure) {
        gate.close();
        throw failure;
      }
    }

    private Input input() throws Exception {
      var db = fixture.db();
      long witnesses;
      try (var entries = Files.list(db.planWitnessDirectory().resolve(PAYER))) {
        witnesses = entries.filter(path -> path.getFileName().toString().matches("grant-[0-9]+")).count();
      }
      return db.read(c -> new Input(
          count(c, "SELECT count(*) FROM delegation_attempts WHERE exposure_scope=?", PAYER),
          count(c, """
              SELECT count(*) FROM delegation_attempts a JOIN delegation_operations o ON a.id=o.attempt_id
              WHERE a.exposure_scope=?
              """, PAYER),
          count(c, """
              SELECT count(*) FROM delegation_attempts a JOIN delegation_operations o ON a.id=o.attempt_id
              WHERE a.exposure_scope=? AND o.state='POSSIBLE'
              """, PAYER),
          count(c, "SELECT count(*) FROM delegation_grant_history WHERE scope=?", PAYER),
          count(c, "SELECT count(*) FROM delegation_grant_debits WHERE lineage=?",
              fixture.selection().lineage()), witnesses));
    }

    private Input expected(int completed) {
      return new Input(cell.operations() + ROUNDS, cell.operations() + completed, cell.possible(),
          cell.history() + 3L * completed, completed, cell.history() + 3L * completed);
    }

    private void verify(Path root, String phase, int completed) throws Exception {
      fixture.db().transaction(c -> { GrantBook.verify(fixture.db(), c, PAYER); return null; });
      var state = input();
      require(state.equals(expected(completed)), "history fixture state differs");
      raw(root, phase, cell.name(), state);
    }

    private void seed(Path root) throws Exception {
      for (int i = 0; i < ROUNDS; i++) leases.add(reserve(fixture, "measure-" + i, true));
      var prior = new ArrayList<Lease>();
      for (int i = 0; i < cell.operations(); i++) prior.add(reserve(fixture, "history-" + i, false));
      var ledger = fixture.ledger();
      for (int i = 0; i < prior.size(); i++) {
        var lease = prior.get(i);
        var op = ledger.claim(lease, 1, PAYLOAD, NOW);
        if (i < cell.possible()) {
          ledger.stop(OWNER, lease.attempt());
          require(ledger.inspect(OWNER, lease.attempt()).orElseThrow().state() == State.UNKNOWN,
              "unconfirmed historical claim must be fenced");
        } else {
          finish(ledger, lease, op);
        }
      }
      long serial = input().history();
      require(serial <= cell.history(), "fixture already exceeds the chosen history length");
      for (; serial < cell.history(); serial++) {
        fixture.book().changeLimit(fixture.draft(), serial, CEILING, CEILING, "fixture-manager",
            "same synthetic ceiling", NOW);
      }
      verify(root, "history-before", 0);
    }

    private void measure(Path root, long origin, int round, int order, List<Object> entries, List<Object> calls)
        throws Exception {
      var before = input();
      require(before.equals(expected(round)), "sample input differs");
      var ledger = fixture.ledger();
      var lease = leases.get(round);
      var timing = ClaimTiming.beginHistory();
      long start;
      long returned;
      SqliteDelegationLedger.Operation op;
      try (timing) {
        start = System.nanoTime();
        op = ledger.claim(lease, 1, PAYLOAD, NOW);
        returned = System.nanoTime();
      }
      boolean complete = timing.missing() == 0 && timing.dropped() == 0;
      var issued = input();
      long debit = fixture.db().read(c -> count(c,
          "SELECT count(*) FROM delegation_grant_debits WHERE attempt_id=? AND lineage=?",
          lease.attempt(), fixture.selection().lineage()));
      require(debit == 1 && issued.equals(new Input(before.attempts(), before.operations() + 1,
          before.possible() + 1, before.history() + 1, before.debits() + 1, before.witnesses() + 1)),
          "claim accounting differs");
      finish(ledger, lease, op);
      var after = input();
      require(after.equals(expected(round + 1)), "terminal accounting differs");
      var actions = fixture.db().read(c -> GrantBook.rows(c, """
          SELECT action FROM delegation_grant_history WHERE scope=? AND serial>? ORDER BY serial
          """, PAYER, before.history()).stream().map(row -> row.get("action")).toList());
      require(actions.equals(List.of("claim", "terminal", "adopt")), "unexpected journal additions");
      String id = cell.name() + "-" + round;
      raw(root, "history-sample", cell.name(), Map.ofEntries(
          Map.entry("id", id), Map.entry("round", round), Map.entry("order", order),
          Map.entry("warmup", round < WARMUPS), Map.entry("before", before),
          Map.entry("issued", issued), Map.entry("after", after), Map.entry("debit", debit),
          Map.entry("observedTokens", 0), Map.entry("journalAdditions", actions),
          Map.entry("elapsedNs", returned - start), Map.entry("operation", op.id()),
          Map.entry("timingMissing", timing.missing()), Map.entry("timingDropped", timing.dropped())));
      require(complete, "history timing incomplete");
      entries.add(Map.of("id", id, "route", "managed-claim", "operation", "claim"));
      var call = new java.util.LinkedHashMap<String, Object>();
      call.put("id", id);
      call.put("submit_ns", start - origin);
      call.put("begin_ns", start - origin);
      call.put("end_ns", returned - origin);
      call.put("outcome", "ok");
      call.put("outer_checked", true);
      call.put("business_completed", 1);
      call.put("issued", List.of(Map.of("id", op.id(), "at_ns", returned - origin)));
      call.put("stop", null);
      call.put("trace", "complete");
      call.put("spans", timing.spans(origin));
      calls.add(call);
    }

    @Override
    public void close() throws Exception {
      try (gate; wal) {}
    }
  }

  static void run(Path root) throws Exception {
    raw(root, "environment", "history", Map.of("os", System.getProperty("os.name"),
        "arch", System.getProperty("os.arch"), "java", System.getProperty("java.version"),
        "jdbc", org.sqlite.SQLiteJDBCLoader.getVersion(), "preset", "history733"));
    var arms = new ArrayList<Arm>();
    var entries = new ArrayList<Object>();
    var calls = new ArrayList<Object>();
    long origin = System.nanoTime();
    try {
      for (var cell : CELLS) {
        var arm = new Arm(root, cell);
        arms.add(arm);
        arm.seed(root);
      }
      for (int round = 0; round < ROUNDS; round++) {
        for (int order = 0; order < arms.size(); order++)
          arms.get((round + order) % arms.size()).measure(root, origin, round, order, entries, calls);
      }
      for (var arm : arms) arm.verify(root, "history-after", ROUNDS);
      var wave = Map.of("mode", "detailed", "wall_ns", List.of(0, System.nanoTime() - origin),
          "lanes", Map.of("writer", entries), "calls", calls);
      Files.writeString(root.resolve("history-wave.json"), StorageDatabase.JSON.writeValueAsString(wave),
          StandardOpenOption.CREATE_NEW);
    } finally {
      for (var arm : arms.reversed()) arm.close();
    }
    raw(root, "complete", "history", Map.of("calls", calls.size()));
  }
}
