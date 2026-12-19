package dev.mikoto2000.rei.core.contextbudget;

import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

/** Reuses the protocol's complete transaction boundaries; never repairs an incomplete exchange. */
public final class CandidateBuilder {
  public static final String SOURCE_RECORD = "rei.context.source-record";
  public static final String SOURCE_UNAVAILABLE = "rei.context.source-unavailable";
  public static final String INHERITED_BLOCKS = "rei.context.originalBlocks";

  public record Positioned(long sequence, Message message) {}

  private CandidateBuilder() {}

  public static List<ContextBlock> build(String scope, List<Positioned> input) {
    if (input.isEmpty()) return List.of();
    if (input.stream().anyMatch(e -> e.message().getMetadata().containsKey(INHERITED_BLOCKS)))
      return interleaved(scope, input);
    var boundaries =
        CompressionPolicy.completePrefixes(input.stream().map(Positioned::message).toList());
    if (boundaries.isEmpty() || boundaries.getLast() != input.size()) throw invalid();
    var blocks = new ArrayList<ContextBlock>();
    int from = 0;
    long previous = 0;
    for (int end : boundaries) {
      var fields = new ArrayList<ContextBlock.OriginalMessage>();
      for (int i = from; i < end; i++) {
        var entry = input.get(i);
        if (entry.sequence() <= previous) throw invalid();
        previous = entry.sequence();
        var inherited = entry.message().getMetadata().get(INHERITED_BLOCKS);
        if (inherited instanceof List<?> values) {
          if (!fields.isEmpty() || end != from + 1) throw invalid();
          for (Object value : values) {
            if (!(value instanceof ContextBlock block)) throw invalid();
            blocks.add(block.at(entry.sequence()));
          }
        } else fields.add(copy(entry.message()));
      }
      if (!fields.isEmpty())
        blocks.add(
            ContextBlock.create(
                scope, input.get(from).sequence(), input.get(end - 1).sequence(), fields));
      from = end;
    }
    return List.copyOf(blocks);
  }

  private static List<ContextBlock> interleaved(String scope, List<Positioned> input) {
    long previous = 0;
    for (var entry : input) {
      if (entry.sequence() <= previous) throw invalid();
      previous = entry.sequence();
    }
    var boundaries =
        CompressionPolicy.completePrefixes(input.stream().map(Positioned::message).toList());
    if (boundaries.isEmpty() || boundaries.getLast() != input.size()) throw invalid();
    var result = new ArrayList<ContextBlock>();
    int from = 0;
    for (int end : boundaries) {
      var unit = input.subList(from, end);
      from = end;
      boolean inherited =
          unit.stream()
              .anyMatch(entry -> entry.message().getMetadata().containsKey(INHERITED_BLOCKS));
      if (!inherited) {
        result.addAll(build(scope, unit));
        continue;
      }
      var raw =
          unit.stream()
              .filter(entry -> !entry.message().getMetadata().containsKey(INHERITED_BLOCKS))
              .toList();
      var originals = new ArrayList<ContextBlock.OriginalMessage>();
      var origins = new ArrayList<ContextBlock.SourceSpan>();
      var references = new java.util.HashMap<String, String>();
      var known = new java.util.HashMap<String, Integer>();
      var preserved = new ArrayList<ContextBlock>();
      for (var entry : unit) {
        var value = entry.message().getMetadata().get(INHERITED_BLOCKS);
        if (value == null) {
          appendOriginal(originals, known, copy(entry.message()));
          continue;
        }
        if (!(value instanceof List<?> values) || values.isEmpty()) throw invalid();
        for (var item : values) {
          if (!(item instanceof ContextBlock block)) throw invalid();
          preserved.add(block.at(entry.sequence()));
          origins.addAll(block.origins());
          for (int message = 0; message < block.messages().size(); message++) {
            int index = appendOriginal(originals, known, block.messages().get(message));
            for (int response = 0;
                response < block.messages().get(message).results().size();
                response++) {
              String ref = block.references().get(message + ":" + response);
              if (ref != null)
                references.merge(index + ":" + response, ref, (a, b) -> a.compareTo(b) < 0 ? a : b);
            }
          }
        }
      }
      if (raw.isEmpty()) {
        result.addAll(preserved);
        continue;
      }
      SourceBlockUnion.validateTransactions(originals);
      var primary =
          ContextBlock.create(
              scope,
              unit.getFirst().sequence(),
              unit.getLast().sequence(),
              raw.stream().map(entry -> copy(entry.message())).toList());
      origins.add(
          new ContextBlock.SourceSpan(scope, raw.getFirst().sequence(), raw.getLast().sequence()));
      var ordered =
          origins.stream()
              .distinct()
              .sorted(
                  java.util.Comparator.comparing(ContextBlock.SourceSpan::scope)
                      .thenComparingLong(ContextBlock.SourceSpan::firstSequence)
                      .thenComparingLong(ContextBlock.SourceSpan::throughSequence))
              .toList();
      result.add(
          ContextBlock.union(primary, unit.getFirst().sequence(), originals, ordered, references));
    }
    result.sort(BlockSelector.CHRONOLOGY);
    return List.copyOf(result);
  }

  private static int appendOriginal(
      List<ContextBlock.OriginalMessage> originals,
      java.util.Map<String, Integer> known,
      ContextBlock.OriginalMessage message) {
    String locator = message.locator();
    if (locator != null && !locator.isBlank()) {
      Integer index = known.get(locator);
      if (index != null) {
        if (!originals.get(index).equals(message)) throw invalid();
        return index;
      }
      known.put(locator, originals.size());
    }
    originals.add(message);
    return originals.size() - 1;
  }

  static Message source(Message message, String locator) {
    var metadata = new java.util.HashMap<>(message.getMetadata());
    metadata.put(SOURCE_RECORD, locator);
    if (message instanceof AssistantMessage assistant)
      return assistant.mutate().properties(metadata).build();
    if (message instanceof UserMessage user) return user.mutate().metadata(metadata).build();
    if (message instanceof ToolResponseMessage tool)
      return ToolResponseMessage.builder()
          .responses(tool.getResponses())
          .metadata(metadata)
          .build();
    return message;
  }

  static ContextBlock.OriginalMessage original(Message message) {
    return copy(message);
  }

  private static ContextBlock.OriginalMessage copy(Message message) {
    if (Boolean.TRUE.equals(message.getMetadata().get(SOURCE_UNAVAILABLE))
        || message instanceof UserMessage user && !user.getMedia().isEmpty())
      throw new ContextCompressionException(ContextCompressionException.Reason.SOURCE_UNAVAILABLE);
    var calls =
        message instanceof AssistantMessage assistant
            ? assistant.getToolCalls().stream()
                .map(c -> new ContextBlock.Call(c.id(), c.type(), c.name(), c.arguments()))
                .toList()
            : List.<ContextBlock.Call>of();
    var results =
        message instanceof ToolResponseMessage tool
            ? tool.getResponses().stream()
                .map(r -> new ContextBlock.Result(r.id(), r.name(), r.responseData()))
                .toList()
            : List.<ContextBlock.Result>of();
    return new ContextBlock.OriginalMessage(
        message.getMessageType().name(),
        message.getText(),
        calls,
        results,
        message.getMetadata().get(SOURCE_RECORD) instanceof String locator ? locator : null);
  }

  private static ContextCompressionException invalid() {
    return new ContextCompressionException(ContextCompressionException.Reason.INVALID_RESPONSE);
  }
}
