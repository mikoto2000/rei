package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.lang.ref.WeakReference;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** One boot's optional resume references. No ledger, SDK or approval work under this monitor. */
final class CopilotRetention {
  static final int LIMIT = 64;

  private enum Phase {
    CANDIDATE,
    PREPARING,
    BOUND
  }

  final class Entry {
    private final CopilotContinuation value;
    private Instant until;
    private Phase phase = Phase.CANDIDATE;

    private Entry(CopilotContinuation value, Instant until) {
      this.value = value;
      this.until = until;
    }

    CopilotContinuation value() {
      return value;
    }

    // An already borrowed reference must obey the same deadline after unlinking.
    void requireLive() {
      synchronized (CopilotRetention.this) {
        if (!sample().isBefore(until))
          throw new DelegationProblem(DelegationProblem.Code.PROFILE_REVOKED);
      }
    }

    Instant restrict(Instant deadline) {
      synchronized (CopilotRetention.this) {
        if (deadline.isBefore(until)) until = deadline;
        requireLive();
        return until;
      }
    }

    void invalidate() {
      synchronized (CopilotRetention.this) {
        until = Instant.MIN;
      }
    }
  }

  private final Clock clock;
  private final LongSupplier ticker;
  private final Executor delayed;
  private final Map<String, Entry> entries = new HashMap<>();
  private long tick;
  private Instant observed;
  private boolean scheduled;

  CopilotRetention(Clock clock) {
    this(clock, System::nanoTime, CompletableFuture.delayedExecutor(10, TimeUnit.SECONDS));
  }

  CopilotRetention(Clock clock, LongSupplier ticker, Executor delayed) {
    this.clock = clock;
    this.ticker = ticker;
    this.delayed = delayed;
  }

  /** Wall time may advance the effective clock but cannot return time already spent. */
  synchronized Instant wallTime() {
    var actual = clock.instant();
    var wall = actual;
    long next = ticker.getAsLong();
    if (observed != null) {
      var floor = observed.plusNanos(Math.max(0L, next - tick));
      if (floor.isAfter(wall)) wall = floor;
    }
    tick = next;
    observed = wall;
    return actual;
  }

  private synchronized Instant sample() {
    wallTime();
    return observed;
  }

  private Instant sweep() {
    var now = sample();
    entries.values().removeIf(entry -> !now.isBefore(entry.until));
    return now;
  }

  private static Runnable timer(WeakReference<CopilotRetention> owner) {
    return () -> {
      var registry = owner.get();
      if (registry != null) registry.reap();
    };
  }

  private void schedule() {
    if (!scheduled && !entries.isEmpty()) {
      delayed.execute(timer(new WeakReference<>(this)));
      scheduled = true;
    }
  }

  private synchronized void reap() {
    scheduled = false;
    try {
      sweep();
    } catch (RuntimeException unavailable) {
      // Keep references on a failed read. Foreground checks still require a fresh time sample.
      System.getLogger(CopilotRetention.class.getName())
          .log(System.Logger.Level.WARNING, "Copilot continuation cleanup deferred");
    } finally {
      schedule();
    }
  }

  synchronized boolean keep(CopilotContinuation value, Instant until) {
    var now = sweep();
    String id = value.original().id();
    if (!now.isBefore(until) || entries.size() >= LIMIT || entries.containsKey(id)) return false;
    entries.put(id, new Entry(value, until));
    schedule();
    return true;
  }

  synchronized int size() {
    sweep();
    return entries.size();
  }

  synchronized String state(String id) {
    sweep();
    var entry = entries.get(id);
    return entry == null ? "NOT_RETAINED" : entry.phase.name();
  }

  private Entry find(String id, Phase phase) {
    sweep();
    var entry = entries.get(id);
    return entry != null && entry.phase == phase ? entry : null;
  }

  synchronized Entry candidate(String id) {
    return find(id, Phase.CANDIDATE);
  }

  synchronized Entry waiting(String id) {
    return find(id, Phase.BOUND);
  }

  synchronized void begin(String id, Entry expected) {
    if (expected == null || candidate(id) != expected)
      throw new DelegationProblem(DelegationProblem.Code.CONFLICT);
    expected.phase = Phase.PREPARING;
  }

  synchronized void bind(String id, Entry expected, String plan) {
    if (expected == null || find(id, Phase.PREPARING) != expected || entries.containsKey(plan))
      throw new DelegationProblem(DelegationProblem.Code.CONFLICT);
    entries.remove(id);
    expected.phase = Phase.BOUND;
    entries.put(plan, expected);
  }

  synchronized void release(String id, Entry expected) {
    entries.remove(id, expected);
  }
}
