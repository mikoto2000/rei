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
      synchronized (lock) {
        requireLiveLocked();
      }
    }

    private void requireLiveLocked() {
      if (!sampleLocked().isBefore(until))
        throw new DelegationProblem(DelegationProblem.Code.PROFILE_REVOKED);
    }

    Instant restrict(Instant deadline) {
      synchronized (lock) {
        if (deadline.isBefore(until)) until = deadline;
        requireLiveLocked();
        return until;
      }
    }

    void invalidate() {
      synchronized (lock) {
        until = Instant.MIN;
      }
    }
  }

  private final Object lock = new Object();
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
  Instant wallTime() {
    synchronized (lock) {
      return wallTimeLocked();
    }
  }

  private Instant wallTimeLocked() {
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

  private Instant sampleLocked() {
    wallTimeLocked();
    return observed;
  }

  private Instant sweepLocked() {
    var now = sampleLocked();
    entries.values().removeIf(entry -> !now.isBefore(entry.until));
    return now;
  }

  private static Runnable timer(WeakReference<CopilotRetention> owner) {
    return () -> {
      var registry = owner.get();
      if (registry != null) registry.reap();
    };
  }

  private void scheduleLocked() {
    if (!scheduled && !entries.isEmpty()) {
      delayed.execute(timer(new WeakReference<>(this)));
      scheduled = true;
    }
  }

  private void reap() {
    synchronized (lock) {
      scheduled = false;
      try {
        sweepLocked();
      } catch (RuntimeException unavailable) {
        // Keep references on a failed read. Foreground checks still require a fresh time sample.
        System.getLogger(CopilotRetention.class.getName())
            .log(System.Logger.Level.WARNING, "Copilot continuation cleanup deferred");
      } finally {
        scheduleLocked();
      }
    }
  }

  boolean keep(CopilotContinuation value, Instant until) {
    synchronized (lock) {
      var now = sweepLocked();
      String id = value.original().id();
      if (!now.isBefore(until) || entries.size() >= LIMIT || entries.containsKey(id)) return false;
      entries.put(id, new Entry(value, until));
      scheduleLocked();
      return true;
    }
  }

  int size() {
    synchronized (lock) {
      sweepLocked();
      return entries.size();
    }
  }

  String state(String id) {
    synchronized (lock) {
      sweepLocked();
      var entry = entries.get(id);
      return entry == null ? "NOT_RETAINED" : entry.phase.name();
    }
  }

  private Entry findLocked(String id, Phase phase) {
    sweepLocked();
    var entry = entries.get(id);
    return entry != null && entry.phase == phase ? entry : null;
  }

  Entry candidate(String id) {
    synchronized (lock) {
      return findLocked(id, Phase.CANDIDATE);
    }
  }

  Entry waiting(String id) {
    synchronized (lock) {
      return findLocked(id, Phase.BOUND);
    }
  }

  void begin(String id, Entry expected) {
    synchronized (lock) {
      if (expected == null || findLocked(id, Phase.CANDIDATE) != expected)
        throw new DelegationProblem(DelegationProblem.Code.CONFLICT);
      expected.phase = Phase.PREPARING;
    }
  }

  void bind(String id, Entry expected, String plan) {
    synchronized (lock) {
      if (expected == null
          || findLocked(id, Phase.PREPARING) != expected
          || entries.containsKey(plan))
        throw new DelegationProblem(DelegationProblem.Code.CONFLICT);
      entries.remove(id);
      expected.phase = Phase.BOUND;
      entries.put(plan, expected);
    }
  }

  void release(String id, Entry expected) {
    synchronized (lock) {
      entries.remove(id, expected);
    }
  }
}
