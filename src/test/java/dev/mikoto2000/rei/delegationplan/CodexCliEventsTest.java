package dev.mikoto2000.rei.delegationplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class CodexCliEventsTest {
  private static final String START =
      """
      {"type":"thread.started","thread_id":"01234567-1234-1234-1234-123456789abc"}
      {"type":"turn.started"}
      """;
  private static final String MESSAGE =
      """
      {"type":"item.completed","item":{"id":"item_0","type":"agent_message","text":"review"}}
      """;
  private static final String END =
      """
      {"type":"turn.completed","usage":{"input_tokens":4,"output_tokens":3,"cached_input_tokens":2,"reasoning_output_tokens":1}}
      """;
  private final ArrayList<Long> seen = new ArrayList<>();
  private final CodexCliEvents events =
      new CodexCliEvents(
          65536,
          (thread, terminal, tokens, usage, anomaly) -> {
            if (tokens != null) seen.add(tokens);
          });

  private void read(String data) throws IOException {
    events.read(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void oneTurnWithCumulativeUsageAndDuplicateReceipt() throws Exception {
    read(START + MESSAGE + END + END);
    assertThat(events.finish(true, true).text()).isEqualTo("review");
    assertThat(events.finish(true, true).totalTokens()).isNull();
    assertThat(seen).containsOnly(7L);
    assertThat(events.finish(true, false).successful()).isFalse();
  }

  @Test
  void noUsageSampleIsUnknown() throws Exception {
    read(
        START
            + MESSAGE
            + END.replace("4", "0").replace("3", "0").replace("2", "0").replace("1", "0"));
    assertThat(events.finish(true, true).successful()).isTrue();
    assertThat(seen).isEmpty();
  }

  @Test
  void toolFaultPreservesSubsequentAccountingWithoutAdoption() throws Exception {
    read(START + MESSAGE.replace("agent_message", "command_execution") + END);
    assertThat(events.finish(true, true).confirmsTermination()).isFalse();
    assertThat(seen).containsExactly(7L);
  }

  @Test
  void crossedThreadCannotSupplyUsage() throws Exception {
    read(START + MESSAGE + START + END);
    assertThat(events.finish(true, true).successful()).isFalse();
    assertThat(seen).isEmpty();
  }

  @Test
  void aForeignThreadCannotDonateItsTerminalOrSubtotal() throws Exception {
    read(START + MESSAGE + END.replace("\"usage\"", "\"thread_id\":\"foreign\",\"usage\""));
    assertThat(events.finish(true, true).successful()).isFalse();
    assertThat(seen).isEmpty();
  }

  @Test
  void invalidUtf8DuplicateKeysAndDeepJsonNeverBecomeResults() {
    assertThatThrownBy(() -> events.read(new ByteArrayInputStream(new byte[] {(byte) 0xff, 10})))
        .isInstanceOf(IOException.class);
    assertThatThrownBy(() -> read("{\"type\":\"turn.started\",\"type\":\"turn.completed\"}\n"))
        .isInstanceOf(IOException.class);
    assertThatThrownBy(() -> read("[".repeat(40) + "0" + "]".repeat(40) + "\n"))
        .isInstanceOf(IOException.class);
  }

  @Test
  void truncatedOrOversizedInputFailsClosed() {
    assertThatThrownBy(() -> read(START + MESSAGE + END.strip())).isInstanceOf(IOException.class);
    assertThatThrownBy(() -> read("x".repeat(70000))).isInstanceOf(IOException.class);
  }
}
