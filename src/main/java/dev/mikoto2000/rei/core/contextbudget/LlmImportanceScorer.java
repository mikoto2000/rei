package dev.mikoto2000.rei.core.contextbudget;

import java.time.Duration;
import java.util.List;
import dev.mikoto2000.rei.llm.LlmModelProvider;
import dev.mikoto2000.rei.llm.ModelCallBudget;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

/** Shares the existing single-request transport, timeout, cancellation and usage accounting. */
public final class LlmImportanceScorer implements ImportanceScorer {
  private final LlmConversationCompressor transport;
  public LlmImportanceScorer(ObjectProvider<LlmModelProvider> models, ContextCompressionProperties properties) {
    transport = new LlmConversationCompressor(models, properties, true);
  }
  @Override
  public String score(List<ContextBlock> candidates, String data, int outputTokens,
      Duration timeout, Prompt owner, ModelCallBudget budget) {
    return transport.summarizeResult("", List.of(new UserMessage(data)), outputTokens, owner, budget, timeout, outputTokens).text();
  }
}
