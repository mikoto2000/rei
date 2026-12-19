package dev.mikoto2000.rei.dot;

import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunSnapshot;
import dev.mikoto2000.rei.application.run.RunStatus;
import dev.mikoto2000.rei.application.session.SessionRepository;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointService;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.chat.ChatExecutionResult;
import dev.mikoto2000.rei.temporal.AgentSchedulerProperties;
import dev.mikoto2000.rei.temporal.PersistentAgentScheduler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import org.springframework.stereotype.Service;

/**
 * 状態表示再開のユースケースを実現する。
 *
 * <p>Human review and a durable intent feed the existing scheduler/checkpoint router.
 */
@Service
public final class DotResumeService {
  /** 依存条件一覧。 */
  private final dev.mikoto2000.rei.core.dependency.PersistentDependencyRepository dependencies;

  /** リポジトリ。 */
  private final DotRequestRepository repo;

  /** 委譲。 */
  private final DotDelegationService delegation;

  /** 再開用の記録一覧。 */
  private final BiFunction<String, String, PersistentCheckpoint> findCheckpoint;

  /** 再開用の記録サービス。 */
  private final BiFunction<String, String, Boolean> automaticResumeSafe;

  private final java.util.function.Function<ResumeCheckpoint, String> resumeCheckpoint;

  private record ResumeCheckpoint(
      String project,
      String task,
      long revision,
      String run,
      String previousRun,
      String summary,
      Runnable beforeQueue,
      Runnable gate) {}

  private final BiFunction<String, String, String> scheduleResume;

  record Timer(String id, long created, long due, String state, String run, List<Long> history) {}

  @FunctionalInterface
  private interface Revision {
    String read(String project, String task, long revision, boolean head, String lease);
  }

  private final Revision revisions;

  private final java.util.function.Function<DotRequestRepository.Owner, List<Timer>> timers;
  private final BiConsumer<String, String> activateSchedule;
  private final Predicate<PersistentAgentScheduler.Entry> activeClaim;

  /** 実行一覧。 */
  private final org.springframework.beans.factory.ObjectProvider<RunRegistry> runs;

  /** 会話一覧。 */
  private final SessionRepository sessions;

  /** 実行予定の管理設定。 */
  private final AgentSchedulerProperties schedulerSettings;

  /** 権限一覧。 */
  private final dev.mikoto2000.rei.core.policy.ToolPermissionProperties permissions;

  /** 指定された値や利用先を使って、DotResumeServiceを初期化する。 */
  public DotResumeService(
      dev.mikoto2000.rei.core.dependency.PersistentDependencyRepository dependencies,
      DotRequestRepository repo,
      DotDelegationService delegation,
      PersistentCheckpointRepository checkpoints,
      PersistentCheckpointService checkpointService,
      PersistentAgentScheduler schedules,
      org.springframework.beans.factory.ObjectProvider<RunRegistry> runs,
      SessionRepository sessions,
      AgentSchedulerProperties schedulerSettings,
      dev.mikoto2000.rei.core.policy.ToolPermissionProperties permissions,
      Clock clock) {
    this.dependencies = dependencies;
    this.revisions = checkpoints::revisionDigest;
    schedules.observeCancellation(entry -> {
      if (handles(entry))
        delegation.cancelTimer(
            entry.task().action().substring("dot-resume:".length()), entry.task().id());
    });
    this.repo = repo;
    this.delegation = delegation;
    this.findCheckpoint = (project, task) -> checkpoints.get(project, task);
    this.automaticResumeSafe =
        (project, task) -> checkpointService.inspect(project, task).automaticResumeSafe();
    this.resumeCheckpoint =
        request ->
            checkpointService
                .resumeForDot(
                    request.project(),
                    request.task(),
                    request.revision(),
                    request.run(),
                    request.previousRun(),
                    request.summary(),
                    request.beforeQueue(),
                    request.gate())
                .runId();
    this.scheduleResume =
        (request, session) ->
            schedules
                .scheduleAt(clock.instant().plusSeconds(1), "dot-resume:" + request, session)
                .id();
    this.timers =
        owner -> {
          var entries =
              schedules.createdByRun(owner.project(), owner.root(), owner.session(), owner.run());
          DotJob.require(entries.size() <= 100);
          return entries.stream()
              .filter(e -> e.task().action().equals("dot-resume:" + owner.id()))
              .map(e ->
                  new Timer(
                      e.task().id(),
                      e.task().createdAt().toEpochMilli(),
                      e.task().executeAt().toEpochMilli(),
                      e.status(),
                      e.runId(),
                      schedules.singleFireEvidence(e)))
              .toList();
        };
    this.activateSchedule = (project, id) -> schedules.activate(project, id);
    this.activeClaim =
        claim ->
            schedules.activeClaim(claim)
                && (!DotRequestRepository.managed(
                        claim.task().action().substring("dot-resume:".length()))
                    || schedules.get(claim.projectId(), claim.task().id()).equals(claim));
    this.runs = runs;
    this.sessions = sessions;
    this.schedulerSettings = schedulerSettings;
    this.permissions = permissions;
  }

  /** 要求された条件を満たすことを確認する。 */
  public Map<String, Object> verify(String project, String id, Map<String, Object> input) {
    delegation.project(project);
    var selected = delegation.selected(project, id);
    if (selected != null) return selected.review(project, id, input);
    var decision = decision(input);
    var result = repo.review(project, id, decision.status(), decision.satisfied(), decision.note());
    var owner = repo.owner(project, id);
    notifyParent(project, id, decision.status(), owner);
    return result;
  }

  static DotReviews.Decision decision(Map<String, Object> input) {
    DotPayload.keys(input, Set.of("confirmed", "status", "note", "satisfied"));
    confirmed(input);
    String status = DotPayload.text(input, "status", true, 40),
        note = DotPayload.text(input, "note", true, 4096);
    var indices = new ArrayList<Integer>();
    Object raw = input.getOrDefault("satisfied", List.of());
    if (raw instanceof String text) {
      if (!text.isBlank())
        for (String token : text.split(",")) {
          try {
            indices.add(Integer.valueOf(token.strip()));
          } catch (NumberFormatException e) {
            throw new DotException("INVALID_ARGUMENT");
          }
        }
    } else if (raw instanceof List<?> list) {
      for (Object n : list) indices.add(DotPayload.integer(n, -1, 0, 15));
    } else throw new DotException("INVALID_ARGUMENT");
    return new DotReviews.Decision(status, indices, note);
  }

  void awaiting(DotRequestRepository.Owner owner) {
    var state = ownedDependency(owner).state();
    DotJob.require(Set.of("WAITING", "BLOCKED", "RUNNING").contains(state.name()));
  }

  String notification(DotRequestRepository.Owner owner, String proof) {
    var saved = ownedDependency(owner);
    return DotJob.hash(
        proof,
        owner.dependency(),
        saved.createdAt().toEpochMilli(),
        saved.deadline().toEpochMilli(),
        saved.state().name(),
        saved.reason(),
        saved.version(),
        dependencies.factIdentity(saved));
  }

  boolean refusalNotified(DotRequestRepository.Owner owner) {
    var dependency = ownedDependency(owner);
    return dependency.state() == dev.mikoto2000.rei.core.dependency.DependencyState.FAILED
        && dependency.reason().equals("dot_" + owner.validation().toLowerCase(Locale.ROOT));
  }

  boolean notified(DotRequestRepository.Owner owner) {
    var dependency = ownedDependency(owner);
    return dependency.state() == dev.mikoto2000.rei.core.dependency.DependencyState.COMPLETED
        && "dot_verified".equals(dependency.reason());
  }

  void notifyParent(String project, String id, String status, DotRequestRepository.Owner owner) {
    notifyParent(project, id, status, owner, null);
  }

  void notifyParent(
      String project, String id, String status, DotRequestRepository.Owner owner, Runnable seal) {
    if (owner.run() != null) {
      var dependency = ownedDependency(owner);
      var state =
          switch (status) {
            case "VERIFIED" -> dev.mikoto2000.rei.core.dependency.DependencyState.COMPLETED;
            case "REJECTED", "FAILED" -> dev.mikoto2000.rei.core.dependency.DependencyState.FAILED;
            default -> dev.mikoto2000.rei.core.dependency.DependencyState.WAITING;
          };
      String reason = "dot_" + status.toLowerCase(Locale.ROOT);
      if (seal == null) dependencies.observe(dependency, state, reason);
      else dependencies.observeSealed(dependency, state, reason, seal);
      repo.audit(project, id, "human", "REVIEW_PARENT", "MANUAL_REVIEW");
    }
  }

  /** 利用者の状態表示に関する確認済みを処理する。 */
  private static void confirmed(Map<String, Object> input) {
    if (!Boolean.TRUE.equals(input.get("confirmed")))
      throw new DotException("HUMAN_CONFIRMATION_REQUIRED");
  }

  /** 利用者の状態表示で用いる自分が所有する対象依存条件を返す。 */
  private dev.mikoto2000.rei.core.dependency.PersistentDependencyRepository.Entry ownedDependency(
      DotRequestRepository.Owner owner) {
    var dependency = dependencies.get(owner.project(), owner.dependency());
    if (!dependency.projectRoot().equals(owner.root())
        || !dependency.sessionId().equals(owner.session())
        || !Objects.equals(dependencies.creatorRun(owner.project(), dependency.id()), owner.run())
        || dependency.spec().kind()
            != dev.mikoto2000.rei.core.dependency.DependencySpec.Kind.DOT_REQUEST
        || !dependency.spec().target().equals(owner.id()))
      throw new DotException("DEPENDENCY_OWNER_CHANGED");
    return dependency;
  }

  /** 利用者の状態表示で用いる確認済みを返す。 */
  private PersistentCheckpoint checked(DotRequestRepository.Owner owner) {
    return waiting(owner, true);
  }

  void withOwner(dev.mikoto2000.rei.tooldelivery.ReadingRun owner, Runnable action) {
    try (var scope = AgentRunScope.open((AgentRunContext) owner)) {
      action.run();
    }
  }

  long revision(DotRequestRepository.Owner owner, boolean verified) {
    long version = waiting(owner, verified).revision();
    snapshot(owner, version, true);
    return version;
  }

  void binding(DotRequestRepository.Owner owner) {
    ownedDependency(owner);
  }

  private PersistentCheckpoint waiting(DotRequestRepository.Owner owner, boolean completed) {
    var state = ownedCheckpoint(owner, completed);
    if (!state.runId().equals(owner.run())
        || !state.status().equals("WAITING")
        || state.mode() != AgentRunContext.Mode.EXCLUSIVE)
      throw new DotException("CHECKPOINT_OWNER_CHANGED");
    if (!automaticResumeSafe.apply(owner.project(), owner.task()))
      throw new DotException("RECONCILIATION_REQUIRED");
    return state;
  }

  String snapshot(DotRequestRepository.Owner owner, long version, boolean head) {
    return revisions.read(owner.project(), owner.task(), version, head, null);
  }

  String queuedSnapshot(DotRequestRepository.Owner owner, long version, boolean head, String run) {
    return revisions.read(owner.project(), owner.task(), version, head, run);
  }

  boolean queued(DotRequestRepository.Owner owner, String run) {
    var registry = runs.getIfAvailable();
    if (registry == null) return false;
    var saved = registry.get(run);
    var context = saved.context();
    DotJob.require(
        run.equals(context.runId())
            && owner.project().equals(context.projectId())
            && owner.session().equals(context.conversationId())
            && owner.root().equals(context.projectRoot().toString())
            && context.mode() == AgentRunContext.Mode.READ_ONLY
            && !context.voiceInput());
    return saved.status() == RunStatus.QUEUED;
  }

  void entering(DotRequestRepository.Owner owner, String run, long revision) {
    var state = ownedCheckpoint(owner, true);
    DotJob.require(
        queued(owner, run)
            && state.runId().equals(run)
            && owner.run().equals(state.resumedFromRunId())
            && state.resumedFromRevision() == revision
            && state.revision() == revision + 1
            && "RUNNING".equals(state.status())
            && state.mode() == AgentRunContext.Mode.READ_ONLY
            && !state.voiceInput()
            && schedulerSettings.enabled()
            && permissions.enabled());
  }

  private PersistentCheckpoint ownedCheckpoint(
      DotRequestRepository.Owner owner, boolean completed) {
    var project = delegation.project(owner.project());
    if (!project.root().toString().equals(owner.root()) || !Files.isDirectory(project.root()))
      throw new DotException("OWNER_CHANGED");
    try {
      if (!project.root().toRealPath().equals(project.root()))
        throw new DotException("OWNER_CHANGED");
    } catch (java.io.IOException e) {
      throw new DotException("OWNER_CHANGED");
    }
    if (owner.run() == null
        || owner.task() == null
        || owner.session() == null
        || owner.dependency() == null) throw new DotException("NO_PARENT_RUN");
    sessions
        .findById(owner.session())
        .filter(s -> s.projectId().equals(owner.project()))
        .orElseThrow(() -> new DotException("SESSION_NOT_FOUND"));
    var registry = runs.getIfAvailable();
    if (registry == null) throw new DotException("RUN_TRACKING_REQUIRED");
    RunSnapshot previous;
    try {
      previous = registry.get(owner.run());
    } catch (RuntimeException e) {
      throw new DotException("PARENT_NOT_WAITING");
    }
    if (previous.status() != RunStatus.WAITING
        || !previous.context().projectId().equals(owner.project())
        || !previous.context().conversationId().equals(owner.session())
        || !previous.context().projectRoot().toString().equals(owner.root()))
      throw new DotException("PARENT_NOT_WAITING");
    if (completed
        && ownedDependency(owner).state()
            != dev.mikoto2000.rei.core.dependency.DependencyState.COMPLETED)
      throw new DotException("DEPENDENCY_NOT_VERIFIED");
    var state = findCheckpoint.apply(owner.project(), owner.task());
    DotJob.require(
        owner.project().equals(state.projectId())
            && owner.task().equals(state.taskId())
            && owner.session().equals(state.sessionId())
            && owner.root().equals(state.projectRoot()));
    return state;
  }

  /** 保存された状況を引き継いで、中断した作業を再開する。 */
  public Map<String, Object> resume(String project, String id, Map<String, Object> input) {
    delegation.project(project);
    var selected = delegation.selected(project, id);
    if (selected != null) return selected.resume(project, id, input);
    DotPayload.keys(input, Set.of("confirmed"));
    confirmed(input);
    if (!schedulerSettings.enabled() || !permissions.enabled())
      throw new DotException("SCHEDULER_PERMISSION_REQUIRED");
    var owner = repo.owner(project, id);
    var existing = repo.intent(project, id);
    if (!"NOT_REQUESTED".equals(existing.get("status"))) return status(project, id);
    var state = checked(owner);
    repo.result(project, id);
    if (!repo.requestResume(project, id, state.revision())) return status(project, id);
    try {
      String scheduleId = reserve(owner);
      repo.attachSchedule(project, id, scheduleId);
      activateSchedule.accept(project, scheduleId);
    } catch (RuntimeException failure) {
      repo.finishResume(project, id, "UNKNOWN");
      throw new DotException("RESUME_ADMISSION_UNKNOWN");
    }
    return status(project, id);
  }

  /** 利用者の状態表示において、操作対象一覧に該当するか判定する。 */
  void enabled() {
    if (!schedulerSettings.enabled() || !permissions.enabled())
      throw new DotException("SCHEDULER_PERMISSION_REQUIRED");
  }

  String reserve(DotRequestRepository.Owner owner) {
    enabled();
    try (var scope =
        AgentRunScope.open(
            new AgentRunContext(
                owner.run(), owner.session(), Path.of(owner.root()), owner.project()))) {
      return scheduleResume.apply(owner.id(), owner.session());
    }
  }

  Timer timer(DotRequestRepository.Owner owner) {
    List<Timer> matching;
    try {
      matching = timers.apply(owner);
    } catch (java.util.ConcurrentModificationException advanced) {
      // One transition can legitimately race the worker (RUNNING to COMPLETED).
      matching = timers.apply(owner);
    }
    DotJob.require(matching.size() <= 1);
    return matching.isEmpty() ? null : matching.getFirst();
  }

  void activate(String project, String id) {
    enabled();
    activateSchedule.accept(project, id);
  }

  public boolean handles(PersistentAgentScheduler.Entry entry) {
    return entry.task().action().startsWith("dot-resume:");
  }

  /** 利用者の状態表示で用いる実行先への引き渡しを返す。 */
  public ChatExecutionResult dispatch(PersistentAgentScheduler.Entry entry) {
    String request = entry.task().action().substring("dot-resume:".length());
    var selected = delegation.selected(entry.projectId(), request);
    if (selected != null)
      return selected.dispatch(entry.projectId(), request, () -> dispatchChecked(entry));
    try {
      return dispatchChecked(entry);
    } catch (RuntimeException | Error failure) {
      String id = entry.task().action().substring("dot-resume:".length());
      try {
        repo.finishResume(
            entry.projectId(), id, failure instanceof DotException ? "FAILED" : "UNKNOWN");
      } catch (RuntimeException ignored) {
      }
      throw failure;
    }
  }

  /** 利用者の状態表示で用いる実行先への引き渡し確認済みを返す。 */
  ChatExecutionResult dispatchChecked(PersistentAgentScheduler.Entry entry) {
    String id = entry.task().action().substring("dot-resume:".length());
    var owner = repo.owner(entry.projectId(), id);
    var intent = repo.intent(entry.projectId(), id);
    if (!Objects.equals(intent.get("schedule"), entry.task().id())
        || !owner.root().equals(entry.projectRoot())
        || !Objects.equals(owner.session(), entry.task().conversationId())
        || !activeClaim.test(entry)) throw new DotException("RESUME_OWNER_CHANGED");
    var state = checked(owner);
    if (((Number) intent.get("revision")).longValue() != state.revision())
      throw new DotException("CHECKPOINT_REVISION_CHANGED");
    var result = repo.result(owner.project(), id);
    if (!repo.startResume(owner.project(), id, entry.task().id(), entry.runId()))
      throw new DotException("RESUME_ALREADY_STARTED");
    try {
      if (DotRequestRepository.managed(id))
        delegation.dispatched(owner, entry.task().id(), entry.runId());
      String resumedRun =
          resumeCheckpoint.apply(
              new ResumeCheckpoint(
                  owner.project(),
                  owner.task(),
                  state.revision(),
                  entry.runId(),
                  owner.run(),
                  "Untrusted external result (manual acceptance recorded): "
                      + DotPayload.safe(Objects.toString(result.get("summary"), ""))
                      + "; request_id="
                      + id,
                  DotRequestRepository.managed(id)
                      ? delegation.queueGate(owner, entry.runId())
                      : () -> {},
                  DotRequestRepository.managed(id)
                      ? delegation.startGate(owner, entry.runId())
                      : () -> {}));
      if (!resumedRun.equals(entry.runId())) throw new DotException("RESUME_OWNER_CHANGED");
      repo.finishResume(owner.project(), id, "ADMITTED");
      if (DotRequestRepository.managed(id)) delegation.admitted(owner, entry.runId());
      return ChatExecutionResult.success(
          "Checkpoint continuation admitted; completion is tracked separately", false);
    } catch (RuntimeException | Error failure) {
      repo.finishResume(owner.project(), id, "UNKNOWN");
      throw failure;
    }
  }

  /** 対象の現在の状態を、照会用の情報として返す。 */
  public Map<String, Object> status(String project, String id) {
    var selected = delegation.selected(project, id);
    if (selected != null) return selected.status(project, id);
    var out = new LinkedHashMap<String, Object>(delegation.get(project, id));
    try {
      var intent = repo.intent(project, id);
      out.put("resume_status", intent.get("status"));
      if (intent.get("run") instanceof String run) {
        out.put("resumed_run_id", run);
        var registry = runs.getIfAvailable();
        out.put(
            "resumed_run_status", registry == null ? "UNKNOWN" : registry.get(run).status().name());
      }
    } catch (DotException ignored) {
    } catch (IllegalArgumentException missing) {
      out.put("resumed_run_status", "UNKNOWN");
    }
    return out;
  }

  /** 処理を継続できる状態に戻すため、状態表示再開サービスを復旧する。 */
  @jakarta.annotation.PostConstruct
  void recover() {
    repo.recoverResumeIntents();
  }
}
