package dev.mikoto2000.rei.core.contextbudget;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Physical-source union across Run and log projections within one owning conversation. */
final class SourceBlockUnion {
  private SourceBlockUnion() {}

  static List<ContextBlock> merge(List<ContextBlock> input) {
    var result = new ArrayList<ContextBlock>();
    for (var candidate : input) {
      var sources = physical(candidate);
      boolean contained = false;
      for (int index = 0; index < result.size(); ) {
        var existing = result.get(index);
        var prior = physical(existing);
        if (sources.isEmpty()
            || prior.isEmpty()
            || !ContextBlock.conversation(candidate.scope())
                .equals(ContextBlock.conversation(existing.scope()))
            || java.util.Collections.disjoint(sources.keySet(), prior.keySet())) {
          index++;
          continue;
        }
        for (var source : sources.entrySet()) {
          var shared = prior.get(source.getKey());
          if (shared != null && !shared.equals(source.getValue())) throw unavailable();
        }
        // Only containment is safe: arbitrary partial overlap could split a tool transaction.
        if (prior.keySet().containsAll(sources.keySet())) {
          contained = true;
          break;
        }
        if (!sources.keySet().containsAll(prior.keySet())) throw unavailable();
        result.remove(index);
      }
      if (!contained) result.add(candidate);
    }
    result.sort(BlockSelector.CHRONOLOGY);
    return List.copyOf(result);
  }

  private static Map<String, ContextBlock.OriginalMessage> physical(ContextBlock block) {
    var result = new HashMap<String, ContextBlock.OriginalMessage>();
    for (var message : block.messages()) {
      String locator = message.locator();
      if (locator == null || !locator.startsWith("payload:")) return Map.of();
      if (result.putIfAbsent(locator.substring(0, locator.lastIndexOf(':')), message) != null)
        throw unavailable();
    }
    return Map.copyOf(result);
  }

  private static ContextCompressionException unavailable() {
    return new ContextCompressionException(ContextCompressionException.Reason.SOURCE_UNAVAILABLE);
  }
}
