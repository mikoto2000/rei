package dev.mikoto2000.rei.modelmessage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.sqlite.SQLiteDataSource;

class HistorySourceInspectionTest {
  @TempDir Path root;

  @Test
  void readOnlyInspectionUsesTheSamePublishedPayloadValidationAndDiagnosesMissingSource()
      throws Exception {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("payload.db"));
    var store = new ModelMessagePayloadStore(source);
    var scope = new ModelMessagePayloadStore.Scope("default", root.toString(), "chat");
    var message = new AssistantMessage("literal original 日本語\n");
    var ref = store.save(scope, "run", "one/ASSISTANT", message);
    store.publish(scope, ref, ModelMessagePayloadStore.ReferenceKind.RUN, "run");
    store.publish(scope, ref, ModelMessagePayloadStore.ReferenceKind.HISTORY, "turn");
    var metadata = store.historyReference(scope, ref, "turn");
    try (var db = source.getConnection()) {
      assertThat(
              ModelMessagePayloadStore.inspectHistorySource(
                  db, "default", "chat", "run", "assistant", metadata))
          .isNull();
      assertThat(store.restoreHistory(scope, metadata).orElseThrow().getText())
          .isEqualTo(message.getText());
      assertThat(
              ModelMessagePayloadStore.inspectHistorySource(
                  db, "default", "other", "run", "assistant", metadata))
          .isEqualTo("PROTOCOL_SCOPE_MISMATCH");
      assertThat(
              ModelMessagePayloadStore.inspectHistorySource(
                  db, "default", "chat", "run", "tool", metadata))
          .isEqualTo("PROTOCOL_ROLE_MISMATCH");
      assertThat(store.findRunSource(scope, "run", message)).contains(ref);
      assertThat(store.findRunSource(scope, "other", message)).isEmpty();
      assertThat(
              store.findRunSource(
                  new ModelMessagePayloadStore.Scope("default", root.toString(), "other"),
                  "run",
                  message))
          .isEmpty();
      var repeated = store.save(scope, "run", "two/ASSISTANT", message);
      store.publish(scope, repeated, ModelMessagePayloadStore.ReferenceKind.RUN, "run");
      assertThat(store.findRunSource(scope, "run", message))
          .as("equal content does not prove one physical occurrence")
          .isEmpty();
      try (var q = db.createStatement()) {
        q.execute("DELETE FROM model_message_references");
        q.execute("DELETE FROM model_message_payloads");
      }
      assertThat(
              ModelMessagePayloadStore.inspectHistorySource(
                  db, "default", "chat", "run", "assistant", metadata))
          .isEqualTo("MISSING_PROTOCOL_PAYLOAD");
      assertThat(
              ModelMessagePayloadStore.inspectHistorySource(
                  db,
                  "default",
                  "chat",
                  "run",
                  "assistant",
                  Map.of(ModelMessagePayloadStore.HISTORY_ID, ref.id())))
          .isEqualTo("MALFORMED_PROTOCOL_REFERENCE");
    }
  }
}
