package dev.mikoto2000.rei.autonomous;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.storage.SqliteAutonomousDraftStore;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.tool.annotation.Tool;

@Tag("integration")
class AutonomousDraftToolsTest {
  @TempDir Path root;
  private SqliteAutonomousDraftStore store;
  private AutonomousDraftTools tools;

  @BeforeEach
  void prepare() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    var d = AutonomousActionProperties.Bluesky.defaults();
    var settings =
        new AutonomousActionProperties(
            true,
            new AutonomousActionProperties.Bluesky(
                true,
                d.cron(),
                d.zone(),
                1,
                1,
                d.cooldown(),
                d.draftExpiration(),
                d.maxRegenerations(),
                d.regenerationCooldown(),
                d.systemPrompt()));
    store =
        new SqliteAutonomousDraftStore(
            new StorageDatabase(root),
            Clock.fixed(Instant.parse("2026-11-29T00:00:00Z"), ZoneOffset.UTC),
            settings);
    tools =
        new AutonomousDraftTools(
            store, () -> new AutonomousDraft.Target("did:plc:example", "rei.example"));
  }

  @Test
  void savesOrdinaryConversationOutputAsAnUnapprovedReviewDraftWithNotice() {
    var result = tools.saveBlueskyDraft("試行錯誤の中で小さな発見があった日でした。", "会話を抽象化した感想");
    assertThat(result).isNotNull();
    assertThat(result.status()).isEqualTo("DRAFT_CREATED");
    var draft = result.draft();
    assertThat(draft.content().text()).isEqualTo("試行錯誤の中で小さな発見があった日でした。");
    assertThat(draft.state()).isEqualTo(AutonomousDraft.State.PENDING_REVIEW);
    assertThat(draft.approval()).isNull();
    assertThat(draft.publication()).isNull();
    assertThat(draft.content().sourceIds()).isEmpty();
    assertThat(store.get(draft.id())).isEqualTo(draft);
    assertThat(store.pendingNotices(20)).hasSize(1);
  }

  @Test
  void toolSavesShareTheDurableGenerationAndPendingLimits() {
    tools.saveBlueskyDraft("最初の案", "感想");
    var second = tools.saveBlueskyDraft("次の案", "感想");
    assertThat(second).isNotNull();
    assertThat(second.status()).isEqualTo("SKIPPED");
    assertThat(store.list(20)).hasSize(1);
  }

  @Test
  void malformedTextDoesNotConsumeAReservationOrCreateADraft() {
    assertThatThrownBy(() -> tools.saveBlueskyDraft("", "理由"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(store.list(20)).isEmpty();
    assertThat(store.considerations(20)).isEmpty();
  }

  @Test
  void publicationApprovalAndPermissionChangesAreNeverConversationTools() {
    var names =
        Arrays.stream(AutonomousDraftTools.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(Tool.class))
            .map(method -> method.getAnnotation(Tool.class).name())
            .toList();
    assertThat(names).containsExactly("saveBlueskyDraft");
  }
}
