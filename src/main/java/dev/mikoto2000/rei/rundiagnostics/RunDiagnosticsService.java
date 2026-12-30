package dev.mikoto2000.rei.rundiagnostics;

import com.fasterxml.jackson.annotation.JsonFormat;
import dev.mikoto2000.rei.application.run.RunDiagnosticState;
import dev.mikoto2000.rei.application.run.RunNotFoundException;
import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunStatus;
import dev.mikoto2000.rei.context.TaskProgressStore;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.RunDiagnosticEvents;
import dev.mikoto2000.rei.event.RunDiagnosticEvents.Event;
import dev.mikoto2000.rei.event.SqliteProjectAgentEventStore;
import dev.mikoto2000.rei.timing.TimingRecorder.Category;
import dev.mikoto2000.rei.timing.TimingRecorder.Summary;
import dev.mikoto2000.rei.timing.TimingStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;

/**
 * Read-only diagnostics assembled from the Run ledgers, durable events and process-local timing.
 */
@Service
@ConditionalOnProperty(name = "rei.web.enabled", havingValue = "true")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public final class RunDiagnosticsService {
  private static final int RUN_LIMIT = 100;
  private static final Set<String> FAILURE_CODES =
      Set.of(
          "output_limit",
          "context_hard_limit",
          "stagnated",
          "llm_call_budget_exceeded",
          "tool_argument_repair_exhausted",
          "token_budget_exceeded",
          "token_usage_unknown",
          "replan_budget_exceeded",
          "resume_batch_commit_exhausted",
          "review_partial",
          "run_timeout",
          "connection_lost");

  private final RunRegistry registry;
  private final SqliteProjectAgentEventStore events;
  private final TimingStore timing;
  private final TaskProgressStore progress;
  private final Clock clock;

  public RunDiagnosticsService(
      RunRegistry registry,
      SqliteProjectAgentEventStore events,
      TimingStore timing,
      TaskProgressStore progress,
      Clock clock) {
    this.registry = registry;
    this.events = events;
    this.timing = timing;
    this.progress = progress;
    this.clock = clock;
  }

  public record Listing(
      String projectId, String sessionId, List<RunDiagnosticState> runs, boolean truncated) {}

  public enum Availability {
    AVAILABLE,
    EXPIRED
  }

  public enum StateSource {
    LEDGER,
    TERMINAL_EVENT
  }

  public enum TimingAvailability {
    RECORDED,
    DISABLED,
    EXPIRED,
    MISSING
  }

  public record Phase(
      AgentEventType type, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant at) {}

  public record Activity(
      int awaitingLlm, int receivingLlm, int processingTools, boolean incomplete) {}

  public record TaskCounts(int completed, int pending) {}

  public record TimingCategory(Category category, int spans, long occupiedNanos) {}

  public record Timing(
      long elapsedNanos, boolean incomplete, Summary summary, List<TimingCategory> categories) {}

  public record Detail(
      String projectId,
      String sessionId,
      String runId,
      Availability availability,
      @JsonFormat(shape = JsonFormat.Shape.STRING) Instant observedAt,
      RunDiagnosticState run,
      StateSource stateSource,
      String failureCode,
      Phase lastProgress,
      List<Phase> phases,
      boolean phasesTruncated,
      boolean startObserved,
      Activity activity,
      TaskCounts tasks,
      TimingAvailability timingAvailability,
      Timing timing,
      Long wallElapsedMillis) {}

  /** The two sources have independent bounds, so callers can tell when the list may be partial. */
  public Listing list(String project, String session) {
    var cutoff = clock.instant().minus(RunRegistry.RETENTION);
    var states = new LinkedHashMap<String, RunDiagnosticState>();
    var registered = registry.diagnosticRuns(project, session, cutoff, RUN_LIMIT + 1);
    registered.forEach(state -> states.put(state.runId(), state));
    var terminals = events.diagnosticTerminals(project, session, cutoff, RUN_LIMIT + 1);
    for (var event : terminals) {
      if (states.containsKey(event.runId())) continue;
      var state =
          registry
              .diagnosticRun(event.runId())
              .orElseGet(() -> terminalState(project, session, event, null));
      if (state.belongsTo(project, session) && !state.expiredAt(cutoff))
        states.put(state.runId(), state);
    }
    return new Listing(
        project,
        session,
        states.values().stream().sorted(RunDiagnosticState.DISPLAY_ORDER).limit(RUN_LIMIT).toList(),
        states.size() > RUN_LIMIT || terminals.size() > RUN_LIMIT);
  }

  public Detail detail(String project, String session, String runId) {
    var observedAt = clock.instant();
    var cutoff = observedAt.minus(RunRegistry.RETENTION);
    var ledger = registry.diagnosticRun(runId).orElse(null);
    if (ledger != null && (!runId.equals(ledger.runId()) || !ledger.belongsTo(project, session)))
      throw new RunNotFoundException();
    if (ledger != null && ledger.expiredAt(cutoff))
      return expired(project, session, runId, observedAt);

    var recorded = events.diagnosticEvents(project, session, runId);
    var started = recorded.started();
    var terminal = currentTerminal(started, recorded.terminal());
    if (ledger == null && terminal == null) throw new RunNotFoundException();
    if (ledger == null && !terminal.at().isAfter(cutoff))
      return expired(project, session, runId, observedAt);
    var state = ledger == null ? terminalState(project, session, terminal, started) : ledger;
    var stateSource = ledger == null ? StateSource.TERMINAL_EVENT : StateSource.LEDGER;
    var measured = timing.diagnosticSnapshot(project, session, runId);
    var runTiming = state.status() == RunStatus.QUEUED ? null : measured.run();
    var startedAt = state.startedAt();
    if (startedAt == null && state.status() != RunStatus.QUEUED) {
      if (runTiming != null) startedAt = runTiming.startedAt();
      else if (started != null) startedAt = started.at();
    }
    var run =
        new RunDiagnosticState(
            project, session, runId, state.status(), startedAt, state.completedAt());
    var timingAvailability =
        runTiming != null
            ? TimingAvailability.RECORDED
            : measured.expired()
                ? TimingAvailability.EXPIRED
                : timing.enabled() ? TimingAvailability.MISSING : TimingAvailability.DISABLED;
    var task = state.status().isTerminal() ? null : progress.get(runId);
    var lastProgress = recorded.progress();
    if (lastProgress != null && started != null && lastProgress.sequence() < started.sequence())
      lastProgress = null;
    return new Detail(
        project,
        session,
        runId,
        Availability.AVAILABLE,
        observedAt,
        run,
        stateSource,
        failureCode(state.status(), terminal),
        phase(lastProgress),
        recorded.recent().stream().map(RunDiagnosticsService::phase).toList(),
        recorded.truncated(),
        started != null,
        activity(recorded, state.status()),
        task == null ? null : new TaskCounts(task.completed().size(), task.pending().size()),
        timingAvailability,
        runTiming == null ? null : summarizeTiming(runTiming),
        runTiming == null ? wallElapsed(run, observedAt) : null);
  }

  private static Detail expired(String project, String session, String run, Instant observedAt) {
    return new Detail(
        project,
        session,
        run,
        Availability.EXPIRED,
        observedAt,
        null,
        null,
        null,
        null,
        List.of(),
        false,
        false,
        null,
        null,
        null,
        null,
        null);
  }

  private static Event currentTerminal(Event start, Event terminal) {
    return terminal != null && (start == null || terminal.sequence() > start.sequence())
        ? terminal
        : null;
  }

  private static RunDiagnosticState terminalState(
      String project, String session, Event terminal, Event started) {
    return new RunDiagnosticState(
        project,
        session,
        terminal.runId(),
        terminalStatus(terminal),
        started == null ? null : started.at(),
        terminal.at());
  }

  private static RunStatus terminalStatus(Event event) {
    return switch (event.type()) {
      case AGENT_RUN_COMPLETED, EXECUTION_COMPLETED -> RunStatus.COMPLETED;
      case AGENT_RUN_CANCELLED, EXECUTION_CANCELLED -> RunStatus.CANCELLED;
      case AGENT_RUN_FAILED, EXECUTION_FAILED ->
          "cancelled".equals(event.code()) ? RunStatus.CANCELLED : RunStatus.FAILED;
      default -> throw new IllegalArgumentException("Terminal event required");
    };
  }

  private static String failureCode(RunStatus status, Event terminal) {
    if (status != RunStatus.FAILED) return null;
    var code =
        terminal != null && terminalStatus(terminal) == RunStatus.FAILED ? terminal.code() : null;
    return code != null && FAILURE_CODES.contains(code) ? code : "unknown";
  }

  private static Phase phase(Event event) {
    return event == null ? null : new Phase(event.type(), event.at());
  }

  private static Activity activity(RunDiagnosticEvents recorded, RunStatus status) {
    Map<String, Boolean> llm = new HashMap<>();
    Set<String> tools = new java.util.HashSet<>();
    boolean incomplete = recorded.truncated();
    long first = recorded.started() == null ? 0 : recorded.started().sequence();
    // Persisted sequence is authoritative even when the wall clock runs backwards.
    for (var event : recorded.recent().reversed()) {
      if (event.sequence() < first) continue;
      String id = event.correlation();
      boolean matched =
          switch (event.type()) {
            case LLM_REQUEST_STARTED -> id != null && llm.put(id, false) == null;
            case LLM_RESPONSE_FIRST_TOKEN -> id != null && llm.replace(id, true) != null;
            case LLM_REQUEST_FAILED, LLM_RESPONSE_COMPLETED -> id != null && llm.remove(id) != null;
            case TOOL_STARTED -> id != null && tools.add(id);
            case TOOL_COMPLETED, TOOL_FAILED -> id != null && tools.remove(id);
            default -> true;
          };
      incomplete |= !matched;
    }
    incomplete |= !llm.isEmpty() || !tools.isEmpty();
    if (status.isTerminal() || status == RunStatus.QUEUED) return new Activity(0, 0, 0, incomplete);
    int receiving = (int) llm.values().stream().filter(Boolean::booleanValue).count();
    return new Activity(llm.size() - receiving, receiving, tools.size(), incomplete);
  }

  private static Timing summarizeTiming(dev.mikoto2000.rei.timing.TimingRecorder.Run run) {
    var counts = new java.util.EnumMap<Category, Integer>(Category.class);
    run.spans().forEach(span -> counts.merge(span.category(), 1, Integer::sum));
    var categories =
        Arrays.stream(Category.values())
            .map(category ->
                new TimingCategory(
                    category,
                    counts.getOrDefault(category, 0),
                    run.summary().occupancyNanos().getOrDefault(category, 0L)))
            .toList();
    return new Timing(run.elapsedNanos(), run.incomplete(), run.summary(), categories);
  }

  private static Long wallElapsed(RunDiagnosticState run, Instant observedAt) {
    var end = run.status().isTerminal() ? run.completedAt() : observedAt;
    if (run.startedAt() == null || end == null || end.isBefore(run.startedAt())) return null;
    return Duration.between(run.startedAt(), end).toMillis();
  }
}
