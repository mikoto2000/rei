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
    void issue(String stage, Runnable send);

    void receipt(String message);

    void observe(String turn, String finalMessage, Long tokens);

    void usage(List<Usage> observed);

    void terminal(UUID idleEvent);

    void abortRequested();

    void abortAccepted();
  }

  /** Per-call counters and optional SDK billing observations. Quota counters are cumulative. */
  public record Usage(
      String request,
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
    try (var runtime = provider.open(binding, remaining.get(), stopped)) {
      var started = new AtomicReference<CompletableFuture<Void>>();
      handoff.accept(() -> journal.issue("launch", () -> started.set(runtime.client().start())));
      runtime.await(started.get());
      provider.verifyStarted(runtime, binding);
      var events = new Events(sessionId, clientTurn, binding.model(), prompt, outputLimit, journal);
      var config = options(runtime, sessionId, binding.model(), instructions, events);
      var creating = new AtomicReference<CompletableFuture<CopilotSession>>();
      journal.issue("create", () -> creating.set(runtime.client().createSession(config)));
      var session = runtime.await(creating.get());
      if (!sessionId.equals(session.getSessionId())) throw CopilotRuntime.unavailable();
      journal.issue("created", () -> {});
      try {
        var sending = new AtomicReference<CompletableFuture<String>>();
        journal.issue(
            "send",
            () ->
                sending.set(
                    session.send(
                        new MessageOptions().setPrompt(prompt).setClientTurnId(clientTurn))));
        var receipt = runtime.observation(sending.get());
        if (!id(receipt)) throw CopilotRuntime.unavailable();
        journal.receipt(receipt);
        var observed = runtime.observation(events.done);
        if (!receipt.equals(observed.message())) throw CopilotRuntime.unavailable();
        return observed;
      } finally {
        if (!events.done.isDone() || events.done.isCompletedExceptionally()) {
          journal.abortRequested();
          try {
            session.abort().get(250, java.util.concurrent.TimeUnit.MILLISECONDS);
            journal.abortAccepted();
          } catch (java.util.concurrent.TimeoutException
              | java.util.concurrent.ExecutionException
              | java.util.concurrent.CancellationException unconfirmed) {
            // The local intent remains durable. Runtime termination cannot confirm provider
            // cancellation.
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
        }
      }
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
                  events.reject();
                  return CompletableFuture.completedFuture(
                      PermissionRequestResult.reject("Not authorized"));
                }))
        .setEvents(new SessionEventOptions().setStreaming(false).setOnEvent(events::accept))
        .setTools(
            new SessionToolOptions()
                .setAvailableTools(List.of())
                .setDefinitions(List.of())
                .setManageScheduleEnabled(false))
        .setExecution(new SessionExecutionOptions().setMaxToolTurns(0L))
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
    private final String session;
    private final String clientTurn;
    private final String model;
    private final int limit;
    private final Journal journal;
    private final HashSet<UUID> seen = new HashSet<>();
    private final Map<String, Usage> requests = new java.util.LinkedHashMap<>();
    private final String prompt;
    private final CompletableFuture<Result> done = new CompletableFuture<>();
    private String message, userTurn, interaction, turn, finalMessage, text;
    private Long tokens;
    private boolean incompleteUsage;
    private boolean ended;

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
    }

    void reject() {
      done.completeExceptionally(CopilotRuntime.unavailable());
    }

    synchronized void accept(SessionEvent event) {
      if (done.isDone()) return;
      try {
        if (event.getId() == null
            || seen.size() >= 2048
            || event.getAgentId() != null && !event.getAgentId().isEmpty())
          throw CopilotRuntime.unavailable();
        if (!seen.add(event.getId())) return;
        switch (event) {
          case UserMessageEvent item -> {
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
            message = d.messageId();
            userTurn = d.turnId();
            interaction = d.interactionId();
          }
          case AssistantTurnStartEvent item -> {
            var d = item.getData();
            if (message == null
                || turn != null
                || !id(d.turnId())
                || !model.equals(d.model())
                || userTurn != null && !userTurn.equals(d.turnId())
                || d.parentToolCallId() != null
                || interaction != null
                    && d.interactionId() != null
                    && !interaction.equals(d.interactionId())) throw CopilotRuntime.unavailable();
            turn = d.turnId();
            if (d.interactionId() != null) interaction = d.interactionId();
            journal.observe(turn, null, null);
          }
          case AssistantMessageEvent item -> {
            var d = item.getData();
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
                || d.serverTools() != null
                || d.content().getBytes(StandardCharsets.UTF_8).length > limit)
              throw CopilotRuntime.unavailable();
            finalMessage = d.messageId();
            text = d.content();
            journal.observe(turn, finalMessage, null);
          }
          case AssistantUsageEvent item -> {
            var d = item.getData();
            if (turn == null || !model.equals(d.model()) || Boolean.TRUE.equals(d.isAuto()))
              throw CopilotRuntime.unavailable();
            var quota = new java.util.TreeMap<String, Long>();
            if (d.quotaSnapshots() != null) {
              if (d.quotaSnapshots().size() > 16) throw CopilotRuntime.unavailable();
              d.quotaSnapshots()
                  .forEach((key, entry) -> {
                    if (id(key) && entry != null && entry.usedRequests() != null)
                      quota.put(key, entry.usedRequests());
                  });
            }
            String key = id(d.apiCallId()) ? d.apiCallId() : event.getId().toString();
            var usage =
                new Usage(
                    key,
                    d.inputTokens(),
                    d.outputTokens(),
                    d.attemptIndex(),
                    d.retryIndex(),
                    d.cost(),
                    d.copilotUsage() == null ? null : d.copilotUsage().totalNanoAiu(),
                    d.aiCreditsStatus() == null ? null : d.aiCreditsStatus().name(),
                    quota);
            var previous = requests.putIfAbsent(key, usage);
            if (previous != null && !previous.equals(usage)) throw CopilotRuntime.unavailable();
            if (previous == null) {
              journal.usage(List.copyOf(requests.values()));
              if (!id(d.apiCallId()) || d.inputTokens() == null || d.outputTokens() == null)
                incompleteUsage = true;
              else {
                if (d.inputTokens() < 0 || d.outputTokens() < 0) throw CopilotRuntime.unavailable();
                tokens =
                    Math.addExact(
                        tokens == null ? 0 : tokens,
                        Math.addExact(d.inputTokens(), d.outputTokens()));
                journal.observe(turn, finalMessage, tokens);
              }
            }
            if (d.responseModel() != null && !model.equals(d.responseModel())
                || d.numToolCalls() != null && d.numToolCalls() != 0
                || d.availableToolCount() != null && d.availableToolCount() != 0
                || requests.size() > 1
                || d.attemptIndex() != null && d.attemptIndex() != 0
                || d.retryIndex() != null && d.retryIndex() != 0
                || Boolean.TRUE.equals(d.afterResume())) throw CopilotRuntime.unavailable();
          }
          case AssistantTurnEndEvent item -> {
            if (ended
                || turn == null
                || !turn.equals(item.getData().turnId())
                || item.getData().parentToolCallId() != null
                || item.getData().model() != null && !model.equals(item.getData().model()))
              throw CopilotRuntime.unavailable();
            ended = true;
          }
          case SessionIdleEvent item -> {
            var data = item.getData();
            if (!ended
                || finalMessage == null
                || data == null
                || Boolean.TRUE.equals(data.aborted())
                || data.mode() == SessionMode.AUTOPILOT) throw CopilotRuntime.unavailable();
            journal.terminal(event.getId());
            done.complete(
                new Result(
                    text,
                    session,
                    clientTurn,
                    message,
                    turn,
                    finalMessage,
                    incompleteUsage ? null : tokens));
          }
          default -> {
            var type = event.getType();
            if (type.startsWith("tool.")
                || type.startsWith("subagent.")
                || type.startsWith("permission.")
                || type.equals("session.error")
                || type.equals("session.shutdown")
                || type.equals("abort")) reject();
          }
        }
      } catch (RuntimeException invalid) {
        reject();
      }
    }
  }
}
