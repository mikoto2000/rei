package dev.mikoto2000.rei.core.contextbudget;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact physical-occurrence union. Order must be proved by the original blocks, not by text. */
final class SourceBlockUnion {
  private SourceBlockUnion() {}

  static List<ContextBlock> merge(List<ContextBlock> input) {
    var groups = new ArrayList<List<ContextBlock>>();
    for (var block : input) {
      var keys = known(block);
      var joined = new ArrayList<ContextBlock>();
      joined.add(block);
      for (int index = 0; index < groups.size(); ) {
        var group = groups.get(index);
        boolean same =
            ContextBlock.lineage(group.getFirst().scope())
                .equals(ContextBlock.lineage(block.scope()));
        boolean overlaps =
            same
                && group.stream()
                    .anyMatch(prior -> !java.util.Collections.disjoint(known(prior), keys));
        if (overlaps) {
          joined.addAll(group);
          group.forEach(prior -> keys.addAll(known(prior)));
          groups.remove(index);
          index = 0; // Newly connected aliases can join an earlier group too.
        } else index++;
      }
      groups.add(joined);
    }
    var output = new ArrayList<ContextBlock>();
    for (var group : groups) output.add(group.size() == 1 ? group.getFirst() : combine(group));
    output.sort(BlockSelector.CHRONOLOGY);
    return List.copyOf(output);
  }

  private static String physical(ContextBlock.OriginalMessage message) {
    String locator = message.locator();
    if (locator == null || locator.isBlank()) return null;
    if (locator.startsWith("payload:")) return locator.substring(0, locator.lastIndexOf(':'));
    if (locator.startsWith("turn:") || locator.startsWith("log:")) return locator;
    return null;
  }

  private static HashSet<String> known(ContextBlock block) {
    var values = new HashSet<String>();
    for (var message : block.messages()) {
      String key = physical(message);
      if (key != null) values.add(key);
    }
    return values;
  }

  private static ContextBlock combine(List<ContextBlock> blocks) {
    var nodes = new LinkedHashMap<String, ContextBlock.OriginalMessage>();
    var next = new HashMap<String, java.util.Set<String>>();
    var degrees = new HashMap<String, Integer>();
    var refs = new HashMap<String, Map<Integer, String>>();
    for (var block : blocks) {
      String previous = null;
      for (int index = 0; index < block.messages().size(); index++) {
        var message = block.messages().get(index);
        String key = physical(message);
        if (key == null) key = "unproved:" + block.id() + ":" + index;
        var old = nodes.putIfAbsent(key, message);
        if (old != null && !old.equals(message)) throw unavailable();
        degrees.putIfAbsent(key, 0);
        next.computeIfAbsent(key, ignored -> new HashSet<>());
        if (previous != null && !previous.equals(key) && next.get(previous).add(key))
          degrees.merge(key, 1, Integer::sum);
        var values = refs.computeIfAbsent(key, ignored -> new HashMap<>());
        for (int result = 0; result < message.results().size(); result++) {
          String ref = block.references().get(index + ":" + result);
          if (ref != null) values.merge(result, ref, (a, b) -> a.compareTo(b) < 0 ? a : b);
        }
        previous = key;
      }
    }
    var ordered = new ArrayList<ContextBlock.OriginalMessage>();
    var references = new HashMap<String, String>();
    var ready = new java.util.TreeSet<String>();
    degrees.forEach((key, value) -> {
      if (value == 0) ready.add(key);
    });
    while (!ready.isEmpty()) {
      // Two unrelated orders cannot be inferred from timestamps or matching prose.
      if (ready.size() != 1) throw unavailable();
      String key = ready.pollFirst();
      int index = ordered.size();
      ordered.add(nodes.get(key));
      refs.getOrDefault(key, Map.of())
          .forEach((result, ref) -> references.put(index + ":" + result, ref));
      for (var after : next.get(key)) {
        int degree = degrees.merge(after, -1, Integer::sum);
        if (degree == 0) ready.add(after);
      }
    }
    if (ordered.size() != nodes.size()) throw unavailable();
    validateTransactions(ordered);
    var origins =
        blocks.stream()
            .flatMap(block -> block.origins().stream())
            .distinct()
            .sorted(
                java.util.Comparator.comparing(ContextBlock.SourceSpan::scope)
                    .thenComparingLong(ContextBlock.SourceSpan::firstSequence)
                    .thenComparingLong(ContextBlock.SourceSpan::throughSequence))
            .toList();
    var primary =
        blocks.stream()
            .min(
                java.util.Comparator.comparing(ContextBlock::scope)
                    .thenComparingLong(ContextBlock::firstSequence)
                    .thenComparing(ContextBlock::id))
            .orElseThrow();
    long order = blocks.stream().mapToLong(ContextBlock::order).min().orElseThrow();
    return ContextBlock.union(primary, order, ordered, origins, references);
  }

  private static void validateTransactions(List<ContextBlock.OriginalMessage> messages) {
    var pending = new HashMap<String, String>();
    for (var message : messages) {
      if ("ASSISTANT".equals(message.role())) {
        if (!pending.isEmpty()) throw unavailable();
        for (var call : message.calls())
          if (call.id() == null
              || call.name() == null
              || pending.putIfAbsent(call.id(), call.name()) != null) throw unavailable();
      } else if ("TOOL".equals(message.role())) {
        if (pending.isEmpty() || message.results().isEmpty()) throw unavailable();
        for (var result : message.results())
          if (!result.name().equals(pending.remove(result.id()))) throw unavailable();
      } else if (!pending.isEmpty()) throw unavailable();
    }
    if (!pending.isEmpty()) throw unavailable();
  }

  private static ContextCompressionException unavailable() {
    return new ContextCompressionException(ContextCompressionException.Reason.SOURCE_UNAVAILABLE);
  }
}
