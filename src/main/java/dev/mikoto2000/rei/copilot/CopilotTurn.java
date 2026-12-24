package dev.mikoto2000.rei.copilot;

import com.microsoft.copilot.CopilotSession;
import com.microsoft.copilot.SystemMessageMode;
import com.microsoft.copilot.generated.AssistantMessageEvent;
import com.microsoft.copilot.generated.AssistantTurnEndEvent;
import com.microsoft.copilot.generated.AssistantTurnStartEvent;
import com.microsoft.copilot.generated.AssistantUsageEvent;
import com.microsoft.copilot.generated.SessionEvent;
import com.microsoft.copilot.generated.SessionIdleEvent;
import com.microsoft.copilot.generated.SessionMode;
import com.microsoft.copilot.generated.UserMessageEvent;
import com.microsoft.copilot.rpc.CreateSessionFilesystemOptions;
import com.microsoft.copilot.rpc.CreateSessionInstructionOptions;
import com.microsoft.copilot.rpc.CreateSessionOptions;
import com.microsoft.copilot.rpc.InfiniteSessionConfig;
import com.microsoft.copilot.rpc.MemoryConfiguration;
import com.microsoft.copilot.rpc.MessageOptions;
import com.microsoft.copilot.rpc.PermissionRequestResult;
import com.microsoft.copilot.rpc.SessionAgentOptions;
import com.microsoft.copilot.rpc.SessionEventOptions;
import com.microsoft.copilot.rpc.SessionExecutionOptions;
import com.microsoft.copilot.rpc.SessionExtensionOptions;
import com.microsoft.copilot.rpc.SessionGitHubOptions;
import com.microsoft.copilot.rpc.SessionGitOptions;
import com.microsoft.copilot.rpc.SessionMcpOptions;
import com.microsoft.copilot.rpc.SessionPermissionOptions;
import com.microsoft.copilot.rpc.SessionPluginOptions;
import com.microsoft.copilot.rpc.SessionSkillOptions;
import com.microsoft.copilot.rpc.SessionStateOptions;
import com.microsoft.copilot.rpc.SessionToolOptions;
import com.microsoft.copilot.rpc.SystemMessageConfig;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * One authenticated session receives exactly one host submission. All externally effective stages
 * are fenced.
 */
public final class CopilotTurn {
  private CopilotTurn() {}

  public interface Journal {
    default CopilotHistory continuation() {
      return null;
    }

    default CopilotHistory capture() {
      return null;
    }

    default CopilotSource.Host source() {
      return null;
    }

    void issue(String stage, Runnable send);

    void receipt(String message);

    void observe(String turn, String finalMessage, Long tokens);

    void usage(List<Usage> observed, Long subtotal);

    void evidence(String kind, Map<String, ?> fields);

    void afterClose(String kind, String event);

    void terminal(UUID idleEvent);

    void abortRequested();

    void abortAccepted();
  }

  /** Per-call counters and optional SDK billing observations. Quota counters are cumulative. */
  public record Usage(
      String request,
      String eventId,
      String providerCall,
      String reportedModel,
      String responseModel,
      String accountingId,
      Long sequence,
      Long input,
      Long output,
      Long attemptIndex,
      Long retryIndex,
      Double modelMultiplier,
      Double nanoAiu,
      String creditStatus,
      Map<String, Long> quotaUsedRequests) {
    public Usage {
      quotaUsedRequests = Map.copyOf(quotaUsedRequests);
    }

    private Usage merge(Usage observed) {
      boolean stale =
          sequence != null && (observed.sequence == null || observed.sequence < sequence);
      Usage latest = stale ? this : observed;
      Usage earlier = stale ? observed : this;
      return new Usage(
          request,
          latest.eventId,
          present(latest.providerCall, earlier.providerCall),
          latest.reportedModel,
          present(latest.responseModel, earlier.responseModel),
          present(latest.accountingId, earlier.accountingId),
          latest.sequence,
          present(latest.input, earlier.input),
          present(latest.output, earlier.output),
          present(latest.attemptIndex, earlier.attemptIndex),
          present(latest.retryIndex, earlier.retryIndex),
          present(latest.modelMultiplier, earlier.modelMultiplier),
          present(latest.nanoAiu, earlier.nanoAiu),
          present(latest.creditStatus, earlier.creditStatus),
          observed.quotaUsedRequests);
    }

    private static <T> T present(T value, T fallback) {
      return value == null ? fallback : value;
    }
  }

  public record Result(
      String text,
      String session,
      String clientTurn,
      String message,
      String turn,
      String finalMessage,
      Long tokens) {
    @Override
    public String toString() {
      return "CopilotTurn.Result[session=" + session + ", tokens=" + tokens + "]";
    }
  }

  public static Result execute(
      CopilotDelegation provider,
      CopilotDelegation.Binding binding,
      String sessionId,
      String clientTurn,
      String instructions,
      String prompt,
      int outputLimit,
      Supplier<Duration> remaining,
      BooleanSupplier stopped,
      Consumer<Runnable> handoff,
      Journal journal) {
    var events = new Events(sessionId, clientTurn, binding.model(), prompt, outputLimit, journal);
    if (events.source != null && !provider.isolated()) throw CopilotRuntime.unavailable();
    var history = journal.continuation();
    if (history != null
        && (!provider.isolated()
            || events.source != null
            || !UUID.fromString(sessionId).toString().equals(sessionId)))
      throw CopilotRuntime.unavailable();
    String receipt;
    try (var runtime = provider.open(binding, remaining.get(), stopped)) {
      var started = new AtomicReference<CompletableFuture<Void>>();
      handoff.accept(() -> journal.issue("launch", () -> started.set(runtime.client().start())));
      runtime.await(started.get());
      provider.verifyStarted(runtime, binding);
      var config = options(runtime, sessionId, binding.model(), instructions, events);
      var creating = new AtomicReference<CompletableFuture<CopilotSession>>();
      journal.issue(
          "create",
          () ->
              creating.set(
                  history == null
                      ? runtime.client().createSession(config)
                      : runtime
                          .client()
                          .resumeSession(sessionId, CopilotHistory.controls(config))));
      var session = runtime.await(creating.get());
      if (!sessionId.equals(session.getSessionId())) throw CopilotRuntime.unavailable();
      if (history != null) history.verify(runtime.await(session.getMessages()));
      journal.issue("created", () -> {});
      boolean completed = false;
      try {
        var sending = new AtomicReference<CompletableFuture<String>>();
        journal.issue(
            "send",
            () -> {
              if (events.rejected) throw CopilotRuntime.unavailable();
              events.submitted = true;
              sending.set(
                  session.send(new MessageOptions().setPrompt(prompt).setClientTurnId(clientTurn)));
            });
        receipt = runtime.observation(sending.get().thenApplyAsync(events::receipt));
        if (events.source != null) {
          runtime.await(CompletableFuture.anyOf(events.source.pending, events.ready));
          events.requireRequest(receipt);
          events.source.respond(
              provider,
              runtime,
              session,
              () -> {
                if (events.rejected
                    || events.ready.isDone()
                    || stopped.getAsBoolean()
                    || !remaining.get().isPositive()) throw CopilotRuntime.unavailable();
              });
        }
        runtime.await(events.ready);
        completed = true;
      } finally {
        try {
          if (!completed) {
            events.reject("host-wait");
            abort(session, journal);
          }
        } finally {
          // No additional RPC. Like the App Server observer, allow one bounded passive tail.
          try {
            TimeUnit.MILLISECONDS.sleep(500);
            if (runtime.client().getState() != com.microsoft.copilot.ConnectionState.CONNECTED)
              events.reject("runtime-disconnected");
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            events.reject("interrupted");
          } finally {
            events.seal();
            if (completed && events.source != null && !events.rejected) events.verifySource();
          }
        }
      }
    } finally {
      events.seal();
    }
    if (stopped.getAsBoolean() || remaining.get().compareTo(Duration.ZERO) <= 0)
      throw CopilotRuntime.unavailable();
    return events.result(receipt);
  }

  private static void abort(CopilotSession session, Journal journal) {
    journal.abortRequested();
    try {
      session.abort().get(250, TimeUnit.MILLISECONDS);
      journal.abortAccepted();
    } catch (java.util.concurrent.TimeoutException
        | java.util.concurrent.ExecutionException
        | java.util.concurrent.CancellationException unconfirmed) {
      // Keep the intent without inferring that the provider stopped.
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static boolean id(String s) {
    return s != null && s.matches("[A-Za-z0-9_.-]{1,128}");
  }

  static CreateSessionOptions options(
      CopilotRuntime runtime, String session, String model, String instructions, Events events) {
    var directory = runtime.home().toString();
    return new CreateSessionOptions()
        .setSessionId(session)
        .setModel(model)
        .setWorkingDirectory(directory)
        .setEnableConfigDiscovery(false)
        .setConfigDirectory(directory)
        .setSystemMessage(
            new SystemMessageConfig().setMode(SystemMessageMode.REPLACE).setContent(instructions))
        .setPermissions(
            new SessionPermissionOptions()
                .setOnRequest((request, context) -> {
                  events.reject("permission");
                  return CompletableFuture.completedFuture(
                      PermissionRequestResult.reject("Not authorized"));
                }))
        .setEvents(new SessionEventOptions().setStreaming(false).setOnEvent(events::accept))
        .setTools(
            new SessionToolOptions()
                .setAvailableTools(events.source == null ? List.of() : List.of("rei_read_source"))
                .setDefinitions(
                    events.source == null ? List.of() : List.of(CopilotSource.definition()))
                .setManageScheduleEnabled(false))
        .setExecution(
            new SessionExecutionOptions().setMaxToolTurns(events.source == null ? 0L : 1L))
        .setSkills(
            new SessionSkillOptions()
                .setEnabled(false)
                .setIncludedBuiltinSkills(List.of())
                .setDirectories(List.of()))
        .setAgents(
            new SessionAgentOptions()
                .setIncludedBuiltInAgents(List.of())
                .setDefinitions(List.of())
                .setDirectories(List.of()))
        .setMcp(new SessionMcpOptions().setServers(Map.of()).setEnableApps(false))
        .setPlugins(new SessionPluginOptions().setDirectories(List.of()))
        .setExtensions(new SessionExtensionOptions().setEnabled(false))
        .setGit(new SessionGitOptions().setEnableHostGitOperations(false))
        .setGitHub(
            new SessionGitHubOptions()
                .setFetchManagedSettings(false)
                .setInteractiveUser(false)
                .setTelemetryEnabled(false))
        .setInstructions(
            new CreateSessionInstructionOptions()
                .setSkipCustomInstructions(true)
                .setDirectories(List.of())
                .setOnDemandDiscovery(false))
        .setFilesystem(
            new CreateSessionFilesystemOptions()
                .setAdditionalDirectories(List.of())
                .setTrackFileChanges(false))
        .setState(
            new SessionStateOptions()
                .setMemory(new MemoryConfiguration().setEnabled(false))
                .setEnableCrossSessionStore(false)
                .setSkipEmbeddingRetrieval(true)
                .setInfiniteSessions(new InfiniteSessionConfig().setEnabled(false)));
  }

  static final class Events {
    private final CopilotSource source;
    private final String session;
    private final String clientTurn;
    private final String model;
    private final int limit;
    private final Journal journal;
    private final HashSet<UUID> seen = new HashSet<>();
    private final Map<String, Usage> requests = new java.util.LinkedHashMap<>();
    private final String prompt;
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private String message, userTurn, interaction, turn, finalMessage, text;
    private final Map<String, String> accountingIds = new java.util.HashMap<>();
    private volatile boolean rejected;
    private volatile boolean submitted;
    private boolean violationRecorded;
    private long checkpointWatermark = -1;
    private Double checkpointCost;
    private Double checkpointRequests;
    private boolean ambiguousTurn;
    private boolean sealed;
    private boolean reportedAfterClose;
    private boolean ended;
    private String modelTurn;
    private String messageCall;
    private boolean modelFinished;
    private boolean modelResult;

    Events(
        String session,
        String clientTurn,
        String model,
        String prompt,
        int limit,
        Journal journal) {
      this.prompt = prompt;
      this.session = session;
      this.clientTurn = clientTurn;
      this.model = model;
      this.limit = limit;
      this.journal = journal;
      var host = journal.source();
      this.source = host == null ? null : new CopilotSource(host);
    }

    synchronized void reject(String reason) {
      if (sealed) {
        afterClose(reason, "callback");
        return;
      }
      rejected = true;
      ready.completeExceptionally(CopilotRuntime.unavailable());
      if ("host-wait".equals(reason) || "interrupted".equals(reason)) {
        journal.evidence("host", Map.of("reason", reason));
      } else if (!violationRecorded) {
        violationRecorded = true;
        journal.evidence("anomaly", Map.of("reason", reason));
      }
    }

    synchronized String receipt(String value) {
      if (!id(value)) throw CopilotRuntime.unavailable();
      if (sealed) afterClose("send.receipt", value);
      journal.receipt(value);
      return value;
    }

    synchronized void requireRequest(String receipt) {
      if (rejected || !receipt.equals(message) || source == null || !source.pending.isDone())
        throw CopilotRuntime.unavailable();
    }

    synchronized void verifySource() {
      if (source == null) throw CopilotRuntime.unavailable();
      if (!rejected) source.verify(messageCall, requests, journal);
    }

    synchronized void seal() {
      sealed = true;
    }

    private void afterClose(String kind, String event) {
      if (!reportedAfterClose) {
        rejected = true;
        journal.afterClose(kind, event);
        reportedAfterClose = true;
      }
    }

    synchronized Result result(String receipt) {
      if (rejected
          || !ended
          || !receipt.equals(message)
          || finalMessage == null
          || journal.continuation() != null && requests.isEmpty())
        throw CopilotRuntime.unavailable();
      // Per-call samples cannot establish a final provider bill.
      return new Result(text, session, clientTurn, message, turn, finalMessage, null);
    }

    synchronized void accept(SessionEvent event) {
      if (sealed) {
        String type = event.getType();
        if (seen.contains(event.getId())
            || !(type.startsWith("assistant.")
                || type.startsWith("model.call_")
                || type.equals("user.message")
                || type.equals("session.idle")
                || type.equals("session.usage_checkpoint")
                || type.equals("session.shutdown")
                || violatesContract(type))) return;
        afterClose(event.getType(), String.valueOf(event.getId()));
        // forceStop may overlap a callback already acquired by the SDK. Only evidence survives.
        if (!(event instanceof AssistantUsageEvent
            || event instanceof SessionIdleEvent
            || event instanceof com.microsoft.copilot.generated.SessionShutdownEvent
            || event instanceof com.microsoft.copilot.generated.SessionUsageCheckpointEvent))
          return;
      }
      try {
        if (event.getId() == null
            || seen.size() >= 2048
            || event.getAgentId() != null && !event.getAgentId().isEmpty())
          throw CopilotRuntime.unavailable();
        if (journal.continuation() != null) journal.continuation().fresh(event);
        if (!seen.add(event.getId())) return;
        if (journal.capture() != null) journal.capture().observe(event);
        switch (event) {
          case UserMessageEvent item -> {
            if (!submitted || ambiguousTurn) throw CopilotRuntime.unavailable();
            ambiguousTurn = true;
            var d = item.getData();
            if (message != null
                || !clientTurn.equals(d.clientTurnId())
                || !id(d.messageId())
                || d.turnId() != null && !id(d.turnId())
                || d.interactionId() != null && !id(d.interactionId())
                || Boolean.TRUE.equals(d.agentAuthored())
                || Boolean.TRUE.equals(d.isAutopilotContinuation())
                || d.parentAgentTaskId() != null
                || !prompt.equals(d.content())
                || d.transformedContent() != null && !prompt.equals(d.transformedContent())
                || d.attachments() != null && !d.attachments().isEmpty()
                || d.hostInstructionsBefore() != null && !d.hostInstructionsBefore().isEmpty()
                || d.hostInstructionsAfter() != null && !d.hostInstructionsAfter().isEmpty())
              throw CopilotRuntime.unavailable();
            ambiguousTurn = false;
            message = d.messageId();
            userTurn = d.turnId();
            interaction = d.interactionId();
          }
          case AssistantTurnStartEvent item -> {
            if (ambiguousTurn) throw CopilotRuntime.unavailable();
            ambiguousTurn = true;
            var d = item.getData();
            if (message == null
                || turn != null
                || !id(d.turnId())
                || !model.equals(d.model())
                || modelTurn != null && !modelTurn.equals(d.turnId())
                || userTurn != null && !userTurn.equals(d.turnId())
                || d.parentToolCallId() != null
                || d.agentMode() == SessionMode.AUTOPILOT
                || interaction != null
                    && d.interactionId() != null
                    && !interaction.equals(d.interactionId())) throw CopilotRuntime.unavailable();
            ambiguousTurn = false;
            turn = d.turnId();
            if (d.interactionId() != null) interaction = d.interactionId();
            journal.observe(turn, null, null);
          }
          case com.microsoft.copilot.generated.ExternalToolRequestedEvent tool -> {
            if (source == null || ended || rejected || ambiguousTurn || finalMessage != null)
              throw CopilotRuntime.unavailable();
            source.request(tool, session, turn);
          }
          case com.microsoft.copilot.generated.ExternalToolCompletedEvent done -> {
            if (source == null || ended || rejected) throw CopilotRuntime.unavailable();
            source.dismiss(done.getData().requestId());
          }
          case AssistantMessageEvent item -> {
            if (source != null && !source.sent()) throw CopilotRuntime.unavailable();
            var d = item.getData();
            if (turn != null && !turn.equals(d.turnId())) ambiguousTurn = true;
            if (ended
                || turn == null
                || !turn.equals(d.turnId())
                || interaction != null
                    && d.interactionId() != null
                    && !interaction.equals(d.interactionId())
                || finalMessage != null
                || !id(d.messageId())
                || d.content() == null
                || d.model() != null && !model.equals(d.model())
                || d.toolRequests() != null && !d.toolRequests().isEmpty()
                || d.fusion() != null
                || d.apiCallId() != null
                    && (!id(d.apiCallId())
                        || source == null
                            && requests.values().stream()
                                .anyMatch(call -> changed(d.apiCallId(), call.request())))
                || d.serverTools() != null
                || d.content().getBytes(StandardCharsets.UTF_8).length > limit)
              throw CopilotRuntime.unavailable();
            messageCall = d.apiCallId();
            finalMessage = d.messageId();
            text = d.content();
            journal.observe(turn, finalMessage, null);
          }
          case com.microsoft.copilot.generated.ModelCallStartEvent item -> {
            var d = item.getData();
            if (!submitted
                || ended
                || modelTurn != null
                || modelResult
                || modelFinished
                || !id(d.turnId())
                || !model.equals(d.model())
                || d.fusion() != null
                || d.parentToolCallId() != null
                || d.previousResponseId() != null
                || changed(turn, d.turnId())
                || changed(userTurn, d.turnId())) throw CopilotRuntime.unavailable();
            modelTurn = d.turnId();
            journal.evidence(
                "modelStart", Map.of("event", event.getId().toString(), "turn", modelTurn));
          }
          case com.microsoft.copilot.generated.ModelCallFinishedEvent item -> {
            var d = item.getData();
            if (modelFinished
                || !id(d.turnId())
                || changed(turn, d.turnId())
                || changed(modelTurn, d.turnId())
                || d.outcome() != com.microsoft.copilot.generated.ModelCallFinishedOutcome.SUCCESS
                || Boolean.TRUE.equals(d.containsBuiltInFileEditRequest()))
              throw CopilotRuntime.unavailable();
            modelFinished = true;
          }
          case com.microsoft.copilot.generated.ModelCallFinalResultEvent item -> {
            var d = item.getData();
            if (modelResult
                || !model.equals(d.model())
                || Boolean.TRUE.equals(d.isByok())
                || d.result() != com.microsoft.copilot.generated.ModelCallFinalResult.SUCCESS)
              throw CopilotRuntime.unavailable();
            modelResult = true;
          }
          case AssistantUsageEvent item -> usage(item);
          case AssistantTurnEndEvent item -> {
            if (ended
                || turn == null
                || !turn.equals(item.getData().turnId())
                || item.getData().parentToolCallId() != null
                || item.getData().model() != null && !model.equals(item.getData().model()))
              throw CopilotRuntime.unavailable();
            ended = true;
            journal.evidence("turnEnd", Map.of("event", event.getId().toString(), "turn", turn));
          }
          case SessionIdleEvent item -> {
            var data = item.getData();
            if (turn == null || ambiguousTurn || data == null) throw CopilotRuntime.unavailable();
            journal.terminal(event.getId());
            if (Boolean.TRUE.equals(data.aborted()))
              journal.evidence("abortedIdle", Map.of("event", event.getId().toString()));
            if (!ended
                || finalMessage == null
                || Boolean.TRUE.equals(data.aborted())
                || data.mode() == SessionMode.AUTOPILOT) throw CopilotRuntime.unavailable();
            ready.complete(null);
          }
          case com.microsoft.copilot.generated.SessionShutdownEvent item -> {
            var d = item.getData();
            aggregate(
                "shutdown",
                event.getId(),
                d.usageAccountingWatermarks(),
                d.totalNanoAiu(),
                d.totalPremiumRequests());
            reject("session.shutdown");
          }
          case com.microsoft.copilot.generated.SessionUsageCheckpointEvent item -> {
            var d = item.getData();
            aggregate(
                "checkpoint",
                event.getId(),
                d.usageAccountingWatermarks(),
                d.totalNanoAiu(),
                d.totalPremiumRequests());
            var snapshot = d.accountingSnapshot();
            if (snapshot != null
                && (changed(model, snapshot.currentModel())
                    || snapshot.totalUserRequests() != null && snapshot.totalUserRequests() > 1
                    || snapshot.modelMetrics() != null
                        && snapshot.modelMetrics().entrySet().stream()
                            .anyMatch(e -> !model.equals(e.getKey()) || extraCalls(e.getValue()))
                    || unexpectedProviders(snapshot.providerModelMetrics())
                    || snapshot.agentMetrics() != null
                        && snapshot.agentMetrics().entrySet().stream()
                            .anyMatch(e ->
                                !"main".equals(e.getKey())
                                    || e.getValue().invocationCount() != null
                                        && e.getValue().invocationCount() > 1)))
              reject("checkpoint-contract");
            if (d.toolUsageRequestIds() != null && !d.toolUsageRequestIds().isEmpty()
                || d.agentInvocationCounts() != null
                    && d.agentInvocationCounts().entrySet().stream()
                        .anyMatch(e -> !"main".equals(e.getKey()) || e.getValue() > 1)
                || unexpectedProviders(d.providerModelMetrics())) reject("checkpoint-contract");
          }
          default -> {
            var type = event.getType();
            if (violatesContract(type)) reject(type);
          }
        }
      } catch (RuntimeException invalid) {
        reject(event.getType());
      }
    }

    private static boolean violatesContract(String type) {
      return type.startsWith("session.fusion_")
          || type.startsWith("assistant.fusion_")
          || type.startsWith("assistant.server_tool")
          || type.startsWith("assistant.tool_call")
          || type.equals("model.call_failure")
          || type.startsWith("tool.")
          || type.startsWith("subagent.")
          || type.startsWith("permission.")
          || type.equals("session.error")
          || type.startsWith("external_tool.")
          || type.startsWith("sampling.")
          || type.startsWith("session.model_")
          || type.equals("session.resume")
          || type.equals("abort");
    }

    private boolean unexpectedProviders(
        List<com.microsoft.copilot.generated.UsageMetricsProviderModelMetric> providers) {
      return providers != null
          && (providers.size() > 1
              || providers.stream()
                  .anyMatch(p -> !model.equals(p.modelId()) || extraCalls(p.metrics())));
    }

    private static boolean extraCalls(
        com.microsoft.copilot.generated.UsageMetricsModelMetric metrics) {
      return metrics != null
          && metrics.requests() != null
          && metrics.requests().count() != null
          && metrics.requests().count() > 1;
    }

    private static boolean changed(Object old, Object observed) {
      return old != null && observed != null && !old.equals(observed);
    }

    private String generation;

    private void usage(AssistantUsageEvent event) {
      var d = event.getData();
      var accounting = d.accounting();
      if (ambiguousTurn
          || turn == null
          || !id(d.model())
          || accounting != null
              && (!session.equals(accounting.sourceSessionId())
                  || !id(accounting.usageId())
                  || accounting.sequence() == null
                  || accounting.sequence() < 0)
          || d.inputTokens() != null && d.inputTokens() < 0
          || d.outputTokens() != null && d.outputTokens() < 0) throw CopilotRuntime.unavailable();
      if (journal.continuation() != null) {
        if (changed(generation, d.resumeGeneration())) throw CopilotRuntime.unavailable();
        generation = d.resumeGeneration();
        journal.evidence("resume", Map.of("generation", generation, "afterResume", true));
      }
      var quota = new java.util.TreeMap<String, Long>();
      if (d.quotaSnapshots() != null) {
        if (d.quotaSnapshots().size() > 16) throw CopilotRuntime.unavailable();
        d.quotaSnapshots()
            .forEach((key, entry) -> {
              if (id(key)
                  && key.length() <= 64
                  && entry != null
                  && entry.usedRequests() != null
                  && entry.usedRequests() >= 0) quota.put(key, entry.usedRequests());
            });
      }
      boolean identified = id(d.apiCallId());
      String key =
          identified
              ? "api:" + d.apiCallId()
              : accounting != null ? "usage:" + accounting.usageId() : "event:" + event.getId();
      if (requests.size() >= 8 && !requests.containsKey(key)) throw CopilotRuntime.unavailable();
      if (accounting != null) {
        String previousKey = accountingIds.putIfAbsent(accounting.usageId(), key);
        if (previousKey != null && !previousKey.equals(key)) throw CopilotRuntime.unavailable();
      }
      var previous = requests.get(key);
      if (previous != null)
        previous.quotaUsedRequests().forEach((name, value) -> quota.merge(name, value, Math::max));
      if (quota.size() > 16) throw CopilotRuntime.unavailable();
      String providerCall = id(d.providerCallId()) ? d.providerCallId() : null;
      if (providerCall != null
          && requests.entrySet().stream()
              .anyMatch(entry ->
                  !entry.getKey().equals(key)
                      && providerCall.equals(entry.getValue().providerCall()))) {
        journal.evidence(
            "callConflict",
            Map.of("event", event.getId().toString(), "providerCall", providerCall));
        throw CopilotRuntime.unavailable();
      }
      var usage =
          new Usage(
              identified ? d.apiCallId() : null,
              event.getId().toString(),
              providerCall != null || previous == null ? providerCall : previous.providerCall(),
              d.model(),
              id(d.responseModel()) ? d.responseModel() : null,
              accounting == null ? null : accounting.usageId(),
              accounting == null ? null : accounting.sequence(),
              d.inputTokens() != null || previous == null ? d.inputTokens() : previous.input(),
              d.outputTokens() != null || previous == null ? d.outputTokens() : previous.output(),
              d.attemptIndex(),
              d.retryIndex(),
              d.cost(),
              d.copilotUsage() == null ? null : d.copilotUsage().totalNanoAiu(),
              d.aiCreditsStatus() == null ? null : d.aiCreditsStatus().name(),
              quota);
      if (previous != null
          && (changed(previous.input(), d.inputTokens())
              || changed(previous.output(), d.outputTokens())
              || changed(previous.providerCall(), providerCall))) {
        journal.evidence("callConflict", Map.of("event", event.getId().toString(), "request", key));
        throw CopilotRuntime.unavailable();
      }
      requests.put(key, previous == null ? usage : previous.merge(usage));
      Long subtotal = null;
      for (var call : requests.values()) {
        if (call.request() == null || call.input() == null && call.output() == null) continue;
        long amount =
            Math.addExact(
                call.input() == null ? 0L : call.input(),
                call.output() == null ? 0L : call.output());
        subtotal = Math.addExact(subtotal == null ? 0L : subtotal, amount);
      }
      journal.usage(List.copyOf(requests.values()), subtotal);
      if (source != null) source.account(d);
      if (!model.equals(d.model())
          || Boolean.TRUE.equals(d.isAuto())
          || Boolean.TRUE.equals(d.isByok())
          || d.fusion() != null
          || source == null && changed(messageCall, d.apiCallId())
          || d.responseModel() != null && !model.equals(d.responseModel())
          || d.numToolCalls() != null
              && d.numToolCalls() != 0
              && (source == null || d.numToolCalls() != 1)
          || d.availableToolCount() != null
              && d.availableToolCount() != 0
              && (source == null || d.availableToolCount() != 1)
          || requests.size() > (source != null && source.sent() ? 2 : 1)
          || d.attemptIndex() != null && d.attemptIndex() != 0
          || d.retryIndex() != null && d.retryIndex() != 0
          || Boolean.TRUE.equals(d.websocketFallbackReconnectAttempted())
          || Boolean.TRUE.equals(d.websocketFallbackStartedThisCall())
          || source == null
              && (d.toolCounts() != null && !d.toolCounts().isEmpty()
                  || "tool_calls".equals(d.finishReason()))
          || journal.continuation() == null && Boolean.TRUE.equals(d.afterResume()))
        throw CopilotRuntime.unavailable();
    }

    private void aggregate(
        String kind,
        UUID event,
        Map<String, Long> watermarks,
        Double nanoAiu,
        Double premiumRequests) {
      if (turn == null
          || ambiguousTurn
          || watermarks != null && !watermarks.keySet().stream().allMatch(session::equals))
        throw CopilotRuntime.unavailable();
      if ("checkpoint".equals(kind)) {
        Long sequence = watermarks == null ? null : watermarks.get(session);
        if (sequence == null && checkpointWatermark >= 0
            || sequence != null && sequence <= checkpointWatermark) return;
        if (sequence != null) checkpointWatermark = sequence;
        if (nanoAiu != null && (checkpointCost == null || nanoAiu > checkpointCost))
          checkpointCost = nanoAiu;
        if (premiumRequests != null
            && (checkpointRequests == null || premiumRequests > checkpointRequests))
          checkpointRequests = premiumRequests;
        nanoAiu = checkpointCost;
        premiumRequests = checkpointRequests;
      }
      var fields = new java.util.LinkedHashMap<String, Object>();
      fields.put("event", event.toString());
      if (watermarks != null && watermarks.get(session) != null)
        fields.put("watermark", watermarks.get(session));
      if (nanoAiu != null) fields.put("nanoAiu", nanoAiu);
      if (premiumRequests != null) fields.put("premiumRequests", premiumRequests);
      journal.evidence(kind, fields);
    }
  }
}
