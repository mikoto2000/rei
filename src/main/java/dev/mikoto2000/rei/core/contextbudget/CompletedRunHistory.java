package dev.mikoto2000.rei.core.contextbudget;

import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.prompt.Prompt;

/** Deferred, source-backed observations of visible completed Runs, independent of the live Run. */
final class CompletedRunHistory {
  static final String SLOT = "rei.context.completedRunSlot";
  static final String BARRIER = "rei.context.completedRunBarrier";
  static final String PROJECTION = "rei.context.completedRunProjectionThrough";

  static long projectionThrough(Message barrier, long fallback) {
    return Boolean.TRUE.equals(barrier.getMetadata().get(BARRIER))
            && barrier.getMetadata().get(PROJECTION) instanceof Number value
        ? value.longValue()
        : fallback;
  }

  record Slot(String scope, String run) {}

  record Resolved(Slot slot, long sequence, ModelMessagePayloadStore.ContextPrefix prefix) {}

  private final SelectionHistoryRepository repository;
  private final List<Resolved> runs;
  private final String conversationScope;

  private CompletedRunHistory(
      SelectionHistoryRepository repository, List<Resolved> runs, String conversationScope) {
    this.repository = repository;
    this.runs = List.copyOf(runs);
    this.conversationScope = conversationScope;
  }

  static AssistantMessage marker(String scope, String run) {
    return AssistantMessage.builder()
        .content("Completed Run source observations awaiting resolution.")
        .properties(Map.of(SLOT, new Slot(scope, run)))
        .build();
  }

  static boolean retainedAtBarrier(Message message, long through) {
    return message.getMetadata().get(SLOT) instanceof Slot
        && ContextHistoryAdvisor.sequence(message) == through + 1;
  }

  static CompletedRunHistory resolve(
      Prompt prompt, String conversation, String liveRun, SelectionHistoryRepository repository) {
    var runs = new ArrayList<Resolved>();
    ModelMessagePayloadStore.Exchange exchange = null;
    Map<String, Object> context = Map.of();
    if (prompt.getOptions()
        instanceof org.springframework.ai.model.tool.ToolCallingChatOptions options) {
      var owned = options.getToolContext();
      if (owned != null) context = owned;
    }
    if (context.get(ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY)
            instanceof ModelMessagePayloadStore.Exchange value
        && value.run().equals(liveRun)
        && value.scope().conversation().equals(conversation)) exchange = value;
    for (var message : prompt.getInstructions()) {
      if (!(message.getMetadata().get(SLOT) instanceof Slot slot)) continue;
      long sequence = ContextHistoryAdvisor.sequence(message);
      if (sequence < 1
          || slot.run().equals(liveRun)
          || !slot.scope().equals(ConversationSummaryRepository.runKey(conversation, slot.run())))
        throw unavailable();
      var snapshot = repository.snapshot(slot.scope());
      var prefix =
          snapshot.throughSequence() >= snapshot.legacyThrough()
              ? new ModelMessagePayloadStore.ContextPrefix(
                  List.of(), snapshot.throughSequence(), null, 0)
              : exchange == null
                  ? new ModelMessagePayloadStore.ContextPrefix(
                      List.of(), 0, "RUN_SOURCE_MAPPING_UNAVAILABLE", 1)
                  : exchange
                      .store()
                      .contextPrefix(exchange.scope(), slot.run(), snapshot.legacyThrough());
      runs.add(new Resolved(slot, sequence, prefix));
    }
    runs.sort(java.util.Comparator.comparingLong(Resolved::sequence));
    var unique = new java.util.LinkedHashMap<String, Resolved>();
    runs.forEach(run -> unique.putIfAbsent(run.slot().scope(), run));
    runs = new ArrayList<>(unique.values());
    String scope = conversation + ("log".equals(context.get("rei.historySource")) ? "/log" : "");
    var generation =
        prompt.getInstructions().stream()
            .map(m ->
                m.getMetadata().get(dev.mikoto2000.rei.context.CancelledTaskHistory.GENERATION))
            .filter(String.class::isInstance)
            .map(String.class::cast)
            .findFirst()
            .orElse("");
    scope = dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(scope, generation);
    return new CompletedRunHistory(repository, runs, scope);
  }

  List<Resolved> runs() {
    return runs;
  }

  boolean pending(Resolved run) {
    var snapshot = repository.snapshot(run.slot().scope());
    return snapshot.throughSequence() < snapshot.legacyThrough();
  }

  List<CandidateBuilder.Positioned> unprocessed(Resolved run) {
    long through = repository.snapshot(run.slot().scope()).throughSequence();
    return run.prefix().sources().stream()
        .filter(source -> source.sequence() > through)
        .map(source ->
            new CandidateBuilder.Positioned(
                source.sequence(),
                CandidateBuilder.source(
                    source.message(),
                    "payload:" + source.reference().id() + ":" + source.reference().sha256())))
        .toList();
  }

  Prompt project(Prompt prompt) {
    if (runs.isEmpty()) return prompt;
    long barrier =
        runs.stream()
            .filter(this::pending)
            .mapToLong(run -> run.sequence() - 1)
            .min()
            .orElse(Long.MAX_VALUE);
    long unavailable =
        runs.stream()
            .filter(this::pending)
            .filter(run ->
                run.prefix().reason() != null
                    || run.prefix().verifiedThrough()
                        < repository.snapshot(run.slot().scope()).legacyThrough())
            .mapToLong(run -> run.sequence() - 1)
            .min()
            .orElse(Long.MAX_VALUE);
    var originals = new java.util.HashSet<ContextBlock.OriginalMessage>();
    repository
        .snapshot(conversationScope)
        .blocks()
        .forEach(block -> originals.addAll(block.messages()));
    for (var message : prompt.getInstructions())
      if (!(message.getMetadata().get(SLOT) instanceof Slot)
          && ContextHistoryAdvisor.sequence(message) > 0) {
        if (message.getMetadata().get(CandidateBuilder.SOURCE_RECORD) instanceof String)
          originals.add(CandidateBuilder.original(message));
        if (message.getMetadata().get(CandidateBuilder.INHERITED_BLOCKS) instanceof List<?> blocks)
          for (var item : blocks)
            if (item instanceof ContextBlock block) originals.addAll(block.messages());
      }
    long existing = repository.sourceThrough(conversationScope);
    for (var message : prompt.getInstructions())
      if (!Boolean.TRUE.equals(message.getMetadata().get(BARRIER))
          && conversationScope.equals(message.getMetadata().get("rei.context.sourceScope"))
          && message.getMetadata().get("rei.context.sourceBarrier") instanceof Number value)
        existing = Math.min(existing, value.longValue());
    var bySequence = new java.util.HashMap<Long, Resolved>();
    runs.forEach(run -> bySequence.put(run.sequence(), run));
    var messages = new ArrayList<Message>();
    for (var message : prompt.getInstructions()) {
      if (Boolean.TRUE.equals(message.getMetadata().get(BARRIER))) continue;
      long sequence = ContextHistoryAdvisor.sequence(message);
      var run = bySequence.get(sequence);
      if (run == null) {
        if (!(message.getMetadata().get(SLOT) instanceof Slot)) messages.add(message);
        continue;
      }
      var blocks = new ArrayList<>(repository.snapshot(run.slot().scope()).blocks());
      blocks.addAll(CandidateBuilder.build(run.slot().scope(), unprocessed(run)));
      var displayed =
          blocks.stream()
              .filter(block -> !block.messages().stream().allMatch(originals::contains))
              .toList();
      if (!blocks.isEmpty() && displayed.isEmpty()) continue;
      var metadata = new java.util.HashMap<>(message.getMetadata());
      metadata.put(CandidateBuilder.INHERITED_BLOCKS, displayed);
      messages.add(
          AssistantMessage.builder()
              .content(
                  blocks.isEmpty()
                      ? "Completed Run source history is unavailable."
                      : displayed.isEmpty()
                          ? "Completed Run observations are represented by the original protocol history."
                          : BlockSelector.HEADER + BlockSelector.render(displayed))
              .properties(metadata)
              .build());
    }
    if (barrier != Long.MAX_VALUE)
      messages.add(
          SystemMessage.builder()
              .text(
                  "Some completed Run history awaits source reconstruction. Do not infer missing history.")
              .metadata(
                  Map.of(
                      BARRIER,
                      true,
                      PROJECTION,
                      Math.min(unavailable, existing),
                      "rei.context.sourceScope",
                      conversationScope,
                      "rei.context.sourceBarrier",
                      Math.min(barrier, existing)))
              .build());
    return new Prompt(messages, prompt.getOptions());
  }

  private static ContextCompressionException unavailable() {
    return new ContextCompressionException(ContextCompressionException.Reason.SOURCE_UNAVAILABLE);
  }
}
