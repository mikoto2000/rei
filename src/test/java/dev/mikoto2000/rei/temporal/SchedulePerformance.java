package dev.mikoto2000.rei.temporal;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.ChatExecutionResult;
import dev.mikoto2000.rei.storage.SchedulerHistorySeed;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.toolcontract.ParentCommands;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.assertj.core.api.Assertions;
import picocli.CommandLine;

/** Opt-in synthetic runner shared by the Scheduler Local and Plan integration fixtures. */
public final class SchedulePerformance {
  private record Span(String sample, String stage, long start, long end, String outcome) {}

  private final Path output;
  private final String route;
  private final String scenario;
  private final int length;
  private final int total;
  private final int width;
  private final long fakeDelayMs;
  private final String history;
  private final int historyRows;
  private final ConcurrentLinkedQueue<Span> spans = new ConcurrentLinkedQueue<>();
  private final List<String> results = new ArrayList<>();
  private final List<String> inventories = new ArrayList<>();
  private volatile String sample;
  private Future<?> work;
  private int writtenResults;
  private int writtenInventories;
  private boolean eventHeaderWritten;
  private int claims;
  private long claimReturnedAt;
  private final java.util.concurrent.atomic.AtomicInteger probeCount =
      new java.util.concurrent.atomic.AtomicInteger();
  private final java.util.concurrent.atomic.AtomicInteger bufferedProbes =
      new java.util.concurrent.atomic.AtomicInteger();
  private final java.util.concurrent.atomic.AtomicInteger droppedProbes =
      new java.util.concurrent.atomic.AtomicInteger();
  private PersistentAgentScheduler.Entry latestClaim;
  private Runnable ordinaryStimulus;
  private String currentRun;

  public SchedulePerformance(String route) throws Exception {
    output = Path.of(System.getProperty("rei.perf701.output")).toAbsolutePath().normalize();
    if (!Files.isDirectory(output) || Files.isSymbolicLink(output))
      throw new IllegalArgumentException("Use a fresh output directory from the perf701 runner");
    this.route = route;
    scenario = System.getProperty("rei.perf701.case", "repeat");
    length = Integer.getInteger("rei.perf701.length", 1);
    total = Integer.getInteger("rei.perf701.total", 1);
    width = Integer.getInteger("rei.perf701.width", 1);
    fakeDelayMs = Long.getLong("rei.perf701.delay", 0L);
    history = System.getProperty("rei.perf701.history", "none");
    historyRows = Integer.getInteger("rei.perf701.historyRows", 0);
    if (!Set.of("none", "grant", "operations-target", "operations-other").contains(history)
        || historyRows < 0
        || historyRows > (history.equals("grant") ? 50_000 : 10_000)
        || history.equals("none") != (historyRows == 0)
        || (!history.equals("none") && !route.equals("http")))
      throw new IllegalArgumentException("Unsupported history fixture");
    boolean contention = scenario.startsWith("claim-");
    if (!Set.of(
                "repeat",
                "checkpoints",
                "size",
                "wave-same",
                "wave-separate",
                "empty",
                "cron",
                "busy",
                "fixed-delay",
                "claim-same",
                "claim-separate")
            .contains(scenario)
        || !Set.of(1, 10, 50, 100).contains(length)
        || !Set.of(1, 2, 10, 50, 100).contains(total)
        || !(contention ? Set.of(1, 2, 8, 10) : Set.of(1, 2, 10, 50, 100)).contains(width)
        || width > total
        || fakeDelayMs < 0
        || fakeDelayMs > 1000) throw new IllegalArgumentException("Unsupported synthetic case");
    results.add("sample,role,generation,configured,virtual_due_ms,tick_late_ns,outcome,timer,run");
    inventories.add("point,kind,files,logical_bytes,unique_logical_bytes,rows");
  }

  public Path fixtureRoot() throws Exception {
    return Files.createDirectory(output.resolve("fixture"));
  }

  public int requiredPlanSlots() {
    int series = scenario.equals("checkpoints") ? 100 : length;
    return Math.max(width, series) + 2;
  }

  @FunctionalInterface
  public interface GrantHistory {
    void add(int rows) throws Exception;
  }

  public void seedHistory(
      StorageDatabase db,
      String payer,
      String registration,
      java.time.Clock clock,
      GrantHistory grantHistory)
      throws Exception {
    if (history.equals("none")) return;
    var before = SchedulerHistorySeed.counts(db, payer);
    var beforeOther = SchedulerHistorySeed.otherCounts(db);
    if (history.equals("grant")) {
      grantHistory.add(historyRows);
      SchedulerHistorySeed.verify(db, payer);
    } else {
      SchedulerHistorySeed.operations(
          db,
          payer,
          registration,
          history.equals("operations-target"),
          historyRows,
          clock,
          output.resolve("operation-seed-progress.csv"));
    }
    var target = SchedulerHistorySeed.counts(db, payer).minus(before);
    var other = SchedulerHistorySeed.otherCounts(db).minus(beforeOther);
    switch (history) {
      case "grant" ->
          Assertions.assertThat(target)
              .isEqualTo(new SchedulerHistorySeed.Counts(historyRows, 0, 0, 0, 0));
      case "operations-target" -> {
        Assertions.assertThat(target.operations()).isEqualTo(historyRows);
        Assertions.assertThat(target.events()).isEqualTo(5L * historyRows);
        Assertions.assertThat(target.debits()).isZero();
      }
      case "operations-other" ->
          Assertions.assertThat(other)
              .isEqualTo(
                  new SchedulerHistorySeed.Counts(0, historyRows, historyRows, 0, historyRows));
      default -> throw new IllegalStateException("Unrecognized history fixture");
    }
    Files.write(
        output.resolve("history-seed.csv"),
        List.of(
            "scope,added_grant_events,added_operations,added_terminal,added_debits,added_attempts",
            seedRow("target", target),
            seedRow("other", other)));
  }

  private static String seedRow(String scope, SchedulerHistorySeed.Counts counts) {
    return scope
        + ","
        + counts.events()
        + ","
        + counts.operations()
        + ","
        + counts.terminal()
        + ","
        + counts.debits()
        + ","
        + counts.attempts();
  }

  boolean recording() {
    return sample != null;
  }

  void probe(String stage, long start, long end, String outcome) {
    var selected = sample;
    if (selected == null) return;
    probeCount.incrementAndGet();
    if (bufferedProbes.incrementAndGet() <= 1_000_000)
      spans.add(new Span(selected, stage, start, end, outcome));
    else droppedProbes.incrementAndGet();
  }

  public void ordinaryStimulus(Runnable stimulus) {
    ordinaryStimulus = stimulus;
  }

  private long timestamp() {
    return System.nanoTime();
  }

  <T> T time(String stage, Supplier<T> action) {
    String selected = sample;
    if (selected == null) return action.get();
    long start = timestamp();
    String outcome = "returned";
    try {
      return action.get();
    } catch (RuntimeException | Error error) {
      outcome = "threw";
      throw error;
    } finally {
      spans.add(new Span(selected, stage, start, timestamp(), outcome));
    }
  }

  void time(String stage, Runnable action) {
    time(
        stage,
        () -> {
          action.run();
          return null;
        });
  }

  public void artificialWait(String stage) {
    time(
        stage,
        () -> {
          try {
            Thread.sleep(fakeDelayMs);
          } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
          }
        });
  }

  public void httpResponseStart() {
    time("loopback.received", () -> {});
    artificialWait("external.artificial_wait");
  }

  public void httpResponseEnd() {
    time("loopback.body_written", () -> {});
  }

  void claimReturned(PersistentAgentScheduler.Entry entry) {
    claims++;
    latestClaim = entry;
    claimReturnedAt = timestamp();
    currentRun = entry.runId();
  }

  private final java.util.concurrent.CountDownLatch dispatchGate =
      new java.util.concurrent.CountDownLatch(1);

  private void submit(ExecutorService worker, Runnable command) {
    long submitted = timestamp();
    String selected = sample;
    work =
        worker.submit(
            () -> {
              spans.add(new Span(selected, "executor.queue", submitted, timestamp(), "returned"));
              if (scenario.equals("busy")) {
                time(
                    "test.worker_gate",
                    () -> {
                      try {
                        if (!dispatchGate.await(10, TimeUnit.SECONDS))
                          throw new IllegalStateException("Busy tick was not requested");
                      } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(failure);
                      }
                    });
              }
              time("worker", command);
            });
  }

  private void tick(ScheduleFixture f) throws Exception {
    work = null;
    time("dispatcher.tick", f.dispatcher::tick);
    if (work != null) work.get(90, TimeUnit.SECONDS);
  }

  private void busyTick(ScheduleFixture f) throws Exception {
    work = null;
    time("dispatcher.tick", f.dispatcher::tick);
    var first = work;
    if (first == null) throw new IllegalStateException("Expected an in-flight managed worker");
    int before = claims;
    try {
      time("dispatcher.busy_skip", f.dispatcher::tick);
      Assertions.assertThat(claims).isEqualTo(before);
      Assertions.assertThat(work).isSameAs(first);
    } finally {
      dispatchGate.countDown();
    }
    first.get(90, TimeUnit.SECONDS);
  }

  private long fixedDelay(ScheduleFixture f) throws Exception {
    long delayMs = 5000;
    long expected = timestamp() + TimeUnit.MILLISECONDS.toNanos(delayMs);
    try (var scheduler = Executors.newSingleThreadScheduledExecutor()) {
      scheduler
          .schedule(
              () -> {
                probe(
                    "dispatcher.fixed_delay_lateness",
                    expected,
                    Math.max(expected, timestamp()),
                    "returned");
                tick(f);
                return null;
              },
              delayMs,
              TimeUnit.MILLISECONDS)
          .get(110, TimeUnit.SECONDS);
    }
    return expected;
  }

  private void contend(ScheduleFixture f, List<String> ids) throws Exception {
    var first = f.timers.get(f.owner.projectId(), ids.getFirst());
    f.now = first.task().executeAt();

    var barrier = new java.util.concurrent.CyclicBarrier(width);
    var claims = new ArrayList<Future<java.util.Optional<PersistentAgentScheduler.Entry>>>();
    var contenders = new ArrayList<PersistentAgentScheduler>();
    var clock = java.time.Clock.fixed(f.now, java.time.ZoneOffset.UTC);
    for (int i = 0; i < width; i++) contenders.add(new PersistentAgentScheduler(f.source, clock));
    sample = "claim-wave";
    long waveStart = timestamp();
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var independent : contenders) {
        claims.add(
            workers.submit(
                () -> {
                  barrier.await(30, TimeUnit.SECONDS);
                  return time("contended.claim", independent::claimDue);
                }));
      }
      var accepted = new ArrayList<PersistentAgentScheduler.Entry>();
      for (var claim : claims) claim.get(90, TimeUnit.SECONDS).ifPresent(accepted::add);
      int expected = scenario.equals("claim-same") ? 1 : width;
      Assertions.assertThat(accepted).hasSize(expected);
      Assertions.assertThat(accepted.stream().map(PersistentAgentScheduler.Entry::runId))
          .doesNotHaveDuplicates();
      Assertions.assertThat(accepted.stream().map(entry -> entry.task().conversationId()))
          .doesNotHaveDuplicates();
      int index = 0;
      for (var entry : accepted) {
        f.timers.finish(entry, "COMPLETED", "synthetic");
        results.add(
            sample
                + ",claim,"
                + (++index)
                + ",1,"
                + f.now.toEpochMilli()
                + ","
                + (timestamp() - waveStart)
                + ",COMPLETED,"
                + entry.task().id()
                + ","
                + entry.runId());
      }
    }
  }

  private String register(
      ScheduleFixture f, AgentRunContext owner, ParentCommands.Review review, int count) {
    f.viewer = owner;
    var id =
        time(
            "register",
            () ->
                f.service.register(
                    review,
                    "policy1",
                    f.now.plus(Duration.ofDays(1)),
                    action ->
                        scenario.equals("cron")
                            ? f.timers.scheduleCron(
                                "0 * * * * *", "Asia/Tokyo", 2, action, owner.conversationId())
                            : f.timers.scheduleInterval(
                                Duration.ofMinutes(1), count, action, owner.conversationId())));
    time("activate", () -> f.service.activate(id));
    return id;
  }

  private String ordinary(ScheduleFixture f, AgentRunContext owner, Duration due, int count) {
    String id =
        time(
            "register",
            () ->
                PersistentAgentScheduler.inRun(
                    owner,
                    () ->
                        count == 0
                            ? f.timers.scheduleAfter(due, "synthetic", owner.conversationId()).id()
                            : f.timers
                                .scheduleInterval(due, count, "synthetic", owner.conversationId())
                                .id()));
    time("activate", () -> f.timers.activate(owner.projectId(), id));
    return id;
  }

  public void run(
      Path root,
      StorageDatabase db,
      AgentRunContext owner,
      java.util.function.BiFunction<
              AgentRunContext, dev.mikoto2000.rei.storage.ParentBoot, ParentCommands.Review>
          review,
      IntSupplier fakeCalls)
      throws Exception {
    try {
      measure(root, db, owner, review, fakeCalls);
    } finally {
      sample = null;
      writeEvidence();
    }
    Assertions.assertThat(droppedProbes.get()).isZero();
  }

  private void measure(
      Path root,
      StorageDatabase db,
      AgentRunContext owner,
      java.util.function.BiFunction<
              AgentRunContext, dev.mikoto2000.rei.storage.ParentBoot, ParentCommands.Review>
          review,
      IntSupplier fakeCalls)
      throws Exception {
    boolean isOrdinary = route.startsWith("ordinary");
    boolean wave = scenario.startsWith("wave-");
    boolean managed = !isOrdinary;
    int generations =
        switch (scenario) {
          case "repeat" -> length;
          case "checkpoints" -> 100;
          case "cron", "fixed-delay" -> 2;
          default -> 1;
        };
    int configured = Math.max(2, generations);
    Set<AgentRunContext> owners = new HashSet<>();
    owners.add(owner);
    var sentinelOwner = other(owner, "sentinel");
    try (var worker = Executors.newSingleThreadExecutor();
        var f =
            new ScheduleFixture(
                root, db, owner, this, owners, command -> submit(worker, command))) {
      var managedIds = new ArrayList<String>();
      final int initialCalls = fakeCalls.getAsInt();
      int initialOperations = f.count("SELECT COUNT(*) FROM delegation_operations");
      int initialDebits = f.count("SELECT COUNT(*) FROM delegation_grant_debits");
      metadata(f);
      if (Boolean.getBoolean("rei.perf701.detail")) SchedulePerformanceProbe.install(this);
      inventory(f, root, "initial");
      String sentinel = null;
      boolean contention = scenario.startsWith("claim-");
      int due = scenario.equals("empty") ? 0 : wave || contention ? width : 1;
      if (contention && managed)
        throw new IllegalArgumentException("Use ordinary claim contenders");
      for (int i = 0; i < total; i++) {
        boolean rival = i > 0 && scenario.endsWith("-separate");
        var selected = rival ? other(owner, "rival-" + i) : owner;
        owners.add(selected);
        // Register later, using the regular minimum interval, to create an undelivered backlog.
        Instant start = f.now;
        if (i >= due) f.now = start.plusSeconds(3600);
        sample = "registration-" + (i + 1);
        String id;
        if (managed) {
          id = register(f, selected, review.apply(selected, f.boot), wave ? 2 : configured);
        } else {
          id = ordinary(f, selected, Duration.ofMinutes(1), wave || contention ? 0 : configured);
        }
        if (i < due) managedIds.add(id);
        f.now = start;
      }
      f.viewer = owner;
      if (wave) {
        sample = "sentinel-registration";
        sentinel = ordinary(f, sentinelOwner, Duration.ofMillis(60_001), 0);
      }
      sample = null;
      inventory(f, root, "registered");
      if (due == 0) {
        sample = "empty";
        tick(f);
        Assertions.assertThat(claims).isZero();
        results.add("empty,empty,0,0,0,0,EMPTY,,");
      } else if (contention) {
        contend(f, managedIds);
      } else if (wave) {
        Instant firstDue = entry(f, managedIds.getFirst()).task().executeAt();
        f.now = firstDue.plusMillis(1);
        sample = "wave";
        timeWave(f, sentinel, managedIds);
      } else {
        repeat(f, root, managedIds.getFirst(), generations, configured, managed);
      }
      sample = null;

      int intended = managed ? wave ? width : due == 0 ? 0 : generations : 0;
      int external = route.equals("http") ? intended : 0;
      Assertions.assertThat(f.count(ScheduleFixture.ROOTS)).isEqualTo(intended);
      Assertions.assertThat(f.count(ScheduleFixture.CHILDREN + " AND adopted=1 AND version=1"))
          .isEqualTo(intended);
      Assertions.assertThat(
              f.count("SELECT COUNT(*) FROM delegation_operations") - initialOperations)
          .isEqualTo(external);
      Assertions.assertThat(f.count("SELECT COUNT(*) FROM delegation_grant_debits") - initialDebits)
          .isEqualTo(external);
      if (managed) Assertions.assertThat(fakeCalls.getAsInt() - initialCalls).isEqualTo(intended);
      if (managed) {
        Assertions.assertThat(
                f.c
                    .sql("SELECT COUNT(*) FROM agent_schedule_firings WHERE state='COMPLETED'")
                    .query(Integer.class)
                    .single())
            .isEqualTo(intended);
        try (var files = Files.list(f.proof)) {
          Assertions.assertThat(files.filter(p -> p.toString().endsWith(".schedule")).count())
              .isEqualTo(intended);
        }
      }
      inventory(f, root, "released");
    }
    fileInventory(root, "parent_boot_closed");
  }

  private void writeEvidence() throws Exception {
    var create = java.nio.file.StandardOpenOption.CREATE;
    var append = java.nio.file.StandardOpenOption.APPEND;
    Files.write(
        output.resolve("samples.csv"),
        results.subList(writtenResults, results.size()),
        create,
        append);
    writtenResults = results.size();
    Files.write(
        output.resolve("inventory.csv"),
        inventories.subList(writtenInventories, inventories.size()),
        create,
        append);
    writtenInventories = inventories.size();
    try (var writer = Files.newBufferedWriter(output.resolve("events.csv"), create, append)) {
      if (!eventHeaderWritten) {
        writer.write("sample,stage,start_ns,end_ns,outcome");
        writer.newLine();
        eventHeaderWritten = true;
      }
      for (Span span; (span = spans.poll()) != null; ) {
        writer.write(
            span.sample()
                + ","
                + span.stage()
                + ","
                + span.start()
                + ","
                + span.end()
                + ","
                + span.outcome());
        writer.newLine();
      }
    }
    bufferedProbes.set(0);
    Files.write(
        output.resolve("probe-counts.txt"),
        List.of("events=" + probeCount.get(), "dropped=" + droppedProbes.get()));
  }

  private static AgentRunContext other(AgentRunContext owner, String session) {
    return new AgentRunContext(
        "creator-" + session, session, owner.projectRoot(), owner.projectId());
  }

  private static PersistentAgentScheduler.Entry entry(ScheduleFixture f, String id) {
    String project = f.owner.projectId();
    return ScheduleReceipts.managed(id)
        ? f.timers.receipts.entry(project, id)
        : f.timers.get(project, id);
  }

  private void repeat(
      ScheduleFixture f, Path root, String id, int count, int configured, boolean managed)
      throws Exception {
    for (int i = 1; i <= count; i++) {
      var due = entry(f, id).task().executeAt();
      f.now = due;
      sample = "firing-" + i;
      int previousClaims = claims;
      long expected = timestamp();
      if (scenario.equals("fixed-delay") && i > 1) {
        expected = fixedDelay(f);
      } else if (scenario.equals("busy")) {
        busyTick(f);
      } else {
        tick(f);
      }
      Assertions.assertThat(claims).isEqualTo(previousClaims + 1);
      var entry = entry(f, id);
      Assertions.assertThat(latestClaim.task().id()).isEqualTo(id);
      boolean finalGeneration = i == configured;
      Assertions.assertThat(entry.status())
          .isEqualTo(finalGeneration ? "COMPLETED" : managed ? "ARMED" : "SCHEDULED");
      results.add(
          sample
              + ",subject,"
              + i
              + ","
              + configured
              + ","
              + due.toEpochMilli()
              + ","
              + Math.max(0, claimReturnedAt - expected)
              + ",COMPLETED,"
              + id
              + ","
              + currentRun);
      sample = null;
      if (Set.of(1, 10, 50, 100).contains(i) || i == count) inventory(f, root, "generation-" + i);
      writeEvidence();
    }
    var projects = org.mockito.Mockito.mock(dev.mikoto2000.rei.core.project.ProjectService.class);
    org.mockito.Mockito.when(projects.currentContext())
        .thenReturn(
            new dev.mikoto2000.rei.core.project.ProjectContext(
                f.owner.projectId(), "test", f.owner.projectRoot()));
    org.mockito.Mockito.when(projects.currentSessionId()).thenReturn(f.owner.conversationId());
    var text = new StringWriter();
    var shell =
        new CommandLine(new TimerCommand(f.timers, projects, f.dispatcher))
            .setOut(new PrintWriter(text, true));
    sample = "inspection";
    time("shell.history", () -> Assertions.assertThat(shell.execute("history", id)).isZero());
    time("shell.show", () -> Assertions.assertThat(shell.execute("show", id)).isZero());
    if (managed) {
      time(
          "shell.reconcile",
          () ->
              Assertions.assertThat(shell.execute("reconcile", id, "--run-id", currentRun))
                  .isZero());
      Assertions.assertThat(text.toString()).contains("MATCHED").doesNotContain("UNVERIFIED");
    }
  }

  private void timeWave(ScheduleFixture f, String sentinel, List<String> ids) throws Exception {
    long waveStart = timestamp();
    var remaining = new HashSet<>(ids);
    var sessions = new HashSet<String>();
    for (int i = 0; i <= ids.size(); i++) {
      int previous = claims;
      sample = "wave-" + (i + 1);
      tick(f);
      Assertions.assertThat(claims).isEqualTo(previous + 1);
      boolean last = i == ids.size();
      String id = latestClaim.task().id();
      if (last) {
        Assertions.assertThat(id).isEqualTo(sentinel);
        Assertions.assertThat(sessions).doesNotContain(latestClaim.task().conversationId());
        Assertions.assertThat(sessions).hasSize(scenario.equals("wave-same") ? 1 : ids.size());
        Assertions.assertThat(f.timers.get(f.owner.projectId(), sentinel).status())
            .isEqualTo("COMPLETED");
      } else {
        Assertions.assertThat(remaining.remove(id)).isTrue();
        sessions.add(latestClaim.task().conversationId());
      }
      Assertions.assertThat(
              f.c
                  .sql(
                      "SELECT count(*) FROM agent_schedule_history WHERE id=? AND"
                          + " status='COMPLETED'")
                  .param(id)
                  .query(Integer.class)
                  .single())
          .isOne();
      if (ScheduleReceipts.managed(id)) {
        Assertions.assertThat(
                f.c
                    .sql(
                        "SELECT count(*) FROM agent_schedule_firings WHERE run=? AND"
                            + " state='COMPLETED'")
                    .param(currentRun)
                    .query(Integer.class)
                    .single())
            .isOne();
      }
      long due = latestClaim.task().executeAt().toEpochMilli();
      long lateness =
          claimReturnedAt - waveStart + Duration.ofMillis(f.now.toEpochMilli() - due).toNanos();
      results.add(
          sample
              + ","
              + (last ? "sentinel" : "subject")
              + ",1,"
              + (last ? 1 : 2)
              + ","
              + due
              + ","
              + lateness
              + ",COMPLETED,"
              + id
              + ","
              + currentRun);
      long wallCheckpoint = timestamp();
      sample = null;
      writeEvidence();
      long persisted = timestamp();
      spans.add(new Span("wave", "wave.evidence_persist", wallCheckpoint, persisted, "returned"));
    }
    sample = "wave";
    spans.add(new Span(sample, "wave.drain", waveStart, timestamp(), "returned"));
  }

  void ordinaryFake(
      PersistentAgentScheduler.Entry entry,
      java.util.function.Consumer<ChatExecutionResult> completed) {
    if (ordinaryStimulus == null) artificialWait("external.artificial_wait");
    else time("external.loopback_roundtrip", ordinaryStimulus);
    completed.accept(ChatExecutionResult.success("done", false));
  }

  private void metadata(ScheduleFixture f) throws Exception {
    var lines = new ArrayList<String>();
    lines.add("route=" + route);
    lines.add("scenario=" + scenario);
    lines.add("length=" + length);
    lines.add("total=" + total);
    lines.add("width=" + width);
    lines.add("fake_delay_ms=" + fakeDelayMs);
    lines.add("history=" + history);
    lines.add("history_rows=" + historyRows);
    lines.add("detail=" + Boolean.getBoolean("rei.perf701.detail"));
    lines.add("sqlite_jdbc=" + org.sqlite.SQLiteJDBCLoader.getVersion());
    try (var c = f.source.getConnection()) {
      pragmas("C", c, lines);
    }
    f.db.read(
        c -> {
          pragmas("S", c, lines);
          return null;
        });
    Files.write(output.resolve("fixture.properties"), lines);
  }

  private static void pragmas(String store, Connection c, List<String> lines)
      throws java.sql.SQLException {
    try (var query = c.createStatement()) {
      for (String name :
          List.of(
              "user_version",
              "journal_mode",
              "synchronous",
              "busy_timeout",
              "page_size",
              "wal_autocheckpoint")) {
        try (var row = query.executeQuery("PRAGMA " + name)) {
          if (!row.next()) throw new IllegalStateException("Missing " + name);
          lines.add(store + "." + name + "=" + row.getString(1));
        }
      }
      try (var row = query.executeQuery("SELECT sqlite_version()")) {
        if (!row.next()) throw new IllegalStateException("Missing SQLite version");
        lines.add(store + ".sqlite_version=" + row.getString(1));
      }
    }
  }

  private void inventory(ScheduleFixture f, Path root, String point) throws Exception {
    fileInventory(root, point);
    for (String table :
        List.of(
            "agent_schedules",
            "agent_schedule_firings",
            "agent_schedule_history",
            "checkpoint_parent_steps")) {
      inventories.add(
          point
              + ",C."
              + table
              + ",,,,"
              + f.c.sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single());
    }
    for (String table :
        List.of(
            "delegation_parent_roots",
            "delegation_parent_admissions",
            "delegation_operations",
            "delegation_grant_debits",
            "delegation_attempts",
            "delegation_grants",
            "delegation_snapshots",
            "delegation_protected_attempts")) {
      inventories.add(point + ",S." + table + ",,,," + f.count("SELECT COUNT(*) FROM " + table));
    }
    inventories.add(
        point
            + ",S.protected_snapshot_payloads,,"
            + f.count("SELECT COALESCE(SUM(size),0) FROM delegation_snapshots")
            + ",,");
  }

  private void fileInventory(Path root, String point) throws Exception {
    try (var walk = Files.walk(root)) {
      var groups =
          walk.filter(p -> Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS))
              .collect(Collectors.groupingBy(p -> fileKind(root.relativize(p))));
      for (String kind :
          List.of(
              "C.db",
              "C.sidecar",
              "S.db",
              "S.sidecar",
              "witness.schedule",
              "witness.other",
              "witness.grant",
              "protected",
              "fixture")) {
        long logical = 0;
        long unique = 0;
        boolean identifiable = true;
        Set<Object> keys = new HashSet<>();
        var paths = groups.getOrDefault(kind, List.of());
        for (var file : paths) {
          var a = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
          logical += a.size();
          identifiable &= a.fileKey() != null;
          if (a.fileKey() != null && keys.add(a.fileKey())) unique += a.size();
        }
        inventories.add(
            point
                + ","
                + kind
                + ","
                + paths.size()
                + ","
                + logical
                + ","
                + (identifiable ? Long.toString(unique) : "")
                + ",");
      }
    }
  }

  private static String fileKind(Path relative) {
    String first = relative.getName(0).toString();
    String name = relative.getFileName().toString();
    if (name.equals("timer.db")) return "C.db";
    if (name.startsWith("timer.db-")) return "C.sidecar";
    if (name.equals("storage.db")) return "S.db";
    if (name.startsWith("storage.db-")) return "S.sidecar";
    if (first.equals("schedule-proof"))
      return name.endsWith(".schedule") ? "witness.schedule" : "witness.other";
    for (var segment : relative) {
      if (segment.toString().equals("delegation-witnesses")) return "witness.grant";
      if (segment.toString().equals("delegation-responses")) return "protected";
    }
    return "fixture";
  }
}
