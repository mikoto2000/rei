package dev.mikoto2000.rei.llm;

import dev.mikoto2000.rei.modeloptions.ModelOptions;
import java.util.Map;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/** A one-shot request using a captured chat connection, with independent replay ownership. */
public record AuxiliaryChatRequest(ChatModel model, ToolCallingChatOptions options) {
  /**
   * Retain only the transport binding; never inherit the parent's replay or tool-loop authority.
   */
  public ToolCallingChatOptions singleRequest(
      ToolCallingChatOptions requested, Map<String, Object> callerContext) {
    var connection = options.getToolContext().get(ModelOptions.RUN_CONNECTION_CONTEXT_KEY);
    var context = new java.util.HashMap<>(requested.getToolContext());
    if (!java.util.Objects.equals(
        connection, context.remove(ModelOptions.RUN_CONNECTION_CONTEXT_KEY)))
      throw new IllegalArgumentException("Auxiliary request connection mismatch");
    var clean =
        ModelOptions.singleRequest(
            requested.mutate().toolContext(null).toolContext(context).build(), callerContext);
    var values = new java.util.HashMap<>(clean.getToolContext());
    values.put(ModelOptions.RUN_CONNECTION_CONTEXT_KEY, connection);
    return clean.mutate().toolContext(null).toolContext(values).build();
  }
}
