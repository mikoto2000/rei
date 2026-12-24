package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.copilot.CopilotHistory;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Isolated synthetic measurement for #760. The control reproduces the former unbounded maps; the
 * product path calls the real CopilotRetention. No ledger, SDK, approval or network is used.
 */
public final class Retention760 {
  static final int LIMIT = CopilotRetention.LIMIT;
  static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

  static final class ManualClock extends Clock {
    private Instant now;

    ManualClock(Instant start) {
      this.now = start;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }

    void advance(Duration elapsed) {
      now = now.plus(elapsed);
    }
  }

  /** The old pair of ConcurrentHashMaps with no limit, deadline or collection. */
  static final class Control {
    final ConcurrentHashMap<String, CopilotContinuation> histories = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, CopilotContinuation> continuing = new ConcurrentHashMap<>();

    boolean admit(String id, CopilotContinuation value) {
      return histories.putIfAbsent(id, value) == null;
    }

    boolean state(String id) {
      return histories.containsKey(id);
    }

    void continueTo(String id, String plan) {
      CopilotContinuation value = histories.remove(id);
      continuing.put(plan, value);
      continuing.remove(plan, value);
    }

    void release(String plan, CopilotContinuation value) {
      continuing.remove(plan, value);
    }
  }

  static CopilotContinuation value(String id) {
    return new CopilotContinuation(
        new SqliteDelegationLedger.Attempt(
            id, "digest-" + id, SqliteDelegationLedger.State.COMPLETE, List.of()),
        Map.of(
            "session", "s-" + id, "instance", "i-" + id, "turn", "t-" + id, "operation", "o-" + id),
        new CopilotHistory(),
        new AtomicBoolean());
  }

  static final class Fixture {
    final ManualClock clock = new ManualClock(START);
    final AtomicLong ticks = new AtomicLong();
    final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    final CopilotRetention store = new CopilotRetention(clock, ticks::get, tasks::offer);

    Instant deadline(long seconds) {
      return START.plusSeconds(seconds);
    }

    boolean fill(int count, long seconds) {
      for (int i = 0; i < count; i++) {
        if (!store.keep(value("v" + i), deadline(seconds))) return false;
      }
      return true;
    }

    int drain() {
      int ran = 0;
      Runnable task;
      while (ran < 10_000 && (task = tasks.poll()) != null) {
        task.run();
        ran++;
      }
      return ran;
    }

    /** One queued timer only: a reap that still has live entries reschedules itself. */
    boolean runOne() {
      Runnable task = tasks.poll();
      if (task == null) return false;
      task.run();
      return true;
    }

    void expireAndReap(int count) {
      if (count > 0) throw new IllegalStateException("already filled");
      clock.advance(Duration.ofSeconds(301));
      drain();
    }
  }

  static long usedHeap() {
    for (int i = 0; i < 3; i++) {
      System.gc();
      try {
        Thread.sleep(30);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    }
    Runtime runtime = Runtime.getRuntime();
    return runtime.totalMemory() - runtime.freeMemory();
  }

  static int fileCount(Path dir) throws IOException {
    if (!Files.exists(dir)) return 0;
    try (Stream<Path> files = Files.walk(dir)) {
      return (int) files.filter(Files::isRegularFile).count();
    }
  }

  static Map<String, Object> stats(long[] samples) {
    long[] sorted = samples.clone();
    Arrays.sort(sorted);
    long sum = 0;
    for (long value : sorted) sum += value;
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("unit", "ns");
    out.put("samples", sorted.length);
    out.put("min", sorted[0]);
    out.put("mean", Math.round((double) sum / sorted.length));
    out.put("p50", rank(sorted, 50));
    out.put("p95", rank(sorted, 95));
    out.put("p99", rank(sorted, 99));
    out.put("max", sorted[sorted.length - 1]);
    return out;
  }

  static long rank(long[] sorted, int percentile) {
    int index = (int) Math.ceil(percentile / 100.0 * sorted.length) - 1;
    return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
  }

  /** Limit, overrun, expiry collection and the unbounded control over many cycles. */
  static Map<String, Object> capacity(int cycles, int overload) {
    Map<String, Object> out = new LinkedHashMap<>();
    Fixture fixture = new Fixture();
    boolean full = fixture.fill(LIMIT, 300);
    boolean extra = fixture.store.keep(value("over"), fixture.deadline(300));
    out.put("productAcceptedToLimit", full);
    out.put("productRejectsOverLimit", !extra);
    out.put("productRetainedAtLimit", fixture.store.size());
    fixture.clock.advance(Duration.ofSeconds(301));
    fixture.drain();
    out.put("productCollectedOnExpiry", LIMIT - fixture.store.size());
    out.put("productRetainedAfterExpiry", fixture.store.size());

    int maxRetained = 0;
    long accepted = 0;
    long rejected = 0;
    long collected = 0;
    for (int cycle = 0; cycle < cycles; cycle++) {
      for (int i = 0; i < LIMIT + overload / cycles + 1; i++) {
        if (fixture.store.keep(
            value("c" + cycle + "-" + i), fixture.clock.instant().plusSeconds(300))) {
          accepted++;
        } else {
          rejected++;
        }
        maxRetained = Math.max(maxRetained, fixture.store.size());
      }
      int before = fixture.store.size();
      fixture.clock.advance(Duration.ofSeconds(301));
      fixture.drain();
      collected += before - fixture.store.size();
    }
    int leftover = fixture.store.size();
    int tasksLeft = fixture.tasks.size();
    out.put("productCycles", cycles);
    out.put("productAdmissions", accepted + rejected);
    out.put("productAccepted", accepted);
    out.put("productRejected", rejected);
    out.put("productMaxRetained", maxRetained);
    out.put("productCollected", collected);
    out.put("productLeftover", leftover);
    out.put("productPendingTimersAfterDrain", tasksLeft);

    Fixture overloaded = new Fixture();
    int overMax = 0;
    long overAccepted = 0;
    for (int i = 0; i < overload; i++) {
      if (overloaded.store.keep(value("o" + i), overloaded.deadline(300))) overAccepted++;
      overMax = Math.max(overMax, overloaded.store.size());
    }
    out.put("productOverloadAdmissions", overload);
    out.put("productOverloadAccepted", overAccepted);
    out.put("productOverloadMaxRetained", overMax);
    out.put("productOverloadRetained", overloaded.store.size());
    overloaded.clock.advance(Duration.ofSeconds(301));
    overloaded.drain();
    out.put("productOverloadAfterExpiry", overloaded.store.size());

    Control control = new Control();
    int controlAccepted = 0;
    for (int i = 0; i < overload; i++) {
      if (control.admit("o" + i, value("o" + i))) controlAccepted++;
    }
    out.put("controlAdmissions", overload);
    out.put("controlAccepted", controlAccepted);
    out.put("controlRetained", control.histories.size());
    out.put("controlCollected", 0);
    out.put("controlHasExpiry", false);
    return out;
  }

  static Map<String, Object> memory() {
    Map<String, Object> out = new LinkedHashMap<>();
    long baseline = usedHeap();
    out.put("baselineUsed", baseline);

    Fixture product = new Fixture();
    long at0 = usedHeap() - baseline;
    product.fill(8, 3600);
    long at8 = usedHeap() - baseline;
    product.fill(LIMIT - 8, 3600);
    long at64 = usedHeap() - baseline;
    product.clock.advance(Duration.ofSeconds(3601));
    product.drain();
    long afterCollect = usedHeap() - baseline;
    out.put("productRetainedAt8", at8);
    out.put("productRetainedAt0", at0);
    out.put("productDeltaAt8", at8 - at0);
    out.put("productDeltaAt64", at64 - at0);
    out.put("productRetainedAfterCollect", product.store.size());
    out.put("productDeltaAfterCollect", afterCollect - at0);

    long controlBase = usedHeap();
    Control control = new Control();
    for (int i = 0; i < LIMIT; i++) control.admit("m" + i, value("m" + i));
    long controlAt64 = usedHeap() - controlBase;
    for (int i = LIMIT; i < 1000; i++) control.admit("m" + i, value("m" + i));
    long controlAt1000 = usedHeap() - controlBase;
    out.put("controlDeltaAt64", controlAt64);
    out.put("controlDeltaAt1000", controlAt1000);
    out.put("controlRetainedAt1000", control.histories.size());
    out.put("note", "used heap after GC requests is a reference value, not an exact object size");
    return out;
  }

  static long[] timeProductAdmit(boolean near, int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Fixture fixture = new Fixture();
      fixture.fill(near ? LIMIT - 1 : 8, 3600);
      long start = System.nanoTime();
      boolean ok = fixture.store.keep(value("new-" + i), fixture.deadline(3600));
      long elapsed = System.nanoTime() - start;
      if (!ok) throw new IllegalStateException("admit rejected");
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeControlAdmit(boolean near, int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Control control = new Control();
      for (int j = 0; j < (near ? LIMIT - 1 : 8); j++) control.admit("v" + j, value("v" + j));
      long start = System.nanoTime();
      boolean ok = control.admit("new-" + i, value("new-" + i));
      long elapsed = System.nanoTime() - start;
      if (!ok) throw new IllegalStateException("control admit rejected");
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeProductState(boolean near, int samples) {
    long[] out = new long[samples];
    Fixture fixture = new Fixture();
    fixture.fill(near ? LIMIT - 1 : 8, 3600);
    for (int i = 0; i < samples; i++) {
      long start = System.nanoTime();
      String state = fixture.store.state("v0");
      long elapsed = System.nanoTime() - start;
      if (!"CANDIDATE".equals(state)) throw new IllegalStateException(state);
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeControlState(boolean near, int samples) {
    long[] out = new long[samples];
    Control control = new Control();
    for (int j = 0; j < (near ? LIMIT - 1 : 8); j++) control.admit("v" + j, value("v" + j));
    for (int i = 0; i < samples; i++) {
      long start = System.nanoTime();
      boolean present = control.state("v0");
      long elapsed = System.nanoTime() - start;
      if (!present) throw new IllegalStateException("missing");
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeProductContinue(boolean near, int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Fixture fixture = new Fixture();
      fixture.fill(near ? LIMIT : 8, 3600);
      long start = System.nanoTime();
      CopilotRetention.Entry entry = fixture.store.candidate("v0");
      fixture.store.begin("v0", entry);
      fixture.store.bind("v0", entry, "next");
      fixture.store.release("next", entry);
      long elapsed = System.nanoTime() - start;
      if (entry == null) throw new IllegalStateException("missing candidate");
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeControlContinue(boolean near, int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Control control = new Control();
      for (int j = 0; j < (near ? LIMIT : 8); j++) control.admit("v" + j, value("v" + j));
      long start = System.nanoTime();
      control.continueTo("v0", "next");
      long elapsed = System.nanoTime() - start;
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeProductReap(int entries, int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Fixture fixture = new Fixture();
      fixture.fill(entries, 300);
      fixture.clock.advance(Duration.ofSeconds(301));
      Runnable task = fixture.tasks.poll();
      long start = System.nanoTime();
      task.run();
      long elapsed = System.nanoTime() - start;
      if (fixture.store.size() != 0) throw new IllegalStateException("not collected");
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeProductRelease(int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Fixture fixture = new Fixture();
      fixture.fill(LIMIT, 3600);
      CopilotRetention.Entry entry = fixture.store.candidate("v0");
      fixture.store.begin("v0", entry);
      fixture.store.bind("v0", entry, "next");
      long start = System.nanoTime();
      fixture.store.release("next", entry);
      long elapsed = System.nanoTime() - start;
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeControlRelease(int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Control control = new Control();
      CopilotContinuation v = value("v0");
      control.continuing.put("next", v);
      long start = System.nanoTime();
      control.release("next", v);
      long elapsed = System.nanoTime() - start;
      out[i] = elapsed;
    }
    return out;
  }

  static Map<String, Object> timing(int samples, int warmup) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (int i = 0; i < warmup; i++) {
      timeProductAdmit(false, 1);
      timeControlAdmit(false, 1);
    }
    out.put("productAdmitNormal", stats(timeProductAdmit(false, samples)));
    out.put("productAdmitNearLimit", stats(timeProductAdmit(true, samples)));
    out.put("controlAdmitNormal", stats(timeControlAdmit(false, samples)));
    out.put("controlAdmitNearLimit", stats(timeControlAdmit(true, samples)));
    out.put("productStateNormal", stats(timeProductState(false, samples)));
    out.put("productStateNearLimit", stats(timeProductState(true, samples)));
    out.put("controlStateNormal", stats(timeControlState(false, samples)));
    out.put("controlStateNearLimit", stats(timeControlState(true, samples)));
    out.put("productContinueNormal", stats(timeProductContinue(false, samples)));
    out.put("productContinueNearLimit", stats(timeProductContinue(true, samples)));
    out.put("controlContinueNormal", stats(timeControlContinue(false, samples)));
    out.put("controlContinueNearLimit", stats(timeControlContinue(true, samples)));
    out.put("productReap64", stats(timeProductReap(LIMIT, Math.max(1, samples / 2))));
    out.put("controlReap", null);
    out.put("productRelease", stats(timeProductRelease(samples)));
    out.put("controlRelease", stats(timeControlRelease(samples)));
    return out;
  }

  static long[] flatten(long[][] rows) {
    long[] out = new long[rows.length * rows[0].length];
    int at = 0;
    for (long[] row : rows) {
      for (long value : row) out[at++] = value;
    }
    return out;
  }

  static Map<String, Object> concurrency(int threads, int perThread) throws Exception {
    Map<String, Object> out = new LinkedHashMap<>();
    Fixture fixture = new Fixture();
    fixture.fill(LIMIT, 300);
    long[][] admits = new long[threads][perThread];
    long[][] states = new long[threads][perThread];
    AtomicBoolean failed = new AtomicBoolean();
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch go = new CountDownLatch(1);
    List<Thread> workers = new ArrayList<>();
    for (int t = 0; t < threads; t++) {
      final int id = t;
      Thread worker =
          new Thread(
              () -> {
                ready.countDown();
                try {
                  go.await();
                  for (int i = 0; i < perThread; i++) {
                    long start = System.nanoTime();
                    fixture.store.keep(value("x" + id + "-" + i), fixture.clock.instant().plusSeconds(300));
                    admits[id][i] = System.nanoTime() - start;
                    start = System.nanoTime();
                    fixture.store.state("v0");
                    states[id][i] = System.nanoTime() - start;
                  }
                } catch (Throwable failure) {
                  failed.set(true);
                }
              });
      workers.add(worker);
      worker.start();
    }
    ready.await(30, TimeUnit.SECONDS);
    go.countDown();
    AtomicBoolean stop = new AtomicBoolean();
    Thread reaper =
        new Thread(
            () -> {
              while (!stop.get()) {
                fixture.clock.advance(Duration.ofSeconds(301));
                fixture.runOne();
                try {
                  Thread.sleep(1);
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  return;
                }
              }
            });
    reaper.start();
    for (Thread worker : workers) worker.join(120_000);
    stop.set(true);
    reaper.join(120_000);
    out.put("threads", threads);
    out.put("opsPerThread", perThread);
    out.put("deadlock", workers.stream().anyMatch(Thread::isAlive));
    out.put("errors", failed.get());
    out.put("admit", stats(flatten(admits)));
    out.put("state", stats(flatten(states)));
    out.put("retainedAfterStop", fixture.store.size());
    return out;
  }

  static Map<String, Object> restart() {
    Map<String, Object> out = new LinkedHashMap<>();
    Fixture old = new Fixture();
    old.fill(LIMIT, 3600);
    int oldSize = old.store.size();
    Fixture nextBoot = new Fixture();
    out.put("oldBootRetained", oldSize);
    out.put("newBootState", nextBoot.store.state("v0"));
    out.put("newBootCandidate", nextBoot.store.candidate("v0") == null);
    out.put("newBootSize", nextBoot.store.size());
    Control control = new Control();
    control.admit("v0", value("v0"));
    out.put("controlFreshMapPresent", new Control().state("v0"));
    return out;
  }

  static Map<String, Object> failure() {
    Map<String, Object> out = new LinkedHashMap<>();
    AtomicBoolean broken = new AtomicBoolean();
    AtomicLong ticks = new AtomicLong();
    ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    ManualClock clock = new ManualClock(START);
    CopilotRetention registry =
        new CopilotRetention(
            clock,
            () -> {
              if (broken.get()) throw new IllegalStateException("injected ticker failure");
              return ticks.get();
            },
            tasks::offer);
    registry.keep(value("f0"), clock.instant().plusSeconds(3600));
    clock.advance(Duration.ofSeconds(301));
    broken.set(true);
    Runnable first = tasks.poll();
    first.run();
    out.put("retryScheduledAfterFailure", tasks.size());
    broken.set(false);
    out.put("retainedAfterFailedReap", registry.state("f0"));
    clock.advance(Duration.ofSeconds(3600));
    Runnable second = tasks.poll();
    if (second != null) second.run();
    out.put("retainedAfterRecovery", registry.size());
    out.put("pendingTimersAfterRecovery", tasks.size());
    return out;
  }

  static String json(Object value) {
    if (value == null) return "null";
    if (value instanceof Map<?, ?> map) {
      StringBuilder out = new StringBuilder("{");
      boolean first = true;
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        if (!first) out.append(',');
        first = false;
        out.append(json(String.valueOf(entry.getKey()))).append(':').append(json(entry.getValue()));
      }
      return out.append('}').toString();
    }
    if (value instanceof List<?> list) {
      StringBuilder out = new StringBuilder("[");
      for (int i = 0; i < list.size(); i++) {
        if (i > 0) out.append(',');
        out.append(json(list.get(i)));
      }
      return out.append(']').toString();
    }
    if (value instanceof Number || value instanceof Boolean) return String.valueOf(value);
    String text = String.valueOf(value).replace("\\", "\\\\").replace("\"", "\\\"");
    return "\"" + text.replace("\n", "\\n").replace("\r", "\\r") + "\"";
  }

  static Map<String, Object> environment() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("osName", System.getProperty("os.name"));
    out.put("osVersion", System.getProperty("os.version"));
    out.put("osArch", System.getProperty("os.arch"));
    out.put("javaVersion", System.getProperty("java.version"));
    out.put("javaVendor", System.getProperty("java.vendor"));
    out.put("processors", Runtime.getRuntime().availableProcessors());
    out.put("maxHeap", Runtime.getRuntime().maxMemory());
    out.put("limit", LIMIT);
    out.put("at", Instant.now().toString());
    return out;
  }

  public static void main(String[] args) throws Exception {
    Path output = Path.of(args.length > 0 ? args[0] : "target/perf760/result.json");
    Path disk = Path.of(args.length > 1 ? args[1] : "target/perf760/disk");
    int samples = args.length > 2 ? Integer.parseInt(args[2]) : 2000;
    int cycles = args.length > 3 ? Integer.parseInt(args[3]) : 100;
    int overload = args.length > 4 ? Integer.parseInt(args[4]) : LIMIT * 100;
    int threads = args.length > 5 ? Integer.parseInt(args[5]) : 4;
    int perThread = args.length > 6 ? Integer.parseInt(args[6]) : 1000;
    Files.createDirectories(disk);
    int filesBefore = fileCount(disk);
    Map<String, Object> report = new LinkedHashMap<>();
    report.put("environment", environment());
    report.put("capacity", capacity(cycles, overload));
    report.put("memory", memory());
    report.put("timing", timing(samples, 500));
    report.put("concurrency", concurrency(threads, perThread));
    report.put("restart", restart());
    report.put("failure", failure());
    report.put("diskFilesBefore", filesBefore);
    report.put("diskFilesAfter", fileCount(disk));
    report.put("diskDelta", fileCount(disk) - filesBefore);
    Files.createDirectories(output.toAbsolutePath().getParent());
    String text = json(report) + "\n";
    Files.writeString(output, text);
    System.out.println(text);
  }
}
