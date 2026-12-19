package dev.mikoto2000.rei.autonomous;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.storage.SqliteAutonomousDraftStore;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

@Tag("integration")
class AutonomousPublishMenuCommandTest {
  @TempDir Path root;
  private SqliteAutonomousDraftStore store;
  private AutonomousDraft draft;
  private AutonomousCommand command;
  private final AtomicInteger sends = new AtomicInteger();

  @BeforeEach
  void prepare() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    var d = AutonomousActionProperties.Bluesky.defaults();
    store =
        new SqliteAutonomousDraftStore(
            new StorageDatabase(root),
            Clock.fixed(Instant.parse("2026-11-29T00:00:00Z"), ZoneOffset.UTC),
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
                    d.systemPrompt())));
    var claim =
        store
            .reserve("menu", AutonomousDraft.Trigger.MANUAL, "did:plc:example", "rei.example")
            .claim();
    draft = store.complete(claim, "選択した版の全文です。", "理由", List.of()).orElseThrow();
    var transport =
        new AutonomousPublicationTransport() {
          public void validate(String text) {}

          public Receipt send(
              AutonomousPostRecord record, java.util.function.BooleanSupplier allowed) {
            sends.incrementAndGet();
            return new Receipt(
                AutonomousPublicationStore.Outcome.PUBLISHED,
                record.uri(),
                "bafyreidfayvfuwqa7qlnopdjiqrxzs6blmoeu4rujcjtnci5beludirz2a",
                "");
          }
        };
    var publication = new AutonomousPublicationService(store, () -> true, transport);
    command =
        new AutonomousCommand(null, store, () -> null, () -> publication, () -> null, () -> null);
  }

  private int publish() {
    var out = new PrintWriter(new StringWriter());
    return new CommandLine(command).setOut(out).setErr(out).execute("publish");
  }

  @Test
  void shellCompositionConnectsTheRealKeyMenuAndPreservesEscapeCancellation() throws Exception {
    try (var context =
        new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
      context.register(
          dev.mikoto2000.rei.ui.shell.RootCommand.class,
          dev.mikoto2000.rei.core.autonomous.AutonomousPublicationMenu.class);
      context.refresh();
      for (var key : List.of("\033", "\r")) {
        try (var terminal =
            new org.jline.terminal.impl.DumbTerminal(
                new java.io.ByteArrayInputStream(new byte[0]),
                new java.io.ByteArrayOutputStream())) {
          terminal.setSize(org.jline.terminal.Size.of(100, 24));
          var reader = org.jline.reader.LineReaderBuilder.builder().terminal(terminal).build();
          var commands = new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"));
          commands.addSubcommand("autonomous", command);
          commands.setOut(new PrintWriter(new StringWriter()));
          reader.runMacro("/autonomous publish\r\n" + key);
          assertThat(reader.readLine("> ")).isEqualTo("/autonomous publish");
          context
              .getBean(dev.mikoto2000.rei.ui.shell.RootCommand.class)
              .configureInteractiveMenus(commands, reader);
          assertThat(
                  org.springframework.test.util.ReflectionTestUtils.getField(command, "draftMenu"))
              .isNotNull();
          assertThat(commands.execute("autonomous", "publish")).isZero();
          assertThat(sends.get()).isEqualTo(key.equals("\r") ? 1 : 0);
        }
      }
    }
  }

  @Test
  void enterPublishesOnlyTheSavedVersionPresentedInTheMenu() {
    command.setDraftMenu(items -> {
      assertThat(items).containsExactly(draft);
      return Optional.of(items.getFirst().id());
    });
    assertThat(publish()).isZero();
    assertThat(sends.get()).isOne();
    assertThat(store.get(draft.id()).state()).isEqualTo(AutonomousDraft.State.PUBLISHED);
  }

  @Test
  void escapeDoesNotApproveOrSendTheHighlightedDraft() {
    command.setDraftMenu(items -> Optional.empty());
    assertThat(publish()).isZero();
    assertThat(sends.get()).isZero();
    assertThat(store.get(draft.id())).isEqualTo(draft);
  }

  @Test
  void anEditDuringSelectionRequiresReviewAgainAndNeverSendsTheNewText() {
    command.setDraftMenu(items -> {
      store.edit(draft.id(), 1, "別の画面で編集した本文");
      return Optional.of(draft.id());
    });
    assertThat(publish()).isEqualTo(2);
    assertThat(sends.get()).isZero();
    assertThat(store.get(draft.id()).approval()).isNull();
  }

  @Test
  void noInteractiveMenuNeverChoosesTheFirstDraft() {
    assertThat(publish()).isEqualTo(2);
    assertThat(sends.get()).isZero();
  }
}
