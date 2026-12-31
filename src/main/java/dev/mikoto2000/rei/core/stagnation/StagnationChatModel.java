package dev.mikoto2000.rei.core.stagnation;

import dev.mikoto2000.rei.context.ToolScope;
import dev.mikoto2000.rei.core.chat.ToolLoopSupport;
import dev.mikoto2000.rei.llm.OutputLimitDetector;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 実行の停滞への対処に必要な停滞応答生成に使うモデルを扱う。
 *
 * <p>Explicit streaming LLM -> tool-result loop. Existing client advisors still own prompt/memory
 * handling.
 */
public final class StagnationChatModel implements ChatModel {
  private static final String REVIEW_RECOVERY = "rei.incompleteReviewRecovery";

  private final java.util.function.Function<
          dev.mikoto2000.rei.core.chat.AgentRunContext, java.util.Set<String>>
      reviewRecoveryTools;
  private java.util.function.BiFunction<
          Prompt, RunExecutionContext, dev.mikoto2000.rei.llm.discovery.ToolDiscovery.Session>
      discoveryStart;
  private java.util.function.Consumer<Prompt> outboundToolValidator;
  private java.util.function.ToIntFunction<Prompt> toolRegistrationLimit =
      ignored -> Integer.MAX_VALUE;

  public StagnationChatModel withToolDiscovery(
      dev.mikoto2000.rei.llm.discovery.ToolDiscovery value) {
    outboundToolValidator = value == null ? null : value::validateOutbound;
    toolRegistrationLimit = value == null ? ignored -> Integer.MAX_VALUE : value::registrationLimit;
    discoveryStart =
        value == null
            ? null
            : (prompt, context) ->
                value.start(prompt, context, callback -> observe(callback, context));
    return this;
  }

  private Prompt projectTools(Prompt prompt, RunExecutionContext execution) {
    var outbound =
        execution.toolDiscovery() == null ? prompt : execution.toolDiscovery().project(prompt);
    if (outboundToolValidator != null) outboundToolValidator.accept(outbound);
    return outbound;
  }

  private AutoCloseable protectTools(
      Prompt prompt, ChatResponse response, RunExecutionContext execution) {
    return execution.toolDiscovery() == null
        ? () -> {}
        : execution.toolDiscovery().protect(prompt, response);
  }

  /** 委譲先。 */
  private final ChatModel delegate;

  private final int maxStreamTimeoutRetries;

  /** 文脈の組み立て。 */
  private final java.util.function.BiFunction<Prompt, Assembly, Prompt> assemblePrompt;

  private final java.util.function.ToLongBiFunction<Prompt, Long> reserveContextOffset;
  private final java.util.function.Consumer<Prompt> accountOutbound;

  private final java.util.function.BiConsumer<Prompt, dev.mikoto2000.rei.core.chat.AgentRunContext>
      confirmDelivery;
  private final java.util.function.BiConsumer<
          List<org.springframework.ai.chat.messages.Message>,
          dev.mikoto2000.rei.core.chat.AgentRunContext>
      preserveDeliveredResults;
  private final java.util.function.Function<dev.mikoto2000.rei.core.chat.AgentRunContext, String>
      reviewContinuation;
  private final java.util.function.Consumer<dev.mikoto2000.rei.core.chat.AgentRunContext>
      requireReviewed;
  private final java.util.function.BiConsumer<dev.mikoto2000.rei.core.chat.AgentRunContext, Boolean>
      finishReview;

  private record Assembly(String conversation, String run, Runnable checkActive) {}

  /** ツール一覧。 */
  private final dev.mikoto2000.rei.core.chat.ToolLoopSupport tools =
      new dev.mikoto2000.rei.core.chat.ToolLoopSupport();

  /** 実行の停滞への対処を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public StagnationChatModel(ChatModel delegate) {
    this(delegate, null);
  }

  /** 指定された値や利用先を使って、StagnationChatModelを初期化する。 */
  public StagnationChatModel(
      ChatModel delegate, dev.mikoto2000.rei.core.contextbudget.ContextAssembler assembler) {
    this(delegate, assembler, 0);
  }

  /** Configure bounded model retries before tool execution. */
  public StagnationChatModel(
      ChatModel delegate,
      dev.mikoto2000.rei.core.contextbudget.ContextAssembler assembler,
      int maxStreamTimeoutRetries) {
    if (maxStreamTimeoutRetries < 0 || maxStreamTimeoutRetries > 3)
      throw new IllegalArgumentException("Stream timeout retries must be 0 to 3");
    this.maxStreamTimeoutRetries = maxStreamTimeoutRetries;
    this.delegate = delegate;
    this.assemblePrompt =
        assembler == null
            ? null
            : (prompt, input) ->
                assembler.assemble(prompt, input.conversation(), input.run(), input.checkActive());
    this.reserveContextOffset =
        assembler == null ? (prompt, offset) -> offset : assembler::reserveContextOffset;
    this.accountOutbound = assembler == null ? prompt -> {} : assembler::accountOutbound;
    this.confirmDelivery = (prompt, owner) -> assembler.confirmedDelivery(prompt, owner);
    this.preserveDeliveredResults =
        (history, owner) ->
            assembler.preserveToolResults(history, owner.conversationId(), owner.runId());
    this.reviewContinuation = owner -> assembler.reviewContinuation(owner);
    this.reviewRecoveryTools = owner -> assembler.reviewRecoveryTools(owner);
    this.requireReviewed = owner -> assembler.requireReviewed(owner);
    this.finishReview =
        (owner, cancelled) -> assembler.finishReviewRun(owner, cancelled, false, null);
  }

  /** 実行の停滞への対処で参照する選択可能な設定を返す。 */
  @Override
  public ChatOptions getOptions() {
    return delegate.getOptions();
  }

  /** 実行の停滞への対処の要求を実行し、呼び出し元へ結果を返す。 */
  @Override
  public ChatResponse call(Prompt prompt) {
    if (context(prompt) == null) {
      if (outboundToolValidator != null) outboundToolValidator.accept(prompt);
      return delegate.call(prompt);
    }
    AtomicReference<ChatResponse> result = new AtomicReference<>();
    new MessageAggregator().aggregate(stream(prompt), result::set).blockLast();
    return result.get();
  }

  /** 実行の停滞への対処で用いる逐次データを返す。 */
  @Override
  public Flux<ChatResponse> stream(Prompt prompt) {
    RunExecutionContext context = context(prompt);
    if (context == null) {
      if (outboundToolValidator != null) outboundToolValidator.accept(prompt);
      return delegate.stream(prompt);
    }
    return Flux.defer(
            () -> {
              var prepared = prepare(prompt, context);
              var pending = context.takePendingApprovalTools();
              if (pending == null)
                return iteration(prepared, context, true, context.progressVersion());
              return Mono.fromCallable(
                      () -> {
                        context.checkActive();
                        context.beginIteration();
                        if (context.toolDiscovery() != null)
                          context
                              .toolDiscovery()
                              .validatePending(
                                  pending.calls().stream().map(c -> c.name()).toList());
                        Prompt outbound = projectTools(prepared, context);
                        var pendingResponse =
                            new ChatResponse(
                                List.of(
                                    new org.springframework.ai.chat.model.Generation(
                                        AssistantMessage.builder()
                                            .content(pending.text())
                                            .toolCalls(pending.calls())
                                            .build())));
                        try (var protection = protectTools(outbound, pendingResponse, context)) {
                          context.planTools(
                              pending
                                  .calls()
                                  .subList(pending.completed().size(), pending.calls().size()));
                          var result = tools.executePending(outbound, pending, context);
                          context.preserveToolResults(result.conversationHistory());
                          // A budget notice must end the turn for a new user message. Skipping the
                          // wait keeps a preceding external dependency from resuming this Run and
                          // continuing without new user input.
                          if (ToolLoopSupport.manualReadNotice(result) == null)
                            context.suspendIfWaiting(result.conversationHistory());
                          return result;
                        } finally {
                          context.endIteration();
                        }
                      })
                  .subscribeOn(Schedulers.boundedElastic())
                  .flatMapMany(result -> {
                    var terminal = terminalToolResponse(result, context);
                    if (terminal != null) return Flux.just(terminal);
                    return iteration(
                        new Prompt(
                            withoutResumeWorkReminder(result.conversationHistory()),
                            prepared.getOptions()),
                        context,
                        false,
                        context.progressVersion());
                  });
            })
        .doOnError(error -> {
          if (assemblePrompt != null)
            finishReview.accept(
                context.runContext(), error instanceof java.util.concurrent.CancellationException);
        })
        .doOnCancel(() -> {
          if (assemblePrompt != null) finishReview.accept(context.runContext(), true);
        });
  }

  private ChatResponse terminalToolResponse(
      ToolExecutionResult result, RunExecutionContext context) {
    var notice = ToolLoopSupport.manualReadNotice(result);
    if (notice != null) {
      context.checkActive();
      return new ChatResponse(List.of(new Generation(new AssistantMessage(notice))));
    }
    return result.returnDirect()
        ? new ChatResponse(ToolExecutionResult.buildGenerations(result))
        : null;
  }

  /** 実行の停滞への対処で用いる繰り返しを返す。 */
  private Flux<ChatResponse> iteration(
      Prompt originalPrompt, RunExecutionContext context, boolean prepaid, long progressAtLimit) {
    return Flux.defer(() -> {
      Prompt prompt = dev.mikoto2000.rei.core.chat.ToolLoopSupport.newIteration(originalPrompt);
      context.checkActive();
      context.checkModelTokenBudget();
      if (!prepaid) context.consumeNextLlmCall();
      boolean pendingInference = context.takePendingInferenceInput();
      Prompt actionPrompt =
          pendingInference
              ? prompt
              : reviewRecoveryPrompt(resumeRecoveryPrompt(prompt, context), context);
      String feedback =
          pendingInference ? "" : context.progressFeedback() + context.resumeBatchFeedback();
      String reviewGuidance = "";
      boolean ledgerRecovery =
          actionPrompt.getInstructions().stream()
              .anyMatch(
                  m -> Boolean.TRUE.equals(m.getMetadata().get("rei.reviewRecoveryGuidance")));
      if (!pendingInference
          && !context.isolatedResumeInput()
          && !ledgerRecovery
          && hasReviewProtocol(prompt)) {
        if (prompt.getOptions() instanceof ToolCallingChatOptions reviewOptions
            && java.util.Objects.requireNonNullElse(
                    reviewOptions.getToolCallbacks(), List.<ToolCallback>of())
                .stream()
                .anyMatch(t -> t.getToolDefinition().name().equals(ReviewToolProfile.TOOL)))
          reviewGuidance +=
              " Before repository review, call setReviewToolProfile(enabled=true) to reduce"
                  + " tool definitions on subsequent turns. Keep the review profile during"
                  + " assessment. Before repairs, commands, external research or other work,"
                  + " call setReviewToolProfile(enabled=false) to restore the original tools."
                  + " Switching does not grant permissions or count as review progress.";
        reviewGuidance +=
            " For a new whole-repository review prefer beginRepositoryReview,"
                + " scanReviewSnapshot until SEALED, then prefer readNextReviewWorkItems with"
                + " tokenBudget omitted to batch up to 4 small files in one shared budget."
                + " readNextReviewWorkItem remains available for one unit. It claims and reads"
                + " one semantic unit with a host-selected budget up to 100000 estimated"
                + " tokens, bounded by 1/8 of effective model input capacity and current free"
                + " context. Assess the whole delivered unit with"
                + " submitReviewWorkItem(workItemId,attempt,assessment,findings). Omit finding"
                + " start/end and cite unique exact evidence; the host computes coordinates."
                + " Submit each page of a batch separately in the same response, before"
                + " requesting the next batch. When continuing an existing durable task in a"
                + " new Run, call resumeRepositoryReview with that taskId before acquiring or"
                + " submitting work. Use listReviewTasks if the taskId is unknown. Reading"
                + " status or saved results does not bind the task. Do not create a second"
                + " legacy job for the same durable task. Submit assessed units first and read"
                + " the next unit in the same tool-call response. Read cross-file dependencies"
                + " when necessary to corroborate findings. Existing legacy jobs must be"
                + " completed through their original ledger. Prefer"
                + " readNextReviewWorkItem(taskId='legacy:' + reviewJobId) and"
                + " submitReviewWorkItem using the returned workItemId/attempt; this continues"
                + " pending semantic units without losing saved legacy assessments. The"
                + " following legacy guidance applies ONLY to explicit-target reviews or"
                + " existing legacy jobs.";
        if (!context.isResumedContext())
          reviewGuidance +=
              " For authorized review work, use beginReview for the explicit targets and"
                  + " criteria. Read a bounded unit with readReviewFile/readReviewPages, then"
                  + " persist its evidence-backed assessment with"
                  + " submitReviewPage/submitReviewPages before bulk-reading the next unit. Use"
                  + " only available tools. Preserve job IDs, exact delivered coordinates,"
                  + " findings and unresolved gaps; use reviewPending and reviewFindings to"
                  + " continue. Fetched content is not reviewed coverage. Do not defer all"
                  + " assessments until the entire corpus has been read.";
        else
          reviewGuidance +=
              " For review work, persist each assessed source range with beginReview,"
                  + " readReviewFile and a delivered-page assessment. Prefer readReviewPages"
                  + " and submitReviewPages for bounded batches; otherwise submitReviewPage:"
                  + " copy only the delivered path/offset/nextOffset and cite unique exact"
                  + " evidence quotes; the server supplies hashes and source coordinates. The"
                  + " legacy submitReviewResult requires the exact unchanged Range object. A"
                  + " matching quote proves presence, not that a defect exists. Corroborate"
                  + " cross-file claims against referenced source, navigation/configuration and"
                  + " rendered output before repairs. Use dismissReviewFinding, when available,"
                  + " for disproved candidates with a reason citing the counterevidence. If no"
                  + " reviewJobId exists, create one with beginReview for the explicit"
                  + " authorized targets and criteria; the missing ID is not a blocker. Use"
                  + " reviewPending to select unfinished ranges and reviewFindings for"
                  + " preserved candidates. Do not declare a previously submitted assessment"
                  + " unreviewed merely because its source left the current prompt. Changed"
                  + " source versions require restartReview. Reports supplement the ledger;"
                  + " repeatedly appending a list of unread files does not complete their"
                  + " review. An exact registered review page can be acquired at the unit"
                  + " boundary to prepare its structured assessment; submit that delivered"
                  + " range before further bulk reading. If that page leaves the prompt,"
                  + " redeliver it with the same job/path/version/offset/tokenBudget before"
                  + " assessing; never invent an assessment from ledger counts. Batch a work"
                  + " unit into one tool-call response: submit all assessed delivered pages"
                  + " first, then request their known nextOffset pages in the same response."
                  + " Assess only text already delivered. This confirms outcomes before"
                  + " acquiring new source. Follow the original scope through all remaining"
                  + " targets.";
        if (assemblePrompt != null) feedback += reviewContinuation.apply(context.runContext());
      }
      if (actionPrompt != prompt && !context.needsResumeContentWork())
        feedback +=
            " Broad discovery tools are temporarily unavailable during this depleted resume."
                + " Use the handed-off historical inventory, fetched coverage and read excerpts"
                + " to select an unfinished file or chapter. Read named missing content across"
                + " pages, then save one consolidated result for that work unit. The inventory"
                + " is not proof that all files exist unchanged or that review is complete."
                + " Normal discovery returns after verified work or step advancement; new"
                + " coverage alone does not end this recovery. Budgets are not replenished.";
      if (actionPrompt != prompt && context.needsResumeContentWork())
        feedback +=
            " Content acquisition is temporarily unavailable at the resumed work-unit boundary."
                + " Use only the text actually visible in this context to record an authorized"
                + " partial assessment for this unit. Cite the delivered path/range and"
                + " evidence, distinguish assessed content from unread or omitted content, and"
                + " state exact unresolved gaps. For review, use submitReviewResult for a"
                + " delivered review range or update the authorized review artifact"
                + " incrementally. Do not invent findings, evidence, authorization or"
                + " completion. If an assessment is not supportable, explain the specific"
                + " blockage instead of fabricating work. Actual work advancement restores"
                + " acquisition for the next work unit; failed writes, annotations and repeated"
                + " text alone do not.";
      var invocationMessages = new ArrayList<Message>(actionPrompt.getInstructions());
      if (!reviewGuidance.isEmpty()) {
        // Fixed protocol belongs beside the original system prefix; live state follows history.
        int prefixEnd = 0;
        while (prefixEnd < invocationMessages.size()
            && invocationMessages.get(prefixEnd) instanceof SystemMessage) prefixEnd++;
        invocationMessages.add(
            prefixEnd,
            SystemMessage.builder()
                .text(reviewGuidance)
                .metadata(java.util.Map.of("rei.reviewGuidance", true))
                .build());
      }
      if (!feedback.isEmpty())
        invocationMessages.add(
            SystemMessage.builder()
                .text(feedback)
                .metadata(java.util.Map.of("rei.progressFeedback", true))
                .build());
      Prompt invocationPrompt =
          ReviewToolProfile.select(new Prompt(invocationMessages, actionPrompt.getOptions()));
      context.beginIteration();
      AtomicReference<ChatResponse> aggregate = new AtomicReference<>();
      AtomicReference<Prompt> sent = new AtomicReference<>();
      var invoked = new java.util.concurrent.atomic.AtomicBoolean();
      var reported = new java.util.concurrent.atomic.AtomicBoolean();
      Flux<ChatResponse> requests =
          assemblePrompt == null || context.runContext() == null || pendingInference
              ? Flux.defer(() -> {
                context.checkModelTokenBudget();
                var outbound = context.prepareInference(projectTools(invocationPrompt, context));
                accountOutbound.accept(outbound);
                context.captureModelInput(outbound);
                context.beforeParentModel();
                invoked.set(true);
                sent.set(outbound);
                return StreamTimeoutRetry.stream(
                    delegate,
                    outbound,
                    context,
                    context.parentCommands() == null ? maxStreamTimeoutRetries : 0,
                    aggregate::set);
              })
              : Mono.fromCallable(
                      () -> {
                        var scope =
                            dev.mikoto2000.rei.core.chat.AgentRunScope.open(context.runContext());
                        try (scope) {
                          try {
                            return assemblePrompt.apply(
                                invocationPrompt,
                                new Assembly(
                                    context.runContext().conversationId(),
                                    context.runContext().runId(),
                                    context::checkActive));
                          } catch (java.util.concurrent.CancellationException cancelled) {
                            // Disposal may interrupt the summary worker after the downstream
                            // subscriber has gone away.
                            if (context.isCancelled()) return null;
                            throw cancelled;
                          }
                        }
                      })
                  .subscribeOn(Schedulers.boundedElastic())
                  .flatMapMany(projected -> {
                    context.checkActive();
                    context.checkModelTokenBudget();
                    var outbound = context.prepareInference(projectTools(projected, context));
                    accountOutbound.accept(outbound);
                    context.captureModelInput(outbound);
                    context.beforeParentModel();
                    invoked.set(true);
                    sent.set(outbound);
                    return StreamTimeoutRetry.stream(
                        delegate,
                        outbound,
                        context,
                        context.parentCommands() == null ? maxStreamTimeoutRetries : 0,
                        aggregate::set);
                  });
      Flux<ChatResponse> response = requests;
      return response
          .concatWith(
              Flux.defer(() -> {
                ChatResponse result = aggregate.get();
                var generation = result == null ? null : result.getResult();
                if (generation == null) {
                  reported.set(true);
                  context.recordTotalTokens(null);
                  context.endIteration();
                  if (context.hasPendingResumeContentWork())
                    return continuePendingContentWork(prompt, null, context, progressAtLimit);
                  return finishOrContinueReview(prompt, null, context, progressAtLimit);
                }
                context.checkActive();
                if (assemblePrompt != null && sent.get() != null)
                  confirmDelivery.accept(sent.get(), context.runContext());
                var usage = result.getMetadata().getUsage();
                if (usage != null && usage.getPromptTokens() != null && usage.getPromptTokens() > 0)
                  dev.mikoto2000.rei.tooldelivery.ReadingMetrics.add(
                      context.runContext(), "providerInputTokens", usage.getPromptTokens());
                else
                  dev.mikoto2000.rei.tooldelivery.ReadingMetrics.add(
                      context.runContext(), "providerInputTokensUnavailable", 1);
                reported.set(true);
                context.recordTotalTokens(
                    dev.mikoto2000.rei.modelmessage.ModelTokenUsage.totalTokens(result));
                if (usage != null && usage.getCompletionTokens() != null) {
                  context.recordCompletionTokens(usage.getCompletionTokens());
                }
                if (!result.hasToolCalls() && !OutputLimitDetector.isOutputLimitReached(result))
                  dev.mikoto2000.rei.core.chat.ToolLoopSupport.persistResponse(
                      sent.get() == null ? invocationPrompt : sent.get(), result);
                if (result.hasToolCalls() && !OutputLimitDetector.isOutputLimitReached(result)) {
                  return Mono.fromCallable(
                          () -> {
                            context.checkActive();
                            Prompt actual = sent.get() == null ? invocationPrompt : sent.get();
                            try (var protection = protectTools(actual, result, context)) {
                              context.planTools(generation.getOutput().getToolCalls());
                              var toolResult =
                                  tools.executeResumable(
                                      dev.mikoto2000.rei.tooldelivery.FileReadContext
                                          .withProjection(
                                              context.toolDiscovery() == null
                                                  ? ReviewToolProfile.select(actionPrompt)
                                                  : new Prompt(
                                                      actionPrompt.getInstructions(),
                                                      actual.getOptions()),
                                              actual),
                                      result,
                                      context);
                              var history =
                                  withoutResumeWorkReminder(toolResult.conversationHistory());
                              if (assemblePrompt != null && context.runContext() != null)
                                preserveDeliveredResults.accept(history, context.runContext());
                              context.preserveToolResults(history);
                              // A budget notice must end the turn for a new user message. Skipping
                              // the wait keeps a preceding external dependency in the same batch
                              // from resuming this Run and continuing without new user input.
                              if (ToolLoopSupport.manualReadNotice(toolResult) == null)
                                context.suspendIfWaiting(history);
                              return toolResult;
                            } finally {
                              context.endIteration();
                            }
                          })
                      .subscribeOn(Schedulers.boundedElastic())
                      .flatMapMany(toolResult -> {
                        var terminal = terminalToolResponse(toolResult, context);
                        if (terminal != null) return Flux.just(terminal);
                        List<Message> messages =
                            new ArrayList<>(
                                withoutResumeWorkReminder(toolResult.conversationHistory()));
                        messages.addAll(context.applyInterventions());
                        String notice = context.requestReplan();
                        if (notice != null) messages.add(new UserMessage(notice));
                        return iteration(
                            new Prompt(messages, prompt.getOptions()),
                            context,
                            false,
                            progressAtLimit);
                      });
                }
                context.endIteration();
                if (!OutputLimitDetector.isOutputLimitReached(result)) {
                  var guidance = context.applyInterventions();
                  if (guidance.isEmpty()) {
                    if (context.hasPendingResumeContentWork())
                      return continuePendingContentWork(
                          prompt, generation.getOutput(), context, progressAtLimit);
                    return finishOrContinueReview(
                        prompt, generation.getOutput(), context, progressAtLimit);
                  }
                  List<Message> messages = new ArrayList<>(prompt.getInstructions());
                  messages.add(generation.getOutput());
                  messages.addAll(guidance);
                  return iteration(
                      new Prompt(messages, prompt.getOptions()), context, false, progressAtLimit);
                }
                String notice = context.requestReplan();
                if (notice != null || context.progressVersion() > progressAtLimit) {
                  List<Message> messages = new ArrayList<>(prompt.getInstructions());
                  // A length-truncated tool call has no complete arguments and must never
                  // be replayed/executed.
                  messages.add(
                      new AssistantMessage(Objects.toString(generation.getOutput().getText(), "")));
                  messages.add(
                      new UserMessage(
                          notice != null
                              ? notice
                              : "Continue the current goal from the verified progress. Do"
                                  + " not repeat completed actions. Keep the next output"
                                  + " concise."));
                  return iteration(
                      new Prompt(messages, prompt.getOptions()),
                      context,
                      false,
                      context.progressVersion());
                }
                context.setOutputLimitHandoff(
                    tools.captureOutputLimitHandoff(
                        (sent.get() == null ? invocationPrompt : sent.get()).getInstructions(),
                        generation.getOutput().getText(),
                        assemblePrompt == null || context.isolatedResumeInput()
                            ? ""
                            : reviewContinuation.apply(context.runContext()),
                        context.outputLimitHandoff()));
                return Flux.empty(); // Outer output-limit splitter handles a goal that made no
                // progress.
              }))
          .doOnError(error -> {
            context.endIteration();
            if (invoked.get() && !reported.getAndSet(true)) context.recordTotalTokens(null);
          })
          .doOnCancel(() -> {
            context.endIteration();
            if (invoked.get() && !reported.getAndSet(true)) {
              try {
                context.recordTotalTokens(null);
              } catch (RuntimeException stopped) {
                /* Already cancelled or blocked by unknown usage. */
              }
            }
          });
    });
  }

  /** Use the registered range protocol only when its callbacks are actually available. */
  private boolean hasReviewProtocol(Prompt prompt) {
    if (!(prompt.getOptions() instanceof ToolCallingChatOptions options)) return false;
    var callbacks = options.getToolCallbacks();
    if (callbacks == null) return false;
    var names = callbacks.stream().map(t -> t.getToolDefinition().name()).toList();
    return (names.containsAll(List.of("beginReview", "readReviewFile"))
            && (names.contains("submitReviewPage") || names.contains("submitReviewResult")))
        || names.containsAll(
            List.of("scanReviewSnapshot", "readNextReviewWorkItem", "submitReviewWorkItem"));
  }

  private Flux<ChatResponse> continueIncompleteReview(
      Prompt prompt, AssistantMessage reply, RunExecutionContext context, long progressAtLimit) {
    if (!(prompt.getOptions() instanceof ToolCallingChatOptions options))
      throw new ExecutionStoppedException(ExecutionStoppedException.Reason.REVIEW_PARTIAL);
    String notice = context.requestReplan();
    var messages = new ArrayList<Message>(withoutResumeWorkReminder(prompt.getInstructions()));
    if (reply != null) messages.add(reply);
    messages.add(
        SystemMessage.builder()
            .text(
                "The persisted review ledger still has unfinished or stale ranges. This response"
                    + " cannot complete the review. Continue the existing authorized review now;"
                    + " do not stop at a partial report or ask for another resume request. For"
                    + " currentRunTasks in the saved ledger, use each id as taskId and inspect"
                    + " reviewTaskStatus. If enumeration is SCANNING or VALIDATING, call"
                    + " scanReviewSnapshot until SEALED. Then readNextReviewWorkItems (or"
                    + " readNextReviewWorkItem) and submitReviewWorkItem for each delivered unit"
                    + " using its workItemId and attempt, until the task is COMPLETE. For legacy"
                    + " review jobs, use reviewStatus/reviewPending/readReviewFile and"
                    + " submitReviewPage or submitReviewResult; revalidate stale versions through"
                    + " restartReview. Preserve already verified assessments. Ordinary file reads"
                    + " and saving a Markdown report do not register assessments. Do not restart"
                    + " all files or append another unread-file report in place of assessing a"
                    + " delivered range. Inspect explicit enumeration errors rather than repeatedly"
                    + " scanning a FAILED snapshot. Existing cancellation, stagnation and shared"
                    + " call/token/replan limits still apply."
                    + reviewContinuation.apply(context.runContext())
                    + (notice == null ? "" : " " + notice))
            .metadata(java.util.Map.of("rei.resumeWorkReminder", true))
            .build());
    var toolContext = new HashMap<String, Object>();
    var configuredContext = options.getToolContext();
    if (configuredContext != null) toolContext.putAll(configuredContext);
    toolContext.put(REVIEW_RECOVERY, true);
    return iteration(
        new Prompt(messages, options.mutate().toolContext(toolContext).build()),
        context,
        false,
        progressAtLimit);
  }

  /** Keep recovery on ledger work rather than profile switches, report rewrites or final prose. */
  private Prompt reviewRecoveryPrompt(Prompt prompt, RunExecutionContext context) {
    if (assemblePrompt == null || !(prompt.getOptions() instanceof ToolCallingChatOptions options))
      return prompt;
    var toolContext = options.getToolContext();
    if (toolContext == null || !Boolean.TRUE.equals(toolContext.get(REVIEW_RECOVERY)))
      return prompt;
    var required = reviewRecoveryTools.apply(context.runContext());
    var availableCallbacks = options.getToolCallbacks();
    if (required == null || required.isEmpty() || availableCallbacks == null) return prompt;
    var callbacks =
        availableCallbacks.stream()
            .filter(t -> required.contains(t.getToolDefinition().name()))
            .toList();
    if (callbacks.isEmpty()) return prompt;
    var messages = new ArrayList<>(withoutResumeWorkReminder(prompt.getInstructions()));
    messages.add(
        SystemMessage.builder()
            .text(
                "Continue the unfinished review using the offered ledger operations. The host selected"
                    + " the next phase from saved state: "
                    + required
                    + ". Do not switch tool profiles, rewrite the report or return another final answer"
                    + " while work remains. Assess delivered evidence honestly; reread the claimed unit"
                    + " if its source is no longer visible. Saved results remain valid."
                    + reviewContinuation.apply(context.runContext()))
            .metadata(java.util.Map.of("rei.reviewRecoveryGuidance", true))
            .build());
    if (options instanceof org.springframework.ai.openai.OpenAiChatOptions openAi
        && (openAi.getToolChoice() == null || "auto".equals(openAi.getToolChoice()))) {
      var builder = openAi.mutate();
      builder.toolCallbacks(callbacks);
      builder.toolChoice("required");
      return new Prompt(messages, builder.build());
    }
    return new Prompt(messages, options.mutate().toolCallbacks(callbacks).build());
  }

  private Flux<ChatResponse> finishOrContinueReview(
      Prompt prompt, AssistantMessage reply, RunExecutionContext context, long progressAtLimit) {
    if (assemblePrompt != null) {
      try {
        requireReviewed.accept(context.runContext());
      } catch (ExecutionStoppedException incomplete) {
        if (incomplete.reason() != ExecutionStoppedException.Reason.REVIEW_PARTIAL
            || !hasReviewProtocol(prompt)) throw incomplete;
        return continueIncompleteReview(prompt, reply, context, progressAtLimit);
      }
    }
    return Flux.empty();
  }

  /** A text-only or empty response cannot finish an outstanding resumed content assessment. */
  private Flux<ChatResponse> continuePendingContentWork(
      Prompt prompt, AssistantMessage reply, RunExecutionContext context, long progressAtLimit) {
    context.requireResumeBatchCommit();
    // The response already consumed an ordinary iteration. Enforce the same shared limits as
    // tool iterations; do not replenish budgets or treat continuation wording as progress.
    String notice = context.requestReplan();
    List<Message> messages = new ArrayList<>(withoutResumeWorkReminder(prompt.getInstructions()));
    if (reply != null) messages.add(reply);
    messages.add(
        SystemMessage.builder()
            .text(
                "No verified work followed the delivered content. A text-only promise to continue"
                    + " is not execution or completion. Use an available authorized tool now to"
                    + " record a consolidated partial assessment for the work unit from the visible"
                    + " evidence, with exact gaps. Do not announce another read while content"
                    + " acquisition is withheld. Do not fabricate findings, permission or"
                    + " completion. If blocked, record the specific blocker through the existing"
                    + " task controls. The existing no-progress and shared call limits still apply."
                    + (notice == null ? "" : " " + notice))
            .metadata(java.util.Map.of("rei.resumeWorkReminder", true))
            .build());
    return iteration(new Prompt(messages, prompt.getOptions()), context, false, progressAtLimit);
  }

  /** The reminder describes one decision, not a permanent restriction after verified work. */
  private List<Message> withoutResumeWorkReminder(List<Message> messages) {
    return messages.stream()
        .filter(m ->
            !(m instanceof SystemMessage
                && (Boolean.TRUE.equals(m.getMetadata().get("rei.resumeWorkReminder"))
                    || Boolean.TRUE.equals(m.getMetadata().get("rei.progressFeedback"))
                    || Boolean.TRUE.equals(m.getMetadata().get("rei.reviewRecoveryGuidance"))
                    || Boolean.TRUE.equals(m.getMetadata().get("rei.reviewGuidance")))))
        .toList();
  }

  /** Limit only the recovery choice, keeping the complete callbacks for the next iteration. */
  private Prompt resumeRecoveryPrompt(Prompt prompt, RunExecutionContext context) {
    var owner = context.runContext();
    if (!context.needsResumeWorkRecovery() || owner == null) return prompt;
    // The advisor prepends the current handoff; saved continuation messages follow it.
    boolean inventoryDelivered =
        prompt.getInstructions().stream()
            .filter(m ->
                m instanceof SystemMessage
                    && Boolean.TRUE.equals(m.getMetadata().get("rei.resumeContext"))
                    && owner.runId().equals(m.getMetadata().get("rei.resumeRunId")))
            .findFirst()
            .map(m -> Boolean.TRUE.equals(m.getMetadata().get("rei.knownFileInventory")))
            .orElse(false);
    // Delivered source content establishes the assessment boundary independently of inventory.
    if (!inventoryDelivered && !context.needsResumeContentWork()) return prompt;
    if (!(prompt.getOptions() instanceof ToolCallingChatOptions options)) return prompt;
    var available = options.getToolCallbacks();
    if (available == null) return prompt;
    var excluded =
        java.util.Set.of(
            "listFile", "findFile", "countFileLines", "checkpointShow", "checkpointInspect");
    var callbacks =
        available.stream()
            .filter(t -> !excluded.contains(t.getToolDefinition().name()))
            .filter(t -> !context.resumeToolHidden(t.getToolDefinition().name()))
            .toList();
    // The model must return a real function call at the outcome boundary. Merely asking
    // for one in prose permits a text-only "I will save it" response, which consumes the
    // last bounded commit attempt without executing anything.
    if (context.needsResumeContentWork()
        && !callbacks.isEmpty()
        && options instanceof org.springframework.ai.openai.OpenAiChatOptions openAi
        && (openAi.getToolChoice() == null || "auto".equals(openAi.getToolChoice())))
      return new Prompt(
          prompt.getInstructions(),
          openAi.mutate().toolCallbacks(callbacks).toolChoice("required").build());
    if (callbacks.size() == available.size()) return prompt;
    return new Prompt(prompt.getInstructions(), options.mutate().toolCallbacks(callbacks).build());
  }

  /** 実行の停滞への対処で用いる準備を返す。 */
  private Prompt prepare(Prompt prompt, RunExecutionContext context) {
    prompt = ReviewToolProfile.install(prompt);
    if (!(prompt.getOptions() instanceof ToolCallingChatOptions options))
      throw new IllegalArgumentException("Missing tool options for the controlled model");
    dev.mikoto2000.rei.core.chat.ToolLoopSupport.requireNoRawTools(options);
    var configuredContext = options.getToolContext();
    var toolContext = new HashMap<String, Object>();
    if (configuredContext != null) toolContext.putAll(configuredContext);
    toolContext.put(
        "rei.contextSequenceOffset",
        reserveContextOffset.applyAsLong(prompt, context.nextContextSegment()));
    List<ToolCallback> callbacks = new ArrayList<>();
    var configuredCallbacks = options.getToolCallbacks();
    var owner = context.runContext();
    boolean limitedTools = owner != null && owner.toolScope() != ToolScope.STANDARD;
    if (configuredCallbacks != null)
      for (ToolCallback callback : configuredCallbacks)
        if (!limitedTools || owner.toolScope().permits(callback.getToolDefinition().name()))
          callbacks.add(observe(callback, context));
    String fingerprint = null;
    if (configuredContext != null
        && configuredContext.containsKey(
            dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY)) {
      fingerprint = dev.mikoto2000.rei.modeloptions.ModelOptions.preparationFingerprint(prompt);
      toolContext.put(
          dev.mikoto2000.rei.modeloptions.ModelOptions.PREPARATION_CONTEXT_KEY, fingerprint);
    }
    boolean fullInput = context.restoresModelInput();
    boolean pendingInference = fullInput && context.hasPendingInferenceInput();
    var resumed = context.takeResumeMessages(fingerprint);
    boolean recentHistory =
        dev.mikoto2000.rei.core.contextbudget.ContextAssembler.usesRecentHistory(toolContext);
    var instructions = new ArrayList<Message>();
    if (resumed.isEmpty()) {
      if (pendingInference)
        throw new IllegalStateException("Approved inference input is unavailable");
      instructions.addAll(prompt.getInstructions());
    } else {
      if (!fullInput)
        prompt.getInstructions().stream()
            .filter(m -> m instanceof SystemMessage)
            .forEach(instructions::add);
      instructions.addAll(
          pendingInference
              ? dev.mikoto2000.rei.modeloptions.WorkContextInput.forApproval(prompt, owner, resumed)
              : resumed);
      if (fullInput && !pendingInference)
        for (var current : prompt.getInstructions())
          if (dev.mikoto2000.rei.modeloptions.ModelOptions.isContextData(current)
              && instructions.stream()
                  .noneMatch(existing ->
                      existing.getMessageType() == current.getMessageType()
                          && java.util.Objects.equals(existing.getText(), current.getText())
                          && existing.getMetadata().equals(current.getMetadata())))
            instructions.add(current);
    }
    dev.mikoto2000.rei.modeloptions.WorkContextInput.clearObservation(toolContext);
    if (!resumed.isEmpty() && !pendingInference && recentHistory)
      dev.mikoto2000.rei.core.contextbudget.ContextAssembler.refreshSavedProjection(
          instructions, prompt.getInstructions());
    if (!pendingInference
        || dev.mikoto2000.rei.core.contextbudget.ContextAssembler.hasRecentHistoryGuidance(resumed))
      dev.mikoto2000.rei.core.contextbudget.ContextAssembler.installRecentHistory(
          toolContext,
          callbacks,
          owner,
          toolRegistrationLimit.applyAsInt(prompt),
          callback -> observe(callback, context));
    Prompt prepared =
        new Prompt(
            pendingInference ? instructions : withoutResumeWorkReminder(instructions),
            options
                .mutate()
                .toolContext(null)
                .toolContext(toolContext)
                .toolCallbacks(dev.mikoto2000.rei.llm.StableToolDefinitions.callbacks(callbacks))
                .build());
    if (!limitedTools && discoveryStart != null && context.toolDiscovery() == null)
      context.setToolDiscovery(discoveryStart.apply(prepared, context));
    return prepared;
  }

  /** 状況を判断する根拠を得るため、停滞応答生成に使うモデルを観測する。 */
  private ToolCallback observe(ToolCallback delegateTool, RunExecutionContext context) {
    return dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration.preservePolicy(
        delegateTool,
        new ToolCallback() {
          /** 実行の停滞への対処で参照するツール定義を返す。 */
          public ToolDefinition getToolDefinition() {
            return delegateTool.getToolDefinition();
          }

          /** 実行の停滞への対処で参照するツール付随情報を返す。 */
          public ToolMetadata getToolMetadata() {
            return delegateTool.getToolMetadata();
          }

          /** 実行の停滞への対処の要求を実行し、呼び出し元へ結果を返す。 */
          public String call(String input) {
            return call(input, null);
          }

          /** 実行の停滞への対処の要求を実行し、呼び出し元へ結果を返す。 */
          public String call(String input, ToolContext toolContext) {
            var scope = dev.mikoto2000.rei.core.chat.AgentRunScope.open(context.runContext());
            try (scope) {
              context.checkActive();
              String name = getToolDefinition().name();
              // A model may have queued several reads in one response. Recheck at execution
              // time so the work-unit limit also applies between callbacks, before side effects.
              if (context.resumeAcquisitionBlocked(name, input)) {
                // Nothing ran: this host boundary is not a failed I/O attempt. Preserve the
                // result in normal tool history without consuming the unit's outcome attempt.
                return "{\"success\":false,\"error\":\"Resume work unit requires a consolidated"
                    + " outcome before more content acquisition\"}";
              }
              // These two domain callbacks authorize the complete persisted specification, not raw
              // tool JSON.
              // Preparation never starts a process; execution checks Policy/approval on the server
              // before claim.
              if (!(delegateTool
                          instanceof
                          dev.mikoto2000.rei.externalagent.ExternalAgentToolCallback domain
                      && domain.authorizesSpecification())
                  && !(delegateTool instanceof dev.mikoto2000.rei.slack.SlackAgentToolCallback slack
                      && slack.authorizesSpecification())
                  && !(delegateTool instanceof dev.mikoto2000.rei.dot.DotToolCallback dot
                      && dot.authorizesSpecification())) context.checkToolPermission(name, input);
              if (context.externalDelegationUsed()
                  && !(delegateTool
                          instanceof
                          dev.mikoto2000.rei.externalagent.ExternalAgentToolCallback domain
                      && domain.availableAfterDelegation()))
                return "External review is complete or already attempted. Evaluate the supplied"
                    + " result independently and answer; no further tool execution or"
                    + " automatic fixes are allowed in this review run.";
              var before = context.beforeTool(name, input);
              boolean decorated =
                  delegateTool instanceof dev.mikoto2000.rei.event.ToolEventCallbackDecorator;
              String actualId = context.claimToolId(name, input);
              var capturedToolContext = new HashMap<String, Object>();
              if (toolContext != null) capturedToolContext.putAll(toolContext.getContext());
              capturedToolContext.put(RunExecutionContext.KEY, context);
              capturedToolContext.put("toolCallId", actualId);
              var invocationContext = new ToolContext(capturedToolContext);
              String durableCall =
                  decorated ? null : context.beginDurableTool(actualId, name, input);
              String result;
              try {
                context.checkActive();
                if (context.toolDiscovery() != null)
                  context.toolDiscovery().beforeCall(name, input, actualId);
                result = delegateTool.call(input, invocationContext);
                if (context.toolDiscovery() != null)
                  context.toolDiscovery().afterCall(name, input, result, actualId);
              } catch (RuntimeException error) {
                if (!decorated) context.failDurableTool(durableCall, name, error);
                context.recordFailure(name, input, error);
                var rejected =
                    dev.mikoto2000.rei.toolcontract.ToolResultRejectedException.find(error);
                if (!Thread.currentThread().isInterrupted()
                    && !RunExecutionContext.isControlFailure(error)) {
                  if (rejected
                      instanceof dev.mikoto2000.rei.toolcontract.ToolReadRejectedException read)
                    return context.toolReadCorrection(actualId, name, read);
                  if (rejected != null)
                    return context.toolOperationCorrection(actualId, name, rejected);
                }
                throw RunExecutionContext.toolCallbackFailure(error);
              } catch (Error fatal) {
                try {
                  if (!decorated) context.failDurableTool(durableCall, name, fatal);
                  context.recordFailure(name, input, fatal);
                } catch (RuntimeException | Error observationFailure) {
                  if (observationFailure != fatal) fatal.addSuppressed(observationFailure);
                }
                throw fatal;
              }
              if (!decorated) context.completeDurableTool(durableCall, name, result);
              context.recordTool(name, input, result, before);
              return result;
            }
          }
        });
  }

  /** 実行の停滞への対処で用いる文脈を返す。 */
  private RunExecutionContext context(Prompt prompt) {
    if (!(prompt.getOptions() instanceof ToolCallingChatOptions options)) return null;
    var values = options.getToolContext();
    if (values != null
        && values.get(RunExecutionContext.KEY) instanceof RunExecutionContext context)
      return context;
    return null;
  }
}
