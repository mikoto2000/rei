package dev.mikoto2000.rei.core.contextbudget;

import java.time.Duration;
import java.util.List;
import org.springframework.ai.chat.prompt.Prompt;

/** Transport seam; implementations return untrusted score JSON, never retained history. */
@FunctionalInterface
public interface ImportanceScorer {
  /** Bind one immutable request plan per selection, with no shared mutable options. */
  default ImportanceScorer prepare(Prompt owner) {
    return this;
  }

  /** Production checks the complete prompt plus the actual provider-capped generation reserve. */
  default boolean fits(String data, int outputTokens, Prompt owner) {
    return true;
  }

  String score(
      List<ContextBlock> candidates,
      String data,
      int outputTokens,
      Duration timeout,
      Prompt owner,
      Runnable budget);
}
