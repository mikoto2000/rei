package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.copilot.CopilotHistory;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Stream;

/**
 * Isolated synthetic measurement for #760. The control reproduces the former unbounded maps; the
 * product path calls the real CopilotRetention. No ledger, SDK, approval or network is used.
 */
public final class Retention760 {
  static final int LIMIT = CopilotRetention.LIMIT;
  static final int REAP_INTERVAL_SECONDS = CopilotRetention.REAP_INTERVAL_SECONDS;
  static final int WARMUP = 500;
  static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

  static final class ManualClock extends Clock {
    private record Time(Instant wall, long ticks) {}

    private final AtomicReference<Time> now;
    final AtomicBoolean failRead = new AtomicBoolean();

    ManualClock(Instant start) {
      this.now = new AtomicReference<>(new Time(start, 0));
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
      if (failRead.get()) throw new DateTimeException("Injected wall-clock failure");
      return wall();
    }

    Instant wall() {
      return now.get().wall();
    }

    long ticks() {
      return now.get().ticks();
    }

    void advance(Duration elapsed) {
      now.updateAndGet(time ->
          new Time(
              time.wall().plus(elapsed),
              time.ticks() + (elapsed.isNegative() ? 0 : elapsed.toNanos())));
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

    boolean continueTo(String id, String plan) {
      CopilotContinuation value = histories.remove(id);
      return value != null
          && continuing.putIfAbsent(plan, value) == null
          && continuing.remove(plan, value);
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
    final AtomicBoolean timeUnavailable = new AtomicBoolean();
    final AtomicBoolean reject = new AtomicBoolean();
    record Reservation(Instant due, Runnable task) {}
    final ConcurrentLinkedQueue<Reservation> tasks = new ConcurrentLinkedQueue<>();
    final CopilotRetention store;

    Fixture() {
      this(null);
    }

    Fixture(java.util.function.IntConsumer observeSize) {
      this(observeSize, null);
    }

    Fixture(
        java.util.function.IntConsumer observeSize, CopilotRetention.ExpiryObserver observeExpiry) {
      store = new CopilotRetention(
          clock,
          () -> {
            if (timeUnavailable.get()) throw new IllegalStateException("Injected ticker failure");
            return clock.ticks();
          },
          task -> {
            if (reject.get()) throw new RejectedExecutionException("Injected reservation refusal");
            tasks.add(new Reservation(clock.wall().plusSeconds(REAP_INTERVAL_SECONDS), task));
          },
          observeSize,
          observeExpiry);
    }

    Instant deadline(long seconds) {
      return START.plusSeconds(seconds);
    }

    int fill(int from, int to, long seconds) {
      for (int i = from; i < to; i++)
        require(store.keep(value("v" + i), deadline(seconds)), "Fixture registration rejected");
      return to - from;
    }

    void fill(int count, long seconds) {
      fill(0, count, seconds);
    }

    /** One queued timer only: a reap that still has live entries reschedules itself. */
    boolean runOne() {
      var task = tasks.poll();
      if (task == null) return false;
      task.task().run();
      return true;
    }

  }

  static void require(boolean condition, String message) {
    if (!condition) throw new IllegalStateException(message);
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

  static Map<String, Object> stats(long[] samples) {
    if (samples.length == 0) return Map.of("unit", "ns", "samples", 0);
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

  /** Limit, shared slots, expiry collection and the unbounded control. */
  static Map<String, Object> capacity(int cycles, int overload) {
    var out = new LinkedHashMap<String, Object>();
    var fixture = new Fixture();
    var checkpoints = new ArrayList<Integer>();
    checkpoints.add(fixture.store.retainedCount());
    fixture.fill(0, 8, 300);
    checkpoints.add(fixture.store.retainedCount());
    fixture.fill(8, LIMIT - 1, 300);
    checkpoints.add(fixture.store.retainedCount());
    var borrowed = fixture.store.candidate("v0");
    var preparing = fixture.store.candidate("v1");
    var copy = borrowed.value();
    fixture.store.begin("v0", borrowed);
    fixture.store.bind("v0", borrowed, "bound");
    fixture.store.begin("v1", preparing);
    fixture.fill(LIMIT - 1, LIMIT, 300);
    checkpoints.add(fixture.store.retainedCount());
    out.put("checkpoints", checkpoints);
    out.put("phases", List.of(fixture.store.state("v2"), fixture.store.state("v1"),
        fixture.store.state("bound")));
    out.put("overflowRefused", !fixture.store.keep(value("extra"), fixture.deadline(300)));
    fixture.store.release("bound", borrowed);
    out.put("reusedSlot", fixture.store.keep(value("extra"), fixture.deadline(300)));
    out.put("unchangedAfterRelease", borrowed.value() == copy && "s-v0".equals(copy.session()));
    copy.claim();
    try {
      copy.claim();
      out.put("duplicateIssued", true);
    } catch (DelegationProblem conflict) {
      require(conflict.code() == DelegationProblem.Code.CONFLICT, "Unexpected duplicate diagnostic");
      out.put("duplicateIssued", false);
    }
    fixture.clock.advance(Duration.ofSeconds(300));
    require(fixture.runOne(), "Missing capacity reservation");
    out.put("afterExpiry", fixture.store.retainedCount());
    out.put("unchangedAfterExpiry", borrowed.value() == copy && "s-v0".equals(copy.session()));
    try {
      borrowed.requireLive();
      out.put("expiredCanIssue", true);
    } catch (DelegationProblem expired) {
      require(expired.code() == DelegationProblem.Code.PROFILE_REVOKED, "Wrong expiry diagnostic");
      out.put("expiredCanIssue", false);
    }

    var cycleRecords = new ArrayList<Map<String, Integer>>();
    var trial = new Fixture();
    for (int cycle = 0; cycle < cycles; cycle++) {
      int accepted = 0;
      int rejected = 0;
      int peak = 0;
      var until = trial.clock.instant().plusSeconds(300);
      for (int i = 0; i < LIMIT * 2 + 1; i++) {
        if (trial.store.keep(value("c" + cycle + "-" + i), until)) accepted++;
        else rejected++;
        peak = Math.max(peak, trial.store.retainedCount());
      }
      trial.clock.advance(Duration.ofSeconds(300));
      require(trial.runOne(), "Missing cycle reservation");
      cycleRecords.add(Map.of(
          "accepted", accepted, "rejected", rejected, "max", peak,
          "remaining", trial.store.retainedCount(), "pending", trial.tasks.size()));
    }
    out.put("cycles", cycleRecords);

    var overloaded = new Fixture();
    var control = new Control();
    int accepted = 0;
    int oldAccepted = 0;
    int max = 0;
    for (int i = 0; i < overload; i++) {
      var id = "o" + i;
      if (overloaded.store.keep(value(id), overloaded.deadline(300))) accepted++;
      if (control.admit(id, value(id))) oldAccepted++;
      max = Math.max(max, overloaded.store.retainedCount());
    }
    int retained = overloaded.store.retainedCount();
    overloaded.clock.advance(Duration.ofSeconds(300));
    require(overloaded.runOne(), "Missing overload reservation");
    out.put("overload", Map.of(
        "offers", overload, "accepted", accepted, "rejected", overload - accepted,
        "max", max, "retained", retained, "after", overloaded.store.retainedCount(),
        "pending", overloaded.tasks.size(), "controlAccepted", oldAccepted,
        "controlRetained", control.histories.size()));
    return out;
  }

  static Map<String, Object> heapPoint(
      int target, int accepted, long baseline, java.util.function.IntSupplier count) {
    int before = count.getAsInt();
    require(before == target, "Wrong retained count before GC");
    long used = usedHeap();
    int after = count.getAsInt();
    require(after == target, "Wrong retained count after GC");
    return Map.of(
        "target", target, "registrations", accepted, "beforeGc", before, "afterGc", after,
        "usedBytes", used, "deltaBytes", target == 0 && baseline < 0 ? 0L : used - baseline);
  }

  static long measuredBytes(Map<String, Object> point) {
    return (Long) point.get("usedBytes");
  }

  static Map<String, Object> productMemory() {
    var fixture = new Fixture();
    var at0 = heapPoint(0, 0, -1, fixture.store::retainedCount);
    int accepted = fixture.fill(0, 8, 3600);
    var at8 = heapPoint(8, accepted, measuredBytes(at0), fixture.store::retainedCount);
    accepted += fixture.fill(8, LIMIT, 3600);
    var at64 = heapPoint(LIMIT, accepted, measuredBytes(at0), fixture.store::retainedCount);
    for (int i = 0; i < LIMIT; i++) {
      String id = "v" + i;
      require(fixture.store.candidate(id).value().original().id().equals(id), "Wrong retained ID");
    }
    fixture.clock.advance(Duration.ofSeconds(3600));
    require(fixture.runOne(), "Missing heap fixture reservation");
    var collected = heapPoint(0, 0, measuredBytes(at0), fixture.store::retainedCount);
    Reference.reachabilityFence(fixture);
    return Map.of("points", List.of(at0, at8, at64), "collected", collected);
  }

  static Map<String, Object> controlMemory() {
    var control = new Control();
    var at0 = heapPoint(0, 0, -1, control.histories::size);
    var points = new ArrayList<Map<String, Object>>();
    points.add(at0);
    int accepted = 0;
    for (int target : List.of(8, LIMIT, 1000)) {
      while (accepted < target) {
        String id = "v" + accepted;
        require(control.admit(id, value(id)), "Control registration rejected");
        accepted++;
      }
      points.add(heapPoint(target, accepted, measuredBytes(at0), control.histories::size));
    }
    Reference.reachabilityFence(control);
    return Map.of("points", points);
  }

  static Map<String, Object> memory(boolean controlFirst) {
    Map<String, Object> product;
    Map<String, Object> control;
    if (controlFirst) {
      control = controlMemory();
      product = productMemory();
    } else {
      product = productMemory();
      control = controlMemory();
    }
    return Map.of(
        "product", product, "control", control, "order", controlFirst ? "CONTROL_FIRST" : "PRODUCT_FIRST",
        "payload", "Synthetic Attempt, four journal fields, empty history, unclaimed candidate");
  }

  static long[] timeProductAdmit(boolean near, int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Fixture fixture = new Fixture();
      fixture.fill(near ? LIMIT - 1 : 8, 3600);
      var offer = value("new-" + i);
      var deadline = fixture.deadline(3600);
      long start = System.nanoTime();
      boolean ok = fixture.store.keep(offer, deadline);
      long elapsed = System.nanoTime() - start;
      require(ok && fixture.store.retainedCount() == (near ? LIMIT : 9), "Admission not retained");
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeControlAdmit(boolean near, int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Control control = new Control();
      fillControl(control, near ? LIMIT - 1 : 8);
      var offer = value("new-" + i);
      String id = offer.original().id();
      long start = System.nanoTime();
      boolean ok = control.admit(id, offer);
      long elapsed = System.nanoTime() - start;
      if (!ok) throw new IllegalStateException("control admit rejected");
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeProductState(boolean near, int samples) {
    long[] out = new long[samples];
    Fixture fixture = new Fixture();
    fixture.fill(near ? LIMIT : 8, 3600);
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
    fillControl(control, near ? LIMIT : 8);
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
      require(entry != null && fixture.store.retainedCount() == (near ? LIMIT - 1 : 7)
          && fixture.store.waiting("next") == null && fixture.store.candidate("v0") == null,
          "Continuation did not transfer and release");
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeControlContinue(boolean near, int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Control control = new Control();
      fillControl(control, near ? LIMIT : 8);
      long start = System.nanoTime();
      boolean continued = control.continueTo("v0", "next");
      long elapsed = System.nanoTime() - start;
      require(continued && control.continuing.isEmpty() && !control.state("v0"),
          "Control continuation not transferred and released");
      out[i] = elapsed;
    }
    return out;
  }

  static void fillControl(Control control, int retained) {
    for (int i = 0; i < retained; i++)
      require(control.admit("v" + i, value("v" + i)), "Control fixture registration rejected");
  }

  static long[] timeProductReap(int entries, int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Fixture fixture = new Fixture();
      fixture.fill(entries, 300);
      fixture.clock.advance(Duration.ofSeconds(301));
      var scheduled = fixture.tasks.remove();
      require(fixture.store.retainedCount() == entries, "Expired references were already removed");
      long start = System.nanoTime();
      scheduled.task().run();
      long elapsed = System.nanoTime() - start;
      require(fixture.store.retainedCount() == 0 && fixture.tasks.isEmpty(), "Scheduled reap incomplete");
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
      require(fixture.store.retainedCount() == LIMIT - 1, "Release did not free a slot");
      out[i] = elapsed;
    }
    return out;
  }

  static long[] timeControlRelease(int samples) {
    long[] out = new long[samples];
    for (int i = 0; i < samples; i++) {
      Control control = new Control();
      fillControl(control, LIMIT - 1);
      CopilotContinuation v = value("releasing");
      control.continuing.put("next", v);
      long start = System.nanoTime();
      control.release("next", v);
      long elapsed = System.nanoTime() - start;
      require(control.continuing.isEmpty(), "Control release did not remove entry");
      out[i] = elapsed;
    }
    return out;
  }

  static Map<String, Object> measured(long[] samples, int initial, int warmupSamples) {
    var fields = stats(samples);
    fields.put("initial", initial);
    fields.put("verified", samples.length);
    fields.put("warmupSamples", warmupSamples);
    return fields;
  }

  static void comparison(
      Map<String, Object> out,
      String name,
      int initial,
      int samples,
      boolean controlFirst,
      java.util.function.IntFunction<long[]> product,
      java.util.function.IntFunction<long[]> control) {
    var first = controlFirst ? control : product;
    var second = controlFirst ? product : control;
    int firstWarmup = first.apply(WARMUP).length;
    int secondWarmup = second.apply(WARMUP).length;
    var firstStats = measured(first.apply(samples), initial, firstWarmup);
    var secondStats = measured(second.apply(samples), initial, secondWarmup);
    out.put(name, Map.of(
        "product", controlFirst ? secondStats : firstStats,
        "control", controlFirst ? firstStats : secondStats));
  }

  static Map<String, Object> timing(int samples, boolean controlFirst) {
    var out = new LinkedHashMap<String, Object>();
    for (boolean near : new boolean[] {false, true}) {
      var tier = near ? "NearLimit" : "Normal";
      comparison(out, "admit" + tier, near ? LIMIT - 1 : 8, samples, controlFirst,
          n -> timeProductAdmit(near, n), n -> timeControlAdmit(near, n));
      comparison(out, "state" + tier, near ? LIMIT : 8, samples, controlFirst,
          n -> timeProductState(near, n), n -> timeControlState(near, n));
      comparison(out, "continue" + tier, near ? LIMIT : 8, samples, controlFirst,
          n -> timeProductContinue(near, n), n -> timeControlContinue(near, n));
    }
    comparison(out, "release", LIMIT, samples, controlFirst,
        Retention760::timeProductRelease, Retention760::timeControlRelease);
    for (int count : List.of(8, LIMIT)) {
      int warmup = timeProductReap(count, WARMUP).length;
      var reap = measured(timeProductReap(count, samples), count, warmup);
      reap.put("remaining", 0);
      reap.put("scheduledRemovedPerSample", count);
      reap.put("foregroundRemovedPerSample", 0);
      out.put("reap" + count, reap);
    }
    return out;
  }

  static void rendezvous(CyclicBarrier barrier, long deadline) throws Exception {
    long remaining = deadline - System.nanoTime();
    require(remaining > 0, "Concurrent scenario timed out");
    barrier.await(remaining, TimeUnit.NANOSECONDS);
  }

  @FunctionalInterface
  interface ConcurrentTask {
    void run() throws Exception;
  }

  static Thread concurrentThread(
      String name, ConcurrentTask work, ConcurrentLinkedQueue<String> errors) {
    return Thread.ofPlatform().name(name).daemon().unstarted(() -> {
      try {
        work.run();
      } catch (Throwable failure) {
        errors.add(name + ": " + failure.getClass().getSimpleName());
      }
    });
  }

  static final class WorkerTrace {
    int rounds;
    int accepted;
    final List<Long> atLimit = new ArrayList<>();
    final List<Long> admit = new ArrayList<>();
    final List<Long> state = new ArrayList<>();
    final List<Long> release = new ArrayList<>();

    Map<String, Integer> counts() {
      return Map.of("rounds", rounds, "accepted", accepted, "refusedAtLimit", atLimit.size(),
          "admit", admit.size(), "state", state.size(), "release", release.size());
    }
  }

  static long[] nanos(Stream<Long> samples) {
    return samples.mapToLong(Long::longValue).toArray();
  }

  static final class ExpiryTrace implements CopilotRetention.ExpiryObserver {
    private final AtomicInteger scheduled = new AtomicInteger();
    private final AtomicInteger foreground = new AtomicInteger();

    @Override
    public void removed(boolean reservation, int count) {
      (reservation ? scheduled : foreground).addAndGet(count);
    }

    Map<String, Integer> counts() {
      return Map.of("scheduled", scheduled.get(), "foreground", foreground.get());
    }
  }

  static void joinUntil(List<Thread> participants, long deadline) throws InterruptedException {
    for (var participant : participants) {
      long remaining = deadline - System.nanoTime();
      if (remaining > 0) participant.join(Duration.ofNanos(remaining));
    }
  }

  /** A separate, untimed witness round verifies actual contention for the registry monitor. */
  static Map<String, Object> contentionWitness() throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    var errors = new ConcurrentLinkedQueue<String>();
    var sweeping = new CountDownLatch(1);
    var operations = new ArrayList<Thread>();
    var overlaps = new AtomicReference<Map<String, Boolean>>(Map.of());
    var expiry = new ExpiryTrace();
    var fixture =
        new Fixture(
            null,
            (reservation, count) -> {
              expiry.removed(reservation, count);
              if (!reservation) return;
              sweeping.countDown();
              var ids = operations.stream().mapToLong(Thread::threadId).toArray();
              var monitor = ManagementFactory.getThreadMXBean();
              long owner = Thread.currentThread().threadId();
              while (System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
                var infos = monitor.getThreadInfo(ids);
                var blocked = new LinkedHashMap<String, Boolean>();
                for (int index = 0; index < infos.length; index++) {
                  var info = infos[index];
                  blocked.put(operations.get(index).getName(), info != null
                      && info.getThreadState() == Thread.State.BLOCKED
                      && info.getLockOwnerId() == owner);
                }
                overlaps.set(Map.copyOf(blocked));
                if (blocked.values().stream().allMatch(Boolean.TRUE::equals)) return;
                LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(100));
              }
              errors.add("reaper: operation did not contend for the registry monitor");
            });
    fixture.fill(2, 300);
    var held = fixture.store.candidate("v1");
    require(fixture.store.keep(value("expires"), fixture.deadline(10)), "Missing witness expiry");
    var admitted = value("admitted");
    var completed = new ConcurrentLinkedQueue<String>();
    Map<String, Runnable> actions = Map.of(
        "admit", () -> require(fixture.store.keep(admitted, fixture.deadline(300)), "Witness admit"),
        "state", () -> require("CANDIDATE".equals(fixture.store.state("v0")), "Witness state"),
        "release", () -> fixture.store.release("v1", held));
    for (var action : actions.entrySet()) {
      operations.add(concurrentThread(action.getKey(), () -> {
        long remaining = deadline - System.nanoTime();
        require(remaining > 0 && sweeping.await(remaining, TimeUnit.NANOSECONDS),
            "Reservation did not remove the witness");
        action.getValue().run();
        completed.add(action.getKey());
      }, errors));
    }
    var reaper = concurrentThread("reaper", () -> {
      fixture.clock.advance(Duration.ofSeconds(10));
      require(fixture.runOne(), "Missing contention reservation");
    }, errors);
    var participants = new ArrayList<>(operations);
    participants.add(reaper);
    participants.forEach(Thread::start);
    joinUntil(participants, deadline);
    var survivors = participants.stream().filter(Thread::isAlive).map(Thread::getName).toList();
    if (!survivors.isEmpty()) participants.forEach(Thread::interrupt);

    var frontExpiry = new ExpiryTrace();
    var front = new Fixture(null, frontExpiry);
    front.fill(1, 10);
    front.clock.advance(Duration.ofSeconds(10));
    require("NOT_RETAINED".equals(front.store.state("v0")) && front.runOne(),
        "Foreground witness did not remove its expired entry");
    return Map.of(
        "blockedOnReaper", overlaps.get(), "completed", completed.stream().sorted().toList(),
        "expiry", expiry.counts(), "foregroundControl", frontExpiry.counts(),
        "errors", List.copyOf(errors), "liveThreads", survivors,
        "releaseVerified", survivors.isEmpty() && fixture.store.candidate("v1") == null);
  }

  static Map<String, Object> concurrency(int threads, int perThread) throws InterruptedException {
    require(threads > 1 && threads < LIMIT - 1, "Invalid worker count");
    var peak = new AtomicInteger();
    var expiry = new ExpiryTrace();
    var fixture = new Fixture(size -> peak.accumulateAndGet(size, Math::max), expiry);
    var errors = new ConcurrentLinkedQueue<String>();
    var barrier = new CyclicBarrier(threads + 1);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
    long until = 3600L + 10L * perThread;
    fixture.fill(LIMIT - threads - 1, until);
    var traces = new ArrayList<WorkerTrace>();
    var workers = new ArrayList<Thread>();
    var reap = new ArrayList<Long>();
    var maxPending = new AtomicInteger();
    var collisionLosers = new AtomicInteger();
    var collisionWinners = new AtomicInteger();
    for (int t = 0; t < threads; t++) {
      String slot = "slot" + t;
      var trace = new WorkerTrace();
      traces.add(trace);
      workers.add(concurrentThread(slot, () -> {
        for (int i = 0; i < perThread; i++) {
          String id = slot + "-" + i;
          var offer = value(id);
          rendezvous(barrier, deadline);
          long start = System.nanoTime();
          boolean admittedAtLimit = fixture.store.keep(offer, fixture.deadline(until));
          trace.atLimit.add(System.nanoTime() - start);
          require(!admittedAtLimit, "Accepted while capacity was full");
          rendezvous(barrier, deadline);

          start = System.nanoTime();
          String state = fixture.store.state("v0");
          trace.state.add(System.nanoTime() - start);
          require("CANDIDATE".equals(state), "Unexpired anchor missing");

          var held = fixture.store.candidate(slot);
          require(held != null, "Release target missing");
          start = System.nanoTime();
          fixture.store.release(slot, held);
          trace.release.add(System.nanoTime() - start);
          require(fixture.store.candidate(slot) == null, "Release failed");
          start = System.nanoTime();
          boolean accepted = fixture.store.keep(offer, fixture.deadline(until));
          trace.admit.add(System.nanoTime() - start);
          require(accepted, "Released capacity could not be reused");
          trace.accepted++;
          var extra = fixture.store.candidate(id);
          require(extra != null && extra.value() == offer, "Concurrent admission missing");
          fixture.store.release(id, extra);
          trace.rounds++;
          rendezvous(barrier, deadline);
        }
        var same = fixture.store.candidate("v0");
        require(same != null, "Missing shared collision candidate");
        rendezvous(barrier, deadline);
        try {
          fixture.store.begin("v0", same);
          collisionWinners.incrementAndGet();
        } catch (DelegationProblem lost) {
          require(lost.code() == DelegationProblem.Code.CONFLICT, "Unexpected collision diagnostic");
          collisionLosers.incrementAndGet();
        }
      }, errors));
    }

    Thread reaper = concurrentThread("reaper", () -> {
      for (int round = 0; round < perThread; round++) {
        for (int t = 0; t < threads; t++)
          require(fixture.store.keep(value("slot" + t), fixture.deadline(until)), "Missing release slot");
        var due = fixture.clock.instant().plusSeconds(REAP_INTERVAL_SECONDS);
        require(fixture.store.keep(value("expires"), due), "Could not set up expiry");
        require(fixture.store.retainedCount() == LIMIT, "Round did not reach capacity");
        maxPending.accumulateAndGet(fixture.tasks.size(), Math::max);
        rendezvous(barrier, deadline);
        rendezvous(barrier, deadline);
        fixture.clock.advance(Duration.ofSeconds(REAP_INTERVAL_SECONDS));
        var task = fixture.tasks.remove();
        long start = System.nanoTime();
        task.task().run();
        reap.add(System.nanoTime() - start);
        maxPending.accumulateAndGet(fixture.tasks.size(), Math::max);
        rendezvous(barrier, deadline);
      }
      rendezvous(barrier, deadline);
    }, errors);
    var participants = new ArrayList<>(workers);
    participants.add(reaper);
    participants.forEach(Thread::start);
    joinUntil(participants, deadline);
    boolean timedOut = participants.stream().anyMatch(Thread::isAlive);
    var deadlocked = ManagementFactory.getThreadMXBean().findDeadlockedThreads();
    if (timedOut) participants.forEach(Thread::interrupt);
    var survivors = participants.stream().filter(Thread::isAlive).map(Thread::getName).toList();

    var out = new LinkedHashMap<String, Object>();
    out.put("threads", threads);
    out.put("opsPerThread", perThread);
    out.put("timedOut", timedOut);
    out.put("liveThreads", survivors);
    out.put("deadlock", deadlocked != null);
    out.put("errors", List.copyOf(errors));
    out.put("maxRetained", peak.get());
    out.put("maxPending", maxPending.get());
    out.put("reaperEnded", !reaper.isAlive());
    out.put("workersEnded", workers.stream().noneMatch(Thread::isAlive));
    out.put("expiryByPath", expiry.counts());
    out.put("contentionWitness", contentionWitness());
    if (!timedOut) {
      out.put("workers", traces.stream().map(WorkerTrace::counts).toList());
      out.put("atLimit", stats(nanos(traces.stream().flatMap(trace -> trace.atLimit.stream()))));
      out.put("admit", stats(nanos(traces.stream().flatMap(trace -> trace.admit.stream()))));
      out.put("state", stats(nanos(traces.stream().flatMap(trace -> trace.state.stream()))));
      out.put("release", stats(nanos(traces.stream().flatMap(trace -> trace.release.stream()))));
      out.put("reap", stats(nanos(reap.stream())));
      out.put("collisionWinners", collisionWinners.get());
      out.put("collisionLosers", collisionLosers.get());
    }
    if (!timedOut && errors.isEmpty()) {
      var refill = fixture.store.keep(value("refill"), fixture.deadline(until));
      out.put("reusedSlot", refill);
      fixture.clock.advance(Duration.ofSeconds(until));
      require(fixture.runOne(), "Missing final concurrency reservation");
      out.put("remaining", fixture.store.retainedCount());
      out.put("pending", fixture.tasks.size());
    }
    return out;
  }

  static List<Map<String, Object>> expiry() {
    var cases = new ArrayList<Map<String, Object>>();
    for (int deadlineSeconds : List.of(9, 10, 11)) {
      var trace = new ExpiryTrace();
      var fixture = new Fixture(null, trace);
      fixture.fill(1, deadlineSeconds);
      int maxPending = fixture.tasks.size();
      var releases = new ArrayList<Map<String, Long>>();
      while (!fixture.tasks.isEmpty()) {
        var next = fixture.tasks.element();
        var due = Duration.between(START, next.due()).toSeconds();
        require(due <= 20, "Expiry did not finish within two scheduled ticks");
        fixture.clock.advance(Duration.between(fixture.clock.instant(), next.due()));
        int before = fixture.store.retainedCount();
        long scheduled = trace.counts().get("scheduled");
        require(fixture.runOne(), "Missing logical expiry reservation");
        maxPending = Math.max(maxPending, fixture.tasks.size());
        releases.add(Map.of("due", due, "actual",
            Duration.between(START, fixture.clock.instant()).toSeconds(),
            "before", (long) before, "remaining", (long) fixture.store.retainedCount(),
            "pending", (long) fixture.tasks.size(), "scheduledRemoved",
            trace.counts().get("scheduled") - scheduled, "foregroundRemoved",
            (long) trace.counts().get("foreground")));
      }
      cases.add(Map.of("deadline", deadlineSeconds, "maxPending", maxPending, "runs", releases));
    }
    return cases;
  }

  static Map<String, Object> manifest(Path disk) throws IOException {
    var entries = new TreeMap<String, Object>();
    long bytes = 0;
    int files = 0;
    try (var paths = Files.walk(disk)) {
      for (var path : paths.toList()) {
        if (path.equals(disk)) continue;
        var name = disk.relativize(path).toString().replace('\\', '/');
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
          entries.put(name, Map.of("kind", "directory"));
        } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
          var content = Files.readAllBytes(path);
          entries.put(name, Map.of("kind", "file", "bytes", content.length, "sha256", sha256(content)));
          files++;
          bytes += content.length;
        } else {
          throw new IOException("Unexpected non-regular entry in synthetic fixture");
        }
      }
    }
    return Map.of("entries", entries, "bytes", bytes, "files", files);
  }

  static Map<String, Object> observeDisk(Path work, Path output, ConcurrentTask workload)
      throws Exception {
    var root = work.toRealPath();
    var processDirectory = Path.of("").toRealPath();
    var temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
    var home = Path.of(System.getProperty("user.home")).toRealPath();
    var destination = output.toAbsolutePath().getParent().toRealPath();
    require(root.equals(processDirectory) && root.equals(home) && temp.equals(root.resolve("tmp")),
        "Measurement must use the observed working, home and temporary directories");
    require(!destination.startsWith(root), "Evidence output must be outside measured storage");
    var before = manifest(root);
    workload.run();
    return Map.of(
        "workDir", ".", "javaTmpDir", "tmp", "jvmUserHome", ".", "evidenceAndFixturesOutside", true,
        "before", before, "after", manifest(root));
  }

  static void diskProbe(Path output, Path work, String fault) throws Exception {
    if ("rewrite".equals(fault)) Files.writeString(Path.of("existing.synthetic"), "abc");
    var report = observeDisk(work, output, () -> {
      switch (fault) {
        case "clean" -> {}
        case "cwd" -> Files.writeString(Path.of("unexpected.synthetic"), "x");
        case "temp" -> Files.writeString(Files.createTempFile("unexpected-", ".synthetic"), "x");
        case "rewrite" -> Files.writeString(Path.of("existing.synthetic"), "acb");
        default -> throw new IllegalArgumentException("Unknown disk probe");
      }
    });
    writeReport(output, Map.of("disk", report));
  }

  static Map<String, Boolean> selfCheck(Path work) throws IOException, InterruptedException {
    var fixture = new Fixture();
    boolean filled = fixture.fill(0, 8, 3600) == 8 && fixture.store.retainedCount() == 8;
    boolean duplicateRejected = false;
    try {
      fixture.fill(0, LIMIT - 8, 3600);
    } catch (IllegalStateException duplicate) {
      duplicateRejected = fixture.store.retainedCount() == 8;
    }
    boolean wrongCountRejected = false;
    try {
      heapPoint(LIMIT, LIMIT, -1, fixture.store::retainedCount);
    } catch (IllegalStateException wrongCount) {
      wrongCountRejected = fixture.store.retainedCount() == 8;
    }

    var disk = Files.createDirectory(work.resolve("manifest-self-check"));
    var file = Files.writeString(disk.resolve("synthetic.txt"), "abc");
    var before = manifest(disk);
    Files.writeString(file, "acb");
    var after = manifest(disk);
    boolean changedBytesDetected = before.get("files").equals(after.get("files"))
        && before.get("bytes").equals(after.get("bytes"))
        && !before.get("entries").equals(after.get("entries"));

    var errors = new ConcurrentLinkedQueue<String>();
    var failingReaper = concurrentThread("self-check-reaper",
        () -> { throw new IllegalStateException("Synthetic reaper fault"); }, errors);
    failingReaper.start();
    boolean threadFailureRecorded = failingReaper.join(Duration.ofSeconds(2))
        && errors.size() == 1 && errors.element().startsWith("self-check-reaper:");
    return Map.of("validFill", filled, "duplicateRejected", duplicateRejected,
        "wrongCountRejected", wrongCountRejected, "changedBytesDetected", changedBytesDetected,
        "threadFailureRecorded", threadFailureRecorded);
  }

  static String sha256(byte[] input) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  static final String JVM_ID = UUID.randomUUID().toString();

  static Map<String, Object> fresh(Path disk) throws IOException {
    var fixture = new Fixture();
    return Map.of("jvm", JVM_ID, "state", fixture.store.state("v0"),
        "noCandidate", fixture.store.candidate("v0") == null,
        "retained", fixture.store.retainedCount(), "disk", manifest(disk));
  }

  static void child(String mode, Path disk, Path marker) throws Exception {
    if ("inspect".equals(mode)) {
      Files.writeString(marker, json(fresh(disk)));
      return;
    }
    require("own".equals(mode), "Unknown child mode");
    var fixture = new Fixture();
    fixture.fill(LIMIT, 3600);
    var owned = Files.createDirectory(disk.resolve("owned"));
    var data = Files.writeString(owned.resolve("synthetic.txt"), "synthetic boot residue");
    var staged = marker.resolveSibling("old-ready-staging");
    Files.writeString(staged, JVM_ID + ":" + fixture.store.retainedCount());
    Files.move(staged, marker);
    // A clean parent handshake lets this boot remove its own synthetic directory.
    require(System.in.read() == 1, "No normal shutdown request");
    Reference.reachabilityFence(fixture);
    Files.delete(data);
    Files.delete(owned);
  }

  static Process childProcess(String mode, Path disk, Path marker) throws IOException {
    var executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
    var java = Path.of(System.getProperty("java.home"), "bin", executable).toString();
    var arguments = new ArrayList<>(ManagementFactory.getRuntimeMXBean().getInputArguments());
    arguments.addAll(List.of("-cp", System.getProperty("java.class.path"), Retention760.class.getName(),
        "--child", mode, disk.toString(), marker.toString()));
    var argfile = marker.resolveSibling(marker.getFileName() + ".args");
    Files.write(argfile, arguments.stream()
        .map(arg -> "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"") + "\"").toList());
    return new ProcessBuilder(java, "@" + argfile).redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.INHERIT).start();
  }

  static int exit(Process child) throws InterruptedException {
    require(child.waitFor(30, TimeUnit.SECONDS), "Child did not terminate within deadline");
    return child.exitValue();
  }

  static void requireChildExit(Process child) throws InterruptedException {
    if (child.isAlive()) child.destroyForcibly();
    require(child.waitFor(5, TimeUnit.SECONDS), "Child exit could not be confirmed");
  }

  static String ready(Process old, Path ready) throws IOException, InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (old.isAlive() && System.nanoTime() < deadline) {
      if (Files.isRegularFile(ready)) {
        String content = Files.readString(ready);
        if (content.matches("[0-9a-f-]{36}:[0-9]+")) return content;
      }
      Thread.sleep(10);
    }
    throw new IllegalStateException("Old child did not report a ready heap");
  }

  static Map<String, Object> restartChild(Path root, boolean forced) throws Exception {
    Files.createDirectory(root);
    var disk = Files.createDirectory(root.resolve("disk"));
    var ready = root.resolve("old-ready");
    var result = root.resolve("new-result");
    var old = childProcess("own", disk, ready);
    String[] oldReport;
    int exit;
    Map<String, Object> oldManifest;
    try {
      oldReport = ready(old, ready).split(":");
      oldManifest = manifest(disk);
      if (forced) old.destroyForcibly();
      else {
        old.getOutputStream().write(1);
        old.getOutputStream().flush();
      }
      exit = exit(old);
    } finally {
      requireChildExit(old);
    }
    var before = manifest(disk);
    var next = childProcess("inspect", disk, result);
    int nextExit;
    try {
      nextExit = exit(next);
    } finally {
      requireChildExit(next);
    }
    require(nextExit == 0 && Files.isRegularFile(result), "New child did not report");
    // The child reports its own JVM identity and manifest. The parent records both exits.
    var observed = dev.mikoto2000.rei.storage.StorageDatabase.JSON.readValue(
        Files.readString(result), Map.class);
    return Map.of(
        "oldJvm", oldReport[0], "oldRetained", Integer.parseInt(oldReport[1]),
        "termination", forced ? "FORCED" : "NORMAL", "oldExit", exit,
        "newExit", nextExit, "beforeExit", oldManifest,
        "beforeNewJvm", before, "inNewJvm", observed, "afterNewJvm", manifest(disk));
  }

  static Map<String, Object> restart(Path base) throws Exception {
    var old = new Fixture();
    old.fill(LIMIT, 3600);
    var sameDisk = Files.createDirectory(base.resolve("same"));
    var same = Map.of("oldJvm", JVM_ID, "oldRetained", old.store.retainedCount(),
        "new", fresh(sameDisk));
    return Map.of(
        "sameJvm", same,
        "normalExit", restartChild(base.resolve("normal"), false),
        "forcedExit", restartChild(base.resolve("forced"), true));
  }

  static Map<String, Object> timeFailure(boolean wallClock) {
    var time = new Fixture();
    time.fill(1, 300);
    time.clock.advance(Duration.ofSeconds(300));
    var failingRead = wallClock ? time.clock.failRead : time.timeUnavailable;
    failingRead.set(true);
    require(time.runOne(), "Missing planned time fault");
    int failedReapRemaining = time.store.retainedCount();
    int retryPending = time.tasks.size();
    boolean available = true;
    try {
      time.store.candidate("v0");
    } catch (DateTimeException | IllegalStateException unavailable) {
      available = false;
    }
    boolean keptWithoutTime = time.store.keep(value("bad-clock"), time.deadline(400));
    failingRead.set(false);
    require(time.runOne(), "Missing time fault retry");
    return Map.of(
        "afterFailedReap", failedReapRemaining, "retryPending", retryPending,
        "authorizedDuringFault", available, "keptDuringFault", keptWithoutTime,
        "afterRecovery", time.store.retainedCount(), "pendingAfterRecovery", time.tasks.size());
  }

  static Map<String, Object> failure() {
    var rejected = new Fixture();
    rejected.reject.set(true);
    boolean keptWithoutFirst = rejected.store.keep(value("first"), rejected.deadline(300));
    int remainingWithoutFirst = rejected.store.retainedCount();
    rejected.reject.set(false);
    var original = value("existing");
    require(rejected.store.keep(original, rejected.deadline(300)), "Replacement offer refused");
    rejected.reject.set(true);
    require(rejected.runOne(), "Missing planned reservation fault");
    int remainingWithoutReschedule = rejected.store.retainedCount();
    int pendingWithoutReschedule = rejected.tasks.size();
    boolean keptDuringFailure = rejected.store.keep(value("new"), rejected.deadline(300));
    int remainingAfterOffer = rejected.store.retainedCount();
    rejected.reject.set(false);
    boolean oldSurvived = rejected.store.candidate("existing").value() == original;
    boolean failedVisible = rejected.store.candidate("new") != null;
    int restored = rejected.tasks.size();
    rejected.clock.advance(Duration.ofSeconds(300));
    require(rejected.runOne(), "Missing restored timer");
    var reservations = Map.ofEntries(
        Map.entry("acceptedWithoutFirstTimer", keptWithoutFirst),
        Map.entry("remainingWithoutFirstTimer", remainingWithoutFirst),
        Map.entry("remainingWithoutReschedule", remainingWithoutReschedule),
        Map.entry("pendingWithoutReschedule", pendingWithoutReschedule),
        Map.entry("acceptedDuringFailure", keptDuringFailure),
        Map.entry("remainingAfterFailedOffer", remainingAfterOffer),
        Map.entry("existingUnchanged", oldSurvived),
        Map.entry("failedOfferVisible", failedVisible),
        Map.entry("pendingAfterRestore", restored),
        Map.entry("afterRecovery", rejected.store.retainedCount()),
        Map.entry("pendingAfterRecovery", rejected.tasks.size()));
    return Map.of("clock", timeFailure(true), "ticker", timeFailure(false),
        "reservation", reservations);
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
    out.put("javaFeature", Runtime.version().feature());
    out.put("vmOptions", ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
        .filter(option -> !option.startsWith("-Djava.io.tmpdir=")
            && !option.startsWith("-Duser.home=")).toList());
    out.put("gc", ManagementFactory.getGarbageCollectorMXBeans().stream().map(bean -> bean.getName()).toList());
    out.put("processors", Runtime.getRuntime().availableProcessors());
    out.put("maxHeap", Runtime.getRuntime().maxMemory());
    out.put("limit", LIMIT);
    out.put("jvm", JVM_ID);
    out.put("at", Instant.now().toString());
    return out;
  }

  public static void main(String[] args) throws Exception {
    if (args.length == 4 && "--child".equals(args[0])) {
      child(args[1], Path.of(args[2]), Path.of(args[3]));
      return;
    }
    if (args.length == 2 && "--self-check".equals(args[0])) {
      var checks = selfCheck(Files.createDirectory(Path.of(args[1])));
      System.out.println(json(checks));
      require(checks.values().stream().allMatch(Boolean.TRUE::equals), "Harness self-check failed");
      return;
    }
    if (args.length == 4 && "--disk-probe".equals(args[2])) {
      diskProbe(Path.of(args[0]), Path.of(args[1]), args[3]);
      return;
    }
    require(args.length == 12, "Use the run760.py entry point");
    Path output = Path.of(args[0]);
    Path work = Path.of(args[1]);
    int samples = Integer.parseInt(args[2]);
    int cycles = Integer.parseInt(args[3]);
    int overload = Integer.parseInt(args[4]);
    int threads = Integer.parseInt(args[5]);
    int perThread = Integer.parseInt(args[6]);
    boolean controlFirst = Boolean.parseBoolean(args[7]);
    String runId = args[8];
    String system = args[9];
    int repeat = Integer.parseInt(args[10]);
    String trialId = args[11];
    require(runId.matches("[0-9a-f]{32}") && trialId.matches("[0-9a-f]{32}")
            && ("windows".equals(system) || "wsl2".equals(system)) && repeat > 0,
        "Invalid repetition identity");
    require(samples > 0 && cycles > 0 && overload >= LIMIT && perThread > 0, "Invalid scenario size");
    long start = System.nanoTime();
    Map<String, Object> report = new LinkedHashMap<>();
    report.put("producer", Map.of("runId", runId, "os", system, "repeat", repeat, "trialId", trialId));
    report.put("environment", environment());
    report.put("parameters", Map.of("samples", samples, "cycles", cycles, "overload", overload,
        "threads", threads, "perThread", perThread));
    report.put("disk", observeDisk(work, output, () -> {
      var fixtures = Files.createDirectory(output.toAbsolutePath().resolveSibling(
          output.getFileName() + ".fixtures"));
      report.put("selfCheck", selfCheck(fixtures));
      report.put("capacity", capacity(cycles, overload));
      report.put("memory", memory(controlFirst));
      report.put("timing", timing(samples, controlFirst));
      report.put("expiry", expiry());
      report.put("concurrency", concurrency(threads, perThread));
      report.put("restart", restart(Files.createDirectory(fixtures.resolve("restart"))));
      report.put("failure", failure());
    }));
    report.put("durationNs", System.nanoTime() - start);
    writeReport(output, report);
  }

  static void writeReport(Path output, Map<String, Object> report) throws IOException {
    Files.writeString(output, json(report) + "\n", java.nio.file.StandardOpenOption.CREATE_NEW);
  }
}
