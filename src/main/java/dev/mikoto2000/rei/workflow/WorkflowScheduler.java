package dev.mikoto2000.rei.workflow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 検証済み手順書の依存関係に従って次の工程を決める。
 *
 * <p>実行するとエージェントや Team の登録には接続せず、状態だけを管理する。工程は工程 ID の昇順で 1 件ずつ
 * 返す。
 */
public final class WorkflowScheduler {
  private final WorkflowPlan plan;
  private final Map<String, WorkflowPlan.Step> steps;
  private final Map<String, WorkflowStepState> states = new LinkedHashMap<>();

  /** 検証済み手順書から初期状態を作成する。 */
  public WorkflowScheduler(WorkflowPlan plan) {
    if (plan == null || plan.steps().isEmpty())
      throw new IllegalArgumentException("Workflow plan with steps is required");
    this.plan = plan;
    var stepMap = new LinkedHashMap<String, WorkflowPlan.Step>();
    for (var step : plan.steps()) {
      if (stepMap.putIfAbsent(step.id(), step) != null)
        throw new IllegalArgumentException("Duplicate step id: " + step.id());
      states.put(step.id(), WorkflowStepState.PENDING);
    }
    this.steps = Collections.unmodifiableMap(stepMap);
    for (var step : plan.steps())
      for (var dependency : step.dependsOn())
        if (!stepMap.containsKey(dependency))
          throw new IllegalArgumentException("Unknown dependency: " + dependency);
    promoteReady();
  }

  /** 工程 ID の昇順で、実行可能な工程を返す。 */
  public List<String> readySteps() {
    return states.entrySet().stream()
        .filter(entry -> entry.getValue() == WorkflowStepState.READY)
        .map(Map.Entry::getKey)
        .sorted()
        .toList();
  }

  /** 実行可能な工程を 1 件だけ引き受け、実行中に移す。 */
  public String claimNext() {
    var ready = readySteps();
    if (ready.isEmpty()) return null;
    var next = ready.getFirst();
    states.put(next, WorkflowStepState.RUNNING);
    return next;
  }

  /** 実行中の工程に結果を記録し、後続の工程を更新する。 */
  public void complete(String stepId, Outcome outcome) {
    requireState(stepId, WorkflowStepState.RUNNING);
    if (outcome == null) throw new IllegalArgumentException("Outcome is required");
    switch (outcome) {
      case SUCCEEDED -> {
        states.put(stepId, WorkflowStepState.SUCCEEDED);
        promoteReady();
      }
      case FAILED -> {
        states.put(stepId, WorkflowStepState.FAILED);
        markRemainingNotRun();
      }
      case CANCELLED -> {
        states.put(stepId, WorkflowStepState.CANCELLED);
        markRemainingNotRun();
      }
      case NOT_RUN -> throw new IllegalArgumentException("NOT_RUN is not an execution outcome");
    }
  }

  /** チェックポイントから成功済み工程を復元し、後続を準備する。 */
  public void restoreSucceeded(String stepId) {
    if (!states.containsKey(stepId)) throw new IllegalArgumentException("Unknown step: " + stepId);
    states.put(stepId, WorkflowStepState.SUCCEEDED);
    promoteReady();
  }

  /** 工程 ID が存在するかを返す。 */
  public boolean has(String stepId) {
    return states.containsKey(stepId);
  }

  /** チェックポイントの成功済み工程を記録する。 */
  public void recordSucceeded(String stepId) {
    if (!states.containsKey(stepId)) throw new IllegalArgumentException("Unknown step: " + stepId);
    states.put(stepId, WorkflowStepState.SUCCEEDED);
    promoteReady();
  }

  /** 未完了の工程があるかを返す。 */
  public boolean hasPending() {
    return states.values().stream()
        .anyMatch(state -> state == WorkflowStepState.PENDING || state == WorkflowStepState.READY);
  }

  /** 工程を実行しない状態にする。 */
  public void skip(String stepId) {
    if (!states.containsKey(stepId)) throw new IllegalArgumentException("Unknown step: " + stepId);
    states.put(stepId, WorkflowStepState.NOT_RUN);
  }

  /** 実行中の工程を停止済みにし、残りを実行しない状態にする。 */
  public void cancel(String stepId) {
    requireState(stepId, WorkflowStepState.RUNNING);
    states.put(stepId, WorkflowStepState.CANCELLED);
    markRemainingNotRun();
  }

  /** 未完了の工程をすべて実行しない状態にする。 */
  public void cancelAll() {
    markRemainingNotRun();
  }

  /** 工程 ID の状態を返す。 */
  public WorkflowStepState state(String stepId) {
    var state = states.get(stepId);
    if (state == null) throw new IllegalArgumentException("Unknown step: " + stepId);
    return state;
  }

  /** 工程 ID の昇順で現在の状態一覧を返す。 */
  public Map<String, WorkflowStepState> states() {
    var sorted = new LinkedHashMap<String, WorkflowStepState>();
    states.keySet().stream().sorted().forEach(id -> sorted.put(id, states.get(id)));
    return Collections.unmodifiableMap(sorted);
  }

  /** 手順書全体の状態。 */
  public Status status() {
    if (states.containsValue(WorkflowStepState.FAILED)) return Status.FAILED;
    if (states.containsValue(WorkflowStepState.CANCELLED)) return Status.CANCELLED;
    if (states.values().stream().allMatch(state -> state == WorkflowStepState.SUCCEEDED))
      return Status.SUCCEEDED;
    if (states.values().stream().anyMatch(state -> state == WorkflowStepState.NOT_RUN))
      return Status.CANCELLED;
    return Status.RUNNING;
  }

  /** 手順書全体の状態。 */
  public enum Status {
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED
  }

  /** 工程の実行結果。 */
  public enum Outcome {
    SUCCEEDED,
    FAILED,
    CANCELLED,
    NOT_RUN
  }

  private void promoteReady() {
    for (var entry : states.entrySet()) {
      if (entry.getValue() != WorkflowStepState.PENDING) continue;
      var step = steps.get(entry.getKey());
      if (step.dependsOn().stream().allMatch(dependency -> states.get(dependency) == WorkflowStepState.SUCCEEDED))
        states.put(entry.getKey(), WorkflowStepState.READY);
    }
  }

  private void markRemainingNotRun() {
    for (var entry : states.entrySet())
      if (entry.getValue() == WorkflowStepState.PENDING || entry.getValue() == WorkflowStepState.READY)
        states.put(entry.getKey(), WorkflowStepState.NOT_RUN);
  }

  private void requireState(String stepId, WorkflowStepState expected) {
    var state = states.get(stepId);
    if (state == null) throw new IllegalArgumentException("Unknown step: " + stepId);
    if (state != expected) throw new IllegalStateException("Step " + stepId + " is " + state);
  }

  /** 検証済み手順書の工程一覧を返す。 */
  public List<WorkflowPlan.Step> steps() {
    return new ArrayList<>(plan.steps());
  }
}
