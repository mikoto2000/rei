package dev.mikoto2000.rei.llm;

import dev.mikoto2000.rei.modeloptions.AuxiliaryChatRequest;
import dev.mikoto2000.rei.modeloptions.ModelOptions;
import java.util.Map;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/** Resolve once before sending; API/model/effort never change in response to a failed request. */
public record ScoringRequestPlan(ChatModel model, ToolCallingChatOptions options, AuxiliaryChatRequest inherited) {
  public ToolCallingChatOptions singleRequest(ToolCallingChatOptions requested, Map<String, Object> context) {
    return inherited == null ? ModelOptions.singleRequest(requested, context) : inherited.singleRequest(requested, context);
  }
}
