package dev.mikoto2000.rei.core.contextbudget;

import java.time.Duration;
import java.util.List;
import org.springframework.ai.chat.prompt.Prompt;

/** Transport seam; implementations return untrusted score JSON, never retained history. */
@FunctionalInterface
public interface ImportanceScorer {
  String score(
      List<ContextBlock> candidates,
      String data,
      int outputTokens,
      Duration timeout,
      Prompt owner,
      Runnable budget);
}
