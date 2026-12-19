package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

class SourceAliasesTest {
  @TempDir Path root;

  @Test
  void actualPublishedTerminalOccurrenceUnifiesLegacyTurnWithoutConflatingRepeatedText() {
    var db = new org.sqlite.SQLiteDataSource();
    db.setUrl("jdbc:sqlite:" + root.resolve("model.db"));
    var store = new ModelMessagePayloadStore(db);
    var scope = new ModelMessagePayloadStore.Scope("default", root.toString(), "chat");
    var exchange = new ModelMessagePayloadStore.Exchange(store, scope, "current", "input");
    var origin = new ModelMessagePayloadStore.Origin(exchange.ownerKey(), "endpoint");
    var original = new AssistantMessage("repeated literal answer");
    var refs = new java.util.ArrayList<ModelMessagePayloadStore.Ref>();
    for (String run : List.of("old", "other")) {
      long segment = store.beginContextSegment(scope, run);
      store.recordContextRequest(scope, run, "request", segment);
      var ref = store.save(scope, run, "request/ASSISTANT", original);
      store.publish(scope, ref, ModelMessagePayloadStore.ReferenceKind.RUN, run);
      store.recordContextResponse(scope, run, "request", "ASSISTANT", ref);
      store.historyReferences(
          scope,
          new ModelMessagePayloadStore.History(
              1,
              run,
              origin,
              List.of(new ModelMessagePayloadStore.History.Entry("request/ASSISTANT", ref))),
          "turn:" + run);
      refs.add(ref);
    }
    var owner =
        new Prompt(
            "task",
            OpenAiChatOptions.builder()
                .toolContext(Map.of(ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY, exchange))
                .build());
    var legacy =
        ContextBlock.create(
            "chat",
            1,
            1,
            List.of(
                CandidateBuilder.original(
                    CandidateBuilder.source(original, "turn:old:assistant"))));
    var runBlock =
        ContextBlock.create(
            "chat/run/old",
            1_000_000_001L,
            1_000_000_001L,
            List.of(CandidateBuilder.original(original)));
    var nativeLog =
        ContextBlock.create(
            "chat/log",
            8,
            8,
            List.of(
                CandidateBuilder.original(
                    CandidateBuilder.source(
                        original,
                        "payload:" + refs.getFirst().id() + ":" + refs.getFirst().sha256()))));
    var other =
        ContextBlock.create(
            "chat/log",
            9,
            9,
            List.of(
                CandidateBuilder.original(
                    CandidateBuilder.source(
                        original,
                        "payload:" + refs.getLast().id() + ":" + refs.getLast().sha256()))));
    var normalized =
        List.of(legacy, runBlock, nativeLog, other).stream()
            .map(b -> SourceAliases.canonical(b, owner))
            .toList();
    var merged = SourceBlockUnion.merge(normalized);
    assertThat(merged).hasSize(2);
    assertThat(
            merged.stream()
                .filter(b -> b.origins().size() == 3)
                .findFirst()
                .orElseThrow()
                .messages())
        .hasSize(1);
    var unknown =
        ContextBlock.create(
            "chat",
            3,
            3,
            List.of(
                CandidateBuilder.original(
                    CandidateBuilder.source(original, "turn:unknown:assistant"))));
    assertThat(SourceAliases.canonical(unknown, owner)).isEqualTo(unknown);
    var foreign = ContextBlock.create("other", 1, 1, legacy.messages());
    assertThat(SourceAliases.canonical(foreign, owner)).isEqualTo(foreign);
  }
}
