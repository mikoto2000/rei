package dev.mikoto2000.rei.delegationplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.copilot.CopilotHistory;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.testsupport.AdjustableClock;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class CopilotRetentionTest {
  private static final Instant END = Instant.EPOCH.plusSeconds(300);
  private final AdjustableClock clock = new AdjustableClock(Instant.EPOCH);
  private final AtomicLong ticks = new AtomicLong();
  private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
  private final CopilotRetention store = new CopilotRetention(clock, ticks::get, tasks::add);

  private static CopilotContinuation value(String id) {
    return new CopilotContinuation(
        new SqliteDelegationLedger.Attempt(
            id, "digest", SqliteDelegationLedger.State.COMPLETE, List.of()),
        Map.of("session", "s" + id),
        new CopilotHistory(),
        new AtomicBoolean());
  }

  @Test
  void pendingAndPreparingUseTheSameLimitAsUnused() {
    for (int i = 0; i < 63; i++) assertThat(store.keep(value("p" + i), END)).isTrue();
    assertThat(store.size()).isEqualTo(63);
    var entry = store.candidate("p0");
    store.begin("p0", entry);
    assertThat(store.candidate("p0")).isNull();
    assertThat(store.keep(value("last"), END)).isTrue();
    assertThat(store.keep(value("extra"), END)).isFalse();
    store.bind("p0", entry, "next");
    assertThat(store.waiting("next")).isSameAs(entry);
    assertThat(store.keep(value("extra"), END)).isFalse();
    assertThat(store.candidate("last")).isNotNull();
    assertThat(store.size()).isEqualTo(64);
    store.release("next", entry);
    assertThat(store.keep(value("extra"), END)).isTrue();
    assertThat(tasks).hasSize(1);
  }

  @Test
  void wallAndElapsedTimeAreIrreversibleEvenWhenEmpty() {
    store.keep(value("first"), END);
    clock.advance(Duration.ofSeconds(299));
    var held = store.candidate("first");
    assertThat(held).isNotNull();
    clock.advance(Duration.ofSeconds(-290));
    ticks.addAndGet(999999999);
    held.requireLive();
    ticks.incrementAndGet();
    assertThatThrownBy(held::requireLive).isInstanceOf(DelegationProblem.class);
    tasks.remove().run();
    assertThat(tasks).isEmpty();
    assertThat(store.size()).isZero();
    assertThat(held.value().session()).isEqualTo("sfirst");
    assertThat(store.keep(value("another"), END)).isFalse();
    clock.advance(Duration.ofSeconds(300));
    assertThat(store.keep(value("late"), END)).isFalse();
  }

  @Test
  void idleSweepLeavesOnlyUnexpiredReferences() {
    store.keep(value("a"), END.minusSeconds(1));
    store.keep(value("b"), END);
    var saved = store.candidate("a");
    store.begin("a", saved);
    clock.advance(Duration.ofSeconds(299));
    tasks.remove().run();
    assertThat(tasks).hasSize(1);
    assertThatThrownBy(() -> store.bind("a", saved, "bad")).isInstanceOf(DelegationProblem.class);
    assertThat(store.size()).isOne();
    clock.advance(Duration.ofSeconds(1));
    tasks.remove().run();
    assertThat(tasks).isEmpty();
    assertThat(store.size()).isZero();
  }

  @Test
  void failedSweepKeepsEvidenceAndRetriesWithoutRelyingOnNewAdmission() {
    var broken = new AtomicBoolean();
    var registry =
        new CopilotRetention(
            clock,
            () -> {
              if (broken.get()) throw new IllegalStateException("injected");
              return ticks.get();
            },
            tasks::add);
    var copy = value("a");
    registry.keep(copy, END);
    broken.set(true);
    tasks.remove().run();
    assertThat(tasks).hasSize(1);
    assertThatThrownBy(() -> registry.candidate("a")).isInstanceOf(IllegalStateException.class);
    broken.set(false);
    assertThat(registry.candidate("a").value()).isSameAs(copy);
    clock.advance(Duration.ofSeconds(300));
    tasks.remove().run();
    assertThat(tasks).isEmpty();
    assertThat(registry.size()).isZero();
    assertThat(copy.session()).isEqualTo("sa");
  }

  @Test
  void rejectedReservationRollsBackOnlyTheNewOfferAndCanRetry() {
    var reject = new AtomicBoolean(true);
    var registry =
        new CopilotRetention(
            clock,
            ticks::get,
            task -> {
              if (reject.get()) throw new RejectedExecutionException("injected");
              tasks.add(task);
            });
    assertThat(registry.keep(value("first"), END)).isFalse();
    assertThat(registry.size()).isZero();
    assertThat(tasks).isEmpty();

    reject.set(false);
    var existing = value("existing");
    assertThat(registry.keep(existing, END)).isTrue();
    reject.set(true);
    tasks.remove().run();
    assertThat(tasks).isEmpty();
    assertThat(registry.keep(value("next"), END)).isFalse();
    assertThat(registry.size()).isOne();
    assertThat(registry.candidate("existing").value()).isSameAs(existing);
    assertThat(registry.candidate("next")).isNull();

    reject.set(false);
    assertThat(registry.candidate("existing").value()).isSameAs(existing);
    assertThat(tasks).hasSize(1);
    clock.advance(Duration.ofSeconds(300));
    tasks.remove().run();
    assertThat(registry.size()).isZero();
    assertThat(tasks).isEmpty();
  }

  @Test
  void unavailableTimeRejectsOnlyTheOptionalOfferAndForegroundStillFailsClosed() {
    var broken = new AtomicBoolean();
    var registry =
        new CopilotRetention(
            clock,
            () -> {
              if (broken.get()) throw new IllegalStateException("injected");
              return ticks.get();
            },
            tasks::add);
    var existing = value("existing");
    assertThat(registry.keep(existing, END)).isTrue();
    broken.set(true);
    assertThat(registry.keep(value("next"), END)).isFalse();
    assertThatThrownBy(() -> registry.candidate("existing"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(tasks).hasSize(1);
    broken.set(false);
    assertThat(registry.candidate("existing").value()).isSameAs(existing);
    assertThat(registry.candidate("next")).isNull();
  }

  @Test
  void optionalOfferDoesNotConvertCancellationOrProtectionDiagnostics() {
    var cancellation = new CancellationException("injected");
    var revoked = new DelegationProblem(DelegationProblem.Code.PROFILE_REVOKED);
    var unsupported = new UnsupportedOperationException("injected");
    for (var failure :
        List.of(cancellation, revoked, new IllegalStateException(revoked), unsupported)) {
      var registry =
          new CopilotRetention(
              clock,
              () -> {
                throw failure;
              },
              tasks::add);
      assertThatThrownBy(() -> registry.keep(value("a"), END)).isSameAs(failure);
      assertThat(tasks).isEmpty();
    }
  }

  @Test
  void simultaneousOffersHaveOneWinnerAndAnExpiredBorrowCannotPublish() throws Exception {
    store.keep(value("a"), END);
    var held = store.candidate("a");
    var ready = new CountDownLatch(2);
    var start = new CountDownLatch(1);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      java.util.concurrent.Callable<Boolean> reserve =
          () -> {
            ready.countDown();
            assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
            try {
              store.begin("a", held);
              return true;
            } catch (DelegationProblem lost) {
              return false;
            }
          };
      var one = pool.submit(reserve);
      var two = pool.submit(reserve);
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      assertThat(one.get(5, TimeUnit.SECONDS)).isNotEqualTo(two.get(5, TimeUnit.SECONDS));
      clock.advance(Duration.ofMinutes(5));
      pool.submit(tasks.remove()).get(5, TimeUnit.SECONDS);
      assertThatThrownBy(() -> store.bind("a", held, "next")).isInstanceOf(DelegationProblem.class);
      assertThat(held.value().session()).isEqualTo("sa");
      assertThat(store.waiting("next")).isNull();
    }
  }

  @Test
  void consumedOrRestartedAuthorityCannotReturn() {
    var copy = value("a");
    store.keep(copy, END);
    var held = store.candidate("a");
    store.begin("a", held);
    store.bind("a", held, "n");
    held.value().claim();
    store.release("n", held);
    assertThat(store.candidate("a")).isNull();
    assertThat(store.waiting("n")).isNull();
    assertThatThrownBy(copy::claim).isInstanceOf(DelegationProblem.class);
    var fresh = new CopilotRetention(clock);
    assertThat(fresh.candidate("a")).isNull();
    assertThat(fresh.waiting("n")).isNull();
  }
}
