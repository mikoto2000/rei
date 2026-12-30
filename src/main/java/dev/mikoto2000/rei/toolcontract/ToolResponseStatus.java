package dev.mikoto2000.rei.toolcontract;

import java.util.List;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import tools.jackson.databind.json.JsonMapper;

/** Interprets execution markers in tool responses without dispatching or changing run state. */
public final class ToolResponseStatus {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private ToolResponseStatus() {}

  /** Waiting may only be attributed to a result from the current batch that ran. */
  public static boolean hasExecutedToolResult(List<Message> history, String toolName) {
    if (history.isEmpty() || !(history.getLast() instanceof ToolResponseMessage batch))
      return false;
    return batch.getResponses().stream()
        .anyMatch(response ->
            toolName.equals(response.name()) && !explicitlyUnexecuted(response.responseData()));
  }

  private static boolean explicitlyUnexecuted(String data) {
    if (data == null || !data.stripLeading().startsWith("{")) return false;
    try {
      var executed = JSON.readTree(data).path("executed");
      return executed.isBoolean() && !executed.asBoolean();
    } catch (RuntimeException malformed) {
      // Legacy responses may be plain text and carry no execution flag.
      return false;
    }
  }
}
