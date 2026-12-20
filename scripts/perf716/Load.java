package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.checkpoint.*;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.fixedreview.ReviewSeed;
import dev.mikoto2000.rei.implementation.HistoryProbe;
import dev.mikoto2000.rei.goal.GoalRepository;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;
import static dev.mikoto2000.rei.storage.SqliteDelegationLedger.*;

/** Explicit, isolated driver. No application configuration, credentials or remote model. */
public final class Load {
  static final Instant NOW = StoragePeer.CLOCK.instant();
  static final String HASH = "a".repeat(64);
  static final Scope OWNER = new Scope("project", "session", "local-shell");
  final Path root;
  final StorageDatabase db;
  final javax.sql.DataSource c;
  final AtomicInteger opened = new AtomicInteger();
  final AtomicLong opening = new AtomicLong();
  final PersistentCheckpointRepository repo;
  final SqliteDelegationLedger ledger;
  final GoalRepository goals;
  final AtomicInteger seq = new AtomicInteger();
  final Queue<String> samples = new ConcurrentLinkedQueue<>();
  final AtomicInteger launches = new AtomicInteger();
  final AtomicInteger checks = new AtomicInteger();
  final AtomicInteger reservations = new AtomicInteger();
  ParentBoot boot;
  String group = "first";
  int workers = 1;
  int block;

  Load(Path root) throws Exception {
    this.root = root;
    long start = System.nanoTime();
    db = new StorageDatabase(root.resolve("site"));
    var config = new org.sqlite.SQLiteConfig();
    config.setBusyTimeout(5000);
    var source = new org.sqlite.SQLiteDataSource(config);
    source.setUrl("jdbc:sqlite:" + root.resolve("memory-consolidation.db"));
    c = new org.springframework.jdbc.datasource.DelegatingDataSource(source) {
      public java.sql.Connection getConnection() throws java.sql.SQLException {
        long t = System.nanoTime();
        var result = super.getConnection();
        opened.incrementAndGet();
        opening.addAndGet(System.nanoTime() - t);
        return result;
      }
    };
    repo = new PersistentCheckpointRepository(c, new CheckpointProperties());
    ledger = new SqliteDelegationLedger(db);
    goals = new GoalRepository(c, StoragePeer.CLOCK);
    boot = open();
    sample("P01", start, "ok");
  }

  ParentBoot open() throws Exception {
    return new ParentBoot(db, repo.parentOrigin(), root.resolve("independent"));
  }

  static void check(boolean condition) {
    if (!condition) throw new AssertionError("contract mismatch");
  }

  static void reject(Runnable action) {
    try {
      action.run();
    } catch (IllegalStateException expected) {
      return;
    }
    throw new AssertionError("unexpected success");
  }

  void sample(String name, long start, String result) {
    samples.add(group + "," + workers + "," + block + "," + name + "," +
        (System.nanoTime() - start) + "," + result);
  }

  <T> T measure(String name, Supplier<T> action) {
    long start = System.nanoTime();
    T value = action.get();
    sample(name, start, "ok");
    return value;
  }

  void step(String name, Runnable work) {
    measure(name, () -> { work.run(); return true; });
  }

  static Plan plan(String id, String payer) {
    return new Plan(id, "protected-plan", HASH, "snapshot-ref", "revision",
        "registration", payer, "model", NOW.plusSeconds(120), List.of(HASH));
  }

  Lease prepare(String id, String payer, String grant) {
    var item = ledger.prepare(OWNER, plan(id, payer));
    if (grant == null) ledger.approve(OWNER, item.id(), item.digest(), "click-" + id, NOW);
    else ledger.useGrant(OWNER, item.id(), item.digest(), grant, "activation-" + id, NOW);
    return ledger.acquire(OWNER, item.id(), "worker-" + id, NOW, Duration.ofSeconds(30));
  }

  void manual(boolean stop) {
    String id = "book-" + seq.incrementAndGet();
    var lease = measure("prepare", () -> prepare(id, "meter", null));
    var op = measure("P06", () -> ledger.claim(lease, 1, HASH, NOW));
    if (stop) {
      step("P11-ledger", () -> ledger.stop(OWNER, lease.attempt()));
      reject(() -> ledger.claim(lease, 1, HASH, NOW));
    }
    boolean accepted = measure("P07", () -> ledger.observeTerminal(lease, op.id(), "proof", 31L, NOW));
    check(accepted != stop);
    if (stop) reject(() -> ledger.adoptValidated(lease, op.id(), "validation", NOW));
    else ledger.adoptValidated(lease, op.id(), "validation", NOW);
    reject(() -> ledger.claim(lease, 1, HASH, NOW));
    var seen = measure("P10", () -> ledger.inspect(OWNER, lease.attempt()).orElseThrow());
    check(seen.state() == (stop ? State.UNKNOWN : State.COMPLETE));
    check(seen.operations().size() == 1 && seen.operations().getFirst().observedTokens() == 31L);
    check((seen.operations().getFirst().validatedRef() == null) == stop);
  }

  void checkpoint(String key) {
    repo.save(PersistentCheckpoint.initial(key, "project", "session", key, root, "review"), 0, "start");
    check(repo.acquire("project", key, key));
  }

  void child(boolean dag) {
    var key = "task-" + seq.incrementAndGet();
    checkpoint(key);
    var active = new AtomicBoolean(true);
    Runnable current = () -> { check(active.get()); checks.incrementAndGet(); };
    var run = measure("P02", () -> dag
        ? boot.openDag("project", "session", key, key, key, "revision", current)
        : boot.open("project", "session", key, key, "policy", current));
    var calls = List.of(new ParentCommands.Call("a", "delegateTask",
        "{\"backendId\":\"rei-local\",\"agent\":\"inspect\",\"task\":\"same\"}"));
    if (dag) run.registerNodes(calls);
    else {
      run.beforeModel();
      run.accept("protected", calls, List.of());
    }
    long[] admission = {0};
    var once = new AtomicInteger();
    long start = System.nanoTime();
    String answer = run.invoke(0, () -> {
      var cmd = ParentActivation.current();
      cmd.local("inspect", "default", "pinned");
      cmd.requireProjection(current);
      sample("P03", start, "ok");
      step("P04", () -> {
        check(cmd.reserveLocal(() -> { reservations.incrementAndGet(); return true; }));
        cmd.startLocal(() -> { launches.incrementAndGet(); check(once.incrementAndGet() == 1); });
        cmd.usage(7);
        cmd.adopt();
      });
      admission[0] = System.nanoTime();
      return "answer";
    });
    sample("P09", admission[0], "ok");
    check(answer.equals("answer") && once.get() == 1);
    step("P12", () -> check(run.invoke(0, () -> { throw new AssertionError("duplicate"); }).equals(answer)));
    step("P11", run::stop);
    reject(() -> run.invoke(0, () -> { throw new AssertionError("stopped"); }));
    active.set(false);
  }

  void goal() {
    // A failed stop may legitimately leave this session fenced. Never recycle it in a later wave.
    var owner = new AgentRunContext("run-" + seq.incrementAndGet(),
        "session-" + group + "-" + workers + "-" + block, root, "project");
    String phase = "create";
    try {
      var item = goals.create(owner, "objective", "fixed.txt", HASH, 3, 9);
      phase = "claim";
      var claim = goals.claim("project", item.id());
      phase = "active";
      check(goals.active(claim));
      phase = "stop";
      goals.stop(claim, "BLOCKED", "synthetic");
      check(goals.get("project", item.id()).status().equals("BLOCKED"));
    } catch (RuntimeException error) {
      Throwable why = error;
      while (why.getCause() != null) why = why.getCause();
      if (why instanceof java.sql.SQLException sql && (sql.getErrorCode() & 255) == 5)
        throw new Contention("busy-" + phase, error);
      if (why instanceof java.sql.SQLException sql && phase.equals("claim")
          && (sql.getErrorCode() & 255) == 19
          && sql.getMessage().contains("UNIQUE constraint failed: agent_goals.project, agent_goals.session"))
        throw new Contention("session-limit", error);
      throw error;
    }
  }

  static final class Contention extends RuntimeException {
    Contention(String where, Throwable failure) { super(where, failure); }
  }

  void witness(boolean create) {
    String key = String.format(Locale.ROOT, "%064x", seq.incrementAndGet());
    long start = System.nanoTime();
    boot.reviewFence(() -> {
      long entered = System.nanoTime();
      sample("enter", start, "ok");
      if (create) step("P08-create", () -> boot.reviewWitness(key, 1, HASH, true));
      step("P08", () -> boot.reviewWitness(create ? key : HASH, 1, HASH, false));
      sample("inside", entered, "ok");
      return true;
    });
  }

  void route(String name) {
    switch (name) {
      case "manual" -> manual(false);
      case "local" -> child(false);
      case "goal" -> goal();
      case "dag" -> child(true);
      case "timer" -> dev.mikoto2000.rei.temporal.DueSeed.redeliver(c);
      case "dot" -> dev.mikoto2000.rei.dot.DotCheck.redeliver(root.resolve("site"));
      case "review" -> ReviewSeed.checkHistory(c, boot);
      case "impl" -> HistoryProbe.exercise(root, db, boot, c, StoragePeer.CLOCK, false);
      case "stop" -> manual(true);
      case "witness" -> witness(false);
      case "read" -> check(ledger.inspect(OWNER, "absent").isEmpty());
      case "policy" -> check(!ledger.grantActive("inactive", HASH, NOW));
      case "revoke" -> {
        var id = "expire-" + seq.incrementAndGet();
        register(id, "meter");
        var lease = prepare(id, "meter", id);
        ledger.revokeGrant(id);
        reject(() -> ledger.claim(lease, 1, HASH, NOW));
        check(ledger.inspect(OWNER, lease.attempt()).orElseThrow().operations().isEmpty());
      }
      default -> throw new IllegalArgumentException(name);
    }
  }

  void register(String id, String payer) {
    ledger.registerGrant(new StandingGrant(id, grantBinding(OWNER, plan(id, payer)),
        "human-" + id, 1, 2, NOW.plusSeconds(90)));
  }

  void wave(int count, java.util.function.IntConsumer work) throws Exception {
    try (var pool = Executors.newFixedThreadPool(workers)) {
      var start = new CountDownLatch(1);
      var ready = new CountDownLatch(workers);
      List<Future<?>> tasks = new ArrayList<>();
      for (int i = 0; i < workers; i++) {
        int lane = i;
        tasks.add(pool.submit(() -> {
          ready.countDown();
          check(start.await(15, TimeUnit.SECONDS));
          for (int n = lane; n < count; n += workers) work.accept(n);
          return null;
        }));
      }
      check(ready.await(15, TimeUnit.SECONDS));
      long t = System.nanoTime();
      start.countDown();
      for (var task : tasks) task.get(240, TimeUnit.SECONDS);
      sample("wall", t, "ok");
    }
  }

  void race(int round) throws Exception {
    String payer = "race-" + round;
    ledger.registerExposureLimit(payer, 1);
    List<Lease> candidates = new ArrayList<>();
    for (int n = 0; n < workers; n++) {
      String key = payer + "-" + n;
      if (n % 2 == 0) register(key, payer);
      candidates.add(prepare(key, payer, n % 2 == 0 ? key : null));
    }
    var won = new AtomicInteger();
    wave(workers, i -> {
      var lease = candidates.get(i);
      long t = System.nanoTime();
      try {
        ledger.claim(lease, 1, HASH, NOW);
        sample("last", t, "ok");
        won.incrementAndGet();
      } catch (IllegalStateException e) {
        if (!e.getMessage().contains("exposure exhausted")) throw e;
        sample("last", t, "reject");
      }
    });
    check(won.get() == 1);
    int count = 0;
    for (var lease : candidates) {
      var item = ledger.inspect(OWNER, lease.attempt()).orElseThrow();
      count += item.operations().size();
      ledger.stop(OWNER, lease.attempt());
    }
    check(count == 1);
  }

  void resources(String when) {
    var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    long gc = ManagementFactory.getGarbageCollectorMXBeans().stream()
        .mapToLong(b -> Math.max(0, b.getCollectionTime())).sum();
    System.out.println("RESOURCE " + group + "," + workers + "," + block + "," + when + ","
        + os.getProcessCpuTime() + "," + ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()
        + "," + gc + "," + ManagementFactory.getThreadMXBean().getThreadCount() + ","
        + (os instanceof com.sun.management.UnixOperatingSystemMXBean unix ? unix.getOpenFileDescriptorCount() : -1)
        + "," + opened + "," + opening);
  }

  void mixed(String id, int lanes, int rounds, String routes) throws Exception {
    group = id;
    workers = lanes;
    var list = routes.split(" ");
    for (block = 0; block < rounds; block++) {
      resources("before");
      wave(32, n -> {
        String name = list[n % list.length];
        long t = System.nanoTime();
        try {
          route(name);
          sample("route-" + name, t, "ok");
        } catch (Contention error) {
          sample("route-" + name, t, error.getMessage());
        }
      });
      resources("after");
    }
  }

  void bench(int n, boolean smoke) throws Exception {
    ledger.registerExposureLimit("meter", Math.max(32, n / 10 + 32));
    register("live", "meter");
    boot.reviewFence(() -> {boot.reviewWitness(HASH, 1, HASH, true); return true;});
    for (int i = 0; i < (smoke ? 2 : 12); i++) {
      group = i == 0 ? "first" : i == 1 ? "warm" : "basic";
      block = i;
      step("P05", () -> check(ledger.grantActive("live", grantBinding(OWNER, plan("live", "meter")), NOW)));
      child(false);
      manual(i % 2 == 0);
      witness(true);
      step("list", () -> goals.list("project"));
    }
    group = "control";
    for (block = 0; block < 2; block++) {
      boot.close();
      long t = System.nanoTime();
      boot = open();
      sample("P13-common", t, "ok");
    }
    group = "warm";
    if (n == 1000 || smoke || n >= 10000) {
      for (String r : "manual local goal dag timer dot review impl stop revoke read policy witness".split(" ")) {
        step("route-" + r, () -> route(r));
      }
      if (n == 1000 || smoke) {
        for (int lanes : new int[]{2,4,8,16}) {
          group = "M06";
          workers = lanes;
          block = lanes;
          race(lanes);
        }
        if (!smoke) {
          for (String r : "manual local goal dag timer dot review impl".split(" ")) {
            mixed("solo-" + r, 1, 1, r);
          }
          mixed("M01", 4, 2, "manual goal dag local");
          mixed("M02", 2, 2, "timer dot");
          for (int w : new int[]{1,2,4,8,16})
            mixed("M03", w, 2, "manual goal dag local timer dot read witness");
          mixed("M04", 8, 2, "manual goal dag local timer dot review impl");
          mixed("M07", 4, 2, "stop revoke read local");
          mixed("M08", 4, 2, "manual witness local read");
        }
      } else {
        mixed("M09", 4, 2, "manual read witness stop");
        mixed("M10", 4, n == 100000 ? 6 : 2, "manual goal dag local timer dot review impl");
      }
    }
    boot.close();
    group = "reopen";
    workers = 1;
    long start = System.nanoTime();
    boot = open();
    sample("P13", start, "ok");
    check(launches.get() == reservations.get() && launches.get() > 0 && checks.get() > 0);
    resources("end");
    System.out.println("COUNTS " + launches + "," + reservations + "," + checks);
  }

  public static void main(String[] args) throws Exception {
    var root = StoragePeer.installation(args[0]);
    System.out.println("VM " + Runtime.getRuntime().maxMemory() + "," + Runtime.getRuntime().availableProcessors()
        + "," + System.getProperty("java.version") + "," + org.sqlite.SQLiteJDBCLoader.getVersion());
    try (var lock = new StorageMigrationCoordinator(root.resolve("site"))) {
      check(lock.prepare().schemaVersion() == 43);
      if (args[1].equals("restore")) {
        long start = System.nanoTime();
        RestoredChecks.replay(root, "due");
        RestoredChecks.replay(root, "git");
        System.out.println("REPLAY " + (System.nanoTime() - start));
      } else {
        var driver = new Load(root);
        try {
          var settings = args[1].split("-");
          driver.bench(Integer.parseInt(settings[0]), settings.length > 1);
        } finally {
          driver.boot.close();
        }
        driver.resources("closed");
        for (var sample : driver.samples) System.out.println("SAMPLE " + sample);
      }
    }
    System.out.println("DONE");
  }
}
