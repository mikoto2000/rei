package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.lang.ref.WeakReference;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;

/** One boot's optional resume references. No ledger, SDK or approval work under this monitor. */
final class CopilotRetention {
  static final int LIMIT = 64;
  static final int REAP_INTERVAL_SECONDS = 10;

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
  private final IntConsumer observeSize;
  private final ExpiryObserver observeExpiry;
  private final Map<String, Entry> entries = new HashMap<>();
  private long tick;
  private Instant observed;
  private boolean scheduled;

  CopilotRetention(Clock clock) {
    this(
        clock,
        System::nanoTime,
        CompletableFuture.delayedExecutor(REAP_INTERVAL_SECONDS, TimeUnit.SECONDS));
  }

  CopilotRetention(Clock clock, LongSupplier ticker, Executor delayed) {
    this(clock, ticker, delayed, null);
  }

  CopilotRetention(Clock clock, LongSupplier ticker, Executor delayed, IntConsumer observeSize) {
    this(clock, ticker, delayed, observeSize, null);
  }

  @FunctionalInterface
  interface ExpiryObserver {
    void removed(boolean reservation, int count);
  }

  CopilotRetention(
      Clock clock,
      LongSupplier ticker,
      Executor delayed,
      IntConsumer observeSize,
      ExpiryObserver observeExpiry) {
    this.clock = clock;
    this.ticker = ticker;
    this.delayed = delayed;
    this.observeSize = observeSize;
    this.observeExpiry = observeExpiry;
  }

  /** Wall time may advance the effective clock but cannot return time already spent. */
  Instant wallTime() {
    synchronized (lock) {
      return wallTimeLocked(false);
    }
  }

  private Instant wallTimeLocked(boolean optional) {
    Instant actual;
    long next;
    try {
      actual = clock.instant();
      next = ticker.getAsLong();
    } catch (DateTimeException unavailable) {
      if (optional && optionalFault(unavailable)) throw new TimeUnavailable(unavailable);
      throw unavailable;
    } catch (IllegalStateException unavailable) {
      if (optional && optionalFault(unavailable)) throw new TimeUnavailable(unavailable);
      throw unavailable;
    }
    var wall = actual;
    if (observed != null) {
      var floor = observed.plusNanos(Math.max(0L, next - tick));
      if (floor.isAfter(wall)) wall = floor;
    }
    tick = next;
    observed = wall;
    return actual;
  }

  private Instant sampleLocked() {
    wallTimeLocked(false);
    return observed;
  }

  private void sweepLocked() {
    removeExpiredLocked(sampleLocked(), false);
    scheduleLocked();
  }

  private void removeExpiredLocked(Instant now, boolean reservation) {
    int before = observeExpiry == null ? 0 : entries.size();
    entries.values().removeIf(entry -> !now.isBefore(entry.until));
    if (observeExpiry != null && entries.size() < before)
      observeExpiry.removed(reservation, before - entries.size());
  }

  private static final class TimeUnavailable extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    TimeUnavailable(RuntimeException cause) {
      super(cause);
    }
  }

  private static boolean optionalFault(RuntimeException failure) {
    if (Thread.currentThread().isInterrupted()) return false;
    Throwable cause = failure;
    for (int depth = 0; depth < 12 && cause != null; depth++, cause = cause.getCause()) {
      if (cause instanceof DelegationProblem
          || cause instanceof CancellationException
          || cause instanceof InterruptedException
          || cause instanceof Error) return false;
    }
    return cause == null;
  }

  private static Runnable timer(WeakReference<CopilotRetention> owner) {
    return () -> {
      var registry = owner.get();
      if (registry != null) registry.reap();
    };
  }

  private boolean scheduleLocked() {
    if (scheduled || entries.isEmpty()) return true;
    try {
      delayed.execute(timer(new WeakReference<>(this)));
    } catch (RejectedExecutionException unavailable) {
      if (!optionalFault(unavailable)) throw unavailable;
      System.getLogger(CopilotRetention.class.getName())
          .log(System.Logger.Level.WARNING, "Copilot continuation cleanup reservation rejected");
      return false;
    }
    scheduled = true;
    return true;
  }

  private void reap() {
    synchronized (lock) {
      scheduled = false;
      try {
        wallTimeLocked(true);
        removeExpiredLocked(observed, true);
      } catch (TimeUnavailable unavailable) {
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
      try {
        wallTimeLocked(true);
      } catch (TimeUnavailable unavailable) {
        System.getLogger(CopilotRetention.class.getName())
            .log(System.Logger.Level.WARNING, "Copilot continuation time unavailable");
        return false;
      }
      var now = observed;
      removeExpiredLocked(now, false);
      String id = value.original().id();
      if (!now.isBefore(until) || entries.size() >= LIMIT || entries.containsKey(id)) {
        scheduleLocked();
        return false;
      }
      entries.put(id, new Entry(value, until));
      boolean retained = false;
      try {
        if (observeSize != null) observeSize.accept(entries.size());
        retained = scheduleLocked();
        return retained;
      } finally {
        if (!retained) entries.remove(id);
      }
    }
  }

  int retainedCount() {
    synchronized (lock) {
      return entries.size();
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
