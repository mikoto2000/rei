package dev.mikoto2000.rei.core.contextbudget;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.ai.chat.prompt.Prompt;

/** Bounded scoring pages, with no intermediate summaries, retries or partial persistence. */
public final class OriginalHistorySelector {
  private final ImportanceScorer scorer;
  private final TokenEstimator estimator;
  private final java.util.function.UnaryOperator<ContextBlock> register;
  private final java.util.function.Consumer<ContextBlock> verify;

  public OriginalHistorySelector(ImportanceScorer scorer, TokenEstimator estimator) {
    this(scorer, estimator, java.util.function.UnaryOperator.identity(), block -> {});
  }

  public OriginalHistorySelector(
      ImportanceScorer scorer,
      TokenEstimator estimator,
      java.util.function.UnaryOperator<ContextBlock> register,
      java.util.function.Consumer<ContextBlock> verify) {
    this.scorer = scorer;
    this.estimator = estimator;
    this.register = register;
    this.verify = verify;
  }

  private record Page(List<ContextBlock> candidates, String data) {}

  public List<ContextBlock> select(
      ContextSelectionSnapshot prior,
      List<CandidateBuilder.Positioned> input,
      long inputTokens,
      int projectionTokens,
      Duration timeout,
      Prompt owner,
      Runnable budget,
      Runnable active) {
    long started = System.nanoTime();
    var candidates = new LinkedHashMap<String, ContextBlock>();
    prior
        .blocks()
        .forEach(b -> {
          verify.accept(b);
          candidates.put(b.id(), b);
        });
    CandidateBuilder.build(prior.scope(), input).stream()
        .map(register)
        .forEach(b -> {
          var existing = candidates.putIfAbsent(b.id(), b);
          if (existing != null && !existing.sha256().equals(b.sha256()))
            throw new IllegalStateException("Source changed");
        });
    var all = SourceBlockUnion.merge(List.copyOf(candidates.values()));
    var pages = pages(all, inputTokens);
    var scores = new HashMap<String, Integer>();
    for (var page : pages) {
      active.run();
      Duration remaining = timeout.minusNanos(System.nanoTime() - started);
      if (remaining.isNegative() || remaining.isZero())
        throw new ContextCompressionException(ContextCompressionException.Reason.TIMEOUT);
      int output = Math.addExact(32, Math.multiplyExact(page.candidates().size(), 128));
      String response =
          scorer.score(page.candidates(), page.data(), output, remaining, owner, budget);
      active.run();
      ScoreResponseValidator.validate(response, page.candidates())
          .forEach((id, value) -> scores.merge(id, value, Math::max));
    }
    active.run();
    all.forEach(verify);
    var selected = BlockSelector.select(all, scores, projectionTokens, estimator);
    if (selected.isEmpty())
      throw new ContextCompressionException(ContextCompressionException.Reason.SUMMARY_TOO_LONG);
    return selected;
  }

  private List<Page> pages(List<ContextBlock> blocks, long budget) {
    if (budget < 256)
      throw new ContextCompressionException(ContextCompressionException.Reason.INPUT_BUDGET);
    var pages = new ArrayList<Page>();
    var current = new ArrayList<ContextBlock>();
    StringBuilder data = new StringBuilder();
    for (var block : blocks) {
      String text = "candidate id=" + block.id() + "\n" + block.sourceRender();
      if (estimator.text(data + text) <= budget) {
        current.add(block);
        data.append(text);
        continue;
      }
      if (!current.isEmpty()) {
        pages.add(new Page(List.copyOf(current), data.toString()));
        current.clear();
        data.setLength(0);
      }
      if (estimator.text(text) <= budget) {
        current.add(block);
        data.append(text);
      } else {
        String header = "candidate id=" + block.id() + " (partial page of the same source)\n";
        int offset = 0;
        while (offset < text.length()) {
          int low = 0, high = text.codePointCount(offset, text.length());
          while (low < high) {
            int mid = low + (high - low + 1) / 2;
            int end = text.offsetByCodePoints(offset, mid);
            if (estimator.text(header + text.substring(offset, end)) <= budget) low = mid;
            else high = mid - 1;
          }
          if (low == 0)
            throw new ContextCompressionException(ContextCompressionException.Reason.INPUT_BUDGET);
          int end = text.offsetByCodePoints(offset, low);
          pages.add(new Page(List.of(block), header + text.substring(offset, end)));
          if (pages.size() > 64)
            throw new ContextCompressionException(ContextCompressionException.Reason.INPUT_BUDGET);
          offset = end;
        }
      }
      if (pages.size() > 64)
        throw new ContextCompressionException(ContextCompressionException.Reason.INPUT_BUDGET);
    }
    if (!current.isEmpty()) pages.add(new Page(List.copyOf(current), data.toString()));
    if (pages.isEmpty() || pages.size() > 64)
      throw new ContextCompressionException(ContextCompressionException.Reason.INPUT_BUDGET);
    return List.copyOf(pages);
  }
}
