package dev.mikoto2000.rei.llm;

import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;

/**
 * Provider-created, endpoint-bound authority; a purpose string cannot authorize an effort change.
 */
final class ImportanceScoringPermit {
  static final String KEY = "rei.llm.importance-scoring-permit";
  private final ResolvedLlmEndpoint endpoint;
  private final boolean none;

  ImportanceScoringPermit(ResolvedLlmEndpoint endpoint, boolean none) {
    this.endpoint = endpoint;
    this.none = none;
  }

  static boolean present(ChatOptions options) {
    if (!(options instanceof ToolCallingChatOptions tools)) return false;
    var context = tools.getToolContext();
    return context != null && context.get(KEY) instanceof ImportanceScoringPermit;
  }

  static boolean permitsNone(OpenAiResponsesChatOptions options, ResolvedLlmEndpoint endpoint) {
    var permit = matchingPermit(options, endpoint);
    return permit != null && permit.none;
  }

  static boolean permitsScoring(OpenAiResponsesChatOptions options, ResolvedLlmEndpoint endpoint) {
    return matchingPermit(options, endpoint) != null;
  }

  private static ImportanceScoringPermit matchingPermit(
      OpenAiResponsesChatOptions options, ResolvedLlmEndpoint endpoint) {
    var context = options.getToolContext();
    var callbacks = options.getToolCallbacks();
    return context != null
            && context.get(KEY) instanceof ImportanceScoringPermit permit
            && permit.endpoint.equals(endpoint)
            && endpoint.model() != null
            && java.util.Objects.equals(endpoint.model(), options.getModel())
            && Boolean.TRUE.equals(
                context.get(
                    dev.mikoto2000.rei.modeloptions.ModelOptions.SINGLE_REQUEST_CONTEXT_KEY))
            && (callbacks == null || callbacks.isEmpty())
        ? permit
        : null;
  }
}
