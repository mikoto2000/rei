package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

class OriginalBlockSelectionTest {
  @Test
  void completeParallelExchangeIsOneCandidateAndPreservesExactStrings() {
    var call =
        AssistantMessage.builder()
            .content("plan\n日本語")
            .toolCalls(
                List.of(
                    new AssistantMessage.ToolCall("a", "function", "read", "{\"x\": 1}"),
                    new AssistantMessage.ToolCall("b", "function", "test", "{}")))
            .build();
    var response =
        ToolResponseMessage.builder()
            .responses(
                List.of(
                    new ToolResponseMessage.ToolResponse("a", "read", " line1\nline2\n"),
                    new ToolResponseMessage.ToolResponse("b", "test", "42 passed")))
            .build();
    var input =
        List.of(
            new CandidateBuilder.Positioned(3, call), new CandidateBuilder.Positioned(4, response));
    var blocks = CandidateBuilder.build("scope/run/r", input);
    assertThat(blocks).hasSize(1);
    assertThat(blocks.getFirst().messages().getFirst().calls().getFirst().arguments())
        .isEqualTo("{\"x\": 1}");
    assertThat(blocks.getFirst().messages().getLast().results().getFirst().text())
        .isEqualTo(" line1\nline2\n");
    assertThat(CandidateBuilder.build("scope/run/r", input)).isEqualTo(blocks);
    assertThat(CandidateBuilder.build("other/run/r", input).getFirst().id())
        .isNotEqualTo(blocks.getFirst().id());
    assertThatThrownBy(() -> CandidateBuilder.build("scope", input.subList(0, 1)))
        .isInstanceOf(ContextCompressionException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "[]",
        "[{\"id\":\"wrong\",\"score\":1}]",
        "[{\"id\":\"ID\",\"score\":101}]",
        "[{\"id\":\"ID\",\"score\":-1}]",
        "[{\"id\":\"ID\",\"score\":1.0}]",
        "[{\"id\":\"ID\",\"score\":\"1\"}]",
        "[{\"id\":\"ID\",\"score\":true}]",
        "[{\"id\":\"ID\",\"score\":1,\"done\":\"deployed\"}]",
        "[{\"id\":\"ID\",\"score\":1,\"score\":2}]",
        "[{\"id\":\"ID\",\"score\":1}] {}",
        "```json\n[]\n```",
        "[{\"id\":\"ID\",\"score\":1},{\"id\":\"ID\",\"score\":2}]",
        "[{\"id\":\"ID\",\"score\":1",
        "{\"id\":\"ID\",\"score\":1}"
      })
  void invalidScoresRejectWholeResponse(String response) {
    var block = block(1, "hold deployment");
    assertThatThrownBy(() ->
            ScoreResponseValidator.validate(response.replace("ID", block.id()), List.of(block)))
        .isInstanceOf(ContextCompressionException.class);
  }

  @Test
  void selectorCountsProjectionAndIsIndependentOfInputAndScoreOrder() {
    var first = block(1, "hold deployment");
    var large = block(3, "noise".repeat(1000));
    var last = block(5, "pending review");
    var estimator = TokenEstimator.conservative();
    int budget = Math.toIntExact(BlockSelector.tokens(List.of(first, last), estimator));
    var scores = Map.of(first.id(), 50, large.id(), 100, last.id(), 50);
    var selected = BlockSelector.select(List.of(last, large, first), scores, budget, estimator);
    assertThat(selected).containsExactly(first, last);
    assertThat(BlockSelector.select(List.of(first, last, large), scores, budget, estimator))
        .isEqualTo(selected);
    assertThat(BlockSelector.tokens(selected, estimator)).isLessThanOrEqualTo(budget);
    assertThat(
            ScoreResponseValidator.validate(
                "[{\"id\":\"" + first.id() + "\",\"score\":80}]", List.of(first)))
        .containsExactlyEntriesOf(Map.of(first.id(), 80));
  }

  @Test
  void stableTurnLocatorSurvivesProjectionPositionChanges() {
    var request =
        UserMessage.builder()
            .text("hold deployment")
            .metadata(Map.of(CandidateBuilder.SOURCE_RECORD, "turn:run:request"))
            .build();
    var answer =
        AssistantMessage.builder()
            .content("ack")
            .properties(Map.of(CandidateBuilder.SOURCE_RECORD, "turn:run:assistant"))
            .build();
    var first =
        CandidateBuilder.build(
                "conversation",
                List.of(
                    new CandidateBuilder.Positioned(1, request),
                    new CandidateBuilder.Positioned(2, answer)))
            .getFirst();
    var later =
        CandidateBuilder.build(
                "conversation",
                List.of(
                    new CandidateBuilder.Positioned(4, request),
                    new CandidateBuilder.Positioned(5, answer)))
            .getFirst();
    assertThat(later.id()).isEqualTo(first.id());
    assertThat(later.sha256()).isEqualTo(first.sha256());
    var inherited =
        AssistantMessage.builder()
            .content("display text must not become source")
            .properties(Map.of(CandidateBuilder.INHERITED_BLOCKS, List.of(first)))
            .build();
    assertThat(
            CandidateBuilder.build(
                    "parent", List.of(new CandidateBuilder.Positioned(10, inherited)))
                .getFirst()
                .id())
        .isEqualTo(first.id());
  }

  @Test
  void sourceAnnotationsCannotChangeProtocolPayloadOrReplayIdentity() {
    var original = UserMessage.builder().text("request").build();
    var annotated =
        UserMessage.builder()
            .text("request")
            .metadata(
                Map.of(
                    CandidateBuilder.SOURCE_RECORD,
                    "turn:run:request",
                    CandidateBuilder.INHERITED_BLOCKS,
                    List.of(block(1, "source")),
                    CandidateBuilder.SOURCE_UNAVAILABLE,
                    true))
            .build();
    var codec = new dev.mikoto2000.rei.modelmessage.ModelMessageCodec();
    assertThat(codec.encode(annotated)).isEqualTo(codec.encode(original));
  }

  @Test
  void inheritedRunBlocksKeepTheirInternalChronologyAtOneConversationPosition() {
    var first = block(1, "first source");
    var second = block(3, "second source");
    var third = block(5, "third source");
    var inherited =
        AssistantMessage.builder()
            .content("display")
            .properties(Map.of(CandidateBuilder.INHERITED_BLOCKS, List.of(third, first, second)))
            .build();
    assertThat(
            CandidateBuilder.build(
                "parent", List.of(new CandidateBuilder.Positioned(20, inherited))))
        .extracting(ContextBlock::firstSequence)
        .containsExactly(1L, 3L, 5L);
  }

  private static ContextBlock block(long sequence, String text) {
    return CandidateBuilder.build(
            "conversation/log",
            List.of(
                new CandidateBuilder.Positioned(sequence, new UserMessage(text)),
                new CandidateBuilder.Positioned(sequence + 1, new AssistantMessage("ack"))))
        .getFirst();
  }
}
