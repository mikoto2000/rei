package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class SourceBlockUnionTest {
  @Test
  void identicalPhysicalSourceInRunAndNativeLogIsSelectedOnceAndSupersetKeepsRequest() {
    var message = message("payload:call:hash", "exact tool call");
    var result = message("payload:result:hash", "exact result");
    var run = ContextBlock.create("chat/run/r", 1, 2, List.of(message, result));
    var log = ContextBlock.create("chat/log", 7, 13, List.of(message, result));
    assertThat(SourceBlockUnion.merge(List.of(run, log))).hasSize(1);
    var request = message("payload:request:hash", "original user request");
    var full = ContextBlock.create("chat/log", 4, 13, List.of(request, message, result));
    var combined = SourceBlockUnion.merge(List.of(run, full)).getFirst();
    assertThat(combined.messages()).containsExactly(request, message, result);
    assertThat(combined.origins()).hasSize(2);
    assertThat(SourceBlockUnion.merge(List.of(full, run))).containsExactly(combined);
    var foreign = ContextBlock.create("other/log", 7, 13, List.of(message, result));
    assertThat(SourceBlockUnion.merge(List.of(run, foreign))).hasSize(2);
  }

  @Test
  void changedPhysicalSourceOrPartialOverlapCannotBeGuessedOrSplit() {
    var first = message("payload:one:hash", "one");
    var shared = message("payload:two:hash", "two");
    var last = message("payload:three:hash", "three");
    var run = ContextBlock.create("chat/run/r", 1, 2, List.of(first, shared));
    var overlap = ContextBlock.create("chat/log", 4, 7, List.of(shared, last));
    var merged = SourceBlockUnion.merge(List.of(run, overlap)).getFirst();
    assertThat(merged.messages()).containsExactly(first, shared, last);
    assertThat(merged.origins()).hasSize(2);
    var changed =
        ContextBlock.create(
            "chat/log", 4, 7, List.of(first, message("payload:two:hash", "changed")));
    assertThatThrownBy(() -> SourceBlockUnion.merge(List.of(run, changed)))
        .isInstanceOf(ContextCompressionException.class);
  }

  @Test
  void repeatedProseRetainsOccurrencesAndArchiveGenerationsStaySeparate() throws Exception {
    var first = message("payload:one:hash", "same text");
    var second = message("payload:two:hash", "same text");
    var run = ContextBlock.create("chat/run/r", 1, 2, List.of(first, second));
    var log = ContextBlock.create("chat/log", 3, 4, List.of(first, second));
    var merged = SourceBlockUnion.merge(List.of(run, log)).getFirst();
    assertThat(merged.messages()).containsExactly(first, second);
    var json = new com.fasterxml.jackson.databind.ObjectMapper();
    assertThat(json.readValue(json.writeValueAsString(merged), ContextBlock.class))
        .isEqualTo(merged);
    var archived = ContextBlock.create("chat/log/after-archive-v2/g", 3, 4, List.of(first, second));
    assertThat(SourceBlockUnion.merge(List.of(run, archived))).hasSize(2);
    var cycle = ContextBlock.create("chat/log", 3, 4, List.of(second, first));
    assertThatThrownBy(() -> SourceBlockUnion.merge(List.of(run, cycle)))
        .isInstanceOf(ContextCompressionException.class);
  }

  @Test
  void overlapKeepsTheCompleteParallelToolTransactionAndRejectsAnIncompleteUnion() {
    var call =
        new ContextBlock.OriginalMessage(
            "ASSISTANT",
            "",
            List.of(
                new ContextBlock.Call("one", "function", "read", "{\"x\":1}"),
                new ContextBlock.Call("two", "function", "read", "{\"x\":2}")),
            List.of(),
            "payload:call:hash");
    var result =
        new ContextBlock.OriginalMessage(
            "TOOL",
            "",
            List.of(),
            List.of(
                new ContextBlock.Result("one", "read", "exact first"),
                new ContextBlock.Result("two", "read", "exact second")),
            "payload:result:hash");
    var run = ContextBlock.create("chat/run/r", 1, 2, List.of(call, result));
    var request =
        new ContextBlock.OriginalMessage("USER", "original request", List.of(), List.of(), "log:3");
    var log = ContextBlock.create("chat/log", 3, 5, List.of(request, call, result));
    var merged = SourceBlockUnion.merge(List.of(run, log)).getFirst();
    assertThat(merged.messages()).containsExactly(request, call, result);
    var incomplete = ContextBlock.create("chat/log", 3, 4, List.of(request, call));
    var bareCall = ContextBlock.create("chat/run/r", 1, 1, List.of(call));
    assertThatThrownBy(() -> SourceBlockUnion.merge(List.of(bareCall, incomplete)))
        .isInstanceOf(ContextCompressionException.class);
  }

  private static ContextBlock.OriginalMessage message(String locator, String text) {
    return new ContextBlock.OriginalMessage("ASSISTANT", text, List.of(), List.of(), locator);
  }
}
