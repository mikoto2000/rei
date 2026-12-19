package dev.mikoto2000.rei.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import java.time.Clock;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** 保存するイベントの JSON 形式と厳密な読み戻しを検証する。 */
class EventJsonCodecTest {
  /** キャンセルを表す従来の失敗イベントを、既存のエンベロープで読み戻せることを確認する。 */
  @Test
  void runFailureRoundTripsUsingTheExistingEnvelope() throws Exception {
    var factory = new AgentEventFactory(Clock.systemUTC());
    var event =
        factory.runFailed("run-1", new ErrorInformation("Interrupted", "stopped", "cancelled"));
    var codec = EventJsonCodec.mapper();

    var json = codec.writeValueAsString(event);
    var tree = codec.readTree(json);
    var fields = new ArrayList<String>();
    tree.fieldNames().forEachRemaining(fields::add);

    assertThat(fields)
        .containsExactlyInAnyOrder(
            "id",
            "sequence",
            "timestamp",
            "type",
            "version",
            "sessionId",
            "turnId",
            "runId",
            "correlationId",
            "parentEventId",
            "payload",
            "projectId");
    assertThat(codec.readValue(json, AgentEvent.class)).isEqualTo(event);

    var unknownField = json.substring(0, json.length() - 1) + ",\"unexpected\":true}";
    assertThatThrownBy(() -> codec.readValue(unknownField, AgentEvent.class))
        .isInstanceOf(UnrecognizedPropertyException.class)
        .hasMessageContaining("\"unexpected\"");
  }
}
