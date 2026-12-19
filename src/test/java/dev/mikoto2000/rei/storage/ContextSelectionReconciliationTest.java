package dev.mikoto2000.rei.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.conversation.ConversationTurnStore;
import dev.mikoto2000.rei.conversation.SqliteConversationTurnStore;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
class ContextSelectionReconciliationTest {
  @TempDir Path root;

  @Test
  void missingMiddleOrdinalIsDurableAndSurvivorsKeepTheirPhysicalPositions() throws Exception {
    seedTurns();
    downgradeAndDelete(1);
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var store = new SqliteConversationTurnStore(root);
      assertThat(store.readForContext("chat"))
          .extracting(t -> t.metadata().get(ConversationTurnStore.CONTEXT_ORDINAL))
          .containsExactly("0", "2");
      assertThat(store.read("chat"))
          .allMatch(t -> !t.metadata().containsKey(ConversationTurnStore.CONTEXT_ORDINAL));
      assertThat(audit("chat")).contains("MISSING_TURN_ORDINAL", "\"position\":4");
      assertThat(state("chat")).isEqualTo("PARTIAL:3");
      var db = new StorageDatabase(root);
      assertThatThrownBy(() ->
              db.commitContextSelection(
                  "chat", 0, 1, 9, "{}", "unused", "COMPLETE", java.util.Map.of(), () -> {}))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("source gap");
      assertThat(db.contextSelection("chat")).isNull();
    }
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      assertThat(audit("chat")).contains("MISSING_TURN_ORDINAL");
      assertThat(state("chat")).isEqualTo("PARTIAL:3");
    }
  }

  @Test
  void sameCountReorderingAfterMigrationCannotReuseTheOldCursor() throws Exception {
    seedTurns();
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      new StorageDatabase(root)
          .transaction(db -> {
            try (var q = db.createStatement()) {
              q.execute("UPDATE turns SET ordinal=10 WHERE ordinal=0");
              q.execute("UPDATE turns SET ordinal=0 WHERE ordinal=1");
              q.execute("UPDATE turns SET ordinal=1 WHERE ordinal=10");
            }
            return null;
          });
      assertThatThrownBy(() -> new SqliteConversationTurnStore(root).readForContext("chat"))
          .isInstanceOf(IllegalStateException.class)
          .hasStackTraceContaining("source identity changed");
      assertThat(new SqliteConversationTurnStore(root).read("chat")).hasSize(3);
    }
  }

  @Test
  void malformedLineUsesOrdinarySkipPolicyButConcreteGapIsNotCalledMalformedPayload()
      throws Exception {
    session();
    summary("chat/log", 10);
    var directory = Files.createDirectories(root.resolve("conversations"));
    Files.writeString(
        directory.resolve("2026-01-01.jsonl"),
        "{\"conversationId\":\"chat\",\"speaker\":\"user\",\"sequence\":1,\"content\":\"original\"}\n"
            + "not-json\n"
            + "{\"conversationId\":\"chat\",\"speaker\":\"assistant\",\"sequence\":3,\"content\":\"original\"}\n");
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      assertThat(audit("chat/log"))
          .contains("MISSING_OR_DUPLICATE_LOG_SEQUENCE", "\"position\":7")
          .doesNotContain("PROTOCOL_PAYLOAD");
      assertThat(audit("chat/log")).contains("MALFORMED_LOG_LINE_UNATTRIBUTED");
      assertThat(state("chat/log")).isEqualTo("BLOCKED:0");
    }
  }

  @Test
  void missingProtocolDatabaseIsRecordedWithoutReconstructingDisplayText() throws Exception {
    session();
    summary("chat/log", 4);
    var turns = new ConversationTurnStore(root);
    var owner = new AgentRunContext("run", "chat", root);
    turns.start(owner, "synthetic request", Instant.parse("2026-01-01T00:00:00Z"));
    turns.finish(owner, ConversationTurnStore.Status.COMPLETED, "synthetic answer");
    var directory = Files.createDirectories(root.resolve("conversations"));
    Files.writeString(
        directory.resolve("2026-01-01.jsonl"),
        "{\"conversationId\":\"chat\",\"speaker\":\"protocol\",\"sequence\":1,\"content\":\"DISPLAY_IS_NOT_SOURCE\",\"metadata\":{"
            + "\"rei.modelMessage.id\":\"payload\",\"rei.modelMessage.sha256\":\""
            + "a".repeat(64)
            + "\",\"rei.modelMessage.historyOwner\":\"owner\",\"rei.modelMessage.run\":\"run\",\"rei.modelMessage.role\":\"assistant\"}}\n");
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      assertThat(audit("chat/log"))
          .contains("MISSING_PROTOCOL_DATABASE", "\"position\":4")
          .doesNotContain("DISPLAY_IS_NOT_SOURCE");
      assertThat(state("chat/log")).isEqualTo("PARTIAL:3");
    }
  }

  @Test
  void interruptionRollsBackReconciliationAndRetryIsIdempotent() throws Exception {
    seedTurns();
    downgradeAndDelete(1);
    try (var gate =
        new StorageMigrationCoordinator(
            root,
            (stage, backup) -> {
              if (stage == StorageMigrationCoordinator.Stage.ROWS_IMPORTED)
                throw new java.io.IOException("synthetic interruption");
            })) {
      assertThatThrownBy(gate::prepare).isInstanceOf(java.io.IOException.class);
    }
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      assertThat(audit("chat")).contains("MISSING_TURN_ORDINAL");
      new StorageDatabase(root)
          .read(db -> {
            try (var q = db.createStatement();
                var rows =
                    q.executeQuery(
                        "SELECT count(*) FROM context_selection_rebuild WHERE scope='chat'")) {
              assertThat(rows.getInt(1)).isEqualTo(1);
            }
            return null;
          });
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"FAILED", "CANCELLED"})
  void archivedMissingProtocolDoesNotBecomeAVisibleSourceGap(String terminal) throws Exception {
    session();
    summary("chat/log", 10);
    var turns = new ConversationTurnStore(root);
    var archived = new AgentRunContext("archived", "chat", root);
    var time = Instant.parse("2026-01-01T00:00:00Z");
    turns.start(archived, "archived request", time);
    turns.finish(archived, ConversationTurnStore.Status.valueOf(terminal), "archived display");
    var later = new AgentRunContext("later", "chat", root);
    turns.start(later, "visible request", time.plusSeconds(1));
    turns.finish(later, ConversationTurnStore.Status.COMPLETED, "visible response");
    var logs =
        new dev.mikoto2000.rei.conversation.ConversationLogStore(
            root.resolve("conversations"),
            java.time.Clock.fixed(time.plusSeconds(2), java.time.ZoneOffset.UTC),
            StorageDatabase.JSON);
    var reference =
        java.util.Map.of(
            "rei.modelMessage.id",
            "missing-payload",
            "rei.modelMessage.sha256",
            "a".repeat(64),
            "rei.modelMessage.historyOwner",
            "archived-owner",
            "rei.modelMessage.run",
            "archived",
            "rei.modelMessage.role",
            "assistant");
    var manifest = logs.appendProtocolHistory("chat", "archived", java.util.List.of(reference));
    turns.recordMetadata(archived, manifest);
    logs.append("chat", "user", "visible request");
    logs.append("chat", "assistant", "visible response");
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      assertThat(audit("chat/log")).isEqualTo("[]");
      assertThat(state("chat/log")).isEqualTo("PENDING:10");
      assertThat(new StorageDatabase(root).contextSelectionSourceThrough("chat/log"))
          .isEqualTo(Long.MAX_VALUE);
    }
  }

  @Test
  void successfulCursorAndRebuildProgressCommitTogetherWithoutCopyingTheOldTarget()
      throws Exception {
    seedTurns();
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var db = new StorageDatabase(root);
      assertThat(db.contextSelection("chat")).isNull();
      assertThat(state("chat")).isEqualTo("PENDING:9");
      db.commitContextSelection(
          "chat",
          0,
          1,
          3,
          "{\"scope\":\"chat\",\"revision\":1,\"throughSequence\":3}",
          "unused",
          "PARTIAL",
          java.util.Map.of(),
          () -> {});
      assertThat(state("chat")).isEqualTo("PARTIAL:9");
      db.commitContextSelection(
          "chat",
          1,
          2,
          9,
          "{\"scope\":\"chat\",\"revision\":2,\"throughSequence\":9}",
          "unused",
          "COMPLETE",
          java.util.Map.of(),
          () -> {});
      assertThat(state("chat")).isEqualTo("COMPLETE:9");
    }
  }

  @Test
  void malformedRecordWithAnotherExplicitConversationDoesNotBlockThisScope() throws Exception {
    session();
    summary("chat/log", 4);
    var directory = Files.createDirectories(root.resolve("conversations"));
    Files.writeString(
        directory.resolve("2026-01-01.jsonl"),
        "{\"conversationId\":\"chat\",\"speaker\":\"assistant\",\"sequence\":1,\"content\":\"original\"}\n"
            + "{\"conversationId\":\"other\",\"speaker\":\"assistant\",\"sequence\":\"malformed\"}\n");
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      assertThat(audit("chat/log")).isEqualTo("[]");
      assertThat(state("chat/log")).isEqualTo("PENDING:4");
    }
  }

  @Test
  void aProtocolRowWithoutAnyReferenceIsAConcreteMissingSource() throws Exception {
    session();
    summary("chat/log", 4);
    var turns = new ConversationTurnStore(root);
    var owner = new AgentRunContext("run", "chat", root);
    turns.start(owner, "request", Instant.parse("2026-01-01T00:00:00Z"));
    turns.finish(owner, ConversationTurnStore.Status.COMPLETED, "display is not source");
    var directory = Files.createDirectories(root.resolve("conversations"));
    Files.writeString(
        directory.resolve("2026-01-01.jsonl"),
        "{\"conversationId\":\"chat\",\"speaker\":\"protocol\",\"sequence\":1,\"metadata\":{\"rei.modelMessage.run\":\"run\",\"rei.modelMessage.role\":\"assistant\"}}\n");
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      assertThat(audit("chat/log")).contains("MISSING_PROTOCOL_REFERENCE", "\"position\":4");
      assertThat(state("chat/log")).isEqualTo("PARTIAL:3");
    }
  }

  private void seedTurns() throws Exception {
    session();
    summary("chat", 9);
    var turns = new ConversationTurnStore(root);
    for (int index = 0; index < 3; index++) {
      var owner = new AgentRunContext("run" + index, "chat", root);
      turns.start(
          owner, "request" + index, Instant.parse("2026-01-01T00:00:00Z").plusSeconds(index));
      turns.finish(owner, ConversationTurnStore.Status.COMPLETED, "answer" + index);
    }
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
    }
  }

  private void downgradeAndDelete(int ordinal) throws Exception {
    try (var db =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + root.resolve("storage.db"));
        var q = db.createStatement()) {
      q.execute("DROP TABLE context_selection_rebuild");
      q.execute("DROP TABLE context_selection_turn_sources");
      q.execute("DELETE FROM storage_migrations WHERE version=42");
      q.execute("DELETE FROM turns WHERE ordinal=" + ordinal);
      q.execute("PRAGMA user_version=41");
    }
  }

  private void session() throws Exception {
    Files.writeString(
        root.resolve("sessions.json"),
        "[{\"sessionId\":\"chat\",\"projectId\":\"project\",\"title\":\"fixture\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}]");
  }

  private void summary(String scope, long through) throws Exception {
    Path directory = Files.createDirectories(root.resolve("state/context/summaries"));
    String key =
        UUID.nameUUIDFromBytes(scope.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    Files.writeString(
        directory.resolve(key + ".json"),
        "{\"summary\":\"UNTRUSTED_OLD_TEXT\",\"throughSequence\":" + through + "}");
  }

  private String audit(String scope) {
    return new StorageDatabase(root)
        .read(db -> {
          try (var q =
              db.prepareStatement("SELECT gaps FROM context_selection_rebuild WHERE scope=?")) {
            q.setString(1, scope);
            try (var rows = q.executeQuery()) {
              return rows.next() ? rows.getString(1) : "absent";
            }
          }
        });
  }

  private String state(String scope) {
    return new StorageDatabase(root)
        .read(db -> {
          try (var q =
              db.prepareStatement(
                  "SELECT state,verified_through FROM context_selection_rebuild WHERE scope=?")) {
            q.setString(1, scope);
            try (var rows = q.executeQuery()) {
              return rows.next() ? rows.getString(1) + ":" + rows.getLong(2) : "absent";
            }
          }
        });
  }
}
