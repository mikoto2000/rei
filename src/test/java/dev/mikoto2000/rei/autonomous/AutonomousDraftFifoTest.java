package dev.mikoto2000.rei.autonomous;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.storage.SqliteAutonomousDraftStore;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("integration")
class AutonomousDraftFifoTest {
  @TempDir Path root;
  private final MutableClock clock = new MutableClock();
  private StorageDatabase database;
  private int sequence;
  private Duration step = Duration.ofSeconds(1);

  @BeforeEach
  void prepare() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    database = new StorageDatabase(root);
  }

  private SqliteAutonomousDraftStore store(int pending) {
    return store(pending, 50, Duration.ofNanos(1));
  }

  private SqliteAutonomousDraftStore store(int pending, int daily, Duration cooldown) {
    var defaults = AutonomousActionProperties.Bluesky.defaults();
    return new SqliteAutonomousDraftStore(
        database,
        clock,
        new AutonomousActionProperties(
            true,
            new AutonomousActionProperties.Bluesky(
                true,
                defaults.cron(),
                "UTC",
                daily,
                pending,
                cooldown,
                Duration.ofDays(7),
                3,
                Duration.ofSeconds(1),
                defaults.systemPrompt())));
  }

  private AutonomousDraftStore.Consideration reserve(SqliteAutonomousDraftStore store) {
    clock.instant = clock.instant.plus(step);
    sequence++;
    return store.reserve(
        "fifo-" + sequence,
        sequence % 2 == 0 ? AutonomousDraft.Trigger.SCHEDULED : AutonomousDraft.Trigger.MANUAL,
        "did:plc:example",
        "rei.example");
  }

  private AutonomousDraftStore.Claim claim(SqliteAutonomousDraftStore store) {
    var reservation = reserve(store);
    assertThat(reservation.decision().shouldConsider())
        .as(reservation.decision().reason())
        .isTrue();
    return reservation.claim();
  }

  private AutonomousDraft save(SqliteAutonomousDraftStore store, String text) {
    return store.complete(claim(store), text, "reason", List.of()).orElseThrow();
  }

  private List<String> pending(SqliteAutonomousDraftStore store) {
    return store.list(200).stream()
        .filter(d -> d.state() == AutonomousDraft.State.PENDING_REVIEW)
        .map(AutonomousDraft::id)
        .toList();
  }

  @Test
  void aSuccessfulNewDraftReplacesOnlyTheOldestAndInvalidatesOldReview() {
    var store = store(2);
    var oldest = save(store, "oldest");
    var second = save(store, "second");
    var oldNotice =
        store.pendingNotices(20).stream()
            .filter(notice -> notice.draftId().equals(oldest.id()))
            .findFirst()
            .orElseThrow();
    var reserved = claim(store);
    assertThat(pending(store)).containsExactlyInAnyOrder(oldest.id(), second.id());
    var newest = store.complete(reserved, "newest", "reason", List.of()).orElseThrow();
    assertThat(pending(store)).containsExactlyInAnyOrder(second.id(), newest.id());
    var removed = store.get(oldest.id());
    assertThat(removed.state()).isEqualTo(AutonomousDraft.State.REJECTED);
    assertThat(removed.rejectionReason()).contains("FIFO");
    assertThat(removed.rejectionReasonPublic()).isFalse();
    assertThat(removed.approval()).isNull();
    assertThat(removed.publication()).isNull();
    assertThat(store.revisions(oldest.id())).containsExactly(oldest.content());
    assertThat(store.noticeDelivered(oldNotice)).isFalse();
    assertThat(store.pendingNotices(20))
        .anyMatch(n -> n.draftId().equals(oldest.id()) && !n.reviewRequired());
    assertThatThrownBy(() -> store.beginPublication(oldest.id(), 1, "shell"))
        .isInstanceOf(AutonomousConflictException.class);
    assertThatThrownBy(() -> store.complete(reserved, "repeated", "", List.of()))
        .isInstanceOf(AutonomousConflictException.class);
    assertThat(pending(store)).containsExactlyInAnyOrder(second.id(), newest.id());
  }

  @Test
  void skippedFailedOrInvalidGenerationNeverDiscardsTheExistingDraft() {
    var store = store(1);
    var old = save(store, "keep");
    store.skip(claim(store), "no_story");
    assertThat(store.get(old.id())).isEqualTo(old);
    store.fail(claim(store));
    assertThat(store.get(old.id())).isEqualTo(old);
    var invalid = claim(store);
    assertThatThrownBy(() -> store.complete(invalid, "", "", List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    store.fail(invalid);
    assertThat(store.get(old.id())).isEqualTo(old);
    assertThat(pending(store)).containsExactly(old.id());
  }

  @Test
  void aProposalDuplicatingAPublicationNeverEvictsThePendingDraft() {
    var store = store(1);
    var published = save(store, "already published");
    var publication = store.beginPublication(published.id(), 1, "shell");
    store.finishPublication(
        publication,
        AutonomousPublicationStore.Outcome.PUBLISHED,
        publication.record().uri(),
        "bafyreidfayvfuwqa7qlnopdjiqrxzs6blmoeu4rujcjtnci5beludirz2a",
        "fixture");
    var pending = save(store, "keep this proposal");
    assertThat(store.complete(claim(store), published.content().text(), "reason", List.of()))
        .isEmpty();
    assertThat(store.get(pending.id())).isEqualTo(pending);
    assertThat(pending(store)).containsExactly(pending.id());
    assertThat(store.get(published.id()).state()).isEqualTo(AutonomousDraft.State.PUBLISHED);
  }

  @Test
  void restartWithALowerCapacityRetainsOnlyTheNewestPendingDrafts() {
    var original = store(3);
    var first = save(original, "first");
    var second = save(original, "second");
    var third = save(original, "third");
    var restarted = store(1);
    var newest = save(restarted, "newest");
    assertThat(pending(restarted)).containsExactly(newest.id());
    for (var old : List.of(first, second, third))
      assertThat(restarted.get(old.id()).state()).isEqualTo(AutonomousDraft.State.REJECTED);
  }

  @Test
  void insertionOrderBreaksTimestampTiesAndEditingDoesNotRefreshFifoAge() {
    step = Duration.ofNanos(1);
    var store = store(2);
    var first = save(store, "first");
    var second = save(store, "second");
    assertThat(first.createdAt().toEpochMilli()).isEqualTo(second.createdAt().toEpochMilli());
    store.edit(first.id(), 1, "edited first");
    var newest = save(store, "newest");
    assertThat(pending(store)).containsExactlyInAnyOrder(second.id(), newest.id());
    assertThat(store.get(first.id()).content().text()).isEqualTo("edited first");
    assertThat(store.get(first.id()).state()).isEqualTo(AutonomousDraft.State.REJECTED);
  }

  @ParameterizedTest
  @ValueSource(strings = {"PUBLISHING", "PUBLISHED", "UNKNOWN", "FAILED"})
  void publicationRecordsAndInFlightClaimsAreNeverEvicted(String state) {
    var store = store(1);
    var protectedDraft = save(store, "protected");
    var publication = store.beginPublication(protectedDraft.id(), 1, "shell");
    if (!state.equals("PUBLISHING"))
      store.finishPublication(
          publication,
          AutonomousPublicationStore.Outcome.valueOf(state),
          publication.record().uri(),
          "bafyreidfayvfuwqa7qlnopdjiqrxzs6blmoeu4rujcjtnci5beludirz2a",
          "fixture");
    var snapshot = store.get(protectedDraft.id());
    var victim = save(store, "victim");
    var newest = save(store, "newest");
    assertThat(pending(store)).containsExactly(newest.id());
    assertThat(store.get(victim.id()).state()).isEqualTo(AutonomousDraft.State.REJECTED);
    assertThat(store.get(protectedDraft.id())).isEqualTo(snapshot);
    assertThat(store.publicationRecord(protectedDraft.id())).contains(publication.record());
    if (state.equals("PUBLISHING"))
      assertThat(
              store
                  .finishPublication(
                      publication,
                      AutonomousPublicationStore.Outcome.UNKNOWN,
                      null,
                      null,
                      "fixture")
                  .state())
          .isEqualTo(AutonomousDraft.State.UNKNOWN);
  }

  @Test
  void failedInsertionRollsBackEvictionAndItsNotificationAndAudit() {
    var store = store(1);
    var old = save(store, "keep");
    var notices = store.pendingNotices(20);
    var reserved = claim(store);
    database.transaction(db -> {
      try (var statement = db.createStatement()) {
        statement.execute(
            "CREATE TRIGGER fail_fifo_insert BEFORE INSERT ON autonomous_drafts BEGIN SELECT RAISE(ABORT,'fixture'); END");
      }
      return null;
    });
    assertThatThrownBy(() -> store.complete(reserved, "newest", "", List.of()))
        .isInstanceOf(RuntimeException.class);
    assertThat(store.get(old.id())).isEqualTo(old);
    assertThat(store.pendingNotices(20)).isEqualTo(notices);
    int evictions =
        database.read(db -> {
          try (var query = db.createStatement();
              var rows =
                  query.executeQuery(
                      "SELECT COUNT(*) FROM autonomous_audit WHERE reason_code='fifo_evicted'")) {
            rows.next();
            return rows.getInt(1);
          }
        });
    assertThat(evictions).isZero();
    store.fail(reserved);
  }

  @Test
  void fullQueuesStillRespectDailyLimitsAndCooldownWithoutEviction() {
    var limited = store(1, 1, Duration.ofNanos(1));
    var old = save(limited, "keep");
    assertThat(reserve(limited).decision().reason()).isEqualTo("daily_limit");
    var cooling = store(1, 50, Duration.ofHours(1));
    assertThat(reserve(cooling).decision().reason()).isEqualTo("cooldown");
    assertThat(limited.get(old.id())).isEqualTo(old);
  }

  private static final class MutableClock extends Clock {
    private Instant instant = Instant.parse("2026-11-29T00:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return Clock.fixed(instant, zone);
    }

    @Override
    public Instant instant() {
      return instant;
    }
  }
}
