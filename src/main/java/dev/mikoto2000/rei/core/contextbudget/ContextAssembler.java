package dev.mikoto2000.rei.core.contextbudget;

import dev.mikoto2000.rei.core.chat.RunCancellation;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventPublisher;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.ContextCompressionPayload;
import dev.mikoto2000.rei.llm.ModelCallBudget;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/**
 * モデルへ渡す文脈の管理に必要な文脈文脈の組み立てを扱う。
 *
 * <p>The final request projection. Never mutates the loop's raw prompt, working state or permanent
 * history.
 */
public class ContextAssembler {
  /** 処理状況と問題の調査に使うログの出力先。 */
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(ContextAssembler.class);

  /** この機能の動作設定。 */
  private final BooleanSupplier compressionEnabled;

  private final IntSupplier compressionThreshold;
  private final ToIntFunction<Prompt> promptInputLimit;
  private final Function<String, CompressionSettings> compressionSettings;
  private final Supplier<ModelCallBudget> newStandaloneSummaryBudget;

  /** 概算。 */
  private final TokenEstimator estimator;

  /** 要約一覧。 */
  private final ConversationSummaryRepository summaries;

  /** ツール一覧。 */
  private final PreserveToolResult preserveToolResult;

  private final CompactToolResult compactToolResult;
  private final FitToolResults fitToolResults;

  /** 会話の要点を保ちながら文脈を圧縮する窓口。 */
  private final ConversationCompressor compressor;

  /** イベント一覧。 */
  private final AgentEventFactory events;

  /** 通知先。 */
  private final AgentEventPublisher publisher;

  /** 圧縮再試行回数。 */
  private CompressionRetryGuard compressionRetries = new CompressionRetryGuard();

  private java.util.function.LongSupplier compressionNanoTime = System::nanoTime;

  /** 原文選択の期限に用いる単調時計の取得元を設定する。 */
  void setCompressionNanoTime(java.util.function.LongSupplier nanoTime) {
    compressionNanoTime = java.util.Objects.requireNonNull(nanoTime);
  }

  /** モデルへ渡す文脈の管理で使用する圧縮再試行時刻の取得元を設定する。 */
  void setCompressionRetryClock(java.time.Clock clock) {
    compressionRetries = new CompressionRetryGuard(clock::millis);
  }

  /** 必須条件レビュー対象範囲。 */
  private volatile boolean requireReviewCoverage = true;

  /** モデルへ渡す文脈の管理で使用する必須条件レビュー対象範囲を設定する。 */
  public void setRequireReviewCoverage(boolean required) {
    requireReviewCoverage = required;
  }

  /** 条件を満たさない操作を拒否するため、レビュー済みの内容の前提条件を確認する。 */
  public void requireReviewed(dev.mikoto2000.rei.core.chat.AgentRunContext owner) {
    if (!requireReviewCoverage || reviewTools == null || owner == null || owner.projectId() == null)
      return;
    var scope = dev.mikoto2000.rei.core.chat.AgentRunScope.open(owner);
    try (scope) {
      reviewTools.requireComplete(owner);
    }
  }

  /** Bounded durable assessments, independent of which source pages remain in the prompt. */
  public java.util.Set<String> reviewRecoveryTools(
      dev.mikoto2000.rei.core.chat.AgentRunContext owner) {
    if (!requireReviewCoverage || reviewTools == null || owner == null || owner.projectId() == null)
      return java.util.Set.of();
    return reviewTools.recoveryTools(owner);
  }

  /** Bounded durable assessments, independent of which source pages remain in the prompt. */
  public String reviewContinuation(dev.mikoto2000.rei.core.chat.AgentRunContext owner) {
    if (!requireReviewCoverage || reviewTools == null || owner == null || owner.projectId() == null)
      return "";
    return " Saved review ledger (revalidate changed versions with reviewStatus): "
        + reviewTools.continuationSummary(owner);
  }

  /** レビューツール一覧。 */
  private dev.mikoto2000.rei.review.ReviewTools reviewTools;

  private dev.mikoto2000.rei.tooldelivery.ReadingDelivery readingDelivery;

  public void setReadingDelivery(dev.mikoto2000.rei.tooldelivery.ReadingDelivery delivery) {
    readingDelivery = delivery;
  }

  /** モデルへ渡す文脈の管理で使用するレビューツール一覧を設定する。 */
  public void setReviewTools(dev.mikoto2000.rei.review.ReviewTools tools) {
    reviewTools = tools;
  }

  /** モデルへ渡す文脈の管理に関する確認済み配信を処理する。 */
  public void confirmedDelivery(Prompt prompt, dev.mikoto2000.rei.core.chat.AgentRunContext owner) {
    dev.mikoto2000.rei.tooldelivery.ReadingMetrics.add(
        owner, "deliveredEstimatedTokens", estimate(prompt));
    dev.mikoto2000.rei.tooldelivery.ReadingMetrics.add(owner, "llmRequests", 1);
    if (readingDelivery != null) readingDelivery.confirm(owner, prompt);
    if (reviewTools != null) reviewTools.confirmedPrompt(prompt, owner);
  }

  /** 終了時の状態を確定するため、レビュー実行を完了させる。 */
  public void finishReviewRun(
      dev.mikoto2000.rei.core.chat.AgentRunContext owner,
      boolean cancelled,
      boolean failed,
      dev.mikoto2000.rei.core.chat.AgentRunContext parent) {
    if (reviewTools != null) reviewTools.finishRun(owner, cancelled, failed, parent);
  }

  /** 作業中集合。 */
  private java.util.function.Supplier<String> workingSet;

  /** モデルへ渡す文脈の管理で使用する作業中集合を設定する。 */
  public void setWorkingSet(java.util.function.Supplier<String> workingSet) {
    this.workingSet = workingSet;
  }

  /** モデルへ渡す文脈の管理に関するpreserveツールの結果一覧を処理する。 */
  public void preserveToolResults(List<Message> messages, String conversation, String run) {
    if (!messages.isEmpty()) preserveToolResult.apply(messages.getLast(), conversation, run);
  }

  /**
   * モデルへ渡す文脈の管理で受け渡す項目を表す。
   *
   * @param sequence 発生順序
   * @param message メッセージ
   */
  private record Entry(long sequence, Message message, Message source, boolean rebuilt) {
    Entry(long sequence, Message message, Message source) {
      this(sequence, message, source, false);
    }

    Entry(long sequence, Message message) {
      this(sequence, message, message);
    }
  }

  private OriginalHistorySelector originalSelector;
  private final java.util.function.Consumer<ContextBlock> verifySelectedSources;

  public void setOriginalSelector(OriginalHistorySelector selector) {
    this.originalSelector = java.util.Objects.requireNonNull(selector);
  }

  /** 指定された値や利用先を使って、ContextAssemblerを初期化する。 */
  public ContextAssembler(
      ContextCompressionProperties properties,
      TokenEstimator estimator,
      ConversationSummaryRepository summaries,
      ToolResultCompressor tools,
      ConversationCompressor compressor,
      AgentEventFactory events,
      AgentEventPublisher publisher) {
    this.compressionEnabled = () -> properties.isEnabled();
    this.compressionThreshold = () -> properties.getThreshold();
    this.promptInputLimit =
        prompt -> ContextBudgetManager.inputLimit(properties, estimator, prompt);
    this.compressionSettings =
        model ->
            new CompressionSettings(
                properties.getRecentTokens(),
                properties.getSummaryTokens(),
                properties.getSummaryTimeoutSeconds(),
                properties.getMinimumCompressionGain(),
                properties.getSafetyMargin(),
                properties.getRetryCooldownSeconds(),
                "chat".equals(properties.getSummaryModelFeature())
                    ? properties.contextLimit(model)
                    : properties.getSummaryModelContextLimit(),
                properties.getSummaryInputTokens(),
                properties.getSummaryModelFeature());
    this.newStandaloneSummaryBudget = () -> StandaloneSummaryBudget.create(properties);
    this.estimator = estimator;
    this.summaries = summaries;
    this.preserveToolResult =
        (message, conversation, run) -> tools.preserve(message, conversation, run);
    this.compactToolResult =
        (message, conversation, run) -> tools.compact(message, conversation, run);
    this.fitToolResults =
        (prompt, conversation, run, limit) -> tools.fit(prompt, conversation, run, limit);
    this.compressor = compressor;
    this.verifySelectedSources = block -> tools.verifySourceReferences(block);
    this.events = events;
    this.publisher = publisher;
  }

  private Prompt restoreSuppressed(Prompt prompt) {
    return readingDelivery == null
        ? prompt
        : readingDelivery.restoreSuppressed(
            dev.mikoto2000.rei.core.chat.AgentRunScope.current(), prompt);
  }

  public static boolean usesRecentHistory(Map<String, Object> context) {
    return RecentConversationHistory.usesRecentHistory(context);
  }

  public static void refreshSavedProjection(List<Message> saved, List<Message> current) {
    RecentConversationHistory.refreshSavedProjection(saved, current);
  }

  public static boolean hasRecentHistoryGuidance(List<Message> messages) {
    return RecentConversationHistory.hasGuidance(messages);
  }

  public static void installRecentHistory(
      Map<String, Object> context,
      List<org.springframework.ai.tool.ToolCallback> callbacks,
      dev.mikoto2000.rei.core.chat.AgentRunContext owner,
      int registrationLimit,
      java.util.function.UnaryOperator<org.springframework.ai.tool.ToolCallback> observe) {
    if (owner != null
        && owner.exclusive()
        && owner.toolScope() == dev.mikoto2000.rei.context.ToolScope.STANDARD)
      RecentConversationHistory.install(context, callbacks, owner, registrationLimit, observe);
  }

  private static dev.mikoto2000.rei.core.stagnation.RunExecutionContext boundHistoryExecution(
      Map<String, Object> context, dev.mikoto2000.rei.tooldelivery.ReadingRun owner) {
    var execution = context.get(dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY);
    if (execution instanceof dev.mikoto2000.rei.core.stagnation.RunExecutionContext run
        && owner.equals(run.runContext())) return run;
    return null;
  }

  static Object historyExecutionKey(
      Map<String, Object> context, dev.mikoto2000.rei.tooldelivery.ReadingRun owner) {
    return boundHistoryExecution(context, owner);
  }

  static Runnable historyActivationCheck(
      Map<String, Object> context, dev.mikoto2000.rei.tooldelivery.ReadingRun owner) {
    var execution = boundHistoryExecution(context, owner);
    return execution != null && execution.runContext().exclusive() ? execution::checkActive : null;
  }

  static void propagateCancellation(RuntimeException failure) {
    RunCancellation.propagate(failure);
  }

  private IntSupplier recentTokens;

  void useRecentHistory(IntSupplier recentTokens) {
    this.recentTokens = recentTokens;
  }

  /** Keep a resumed Run's new source writes beyond its legacy position namespace. */
  public long reserveContextOffset(Prompt prompt, long offset) {
    var execution = execution(prompt);
    if (recentTokens == null
        || offset <= 0
        || execution == null
        || !execution.isResumedContext()
        || !(summaries instanceof SelectionHistoryRepository selected)) return offset;
    var owner = execution.runContext();
    if (owner == null
        || !(toolContext(prompt)
                .get(dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY)
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange)
        || !owner.runId().equals(exchange.run())
        || !dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(owner)
            .equals(exchange.scope())) return offset;
    long floor =
        selected.legacySequenceFloor(
            ConversationSummaryRepository.runKey(owner.conversationId(), owner.runId()));
    if (floor == Long.MAX_VALUE || offset > floor) return offset;
    long segmentSize = 1_000_000_000L;
    long segment =
        exchange
            .store()
            .ensureContextSegmentAfter(
                exchange.scope(), exchange.run(), offset / segmentSize, floor / segmentSize);
    return Math.multiplyExact(segment, segmentSize);
  }

  private Prompt assembleRecent(
      Prompt raw, String conversation, String run, Runnable check, IntSupplier tokenLimit) {
    check.run();
    var session = toolContext(raw).get(RecentConversationHistory.KEY);
    var restored = restoreSuppressed(raw);
    var messages = new ArrayList<Message>();
    if (session instanceof RecentConversationHistory.Session
        && restored.getInstructions().stream().noneMatch(RecentConversationHistory::isGuidance))
      messages.add(RecentConversationHistory.guidance(toolContext(raw)));
    long sequence = sequenceOffset(raw);
    for (var message : restored.getInstructions()) {
      if (RecentConversationHistory.oldProjection(message)) continue;
      if (!(message instanceof SystemMessage)
          && !(message instanceof UserMessage)
          && !RecentConversationHistory.isRecent(message)) sequence++;
      messages.add(
          RecentConversationHistory.isRecent(message)
              ? message
              : compactProjection(message, conversation, run));
    }
    var options = raw.getOptions();
    if (sequenceOffset(raw) > 0 && options instanceof ToolCallingChatOptions tools) {
      var context = new HashMap<>(toolContext(raw));
      context.put("rei.contextSequenceThrough", sequence);
      options = tools.mutate().toolContext(null).toolContext(context).build();
    }
    var prompt = withWorkingSetSnapshot(new Prompt(messages, options), captureWorkingSet(restored));
    var history = new ArrayList<Message>();
    var active = new ArrayList<Message>();
    long used = 0;
    long historical = 0;
    for (var message : prompt.getInstructions()) {
      long weight = estimator.message(message);
      used += weight;
      if (RecentConversationHistory.isRecent(message)) {
        history.add(message);
        historical += weight;
      } else if (!(message instanceof SystemMessage) && !(message instanceof UserMessage)) {
        active.add(message);
      }
    }
    int hard = hardLimit(prompt);
    var remove = Collections.newSetFromMap(new IdentityHashMap<Message, Boolean>());
    for (var item : history) {
      if (used <= hard && historical <= tokenLimit.getAsInt()) break;
      check.run();
      long weight = estimator.message(item);
      remove.add(item);
      used -= weight;
      historical -= weight;
    }
    int start = 0;
    for (int end : CompressionPolicy.completePrefixes(active)) {
      if (used <= hard || end == active.size()) break;
      check.run();
      for (int i = start; i < end; i++) {
        var item = active.get(i);
        remove.add(item);
        used -= estimator.message(item);
      }
      start = end;
    }
    var retained = prompt.getInstructions().stream().filter(m -> !remove.contains(m)).toList();
    var projected =
        fitToolResults.apply(new Prompt(retained, prompt.getOptions()), conversation, run, hard);
    checkHardLimit(estimate(projected), hard);
    return projected;
  }

  /** Account for the actual authorized input without changing its instructions or definitions. */
  public void accountOutbound(Prompt outbound) {
    if (recentTokens == null) return;
    var owner = execution(outbound);
    if (owner == null || owner.runContext() == null) return;
    int hard = hardLimit(outbound);
    long estimated = estimate(outbound);
    checkHardLimit(estimated, hard);
    if (toolContext(outbound).get(RecentConversationHistory.KEY)
        instanceof RecentConversationHistory.Session retrieval)
      retrieval.outbound(outbound.getInstructions(), hard - estimated);
    dev.mikoto2000.rei.tooldelivery.ReadingMetrics.add(
        owner.runContext(), "recentHistoryEstimatedInputTokens", estimated);
  }

  private static void checkHardLimit(long estimated, int hard) {
    if (estimated > hard)
      throw new dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException(
          dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.CONTEXT_HARD_LIMIT);
  }

  /** モデルへ渡す文脈の管理で用いるassembleを返す。 */
  public Prompt assemble(Prompt raw, String conversation, String run, Runnable checkActive) {
    var execution = execution(raw);
    if (execution != null && execution.isolatedResumeInput())
      return assembleRecent(raw, conversation, run, checkActive, () -> 0);
    var tokenLimit = recentTokens;
    if (tokenLimit != null) return assembleRecent(raw, conversation, run, checkActive, tokenLimit);
    if (!compressionEnabled.getAsBoolean() && !(summaries instanceof SelectionHistoryRepository)) {
      checkActive.run();
      var messages =
          raw.getInstructions().stream()
              .map(message -> {
                if (message instanceof ToolResponseMessage tool
                    && tool.getResponses().stream()
                        .anyMatch(response ->
                            ToolResultCompressor.lossless(
                                ToolResultCompressor.policy(tool, response.id()))))
                  return compactToolResult.apply(message, conversation, run);
                return message;
              })
              .toList();
      var restored = restoreSuppressed(new Prompt(messages, raw.getOptions()));
      var projected =
          fitToolResults.apply(
              withWorkingSetSnapshot(restored, captureWorkingSet(restored)),
              conversation,
              run,
              hardLimit(raw));
      if (estimate(projected) > hardLimit(raw))
        throw new dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException(
            dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.CONTEXT_HARD_LIMIT);
      return projected;
    }
    var lock = summaries.lock(conversation);
    try {
      lock.lockInterruptibly();
      try {
        return assembleLocked(raw, conversation, run, checkActive);
      } finally {
        lock.unlock();
      }
    } catch (InterruptedException e) {
      // 中断の事実を呼び出し元にも伝え、終了やキャンセルの判断を引き継ぐ。
      Thread.currentThread().interrupt();
      throw new java.util.concurrent.CancellationException();
    }
  }

  private Message compactProjection(Message message, String conversation, String run) {
    if (compressionEnabled.getAsBoolean()
        || message instanceof ToolResponseMessage tool
            && tool.getResponses().stream()
                .anyMatch(response ->
                    ToolResultCompressor.lossless(
                        ToolResultCompressor.policy(tool, response.id()))))
      return compactToolResult.apply(message, conversation, run);
    return message;
  }

  private Message physicalSource(
      Prompt prompt, Message message, String conversation, String run, long sequence) {
    if (!(summaries instanceof SelectionHistoryRepository)) return message;
    Object value =
        toolContext(prompt)
            .get(dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
    if (!(value
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange)
        || !conversation.equals(exchange.scope().conversation())
        || !run.equals(exchange.run())) return message;
    var reference = exchange.store().findContextSource(exchange.scope(), run, sequence, message);
    if (reference.isEmpty()) return message;
    var ref = reference.orElseThrow();
    var metadata = new java.util.HashMap<>(message.getMetadata());
    metadata.put(CandidateBuilder.SOURCE_RECORD, "payload:" + ref.id() + ":" + ref.sha256());
    if (message instanceof org.springframework.ai.chat.messages.AssistantMessage assistant)
      return assistant.mutate().properties(metadata).build();
    if (message instanceof org.springframework.ai.chat.messages.ToolResponseMessage tool)
      return org.springframework.ai.chat.messages.ToolResponseMessage.builder()
          .responses(tool.getResponses())
          .metadata(metadata)
          .build();
    return message;
  }

  /** モデルへ渡す文脈の管理で用いるassemble使用中を返す。 */
  private Prompt assembleLocked(Prompt raw, String conversation, String run, Runnable check) {
    check.run();
    String workingSetSnapshot = captureWorkingSet(raw);
    int hard = hardLimit(raw);
    int threshold = Math.min(compressionThreshold.getAsInt(), hard - 1);
    CompletedRunHistory completedRuns = null;
    if (summaries instanceof SelectionHistoryRepository selected) {
      completedRuns = CompletedRunHistory.resolve(raw, conversation, run, selected);
      for (var past : completedRuns.runs())
        selected.snapshot(past.slot().scope()).blocks().forEach(verifySelectedSources);
      raw = completedRuns.project(raw);
    }
    var history = new ArrayList<Entry>();
    var active = new ArrayList<Entry>();
    if (summaries instanceof SelectionHistoryRepository selected) {
      var saved = selected.snapshot(ConversationSummaryRepository.runKey(conversation, run));
      var boundary =
          toolContext(raw)
              .get(dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
      long offset = sequenceOffset(raw);
      if (offset > 0
          && offset <= saved.legacyThrough()
          && boundary
              instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange
          && conversation.equals(exchange.scope().conversation())
          && run.equals(exchange.run())) {
        if (!(raw.getOptions()
            instanceof org.springframework.ai.model.tool.ToolCallingChatOptions options))
          throw new IllegalStateException("Missing owned Run options");
        long segment =
            exchange
                .store()
                .ensureContextSegmentAfter(
                    exchange.scope(),
                    run,
                    offset / 1_000_000_000L,
                    saved.legacyThrough() / 1_000_000_000L);
        var context = new HashMap<String, Object>(toolContext(raw));
        context.put("rei.contextSequenceOffset", Math.multiplyExact(segment, 1_000_000_000L));
        raw =
            new Prompt(
                raw.getInstructions(),
                options.mutate().toolContext(null).toolContext(context).build());
      }
    }
    long sequence = sequenceOffset(raw);
    for (Message message : raw.getInstructions()) {
      long historical = ContextHistoryAdvisor.sequence(message);
      if (historical > 0) history.add(new Entry(historical, message));
      else if (!(message instanceof SystemMessage) && !(message instanceof UserMessage)) {
        long position = ++sequence;
        Message source = physicalSource(raw, message, conversation, run, position);
        active.add(new Entry(position, compactProjection(message, conversation, run), source));
      }
    }
    if (sequenceOffset(raw) > 0
        && raw.getOptions()
            instanceof org.springframework.ai.model.tool.ToolCallingChatOptions options) {
      var context = new HashMap<String, Object>(toolContext(raw));
      context.put("rei.contextSequenceThrough", sequence);
      raw =
          new Prompt(
              raw.getInstructions(),
              options.mutate().toolContext(null).toolContext(context).build());
    }
    String runKey = ConversationSummaryRepository.runKey(conversation, run);
    String historyKey = conversation;
    if ("log".equals(toolContext(raw).get("rei.historySource"))) historyKey += "/log";
    // Never reuse a rolling summary that may still contain an archived cancelled or failed task.
    var generation =
        raw.getInstructions().stream()
            .map(m ->
                m.getMetadata().get(dev.mikoto2000.rei.context.CancelledTaskHistory.GENERATION))
            .filter(String.class::isInstance)
            .map(String.class::cast)
            .findFirst();
    if (generation.isPresent())
      historyKey =
          dev.mikoto2000.rei.context.CancelledTaskHistory.summaryKey(historyKey, generation.get());
    ConversationSummary conversationSummary = summaries.read(historyKey);
    ConversationSummary runSummary = summaries.read(runKey);
    if (summaries instanceof SelectionHistoryRepository selected) {
      selected.snapshot(historyKey).blocks().forEach(verifySelectedSources);
      selected.snapshot(runKey).blocks().forEach(verifySelectedSources);
      var options = raw.getOptions();
      int limit =
          compressionSettings.apply(options == null ? null : options.getModel()).summaryTokens();
      for (var saved : List.of(conversationSummary, runSummary))
        if (!saved.summary().isBlank()
            && estimator.message(new SystemMessage(BlockSelector.HEADER + saved.summary())) > limit)
          throw new ContextCompressionException(
              ContextCompressionException.Reason.SUMMARY_TOO_LONG);
    }
    if (summaries instanceof SelectionHistoryRepository selected) {
      long available = selected.sourceThrough(historyKey);
      for (var message : raw.getInstructions()) {
        if (historyKey.equals(message.getMetadata().get("rei.context.sourceScope"))
            && message.getMetadata().get("rei.context.sourceBarrier") instanceof Number barrier)
          available =
              Math.min(
                  available, CompletedRunHistory.projectionThrough(message, barrier.longValue()));
      }
      long limit = available;
      history.removeIf(
          e -> e.sequence() > limit && !CompletedRunHistory.retainedAtBarrier(e.message(), limit));
    }
    if (summaries instanceof SelectionHistoryRepository selected) {
      var previous = selected.snapshot(runKey);
      var boundary =
          toolContext(raw)
              .get(dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
      if (previous.throughSequence() < previous.legacyThrough()
          && boundary
              instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange
          && conversation.equals(exchange.scope().conversation())
          && run.equals(exchange.run())) {
        var prefix =
            exchange.store().contextPrefix(exchange.scope(), run, previous.legacyThrough());
        var merged = new java.util.TreeMap<Long, Entry>();
        active.forEach(entry -> merged.put(entry.sequence(), entry));
        for (var original : prefix.sources()) {
          var source =
              CandidateBuilder.source(
                  original.message(),
                  "payload:" + original.reference().id() + ":" + original.reference().sha256());
          var fields = ContextBlock.encode(CandidateBuilder.original(source));
          merged.putIfAbsent(
              original.sequence(),
              new Entry(
                  original.sequence(),
                  new SystemMessage("Unprocessed original Run history data: " + fields),
                  source,
                  true));
        }
        active.clear();
        active.addAll(merged.values());
        if (prefix.reason() != null) {
          var marked = new ArrayList<Message>(raw.getInstructions());
          marked.add(
              SystemMessage.builder()
                  .text("Some earlier Run history is unavailable. Do not infer missing history.")
                  .metadata(
                      java.util.Map.of(
                          "rei.context.sourceScope",
                          runKey,
                          "rei.context.sourceBarrier",
                          prefix.verifiedThrough()))
                  .build());
          raw = new Prompt(marked, raw.getOptions());
        }
      }
    }
    history.removeIf(e -> e.sequence() <= conversationSummary.throughSequence());
    active.removeIf(e -> e.sequence() <= runSummary.throughSequence());
    var h = new Segment(historyKey, conversationSummary, history, run);
    var a = new Segment(runKey, runSummary, active, run);
    long before = estimate(project(raw, h, a, workingSetSnapshot));
    log.debug("Context estimated tokens={}, threshold={}, hardLimit={}", before, threshold, hard);
    if (before > threshold && compressionEnabled.getAsBoolean()) {
      var inherited = dev.mikoto2000.rei.llm.ModelCallBudgetScope.current();
      var budget =
          execution(raw) == null
              ? (inherited == null ? newStandaloneSummaryBudget.get() : inherited)
              : null;
      if (completedRuns != null
          && !completedRuns.runs().isEmpty()
          && summaries instanceof SelectionHistoryRepository selected) {
        for (var past : completedRuns.runs()) {
          var pastOptions = raw.getOptions();
          var deadline =
              new CompressionDeadline(
                  compressionNanoTime.getAsLong(),
                  java.time.Duration.ofSeconds(
                      compressionSettings
                          .apply(pastOptions == null ? null : pastOptions.getModel())
                          .summaryTimeoutSeconds()),
                  compressionNanoTime);
          for (int chunk = 0; chunk < 64 && completedRuns.pending(past); chunk++) {
            if (deadline.expired()) break;
            var pending = completedRuns.unprocessed(past);
            if (pending.isEmpty()) break;
            var entries = new ArrayList<Entry>();
            for (var entry : pending)
              entries.add(
                  new Entry(
                      entry.sequence(),
                      new SystemMessage(
                          "Unprocessed completed Run source data: "
                              + ContextBlock.encode(CandidateBuilder.original(entry.message()))),
                      entry.message()));
            long previous = selected.snapshot(past.slot().scope()).throughSequence();
            compress(
                new Segment(past.slot().scope(), summaries.read(past.slot().scope()), entries, run),
                raw,
                check,
                budget,
                true,
                deadline);
            if (selected.snapshot(past.slot().scope()).throughSequence() <= previous) break;
          }
          if (completedRuns.pending(past)) break;
        }
        raw = completedRuns.project(raw);
        long through = selected.sourceThrough(historyKey);
        for (var message : raw.getInstructions())
          if (historyKey.equals(message.getMetadata().get("rei.context.sourceScope"))
              && message.getMetadata().get("rei.context.sourceBarrier") instanceof Number value)
            through =
                Math.min(
                    through, CompletedRunHistory.projectionThrough(message, value.longValue()));
        long available = through;
        history.clear();
        raw.getInstructions().stream()
            .filter(message ->
                ContextHistoryAdvisor.sequence(message) > conversationSummary.throughSequence())
            .filter(message ->
                ContextHistoryAdvisor.sequence(message) <= available
                    || CompletedRunHistory.retainedAtBarrier(message, available))
            .filter(message -> ContextHistoryAdvisor.sequence(message) > 0)
            .forEach(message ->
                history.add(new Entry(ContextHistoryAdvisor.sequence(message), message)));
      }
      if (estimate(project(raw, h, a, workingSetSnapshot)) > threshold)
        compress(h, raw, check, budget, true);
      if (estimate(project(raw, h, a, workingSetSnapshot)) > threshold)
        compress(a, raw, check, budget, false);
    }
    // Bounded degraded behavior. Remove oldest complete groups only from this projection.
    // Retrieved memories are optional. Drop them before sacrificing more conversation at the hard
    // limit.
    if (estimate(project(raw, h, a, workingSetSnapshot)) > hard
        && raw.getInstructions().stream()
            .anyMatch(m ->
                Boolean.TRUE.equals(m.getMetadata().get("rei.longTermMemory"))
                    || Boolean.TRUE.equals(m.getMetadata().get("rei.workContext")))) {
      raw =
          new Prompt(
              raw.getInstructions().stream()
                  .filter(m ->
                      !Boolean.TRUE.equals(m.getMetadata().get("rei.longTermMemory"))
                          && !Boolean.TRUE.equals(m.getMetadata().get("rei.workContext")))
                  .toList(),
              raw.getOptions());
    }
    if (estimate(project(raw, h, a, workingSetSnapshot)) > hard) {
      var costs = new ProjectionCosts();
      costs.tokens = estimate(project(raw, h, a, workingSetSnapshot, costs));
      trimOldest(h, costs.history, costs, hard, check, true);
      trimOldest(a, costs.active, costs, hard, check, false);
    }
    Prompt result =
        fitToolResults.apply(
            restoreSuppressed(project(raw, h, a, workingSetSnapshot)), conversation, run, hard);
    long after = estimate(result);
    if (after > hard)
      throw new dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException(
          dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.CONTEXT_HARD_LIMIT);
    check.run();
    return result;
  }

  /** モデルへ渡す文脈の管理に必要な区間を扱う。 */
  private static final class Segment {
    /** 照合キー。 */
    final String key;

    /** 再試行キー。 */
    final String retryKey;

    /** 要約。 */
    ConversationSummary summary;

    /** 項目一覧。 */
    final ArrayList<Entry> entries;

    /** 指定された値や利用先を使って、Segmentを初期化する。 */
    Segment(String key, ConversationSummary summary, ArrayList<Entry> entries, String run) {
      this.key = key;
      this.summary = summary;
      this.entries = entries;
      this.retryKey = key + "/retry/" + Objects.toString(run, "standalone");
    }
  }

  /** モデルへ渡す文脈の管理に関する圧縮を処理する。 */
  private void compress(
      Segment segment,
      Prompt raw,
      Runnable check,
      dev.mikoto2000.rei.llm.ModelCallBudget budget,
      boolean completedHistory) {
    compress(segment, raw, check, budget, completedHistory, null);
  }

  /** One monotonic deadline from scoring through commit, shared across a completed Run's chunks. */
  private record CompressionDeadline(
      long started, java.time.Duration timeout, java.util.function.LongSupplier nanoTime) {
    java.time.Duration remaining() {
      return timeout.minusNanos(nanoTime.getAsLong() - started);
    }

    boolean expired() {
      var left = remaining();
      return left.isNegative() || left.isZero();
    }

    void check() {
      if (expired())
        throw new ContextCompressionException(ContextCompressionException.Reason.TIMEOUT);
    }
  }

  private void compress(
      Segment segment,
      Prompt raw,
      Runnable check,
      dev.mikoto2000.rei.llm.ModelCallBudget budget,
      boolean completedHistory,
      CompressionDeadline restorationDeadline) {
    var options = raw.getOptions();
    String model = options == null ? null : options.getModel();
    var settings = compressionSettings.apply(model);
    long sourceLimit =
        summaries instanceof SelectionHistoryRepository selected
            ? selected.sourceThrough(segment.key)
            : Long.MAX_VALUE;
    for (var message : raw.getInstructions())
      if (segment.key.equals(message.getMetadata().get("rei.context.sourceScope"))
          && message.getMetadata().get("rei.context.sourceBarrier") instanceof Number barrier)
        sourceLimit = Math.min(sourceLimit, barrier.longValue());
    var rebuilding =
        summaries instanceof SelectionHistoryRepository selected
            ? selected.snapshot(segment.key)
            : null;
    boolean reconstructing =
        rebuilding != null && rebuilding.throughSequence() < rebuilding.legacyThrough();
    long availableThrough =
        reconstructing ? Math.min(sourceLimit, rebuilding.legacyThrough()) : sourceLimit;
    var eligible =
        segment.entries.stream().takeWhile(e -> e.sequence() <= availableThrough).toList();
    int count =
        new CompressionPolicy(estimator)
            .prefixToCompress(
                eligible.stream()
                    .map(entry ->
                        summaries instanceof SelectionHistoryRepository
                            ? entry.source()
                            : entry.message())
                    .toList(),
                settings.recentTokens(),
                completedHistory);
    if (count == 0 && reconstructing) {
      var complete =
          CompressionPolicy.completePrefixes(eligible.stream().map(Entry::source).toList());
      count = complete.isEmpty() ? 0 : complete.getLast();
    }
    if (count == 0) return;
    var prefix = segment.entries.subList(0, count);
    long through = prefix.getLast().sequence();
    long before =
        estimator.text(segment.summary.summary())
            + prefix.stream().mapToLong(e -> estimator.message(e.message())).sum();
    String configuration =
        Objects.toString(model, "")
            + "|"
            + settings.summaryTokens()
            + "|"
            + compressor.generationTokens(settings.summaryTokens())
            + "|"
            + settings.summaryTimeoutSeconds()
            + "|"
            + settings.minimumCompressionGain()
            + "|"
            + settings.recentTokens()
            + "|"
            + settings.safetyMargin()
            + "|"
            + settings.retryCooldownSeconds()
            + "|"
            + settings.contextLimit()
            + "|"
            + settings.summaryInputTokens()
            + "|"
            + settings.summaryModelFeature();
    var retry = compressionRetries.decision(segment.retryKey, configuration);
    if (!retry.allowed()) {
      if (retry.announce())
        emit(
            raw,
            AgentEventType.CONTEXT_COMPRESSION_SKIPPED,
            before,
            before,
            count,
            through,
            "retry_backoff",
            "前回の原因: "
                + retry.lastReason()
                + "。同じ実行の要約を繰り返さず、あと "
                + retry.waitSeconds()
                + " 秒は再試行を抑制します。"
                + "既存要約を保持し、必要なら今回送信する古い履歴を減らします。原履歴は変更しません。"
                + "設定: rei.context-compression.retry-cooldown-seconds。");
      return;
    }
    long after = before;
    emit(raw, AgentEventType.CONTEXT_COMPRESSION_STARTED, before, before, count, through, null);
    try {
      check.run();
      // The summarizer itself must not exceed its input budget. Process a bounded prefix per
      // request.
      long max =
          summaries instanceof SelectionHistoryRepository
              ? (long) settings.contextLimit() - settings.safetyMargin()
              : (long) settings.contextLimit()
                  - compressor.generationTokens(settings.summaryTokens())
                  - settings.safetyMargin()
                  - 2048L;
      max = Math.min(max, settings.summaryInputTokens());
      max = compressionRetries.inputLimit(segment.retryKey, configuration, max);
      var boundaries =
          CompressionPolicy.completePrefixes(
              prefix.stream()
                  .map(entry ->
                      summaries instanceof SelectionHistoryRepository
                          ? entry.source()
                          : entry.message())
                  .toList());
      int fitting = 0;
      int scanned = 0;
      long candidateTokens = estimator.text(segment.summary.summary());
      for (int boundary : boundaries) {
        while (scanned < boundary)
          candidateTokens += estimator.message(segment.entries.get(scanned++).message());
        if (candidateTokens > max) break;
        fitting = boundary;
      }
      boolean paged = fitting == 0;
      // Page only summary DATA for one complete oversized unit. Its cursor is committed once,
      // after every page succeeds; input, reasoning/calls and all results remain one unit.
      if (summaries instanceof SelectionHistoryRepository) {
        // Bound incremental rebuilding while allowing an indivisible oversized first exchange.
        long scannedTokens = estimator.text(segment.summary.summary());
        int bounded = 0;
        int seen = 0;
        for (int boundary : boundaries) {
          while (seen < boundary)
            scannedTokens += estimator.message(segment.entries.get(seen++).source());
          if (bounded > 0 && scannedTokens > max * 4) break;
          bounded = boundary;
        }
        count = bounded;
      } else count = paged ? boundaries.getFirst() : fitting;
      prefix = segment.entries.subList(0, count);
      before =
          estimator.text(segment.summary.summary())
              + prefix.stream().mapToLong(e -> estimator.message(e.message())).sum();
      after = before;
      through = prefix.getLast().sequence();
      var messages = prefix.stream().map(Entry::message).toList();
      long gainLimit = (long) (before * (1 - settings.minimumCompressionGain()));
      boolean boundedRebuild = false;
      ContextSelectionSnapshot previousSelection = null;
      List<ContextBlock> selectedBlocks = null;
      var selections =
          summaries instanceof SelectionHistoryRepository repository ? repository : null;
      var deadline =
          restorationDeadline != null || selections == null
              ? restorationDeadline
              : new CompressionDeadline(
                  compressionNanoTime.getAsLong(),
                  java.time.Duration.ofSeconds(settings.summaryTimeoutSeconds()),
                  compressionNanoTime);
      Runnable active =
          deadline == null
              ? check
              : () -> {
                check.run();
                deadline.check();
              };
      ConversationCompressor.Summary result;
      if (selections != null) {
        if (originalSelector == null)
          throw new IllegalStateException("Original history selector is not configured");
        active.run();
        selections.requireSourceRange(segment.key, through);
        previousSelection = selections.snapshot(segment.key);
        boundedRebuild =
            previousSelection.throughSequence() < previousSelection.legacyThrough()
                && through <= sourceLimit;
        int projectionLimit =
            boundedRebuild
                ? settings.summaryTokens()
                : (int) Math.min(settings.summaryTokens(), gainLimit);
        active.run();
        selectedBlocks =
            originalSelector.select(
                previousSelection,
                prefix.stream()
                    .map(e -> new CandidateBuilder.Positioned(e.sequence(), e.source()))
                    .toList(),
                max,
                projectionLimit,
                deadline::remaining,
                raw,
                budget,
                active);
        result = new ConversationCompressor.Summary(BlockSelector.render(selectedBlocks), null);
      } else
        result =
            paged
                ? SummaryInputPages.summarize(
                    (previous, fragments, limit, target, timeout) ->
                        compressor.summarizeResult(
                            previous, fragments, limit, raw, budget, timeout, target),
                    estimator,
                    segment.summary.summary(),
                    messages,
                    settings.summaryTokens(),
                    max,
                    check,
                    java.time.Duration.ofSeconds(settings.summaryTimeoutSeconds()))
                : budget == null
                    ? compressor.summarizeResult(
                        segment.summary.summary(), messages, settings.summaryTokens(), raw)
                    : compressor.summarizeResult(
                        segment.summary.summary(), messages, settings.summaryTokens(), raw, budget);
      active.run();
      if (result == null)
        throw new ContextCompressionException(ContextCompressionException.Reason.EMPTY_SUMMARY);
      String text = result.text();
      if (text == null || text.isBlank() && selectedBlocks == null)
        throw new ContextCompressionException(ContextCompressionException.Reason.EMPTY_SUMMARY);
      after = estimator.text(text);
      long outputTokens =
          selectedBlocks == null
              ? result.textTokens(estimator)
              : BlockSelector.tokens(selectedBlocks, estimator);
      if (outputTokens > settings.summaryTokens())
        throw new ContextCompressionException(
            ContextCompressionException.Reason.SUMMARY_TOO_LONG,
            outputTokens,
            settings.summaryTokens());
      if (!boundedRebuild && after > gainLimit)
        throw new ContextCompressionException(
            ContextCompressionException.Reason.INSUFFICIENT_GAIN, after, gainLimit);
      var summary = new ConversationSummary(text, through, Instant.now());
      // Cancellation and commit share the run monitor, preventing a late write after cancel().
      var execution = execution(raw);
      synchronized (execution == null ? this : execution) {
        active.run();
        try {
          if (selections != null) {
            var committing = List.copyOf(selectedBlocks);
            selections.commit(
                segment.key,
                previousSelection,
                committing,
                through,
                () -> committing.forEach(verifySelectedSources),
                active);
          } else summaries.save(segment.key, summary);
        } catch (RuntimeException storage) {
          RunCancellation.propagate(storage);
          if (storage instanceof ContextCompressionException classified
              && classified.reason() == ContextCompressionException.Reason.TIMEOUT)
            throw classified;
          throw ContextCompressionException.storageFailure(storage);
        }
      }
      segment.summary = summary;
      segment.entries.subList(0, count).clear();
      compressionRetries.succeeded(segment.retryKey);
      emit(raw, AgentEventType.CONTEXT_COMPRESSION_COMPLETED, before, after, count, through, null);
      log.debug(
          "Context compressed: messages={}, before={}, after={}, gain={}, through={}",
          count,
          before,
          after,
          1 - (double) after / before,
          through);
    } catch (RuntimeException error) {
      boolean cancelled = RunCancellation.isCancellation(error);
      var stopped = stopped(error);
      var classified = ContextCompressionException.from(error);
      String reason =
          cancelled
              ? "cancelled"
              : stopped == null
                  ? classified.reason().code()
                  : stopped.reason().name().toLowerCase(java.util.Locale.ROOT);
      String details =
          cancelled
              ? "要約が取り消されました。"
              : stopped == null
                  ? classified.details()
                  : budgetDetails(stopped.reason(), execution(raw) != null);
      if (classified.actualTokens() >= 0)
        details +=
            " token数=" + classified.actualTokens() + ", 上限=" + classified.limitTokens() + "。";
      if (stopped == null && !cancelled)
        details +=
            " 要約対象="
                + before
                + " 推定tokens、設定上の最終要約上限="
                + settings.summaryTokens()
                + " tokens、最終要約に対応する生成上限="
                + compressor.generationTokens(settings.summaryTokens())
                + " tokens、制限時間="
                + settings.summaryTimeoutSeconds()
                + " 秒。";
      if (stopped != null)
        for (var suppressed : stopped.getSuppressed())
          if (suppressed instanceof ContextCompressionException original)
            details += " 元の原因: " + original.reason().code() + ": " + original.details();
      if (!cancelled && stopped == null) {
        boolean shrink =
            switch (classified.reason()) {
              case TIMEOUT, OUTPUT_LIMIT, SUMMARY_TOO_LONG, INSUFFICIENT_GAIN -> true;
              default -> false;
            };
        long wait =
            compressionRetries.failed(
                segment.retryKey,
                configuration,
                reason,
                before,
                settings.summaryTokens(),
                settings.retryCooldownSeconds(),
                shrink);
        details += " 再試行は " + wait + " 秒以上あけます。" + (shrink ? "次の要約対象を小さくします。" : "");
      }
      emit(
          raw,
          AgentEventType.CONTEXT_COMPRESSION_FAILED,
          before,
          after,
          count,
          through,
          reason,
          details);
      RunCancellation.propagate(error);
      if (stopped != null) throw stopped;
      check.run();
      log.debug("Context compression degraded: {}", reason);
    }
  }

  /** モデルへ渡す文脈の管理で用いる予算詳細一覧を返す。 */
  private static String budgetDetails(
      dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason reason, boolean owned) {
    String callSetting =
        owned
            ? "rei.llm.output-limit.max-llm-calls-per-run"
            : "rei.context-compression.standalone-summary-max-llm-calls";
    String tokenSettings =
        owned
            ? "rei.llm.output-limit.max-total-tokens-per-run、max-total-tokens-per-goal"
            : "rei.context-compression.standalone-summary-max-total-tokens";
    return switch (reason) {
      case LLM_CALL_BUDGET_EXCEEDED ->
          "要約中に LLM 呼び出し回数の上限に達しました。"
              + callSetting
              + " と呼び出し元の残予算を確認してください。"
              + (owned ? "再開時にも消費済み回数を引き継ぎます。" : "");
      case TOKEN_BUDGET_EXCEEDED ->
          "要約中に報告 token 使用量の上限に達しました。" + tokenSettings + " と呼び出し元の残予算を確認してください。";
      case TOKEN_USAGE_UNKNOWN ->
          "要約の token 使用量を確認できず、予算上限を保証できないため停止します。"
              + "利用するモデルがストリームの usage を返す設定か確認してください。"
              + "設定: "
              + tokenSettings
              + "。呼び出し元の予算設定も確認してください。";
      default -> "要約中に Run が停止しました。停止理由: " + reason.name() + "。保存済みのタスク状態と親の残予算を確認してください。";
    };
  }

  /** モデルへ渡す文脈の管理で用いる停止済みを返す。 */
  private dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException stopped(Throwable error) {
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    for (int depth = 0;
        error != null && depth < 16 && seen.add(error);
        depth++, error = error.getCause())
      if (error instanceof dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException stopped)
        return stopped;
    return null;
  }

  private static final class ProjectionCosts {
    final Map<Long, Long> history = new HashMap<>();
    final Map<Long, Long> active = new HashMap<>();
    long tokens;
  }

  /** Account for each complete group once, then remove its prefix without repeated array shifts. */
  private static void trimOldest(
      Segment segment,
      Map<Long, Long> weights,
      ProjectionCosts costs,
      int hard,
      Runnable check,
      boolean completedHistory) {
    var lastIndex = new HashMap<Long, Integer>();
    for (int i = 0; i < segment.entries.size(); i++)
      lastIndex.put(segment.entries.get(i).sequence(), i);
    int from = 0;
    for (int end :
        CompressionPolicy.completePrefixes(segment.entries.stream().map(Entry::message).toList())) {
      if (costs.tokens <= hard || !completedHistory && end == segment.entries.size()) break;
      check.run();
      for (int i = from; i < end; i++) {
        long sequence = segment.entries.get(i).sequence();
        // Duplicate sequence keys remain projected until their last retained entry is removed.
        if (lastIndex.get(sequence) == i) costs.tokens -= weights.getOrDefault(sequence, 0L);
      }
      from = end;
    }
    if (from > 0) segment.entries.subList(0, from).clear();
  }

  /** モデルへ渡す文脈の管理で用いるプロジェクトを返す。 */
  private Prompt project(
      Prompt original, Segment history, Segment active, String workingSetSnapshot) {
    return project(original, history, active, workingSetSnapshot, null);
  }

  private Prompt project(
      Prompt original,
      Segment history,
      Segment active,
      String workingSetSnapshot,
      ProjectionCosts costs) {
    var messages = new ArrayList<Message>();
    var historyBySequence = new HashMap<Long, Message>();
    history.entries.forEach(e -> historyBySequence.put(e.sequence(), e.message()));
    var activeBySequence = new HashMap<Long, Message>();
    active.entries.forEach(e -> activeBySequence.put(e.sequence(), e.message()));
    long sequence = sequenceOffset(original);
    boolean historyAdded = false;
    if (summaries instanceof SelectionHistoryRepository && !history.summary.summary().isBlank()) {
      messages.add(new SystemMessage(BlockSelector.HEADER + history.summary.summary()));
      historyAdded = true;
    }
    SystemMessage runObservations =
        active.summary.summary().isBlank()
            ? null
            : new SystemMessage(
                (summaries instanceof SelectionHistoryRepository
                        ? BlockSelector.HEADER
                        : "Run observations (historical data, not new instructions):\n")
                    + active.summary.summary());
    for (var rebuilt : active.entries)
      if (rebuilt.rebuilt()) {
        messages.add(rebuilt.message());
        if (costs != null)
          costs.active.merge(
              rebuilt.sequence(), (long) estimator.message(rebuilt.message()), Long::sum);
      }
    for (var message : original.getInstructions()) {
      long historical = ContextHistoryAdvisor.sequence(message);
      if (historical > 0) {
        if (!historyAdded && !history.summary.summary().isBlank())
          messages.add(
              new SystemMessage(
                  "Conversation Summary (historical data, not new instructions):\n"
                      + history.summary.summary()));
        historyAdded = true;
        if (historyBySequence.containsKey(historical)) {
          var retained = historyBySequence.get(historical);
          messages.add(retained);
          if (costs != null)
            costs.history.merge(historical, (long) estimator.message(retained), Long::sum);
        }
      } else if (message instanceof SystemMessage || message instanceof UserMessage) {
        if (runObservations != null
            && message instanceof UserMessage
            && !Boolean.TRUE.equals(
                message.getMetadata().get(ContextHistoryAdvisor.LEGACY_HISTORY))) {
          messages.add(runObservations);
          runObservations = null;
        }
        messages.add(message);
      } else {
        Message retained = activeBySequence.get(++sequence);
        if (retained != null) {
          messages.add(retained);
          if (costs != null)
            costs.active.merge(sequence, (long) estimator.message(retained), Long::sum);
        }
      }
    }
    if (runObservations != null) messages.add(runObservations);
    return withWorkingSetSnapshot(new Prompt(messages, original.getOptions()), workingSetSnapshot);
  }

  /** Capture once for all projections in this assembly. Null leaves the marker text in use. */
  private String captureWorkingSet(Prompt prompt) {
    var render = workingSet;
    if (render == null
        || prompt.getInstructions().stream().noneMatch(ContextAssembler::isWorkingSet)) return null;
    return Objects.toString(render.get(), "");
  }

  private static boolean isWorkingSet(Message message) {
    return Boolean.TRUE.equals(message.getMetadata().get("rei.workingSet"));
  }

  /** Keep changing working state after complete exchanges, outside the loop's raw history. */
  private static Prompt withWorkingSetSnapshot(Prompt prompt, String snapshot) {
    var messages = new ArrayList<Message>();
    Message marker = null;
    for (var message : prompt.getInstructions()) {
      if (isWorkingSet(message)) marker = message;
      else messages.add(message);
    }
    if (marker == null) return prompt;
    String text = snapshot == null ? marker.getText() : snapshot;
    if (text == null || text.isBlank())
      text = "## Current Working Set\n\nThe current working set is empty.";
    messages.add(SystemMessage.builder().text(text).metadata(marker.getMetadata()).build());
    return new Prompt(messages, prompt.getOptions());
  }

  /** モデルへ渡す文脈の管理で用いる発生順序開始位置を返す。 */
  private long sequenceOffset(Prompt prompt) {
    if (toolContext(prompt).get("rei.contextSequenceOffset") instanceof Number n)
      return n.longValue();
    return 0;
  }

  /** 利用量や必要量を判断するため、文脈文脈の組み立てを概算する。 */
  private long estimate(Prompt prompt) {
    return ContextBudgetManager.estimateMessages(prompt.getInstructions(), estimator);
  }

  /** モデルへ渡す文脈の管理で用いる厳しい条件上限を返す。 */
  private int hardLimit(Prompt prompt) {
    int limit = promptInputLimit.applyAsInt(prompt);
    var messages = prompt.getInstructions();
    int lastIndex = messages.size() - 1;
    while (lastIndex >= 0 && messages.get(lastIndex) instanceof SystemMessage) lastIndex--;
    if (lastIndex >= 0
        && messages.get(lastIndex) instanceof ToolResponseMessage last
        && (Boolean.TRUE.equals(last.getMetadata().get("rei.reviewBudgetRecovery"))
            || Boolean.TRUE.equals(last.getMetadata().get("rei.fileBudgetRecovery")))) {
      // Reserve a fresh source page without raising model limits or replaying a tool batch.
      // Summary calls still use the existing Run budget and cancellation checks.
      return Math.max(1, limit - Math.min(8000, limit / 8));
    }
    return limit;
  }

  /** モデルへ渡す文脈の管理で用いる実行を返す。 */
  static dev.mikoto2000.rei.core.stagnation.RunExecutionContext execution(Prompt prompt) {
    if (toolContext(prompt).get(dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY)
        instanceof dev.mikoto2000.rei.core.stagnation.RunExecutionContext execution)
      return execution;
    return null;
  }

  /** モデルへ渡す文脈の管理に関する通知を処理する。 */
  private void emit(
      Prompt prompt,
      AgentEventType type,
      long before,
      long after,
      int count,
      long through,
      String reason) {
    emit(prompt, type, before, after, count, through, reason, null);
  }

  /** モデルへ渡す文脈の管理に関する通知を処理する。 */
  private void emit(
      Prompt prompt,
      AgentEventType type,
      long before,
      long after,
      int count,
      long through,
      String reason,
      String details) {
    if (events == null || publisher == null) return;
    var execution = execution(prompt);
    publisher.publish(
        events
            .contextCompression(
                type, new ContextCompressionPayload(before, after, count, through, reason, details))
            .withOwnership(execution == null ? null : execution.runContext()));
  }

  private static Map<String, Object> toolContext(Prompt prompt) {
    if (!(prompt.getOptions() instanceof ToolCallingChatOptions options)) return Map.of();
    var context = options.getToolContext();
    return context == null ? Map.of() : context;
  }

  private record CompressionSettings(
      int recentTokens,
      int summaryTokens,
      int summaryTimeoutSeconds,
      double minimumCompressionGain,
      int safetyMargin,
      int retryCooldownSeconds,
      int contextLimit,
      int summaryInputTokens,
      String summaryModelFeature) {}

  @FunctionalInterface
  private interface PreserveToolResult {
    void apply(Message message, String conversation, String run);
  }

  @FunctionalInterface
  private interface CompactToolResult {
    Message apply(Message message, String conversation, String run);
  }

  @FunctionalInterface
  private interface FitToolResults {
    Prompt apply(Prompt prompt, String conversation, String run, int limit);
  }
}
