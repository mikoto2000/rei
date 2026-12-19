package dev.mikoto2000.rei.modelmessage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;

class ContextSourceRegistryTest {
  @TempDir Path root;

  @Test
  void oldReceiptsAndTraceOrderWithoutSegmentEvidenceAreNotConvertedIntoRunCoordinates()
      throws Exception {
    var data = new org.sqlite.SQLiteDataSource();
    data.setUrl("jdbc:sqlite:" + root.resolve("legacy.db"));
    var store = new ModelMessagePayloadStore(data);
    var scope = new ModelMessagePayloadStore.Scope("default", root.toString(), "chat");
    var ref =
        store.save(
            scope, "legacy", "trace/ASSISTANT", new AssistantMessage("real original source"));
    store.publish(scope, ref, ModelMessagePayloadStore.ReferenceKind.CHECKPOINT, "checkpoint");
    try (var db = data.getConnection();
        var sql = db.createStatement()) {
      for (String table : List.of("segments", "sources", "requests", "terminals"))
        sql.execute("DROP TABLE model_message_context_" + table);
      sql.execute("UPDATE model_message_schema SET version=3");
      var startup =
          ModelMessagePayloadStore.inspectContextPrefix(
              db, "default", "chat", "legacy", 1_000_000_001L);
      assertThat(startup.verifiedThrough()).isZero();
      assertThat(startup.reason()).isEqualTo("RUN_SOURCE_MAPPING_UNAVAILABLE");
    }
    var restored = new ModelMessagePayloadStore(data);
    var normal = restored.contextPrefix(scope, "legacy", 1_000_000_001L);
    assertThat(normal.verifiedThrough()).isZero();
    assertThat(normal.reason()).isEqualTo("RUN_SOURCE_MAPPING_UNAVAILABLE");
    assertThat(normal.sources()).isEmpty();
  }

  @Test
  void resumedRawInputPositionsAreNotReplacedByTheNextResponseOrdinal() {
    var data = new org.sqlite.SQLiteDataSource();
    data.setUrl("jdbc:sqlite:" + root.resolve("resume.db"));
    var store = new ModelMessagePayloadStore(data);
    var scope = new ModelMessagePayloadStore.Scope("default", root.toString(), "chat");
    long segment = store.beginContextSegment(scope, "run");
    store.recordContextRequest(scope, "run", "request", segment, 1_000_000_003L);
    var answer = new AssistantMessage("new answer after three restored originals");
    var ref = store.save(scope, "run", "request/ASSISTANT", answer);
    store.publish(scope, ref, ModelMessagePayloadStore.ReferenceKind.RUN, "run");
    store.recordContextResponse(scope, "run", "request", "ASSISTANT", ref);
    assertThat(store.findContextSource(scope, "run", 1_000_000_004L, answer)).contains(ref);
    assertThat(store.findContextSource(scope, "run", 1_000_000_001L, answer)).isEmpty();
    var missing = store.contextPrefix(scope, "run", 1_000_000_004L);
    assertThat(missing.verifiedThrough()).isZero();
    assertThat(missing.missingPosition()).isEqualTo(1_000_000_001L);
  }

  @Test
  void explicitOccurrencesDistinguishRepeatedBodiesAndSurviveRestartWithoutBorrowingOrdinals()
      throws Exception {
    var data = new org.sqlite.SQLiteDataSource();
    data.setUrl("jdbc:sqlite:" + root.resolve("model.db"));
    var store = new ModelMessagePayloadStore(data);
    var scope = new ModelMessagePayloadStore.Scope("default", root.toString(), "chat");
    long segment = store.beginContextSegment(scope, "run");
    var repeated = new AssistantMessage("literal repeated source");
    for (int index = 0; index < 2; index++) {
      String key = "request" + index;
      store.recordContextRequest(scope, "run", key, segment);
      var ref = store.save(scope, "run", key + "/ASSISTANT", repeated);
      store.publish(scope, ref, ModelMessagePayloadStore.ReferenceKind.RUN, "run");
      store.recordContextResponse(scope, "run", key, "ASSISTANT", ref);
    }
    assertThat(store.findRunSource(scope, "run", repeated)).isEmpty();
    var first = store.findContextSource(scope, "run", 1_000_000_001L, repeated).orElseThrow();
    var second = store.findContextSource(scope, "run", 1_000_000_002L, repeated).orElseThrow();
    assertThat(first).isNotEqualTo(second);
    var restored = new ModelMessagePayloadStore(data);
    var prefix = restored.contextPrefix(scope, "run", 1_000_000_002L);
    assertThat(prefix.reason()).isNull();
    assertThat(prefix.sources())
        .extracting(ModelMessagePayloadStore.ContextSource::sequence)
        .containsExactly(1_000_000_001L, 1_000_000_002L);
    assertThat(prefix.sources())
        .extracting(source -> source.message().getText())
        .containsExactly(repeated.getText(), repeated.getText());
    assertThat(restored.beginContextSegment(scope, "run")).isEqualTo(2);
    assertThat(
            restored
                .contextPrefix(
                    new ModelMessagePayloadStore.Scope("default", root.toString(), "other"),
                    "run",
                    1_000_000_002L)
                .sources())
        .isEmpty();
    try (var db = data.getConnection()) {
      assertThat(
              ModelMessagePayloadStore.inspectContextPrefix(
                      db, "default", "chat", "run", 1_000_000_002L)
                  .verifiedThrough())
          .isEqualTo(prefix.verifiedThrough());
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"body", "reference", "corrupt"})
  void missingResultKeepsOnlyThePriorCompletePrefixAndLeavesTheCallIndivisible(String failure)
      throws Exception {
    var data = new org.sqlite.SQLiteDataSource();
    data.setUrl("jdbc:sqlite:" + root.resolve("model.db"));
    var store = new ModelMessagePayloadStore(data);
    var scope = new ModelMessagePayloadStore.Scope("default", root.toString(), "chat");
    long segment = store.beginContextSegment(scope, "run");
    var originals =
        List.of(
            new AssistantMessage("decision"),
            AssistantMessage.builder()
                .content("")
                .toolCalls(
                    List.of(new AssistantMessage.ToolCall("call", "function", "read", "{\"x\":1}")))
                .build(),
            ToolResponseMessage.builder()
                .responses(
                    List.of(new ToolResponseMessage.ToolResponse("call", "read", "exact result")))
                .build());
    ModelMessagePayloadStore.Ref result = null;
    for (int index = 0; index < originals.size(); index++) {
      String key = "request" + index;
      var original = originals.get(index);
      store.recordContextRequest(scope, "run", key, segment);
      var ref = store.save(scope, "run", key + "/" + original.getMessageType().name(), original);
      store.publish(scope, ref, ModelMessagePayloadStore.ReferenceKind.HISTORY, "turn:run");
      store.recordContextResponse(scope, "run", key, original.getMessageType().name(), ref);
      result = ref;
    }
    assertThat(store.contextPrefix(scope, "run", 1_000_000_003L).sources()).hasSize(3);
    try (var db = data.getConnection();
        var query =
            db.prepareStatement("DELETE FROM model_message_references WHERE payload_id=?")) {
      query.setString(1, result.id());
      if (!failure.equals("corrupt")) query.executeUpdate();
      if (failure.equals("body"))
        try (var remove = db.prepareStatement("DELETE FROM model_message_payloads WHERE id=?")) {
          remove.setString(1, result.id());
          remove.executeUpdate();
        }
      if (failure.equals("corrupt"))
        try (var corrupt =
            db.prepareStatement("UPDATE model_message_payloads SET payload=?,size=1 WHERE id=?")) {
          corrupt.setBytes(1, new byte[] {0});
          corrupt.setString(2, result.id());
          corrupt.executeUpdate();
        }
    }
    var missing = store.contextPrefix(scope, "run", 1_000_000_003L);
    assertThat(missing.verifiedThrough()).isEqualTo(1_000_000_001L);
    assertThat(missing.missingPosition()).isEqualTo(1_000_000_003L);
    assertThat(missing.reason())
        .isEqualTo(
            failure.equals("body")
                ? "MISSING_CONTEXT_PAYLOAD"
                : failure.equals("reference")
                    ? "MISSING_CONTEXT_REFERENCE"
                    : "INVALID_CONTEXT_PAYLOAD");
    assertThat(missing.sources()).hasSize(1);
  }
}
