package dev.mikoto2000.rei.llm;

import dev.mikoto2000.rei.context.RunCancellationStatus;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventPublisher;
import dev.mikoto2000.rei.modeloptions.LlmModelName;
import java.util.Map;
import java.util.UUID;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;

/**
 * 用途に応じたモデル利用に必要なエージェントイベント応答生成に使うモデルを扱う。
 *
 * <p>Publishes lifecycle events for text LLM invocations except background activity detection.
 */
final class AgentEventChatModel implements ChatModel, dev.mikoto2000.rei.timing.TimingAwareModel {
  /** 用途に応じたモデル利用で用いる時間計測を返す。 */
  public dev.mikoto2000.rei.timing.TimingExecution timing() {
    return timing;
  }

  /** 機能。 */
  private final String feature;

  /** 委譲先。 */
  private final ChatModel delegate;

  /** 実行状況の通知を生成する窓口。 */
  private final AgentEventFactory eventFactory;

  /** 実行状況の通知先。 */
  private final AgentEventPublisher eventPublisher;

  /** 時間計測。 */
  private final dev.mikoto2000.rei.timing.TimingExecution timing;

  private final RunCancellationStatus runCancellation;
  private final ModelOutageGuard outageGuard;

  /** 用途に応じたモデル利用を利用するため、指定を補って共通の初期化へ引き渡す。 */
  AgentEventChatModel(
      String feature,
      ChatModel delegate,
      AgentEventFactory eventFactory,
      AgentEventPublisher eventPublisher) {
    this(feature, delegate, eventFactory, eventPublisher, null);
  }

  /** 指定された値や利用先を使って、AgentEventChatModelを初期化する。 */
  AgentEventChatModel(
      String feature,
      ChatModel delegate,
      AgentEventFactory eventFactory,
      AgentEventPublisher eventPublisher,
      dev.mikoto2000.rei.timing.TimingExecution timing) {
    this(feature, delegate, eventFactory, eventPublisher, timing, runId -> false);
  }

  AgentEventChatModel(
      String feature,
      ChatModel delegate,
      AgentEventFactory eventFactory,
      AgentEventPublisher eventPublisher,
      dev.mikoto2000.rei.timing.TimingExecution timing,
      RunCancellationStatus runCancellation) {
    this(
        feature,
        delegate,
        eventFactory,
        eventPublisher,
        timing,
        runCancellation,
        new ModelOutageGuard(java.time.Clock.systemUTC(), java.time.Duration.ZERO));
  }

  AgentEventChatModel(
      String feature,
      ChatModel delegate,
      AgentEventFactory eventFactory,
      AgentEventPublisher eventPublisher,
      dev.mikoto2000.rei.timing.TimingExecution timing,
      RunCancellationStatus runCancellation,
      ModelOutageGuard outageGuard) {
    this.outageGuard = outageGuard;
    this.timing = timing;
    this.feature = feature;
    this.delegate = delegate;
    this.eventFactory = eventFactory;
    this.eventPublisher = eventPublisher;
    this.runCancellation = runCancellation;
  }

  /** 用途に応じたモデル利用の要求を実行し、呼び出し元へ結果を返す。 */
  @Override
  public ChatResponse call(Prompt prompt) {
    // Activity polling must not produce Shell or Web API notifications.
    if (LlmFeature.ACTIVITY.equals(feature)) return delegate.call(prompt);
    var resolvedOwner = owner(prompt);
    var requestEventPublisher = publisher(resolvedOwner);
    String runId = resolvedOwner == null ? null : resolvedOwner.runId();
    String requestId = UUID.randomUUID().toString();
    String observedFeature = observedFeature(prompt, resolvedOwner);
    var measured = measurement(prompt, observedFeature, runId, requestId, null);
    long startedAtNanos = System.nanoTime();
    var metrics = new ResponseMetrics();
    ModelOutageGuard.Permit permit = null;
    try {
      if (cancelled(prompt, runId)) throw new java.util.concurrent.CancellationException();
      permit = outageGuard.acquire();
      requestEventPublisher.publish(
          eventFactory.llmRequestStarted(
              runId, requestId, observedFeature, requestedModel(prompt)));
      ChatResponse response = delegate.call(prompt);
      outageGuard.completed(permit);
      metrics.observe(response);
      requestEventPublisher.publish(
          eventFactory.llmResponseCompleted(
              runId,
              requestId,
              elapsedMillis(startedAtNanos),
              null,
              metrics.promptTokens,
              metrics.completionTokens,
              metrics.model));
      observeUsage(measured, response);
      if (measured != null)
        measured.finish(dev.mikoto2000.rei.timing.TimingRecorder.Status.SUCCESS);
      return response;
    } catch (RuntimeException | Error e) {
      if (permit != null) outageGuard.failed(permit, e);
      if (measured != null) measured.finish(dev.mikoto2000.rei.timing.TimingExecution.status(e));
      requestEventPublisher.publish(
          eventFactory.llmRequestFailed(
              runId, requestId, elapsedMillis(startedAtNanos), e, metrics.model));
      throw e;
    }
  }

  /** 用途に応じたモデル利用で用いる逐次データを返す。 */
  @Override
  public Flux<ChatResponse> stream(Prompt prompt) {
    if (LlmFeature.ACTIVITY.equals(feature)) return Flux.defer(() -> delegate.stream(prompt));
    // Retain the caller before subscribeOn or provider callbacks can lose its lexical scope.
    var invocationOwner = owner(prompt);
    return Flux.deferContextual(context -> {
      var resolvedOwner = invocationOwner == null ? owner(prompt) : invocationOwner;
      var requestEventPublisher = publisher(resolvedOwner);
      String runId = resolvedOwner == null ? null : resolvedOwner.runId();
      String requestId = UUID.randomUUID().toString();
      dev.mikoto2000.rei.timing.TimingAttempt trace =
          context.getOrDefault(dev.mikoto2000.rei.timing.TimingAttempt.KEY, null);
      String observedFeature = observedFeature(prompt, resolvedOwner);
      var measured = measurement(prompt, observedFeature, runId, requestId, trace);
      long startedAtNanos = System.nanoTime();
      var metrics = new ResponseMetrics();
      java.util.concurrent.atomic.AtomicBoolean firstTokenPublished =
          new java.util.concurrent.atomic.AtomicBoolean();
      Runnable checkActive =
          () -> {
            if (cancelled(prompt, runId)) throw new java.util.concurrent.CancellationException();
          };
      var admission =
          Boolean.TRUE.equals(context.getOrDefault("rei.modelAdmission.waitForRecovery", false))
              ? outageGuard.acquireAfterCooldown(checkActive)
              : reactor.core.publisher.Mono.fromCallable(() -> {
                checkActive.run();
                return outageGuard.acquire();
              });
      return Flux.usingWhen(
              admission.doOnDiscard(ModelOutageGuard.Permit.class, outageGuard::cancelled),
              acquired -> {
                checkActive.run();
                requestEventPublisher.publish(
                    eventFactory.llmRequestStarted(
                        runId, requestId, observedFeature, requestedModel(prompt)));
                return delegate.stream(prompt);
              },
              acquired ->
                  reactor.core.publisher.Mono.fromRunnable(() -> outageGuard.completed(acquired)),
              (acquired, error) ->
                  reactor.core.publisher.Mono.fromRunnable(
                      () -> outageGuard.failed(acquired, error)),
              acquired ->
                  reactor.core.publisher.Mono.fromRunnable(() -> outageGuard.cancelled(acquired)))
          .doOnNext(response -> {
            metrics.observe(response);
            observeChunk(runId, measured, response);
            // 複数の経路から同じ処理が求められても、状態の切り替えは一度だけ行う。
            if (firstTokenPublished.compareAndSet(false, true)) {
              metrics.firstResponseMillis = elapsedMillis(startedAtNanos);
              requestEventPublisher.publish(
                  eventFactory.llmResponseFirstToken(
                      runId, requestId, elapsedMillis(startedAtNanos)));
            }
          })
          .doOnComplete(() -> {
            if (measured != null)
              measured.finish(dev.mikoto2000.rei.timing.TimingRecorder.Status.SUCCESS);
            requestEventPublisher.publish(
                eventFactory.llmResponseCompleted(
                    runId,
                    requestId,
                    elapsedMillis(startedAtNanos),
                    metrics.firstResponseMillis,
                    metrics.promptTokens,
                    metrics.completionTokens,
                    metrics.model));
          })
          .doOnError(error -> {
            if (measured != null)
              measured.finish(dev.mikoto2000.rei.timing.TimingExecution.status(error));
            requestEventPublisher.publish(
                eventFactory.llmRequestFailed(
                    runId, requestId, elapsedMillis(startedAtNanos), error, metrics.model));
          })
          .doOnCancel(() -> {
            if (measured != null)
              measured.finish(
                  cancelled(prompt, runId)
                      ? dev.mikoto2000.rei.timing.TimingRecorder.Status.CANCELLED
                      : dev.mikoto2000.rei.timing.TimingRecorder.Status.DISCONNECTED);
          });
    });
  }

  /** 用途に応じたモデル利用で参照する選択可能な設定を返す。 */
  @Override
  public ChatOptions getOptions() {
    return delegate.getOptions();
  }

  /** Requested identity is diagnostic only; unavailable options never change inference. */
  private String requestedModel(Prompt prompt) {
    try {
      var options = prompt == null ? null : prompt.getOptions();
      var requested = options == null ? null : options.getModel();
      if (requested != null && !requested.isBlank()) return LlmModelName.normalize(requested);
    } catch (RuntimeException unavailable) {
      // An optional diagnostic getter must not fail a model request.
      return LlmModelName.UNKNOWN;
    }
    try {
      var options = delegate.getOptions();
      return LlmModelName.normalize(options == null ? null : options.getModel());
    } catch (RuntimeException unavailable) {
      return LlmModelName.UNKNOWN;
    }
  }

  /** Providers report cumulative usage snapshots; never sum repeated streaming snapshots. */
  private static final class ResponseMetrics {
    Long firstResponseMillis;
    Integer promptTokens, completionTokens;
    String model = LlmModelName.UNKNOWN;

    void observe(ChatResponse response) {
      if (response == null || response.getMetadata() == null) return;
      try {
        var reported = LlmModelName.normalize(response.getMetadata().getModel());
        if (!LlmModelName.UNKNOWN.equals(reported)) model = reported;
      } catch (RuntimeException unavailable) {
        // Preserve the latest provider identity when a later chunk omits usable metadata.
      }
      var usage = response.getMetadata().getUsage();
      if (usage == null || usage instanceof org.springframework.ai.chat.metadata.EmptyUsage) return;
      if (usage.getPromptTokens() != null)
        promptTokens = Math.max(promptTokens == null ? 0 : promptTokens, usage.getPromptTokens());
      if (usage.getCompletionTokens() != null)
        completionTokens =
            Math.max(completionTokens == null ? 0 : completionTokens, usage.getCompletionTokens());
    }
  }

  /** 用途に応じたモデル利用で用いる所有者を返す。 */
  private dev.mikoto2000.rei.core.chat.AgentRunContext owner(Prompt prompt) {
    var values = toolContext(prompt);
    if (values.get(dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY)
        instanceof dev.mikoto2000.rei.core.stagnation.RunExecutionContext run)
      return run.runContext();
    if (values.get(dev.mikoto2000.rei.core.chat.AgentRunContext.class.getName())
        instanceof dev.mikoto2000.rei.core.chat.AgentRunContext run) return run;
    return dev.mikoto2000.rei.core.chat.AgentRunScope.current();
  }

  /** 用途に応じたモデル利用で判断に用いるキャンセル済みの条件を確認する。 */
  private boolean cancelled(Prompt prompt, String runId) {
    return Thread.currentThread().isInterrupted()
        || (runId != null && runCancellation.isCancellationRequested(runId))
        || toolContext(prompt).get(dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY)
                instanceof dev.mikoto2000.rei.core.stagnation.RunExecutionContext run
            && run.isCancelled();
  }

  /** 用途に応じたモデル利用で用いる計測値を返す。 */
  private dev.mikoto2000.rei.timing.TimingExecution.SpanLease measurement(
      Prompt prompt,
      String observedFeature,
      String runId,
      String request,
      dev.mikoto2000.rei.timing.TimingAttempt trace) {
    if (timing == null || !timing.enabled() || runId == null) return null;
    if (trace != null) trace.setPhysicalSpan(request);
    var span =
        timing.startSpanWithId(
            runId,
            request,
            runId,
            trace == null ? request : trace.requestId(),
            trace == null ? request : Integer.toString(trace.number()),
            dev.mikoto2000.rei.timing.TimingRecorder.Category.LLM);
    span.prompt(observedFeature, prompt);
    return span;
  }

  /** 用途に応じたモデル利用で用いる観測機能を返す。 */
  private String observedFeature(
      Prompt prompt, dev.mikoto2000.rei.core.chat.AgentRunContext owner) {
    if (!LlmFeature.CHAT.equals(feature)) return feature;
    var purpose = toolContext(prompt).get("rei.modelCallPurpose");
    if ("context-summary".equals(purpose) || LlmFeature.AGENT_SKILLS.equals(purpose))
      return (String) purpose;
    return owner != null && owner.isAutonomousDraft() ? LlmFeature.AUTONOMOUS_BLUESKY : feature;
  }

  /** 状況を判断する根拠を得るため、文書の分割単位を観測する。 */
  private void observeChunk(
      String runId,
      dev.mikoto2000.rei.timing.TimingExecution.SpanLease measured,
      ChatResponse response) {
    if (measured == null) return;
    timing.safely(() -> {
      measured.mark(dev.mikoto2000.rei.timing.TimingRecorder.Metric.FIRST_FRAMEWORK_CHUNK);
      timing.markRun(runId, dev.mikoto2000.rei.timing.TimingRecorder.Metric.FIRST_FRAMEWORK_CHUNK);
      var generation = response == null ? null : response.getResult();
      var output = generation == null ? null : generation.getOutput();
      var content = output == null ? null : output.getText();
      if (content != null && !content.isEmpty()) {
        measured.mark(dev.mikoto2000.rei.timing.TimingRecorder.Metric.FIRST_GENERATION_TEXT);
        timing.markRun(
            runId, dev.mikoto2000.rei.timing.TimingRecorder.Metric.FIRST_GENERATION_TEXT);
      }
      observeUsage(measured, response);
    });
  }

  /** 状況を判断する根拠を得るため、使用状況を観測する。 */
  private void observeUsage(
      dev.mikoto2000.rei.timing.TimingExecution.SpanLease measured, ChatResponse response) {
    if (measured == null) return;
    timing.safely(() -> {
      if (response != null
          && response.getMetadata() != null
          && response.getMetadata().getUsage() != null
          && !(response.getMetadata().getUsage()
              instanceof org.springframework.ai.chat.metadata.EmptyUsage)) {
        var usage = response.getMetadata().getUsage();
        measured.usage(
            usage.getPromptTokens() == null ? null : usage.getPromptTokens().longValue(),
            usage.getCompletionTokens() == null ? null : usage.getCompletionTokens().longValue(),
            null,
            null);
        measured.cacheUsage(
            usage.getNativeUsage() instanceof com.openai.models.completions.CompletionUsage
                ? "openai-compatible"
                : "UNKNOWN",
            response.getMetadata().getModel(),
            usage.getCacheReadInputTokens());
      }
    });
  }

  /** 用途に応じたモデル利用で用いる通知先を返す。 */
  private AgentEventPublisher publisher(dev.mikoto2000.rei.core.chat.AgentRunContext owner) {
    return event -> eventPublisher.publish(event.withOwnership(owner));
  }

  /** 用途に応じたモデル利用で用いる経過時間ミリ秒数を返す。 */
  private long elapsedMillis(long startedAtNanos) {
    return (System.nanoTime() - startedAtNanos) / 1_000_000L;
  }

  private static Map<String, Object> toolContext(Prompt prompt) {
    if (!(prompt.getOptions() instanceof ToolCallingChatOptions options)) return Map.of();
    var context = options.getToolContext();
    return context == null ? Map.of() : context;
  }
}
