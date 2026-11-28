package dev.mikoto2000.rei.core.autonomous;

import dev.mikoto2000.rei.conversation.ConversationHistoryTools;
import dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.stereotype.Component;

/** Publishes conversation readers through the model's callback port. */
@Component
public final class ConversationHistoryCallbacks implements ToolCallbackProvider {
  private final ConversationHistoryTools history;

  public ConversationHistoryCallbacks(ConversationHistoryTools history) {
    this.history = history;
  }

  @Override
  public ToolCallback[] getToolCallbacks() {
    return DeliveryToolRegistration.provider(history).getToolCallbacks();
  }
}
