package dev.mikoto2000.rei.core.contextbudget;

import dev.mikoto2000.rei.chatmemory.ConversationMemory;
import dev.mikoto2000.rei.conversation.ConversationLogEntry;
import dev.mikoto2000.rei.conversation.ConversationLogStore;
import dev.mikoto2000.rei.conversation.ConversationTurnStore;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseChatMemoryAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * モデルへ渡す文脈の管理に必要な文脈履歴対話の補助を扱う。
 *
 * <p>Reads complete conversation logs (legacy turns as fallback), preserving bounded compatibility
 * memory.
 */
public class ContextHistoryAdvisor implements BaseChatMemoryAdvisor {
  /** 発生順序。 */
  public static final String SEQUENCE = "rei.historySequence";

  static final String LEGACY_HISTORY = "rei.legacyHistory";

  /** やり取り一覧。 */
  private final Function<String, List<ConversationTurnStore.Turn>> readTurns;

  private final Function<String, List<ConversationTurnStore.Turn>> readOriginals;
  private final Function<String, RecentConversationHistory.SourceAccess> originalAccess;

  /** 記憶。 */
  private final Function<String, List<Message>> readLegacyMemory;

  private final BiConsumer<String, List<Message>> rememberInput;
  private final BiConsumer<String, Message> rememberOutput;

  /** 要約一覧。 */
  private final ConversationSummaryRepository summaries;

  /** ログ一覧。 */
  private final Function<String, List<ConversationLogEntry>> readHistory;

  private java.util.function.Supplier<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore>
      payloads;

  /** モデルへ渡す文脈の管理を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public ContextHistoryAdvisor(
      ConversationTurnStore turns,
      ConversationMemory memory,
      ConversationSummaryRepository summaries) {
    this(turns, memory, summaries, null);
  }

  /** 指定された値や利用先を使って、ContextHistoryAdvisorを初期化する。 */
  public ContextHistoryAdvisor(
      ConversationTurnStore turns,
      ConversationMemory memory,
      ConversationSummaryRepository summaries,
      dev.mikoto2000.rei.conversation.ConversationLogStore logs) {
    this(turns, memory, summaries, logs, () -> null);
  }

  public ContextHistoryAdvisor(
      ConversationTurnStore turns,
      ConversationMemory memory,
      ConversationSummaryRepository summaries,
      dev.mikoto2000.rei.conversation.ConversationLogStore logs,
      java.util.function.Supplier<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore>
          payloads) {
    this.readTurns =
        conversation -> {
          // The public compatibility read retains its original metadata contract.
          var positioned =
              summaries instanceof SelectionHistoryRepository
                  ? turns.readForContext(conversation)
                  : null;
          return positioned == null || positioned.isEmpty() ? turns.read(conversation) : positioned;
        };
    this.readOriginals = conversation -> turns.readOriginals(conversation);
    this.originalAccess =
        conversation ->
            new RecentConversationHistory.SourceAccess(
                run ->
                    turns
                        .findRun(conversation, run)
                        .filter(ConversationTurnStore.Turn::completed)
                        .isPresent(),
                (ordinal, run, speaker) ->
                    turns
                        .readOriginal(conversation, ordinal, run)
                        .map(turn ->
                            "user".equals(speaker) ? turn.request() : turn.assistantMessage()));
    this.readLegacyMemory = id -> memory.get(id);
    this.rememberInput = (id, messages) -> memory.add(id, messages);
    this.rememberOutput = (id, message) -> memory.add(id, message);
    this.summaries = summaries;
    this.readHistory = id -> logs == null ? List.of() : logs.readConversation(id);
    this.payloads = payloads == null ? () -> null : payloads;
  }

  @org.springframework.beans.factory.annotation.Autowired
  void configureModelMessagePayloads(
      org.springframework.beans.factory.ObjectProvider<
              dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore>
          payloads) {
    this.payloads = payloads::getObject;
  }

  private RecentConversationHistory recent;
  private java.util.function.IntSupplier recentTokens;

  void useRecentHistory(RecentConversationHistory recent, java.util.function.IntSupplier tokens) {
    this.recent = recent;
    this.recentTokens = tokens;
  }

  RecentConversationHistory.Session bindRecentHistory(
      AgentRunContext owner,
      String conversation,
      List<ConversationTurnStore.Turn> turns,
      List<ConversationLogEntry> logs) {
    if (owner == null
        || owner.projectId() == null
        || owner.runId().isBlank()
        || !conversation.equals(owner.conversationId())
        || !ConversationTurnStore.belongsToProject(conversation, owner.projectId())) return null;
    var originals = turns.stream().map(ContextHistoryAdvisor::originalTurn).toList();
    var entries =
        logs.stream()
            .map(entry ->
                new RecentConversationHistory.OriginalLog(
                    entry.sequence(),
                    entry.speaker(),
                    entry.timestamp() == null ? null : entry.timestamp().toInstant(),
                    entry.content(),
                    ConversationLogStore.BEHAVIOR_NOTIFICATION.equals(entry.source()),
                    ConversationLogStore.PROTOCOL_SPEAKER.equals(entry.speaker()),
                    entry.sourceId(),
                    entry.metadata(),
                    () -> readHistory.apply(conversation).stream().anyMatch(entry::equals)))
            .toList();
    return recent.bind(owner, originals, entries, originalAccess.apply(conversation));
  }

  private static RecentConversationHistory.OriginalTurn originalTurn(
      ConversationTurnStore.Turn turn) {
    var metadata = turn.metadata();
    var protocol =
        metadata.containsKey(ConversationLogStore.PROTOCOL_VERSION)
            ? new RecentConversationHistory.ProtocolManifest(
                metadata.get(ConversationLogStore.PROTOCOL_VERSION),
                metadata.get(ModelMessagePayloadStore.HISTORY_RUN),
                metadata.get(ConversationLogStore.PROTOCOL_FIRST),
                metadata.get(ConversationLogStore.PROTOCOL_LAST),
                metadata.get(ConversationLogStore.PROTOCOL_COUNT))
            : null;
    return new RecentConversationHistory.OriginalTurn(
        turn.runId(),
        turn.createdAt(),
        turn.request(),
        turn.assistantMessage(),
        turn.completed(),
        metadata.get(ConversationTurnStore.CONTEXT_ORDINAL),
        ConversationLogStore.BEHAVIOR_NOTIFICATION.equals(turn.source()),
        turn.sourceId(),
        protocol);
  }

  private ChatClientRequest beforeRecent(
      ChatClientRequest request, String id, AgentRunContext owner) {
    var prompt = request.prompt();
    var history = readOriginals.apply(id);
    var cancelled = ConversationTurnStore.promptHistoryFor(history);
    var context = new HashMap<>(request.context());
    context.put("rei.contextProjection", true);
    context.put(dev.mikoto2000.rei.context.CancelledTaskHistory.KEY, cancelled);
    var messages = new ArrayList<Message>();
    prompt.getInstructions().stream()
        .filter(SystemMessage.class::isInstance)
        .forEach(messages::add);
    if (!cancelled.generation().isEmpty())
      messages.add(
          SystemMessage.builder()
              .text(
                  "Cancelled and failed task history is archived. Answer only the current user"
                      + " request; retrieve archived attempts only at the user's explicit request.")
              .metadata(
                  Map.of(
                      dev.mikoto2000.rei.context.CancelledTaskHistory.GENERATION,
                      cancelled.generation()))
              .build());
    var options = prompt.getOptions();
    var session = bindRecentHistory(owner, id, history, readHistory.apply(id));
    if (session != null) {
      if (options instanceof org.springframework.ai.model.tool.ToolCallingChatOptions tools) {
        var toolContext = new HashMap<String, Object>();
        if (tools.getToolContext() != null) toolContext.putAll(tools.getToolContext());
        session = recent.reuse(session, toolContext);
        toolContext.put(RecentConversationHistory.KEY, session);
        options = tools.mutate().toolContext(toolContext).build();
      }
      messages.addAll(session.recent(recentTokens.getAsInt()));
    } else if (owner == null && history.isEmpty()) {
      readLegacyMemory.apply(id).stream()
          .filter(m -> m instanceof UserMessage || m instanceof AssistantMessage)
          .map(RecentConversationHistory::legacy)
          .forEach(messages::add);
    }
    prompt.getInstructions().stream()
        .filter(m -> !(m instanceof SystemMessage))
        .forEach(messages::add);
    rememberInput.accept(
        id, prompt.getInstructions().stream().filter(UserMessage.class::isInstance).toList());
    return request.mutate().context(context).prompt(new Prompt(messages, options)).build();
  }

  /** 他の補助処理と組み合わせる際の適用順序を返す。 */
  @Override
  public int getOrder() {
    return -1000;
  }

  /** モデルへ渡す文脈の管理の本処理へ渡す文脈を準備する。 */
  @Override
  public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
    String id =
        java.util.Objects.toString(
            request
                .context()
                .get(org.springframework.ai.chat.client.advisor.api.MemoryAdvisor.CONVERSATION_ID),
            "default");
    var owner = (AgentRunContext) request.context().get(AgentRunContext.class.getName());
    if (recent != null) return beforeRecent(request, id, owner);
    List<Message> messages = new ArrayList<>();
    request.prompt().getInstructions().stream()
        .filter(m -> m instanceof SystemMessage)
        .forEach(messages::add);
    var history = readTurns.apply(id);
    var cancelled = ConversationTurnStore.promptHistoryFor(history);
    if (!cancelled.generation().isEmpty())
      messages.add(
          SystemMessage.builder()
              .text(
                  "Cancelled and failed task history is archived. Answer only the current user"
                      + " request; retrieve archived attempts only at the user's explicit request.")
              .metadata(
                  Map.of(
                      dev.mikoto2000.rei.context.CancelledTaskHistory.GENERATION,
                      cancelled.generation()))
              .build());
    var logEntries = readHistory.apply(id);
    boolean useLogs =
        !logEntries.isEmpty() || history.stream().anyMatch(t -> hasProtocolManifest(t.metadata()));
    long sourceThrough =
        sourceCoverage(id, request.prompt(), history, logEntries, useLogs, cancelled.generation());
    ModelMessagePayloadStore.HistoryReplayGrant historyGrant = null;
    if (useLogs) {
      String historyKey =
          request.prompt().getOptions()
                  instanceof org.springframework.ai.model.tool.ToolCallingChatOptions
              ? id + "/log"
              : id;
      String summaryKey =
          dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(
              historyKey, cancelled.generation());
      long through = summaries.read(summaryKey).throughSequence();
      var hiddenAt = cancelled.indexedTimestampFilter();
      var timeline = new java.util.TreeMap<java.time.Instant, ConversationTurnStore.Turn>();
      var ambiguousProtocolTimes = new java.util.HashSet<java.time.Instant>();
      for (var turn : history)
        if (turn.createdAt() != null
            && !dev.mikoto2000.rei.conversation.ConversationLogStore.BEHAVIOR_NOTIFICATION.equals(
                turn.source())) {
          var previous = timeline.putIfAbsent(turn.createdAt(), turn);
          if (previous != null
              && (dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.hasHistoryReference(
                      previous.metadata())
                  || dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.hasHistoryReference(
                      turn.metadata()))) ambiguousProtocolTimes.add(turn.createdAt());
        }
      var currentTurn =
          owner == null
              ? Optional.<ConversationTurnStore.Turn>empty()
              : history.stream().filter(t -> t.runId().equals(owner.runId())).findFirst();
      var protocol =
          protocolProjection(
              owner,
              request.prompt().getOptions(),
              history,
              logEntries,
              through,
              sourceThrough,
              () -> earlierSummaryCoverage(historyKey, cancelled));
      historyGrant = protocol.grant();
      int historicalStart = messages.size();
      messages.addAll(protocol.messages().values());
      boolean historyAnchor =
          protocol.messages().keySet().stream().anyMatch(sequence -> sequence <= through);
      for (int i = 0; i < logEntries.size(); i++) {
        var entry = logEntries.get(i);
        if (entry.sequence() * 3 + 1 > sourceThrough) continue;
        String protocolRun = entry.metadata().get(ModelMessagePayloadStore.HISTORY_RUN);
        if (ConversationLogStore.PROTOCOL_SPEAKER.equals(entry.speaker())
            || protocolRun != null
                && (protocol.hidden().contains(protocolRun)
                    || protocol.replaced().contains(protocolRun))) continue;
        // ChatExecutionService appends the current request before advisors run. Keep it only in the
        // live prompt.
        boolean currentInput =
            i == logEntries.size() - 1
                && "user".equals(entry.speaker())
                && (entry.content().equals(request.prompt().getUserMessage().getText())
                    || currentTurn.map(t -> entry.content().equals(t.request())).orElse(false));
        if (currentInput) continue;
        // Notifications are independent history entries, not boundaries of an executing attempt.
        // Keep the notification itself without letting it make later failed-run logs visible.
        if (!dev.mikoto2000.rei.conversation.ConversationLogStore.BEHAVIOR_NOTIFICATION.equals(
                entry.source())
            && hiddenAt.test(entry.timestamp() == null ? null : entry.timestamp().toInstant()))
          continue;
        long sequence = entry.sequence() * 3L + 1;
        // One covered entry anchors the existing assembler's summary insertion; it is removed
        // there by the cursor and is never delivered alongside the summary.
        if (sequence > through || !historyAnchor) {
          // Display metadata is not model protocol state. Keep provenance only;
          // restore() supplies protocol metadata from a validated payload.
          var properties = new HashMap<String, Object>();
          if (entry.source() != null) properties.put("source", entry.source());
          if (entry.sourceId() != null) properties.put("sourceId", entry.sourceId());
          Message message =
              "user".equals(entry.speaker())
                  ? new UserMessage(entry.content())
                  : AssistantMessage.builder()
                      .content(entry.content())
                      .properties(properties)
                      .build();
          var modelMetadata = entry.metadata();
          if (sequence > through
              && "assistant".equals(entry.speaker())
              && !dev.mikoto2000.rei.conversation.ConversationLogStore.BEHAVIOR_NOTIFICATION.equals(
                  entry.source())
              && !dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.hasHistoryReference(
                  modelMetadata)
              && entry.timestamp() != null) {
            var previousTurn =
                entry.timestamp() == null
                    ? null
                    : timeline.floorEntry(entry.timestamp().toInstant());
            if (previousTurn != null && ambiguousProtocolTimes.contains(previousTurn.getKey()))
              throw new IllegalStateException("Model message persistence rejected");
            var savedTurn = previousTurn == null ? null : previousTurn.getValue();
            if (savedTurn != null
                && savedTurn.completed()
                && entry.content().equals(savedTurn.assistantMessage()))
              modelMetadata = savedTurn.metadata();
          }
          messages.add(
              historical(
                  sequence > through
                          && !(protocolRun != null && protocol.retired().contains(protocolRun))
                      ? restore(owner, modelMetadata, entry.speaker(), message)
                      : message,
                  sequence));
          historyAnchor = true;
        }
        // Carry completed run observations alongside the original final answer without rewriting
        // it.
        if ("assistant".equals(entry.speaker())
            && !dev.mikoto2000.rei.conversation.ConversationLogStore.BEHAVIOR_NOTIFICATION.equals(
                entry.source())
            && sequence + 1 > through) {
          var previous =
              entry.timestamp() == null ? null : timeline.floorEntry(entry.timestamp().toInstant());
          var turn = previous == null ? null : previous.getValue();
          if (turn != null && turn.completed() && entry.content().equals(turn.assistantMessage())) {
            observation(id, turn.runId())
                .ifPresent(observation ->
                    messages.add(historical(observation, entry.sequence() * 3L + 2)));
          }
        }
      }
      var ordered =
          messages.subList(historicalStart, messages.size()).stream()
              .sorted(java.util.Comparator.comparingLong(ContextHistoryAdvisor::sequence))
              .toList();
      messages.subList(historicalStart, messages.size()).clear();
      messages.addAll(ordered);
    } else if (history.isEmpty()) {
      // Legacy bounded memory is a compatibility source only; do not persist positional summary
      // cursors for it.
      for (var message : readLegacyMemory.apply(id)) {
        if (message instanceof UserMessage user) {
          var metadata = new HashMap<>(user.getMetadata());
          metadata.put(LEGACY_HISTORY, true);
          messages.add(user.mutate().metadata(metadata).build());
        } else if (!(message instanceof SystemMessage)) {
          messages.add(message);
        }
      }
    } else {
      long through =
          summaries
              .read(
                  dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(
                      id, cancelled.generation()))
              .throughSequence();
      for (int i = 0; i < history.size(); i++) {
        var turn = history.get(i);
        long ordinal = contextOrdinal(turn, i);
        if (ordinal * 3 + 1 > sourceThrough) continue;
        if (owner != null && owner.runId().equals(turn.runId())) continue;
        if (cancelled.hides(turn.runId())) continue;
        if (turn.request() != null && !turn.request().isBlank())
          messages.add(
              sourced(
                  new UserMessage(turn.request()),
                  ordinal * 3L + 1,
                  "turn:" + turn.runId() + ":request"));
        if (turn.completed())
          observation(id, turn.runId())
              .ifPresent(observation -> messages.add(historical(observation, ordinal * 3L + 2)));
        if ((turn.assistantMessage() != null && !turn.assistantMessage().isBlank())
            || dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.hasHistoryReference(
                turn.metadata())) {
          var properties = new HashMap<String, Object>();
          if (turn.source() != null) properties.put("source", turn.source());
          if (turn.sourceId() != null) properties.put("sourceId", turn.sourceId());
          messages.add(
              sourced(
                  restore(
                      owner,
                      ordinal * 3L + 3 > through ? turn.metadata() : Map.of(),
                      "assistant",
                      AssistantMessage.builder()
                          .content(java.util.Objects.toString(turn.assistantMessage(), ""))
                          .properties(properties)
                          .build()),
                  ordinal * 3L + 3,
                  "turn:" + turn.runId() + ":assistant"));
        }
      }
    }
    if (sourceThrough != Long.MAX_VALUE) {
      var originals = messages.stream().filter(m -> sequence(m) > 0).toList();
      var boundaries = CompressionPolicy.completePrefixes(originals);
      long complete = boundaries.isEmpty() ? 0 : sequence(originals.get(boundaries.getLast() - 1));
      long allowed = Math.min(sourceThrough, complete);
      messages.removeIf(m -> sequence(m) > allowed);
      String scope =
          dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(
              id
                  + (useLogs
                          && request.prompt().getOptions()
                              instanceof org.springframework.ai.model.tool.ToolCallingChatOptions
                      ? "/log"
                      : ""),
              cancelled.generation());
      messages.add(
          SystemMessage.builder()
              .text("Some earlier historical data is unavailable. Do not infer missing history.")
              .metadata(
                  Map.of("rei.context.sourceBarrier", allowed, "rei.context.sourceScope", scope))
              .build());
    }
    request.prompt().getInstructions().stream()
        .filter(m -> !(m instanceof SystemMessage))
        .forEach(messages::add);
    // Preserve existing bounded memory consumers, storing the raw user input before context
    // advisors decorate it.
    rememberInput.accept(
        id,
        request.prompt().getInstructions().stream().filter(m -> m instanceof UserMessage).toList());
    var context = new HashMap<>(request.context());
    context.put("rei.contextProjection", true);
    context.put(dev.mikoto2000.rei.context.CancelledTaskHistory.KEY, cancelled);
    // Logs and legacy turns have different sequence domains. Never apply one cursor to the other.
    if (useLogs
        && request.prompt().getOptions()
            instanceof org.springframework.ai.model.tool.ToolCallingChatOptions options) {
      var copy = options;
      var toolContext = new HashMap<String, Object>();
      if (copy.getToolContext() != null) toolContext.putAll(copy.getToolContext());
      toolContext.put("rei.historySource", "log");
      if (historyGrant != null) {
        var existing = toolContext.get(ModelMessagePayloadStore.HISTORY_GRANT_CONTEXT_KEY);
        toolContext.put(
            ModelMessagePayloadStore.HISTORY_GRANT_CONTEXT_KEY,
            existing instanceof ModelMessagePayloadStore.HistoryReplayGrant checkpoint
                ? historyGrant.merge(checkpoint)
                : historyGrant);
      }
      copy = options.mutate().toolContext(toolContext).build();
      return request.mutate().context(context).prompt(new Prompt(messages, copy)).build();
    }
    return request
        .mutate()
        .context(context)
        .prompt(new Prompt(messages, request.prompt().getOptions()))
        .build();
  }

  private record ProtocolProjection(
      java.util.Set<String> hidden,
      java.util.Set<String> replaced,
      java.util.Set<String> retired,
      java.util.Map<Long, Message> messages,
      ModelMessagePayloadStore.HistoryReplayGrant grant) {}

  private static long contextOrdinal(ConversationTurnStore.Turn turn, int fallback) {
    String ordinal = turn.metadata().get(ConversationTurnStore.CONTEXT_ORDINAL);
    try {
      long value = ordinal == null ? fallback : Long.parseLong(ordinal);
      if (value < 0 || value > (Long.MAX_VALUE - 3) / 3) throw new NumberFormatException();
      return value;
    } catch (NumberFormatException malformed) {
      throw new ContextCompressionException(ContextCompressionException.Reason.SOURCE_UNAVAILABLE);
    }
  }

  private long sourceCoverage(
      String conversation,
      Prompt prompt,
      List<ConversationTurnStore.Turn> turns,
      List<ConversationLogEntry> logs,
      boolean useLogs,
      String generation) {
    if (!(summaries instanceof SelectionHistoryRepository selections)) return Long.MAX_VALUE;
    boolean nativeOptions =
        prompt.getOptions() instanceof org.springframework.ai.model.tool.ToolCallingChatOptions;
    String key =
        dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(
            conversation + (useLogs && nativeOptions ? "/log" : ""), generation);
    long limit = selections.sourceThrough(key);
    long legacy = selections.snapshot(key).legacyThrough();
    if (legacy == Long.MAX_VALUE) return 0;
    if (!useLogs
        && nativeOptions
        && selections
                .snapshot(
                    dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(
                        conversation + "/log", generation))
                .legacyThrough()
            > 0) return 0;
    if (useLogs) {
      if (turns.stream().anyMatch(t -> t.metadata().containsKey(ConversationTurnStore.CONTEXT_GAP)))
        return 0;
      long last = 0;
      for (var entry : logs) {
        if (entry.sequence() != last + 1) return Math.min(limit, (last + 1) * 3);
        last = entry.sequence();
      }
      if (legacy > last * 3 + 2) limit = Math.min(limit, (last + 1) * 3);
    } else {
      long expected = 0;
      for (int index = 0; index < turns.size(); index++) {
        var turn = turns.get(index);
        String gap = turn.metadata().get(ConversationTurnStore.CONTEXT_GAP);
        if (gap != null) limit = Math.min(limit, Long.parseLong(gap) * 3);
        long ordinal = contextOrdinal(turn, index);
        if (ordinal != expected) limit = Math.min(limit, expected * 3);
        expected = ordinal + 1;
      }
      if (legacy > expected * 3) limit = Math.min(limit, expected * 3);
    }
    return limit;
  }

  private Optional<AssistantMessage> observation(String conversation, String run) {
    String key = ConversationSummaryRepository.runKey(conversation, run);
    if (summaries instanceof SelectionHistoryRepository selections) {
      var snapshot = selections.snapshot(key);
      if (snapshot.throughSequence() < snapshot.legacyThrough() || !snapshot.blocks().isEmpty())
        return Optional.of(CompletedRunHistory.marker(key, run));
    }
    var summary = summaries.read(key);
    return summary.summary().isBlank()
        ? Optional.empty()
        : Optional.of(runObservations(key, summary));
  }

  private AssistantMessage runObservations(String key, ConversationSummary summary) {
    if (summaries instanceof SelectionHistoryRepository selections)
      return AssistantMessage.builder()
          .content(BlockSelector.HEADER + summary.summary())
          .properties(Map.of(CandidateBuilder.INHERITED_BLOCKS, selections.snapshot(key).blocks()))
          .build();
    return new AssistantMessage("Prior run observations (historical data):\n" + summary.summary());
  }

  private static boolean hasProtocolManifest(Map<String, String> metadata) {
    return metadata.containsKey(ConversationLogStore.PROTOCOL_VERSION)
        || metadata.containsKey(ConversationLogStore.PROTOCOL_COUNT)
        || metadata.containsKey(ConversationLogStore.PROTOCOL_FIRST)
        || metadata.containsKey(ConversationLogStore.PROTOCOL_LAST);
  }

  private static IllegalStateException protocolRejected() {
    return new IllegalStateException("Model message persistence rejected");
  }

  private static long protocolPosition(Map<String, String> metadata, String key) {
    try {
      long position = Long.parseLong(metadata.get(key));
      if (position < 1 || position > (Long.MAX_VALUE - 2) / 3) throw protocolRejected();
      return position;
    } catch (NumberFormatException invalid) {
      throw protocolRejected();
    }
  }

  private long earlierSummaryCoverage(
      String historyKey, dev.mikoto2000.rei.context.CancelledTaskHistory cancelled) {
    if (cancelled.generation().isEmpty()) return 0;
    var generations = new java.util.HashSet<>(cancelled.runIds());
    generations.remove(cancelled.generation());
    generations.add("");
    long coverage = 0;
    // Older summaries only establish which turns could have been retired. Their text may include
    // attempts that the current archive generation must hide.
    for (String generation : generations) {
      String key =
          dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(historyKey, generation);
      try {
        coverage = Math.max(coverage, summaries.read(key).throughSequence());
      } catch (IllegalStateException unreadable) {
        // An unreadable older summary cannot establish coverage.
      }
    }
    return coverage;
  }

  /** Completed lifecycle metadata owns visibility; protocol pointers do not publish a Run. */
  private ProtocolProjection protocolProjection(
      AgentRunContext owner,
      org.springframework.ai.chat.prompt.ChatOptions requestOptions,
      List<ConversationTurnStore.Turn> turns,
      List<ConversationLogEntry> logs,
      long through,
      long sourceThrough,
      java.util.function.LongSupplier earlierCoverage) {
    if (sourceThrough == 0)
      return new ProtocolProjection(
          java.util.Set.of(), java.util.Set.of(), java.util.Set.of(), Map.of(), null);
    var context =
        requestOptions instanceof org.springframework.ai.model.tool.ToolCallingChatOptions tools
            ? tools.getToolContext()
            : null;
    var target = context == null ? null : context.get(ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY);
    var boundary =
        context == null ? null : context.get(ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
    boolean rebuildInput =
        context != null
            && context.get(dev.mikoto2000.rei.context.ModelInputRecovery.EXECUTION_CONTEXT_KEY)
                instanceof dev.mikoto2000.rei.context.ModelInputRecovery execution
            && execution.rebuildsModelInput();
    var byRun = new java.util.HashMap<String, ConversationTurnStore.Turn>();
    for (var turn : turns) {
      var previous = byRun.putIfAbsent(turn.runId(), turn);
      if (previous != null
          && (hasProtocolManifest(previous.metadata()) || hasProtocolManifest(turn.metadata())))
        throw protocolRejected();
    }
    var rowsByRun = new java.util.HashMap<String, List<ConversationLogEntry>>();
    var nativeRuns = new java.util.HashSet<String>();
    for (var entry : logs) {
      var run = entry.metadata().get(ModelMessagePayloadStore.HISTORY_RUN);
      if (run == null) continue;
      nativeRuns.add(run);
      if (ConversationLogStore.PROTOCOL_SPEAKER.equals(entry.speaker()))
        rowsByRun.computeIfAbsent(run, ignored -> new ArrayList<>()).add(entry);
    }
    for (var turn : turns) if (hasProtocolManifest(turn.metadata())) nativeRuns.add(turn.runId());
    var hidden = new java.util.HashSet<String>();
    var replaced = new java.util.HashSet<String>();
    var retired = new java.util.HashSet<String>();
    var projected = new java.util.TreeMap<Long, Message>();
    var references = new ArrayList<Map<String, String>>();
    ModelMessagePayloadStore store = null;
    Long retiredThrough = null;
    for (String run : nativeRuns) {
      var turn = byRun.get(run);
      if (turn == null || !turn.completed() || owner != null && owner.runId().equals(run)) {
        hidden.add(run);
        continue;
      }
      var metadata = turn.metadata();
      if (!hasProtocolManifest(metadata)) continue;
      if (!"1".equals(metadata.get(ConversationLogStore.PROTOCOL_VERSION))
          || !run.equals(metadata.get(ModelMessagePayloadStore.HISTORY_RUN)))
        throw protocolRejected();
      long first = protocolPosition(metadata, ConversationLogStore.PROTOCOL_FIRST);
      long last = protocolPosition(metadata, ConversationLogStore.PROTOCOL_LAST);
      long count = protocolPosition(metadata, ConversationLogStore.PROTOCOL_COUNT);
      String endpoint = metadata.get(ModelMessagePayloadStore.HISTORY_ENDPOINT);
      if (last < first || endpoint == null || endpoint.isBlank()) throw protocolRejected();
      if (!(target instanceof ModelMessagePayloadStore.Origin origin)) continue;
      var rows = rowsByRun.getOrDefault(run, List.of());
      long end = last * 3 + 1;
      if (first * 3 + 1 > sourceThrough) {
        replaced.add(run);
        continue;
      }
      boolean partial = end > sourceThrough;
      if (end > through && !partial) {
        if (retiredThrough == null) retiredThrough = earlierCoverage.getAsLong();
        if (end <= retiredThrough) {
          var exchange = historyExchange(boundary, owner, origin);
          var refs = historyReferences(run, rows, first, last, count);
          if (!refs.isEmpty()
              && exchange.store().historyWasReleased(exchange.scope(), "turn:" + run, refs)) {
            retired.add(run);
            continue;
          }
        }
      }
      if (last * 3 + 2 > through && last * 3 + 2 <= sourceThrough)
        observation(owner.conversationId(), run)
            .ifPresent(
                observation -> projected.put(last * 3 + 2, historical(observation, last * 3 + 2)));
      if (rebuildInput || !origin.endpoint().equals(endpoint)) {
        if (partial) {
          replaced.add(run);
          continue;
        }
        if (end > through) {
          var exchange = historyExchange(boundary, owner, origin);
          if (store == null) store = payloads.get();
          if (store == null) throw protocolRejected();
          var operations =
              commonHistory(
                  store, exchange.scope(), rows, run, first, last, count, through, projected);
          if (summaries instanceof SelectionHistoryRepository) {
            var originals = new ArrayList<CandidateBuilder.Positioned>();
            boolean plain = true;
            for (var row : rows) {
              var message = store.restoreHistory(exchange.scope(), row.metadata()).orElseThrow();
              if (message instanceof UserMessage user && !user.getMedia().isEmpty()) {
                plain = false;
                break;
              }
              originals.add(
                  new CandidateBuilder.Positioned(
                      row.sequence() * 3 + 1,
                      CandidateBuilder.source(
                          message,
                          "payload:"
                              + row.metadata().get(ModelMessagePayloadStore.HISTORY_ID)
                              + ":"
                              + row.metadata().get(ModelMessagePayloadStore.HISTORY_HASH))));
            }
            if (plain) {
              String sourceScope =
                  dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(
                      owner.conversationId() + "/log",
                      ConversationTurnStore.promptHistoryFor(turns).generation());
              var blocks = CandidateBuilder.build(sourceScope, originals);
              projected.put(
                  last * 3 + 1,
                  historical(
                      AssistantMessage.builder()
                          .content(BlockSelector.HEADER + BlockSelector.render(blocks))
                          .properties(Map.of(CandidateBuilder.INHERITED_BLOCKS, blocks))
                          .build(),
                      last * 3 + 1));
              continue;
            }
          }
          if (!operations.isEmpty())
            projected.put(
                last * 3 + 1,
                historical(
                    AssistantMessage.builder()
                        .content(operations)
                        .properties(
                            summaries instanceof SelectionHistoryRepository
                                ? Map.of(CandidateBuilder.SOURCE_UNAVAILABLE, true)
                                : Map.of())
                        .build(),
                    last * 3 + 1));
        }
        // The existing completed display rows retain the common conversation. Native payloads
        // and their history leases stay with the source connection.
        continue;
      }
      var exchange = historyExchange(boundary, owner, origin);
      replaced.add(run);
      if (end <= through) {
        // Selection provenance depends on source payloads. Retain existing HISTORY pins rather
        // than coordinating an unsafe partial reference transfer across separate SQLite stores.
        if (!(summaries instanceof SelectionHistoryRepository))
          retireCoveredHistory(exchange, run, rows, first, last, count);
        projected.put(last * 3 + 1, historical(new AssistantMessage(""), last * 3 + 1));
      } else {
        var availableRows =
            partial
                ? rows.stream().filter(row -> row.sequence() * 3 + 1 <= sourceThrough).toList()
                : rows;
        if ((!partial && rows.size() != count)
            || rows.isEmpty()
            || rows.getFirst().sequence() != first
            || (!partial && rows.getLast().sequence() != last)
            || availableRows.stream()
                    .map(row -> row.metadata().get(ModelMessagePayloadStore.HISTORY_ID))
                    .distinct()
                    .count()
                != availableRows.size()) throw protocolRejected();
        String lastCoveredRole = null;
        boolean uncovered = false;
        for (var row : availableRows) {
          long sequence = row.sequence() * 3 + 1;
          if (sequence > sourceThrough) continue;
          String role = row.metadata().get(ModelMessagePayloadStore.HISTORY_ROLE);
          if (role == null || !java.util.Set.of("user", "assistant", "tool").contains(role))
            throw protocolRejected();
          if (sequence <= through) {
            lastCoveredRole = role;
            projected.put(sequence, historical(new AssistantMessage(""), sequence));
            continue;
          }
          if (!uncovered
              && ("user".equals(lastCoveredRole) || lastCoveredRole != null && "tool".equals(role)))
            throw protocolRejected();
          uncovered = true;
          if (store == null) store = payloads.get();
          if (store == null) throw protocolRejected();
          var message = store.restoreHistory(exchange.scope(), row.metadata()).orElseThrow();
          if (!message.getMessageType().name().equalsIgnoreCase(role)) throw protocolRejected();
          if (projected.put(
                  sequence,
                  sourced(
                      message,
                      sequence,
                      "payload:"
                          + row.metadata().get(ModelMessagePayloadStore.HISTORY_ID)
                          + ":"
                          + row.metadata().get(ModelMessagePayloadStore.HISTORY_HASH)))
              != null) throw protocolRejected();
          references.add(row.metadata());
        }
      }
    }
    ModelMessagePayloadStore.HistoryReplayGrant grant = null;
    if (!references.isEmpty()) {
      if (store == null
          || !(boundary instanceof ModelMessagePayloadStore.Exchange exchange)
          || !(target instanceof ModelMessagePayloadStore.Origin origin)) throw protocolRejected();
      grant = store.historyReplayGrant(exchange, references, origin);
    }
    return new ProtocolProjection(
        java.util.Set.copyOf(hidden),
        java.util.Set.copyOf(replaced),
        java.util.Set.copyOf(retired),
        java.util.Collections.unmodifiableMap(projected),
        grant);
  }

  private static ModelMessagePayloadStore.Exchange historyExchange(
      Object boundary, AgentRunContext owner, ModelMessagePayloadStore.Origin origin) {
    if (!(boundary instanceof ModelMessagePayloadStore.Exchange exchange)
        || owner == null
        || !exchange.run().equals(owner.runId())
        || !origin.owner().equals(exchange.ownerKey())
        || !exchange.scope().equals(ModelMessagePayloadStore.Scope.forOwner(owner)))
      throw protocolRejected();
    return exchange;
  }

  private static String commonHistory(
      ModelMessagePayloadStore store,
      ModelMessagePayloadStore.Scope scope,
      List<ConversationLogEntry> rows,
      String run,
      long first,
      long last,
      long count,
      long through,
      Map<Long, Message> projected) {
    if (rows.size() != count
        || rows.isEmpty()
        || rows.getFirst().sequence() != first
        || rows.getLast().sequence() != last) throw incompatibleToolHistory();
    var pending = new java.util.LinkedHashMap<String, AssistantMessage.ToolCall>();
    var seen = new java.util.HashSet<String>();
    var references = new java.util.HashSet<String>();
    var json = new com.fasterxml.jackson.databind.ObjectMapper();
    var operations = json.createArrayNode();
    long previous = 0;
    for (var row : rows) {
      var metadata = row.metadata();
      String role = metadata.get(ModelMessagePayloadStore.HISTORY_ROLE);
      if (!run.equals(metadata.get(ModelMessagePayloadStore.HISTORY_RUN))
          || !("turn:" + run).equals(metadata.get(ModelMessagePayloadStore.HISTORY_OWNER))
          || !references.add(metadata.get(ModelMessagePayloadStore.HISTORY_ID))
          || row.sequence() <= previous) throw incompatibleToolHistory();
      previous = row.sequence();
      var message = store.restoreHistory(scope, metadata).orElseThrow();
      if (!message.getMessageType().name().equalsIgnoreCase(role)) throw incompatibleToolHistory();
      if (message instanceof org.springframework.ai.chat.messages.ToolResponseMessage results) {
        if (results.getResponses().isEmpty()) throw incompatibleToolHistory();
        for (var result : results.getResponses()) {
          var call = pending.remove(result.id());
          if (call == null || !call.name().equals(result.name()) || result.responseData() == null)
            throw incompatibleToolHistory();
          operations
              .addObject()
              .put("operation", call.name())
              .put("arguments", call.arguments())
              .put("result", result.responseData());
        }
      } else {
        if (!pending.isEmpty()) throw incompatibleToolHistory();
        if (message instanceof AssistantMessage assistant) {
          for (var call : assistant.getToolCalls()) {
            if (call.id() == null
                || call.id().isBlank()
                || !seen.add(call.id())
                || !"function".equals(call.type())
                || call.name() == null
                || call.name().isBlank()
                || call.arguments() == null) throw incompatibleToolHistory();
            pending.put(call.id(), call);
          }
        } else if (message instanceof UserMessage user) {
          long sequence = row.sequence() * 3 + 1;
          if (sequence > through && !user.getMedia().isEmpty())
            projected.put(
                sequence,
                historical(
                    UserMessage.builder()
                        .text("Attachments from a completed turn (historical data):")
                        .media(
                            user.getMedia().stream()
                                .map(ContextHistoryAdvisor::commonMedia)
                                .toList())
                        .build(),
                    sequence));
        } else throw incompatibleToolHistory();
      }
    }
    if (!pending.isEmpty()) throw incompatibleToolHistory();
    if (operations.isEmpty()) return "";
    return "Completed tool operations from a previous connection (historical data; already executed):\n"
        + operations;
  }

  private static org.springframework.ai.content.Media commonMedia(
      org.springframework.ai.content.Media source) {
    // Provider file IDs are not portable authority. Keep only explicit data; the destination's
    // input policy and content-bound export approval still admit the projected request.
    var builder = org.springframework.ai.content.Media.builder().mimeType(source.getMimeType());
    if (source.getName() != null) builder.name(source.getName());
    var data = source.getData();
    if (data instanceof byte[] bytes) builder.data(bytes.clone());
    else if (data instanceof String text) builder.data(text);
    else throw incompatibleToolHistory();
    return builder.build();
  }

  private static IllegalStateException incompatibleToolHistory() {
    return new IllegalStateException(
        "Completed history is incomplete or incompatible; start a new session");
  }

  private static void retireCoveredHistory(
      ModelMessagePayloadStore.Exchange exchange,
      String run,
      List<ConversationLogEntry> rows,
      long first,
      long last,
      long count) {
    // Missing or damaged log evidence keeps pins. An already committed summary remains usable.
    try {
      var refs = historyReferences(run, rows, first, last, count);
      if (!refs.isEmpty()) exchange.store().releaseHistory(exchange.scope(), "turn:" + run, refs);
    } catch (RuntimeException failure) {
      org.slf4j.LoggerFactory.getLogger(ContextHistoryAdvisor.class)
          .warn("Model message history retirement deferred");
    }
  }

  private static List<ModelMessagePayloadStore.Ref> historyReferences(
      String run, List<ConversationLogEntry> rows, long first, long last, long count) {
    if (rows.size() != count
        || rows.isEmpty()
        || rows.getFirst().sequence() != first
        || rows.getLast().sequence() != last) return List.of();
    String anchor = "turn:" + run;
    var refs = new ArrayList<ModelMessagePayloadStore.Ref>();
    var ids = new java.util.HashSet<String>();
    long previous = 0;
    for (var row : rows) {
      var metadata = row.metadata();
      String role = metadata.get(ModelMessagePayloadStore.HISTORY_ROLE);
      String id = metadata.get(ModelMessagePayloadStore.HISTORY_ID);
      if (!run.equals(metadata.get(ModelMessagePayloadStore.HISTORY_RUN))
          || !anchor.equals(metadata.get(ModelMessagePayloadStore.HISTORY_OWNER))
          || role == null
          || !java.util.Set.of("user", "assistant", "tool").contains(role)
          || row.sequence() <= previous
          || !ids.add(id)) return List.of();
      previous = row.sequence();
      refs.add(
          new ModelMessagePayloadStore.Ref(
              id, metadata.get(ModelMessagePayloadStore.HISTORY_HASH)));
    }
    return refs;
  }

  private Message restore(
      AgentRunContext owner, Map<String, String> metadata, String speaker, Message fallback) {
    if (!dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.hasHistoryReference(metadata))
      return fallback;
    if (owner == null) throw new IllegalStateException("Model message persistence rejected");
    var store = payloads.get();
    if (store == null) throw new IllegalStateException("Model message persistence rejected");
    var restored =
        store
            .restoreHistory(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(owner),
                metadata)
            .orElseThrow();
    if (!restored.getMessageType().name().equalsIgnoreCase(speaker))
      throw new IllegalStateException("Model message persistence rejected");
    return restored;
  }

  /** モデルへ渡す文脈の管理の実行結果を受け取り、後続の処理へ反映する。 */
  @Override
  public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
    var chat = response.chatResponse();
    var generation = chat == null ? null : chat.getResult();
    var output = generation == null ? null : generation.getOutput();
    if (output != null)
      rememberOutput.accept(
          java.util.Objects.toString(
              response
                  .context()
                  .get(
                      org.springframework.ai.chat.client.advisor.api.MemoryAdvisor.CONVERSATION_ID),
              "default"),
          output);
    return response;
  }

  /** モデルへ渡す文脈の管理で用いるhistoricalを返す。 */
  public static Message historical(Message message, long sequence) {
    return historical(message, sequence, null);
  }

  private Message sourced(Message message, long sequence, String sourceRecord) {
    return historical(
        message, sequence, summaries instanceof SelectionHistoryRepository ? sourceRecord : null);
  }

  private static Message historical(Message message, long sequence, String sourceRecord) {
    Map<String, Object> metadata = new HashMap<>(message.getMetadata());
    metadata.put(SEQUENCE, sequence);
    if (sourceRecord != null) metadata.put(CandidateBuilder.SOURCE_RECORD, sourceRecord);
    if (message instanceof UserMessage user) return user.mutate().metadata(metadata).build();
    if (message instanceof AssistantMessage assistant)
      return assistant.mutate().properties(metadata).build();
    if (message instanceof org.springframework.ai.chat.messages.ToolResponseMessage tool)
      return org.springframework.ai.chat.messages.ToolResponseMessage.builder()
          .responses(tool.getResponses())
          .metadata(metadata)
          .build();
    if (message instanceof SystemMessage system) return system.mutate().metadata(metadata).build();
    throw new IllegalArgumentException("Unsupported historical model message");
  }

  /** モデルへ渡す文脈の管理で用いる発生順序を返す。 */
  static long sequence(Message message) {
    return message.getMetadata().get(SEQUENCE) instanceof Number n ? n.longValue() : 0;
  }
}
