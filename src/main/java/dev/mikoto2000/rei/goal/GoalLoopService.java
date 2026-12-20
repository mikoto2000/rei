package dev.mikoto2000.rei.goal;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.ChatExecutionResult;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.goalstop.GoalStop;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import org.springframework.stereotype.Service;

/**
 * 目標繰り返しのユースケースを実現する。
 *
 * <p>Observe -> act using the existing Chat planner -> independently verify -> bounded
 * continuation.
 */
@Service
public class GoalLoopService implements dev.mikoto2000.rei.secretary.SecretaryGoalRuntime {
  private static final long STOP_REPLY_MILLIS = 1500;
  private static final java.util.Set<String> TERMINAL_RUN_STATES =
      java.util.Set.of("CANCELLED", "FAILED", "COMPLETED", "FINISHED");
  private final java.util.Set<String> finalizingStops =
      java.util.concurrent.ConcurrentHashMap.newKeySet();
  private final java.util.concurrent.ExecutorService stopConfirmations =
      java.util.concurrent.Executors.newThreadPerTaskExecutor(Thread.ofVirtual().factory());

  @jakarta.annotation.PreDestroy
  void closeStopConfirmations() {
    stopConfirmations.shutdownNow();
    try {
      stopConfirmations.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * 目標の達成管理で受け渡す最終結果を表す。
   *
   * @param result 結果
   * @param stopReason 停止理由
   */
  public record Outcome(ChatExecutionResult result, String stopReason) {
    /** 目標の達成管理を利用するため、指定を補って共通の初期化へ引き渡す。 */
    public Outcome(ChatExecutionResult result) {
      this(result, "");
    }
  }

  /** 目標の達成管理に必要な受付窓口を扱う。 */
  @FunctionalInterface
  public interface Gateway {
    /** 目標の達成管理に関する実行先への引き渡しを処理する。 */
    void dispatch(GoalRepository.Claim claim, String run, Consumer<Outcome> completed);

    /** 利用条件に合わない指定を受け付けないよう、入力内容を検証する。 */
    default void validate(GoalRepository.Goal goal) {}

    default void secretaryGuard(
        String project, String id, java.util.function.BooleanSupplier guard) {}

    /** 対象の実行をキャンセルする。 */
    default void cancel(GoalRepository.Goal goal) {}

    default void cancel(GoalRepository.Goal goal, String run) {
      if (!Objects.equals(run, goal.currentRunId()))
        throw new IllegalStateException("Goal Run changed");
      cancel(goal);
    }

    default boolean requestRunStop(GoalRepository.Goal goal, String run) {
      cancel(goal, run);
      return stopReady(goal, run);
    }

    /** 目標の達成管理において、入力先Flightかどうかを判定する。 */
    default boolean isInFlight(GoalRepository.Goal goal) {
      return true;
    }

    /** The registered Run observation is independent of the Goal's saved state. */
    default String stopRunState(String project, String session, String run) {
      return "UNKNOWN";
    }

    default boolean stopReady(GoalRepository.Goal goal, String run) {
      return true;
    }
  }

  /** 目標一覧。 */
  private final GoalRepository goals;

  /** 確認の窓口。 */
  private final Consumer<GoalRepository.Goal> validatePredicates;

  private final Function<GoalRepository.Goal, FileGoalVerifier.Verification> verifyGoal;
  private final BiFunction<GoalRepository.Goal, String, GoalCompletionProgress> inspectCompletion;

  /** 受付窓口。 */
  private final Gateway gateway;

  /** 権限一覧。 */
  private final ToolPermissionProperties permissions;

  /** イベント一覧。 */
  private final GoalEvents events;

  /** 完了を判定する窓口。 */
  private GoalCompletionGate completionGate;

  /** 待機一覧。 */
  private GoalWaitRepository waits;

  /** 段階一覧。 */
  private GoalStageService stages;

  /** 目標の達成管理に関する設定段階一覧を処理する。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void configureStages(GoalStageService stages) {
    this.stages = stages;
  }

  /** 目標の達成管理で用いる段階進捗を返す。 */
  public GoalStageService.Progress stageProgress(String project, String id) {
    var goal = goals.get(project, id);
    gateway.validate(goal);
    if (stages == null) throw new IllegalStateException("Stage management unavailable");
    return stages.progress(goal);
  }

  /** 目標の達成管理で用いる定義段階一覧を返す。 */
  public java.util.List<GoalStageRepository.Stage> defineStages(
      String project, String id, long version, java.util.List<GoalStageDefinition> plan) {
    var goal = goals.get(project, id);
    gateway.validate(goal);
    if (stages == null) throw new IllegalStateException("Stages unavailable");
    if (waits != null && waits.active(project, id))
      throw new IllegalStateException("Cancel the active Goal wait before changing stages");
    var result = stages.define(goal, version, plan);
    events.publish(goals.get(project, id));
    return result;
  }

  /** 目標の達成管理で用いる関連付け段階根拠を返す。 */
  public GoalStageService.Progress attachStageEvidence(
      String project, String id, String stage, long version, GoalCompletionGate.Proof proof) {
    var goal = goals.get(project, id);
    gateway.validate(goal);
    if (stages == null) throw new IllegalStateException("Stages unavailable");
    stages.attach(goal, stage, version, proof);
    events.publish(goal);
    return stages.progress(goal);
  }

  /** 目標の達成管理に関する設定待機保存と検索の窓口を処理する。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void configureWaitRepository(GoalWaitRepository waits) {
    this.waits = waits;
  }

  /** 目標の達成管理で使用する完了を判定する窓口を設定する。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setCompletionGate(GoalCompletionGate gate) {
    completionGate = gate;
  }

  /** 指定された値や利用先を使って、GoalLoopServiceを初期化する。 */
  public GoalLoopService(
      GoalRepository goals,
      FileGoalVerifier verifier,
      Gateway gateway,
      ToolPermissionProperties permissions,
      GoalEvents events) {
    this.goals = goals;
    this.validatePredicates = goal -> verifier.requireEnabledPredicates(goal);
    this.verifyGoal = goal -> verifier.verify(goal);
    this.inspectCompletion = (goal, phase) -> GoalCompletionProgress.inspect(goal, phase, verifier);
    this.gateway = gateway;
    this.permissions = permissions;
    this.events = events;
  }

  /** 指定された内容から新しい対象を作成する。 */
  public GoalRepository.Goal create(
      AgentRunContext owner, String objective, String file, String digest, int runs, int calls) {
    gateway.validate(
        new GoalRepository.Goal(
            "pending",
            owner.projectId(),
            owner.projectRoot().toString(),
            owner.conversationId(),
            objective,
            file,
            digest,
            runs,
            calls,
            0,
            0,
            "READY",
            null,
            ""));
    var goal = goals.create(owner, objective, file, digest, runs, calls);
    events.publish(goal);
    return goal;
  }

  /** 指定された内容から新しい対象を作成する。 */
  public GoalRepository.Goal create(
      AgentRunContext owner,
      String objective,
      java.util.List<GoalRepository.FileCriterion> criteria,
      int runs,
      int calls) {
    if (criteria == null || criteria.isEmpty())
      throw new IllegalArgumentException("Goal requires file criteria");
    var first = criteria.getFirst();
    gateway.validate(
        new GoalRepository.Goal(
            "pending",
            owner.projectId(),
            owner.projectRoot().toString(),
            owner.conversationId(),
            objective,
            first.relativeFile(),
            first.sha256(),
            runs,
            calls,
            0,
            0,
            "READY",
            null,
            "",
            criteria));
    var goal = goals.create(owner, objective, criteria, runs, calls);
    events.publish(goal);
    return goal;
  }

  /** 指定された内容から新しい対象を作成する。 */
  public GoalRepository.Goal create(
      AgentRunContext owner,
      String objective,
      java.util.List<GoalRepository.FileCriterion> criteria,
      GoalCompletionGate.Definition definition,
      int runs,
      int calls) {
    GoalCompletionGate.validateDefinition(definition);
    if (criteria == null || criteria.isEmpty())
      throw new IllegalArgumentException("File criteria required");
    var first = criteria.getFirst();
    gateway.validate(
        new GoalRepository.Goal(
            "pending",
            owner.projectId(),
            owner.projectRoot().toString(),
            owner.conversationId(),
            objective,
            first.relativeFile(),
            first.sha256(),
            runs,
            calls,
            0,
            0,
            "READY",
            null,
            "",
            criteria));
    var goal = goals.create(owner, objective, criteria, definition, runs, calls);
    events.publish(goal);
    return goal;
  }

  /** 目標の達成管理で用いる定義完了条件を返す。 */
  public GoalRepository.Goal defineCompletion(
      AgentRunContext owner, String id, GoalCompletionGate.Definition definition) {
    gateway.validate(goals.get(owner.projectId(), id));
    var goal = goals.defineCompletion(owner, id, definition);
    events.publish(goal);
    return goal;
  }

  /** 目標の達成管理で用いる関連付け完了条件を返す。 */
  public GoalRepository.Goal attachCompletion(
      AgentRunContext owner, String id, GoalCompletionGate.Proof proof) {
    if (completionGate == null) throw new IllegalStateException("Goal gate unavailable");
    gateway.validate(goals.get(owner.projectId(), id));
    try {
      var goal = completionGate.attach(owner, id, proof, true);
      events.publish(goal);
      return goal;
    } catch (java.io.IOException invalid) {
      throw new IllegalStateException("Goal proof unavailable", invalid);
    }
  }

  /** 目標の達成管理で用いる定義完了条件を返す。 */
  public GoalRepository.Goal defineCompletion(
      String project, String id, GoalCompletionGate.Definition definition) {
    return defineCompletion(humanCompletionOwner(project, id), id, definition);
  }

  /** 目標の達成管理で用いる関連付け完了条件を返す。 */
  public GoalRepository.Goal attachCompletion(
      String project, String id, GoalCompletionGate.Proof proof) {
    return attachCompletion(humanCompletionOwner(project, id), id, proof);
  }

  /** 目標の達成管理で用いる利用者完了条件所有者を返す。 */
  private AgentRunContext humanCompletionOwner(String project, String id) {
    var goal = goals.get(project, id);
    return new AgentRunContext(
        java.util.UUID.randomUUID().toString(),
        goal.sessionId(),
        java.nio.file.Path.of(goal.projectRoot()),
        goal.projectId());
  }

  /**
   * 目標の達成管理の操作を実行する。
   *
   * <p>Human-facing dispatch only, never a model Tool or automatic startup restoration.
   */
  public synchronized GoalRepository.Goal run(String project, String id) {
    if (!permissions.enabled())
      throw new IllegalStateException("Enable rei.tool-permission.enabled before running a Goal");
    var goal = goals.get(project, id);
    gateway.validate(goal);
    validatePredicates.accept(goal);
    if (waits != null && waits.active(project, id))
      throw new IllegalStateException("Use the condition-checked Goal wait resume control");
    if (stages != null && !goal.status().equals("RUNNING")) stages.resumeExplicit(goal);
    if (!goal.status().equals("RUNNING")
        && !goal.status().equals("CANCELLED")
        && (stages == null || stages.allVerified(goal))
        && verifyGoal.apply(goal).satisfied()) return verify(project, id).goal();
    var claim = goals.claim(project, id);
    next(claim);
    return goals.get(project, id);
  }

  /** 中断した作業を引き継ぐため、待機中を再開する。 */
  synchronized GoalRepository.Goal resumeWaiting(
      GoalRepository.Goal expected,
      GoalWaitRepository.Wait wait,
      Consumer<AgentRunContext> preparation) {
    if (!permissions.enabled())
      throw new IllegalStateException("Enable tool permissions before Goal resume");
    gateway.validate(expected);
    validatePredicates.accept(expected);
    if (stages != null) stages.resumeExplicit(expected);
    var claim = goals.claim(expected, wait);
    next(claim, preparation);
    var result = goals.get(expected.projectId(), expected.id());
    if (result.reason().equals("admission_failed"))
      throw new IllegalStateException("Goal continuation admission failed");
    return result;
  }

  /**
   * 目標の達成管理で受け渡すInspectionを表す。
   *
   * @param goal 目標
   * @param verification 確認結果
   */
  public record Inspection(GoalRepository.Goal goal, FileGoalVerifier.Verification verification) {}

  /** 目標の達成管理で用いる進捗を返す。 */
  public GoalCompletionProgress progress(String project, String id) {
    var goal = goals.get(project, id);
    gateway.validate(goal);
    var stageProgress = stages == null ? null : stages.progress(goal);
    goal = goals.get(project, id);
    var progress = inspectCompletion.apply(goal, goals.completionPhase(project, id));
    return stageProgress == null ? progress : progress.withStages(stageProgress);
  }

  /** 要求された条件を満たすことを確認する。 */
  public Inspection verify(String project, String id) {
    var goal = goals.get(project, id);
    gateway.validate(goal);
    var verification = verifyGoal.apply(goal);
    if (stages != null && !stages.allVerified(goal))
      verification = new FileGoalVerifier.Verification(false, "stage_verification_required");
    if (verification.satisfied() && goals.delegations().pending(id))
      verification = new FileGoalVerifier.Verification(false, "delegation_reconciliation_required");
    if (verification.satisfied()
        && !java.util.Set.of("COMPLETED", "RUNNING", "CANCELLED").contains(goal.status())) {
      goal = goals.verifiedWithoutRun(goal, verification.reason());
      events.publish(goal);
    } else goal = goals.get(project, id);
    return new Inspection(goal, verification);
  }

  /** 現在の状態と記録を照合し、差異に応じて管理状態を整える。 */
  public synchronized GoalRepository.Goal reconcile(
      String project, String id, String expectedRunId) {
    return reconcile(
        project,
        id,
        new GoalStop.Target(goals.stopTarget(project, id).generation(), expectedRunId));
  }

  /** Reconcile the exact execution generation shown during the caller's review. */
  public synchronized GoalRepository.Goal reconcile(
      String project, String id, GoalStop.Target expected) {
    var goal =
        goals.inspectStopTarget(
            project,
            id,
            (saved, target) -> {
              if (!target.equals(expected)
                  || (!saved.status().equals("RUNNING")
                      && goals.pendingStopId(project, id, expected) == null))
                throw new IllegalStateException("Goal execution generation or Run changed");
              return saved;
            });
    gateway.validate(goal);
    if (gateway.isInFlight(goal))
      throw new IllegalStateException(
          "Goal Run is queued or executing; stop it through the normal Run controls");
    goals.delegations().close(goal);
    var result =
        goals.stopWrite(() -> {
          var reconciled = goals.reconcile(project, id, expected.runId(), expected.generation());
          if (stages != null) stages.reconcile(reconciled, expected.runId());
          return reconciled;
        });
    events.publish(result);
    return result;
  }

  /** 対象の実行をキャンセルする。 */
  public GoalRepository.Goal cancel(String project, String id) {
    return requireCancelled(project, id, requestStop(project, id, UUID.randomUUID(), null));
  }

  /** 対象の実行をキャンセルする。 */
  public GoalRepository.Goal cancel(
      String project, String id, String expectedRun, long expectedAttempts) {
    var target = goals.stopTarget(project, id, expectedRun, expectedAttempts);
    return requireCancelled(project, id, requestStop(project, id, UUID.randomUUID(), target));
  }

  private GoalRepository.Goal requireCancelled(String project, String id, GoalStop.Result result) {
    if ("CANCELLED".equals(result.requestResult())) return goals.get(project, id);
    if ("REJECTED".equals(result.acceptance()))
      throw new IllegalStateException("Goal stop rejected: " + result.requestId());
    throw new IllegalStateException("Goal stop pending: " + result.requestId());
  }

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "THROWS_METHOD_THROWS_RUNTIMEEXCEPTION",
      justification = "Preserve typed service failures from the worker for API error mapping.")
  public GoalStop.Result requestStop(
      String project, String id, UUID requestId, GoalStop.Target expected) {
    long deadline =
        System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(STOP_REPLY_MILLIS);
    var accepted = new java.util.concurrent.atomic.AtomicReference<GoalStop.Result>();
    var operation =
        new java.util.concurrent.FutureTask<>(
            () -> requestStop(project, id, requestId, expected, deadline, accepted));
    try {
      stopConfirmations.execute(operation);
    } catch (java.util.concurrent.RejectedExecutionException shutdown) {
      return unconfirmed(requestId.toString(), expected, null, "stop_service_closing");
    }
    try {
      return operation.get(
          Math.max(0, deadline - System.nanoTime()), java.util.concurrent.TimeUnit.NANOSECONDS);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw stopFailure(failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (java.util.concurrent.TimeoutException timeout) {
      // An inserted receipt remains queryable while the one authorized dispatch settles.
    }
    var receipt = accepted.get();
    return receipt == null
        ? unconfirmed(requestId.toString(), expected, null, "stop_response_deadline")
        : receipt;
  }

  private static RuntimeException stopFailure(java.util.concurrent.ExecutionException failure) {
    return failure.getCause() instanceof RuntimeException runtime
        ? runtime
        : new IllegalStateException("Goal stop unavailable", failure.getCause());
  }

  private GoalStop.Result requestStop(
      String project,
      String id,
      UUID requestId,
      GoalStop.Target expected,
      long deadline,
      java.util.concurrent.atomic.AtomicReference<GoalStop.Result> accepted) {
    String request = requestId.toString();
    GoalRepository.Goal before;
    GoalRepository.StopRequest saved;
    try {
      var inspected =
          goals.stopRead(() -> goals.inspectStopTarget(project, id, java.util.Map::entry));
      if (expected == null) expected = inspected.getValue();
      before = inspected.getKey();
      gateway.validate(before);
      if (System.nanoTime() >= deadline)
        return unconfirmed(request, expected, null, "stop_response_deadline");
      saved = goals.acceptStop(project, id, request, expected);
    } catch (RuntimeException failure) {
      GoalRepository.propagateUnlessStopBusy(failure);
      return readStopAfterBusy(project, id, request, expected);
    }
    if (saved == null) return rejectedStop(request, expected, before.status());
    accepted.set(
        new GoalStop.Result(
            request,
            new GoalStop.Target(saved.generation(), saved.runId()),
            "ACCEPTED",
            saved.goalState(),
            saved.result(),
            "UNKNOWN",
            "UNKNOWN",
            "stop_response_deadline"));
    if (!saved.inserted()) {
      if (saved.result() == null
          && (saved.runId() == null || TERMINAL_RUN_STATES.contains(observedRun(project, saved)))
          && stopReady(before, saved)) {
        try {
          return finishStop(project, id, requestId, saved);
        } catch (IllegalStateException incomplete) {
          return stopResult(project, saved, "stop_evidence_unconfirmed");
        } catch (RuntimeException failure) {
          GoalRepository.propagateUnlessStopBusy(failure);
          settleAcceptedStop(before, saved, true);
          return readStopAfterBusy(project, id, request, expected);
        }
      }
      return stopResult(project, saved, null);
    }

    // Only the transaction that inserted the request may send notifications. A replay can observe
    // the receipt even if this process stops between insertion, closure and the final commit.
    try {
      goals.delegations().requestClosure(before);
      if (saved.runId() != null && !gateway.requestRunStop(before, saved.runId())) {
        // The Run can publish its final callback while the receipt is being accepted.
        settleAcceptedStop(before, saved, false);
        return stopResult(project, saved, "run_stop_unconfirmed");
      }
    } catch (RuntimeException failure) {
      return stopResult(project, saved, "stop_evidence_unconfirmed");
    }
    try {
      return finishStop(project, id, requestId, saved);
    } catch (IllegalStateException incomplete) {
      return stopResult(project, saved, "stop_evidence_unconfirmed");
    } catch (RuntimeException failure) {
      GoalRepository.propagateUnlessStopBusy(failure);
      settleAcceptedStop(before, saved, true);
      return readStopAfterBusy(project, id, request, expected);
    }
  }

  private boolean stopReady(GoalRepository.Goal goal, GoalRepository.StopRequest saved) {
    return saved.runId() == null || gateway.stopReady(goal, saved.runId());
  }

  private void settleStopAfterCallback(GoalRepository.Claim claim, String run) {
    if (stopConfirmations.isShutdown()) return;
    java.util.function.Supplier<GoalRepository.StopRequest> lookup =
        () ->
            goals.stopRead(() -> {
              String project = claim.goal().projectId(), id = claim.goal().id();
              String request = goals.pendingStopForRun(claim, run);
              return request == null ? null : goals.stopRequest(project, id, request);
            });
    try {
      if (lookup.get() == null) return;
    } catch (RuntimeException failure) {
      if (!GoalRepository.stopBusy(failure)) {
        logDeferredStop(claim.goal(), failure);
        return;
      }
    }
    settleStop("completion:" + run, claim.goal(), lookup, false);
  }

  private void settleAcceptedStop(
      GoalRepository.Goal goal, GoalRepository.StopRequest request, boolean stopProven) {
    settleStop(
        "request:" + request.id(),
        goal,
        () -> goals.stopRead(() -> goals.stopRequest(goal.projectId(), goal.id(), request.id())),
        stopProven);
  }

  private void settleStop(
      String key,
      GoalRepository.Goal goal,
      java.util.function.Supplier<GoalRepository.StopRequest> lookup,
      boolean stopProven) {
    if (!finalizingStops.add(key)) return;
    // Completion can run before the router releases the original Run. Wait off that callback.
    try {
      stopConfirmations.execute(() -> {
        try {
          settleCompletedStop(goal, lookup, stopProven);
        } finally {
          finalizingStops.remove(key);
        }
      });
    } catch (java.util.concurrent.RejectedExecutionException shutdown) {
      finalizingStops.remove(key);
    }
  }

  private void settleCompletedStop(
      GoalRepository.Goal goal,
      java.util.function.Supplier<GoalRepository.StopRequest> lookup,
      boolean stopProven) {
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
    while (deadline - System.nanoTime() > 0 && !Thread.currentThread().isInterrupted()) {
      try {
        var pending = lookup.get();
        if (pending == null || pending.result() != null) return;
        if (stopProven
            || ((pending.runId() == null
                    || TERMINAL_RUN_STATES.contains(observedRun(goal.projectId(), pending)))
                && stopReady(goal, pending))) {
          finishStop(goal.projectId(), goal.id(), UUID.fromString(pending.id()), pending);
          return;
        }
      } catch (RuntimeException failure) {
        if (!(failure instanceof IllegalStateException) && !GoalRepository.stopBusy(failure)) {
          logDeferredStop(goal, failure);
          return;
        }
      }
      try {
        Thread.sleep(50);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  private static void logDeferredStop(GoalRepository.Goal goal, RuntimeException failure) {
    org.slf4j.LoggerFactory.getLogger(GoalLoopService.class)
        .warn(
            "Goal stop finalization deferred for Goal {} ({})",
            goal.id(),
            failure.getClass().getSimpleName());
  }

  private GoalStop.Result finishStop(
      String project, String id, UUID requestId, GoalRepository.StopRequest saved) {
    var cancelled =
        goals.finishStop(
            project,
            id,
            saved,
            goal -> {
              if (stages != null) stages.cancelled(goal);
            });
    if (cancelled == null) return stopStatus(project, id, requestId);
    goals.delegations().releaseClosure(id);
    events.publish(cancelled);
    return stopResult(
        project,
        new GoalRepository.StopRequest(
            saved.id(),
            saved.generation(),
            saved.session(),
            saved.runId(),
            "CANCELLED",
            cancelled.status(),
            false),
        null);
  }

  public GoalStop.Result stopStatus(String project, String id, UUID requestId) {
    try {
      var goal = goals.stopRead(() -> goals.get(project, id));
      gateway.validate(goal);
      var saved = goals.stopRead(() -> goals.stopRequest(project, id, requestId.toString()));
      if (saved != null) return stopResult(project, saved, null);
      return unconfirmed(requestId.toString(), null, goal.status(), "receipt_unavailable");
    } catch (RuntimeException failure) {
      GoalRepository.propagateUnlessStopBusy(failure);
      return unconfirmed(requestId.toString(), null, null, "database_busy");
    }
  }

  private GoalStop.Result readStopAfterBusy(
      String project, String id, String request, GoalStop.Target expected) {
    var observed = stopStatus(project, id, UUID.fromString(request));
    if ("ACCEPTED".equals(observed.acceptance()))
      return expected == null || expected.equals(observed.target())
          ? observed
          : rejectedStop(request, expected, observed.savedGoalState());
    return unconfirmed(request, expected, observed.savedGoalState(), "database_busy");
  }

  private static GoalStop.Result rejectedStop(
      String request, GoalStop.Target target, String goalState) {
    return new GoalStop.Result(
        request,
        target,
        "REJECTED",
        goalState,
        null,
        "UNKNOWN",
        "UNKNOWN",
        "goal_or_request_changed");
  }

  private static GoalStop.Result unconfirmed(
      String request, GoalStop.Target target, String goalState, String diagnostic) {
    return new GoalStop.Result(
        request, target, "UNCONFIRMED", goalState, null, "UNKNOWN", "UNKNOWN", diagnostic);
  }

  private String observedRun(String project, GoalRepository.StopRequest saved) {
    if (saved.runId() == null) return "NO_RUN";
    try {
      return gateway.stopRunState(project, saved.session(), saved.runId());
    } catch (RuntimeException unavailable) {
      return "UNKNOWN";
    }
  }

  private GoalStop.Result stopResult(
      String project, GoalRepository.StopRequest saved, String diagnostic) {
    return new GoalStop.Result(
        saved.id(),
        new GoalStop.Target(saved.generation(), saved.runId()),
        "ACCEPTED",
        saved.goalState(),
        saved.result(),
        observedRun(project, saved),
        "UNKNOWN",
        diagnostic == null && saved.result() == null ? "reconciliation_required" : diagnostic);
  }

  /** 目標の達成管理に関する次を処理する。 */
  private synchronized void next(GoalRepository.Claim claim) {
    next(claim, null);
  }

  /** 目標の達成管理に関する次を処理する。 */
  private synchronized void next(
      GoalRepository.Claim claim, Consumer<AgentRunContext> preparation) {
    if (!goals.active(claim)) return;
    var goal = goals.get(claim.goal().projectId(), claim.goal().id());
    if (goal.attempts() > 0 && goals.delegations().selected(goal.id())) {
      stop(claim, "BLOCKED", "delegation_reevaluation_required");
      return;
    }
    var stageManagement = stages;
    GoalStageService.Selection selection =
        stageManagement == null ? null : stageManagement.select(goal);
    if (selection != null && !selection.blocker().isBlank()) {
      stop(claim, "BLOCKED", selection.blocker());
      return;
    }
    if (selection != null
        && stages.enabled(goal)
        && selection.allVerified()
        && !goals.delegations().pending(goal.id())) {
      var finalVerification = verifyGoal.apply(goal);
      if (finalVerification.satisfied()) {
        stop(claim, "COMPLETED", finalVerification.reason());
        return;
      }
    }
    if (goal.maxTotalTokens() > 0 && goal.pendingLlmCalls() > 0) {
      stop(claim, "BLOCKED", "token_usage_unknown");
      return;
    }
    if (goals.tokenExhausted(claim)) {
      stop(
          claim,
          "BLOCKED",
          goal.tokenUsageUnknown() ? "token_usage_unknown" : "token_budget_exhausted");
      return;
    }
    if (goal.attempts() >= goal.maxRuns() || goal.llmCallsUsed() >= goal.maxLlmCalls()) {
      stop(claim, "BLOCKED", "budget_exhausted");
      return;
    }
    boolean repairing =
        goals.attempts(goal.projectId(), goal.id()).stream()
            .reduce((a, b) -> b)
            .map(a -> a.status().equals("UNVERIFIED"))
            .orElse(false);
    if (!goals.completionPhase(claim, repairing ? "REPAIRING" : "RUNNING")) return;
    String run =
        goals.atomic(() -> {
          String admitted = goals.beginAttempt(claim);
          if (stageManagement != null && selection != null && selection.stage() != null)
            stageManagement.begin(claim, admitted, selection.stage());
          return admitted;
        });
    events.publish(
        goals.get(goal.projectId(), goal.id()), goals.completionPhase(goal.projectId(), goal.id()));
    try {
      if (preparation != null)
        preparation.accept(
            new AgentRunContext(
                run,
                goal.sessionId(),
                java.nio.file.Path.of(goal.projectRoot()),
                goal.projectId(),
                AgentRunContext.RequestSource.WEB));
      gateway.dispatch(
          claim,
          run,
          outcome -> {
            try {
              completed(claim, run, outcome);
            } catch (RuntimeException failure) {
              GoalRepository.propagateUnlessStopBusy(failure);
              // A persistence failure is not a second Run outcome. Preserve the saved state for
              // explicit reconciliation instead of allowing the gateway to deliver a failed
              // outcome.
              stopContention(claim);
            } finally {
              settleStopAfterCallback(claim, run);
            }
          });
    } catch (RuntimeException error) {
      if (GoalRepository.stopBusy(error)) stopContention(claim);
      else {
        try {
          stopAttempt(claim, run, "FAILED", "FAILED", "admission_failed");
        } catch (RuntimeException failure) {
          GoalRepository.propagateUnlessStopBusy(failure);
          stopContention(claim);
        }
      }
    }
  }

  /** 目標の達成管理に関する完了を処理する。 */
  private synchronized void completed(GoalRepository.Claim claim, String run, Outcome outcome) {
    if (!goals.stopRead(() -> goals.active(claim, run))) return;
    var result = outcome.result();
    if (result.status() == ChatExecutionResult.Status.CANCELLED
        || Thread.currentThread().isInterrupted()) {
      stopAttempt(claim, run, "CANCELLED", "PAUSED", "run_cancelled");
      return;
    }
    var current = goals.get(claim.goal().projectId(), claim.goal().id());
    if (goals.delegations().pending(current.id())
        && !"permission_required".equals(outcome.stopReason())) {
      stopAttempt(claim, run, "BLOCKED", "BLOCKED", "delegation_reconciliation_required");
      return;
    }
    if (current.maxTotalTokens() > 0
        && (current.pendingLlmCalls() > 0
            || current.tokenUsageUnknown()
            || current.totalTokens() > current.maxTotalTokens())) {
      String reason =
          current.pendingLlmCalls() > 0 || current.tokenUsageUnknown()
              ? "token_usage_unknown"
              : "token_budget_exhausted";
      stopAttempt(claim, run, "BLOCKED", "BLOCKED", reason);
      return;
    }
    boolean controlledBudgetEnd =
        current.completion() != null
            && (outcome.stopReason().equals("repair_reserve_reached")
                || result.stopCode().equals("llm_call_budget_exceeded"));
    if (!result.success() && !controlledBudgetEnd) {
      if (goals.tokenExhausted(claim)) {
        var goal = goals.get(claim.goal().projectId(), claim.goal().id());
        String reason = goal.tokenUsageUnknown() ? "token_usage_unknown" : "token_budget_exhausted";
        stopAttempt(claim, run, "BLOCKED", "BLOCKED", reason);
        return;
      }
      String state =
          switch (outcome.stopReason()) {
            case "permission_required" -> "WAITING_APPROVAL";
            case "policy_denied" -> "BLOCKED";
            default -> goals.remainingLlm(claim) == 0 ? "BLOCKED" : "FAILED";
          };
      String reason = outcome.stopReason().isBlank() ? "execution_stopped" : outcome.stopReason();
      stopAttempt(claim, run, state, state, reason);
      return;
    }
    try {
      gateway.validate(claim.goal());
    } catch (RuntimeException error) {
      stopAttempt(claim, run, "BLOCKED", "BLOCKED", "owner_unavailable");
      return;
    }
    if (!goals.completionPhase(claim, "VERIFYING")) return;
    events.publish(goals.get(claim.goal().projectId(), claim.goal().id()), "VERIFYING");
    var stageManagement = stages;
    if (stageManagement != null) {
      var stageVerification = stageManagement.verifyRun(current, run);
      if (stageVerification != null) {
        boolean recorded =
            goals.atomic(() -> {
              if (!stageManagement.finish(claim, run, stageVerification)) return false;
              goals.recordAttempt(
                  claim,
                  run,
                  stageVerification.result() == GoalStageVerifier.Result.VERIFIED
                      ? "VERIFIED"
                      : "UNVERIFIED",
                  stageVerification.reason());
              return true;
            });
        if (!recorded) return;
        if (stageVerification.result() == GoalStageVerifier.Result.UNSATISFIED) {
          try {
            stages.applyProposal(claim, run);
          } catch (IllegalArgumentException | IllegalStateException invalid) {
            stop(claim, "BLOCKED", "stage_plan_rejected");
            return;
          }
        }
        if (stageVerification.result() != GoalStageVerifier.Result.VERIFIED
            && stageVerification.result() != GoalStageVerifier.Result.UNSATISFIED) {
          stop(claim, "BLOCKED", stageVerification.reason());
          return;
        }
        next(claim);
        return;
      }
    }
    var verifiedGoal = goals.get(claim.goal().projectId(), claim.goal().id());
    var verification = verifyGoal.apply(verifiedGoal);
    // Final Goal repair Runs have no Stage Attempt, but must preserve every Stage contract too.
    if (stageManagement != null && !stageManagement.allVerified(verifiedGoal)) {
      stopAttempt(claim, run, "UNVERIFIED", "BLOCKED", "stage_evidence_stale");
      return;
    }
    if (verification.satisfied()) {
      stopAttempt(claim, run, "VERIFIED", "COMPLETED", verification.reason());
      return;
    }
    if (!GoalRepairDiagnosis.of(verification.reason()).repairable()) {
      stopAttempt(claim, run, "UNVERIFIED", "BLOCKED", verification.reason());
      return;
    }
    recordAttempt(claim, run, "UNVERIFIED", verification.reason());
    if (controlledBudgetEnd && !outcome.stopReason().equals("repair_reserve_reached")) {
      stop(claim, "BLOCKED", "budget_exhausted");
      return;
    }
    next(claim);
  }

  /** 実行中の処理を停止する。 */
  private void stop(GoalRepository.Claim claim, String state, String reason) {
    if (goals.active(claim)) {
      goals.delegations().close(claim.goal());
      events.publish(goals.stop(claim, state, reason));
    }
  }

  private void stopAttempt(
      GoalRepository.Claim claim, String run, String attemptState, String state, String reason) {
    if (!goals.active(claim, run)) return;
    goals.delegations().close(claim.goal());
    events.publish(
        goals.stop(
            claim,
            state,
            reason,
            () -> {
              if (stages != null) stages.interrupted(claim, run, reason);
              goals.recordAttempt(claim, run, attemptState, reason);
            }));
  }

  private void stopContention(GoalRepository.Claim claim) {
    org.slf4j.LoggerFactory.getLogger(GoalLoopService.class)
        .warn(
            "Goal {} outcome persistence busy; inspect saved state before resuming",
            claim.goal().id());
  }

  /** 後から経緯や使用量を確認できるよう、試行を記録する。 */
  private void recordAttempt(GoalRepository.Claim claim, String run, String state, String reason) {
    goals.atomic(() -> {
      if (stages != null) stages.interrupted(claim, run, reason);
      goals.recordAttempt(claim, run, state, reason);
      return null;
    });
  }

  @Override
  public dev.mikoto2000.rei.secretary.SecretaryGoalRuntime.Goal describe(
      String project, String id) {
    var goal = goals.get(project, id);
    gateway.validate(goal);
    var observed = progress(project, id);
    if (java.util.Set.of("COMPLETED", "CANCELLED", "FAILED", "BLOCKED", "PAUSED")
        .contains(goal.status())) gateway.secretaryGuard(project, id, null);
    String fingerprint =
        goals.secretaryDefinitionFingerprint(
            goal, observed.stageProgress() == null ? 0 : observed.stageProgress().planVersion());
    return new dev.mikoto2000.rei.secretary.SecretaryGoalRuntime.Goal(
        id,
        goal.sessionId(),
        fingerprint,
        goal.status(),
        Math.max(0, goal.maxRuns() - goal.attempts()),
        Math.max(0, goal.maxLlmCalls() - goal.llmCallsUsed()),
        goal.llmCallsUsed(),
        goal.attempts(),
        goal.currentRunId(),
        goal.status().equals("COMPLETED")
            && observed.verification().satisfied()
            && observed.conditions().stream().allMatch(c -> !c.required() || c.satisfied()),
        goal.reason());
  }

  @Override
  public synchronized void start(String project, String id, String fingerprint) {
    if (!describe(project, id).fingerprint().equals(fingerprint))
      throw new IllegalStateException("Goal definition changed");
    run(project, id);
  }

  @Override
  public void stop(String project, String id, boolean cancel) {
    stopRun(project, id, cancel);
  }

  @Override
  public synchronized void start(
      String project, String id, String fingerprint, java.util.function.BooleanSupplier admission) {
    if (!admission.getAsBoolean()) throw new IllegalStateException("Secretary admission revoked");
    if (!describe(project, id).fingerprint().equals(fingerprint))
      throw new IllegalStateException("Goal definition changed");
    gateway.secretaryGuard(project, id, admission);
    run(project, id);
  }

  @Override
  public String stopRun(String project, String id, boolean cancel) {
    var target = goals.stopTarget(project, id);
    var before = goals.get(project, id);
    gateway.validate(before);
    if (cancel && !java.util.Set.of("COMPLETED", "CANCELLED").contains(before.status())) {
      var result = requestStop(project, id, UUID.randomUUID(), target);
      if (!"ACCEPTED".equals(result.acceptance()))
        throw new IllegalStateException("Goal stop unconfirmed: " + result.requestId());
    } else if (target.runId() != null) gateway.cancel(before, target.runId());
    return target.runId();
  }

  @Override
  public boolean stopConfirmed(String project, String id, String run) {
    var target = goals.stopTarget(project, id);
    var goal = goals.get(project, id);
    gateway.validate(goal);
    if ("CANCELLED".equals(goal.status())) return Objects.equals(run, goal.currentRunId());
    if (!Objects.equals(run, target.runId())) return false;
    var request = goals.pendingStopId(project, id, target);
    return request != null
        && "CANCELLED"
            .equals(requestStop(project, id, UUID.fromString(request), target).requestResult());
  }
}
