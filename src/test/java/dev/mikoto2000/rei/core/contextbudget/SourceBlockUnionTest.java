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
    assertThat(SourceBlockUnion.merge(List.of(run, full))).containsExactly(full);
    assertThat(SourceBlockUnion.merge(List.of(full, run))).containsExactly(full);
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
    assertThatThrownBy(() -> SourceBlockUnion.merge(List.of(run, overlap)))
        .isInstanceOf(ContextCompressionException.class);
    var changed =
        ContextBlock.create(
            "chat/log", 4, 7, List.of(first, message("payload:two:hash", "changed")));
    assertThatThrownBy(() -> SourceBlockUnion.merge(List.of(run, changed)))
        .isInstanceOf(ContextCompressionException.class);
  }

  private static ContextBlock.OriginalMessage message(String locator, String text) {
    return new ContextBlock.OriginalMessage("ASSISTANT", text, List.of(), List.of(), locator);
  }
}
