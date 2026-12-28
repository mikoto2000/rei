package dev.mikoto2000.rei.core.stagnation;

import static dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.LLM_CALL_BUDGET_EXCEEDED;
import static dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.REPLAN_BUDGET_EXCEEDED;
import static dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.STAGNATED;
import static dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.TOKEN_BUDGET_EXCEEDED;
import static dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.TOKEN_USAGE_UNKNOWN;
import static dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.TOOL_ARGUMENT_REPAIR_EXHAUSTED;

import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventPublisher;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.CredentialRedactor;
import dev.mikoto2000.rei.event.ErrorInformation;
import dev.mikoto2000.rei.event.ExecutionProgressPayload;
import dev.mikoto2000.rei.event.ToolStartedPayload;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import dev.mikoto2000.rei.toolcontract.ArgumentIssue;
import dev.mikoto2000.rei.toolcontract.ToolReadRejectedException;
import dev.mikoto2000.rei.toolcontract.ToolResultRejectedException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 一回の実行で使った予算と進捗を保持し、実行を継続できるか判断するための文脈。
 *
 * <p>One user run, explicitly passed in ToolContext across reactive scheduler boundaries.
 */
public class RunExecutionContext implements dev.mikoto2000.rei.context.ModelInputRecovery {
  private volatile org.springframework.ai.model.tool.ToolCallingChatOptions modelOptions;
  private volatile dev.mikoto2000.rei.llm.RunLlmConnection acceptedConnection;
  private volatile List<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReplayReference>
      resumeReplayReferences = List.of();
  private volatile dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History
      resumeProtocolHistory;

  /** Capture once at acceptance; each request receives a copy of the same effective options. */
  public synchronized void setModelOptions(
      org.springframework.ai.model.tool.ToolCallingChatOptions options) {
    if (modelOptions != null || options == null)
      throw new IllegalStateException("Run model options cannot be replaced");
    var prepared = options.mutate().build();
    var suppliedContext = prepared.getToolContext();
    var connection =
        suppliedContext == null
            ? null
            : suppliedContext.get(
                dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY);
    if (connection != null && !(connection instanceof dev.mikoto2000.rei.llm.RunLlmConnection))
      throw new IllegalArgumentException("Invalid accepted Run connection");
    if (acceptedConnection != null && !acceptedConnection.equals(connection))
      throw new IllegalStateException("Run connection does not match saved connection");
    modelOptions = prepared;
    acceptedConnection = (dev.mikoto2000.rei.llm.RunLlmConnection) connection;
    var boundary =
        suppliedContext == null
            ? null
            : suppliedContext.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
    if (boundary
        instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange) {
      var context = new java.util.HashMap<>(java.util.Objects.requireNonNull(suppliedContext));
      context.put(
          dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY,
          exchange.withObserver(accepted -> {
            acceptProtocolMessage(exchange, accepted);
            if (exchange.observer() != null) exchange.observer().accept(accepted);
          }));
      modelOptions = modelOptions.mutate().toolContext(null).toolContext(context).build();
    }
    restoreReplayAuthority();
  }

  private synchronized void restoreReplayAuthority() {
    if (resumeReplayReferences.isEmpty()) {
      if (resumeProtocolHistory != null)
        throw new IllegalStateException("Native continuation references unavailable");
      return;
    }
    var context = modelOptions.getToolContext();
    var boundary =
        context == null
            ? null
            : context.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
    var target =
        context == null
            ? null
            : context.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY);
    if (!(boundary
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange)
        || !(target
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Origin origin)
        || runContext == null
        || !exchange.run().equals(runContext.runId())
        || !exchange
            .scope()
            .equals(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(
                    runContext)))
      throw new IllegalStateException("Native continuation ownership mismatch");
    var grant = exchange.store().restoreReplayGrant(exchange, resumeReplayReferences, origin);
    var restored = new java.util.HashMap<>(java.util.Objects.requireNonNull(context));
    restored.put(
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.HISTORY_GRANT_CONTEXT_KEY, grant);
    modelOptions = modelOptions.mutate().toolContext(null).toolContext(restored).build();
    if (resumeProtocolHistory != null) {
      if (!exchange.run().equals(resumeProtocolHistory.run())
          || !origin.equals(resumeProtocolHistory.origin()))
        throw new IllegalStateException("Native continuation trace mismatch");
      for (var entry : resumeProtocolHistory.protectedEntries()) {
        var message =
            exchange
                .store()
                .load(
                    exchange.scope(),
                    entry.reference(),
                    dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReferenceKind.RUN,
                    exchange.run());
        if (message instanceof org.springframework.ai.chat.messages.AssistantMessage assistant
            && !grant.permits(assistant, origin.owner(), origin.endpoint()))
          origin.requireMatch(message);
      }
      protocolHistory = resumeProtocolHistory;
    }
  }

  public synchronized dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History
      protocolHistorySnapshot() {
    return protocolHistory;
  }

  private dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History protocolHistory;

  private synchronized void acceptProtocolMessage(
      dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange,
      dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Accepted accepted) {
    if (runContext == null
        || !exchange.run().equals(runContext.runId())
        || !exchange
            .scope()
            .equals(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(
                    runContext)))
      throw new IllegalStateException("Protocol checkpoint ownership mismatch");
    var modelContext = modelOptions.getToolContext();
    var binding =
        modelContext == null
            ? null
            : modelContext.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY);
    var origin =
        protocolHistory != null
            ? protocolHistory.origin()
            : binding
                    instanceof
                    dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Origin supplied
                ? supplied
                : new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Origin(
                    (String) accepted.message().getMetadata().get("rei.llm.replay-origin-owner"),
                    (String)
                        accepted.message().getMetadata().get("rei.llm.replay-origin-endpoint"));
    if (accepted.message() instanceof org.springframework.ai.chat.messages.AssistantMessage)
      origin.requireMatch(accepted.message());
    var entries =
        new ArrayList<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Entry>(
            protocolHistory == null ? List.of() : protocolHistory.entries());
    if (entries.stream().anyMatch(entry -> entry.reference().equals(accepted.reference()))) return;
    String iterationKey = accepted.key();
    if (accepted.message() instanceof org.springframework.ai.chat.messages.ToolResponseMessage) {
      int prefix = iterationKey.lastIndexOf("/prefix:");
      if (prefix >= 0 && iterationKey.substring(prefix + 8).matches("[0-9]+"))
        iterationKey = iterationKey.substring(0, prefix);
    }
    String messageKey = iterationKey + "/" + accepted.message().getMessageType().name();
    var entry =
        new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Entry(
            messageKey, accepted.reference());
    int existing = -1;
    for (int i = 0; i < entries.size(); i++)
      if (entries.get(i).key().equals(messageKey)) {
        existing = i;
        break;
      }
    if (existing < 0) entries.add(entry);
    else {
      if (accepted.message()
          instanceof org.springframework.ai.chat.messages.ToolResponseMessage current) {
        var previous =
            (org.springframework.ai.chat.messages.ToolResponseMessage)
                exchange
                    .store()
                    .load(
                        exchange.scope(),
                        entries.get(existing).reference(),
                        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReferenceKind.RUN,
                        exchange.run());
        boolean forward = previous.getResponses().size() <= current.getResponses().size();
        var smaller = forward ? previous : current;
        var larger = forward ? current : previous;
        if (!larger
            .getResponses()
            .subList(0, smaller.getResponses().size())
            .equals(smaller.getResponses()))
          throw new IllegalStateException("Protocol checkpoint result prefix mismatch");
        if (!dev.mikoto2000.rei.tooldelivery.ToolResultMetadata.capture(smaller)
            .equals(
                dev.mikoto2000.rei.tooldelivery.ToolResultMetadata.capture(
                    org.springframework.ai.chat.messages.ToolResponseMessage.builder()
                        .responses(smaller.getResponses())
                        .metadata(larger.getMetadata())
                        .build())))
          throw new IllegalStateException("Protocol checkpoint delivery prefix mismatch");
        if (!forward) return;
      }
      entries.set(existing, entry);
    }
    var previousHistory = protocolHistory;
    protocolHistory =
        new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History(
            1,
            exchange.run(),
            origin,
            entries,
            protocolHistory == null ? null : protocolHistory.input());
    // The writer must see the proposed pointers, but failed publication is not accepted progress.
    try {
      toolResultsCheckpoint.accept(List.of());
    } catch (RuntimeException | Error failed) {
      protocolHistory = previousHistory;
      throw failed;
    }
    exchange
        .store()
        .recordContextResponse(
            exchange.scope(),
            exchange.run(),
            iterationKey,
            accepted.message().getMessageType().name(),
            accepted.reference());
  }

  /** Whether the accepted options carry the existing durable protocol boundary. */
  public boolean recordsProtocolMessages() {
    var context = modelOptions == null ? null : modelOptions.getToolContext();
    return context != null
        && context.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY)
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange;
  }

  /** Expose the publication identity without coupling callers to progress checkpoint details. */
  public synchronized String protocolHistoryEndpoint() {
    if (protocolHistory == null) throw new IllegalStateException("Protocol history is unavailable");
    return protocolHistory.origin().endpoint();
  }

  /** Prepare durable ordered history pointers before existing history documents are written. */
  public synchronized List<Map<String, String>> protocolHistoryReferences() {
    if (protocolHistory == null) return List.of();
    checkActive();
    var context = modelOptions == null ? null : modelOptions.getToolContext();
    var boundary =
        context == null
            ? null
            : context.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
    if (!(boundary
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange)
        || runContext == null
        || !protocolHistory.run().equals(exchange.run())
        || !exchange.run().equals(runContext.runId())
        || !exchange
            .scope()
            .equals(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(
                    runContext)))
      throw new IllegalStateException("Protocol history ownership mismatch");
    return exchange
        .store()
        .historyReferences(exchange.scope(), protocolHistory, "turn:" + exchange.run());
  }

  /** Snapshot exactly the native outbound view before transport starts. */
  public synchronized void captureModelInput(org.springframework.ai.chat.prompt.Prompt prompt) {
    if (!(prompt.getOptions()
        instanceof org.springframework.ai.model.tool.ToolCallingChatOptions options)) return;
    var context = options.getToolContext();
    if (context == null
        || !(context.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY)
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange))
      return;
    if (runContext == null
        || !runContext.runId().equals(exchange.run())
        || !exchange
            .scope()
            .equals(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(runContext))
        || !(context.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY)
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Origin origin)
        || !origin.owner().equals(exchange.ownerKey())
        || prompt.getInstructions().isEmpty())
      throw new IllegalStateException("Protocol input snapshot ownership mismatch");
    var offset = context.get("rei.contextSequenceOffset");
    if (offset instanceof Number position
        && position.longValue() > 0
        && position.longValue() % 1_000_000_000L == 0)
      exchange
          .store()
          .recordContextRequest(
              exchange.scope(),
              exchange.run(),
              exchange.key(),
              position.longValue() / 1_000_000_000L,
              context.get("rei.contextSequenceThrough") instanceof Number through
                  ? through.longValue()
                  : position.longValue());
    var input =
        new ArrayList<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Entry>();
    String batch = "input:" + UUID.randomUUID();
    for (var message : prompt.getInstructions()) {
      String key = batch + ":" + input.size();
      var ref =
          exchange.store().saveForContinuation(exchange.scope(), exchange.run(), key, message);
      exchange
          .store()
          .publish(
              exchange.scope(),
              ref,
              dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReferenceKind.RUN,
              exchange.run());
      var sequence = message.getMetadata().get("rei.historySequence");
      if (sequence != null && !(sequence instanceof Long) && !(sequence instanceof Integer))
        throw new IllegalArgumentException("Invalid protocol input sequence");
      input.add(
          new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Entry(
              key, ref, sequence == null ? null : ((Number) sequence).longValue()));
    }
    var previous = protocolHistory;
    var entries =
        previous == null
            ? List.<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Entry>of()
            : previous.entries();
    protocolHistory =
        new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History(
            1,
            exchange.run(),
            origin,
            entries,
            new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History.Input(
                input,
                entries.size(),
                context.get(dev.mikoto2000.rei.modeloptions.ModelOptions.PREPARATION_CONTEXT_KEY)
                        instanceof String fingerprint
                    ? fingerprint
                    : dev.mikoto2000.rei.modeloptions.ModelOptions.preparationFingerprint(prompt)));
    try {
      toolResultsCheckpoint.accept(List.of());
    } catch (RuntimeException | Error failure) {
      protocolHistory = previous;
      throw failure;
    }
  }

  /** Called only after completed history and terminal continuation metadata have committed. */
  public synchronized void releaseProtocolRunReferences() {
    var options = modelOptions;
    var context = options == null ? null : options.getToolContext();
    if (context == null) return;
    var boundary =
        context.get(dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
    if (!(boundary
        instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange))
      return;
    var owner = runContext;
    if (owner == null
        || !runId.equals(owner.runId())
        || !runId.equals(exchange.run())
        || !dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(owner)
            .equals(exchange.scope()))
      throw new IllegalStateException("Protocol Run cleanup ownership mismatch");
    try {
      exchange.store().releaseRun(exchange.scope(), runId);
    } catch (RuntimeException retentionFailure) {
      // The durable outcome is already committed. Keep the conservative lease on cleanup failure.
      org.slf4j.LoggerFactory.getLogger(RunExecutionContext.class)
          .warn("Completed model message leases retained after cleanup failure");
    }
  }

  /** Save the original resolved input, including media, before sending or decorating it. */
  public synchronized void preserveUserMessage(
      org.springframework.ai.chat.messages.UserMessage message) {
    // The existing controlled-model prepare path replaces this host input with restored messages.
    if (!resumeMessages.isEmpty()) return;
    var context = modelOptions == null ? null : modelOptions.getToolContext();
    var boundary =
        context == null
            ? null
            : context.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
    if (boundary
        instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange)
      exchange.withKey("user:" + UUID.randomUUID()).persist(message);
  }

  public org.springframework.ai.model.tool.ToolCallingChatOptions modelOptions() {
    if (modelOptions == null) throw new IllegalStateException("Run model options are unavailable");
    return modelOptions.mutate().build();
  }

  private dev.mikoto2000.rei.llm.discovery.ToolDiscovery.Session toolDiscovery;
  private String toolVisibilitySource;

  public void setToolVisibilitySource(String run) {
    toolVisibilitySource = run;
  }

  public String toolVisibilitySource() {
    return toolVisibilitySource;
  }

  public dev.mikoto2000.rei.llm.discovery.ToolDiscovery.Session toolDiscovery() {
    return toolDiscovery;
  }

  public void setToolDiscovery(dev.mikoto2000.rei.llm.discovery.ToolDiscovery.Session value) {
    toolDiscovery = value;
  }

  /** Preserve the typed terminal signal when crossing a model provider boundary. */
  public static void propagateStopSignal(Throwable error) {
    if (error instanceof ExecutionStoppedException stopped) throw stopped;
  }

  /** ツールの回復処理で消費せず、実行元へ伝播すべき停止シグナルを判定する。 */
  public static boolean isControlFailure(Throwable error) {
    for (int depth = 0; error != null && depth < 16; depth++, error = error.getCause()) {
      if (error instanceof ExecutionStoppedException
          || error instanceof InterruptedException
          || error instanceof java.util.concurrent.CancellationException
          || reactor.core.Exceptions.isCancel(error)) return true;
    }
    return false;
  }

  /** 情報の取得限定上限。 */
  private static final int ACQUISITION_ONLY_LIMIT = 32;

  /** Separate outcome horizon: forward pagination remains locally productive. */
  private static final int GOAL_IDLE_LIMIT = 96;

  /** 不明判定を猶予する繰り返し回数。 */
  private static final int UNKNOWN_GRACE_ITERATIONS = 16;

  /** Allow forward pagination before requiring one consolidated outcome. */
  static final int RESUME_BATCH_READ_LIMIT = 8;

  private static final java.util.Set<String> RESUME_REVIEW_READ_TOOLS =
      java.util.Set.of(
          "readReviewFile",
          "readReviewPages",
          "readReviewWorkItem",
          "readNextReviewWorkItem",
          "readNextReviewWorkItems");

  /** Bound text-only outcome responses separately from already counted duplicate reads. */
  static final int RESUME_BATCH_COMMIT_LIMIT = 4;

  /**
   * 実行の停滞への対処で受け渡す進捗状態を表す。
   *
   * @param information 情報
   * @param budget 予算
   * @param acquisitionOnlyIterations 情報の取得限定繰り返し回数
   * @param unknownIterations 不明繰り返し回数
   * @param unknownReplanNotices 不明計画の見直し案内の回数
   */
  public record ProgressState(
      InformationLedger.State information,
      OutputLimitRunBudget.Snapshot budget,
      int acquisitionOnlyIterations,
      int unknownIterations,
      int unknownReplanNotices,
      Continuity continuity,
      @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History protocolHistory,
      @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          dev.mikoto2000.rei.llm.RunLlmConnection connection,
      @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
          boolean rebuildInput) {
    public ProgressState(
        InformationLedger.State information,
        OutputLimitRunBudget.Snapshot budget,
        int acquisitionOnlyIterations,
        int unknownIterations,
        int unknownReplanNotices,
        Continuity continuity,
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History protocolHistory,
        dev.mikoto2000.rei.llm.RunLlmConnection connection) {
      this(
          information,
          budget,
          acquisitionOnlyIterations,
          unknownIterations,
          unknownReplanNotices,
          continuity,
          protocolHistory,
          connection,
          false);
    }

    /** Returns the saved counters used to prepare a checkpoint handoff. */
    public Map<String, Integer> handoffProgressCounters() {
      var detector = continuity == null ? null : continuity.detector();
      var evaluator = continuity == null ? null : continuity.evaluator();
      return Map.of(
          "noProgress", detector == null ? 0 : detector.stagnationCount(),
          "replansUsed", budget == null ? 0 : budget.stagnationReplans(),
          "restorationUsed", evaluator == null ? 0 : evaluator.restorationReads());
    }

    public ProgressState(
        InformationLedger.State information,
        OutputLimitRunBudget.Snapshot budget,
        int acquisitionOnlyIterations,
        int unknownIterations,
        int unknownReplanNotices,
        Continuity continuity,
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History protocolHistory) {
      this(
          information,
          budget,
          acquisitionOnlyIterations,
          unknownIterations,
          unknownReplanNotices,
          continuity,
          protocolHistory,
          null);
    }

    public ProgressState(
        InformationLedger.State information,
        OutputLimitRunBudget.Snapshot budget,
        int acquisitionOnlyIterations,
        int unknownIterations,
        int unknownReplanNotices,
        Continuity continuity) {
      this(
          information,
          budget,
          acquisitionOnlyIterations,
          unknownIterations,
          unknownReplanNotices,
          continuity,
          null);
    }

    public ProgressState(
        InformationLedger.State information,
        OutputLimitRunBudget.Snapshot budget,
        int acquisitionOnlyIterations,
        int unknownIterations,
        int unknownReplanNotices) {
      this(
          information,
          budget,
          acquisitionOnlyIterations,
          unknownIterations,
          unknownReplanNotices,
          null);
    }

    /** 実行の停滞への対処を利用するため、指定を補って共通の初期化へ引き渡す。 */
    public ProgressState(
        InformationLedger.State information,
        OutputLimitRunBudget.Snapshot budget,
        int acquisitionOnlyIterations,
        int unknownIterations) {
      this(information, budget, acquisitionOnlyIterations, unknownIterations, 0);
    }

    /** Renew local retry attempts only on user resume; preserve pending work and shared budgets. */
    public ProgressState forExplicitResume() {
      var c = continuity;
      var resumedBudget = budget == null ? null : budget.forExplicitResume();
      if (c == null)
        return new ProgressState(
            information,
            resumedBudget,
            acquisitionOnlyIterations,
            unknownIterations,
            unknownReplanNotices,
            null,
            protocolHistory,
            connection,
            rebuildInput);
      var d = c.detector();
      var batch = c.resumeBatch();
      return new ProgressState(
          information,
          resumedBudget,
          acquisitionOnlyIterations,
          unknownIterations,
          unknownReplanNotices,
          new Continuity(
              d == null
                  ? null
                  : new StagnationDetector.State(
                      0,
                      d.replanCount(),
                      false,
                      d.lastToolFingerprint(),
                      d.lastFailureFingerprint()),
              c.evaluator(),
              c.goalIdleIterations(),
              c.coverageIterations(),
              c.lastProgress(),
              c.recoveries(),
              c.reason(),
              batch == null
                  ? null
                  : new ResumeBatch(
                      batch.contentReads(),
                      batch.commitRequested(),
                      false,
                      0,
                      batch.reviewPagePending(),
                      batch.reviewPageReadKey(),
                      batch.reviewPageReadArguments(),
                      batch.reviewPageKeys(),
                      false)),
          protocolHistory,
          connection,
          rebuildInput);
    }

    /** Preserve task progress while starting a new model conversation input. */
    public ProgressState withNewModelInput(
        dev.mikoto2000.rei.modeloptions.AcceptedRunOptions selection) {
      if (!(selection instanceof dev.mikoto2000.rei.llm.RunLlmConnection current))
        throw new IllegalArgumentException("A captured Run connection is required");
      return new ProgressState(
          information,
          budget,
          acquisitionOnlyIterations,
          unknownIterations,
          unknownReplanNotices,
          continuity,
          null,
          current,
          true);
    }

    public dev.mikoto2000.rei.modeloptions.AcceptedRunOptions acceptedOptions() {
      return connection;
    }

    /** A new destination gets a new protocol and tool work unit while spent budgets carry over. */
    public ProgressState forResumeHandoff(
        dev.mikoto2000.rei.modeloptions.AcceptedRunOptions options) {
      if (!(options instanceof dev.mikoto2000.rei.llm.RunLlmConnection connection))
        throw new IllegalArgumentException("A captured Run connection is required");
      return new ProgressState(
          null,
          budget,
          acquisitionOnlyIterations,
          unknownIterations,
          unknownReplanNotices,
          null,
          null,
          connection,
          true);
    }

    /**
     * Bounded historical fetched ranges; neither current filesystem truth nor reviewed coverage.
     */
    public String fetchedCoverage(java.nio.file.Path root, int budget) {
      if (information == null || budget < 2) return "{}";
      var json = new com.fasterxml.jackson.databind.ObjectMapper();
      var files = new ArrayList<Map<String, Object>>();
      var summary =
          Map.of(
              "historical",
              true,
              "reviewed",
              false,
              "partial",
              true,
              "trackingIncomplete",
              information.historicalUnknown(),
              "files",
              files);
      if (json.valueToTree(summary).toString().length() > budget) return "{}";
      var normalizedRoot = root.toAbsolutePath().normalize();
      for (int i = 0; i < Math.min(64, information.files().size()) && files.size() < 16; i++) {
        var file = information.files().get(i);
        if (file.revision() == null || file.revision().isBlank() || file.revision().length() > 128)
          continue;
        try {
          var path = java.nio.file.Path.of(file.normalizedPath()).toAbsolutePath().normalize();
          if (!path.startsWith(normalizedRoot)) continue;
          String relative = normalizedRoot.relativize(path).toString().replace('\\', '/');
          if (relative.isBlank() || relative.length() > 256 || file.ranges().isEmpty()) continue;
          files.add(
              Map.of(
                  "path",
                  relative,
                  "version",
                  file.revision(),
                  "ranges",
                  file.ranges().stream().limit(8).toList()));
          if (json.valueToTree(summary).toString().length() > budget) {
            files.removeLast();
            break;
          }
        } catch (java.nio.file.InvalidPathException invalid) {
          // Raw-result identifiers are not project files and cannot supply filesystem coverage.
        }
      }
      return json.valueToTree(summary).toString();
    }
  }

  /** Additive checkpoint data; old checkpoints use the conservative legacy fallback. */
  public record Continuity(
      StagnationDetector.State detector,
      ProgressEvaluator.State evaluator,
      int goalIdleIterations,
      int coverageIterations,
      ProgressEvidence lastProgress,
      List<String> recoveries,
      String reason,
      ResumeBatch resumeBatch) {
    public Continuity(
        StagnationDetector.State detector,
        ProgressEvaluator.State evaluator,
        int goalIdleIterations,
        int coverageIterations,
        ProgressEvidence lastProgress,
        List<String> recoveries,
        String reason) {
      this(
          detector,
          evaluator,
          goalIdleIterations,
          coverageIterations,
          lastProgress,
          recoveries,
          reason,
          null);
    }

    public Continuity {
      recoveries = List.copyOf(recoveries);
      if (goalIdleIterations < 0 || coverageIterations < 0 || recoveries.size() > 2)
        throw new IllegalArgumentException("Invalid continuity state");
    }
  }

  /** Optional additive checkpoint state; does not claim that fetched content was reviewed. */
  public record ResumeBatch(
      int contentReads,
      boolean commitRequested,
      boolean commitAttempted,
      int commitAttempts,
      boolean reviewPagePending,
      String reviewPageReadKey,
      String reviewPageReadArguments,
      List<String> reviewPageKeys,
      boolean reconciliationHandoffUsed) {
    public ResumeBatch(
        int contentReads,
        boolean commitRequested,
        boolean commitAttempted,
        int commitAttempts,
        boolean reviewPagePending,
        String reviewPageReadKey,
        String reviewPageReadArguments,
        List<String> reviewPageKeys) {
      this(
          contentReads,
          commitRequested,
          commitAttempted,
          commitAttempts,
          reviewPagePending,
          reviewPageReadKey,
          reviewPageReadArguments,
          reviewPageKeys,
          false);
    }

    public ResumeBatch(
        int contentReads,
        boolean commitRequested,
        boolean commitAttempted,
        int commitAttempts,
        boolean reviewPagePending,
        String reviewPageReadKey,
        String reviewPageReadArguments) {
      this(
          contentReads,
          commitRequested,
          commitAttempted,
          commitAttempts,
          reviewPagePending,
          reviewPageReadKey,
          reviewPageReadArguments,
          List.of());
    }

    public ResumeBatch(
        int contentReads,
        boolean commitRequested,
        boolean commitAttempted,
        int commitAttempts,
        boolean reviewPagePending,
        String reviewPageReadKey) {
      this(
          contentReads,
          commitRequested,
          commitAttempted,
          commitAttempts,
          reviewPagePending,
          reviewPageReadKey,
          null);
    }

    public ResumeBatch(
        int contentReads,
        boolean commitRequested,
        boolean commitAttempted,
        int commitAttempts,
        boolean reviewPagePending) {
      this(contentReads, commitRequested, commitAttempted, commitAttempts, reviewPagePending, null);
    }

    public ResumeBatch(
        int contentReads, boolean commitRequested, boolean commitAttempted, int commitAttempts) {
      this(contentReads, commitRequested, commitAttempted, commitAttempts, false);
    }

    public ResumeBatch(int contentReads, boolean commitRequested, boolean commitAttempted) {
      this(contentReads, commitRequested, commitAttempted, commitAttempted ? 1 : 0);
    }

    public ResumeBatch(int contentReads, boolean commitRequested) {
      this(contentReads, commitRequested, false);
    }

    public ResumeBatch {
      reviewPageKeys = reviewPageKeys == null ? List.of() : List.copyOf(reviewPageKeys);
      // Older snapshots stored only whether one attempt had started.
      if (commitAttempted && commitAttempts == 0) commitAttempts = 1;
      if (contentReads < 0
          || contentReads > RESUME_BATCH_READ_LIMIT
          || commitAttempts < 0
          || commitAttempts > RESUME_BATCH_COMMIT_LIMIT
          || commitAttempted != (commitAttempts > 0)
          || reviewPageKeys.size() > 4
          || !reviewPageKeys.isEmpty() && !reviewPagePending
          || reviewPageKeys.stream().anyMatch(k -> !k.matches("readReviewFile:[0-9a-f]{64}"))
          || reviewPageReadKey != null
              && (!reviewPagePending
                  || !reviewPageReadKey.matches("[^:]+:[0-9a-f]{64}")
                  || !RESUME_REVIEW_READ_TOOLS.contains(reviewPageReadKey.split(":", 2)[0]))
          || reviewPageReadArguments != null
              && (reviewPageReadKey == null
                  || reviewPageReadArguments.length() > 4096
                  || !ProgressEvaluator.actionKey(
                          reviewPageReadKey.split(":", 2)[0], reviewPageReadArguments)
                      .equals(reviewPageReadKey))
          || contentReads == 0 && (commitRequested || commitAttempted || reviewPagePending))
        throw new IllegalArgumentException("Invalid resume batch");
    }
  }

  private int goalIdleIterations;
  private int coverageIterations;
  private ProgressEvidence lastProgress;
  private final List<String> recoveries = new ArrayList<>();
  private boolean restorationIteration;

  /** Compact evidence for Activity Timeline and terminal failure diagnostics. */
  public record Diagnosis(
      boolean localStagnant,
      boolean goalStagnant,
      int goalIdleIterations,
      int goalThreshold,
      int coverageIterations,
      String currentStep,
      ProgressEvidence lastProgress,
      String reason,
      List<String> recentActions,
      List<String> recoveries,
      int replanBudget,
      List<String> remainingSteps) {
    public Diagnosis {
      recentActions = List.copyOf(recentActions);
      recoveries = List.copyOf(recoveries);
      remainingSteps = List.copyOf(remainingSteps);
    }
  }

  public synchronized Diagnosis diagnosis() {
    boolean legacyGoal = "WORK_STALLED".equals(stagnationReason) && detector.isStagnant();
    return new Diagnosis(
        detector.isStagnant() && !legacyGoal,
        goalIdleIterations >= GOAL_IDLE_LIMIT || legacyGoal,
        goalIdleIterations,
        GOAL_IDLE_LIMIT,
        coverageIterations,
        java.util.Objects.toString(evaluator.currentStep(), "unstructured"),
        lastProgress,
        stagnationReason,
        List.copyOf(recentActions),
        recoveries,
        budget.snapshot().stagnationReplans(),
        evaluator.remainingSteps());
  }

  private String recoveryGuidance() {
    return switch (stagnationReason) {
      case "RESUME_BATCH_COMMIT_EXHAUSTED" -> "保存済みの部分評価と未完了範囲を引き継いでください。";
      case "REPEATED_READ" -> "取得済み情報で判断を整理し、次の未読範囲へ進んでください。再読が必要なら理由を明確にしてください。";
      case "COVERAGE_WITHOUT_WORK", "WORK_STALLED" -> "取得済み情報から中間成果物を作り、工程の完了条件と追加調査の必要性を確認してください。";
      case "CONTEXT_RESTORATION_FAILED" ->
          "復元対象とバージョンを再確認し、既存の要約・保存済み情報を利用してください。復元できない情報を明示してください。";
      default -> "現在工程の阻害要因と完了条件を確認し、実行方法を変更して再計画してください。";
    };
  }

  private ExecutionStoppedException stagnationStop(ExecutionStoppedException.Reason reason) {
    var diagnosis = diagnosis();
    emit(AgentEventType.STAGNATION_STOPPED, null, reason.name());
    return new ExecutionStoppedException(
        reason,
        CredentialRedactor.redact(
            "reason="
                + stagnationReason
                + ", local="
                + diagnosis.localStagnant()
                + ", goal="
                + diagnosis.goalStagnant()
                + ", step="
                + diagnosis.currentStep()
                + ", lastProgress="
                + lastProgress
                + ", actions="
                + diagnosis.recentActions()
                + ", recoveries="
                + recoveries
                + ", replanBudget="
                + diagnosis.replanBudget()
                + ", remainingSteps="
                + diagnosis.remainingSteps()
                + ". "
                + recoveryGuidance()
                + (reason == ExecutionStoppedException.Reason.RESUME_BATCH_COMMIT_EXHAUSTED
                    ? " 再開後の部分成果保存の試行枠を使い切りました。保存済みレビュー記録と未完了範囲を確認し、/resume"
                        + " で同じタスクの保存処理を再試行できます。共有の呼び出し・トークン・再計画予算は引き継ぎます。"
                    : " 保存済み成果と権限を確認し、/resume list から再開対象を確認してください。消費済み予算は引き継ぎます。")));
  }

  /** 実行の停滞への対処で用いる進捗状態の記録を返す。 */
  public synchronized ProgressState progressSnapshot() {
    return new ProgressState(
        evaluator.informationSnapshot(),
        budget.snapshot(),
        acquisitionOnlyIterations,
        unknownIterations,
        unknownReplanNotices,
        new Continuity(
            detector.snapshot(),
            evaluator.snapshot(),
            goalIdleIterations,
            coverageIterations,
            lastProgress,
            recoveries,
            stagnationReason,
            new ResumeBatch(
                resumeBatchReads,
                resumeBatchCommitRequested,
                resumeBatchCommitAttempted,
                resumeBatchCommitAttempts,
                resumeReviewPagePending,
                resumeReviewPageReadKey,
                resumeReviewPageReadArguments,
                resumeReviewPageKeys,
                reconciliationHandoffUsed)),
        protocolHistory,
        acceptedConnection,
        rebuildInput && protocolHistory == null);
  }

  /** 保存済みの状態を引き継ぐため、進捗を復元する。 */
  public synchronized int restoreProgress(
      ProgressState saved,
      List<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReplayReference> references) {
    if (saved != null) restoreConnection(saved.connection());
    if (saved == null
        || saved.protocolHistory() == null
        || references == null
        || references.isEmpty()) {
      restoreProgress(saved);
      return 0;
    }
    var history = saved.protocolHistory();
    var protectedEntries = history.protectedEntries();
    var context = modelOptions == null ? null : modelOptions.getToolContext();
    if (context == null
        || runContext == null
        || !(context.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY)
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange)
        || !(context.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY)
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Origin origin)
        || !exchange.run().equals(runContext.runId())
        || !exchange
            .scope()
            .equals(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(runContext))
        || !origin.endpoint().equals(history.origin().endpoint())
        || references.size() != protectedEntries.size())
      throw new IllegalStateException("Protocol checkpoint compatibility mismatch");
    var messages = new ArrayList<org.springframework.ai.chat.messages.Message>();
    String checkpoint = references.getFirst().owner();
    for (int index = 0; index < references.size(); index++) {
      var pointer = references.get(index);
      if (pointer.kind()
              != dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReferenceKind.CHECKPOINT
          || !checkpoint.equals(pointer.owner())
          || !pointer.reference().equals(protectedEntries.get(index).reference()))
        throw new IllegalStateException("Protocol checkpoint authority mismatch");
      messages.add(
          exchange
              .store()
              .load(exchange.scope(), pointer.reference(), pointer.kind(), pointer.owner()));
    }
    messages.clear();
    var replayEntries = history.replayEntries();
    for (var entry : replayEntries)
      messages.add(
          exchange
              .store()
              .loadEntry(
                  exchange.scope(),
                  entry,
                  dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReferenceKind.CHECKPOINT,
                  checkpoint));
    int omittedCalls = 0;
    if (!dev.mikoto2000.rei.modelmessage.ModelMessageTransactions.completeProtocol(messages)) {
      int tail =
          dev.mikoto2000.rei.modelmessage.ModelMessageTransactions.incompleteToolTail(messages);
      if (tail < 0 || pendingApprovalTools != null || pendingInferenceInput)
        throw new IllegalStateException("Protocol checkpoint requires tool outcome reconciliation");
      omittedCalls =
          ((org.springframework.ai.chat.messages.AssistantMessage) messages.get(tail))
              .getToolCalls()
              .size();
      var omitted =
          replayEntries.subList(tail, replayEntries.size()).stream()
              .map(entry -> entry.reference())
              .collect(java.util.stream.Collectors.toSet());
      if (replayEntries.subList(0, tail).stream()
          .anyMatch(entry -> omitted.contains(entry.reference())))
        throw new IllegalStateException("Protocol checkpoint requires tool outcome reconciliation");
      history = history.withoutReferences(omitted);
      references =
          references.stream().filter(pointer -> !omitted.contains(pointer.reference())).toList();
      messages.subList(tail, messages.size()).clear();
      messages.add(
          org.springframework.ai.chat.messages.SystemMessage.builder()
              .text(
                  "An incomplete tool-call batch was removed from the restored conversation. "
                      + "The saved operation records still apply. Check recorded outcomes and current state "
                      + "before continuing. Do not repeat completed operations. Ask the user before "
                      + "retrying a side effect whose outcome is unknown.")
              .metadata(java.util.Map.of("rei.resumeContext", true))
              .build());
    }
    var grant = exchange.store().restoreReplayGrant(exchange, references, origin);
    var previousOptions = modelOptions;
    var restored = new java.util.HashMap<>(context);
    restored.put(
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.HISTORY_GRANT_CONTEXT_KEY, grant);
    modelOptions = modelOptions.mutate().toolContext(null).toolContext(restored).build();
    try {
      restoreProgress(
          new ProgressState(
              saved.information(),
              saved.budget(),
              saved.acquisitionOnlyIterations(),
              saved.unknownIterations(),
              saved.unknownReplanNotices(),
              saved.continuity(),
              new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History(
                  1, exchange.run(), origin, history.entries(), history.input())));
      resumeMessages = List.copyOf(messages);
      return omittedCalls;
    } catch (RuntimeException | Error failure) {
      modelOptions = previousOptions;
      throw failure;
    }
  }

  public synchronized void restoreProgress(ProgressState saved) {
    if (saved != null) restoreConnection(saved.connection());
    finishResumeBatch();
    reviewPageReconciled = false;
    reconciliationHandoffUsed = false;
    rebuildInput = saved != null && saved.rebuildInput();
    if (saved == null) {
      evaluator.restoreInformation(null);
      return;
    }
    if (saved.acquisitionOnlyIterations() < 0
        || saved.unknownIterations() < 0
        || saved.unknownReplanNotices() < 0
        || saved.unknownReplanNotices() > 2)
      throw new IllegalArgumentException("Invalid saved progress");
    if (saved.protocolHistory() != null) {
      var context = modelOptions == null ? null : modelOptions.getToolContext();
      var boundary =
          context == null
              ? null
              : context.get(
                  dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
      if (!(boundary
              instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange)
          || runContext == null
          || !saved.protocolHistory().run().equals(exchange.run())
          || !exchange.run().equals(runContext.runId())
          || !exchange
              .scope()
              .equals(
                  dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(
                      runContext)))
        throw new IllegalStateException("Protocol checkpoint ownership mismatch");
      var expected =
          context.get(dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY);
      if (expected != null && !expected.equals(saved.protocolHistory().origin()))
        throw new IllegalStateException("Protocol checkpoint origin mismatch");
      for (var entry : saved.protocolHistory().entries()) {
        var message =
            exchange
                .store()
                .load(
                    exchange.scope(),
                    entry.reference(),
                    dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReferenceKind.RUN,
                    saved.protocolHistory().run());
        if (message instanceof org.springframework.ai.chat.messages.AssistantMessage assistant) {
          var grant =
              context.get(
                  dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore
                      .HISTORY_GRANT_CONTEXT_KEY);
          var origin = saved.protocolHistory().origin();
          if (!(grant
                  instanceof
                  dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.HistoryReplayGrant
                      verified
              && verified.permits(assistant, origin.owner(), origin.endpoint())))
            origin.requireMatch(assistant);
        }
      }
      protocolHistory = saved.protocolHistory();
    }
    evaluator.restoreInformation(saved.information());
    budget.restore(saved.budget());
    acquisitionOnlyIterations = saved.acquisitionOnlyIterations();
    unknownIterations = saved.unknownIterations();
    unknownReplanNotices = saved.unknownReplanNotices();
    if (saved.continuity() != null) {
      var continuity = saved.continuity();
      detector.restore(continuity.detector());
      evaluator.restore(continuity.evaluator());
      goalIdleIterations = continuity.goalIdleIterations();
      coverageIterations = continuity.coverageIterations();
      lastProgress = continuity.lastProgress();
      recoveries.clear();
      recoveries.addAll(continuity.recoveries());
      if (continuity.reason() != null) stagnationReason = continuity.reason();
      var batch = continuity.resumeBatch();
      resumeBatchReads = batch == null ? 0 : batch.contentReads();
      resumeBatchCommitRequested = batch != null && batch.commitRequested();
      resumeBatchCommitAttempted = batch != null && batch.commitAttempted();
      resumeBatchCommitAttempts = batch == null ? 0 : batch.commitAttempts();
      resumeReviewPagePending = batch != null && batch.reviewPagePending();
      resumeReviewPageReadArguments = batch == null ? null : batch.reviewPageReadArguments();
      resumeReviewPageKeys.addAll(batch == null ? List.of() : batch.reviewPageKeys());
      reconciliationHandoffUsed = batch != null && batch.reconciliationHandoffUsed();
      // A legacy key without its request cannot identify the page after prompt loss. Keep
      // the assessment obligation and all spent budgets, allowing one preparatory redelivery.
      resumeReviewPageReadKey =
          resumeReviewPageReadArguments == null ? null : batch.reviewPageReadKey();
    }
  }

  /** Keep detector details inside the execution boundary. */
  public synchronized boolean needsProgressReconciliation() {
    return detector.isStagnant();
  }

  /** Reconcile a previously ignored, host-confirmed skill result without replenishing budgets. */
  public synchronized boolean reconcileSkillProgress(String result) {
    checkActive();
    var evidence =
        evaluator.afterTool(
            "readSkillResource", "{}", result, evaluator.beforeTool("readSkillResource", "{}"));
    var newlyAccounted =
        evidence.stream().filter(e -> e.kind() == ProgressEvent.NEW_INFORMATION).findFirst();
    if (newlyAccounted.isEmpty()) return false;
    detector.recordIteration(true);
    lastProgress = newlyAccounted.get();
    emit(AgentEventType.PROGRESS_DETECTED, lastProgress, "historical_skill_progress_reconciled");
    return true;
  }

  private boolean resumeWorkPending;
  private boolean resumedContext;
  private int resumeBatchReads;
  private boolean resumeBatchCommitRequested;
  private boolean resumeBatchCommitAttempted;
  private int resumeBatchCommitAttempts;
  private boolean resumeReviewPagePending;
  private String resumeReviewPageReadKey;
  private String resumeReviewPageReadArguments;
  private final List<String> resumeReviewPageKeys = new ArrayList<>();
  private boolean reviewPageReconciled;
  private boolean reconciliationHandoffUsed;
  private boolean resumeBatchReadInIteration;

  /** Start the existing bounded restoration only on an explicit checkpoint continuation. */
  public synchronized void beginContextRestoration() {
    resumeWorkPending = true;
    resumedContext = true;
    evaluator.beginContextRestoration();
  }

  public synchronized boolean isResumedContext() {
    return resumedContext;
  }

  private boolean rebuildInput;
  private volatile dev.mikoto2000.rei.modeloptions.ResumeInputPolicy resumeInputPolicy =
      dev.mikoto2000.rei.modeloptions.ResumeInputPolicy.STANDARD;

  public void setResumeInputPolicy(dev.mikoto2000.rei.modeloptions.ResumeInputPolicy policy) {
    resumeInputPolicy = java.util.Objects.requireNonNull(policy);
  }

  public boolean isolatedResumeInput() {
    return resumeInputPolicy != dev.mikoto2000.rei.modeloptions.ResumeInputPolicy.STANDARD;
  }

  public boolean requiresExplicitResumeExport() {
    return resumeInputPolicy
        == dev.mikoto2000.rei.modeloptions.ResumeInputPolicy.ISOLATED_WITH_EXPORT_APPROVAL;
  }

  public synchronized boolean rebuildsModelInput() {
    return rebuildInput;
  }

  /** A depleted resumed execution must use its handed-off evidence before broad discovery. */
  public synchronized boolean needsResumeWorkRecovery() {
    return (resumeWorkPending || resumeBatchReads > 0) && depletedResume();
  }

  /** Acquisition is withheld at a work-unit boundary, rather than after every page. */
  public synchronized boolean needsResumeContentWork() {
    return hasPendingResumeContentWork()
        && (resumeBatchCommitRequested || resumeBatchReads >= RESUME_BATCH_READ_LIMIT);
  }

  public synchronized boolean hasPendingResumeContentWork() {
    return resumeBatchReads > 0 && depletedResume();
  }

  public synchronized void requireResumeBatchCommit() {
    if (hasPendingResumeContentWork()) resumeBatchCommitRequested = true;
  }

  public synchronized boolean resumeAcquisitionBlocked(String name) {
    return resumeAcquisitionBlocked(name, null);
  }

  public synchronized boolean resumeAcquisitionBlocked(String name, String arguments) {
    // Exact edit baselines and proposed diffs are necessary to turn the assessed unit into
    // an applied repair. They are not broad source reacquisition.
    if (needsResumeContentWork() && RESUME_REVIEW_READ_TOOLS.contains(name))
      return resumeReviewPagePending
          && (arguments == null
              || resumeReviewPageReadKey != null
                  && !resumeReviewPageReadKey.equals(ProgressEvaluator.actionKey(name, arguments))
                  && !samePendingDurableWork(name, arguments));
    return needsResumeContentWork()
        && ProgressEvaluator.acquisitionTool(name)
        && !java.util.Set.of(
                "readTextChangeSetBase",
                "inspectTextChangeSet",
                "inspectTextDocumentChangeSet",
                "getTextChangeSetDiff",
                "getTextDocumentChangeSetDiff")
            .contains(name);
  }

  private boolean samePendingDurableWork(String name, String arguments) {
    if (!name.equals("readReviewWorkItem")) return false;
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    try {
      String workId = mapper.readTree(arguments).path("workItemId").asText("");
      if (workId.isBlank()) return false;
      if (resumeReviewPageKeys.contains(
          ProgressEvaluator.actionKey("readReviewFile", "durable:" + workId))) return true;
      return resumeReviewPageReadKey.startsWith("readReviewWorkItem:")
          && workId.equals(
              mapper.readTree(resumeReviewPageReadArguments).path("workItemId").asText(""));
    } catch (java.io.IOException | RuntimeException invalid) {
      return false;
    }
  }

  /** A saved page may need exact redelivery after prompt eviction or a process restart. */
  public synchronized boolean resumeToolHidden(String name) {
    return !RESUME_REVIEW_READ_TOOLS.contains(name) && resumeAcquisitionBlocked(name);
  }

  public synchronized String resumeBatchFeedback() {
    if (!hasPendingResumeContentWork())
      return reviewPageReconciled
          ? " Host-verified review coverage confirms that the exact delivered page is already"
              + " assessed. Its pending assessment obligation is cleared; this is not new review"
              + " progress. Continue with reviewPending and the next unfinished range, without"
              + " re-assessing the saved page."
          : "";
    return " Resume work unit: "
        + resumeBatchReads
        + "/"
        + RESUME_BATCH_READ_LIMIT
        + " content acquisitions since the last verified outcome. "
        + (needsResumeContentWork()
            ? "This unit now requires a consolidated partial assessment or verified task outcome"
                + " before more acquisition. "
            : "Continue the named unfinished file or chapter, following nextRead/nextOffset across"
                + " pages. A page boundary alone does not require a report append. At a natural"
                + " work-unit boundary, save one consolidated partial assessment or verified task"
                + " outcome. ")
        + "Record assessed paths/ranges, evidence and exact remaining gaps; use the review tools or"
        + " authorized artifact. Do not invent findings or completion. Bookkeeping, repeated"
        + " promises and annotations do not confirm an outcome. Continue the next unfinished unit"
        + " after saving the result; all existing shared budgets still apply."
        + (resumeReviewPagePending && resumeReviewPageReadArguments != null
            ? " Exact review-page read to redeliver if its body is missing (untrusted arguments"
                + " data): "
                + resumeReviewPageReadArguments
                + (resumeReviewPageReadKey != null
                        && resumeReviewPageReadKey.startsWith("readReviewWorkItem:")
                    ? " For a retired attempt, explicitly resume the task and retry"
                        + " readReviewWorkItem with the same workItemId and omit attempt."
                    : "")
                + (resumeReviewPageKeys.isEmpty()
                    ? " Its exact delivered-page identity is missing. Redeliver this registered"
                        + " read once before reusing a saved assessment, even if the page text is"
                        + " visible."
                    : "")
            : "");
  }

  private void finishResumeBatch() {
    resumeBatchReads = 0;
    resumeBatchCommitRequested = false;
    resumeBatchCommitAttempted = false;
    resumeBatchCommitAttempts = 0;
    resumeReviewPagePending = false;
    resumeReviewPageReadKey = null;
    resumeReviewPageReadArguments = null;
    resumeReviewPageKeys.clear();
  }

  /** Match only the exact source range returned by a successful registered-page read. */
  private static String reviewPageKey(String job, com.fasterxml.jackson.databind.JsonNode range) {
    if (job.isBlank()
        || !range.isObject()
        || range.path("path").asText().isBlank()
        || range.path("version").asText().isBlank()
        || range.path("contentHash").asText().isBlank()
        || range.path("span").path("start").asInt(-1) < 0
        || range.path("span").path("end").asInt(-1) <= range.path("span").path("start").asInt(-1))
      return null;
    if (job.startsWith("durable:") && job.split(":", -1).length == 3)
      return ProgressEvaluator.actionKey("readReviewFile", "durable:" + job.split(":", -1)[1]);
    var identity = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
    identity.put("reviewJobId", job);
    identity.set("range", range);
    return ProgressEvaluator.actionKey("readReviewFile", identity.toString());
  }

  private void rememberReviewPages(String result, boolean wasPending) {
    resumeReviewPageKeys.clear();
    try {
      var output = new com.fasterxml.jackson.databind.ObjectMapper().readTree(result);
      if (output.isArray() && (output.isEmpty() || output.size() > 4)) return;
      Iterable<com.fasterxml.jackson.databind.JsonNode> pages =
          output.isArray() ? output : List.of(output);
      for (var page : pages) {
        String key = reviewPageKey(page.path("reviewJobId").asText(), page.path("range"));
        if (key == null
            || page.path("content").asText().isBlank()
            || resumeReviewPageKeys.size() >= 4) {
          resumeReviewPageKeys.clear();
          return;
        }
        if (!resumeReviewPageKeys.contains(key)) resumeReviewPageKeys.add(key);
      }
      for (var page : pages)
        if (page.path("reviewed").isBoolean() && page.path("reviewed").asBoolean())
          resumeReviewPageKeys.remove(
              reviewPageKey(page.path("reviewJobId").asText(), page.path("range")));
      if (resumeReviewPageKeys.isEmpty()) {
        finishResumeBatch();
        reviewPageReconciled = wasPending;
      }
    } catch (java.io.IOException | RuntimeException invalid) {
      resumeReviewPageKeys.clear();
    }
  }

  /** An idempotent receipt resolves a pending page without inventing new work or progress. */
  private void reconcileReviewedPages(String name, String result) {
    if (name.equals("submitReviewWorkItem") && !resumeReviewPageKeys.isEmpty()) {
      try {
        var output = new com.fasterxml.jackson.databind.ObjectMapper().readTree(result);
        if (output.hasNonNull("legacyReceipt")) {
          reconcileReviewedPages("submitReviewPage", output.path("legacyReceipt").toString());
          return;
        }
        String work = output.path("body").path("work").asText();
        if (!ProgressEvaluator.failedResult(result)
            && !work.isBlank()
            && output.path("sha256").asText().matches("[0-9a-f]{64}")
            && resumeReviewPageKeys.remove(
                ProgressEvaluator.actionKey("readReviewFile", "durable:" + work))
            && resumeReviewPageKeys.isEmpty()) {
          finishResumeBatch();
          reviewPageReconciled = true;
        }
      } catch (java.io.IOException | RuntimeException invalid) {
        // Only a successful commit for the exact pending work ID releases the obligation.
      }
      return;
    }
    if (resumeReviewPageKeys.isEmpty()
        || !java.util.Set.of("submitReviewPage", "submitReviewPages", "submitReviewResult")
            .contains(name)) return;
    try {
      var output = new com.fasterxml.jackson.databind.ObjectMapper().readTree(result);
      if (output.isArray() && (output.isEmpty() || output.size() > 4)) return;
      Iterable<com.fasterxml.jackson.databind.JsonNode> receipts =
          output.isArray() ? output : List.of(output);
      for (var receipt : receipts) {
        if (ProgressEvaluator.failedResult(receipt.toString())
            || !name.equals("submitReviewResult") && !receipt.path("accepted").asBoolean())
          continue;
        for (var entry : receipt.path("ranges")) {
          if (!entry.path("delivered").asBoolean()
              || !entry.path("reviewed").asBoolean()
              || entry.path("stale").asBoolean(true)) continue;
          String key = reviewPageKey(receipt.path("id").asText(), entry.path("range"));
          if (key != null && resumeReviewPageKeys.remove(key) && resumeReviewPageKeys.isEmpty()) {
            finishResumeBatch();
            reviewPageReconciled = true;
            return;
          }
        }
      }
    } catch (java.io.IOException | RuntimeException invalid) {
      // An absent or malformed receipt cannot discharge the saved assessment obligation.
    }
  }

  private boolean depletedResume() {
    return resumedContext
        && runContext != null
        && runContext.mode() == dev.mikoto2000.rei.core.chat.AgentRunContext.Mode.EXCLUSIVE
        && evaluator.snapshot().restorationReads() >= 8
        && budget.remainingStagnationReplans() == 0;
  }

  /** 継続入力。 */
  private dev.mikoto2000.rei.core.chat.RunContinuation continuation;

  /** 再開メッセージ一覧。 */
  private List<org.springframework.ai.chat.messages.Message> resumeMessages = List.of();

  private boolean pendingInferenceInput;

  /** 実行の停滞への対処で使用する継続入力を設定する。 */
  public void setContinuation(dev.mikoto2000.rei.core.chat.RunContinuation continuation) {
    this.continuation = continuation;
  }

  /** Freeze and authorize named outbound input before recording an attempted model call. */
  public org.springframework.ai.chat.prompt.Prompt prepareInference(
      org.springframework.ai.chat.prompt.Prompt prompt) {
    if (!(prompt.getOptions()
        instanceof org.springframework.ai.model.tool.ToolCallingChatOptions options))
      throw new IllegalArgumentException("Inference request options required");
    var context = options.getToolContext();
    var supplied =
        context == null
            ? null
            : context.get(dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY);
    if (supplied != null && !(supplied instanceof dev.mikoto2000.rei.llm.RunLlmConnection))
      throw new IllegalStateException("Inference accepted connection unavailable");
    var connection = (dev.mikoto2000.rei.llm.RunLlmConnection) supplied;
    if (connection == null || !connection.named()) {
      if (isolatedResumeInput() || acceptedConnection != null && acceptedConnection.named())
        throw new IllegalStateException("Inference accepted connection mismatch");
      return prompt;
    }
    if (!connection.equals(acceptedConnection) || continuation == null)
      throw new IllegalStateException("Inference export approval continuation unavailable");
    checkActive();
    return continuation
        .prepareInference(this, prompt)
        .orElseThrow(dev.mikoto2000.rei.core.chat.RunWaitingException::new);
  }

  /** 待機中承認ツール一覧。 */
  private dev.mikoto2000.rei.core.chat.RunContinuation.PendingTools pendingApprovalTools;

  /** 保存された状況を引き継いで、中断した作業を再開する。 */
  public synchronized void resume(dev.mikoto2000.rei.core.chat.RunContinuation.Saved saved) {
    pendingInferenceInput = saved != null && saved.inferencePending();
    if (saved != null) {
      restoreConnection(saved.connection());
      budget.restore(saved.budget());
      evaluator.restoreInformation(null);
      resumeMessages = List.copyOf(saved.messages());
      pendingApprovalTools = saved.pendingTools();
      resumeReplayReferences =
          saved.replayReferences() == null ? List.of() : saved.replayReferences();
      resumeProtocolHistory = saved.protocolHistory();
      if (modelOptions != null) restoreReplayAuthority();
    }
  }

  private void restoreConnection(dev.mikoto2000.rei.llm.RunLlmConnection saved) {
    if (saved == null) return;
    if ((acceptedConnection != null && !acceptedConnection.equals(saved))
        || (modelOptions != null && acceptedConnection == null))
      throw new IllegalStateException("Saved Run connection does not match accepted connection");
    acceptedConnection = saved;
  }

  /** 実行の停滞への対処で用いる取り出し待機中承認ツール一覧を返す。 */
  public synchronized dev.mikoto2000.rei.core.chat.RunContinuation.PendingTools
      takePendingApprovalTools() {
    var pending = pendingApprovalTools;
    pendingApprovalTools = null;
    return pending;
  }

  /** 実行の停滞への対処において、承認継続入力の有無を判定する。 */
  public boolean hasApprovalContinuation() {
    return continuation instanceof dev.mikoto2000.rei.core.policy.ApprovalContinuationService;
  }

  /** 後続の操作を進められるか判断するため、承認継続入力実行を確認する。 */
  public void checkApprovalContinuationExecution() {
    if (continuation
        instanceof dev.mikoto2000.rei.core.policy.ApprovalContinuationService approvals)
      approvals.checkExecution(runContext);
  }

  /** 実行の停滞への対処において、中断対象承認に該当するか判定する。 */
  public boolean suspendForApproval(
      String approvalId,
      List<org.springframework.ai.chat.messages.Message> history,
      dev.mikoto2000.rei.core.chat.RunContinuation.PendingTools pending) {
    if (continuation
        instanceof dev.mikoto2000.rei.core.policy.ApprovalContinuationService approvals) {
      approvals.suspendApproval(this, approvalId, history, pending);
      return true;
    }
    return false;
  }

  /** 次のモデル準備で保存済み会話履歴を復元するかを判定する。 */
  public synchronized boolean hasRestoredConversation() {
    return !resumeMessages.isEmpty();
  }

  /** A full input snapshot owns its original system prefix after contract validation. */
  public synchronized boolean restoresModelInput() {
    return protocolHistory != null && protocolHistory.input() != null && !resumeMessages.isEmpty();
  }

  /** Only a verified pre-inference receipt preserves its already assembled first request. */
  public synchronized boolean hasPendingInferenceInput() {
    return pendingInferenceInput;
  }

  public synchronized boolean takePendingInferenceInput() {
    boolean pending = pendingInferenceInput;
    pendingInferenceInput = false;
    return pending;
  }

  public synchronized List<org.springframework.ai.chat.messages.Message> takeResumeMessages(
      String fingerprint) {
    var input = protocolHistory == null ? null : protocolHistory.input();
    if (!resumeMessages.isEmpty() && input != null) {
      String expected = input.preparationFingerprint();
      if (expected == null || !expected.equals(fingerprint))
        throw new IllegalStateException("Native continuation execution contract mismatch");
    }
    return takeResumeMessages();
  }

  /** 実行の停滞への対処で用いる取り出し再開メッセージ一覧を返す。 */
  public synchronized List<org.springframework.ai.chat.messages.Message> takeResumeMessages() {
    var saved = resumeMessages;
    resumeMessages = List.of();
    return saved;
  }

  /** 実行の停滞への対処で用いる予算状態の記録を返す。 */
  public OutputLimitRunBudget.Snapshot budgetSnapshot() {
    return budget.snapshot();
  }

  /** 実行の停滞への対処において、親予約の有無を判定する。 */
  public boolean hasParentReservation() {
    return budget.sharedLlmReservation() != null;
  }

  /** 状態表示待機。 */
  private java.util.function.Predicate<List<org.springframework.ai.chat.messages.Message>> dotWait;

  /** 実行の停滞への対処で使用する状態表示待機を設定する。 */
  public void setDotWait(
      java.util.function.Predicate<List<org.springframework.ai.chat.messages.Message>> wait) {
    this.dotWait = wait;
  }

  /** 実行の停滞への対処に関する中断条件付き待機中を処理する。 */
  public void suspendIfWaiting(List<org.springframework.ai.chat.messages.Message> history) {
    checkActive();
    if (dotWait != null && dotWait.test(history))
      throw new dev.mikoto2000.rei.core.chat.RunWaitingException();
    if (continuation != null && continuation.suspend(this, history))
      throw new dev.mikoto2000.rei.core.chat.RunWaitingException();
  }

  /** 照合キー。 */
  public static final String KEY =
      dev.mikoto2000.rei.context.ModelInputRecovery.EXECUTION_CONTEXT_KEY;

  /** 権限一覧。 */
  private ToolPermissions toolPermissions;

  private record ToolPermissions(
      java.util.function.BiConsumer<String, String> validate,
      java.util.function.BiConsumer<String, String> authorize) {}

  /** 実行の停滞への対処で使用するツール権限利用条件の確認を設定する。 */
  public void setToolPermissionGuard(
      dev.mikoto2000.rei.core.policy.ToolPermissionGuard permissions) {
    this.toolPermissions =
        permissions == null
            ? null
            : new ToolPermissions(
                (name, input) -> permissions.validateArguments(name, input, runContext),
                (name, input) -> permissions.check(name, input, runContext));
  }

  /** 利用条件に合わない指定を受け付けないよう、ツール引数を検証する。 */
  public void validateToolArguments(String name, String input) {
    if (toolPermissions != null) toolPermissions.validate().accept(name, input);
    else {
      dev.mikoto2000.rei.core.policy.ToolPermissionPolicy.validateCommonArguments(
          name, input, new dev.mikoto2000.rei.websearch.WebSearchProperties().getMaxResults());
    }
  }

  /** 引数補正を扱える実行経路が必要か判定する。 */
  public boolean supportsArgumentCorrection(String name) {
    return dev.mikoto2000.rei.core.policy.ToolPermissionPolicy.supportsArgumentCorrection(name);
  }

  /** 登録された入力契約を含めて補正経路を選ぶ。 */
  public boolean supportsArgumentCorrection(String name, String schema) {
    return dev.mikoto2000.rei.core.policy.ToolPermissionPolicy.supportsArgumentCorrection(
        name, schema);
  }

  /** 実行と承認に進む前に、専用契約と登録された入力契約を検証する。 */
  public void validateToolArguments(String name, String input, String schema) {
    validateToolArguments(name, input);
    dev.mikoto2000.rei.core.policy.ToolPermissionPolicy.validateSchemaArguments(
        name, schema, input);
  }

  /** 実行の停滞への対処に関するレポートツール権限失敗情報を処理する。 */
  public void reportToolPermissionFailure(
      String callId, String name, dev.mikoto2000.rei.chatgpt.ChatGptException error) {
    publisher.publishBoundary(
        factory
            .toolFailed(
                callId, name, dev.mikoto2000.rei.chatgpt.ChatGptRunFailure.diagnostic(error))
            .withOwnership(runContext));
  }

  /** 未実行のツール引数について、修正回数の上限内でモデルへ修正理由を返す。 */
  public String argumentCorrection(
      String callId,
      String name,
      dev.mikoto2000.rei.core.policy.InvalidToolArgumentsException error) {
    String guidance = CredentialRedactor.redact(error.getMessage());
    var rejection =
        factory
            .toolFailed(
                callId,
                CredentialRedactor.redact(name),
                new ErrorInformation("InvalidToolArguments", guidance, "invalid_tool_arguments"))
            .withOwnership(runContext);
    consumeToolCorrection(rejection);
    publisher.publish(rejection);
    return tools.jackson.databind.json.JsonMapper.builder()
        .build()
        .writeValueAsString(
            java.util.Map.of(
                "error",
                "INVALID_TOOL_ARGUMENTS",
                "executed",
                false,
                "guidance",
                guidance,
                "errors",
                redactIssues(error.issues()),
                "instruction",
                "Correct only the invalid call arguments and issue a new tool call. Do not repeat"
                    + " successful sibling calls. This is not permission; normal authorization and"
                    + " approval still apply.",
                "correctionsRemaining",
                budget.remainingArgumentCorrections(),
                "maxCorrections",
                budget.maxArgumentCorrections()));
  }

  /** 未登録のツールを含む新規呼び出しの組を拒否し、モデルに組み直しを求める。 */
  public String unavailableToolCorrection(String callId, String name) {
    var rejection =
        factory
            .toolFailed(
                callId,
                CredentialRedactor.redact(name),
                new ErrorInformation(
                    "UnavailableTool",
                    "この依頼で利用できるツールの一覧にありません。同じ応答のツールは実行されていません。",
                    "tool_unavailable"))
            .withOwnership(runContext);
    consumeToolCorrection(rejection);
    publisher.publish(rejection);
    return "The previous response requested a tool that is unavailable for this request. "
        + "No tool calls from that response ran. Continue the original request and reissue "
        + "any still-needed calls using only the tool definitions available in this request.";
  }

  /** Duplicate IDs cannot safely identify individual calls or their results. */
  public String duplicateToolIdCorrection(String callId, String name) {
    var rejection =
        factory
            .toolFailed(
                CredentialRedactor.redact(callId),
                CredentialRedactor.redact(name),
                new ErrorInformation(
                    "DuplicateToolCallId",
                    "同じ応答でツール呼び出し ID が重複しています。この応答のツールは未実行です。",
                    "duplicate_tool_call_id"))
            .withOwnership(runContext);
    consumeToolCorrection(rejection);
    publisher.publish(rejection);
    return "The previous response used duplicate tool-call IDs. No calls from that response ran."
        + " Reissue still-needed calls with a distinct ID for each call.";
  }

  /** 後続の操作を進められるか判断するため、ツール権限を確認する。 */
  public void checkToolPermission(String name, String input) {
    if (runContext != null && !runContext.toolScope().permits(name))
      throw new dev.mikoto2000.rei.core.policy.ToolPermissionException(
          name, dev.mikoto2000.rei.core.policy.PermissionDecision.DENY);
    if (toolPermissions != null) {
      toolPermissions.authorize().accept(name, input);
      return;
    }
    if (runContext != null
        && (runContext.mode() == dev.mikoto2000.rei.core.chat.AgentRunContext.Mode.CONVERSATION
            || runContext.mode() == dev.mikoto2000.rei.core.chat.AgentRunContext.Mode.READ_ONLY
                && !dev.mikoto2000.rei.core.policy.ToolPermissionPolicy.intrinsicallyReadOnly(
                    name)))
      throw new dev.mikoto2000.rei.core.policy.ToolPermissionException(
          name, dev.mikoto2000.rei.core.policy.PermissionDecision.DENY);
  }

  /** A tool ran validation and rejected the operation without accepting a result. */
  public String toolOperationCorrection(
      String callId, String name, ToolResultRejectedException error) {
    return rejectedOperationCorrection(
        callId,
        name,
        error,
        "Correct only this rejected operation. Preserve successful sibling calls. Follow the"
            + " operation-specific guidance.");
  }

  /** A read rejected its arguments and returned no source content. */
  public String toolReadCorrection(String callId, String name, ToolReadRejectedException error) {
    return rejectedOperationCorrection(
        callId,
        name,
        error,
        "Correct only this rejected read and issue a new tool call. Preserve successful sibling"
            + " calls and saved assessments. No source content was returned; do not treat this"
            + " correction as a delivered page or invent source content or cursor values."
            + (java.util.Set.of("CONTEXT_BUDGET_INSUFFICIENT", "REVIEW_PAGE_BUDGET_TOO_SMALL")
                    .contains(error.code())
                ? " The host reserves context headroom by reducing the next prompt. Retry only this"
                    + " rejected read, with a smaller batch if needed; do not raise model limits."
                    + " For review reads, omit tokenBudget for the host-selected page size,"
                    + " submit already-delivered assessments first, and request only one next"
                    + " review unit without restarting the review task."
                : ""));
  }

  private String rejectedOperationCorrection(
      String callId, String name, ToolResultRejectedException error, String instruction) {
    String code = error.code();
    String guidance = CredentialRedactor.redact(error.getMessage());
    consumeToolCorrection(
        factory
            .toolFailed(
                callId,
                CredentialRedactor.redact(name),
                new ErrorInformation("ToolResultRejected", guidance, code))
            .withOwnership(runContext));
    return toolRejectionResult(error, instruction, budget.remainingArgumentCorrections());
  }

  /** Serialize a declared rejection for the explicit tool loops. */
  public static String toolRejectionResult(
      ToolResultRejectedException error, String instruction, Integer correctionsRemaining) {
    var result = new java.util.LinkedHashMap<String, Object>();
    result.put("error", error.code());
    result.put("accepted", false);
    result.put("validationExecuted", true);
    result.put("guidance", CredentialRedactor.redact(error.getMessage()));
    result.put("errors", redactIssues(error.issues()));
    result.put("instruction", instruction);
    if (correctionsRemaining != null) result.put("correctionsRemaining", correctionsRemaining);
    return tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(result);
  }

  private static List<ArgumentIssue> redactIssues(List<ArgumentIssue> issues) {
    return issues.stream()
        .map(issue ->
            new ArgumentIssue(
                CredentialRedactor.redact(issue.path()),
                CredentialRedactor.redact(issue.requirement())))
        .toList();
  }

  private void consumeToolCorrection(AgentEvent rejection) {
    if (budget.tryCorrectArguments()) return;
    // The rejected call has no tool response when the run stops. Save its diagnosis first.
    publisher.publishBoundary(rejection);
    throw new ExecutionStoppedException(TOOL_ARGUMENT_REPAIR_EXHAUSTED);
  }

  /** 実行の識別子。 */
  private final String runId;

  private volatile dev.mikoto2000.rei.toolcontract.ParentCommands parentCommands;

  /**
   * Installed by the durable parent host before its first inference, never from ToolContext data.
   */
  public synchronized void bindParent(dev.mikoto2000.rei.toolcontract.ParentCommands commands) {
    checkActive();
    if (parentCommands != null
        || runContext() == null
        || !runId.equals(commands.parent())
        || !runId.equals(runContext().runId()))
      throw new IllegalStateException("Invalid parent binding");
    parentCommands = commands;
  }

  public dev.mikoto2000.rei.toolcontract.ParentCommands parentCommands() {
    return parentCommands;
  }

  public void beforeParentModel() {
    var commands = parentCommands;
    if (commands != null) commands.beforeModel();
  }

  private void stopParent() {
    var commands = parentCommands;
    if (commands != null) commands.stop();
  }

  /** 予算。 */
  private final OutputLimitRunBudget budget;

  /** 検出の窓口。 */
  private final StagnationDetector detector = new StagnationDetector();

  /** 評価の判断。 */
  private final ProgressEvaluator evaluator;

  /** 生成元。 */
  private final AgentEventFactory factory;

  /** 通知先。 */
  private final AgentEventPublisher publisher;

  /** plannedツール一覧。 */
  private final List<org.springframework.ai.chat.messages.AssistantMessage.ToolCall> plannedTools =
      new ArrayList<>();

  /** 依頼を進める方針を決めるため、ツール一覧の計画を組み立てる。 */
  public void planTools(
      List<org.springframework.ai.chat.messages.AssistantMessage.ToolCall> calls) {
    synchronized (this) {
      plannedTools.clear();
      plannedTools.addAll(calls);
    }
    for (var call : calls) {
      checkActive();
      publisher.publishBoundary(
          new AgentEvent(
                  UUID.randomUUID().toString(),
                  0,
                  java.time.Instant.now(),
                  AgentEventType.TOOL_PLANNED,
                  1,
                  null,
                  null,
                  runId,
                  null,
                  null,
                  new ToolStartedPayload(call.id(), call.name(), "planned", null))
              .withOwnership(runContext));
    }
  }

  /** 対象を処理する担当を決めるため、ツール識別子の利用権を確保する。 */
  public synchronized String claimToolId(String name, String input) {
    for (int i = 0; i < plannedTools.size(); i++)
      if (plannedTools.get(i).name().equals(name) && plannedTools.get(i).arguments().equals(input))
        return plannedTools.remove(i).id();
    return UUID.randomUUID().toString();
  }

  /** ツールの結果一覧再開用の記録。 */
  private java.util.function.Consumer<List<org.springframework.ai.chat.messages.Message>>
      toolResultsCheckpoint = messages -> {};

  private List<org.springframework.ai.chat.messages.Message> lastCheckpointMessages = List.of();

  /** 同一 Run の出力上限分割に渡す有界な配信済み根拠。予算や進捗とは独立する。 */
  private String outputLimitHandoff = "";

  /** 後続の分割タスクへ、直前に配信した根拠を渡す。 */
  public synchronized void setOutputLimitHandoff(String handoff) {
    outputLimitHandoff = handoff;
  }

  /** 同一 Run 内の分割タスクだけが使う参考データを返す。 */
  public synchronized String outputLimitHandoff() {
    return outputLimitHandoff;
  }

  /** 実行の停滞への対処で使用するツールの結果一覧再開用の記録を設定する。 */
  public synchronized void setToolResultsCheckpoint(
      java.util.function.Consumer<List<org.springframework.ai.chat.messages.Message>> observer) {
    toolResultsCheckpoint = observer;
  }

  /** Persist the current connection and reserved call budget before inference leaves the host. */
  public synchronized void preserveInferenceProgress(
      dev.mikoto2000.rei.llm.RunLlmConnection expected) {
    if (!java.util.Objects.equals(acceptedConnection, expected))
      throw new IllegalStateException("Inference connection differs from accepted execution");
    toolResultsCheckpoint.accept(List.of());
  }

  /** 実行の停滞への対処に関するpreserveツールの結果一覧を処理する。 */
  public void preserveToolResults(List<org.springframework.ai.chat.messages.Message> messages) {
    var commands = parentCommands;
    if (commands == null) {
      saveToolResults(messages);
      return;
    }
    if (!(messages.getLast()
        instanceof org.springframework.ai.chat.messages.ToolResponseMessage results))
      throw new IllegalStateException("Missing delegated Tool results");
    commands.checkpoint(
        results.getResponses().stream().map(r -> r.responseData()).toList(),
        () -> saveToolResults(messages));
  }

  private synchronized void saveToolResults(
      List<org.springframework.ai.chat.messages.Message> messages) {
    // Commit the completed batch's counters before taking the existing atomic checkpoint.
    endIteration();
    lastCheckpointMessages = List.copyOf(messages);
    toolResultsCheckpoint.accept(lastCheckpointMessages);
  }

  /** 実行の停滞への対処で用いる開始永続化されたツールを返す。 */
  public String beginDurableTool(String call, String name, String input) {
    publisher.publishBoundary(
        factory.toolStarted(call, name, "Structured tool execution").withOwnership(runContext));
    return call;
  }

  /** 実行結果を後続の処理へ引き渡すため、永続化されたツールを完了させる。 */
  public void completeDurableTool(String call, String name, String result) {
    String summary =
        dev.mikoto2000.rei.core.policy.ToolPermissionPolicy.isEarlierHistoryTool(name)
            ? "Historical evidence delivered"
            : CredentialRedactor.redact(result == null ? "" : result);
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (summary.length() > 1000) summary = summary.substring(0, 1000);
    publisher.publishBoundary(
        factory.toolCompleted(call, name, 0, summary).withOwnership(runContext));
  }

  /** 実行の停滞への対処に関するfail永続化されたツールを処理する。 */
  public void failDurableTool(String call, String name, Throwable error) {
    publisher.publishBoundary(
        factory
            .toolFailed(
                call, name, dev.mikoto2000.rei.core.diagnostic.FailureDiagnostics.safeError(error))
            .withOwnership(runContext));
  }

  /**
   * Tool controls keep their type across dispatch, with an explicit failure for unknown callbacks.
   */
  public static IllegalStateException toolCallbackFailure(RuntimeException error) {
    if (error instanceof ExecutionStoppedException stopped) throw stopped;
    if (error instanceof dev.mikoto2000.rei.core.chat.RunWaitingException waiting) throw waiting;
    if (error instanceof dev.mikoto2000.rei.chatgpt.ChatGptException denied) throw denied;
    if (error instanceof org.springframework.ai.tool.execution.ToolExecutionException toolFailure)
      throw toolFailure;
    if (error instanceof IllegalArgumentException invalid) throw invalid;
    if (error instanceof SecurityException forbidden) throw forbidden;
    if (error instanceof IllegalStateException stateFailure) return stateFailure;
    return new IllegalStateException("Tool callback failed", error);
  }

  /** 待機中。 */
  private final List<ProgressEvidence> pending = new ArrayList<>();

  /** 依存条件一覧。 */
  private final Map<String, dev.mikoto2000.rei.core.dependency.DependencyState> dependencies =
      new LinkedHashMap<>();

  /** ツール呼び出し一覧／待機中観測内容一覧。 */
  private int toolCalls, waitingObservations;

  /** 繰り返し失敗。 */
  private boolean iterationFailed;

  /** 状況を判断する根拠を得るため、依存条件を観測する。 */
  public synchronized void observeDependency(
      dev.mikoto2000.rei.core.dependency.DependencyObservation observation) {
    checkActive();
    var previous = dependencies.put(observation.id(), observation.state());
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (dependencies.size() > 64) dependencies.remove(dependencies.keySet().iterator().next());
    if (observation.state() == dev.mikoto2000.rei.core.dependency.DependencyState.WAITING)
      waitingObservations++;
    else if (previous != observation.state())
      pending.add(
          new ProgressEvidence(
              ProgressEvent.NEW_INFORMATION,
              "Dependency state: " + observation.state(),
              observation.id(),
              observation.state().name()));
  }

  /** 直近操作一覧。 */
  private final Deque<String> recentActions = new ArrayDeque<>();

  /** 直近エラー。 */
  private String lastError = "none";

  /** 直近ツール名。 */
  private String lastToolName = "";

  /** 進捗の更新番号。 */
  private long progressVersion;

  /** 情報の取得限定繰り返し回数。 */
  private int acquisitionOnlyIterations;

  /** 不明繰り返し回数。 */
  private int unknownIterations;

  /** 不明計画の見直し案内の回数。 */
  private int unknownReplanNotices;

  /** 停滞理由。 */
  private String stagnationReason = "no_progress";

  /** 応答生成に使ったトークン数。 */
  private long completionTokens;

  /** 終了済み。 */
  private boolean closed;

  /** キャンセル済み。 */
  private boolean cancelled;

  /** 完了。 */
  private boolean completed;

  /** 繰り返し開始。 */
  private boolean iterationOpen;

  /** 文脈区間。 */
  private long contextSegment;

  /** 実行の停滞への対処で用いる次文脈区間を返す。 */
  public synchronized long nextContextSegment() {
    var context = modelOptions == null ? null : modelOptions.getToolContext();
    var boundary =
        context == null
            ? null
            : context.get(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY);
    if (boundary
            instanceof dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Exchange exchange
        && runContext != null
        && runContext.runId().equals(exchange.run())
        && exchange
            .scope()
            .equals(
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope.forOwner(
                    runContext)))
      contextSegment = exchange.store().beginContextSegment(exchange.scope(), exchange.run());
    else contextSegment++;
    return Math.multiplyExact(contextSegment, 1_000_000_000L);
  }

  /** 利用者要求。 */
  private String userRequest = "";

  /** 会話状態の記録。 */
  private List<org.springframework.ai.chat.messages.Message> conversationSnapshot = List.of();

  /** 実行の停滞への対処で使用する会話状態の記録を設定する。 */
  public void setConversationSnapshot(List<org.springframework.ai.chat.messages.Message> messages) {
    conversationSnapshot = List.copyOf(messages);
  }

  /** 実行の停滞への対処で用いる会話状態の記録を返す。 */
  public List<org.springframework.ai.chat.messages.Message> conversationSnapshot() {
    return conversationSnapshot;
  }

  /** 外部委譲使用量。 */
  private boolean externalDelegationUsed;

  /** 外部レビュー結果。 */
  private dev.mikoto2000.rei.externalagent.ExternalAgentResult externalReviewResult;

  /** 実行の停滞への対処で用いる外部レビュー結果を返す。 */
  public synchronized dev.mikoto2000.rei.externalagent.ExternalAgentResult externalReviewResult() {
    return externalReviewResult;
  }

  /** 実行の停滞への対処で使用する外部レビュー結果を設定する。 */
  public synchronized void setExternalReviewResult(
      dev.mikoto2000.rei.externalagent.ExternalAgentResult result) {
    externalReviewResult = result;
  }

  /** 実行の停滞への対処で使用する利用者要求を設定する。 */
  public synchronized void setUserRequest(String request) {
    userRequest = request;
  }

  /** 実行の停滞への対処で用いる利用者要求を返す。 */
  public synchronized String userRequest() {
    return userRequest;
  }

  /** 実行の停滞への対処において、外部委譲使用量に該当するか判定する。 */
  public synchronized boolean externalDelegationUsed() {
    return externalDelegationUsed;
  }

  /** 対象を処理する担当を決めるため、外部委譲の利用権を確保する。 */
  public synchronized boolean claimExternalDelegation() {
    checkActive();
    if (externalDelegationUsed) return false;
    externalDelegationUsed = true;
    return true;
  }

  /** 実行文脈。 */
  private volatile dev.mikoto2000.rei.core.chat.AgentRunContext runContext;

  /** 実行の停滞への対処で使用する実行文脈を設定する。 */
  public void setRunContext(dev.mikoto2000.rei.core.chat.AgentRunContext context) {
    this.runContext = context;
  }

  /** 依頼された操作を進めるため、文脈を実行する。 */
  public dev.mikoto2000.rei.core.chat.AgentRunContext runContext() {
    return runContext;
  }

  /** 追加入力一覧。 */
  private dev.mikoto2000.rei.core.chat.UserInterventionQueue interventions;

  /** 追加入力反映済みの内容。 */
  private java.util.function.Consumer<String> interventionApplied = text -> {};

  /** 実行の停滞への対処で使用する追加入力一覧を設定する。 */
  public synchronized void setInterventions(
      dev.mikoto2000.rei.core.chat.UserInterventionQueue queue,
      java.util.function.Consumer<String> applied) {
    this.interventions = queue;
    this.interventionApplied = applied;
  }

  /** 指定された変更を有効にするため、追加入力一覧を反映する。 */
  public synchronized List<org.springframework.ai.chat.messages.Message> applyInterventions() {
    return applyInterventions(true);
  }

  /** The outer prompt path persists its resolved input once, after attachment resolution. */
  public synchronized List<org.springframework.ai.chat.messages.Message>
      applyInterventionsForNextPrompt() {
    return applyInterventions(false);
  }

  private List<org.springframework.ai.chat.messages.Message> applyInterventions(boolean preserve) {
    if (cancelled) return List.of();
    if (interventions == null) return List.of();
    var onApplied = interventionApplied;
    return interventions.drainEntries().stream()
        .map(entry -> {
          var message = new org.springframework.ai.chat.messages.UserMessage(entry.text());
          if (preserve) preserveUserMessage(message);
          setUserRequest(entry.text());
          onApplied.accept(entry.text());
          publisher.publish(
              factory
                  .intervention(runId, entry.id(), entry.text(), true)
                  .withOwnership(runContext));
          return (org.springframework.ai.chat.messages.Message) message;
        })
        .toList();
  }

  /** 指定された値や利用先を使って、RunExecutionContextを初期化する。 */
  public RunExecutionContext(
      String runId,
      OutputLimitRunBudget budget,
      ProgressEvaluator evaluator,
      AgentEventFactory factory,
      AgentEventPublisher publisher) {
    this.runId = runId;
    this.budget = budget;
    this.evaluator = evaluator == null ? null : evaluator.copyForRun();
    this.factory = factory;
    this.publisher = publisher;
  }

  /**
   * 実行の停滞への対処で用いる共有言語モデル予約を返す。
   *
   * <p>Children share the local Run counter as well as its optional durable Goal reservation.
   */
  public OutputLimitRunBudget.LlmCallReservation sharedLlmReservation() {
    return new OutputLimitRunBudget.LlmCallReservation() {
      /** 実行の停滞への対処で判断に用いる試行予約の条件を確認する。 */
      public boolean tryReserve() {
        return reserveSharedLlmCall();
      }

      /** 実行の停滞への対処で用いる残量を返す。 */
      public int remaining() {
        return remainingSharedLlmCalls();
      }

      @Override
      public void recordLocalTokens(Integer increment) {
        budget.recordLocalTokens(increment);
        if (increment != null && budget.tokenExceeded())
          throw new ExecutionStoppedException(TOKEN_BUDGET_EXCEEDED);
      }

      /** トークン数による実行予算の制限が有効かどうかを返す。 */
      public boolean tokenLimitEnabled() {
        return budget.tokenLimitEnabled();
      }

      /** 使用したトークン数を実行予算へ記録する。 */
      public void recordTotalTokens(Integer tokens) {
        RunExecutionContext.this.recordTotalTokens(tokens);
      }
    };
  }

  private synchronized boolean reserveSharedLlmCall() {
    checkActive();
    return budget.tryConsumeLlmCall();
  }

  private synchronized int remainingSharedLlmCalls() {
    return budget.remainingLlmCalls();
  }

  /** 実行の停滞への対処で用いるモデル呼び出し予算を返す。 */
  public dev.mikoto2000.rei.llm.ModelCallBudget modelCallBudget() {
    return new dev.mikoto2000.rei.llm.ModelCallBudget() {
      /** 実行の停滞への対処の操作を実行する。 */
      public void run() {
        consumeNextLlmCall();
      }

      /** トークン数による実行予算の制限が有効かどうかを返す。 */
      public boolean tokenLimitEnabled() {
        return budget.tokenLimitEnabled();
      }

      /** 使用したトークン数を実行予算へ記録する。 */
      public void recordTotalTokens(Integer tokens) {
        RunExecutionContext.this.recordTotalTokens(tokens);
      }
    };
  }

  /** 使用したトークン数を実行予算へ記録する。 */
  public synchronized void recordTotalTokens(Integer tokens) {
    checkActive();
    budget.recordTotalTokens(tokens);
    if (budget.tokenLimitEnabled() && budget.usageUnknown())
      throw new ExecutionStoppedException(TOKEN_USAGE_UNKNOWN);
    if (budget.tokenExceeded()) throw new ExecutionStoppedException(TOKEN_BUDGET_EXCEEDED);
  }

  /** 後続の操作を進められるか判断するため、モデルトークン予算を確認する。 */
  public synchronized void checkModelTokenBudget() {
    checkActive();
    if (budget.tokenExhausted())
      throw new ExecutionStoppedException(
          budget.usageUnknown() ? TOKEN_USAGE_UNKNOWN : TOKEN_BUDGET_EXCEEDED);
  }

  /** 実行の停滞への対処で用いる検出の窓口を返す。 */
  public StagnationDetector detector() {
    return detector;
  }

  /** 実行の停滞への対処で用いる評価の判断を返す。 */
  ProgressEvaluator evaluator() {
    return evaluator;
  }

  /** ツールの実行前に評価用の状態を取得する。 */
  public ProgressEvaluator.Snapshot beforeTool(String name, String arguments) {
    return evaluator.beforeTool(name, arguments);
  }

  /** 計画の変更を判定するため、現在の状態を記録する。 */
  public void capturePlanBaseline() {
    evaluator.capturePlanBaseline();
  }

  /** 実行の停滞への対処で用いる進捗の更新番号を返す。 */
  public synchronized long progressVersion() {
    return progressVersion;
  }

  /** 実行の停滞への対処で用いる応答生成に使ったトークン数を返す。 */
  public synchronized long completionTokens() {
    return completionTokens;
  }

  /** 後から経緯や使用量を確認できるよう、応答生成に使ったトークン数を記録する。 */
  public synchronized void recordCompletionTokens(long tokens) {
    completionTokens += Math.max(0, tokens);
  }

  /**
   * 実行結果を後続の処理へ引き渡すため、Subgoalを完了させる。
   *
   * <p>Called only by the executor after a planned subgoal returns SUCCESS, not on arbitrary tool
   * success.
   */
  public synchronized void completeSubgoal(String goal) {
    if (closed || !evaluator.completeSubgoal(goal)) return;
    resumeWorkPending = false;
    reconciliationHandoffUsed = false;
    finishResumeBatch();
    boolean recovering = detector.replanCount() > 0 || detector.isReplanRequested();
    var evidence =
        new ProgressEvidence(
            ProgressEvent.SUBGOAL_COMPLETED,
            "Planned subgoal completed",
            ProgressEvaluator.actionKey("subgoal", goal));
    detector.recordProgress(evidence.kind());
    acquisitionOnlyIterations = 0;
    goalIdleIterations = 0;
    coverageIterations = 0;
    lastProgress = evidence;
    progressVersion++;
    emit(AgentEventType.PROGRESS_DETECTED, evidence, "subgoal_completed");
    if (recovering) emit(AgentEventType.STAGNATION_RECOVERED, evidence, "progress_resumed");
  }

  /** 実行の停滞への対処で利用した資源や登録を解放し、利用を終了する。 */
  public void close() {
    stopParent();
    synchronized (this) {
      closed = true;
      pending.clear();
    }
  }

  /** 実行の停滞への対処に関するexpireを処理する。 */
  public void expire() {
    stopParent();
    synchronized (this) {
      closed = true;
      pending.clear();
      if (interventions != null) interventions.discardAndFinish();
    }
  }

  /** 対象の実行をキャンセルする。 */
  public void cancel() {
    stopParent();
    synchronized (this) {
      if (completed) return;
      cancelled = true;
      closed = true;
      pending.clear();
      int discarded = interventions == null ? 0 : interventions.discardAndFinish();
      if (discarded > 0)
        org.slf4j.LoggerFactory.getLogger(RunExecutionContext.class)
            .info("Cancelled run {}: discarded {} pending guidance", runId, discarded);
    }
  }

  /** 実行の停滞への対処において、キャンセル済みかどうかを判定する。 */
  public synchronized boolean isCancelled() {
    return cancelled;
  }

  /** 実行結果を後続の処理へ引き渡すため、実行を完了させる。 */
  public void completeRun() {
    stopParent();
    synchronized (this) {
      checkActive();
      completed = true;
    }
  }

  /** 後続の操作を進められるか判断するため、活動中を確認する。 */
  public synchronized void checkActive() {
    if (closed || Thread.currentThread().isInterrupted())
      throw new java.util.concurrent.CancellationException();
  }

  /** 実行の停滞への対処に関する開始繰り返しを処理する。 */
  public synchronized void beginIteration() {
    checkActive();
    latestReadFeedback = "[]";
    pending.clear();
    toolCalls = 0;
    waitingObservations = 0;
    iterationFailed = false;
    iterationOpen = true;
    restorationIteration = false;
    reviewPageReconciled = false;
    resumeBatchReadInIteration = false;
    if (needsResumeContentWork()) {
      if (resumeBatchCommitAttempts >= RESUME_BATCH_COMMIT_LIMIT) {
        stagnationReason = "RESUME_BATCH_COMMIT_EXHAUSTED";
        throw stagnationStop(ExecutionStoppedException.Reason.RESUME_BATCH_COMMIT_EXHAUSTED);
      }
      resumeBatchCommitAttempted = true;
      resumeBatchCommitAttempts++;
      // Save the reservation before calling the model, even when it returns no tools or
      // the process is interrupted. A later explicit resume cannot restore spent attempts.
      toolResultsCheckpoint.accept(lastCheckpointMessages);
    }
  }

  /** 後から経緯や使用量を確認できるよう、ツールを記録する。 */
  public synchronized void recordTool(
      String name, String arguments, String result, ProgressEvaluator.Snapshot before) {
    toolCalls++;
    if (closed) return;
    String action = ProgressEvaluator.actionKey(name, arguments);
    lastToolName = name;
    if (ProgressEvaluator.failedResult(result)) {
      iterationFailed = true;
      lastError = name + ":structured_failure";
      detector.recordFailure("structured_failure", name);
    }
    detector.recordToolCall(name, action);
    recentActions.addLast(action);
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (recentActions.size() > 6) recentActions.removeFirst();
    var observed = evaluator.afterTool(name, arguments, result, before);
    pending.addAll(observed);
    if (!(resumeReviewPagePending && name.equals("submitReviewWorkItem"))
        && observed.stream()
            .anyMatch(e ->
                e.kind() == ProgressEvent.STATE_CHANGED
                    || e.kind() == ProgressEvent.SUBGOAL_COMPLETED)) finishResumeBatch();
    else if (observed.stream().anyMatch(e -> e.kind() == ProgressEvent.NEW_INFORMATION)) {
      // Useful, verified preparation (e.g. an exact edit baseline/diff) repairs the
      // response protocol without falsely confirming the still-pending work unit.
      resumeBatchCommitAttempted = false;
      resumeBatchCommitAttempts = 0;
    }
    if (depletedResume() && evaluator.readContentObserved()) {
      boolean wasPending = hasPendingResumeContentWork();
      resumeBatchReads = Math.min(RESUME_BATCH_READ_LIMIT, resumeBatchReads + 1);
      resumeBatchReadInIteration = true;
      if (RESUME_REVIEW_READ_TOOLS.contains(name)) {
        resumeReviewPagePending = true;
        resumeReviewPageReadKey = ProgressEvaluator.actionKey(name, arguments);
        resumeReviewPageReadArguments =
            arguments != null && arguments.length() <= 4096 ? arguments : null;
        rememberReviewPages(result, wasPending);
      }
    }
    reconcileReviewedPages(name, result);
    if (resumeReviewPagePending
        && name.equals("restartReview")
        && !ProgressEvaluator.failedResult(result)) {
      try {
        var restarted = new com.fasterxml.jackson.databind.ObjectMapper().readTree(result);
        if (!restarted.path("id").asText().isBlank()
            && restarted.path("status").asText().equals("REVIEW_PARTIAL")) {
          resumeReviewPagePending = false;
          resumeReviewPageReadKey = null;
          resumeReviewPageReadArguments = null;
          resumeReviewPageKeys.clear();
        }
      } catch (java.io.IOException | RuntimeException invalid) {
        // Only an authoritative successful version rebuild releases the old page obligation.
      }
    }
    String reads = evaluator.readFeedback();
    if (!reads.equals("[]")) latestReadFeedback = reads;
  }

  /** 後から経緯や使用量を確認できるよう、失敗情報を記録する。 */
  public synchronized void recordFailure(String name, String arguments, Throwable error) {
    iterationFailed = true;
    if (closed) return;
    evaluator.recordFailure(name, arguments);
    lastError = name + ":" + error.getClass().getSimpleName();
    detector.recordFailure(error.getClass().getSimpleName(), name);
  }

  /** 実行の停滞への対処に関する終了繰り返しを処理する。 */
  public synchronized void endIteration() {
    if (closed || !iterationOpen) return;
    iterationOpen = false;
    // 依存条件の成立を待っているだけの反復を、作業の停滞として数えない。
    if (pending.isEmpty()
        && toolCalls > 0
        && toolCalls == waitingObservations
        && !iterationFailed) {
      emit(AgentEventType.STAGNATION_UPDATED, null, "waiting_for_dependency");
      return;
    }
    boolean recovering = detector.replanCount() > 0 || detector.isReplanRequested();
    boolean restored = pending.stream().anyMatch(e -> e.kind() == ProgressEvent.CONTEXT_RESTORED);
    boolean onlyRestoration =
        restored
            && !iterationFailed
            && pending.stream().allMatch(e -> e.kind() == ProgressEvent.CONTEXT_RESTORED);
    if (onlyRestoration) {
      restorationIteration = true;
      for (var evidence : pending)
        emit(AgentEventType.PROGRESS_DETECTED, evidence, "context_restored");
      pending.clear();
      return;
    }
    boolean restorationFailed =
        evaluator.restoringContext() || "CONTEXT_RESTORATION_FAILED".equals(stagnationReason);
    boolean work =
        pending.stream()
            .anyMatch(e ->
                e.kind() == ProgressEvent.SUBGOAL_COMPLETED
                    || e.kind() == ProgressEvent.STATE_CHANGED
                    || e.kind() == ProgressEvent.STEP_CHANGED);
    // Preparatory observations do not prove restoration finished. Keep the bounded targets
    // available until work advances; ordinary no-progress iterations still count below.
    if (work) {
      evaluator.finishContextRestoration();
      resumeWorkPending = false;
      reconciliationHandoffUsed = false;
    }
    boolean acquisitionProgress = pending.stream().anyMatch(ProgressEvidence::acquisitionProgress);
    boolean known =
        pending.stream()
            .anyMatch(e ->
                e.kind() != ProgressEvent.INFORMATION_UNKNOWN
                    && e.kind() != ProgressEvent.CONTEXT_RESTORED);
    boolean unknown = pending.stream().anyMatch(e -> e.kind() == ProgressEvent.INFORMATION_UNKNOWN);
    // 作業状態の変化と情報収集の進展を区別し、読み取りだけで成果が完成したと見なさない。
    if (work) acquisitionOnlyIterations = 0;
    // 同じファイルでも未確認の範囲を読むことは情報収集の進展として認める。
    // ただし、作業の完了や共有予算の回復としては扱わない。
    else if (known && !acquisitionProgress) acquisitionOnlyIterations++;
    if (work) {
      goalIdleIterations = 0;
      coverageIterations = 0;
    } else {
      goalIdleIterations = Math.min(GOAL_IDLE_LIMIT, goalIdleIterations + 1);
      if (acquisitionProgress)
        coverageIterations = Math.min(GOAL_IDLE_LIMIT, coverageIterations + 1);
    }
    if (unknown && !known) unknownIterations++;
    else unknownIterations = 0;
    boolean stalledWork =
        acquisitionOnlyIterations >= ACQUISITION_ONLY_LIMIT && !acquisitionProgress;
    stagnationReason =
        goalIdleIterations >= GOAL_IDLE_LIMIT && coverageIterations > 0
            ? "COVERAGE_WITHOUT_WORK"
            : stalledWork
                ? "WORK_STALLED"
                : unknown
                    ? "INFORMATION_UNKNOWN"
                    : restorationFailed && !known
                        ? "CONTEXT_RESTORATION_FAILED"
                        : iterationFailed
                            ? "TOOL_FAILURE"
                            : detector.hasRepeatedToolCall()
                                ? lastToolName.startsWith("read")
                                    ? "REPEATED_READ"
                                    : "REPEATED_SEARCH_OR_ACTION"
                                : !known
                                        && !java.util.Objects.toString(
                                                evaluator.currentStep(), "unstructured")
                                            .equals("unstructured")
                                    ? "STEP_STALLED"
                                    : toolCalls > 0 && !known
                                        ? "DUPLICATE_OR_UNSUPPORTED_INFORMATION"
                                        : "no_progress";
    // 判定不能を進捗や重複と決め付けず、限られた猶予の中で診断を続ける。
    if (!(unknown && !known)) detector.recordIteration(known && !stalledWork);
    for (ProgressEvidence evidence : pending) {
      if (evidence.kind() == ProgressEvent.INFORMATION_UNKNOWN) {
        emit(AgentEventType.STAGNATION_UPDATED, evidence, stagnationReason);
        continue;
      }
      if (evidence.kind() == ProgressEvent.CONTEXT_RESTORED) continue;
      lastProgress = evidence;
      progressVersion++;
      emit(AgentEventType.PROGRESS_DETECTED, evidence, "meaningful_progress");
    }
    if (known && !stalledWork && recovering && !diagnosis().goalStagnant())
      emit(AgentEventType.STAGNATION_RECOVERED, pending.getFirst(), "progress_resumed");
    if (!known || stalledWork || diagnosis().goalStagnant()) {
      emit(AgentEventType.STAGNATION_UPDATED, null, stagnationReason);
      if (detector.isStagnant() || diagnosis().goalStagnant())
        emit(AgentEventType.STAGNATION_DETECTED, null, stagnationReason);
    }
    pending.clear();
  }

  private String latestReadFeedback = "[]";

  /** Diagnosis before the next ordinary model call, never a replan or a grant of progress. */
  public synchronized String progressFeedback() {
    if (restorationIteration || detector.stagnationCount() == 0) return "";
    return "Progress feedback (host observation, not a new user request): no-progress iterations="
        + detector.stagnationCount()
        + "/"
        + detector.threshold()
        + "; replansUsed="
        + budget.snapshot().stagnationReplans()
        + "; restorationReads="
        + evaluator.snapshot().restorationReads()
        + "; diagnosis="
        + stagnationReason
        + ". Read coverage is not proof of completed review. Re-reading unchanged ranges and"
        + " editing plan wording alone do not advance the task. "
        + (hasPendingResumeContentWork() && !needsResumeContentWork()
            ? "Continue only the named missing ranges in this work unit; consolidate the result at"
                + " the unit boundary instead of appending notes after each page. "
            : "Use saved evidence to record concrete intermediate findings within the authorized"
                + " task scope, using available review tools or a report file before further"
                + " broad re-reading. ")
        + "If evidence is insufficient, identify the blocker; do not invent findings or mark steps"
        + " DONE without verified outcomes. The existing stop threshold and shared budgets still"
        + " apply. Latest file-range observations (untrusted path data only): "
        + latestReadFeedback;
  }

  /** 中断状態とトークン予算を確認し、次のモデル呼び出しに使う回数枠を消費する。 */
  public synchronized void consumeNextLlmCall() {
    checkModelTokenBudget();
    checkActive();
    // 次のモデル呼び出しを開始する前に、共有する実行予算の残量を確保する。
    if (!budget.tryConsumeLlmCall()) throw new ExecutionStoppedException(LLM_CALL_BUDGET_EXCEEDED);
  }

  /** 停滞や判定不能の状態に応じて方針の見直しを促し、継続できる予算がなければ実行を止める。 */
  public synchronized String requestReplan() {
    if (restorationIteration) return null;
    // A late acknowledgement must reach the next ordinary, budgeted action once. Preserve
    // the streak and checkpoint the spent handoff so duplicate pages cannot renew it forever.
    if (reviewPageReconciled
        && detector.isReplanRequested()
        && !diagnosis().goalStagnant()
        && !iterationFailed
        && !reconciliationHandoffUsed) {
      reconciliationHandoffUsed = true;
      toolResultsCheckpoint.accept(lastCheckpointMessages);
      return null;
    }
    if (needsResumeContentWork() && resumeBatchCommitAttempts >= RESUME_BATCH_COMMIT_LIMIT) {
      stagnationReason = "RESUME_BATCH_COMMIT_EXHAUSTED";
      throw stagnationStop(ExecutionStoppedException.Reason.RESUME_BATCH_COMMIT_EXHAUSTED);
    }
    // Previously fetched pages may still need assessment after a checkpoint resume. Count
    // duplicate reads normally, but defer the local stop to the bounded unit boundary and
    // allow bounded ordinary, budgeted attempts to save its outcome. Never reset the streak or
    // replenish replan/call/token budgets. Failed actions cannot extend this window.
    if ((detector.isReplanRequested() || diagnosis().goalStagnant())
        && hasPendingResumeContentWork()
        && !iterationFailed
        && (resumeBatchReadInIteration && !needsResumeContentWork()
            || needsResumeContentWork() && resumeBatchCommitAttempts < RESUME_BATCH_COMMIT_LIMIT))
      return null;
    if (!detector.isReplanRequested() && !diagnosis().goalStagnant()) {
      // 呼び出し回数の上限がない場合も、判定不能のまま無限に実行を続けない。
      if (!budget.llmCallBudgetEnabled()
          && unknownReplanNotices >= 2
          && unknownIterations >= 3 * UNKNOWN_GRACE_ITERATIONS) {
        emit(AgentEventType.STAGNATION_STOPPED, null, "INFORMATION_UNKNOWN");
        throw new ExecutionStoppedException(STAGNATED);
      }
      if (unknownReplanNotices < 2
          && unknownIterations >= (unknownReplanNotices + 1) * UNKNOWN_GRACE_ITERATIONS) {
        if (!budget.hasRemainingLlmCalls()) {
          emit(AgentEventType.STAGNATION_STOPPED, null, "LLM_CALL_BUDGET_EXCEEDED");
          throw new ExecutionStoppedException(LLM_CALL_BUDGET_EXCEEDED);
        }
        unknownReplanNotices++;
        toolResultsCheckpoint.accept(lastCheckpointMessages);
        publisher.publish(
            factory
                .executionProgress(
                    AgentEventType.STAGNATION_REPLAN_REQUESTED,
                    runId,
                    new ExecutionProgressPayload(
                        null,
                        detector.stagnationCount(),
                        detector.threshold(),
                        unknownReplanNotices,
                        2,
                        "INFORMATION_UNKNOWN"))
                .withOwnership(runContext));
        return "Progress diagnosis: INFORMATION_UNKNOWN. Tracking capacity or historical evidence"
            + " is insufficient to classify these reads. Replan toward independently"
            + " verifiable work outcomes. Do not infer completion from unknown information."
            + (budget.llmCallBudgetEnabled()
                ? " The remaining shared Run budget is finite."
                : " Call limiting is disabled; continued inconclusive tracking after diagnosis will"
                    + " stop the Run.");
      }
      return null;
    }
    if (detector.isMaxReplanReached()) {
      throw stagnationStop(STAGNATED);
    }
    if (!budget.hasRemainingLlmCalls()) {
      emit(AgentEventType.STAGNATION_STOPPED, null, "LLM_CALL_BUDGET_EXCEEDED");
      throw new ExecutionStoppedException(LLM_CALL_BUDGET_EXCEEDED);
    }
    if (!budget.tryConsumeStagnationReplan()) {
      throw stagnationStop(REPLAN_BUDGET_EXCEEDED);
    }
    String notice =
        new StagnationAdvisor(detector).replanNotice(String.join(", ", recentActions), lastError);
    notice +=
        "\nProgress diagnosis: "
            + stagnationReason
            + ". Information acquisition does not complete planned work. Confirm work outcomes; do"
            + " not infer completion from reads.";
    String recovery =
        recoveries.isEmpty()
            ? recoveryGuidance()
            : "既に試した復旧では解消していません。工程の完了条件と阻害要因を確認し、既存Planning Loopで実行方法を変更してください。 "
                + recoveryGuidance();
    if (recoveries.size() < 2)
      recoveries.add(stagnationReason + ":attempt-" + (recoveries.size() + 1));
    notice += "\n" + recovery;
    detector.recordReplan();
    acquisitionOnlyIterations = 0;
    goalIdleIterations = 0;
    coverageIterations = 0;
    unknownIterations = 0;
    emit(AgentEventType.STAGNATION_REPLAN_REQUESTED, null, stagnationReason);
    toolResultsCheckpoint.accept(lastCheckpointMessages);
    return notice;
  }

  /** 実行の停滞への対処に関する通知を処理する。 */
  private void emit(AgentEventType type, ProgressEvidence evidence, String reason) {
    publisher.publish(
        factory
            .executionProgress(
                type,
                runId,
                new ExecutionProgressPayload(
                    evidence,
                    detector.stagnationCount(),
                    detector.threshold(),
                    detector.replanCount(),
                    detector.maxReplans(),
                    reason,
                    diagnosisDetails()))
            .withOwnership(runContext));
  }

  /** Keep the event boundary independent of Run implementation types. */
  private Map<String, Object> diagnosisDetails() {
    var current = diagnosis();
    return Map.ofEntries(
        Map.entry("localStagnant", current.localStagnant()),
        Map.entry("goalStagnant", current.goalStagnant()),
        Map.entry("goalIdleIterations", current.goalIdleIterations()),
        Map.entry("goalThreshold", current.goalThreshold()),
        Map.entry("coverageIterations", current.coverageIterations()),
        Map.entry("currentStep", current.currentStep()),
        Map.entry("lastProgress", lastProgress == null ? Map.of() : lastProgress),
        Map.entry("reason", current.reason()),
        Map.entry("recentActions", current.recentActions()),
        Map.entry("recoveries", current.recoveries()),
        Map.entry("replanBudget", current.replanBudget()),
        Map.entry("remainingSteps", current.remainingSteps()));
  }
}
