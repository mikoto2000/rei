package dev.mikoto2000.rei.workflow;

import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.core.project.ProjectService;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Workflow の承認済み定義を実行し、状態・結果・チェックポイントを保存する。 */
@Service
public final class WorkflowExecutionService {
  private final WorkflowDefinitionRepository definitions;
  private final WorkflowRunRepository runs;
  private final WorkflowHost host;
  private final Clock clock;
  private final ProjectService projects;

  /** 依存を接続する。 */
  @Autowired
  public WorkflowExecutionService(
      WorkflowDefinitionRepository definitions,
      WorkflowRunRepository runs,
      WorkflowHost host,
      Clock clock,
      ProjectService projects) {
    this.definitions = definitions;
    this.runs = runs;
    this.host = host;
    this.clock = clock;
    this.projects = projects;
  }

  /** 検証済みの定義案を保存する。 */
  public WorkflowDefinition createDefinition(
      String projectId, String sessionId, String source, String createdBy) {
    var plan = validateSource(source);
    return definitions.create(projectId, sessionId, plan.title(), source, createdBy);
  }

  /** LLM の提案を受け取り、検証結果を付けて定義案として保存する。 */
  public WorkflowDefinition propose(
      String projectId, String sessionId, String purpose, String createdBy) {
    String source;
    try {
      source = host.generateProposal(purpose, String.valueOf(host.availableAgents()), String.valueOf(host.availableTeams()));
    } catch (RuntimeException unavailable) {
      throw new WorkflowException("LLM_UNAVAILABLE", unavailable.getMessage());
    }
    var validation = WorkflowPlanValidator.validate(source);
    if (validation instanceof WorkflowPlanValidator.Invalid invalid) {
      var message =
          invalid.diagnostics().stream()
              .map(diagnostic -> diagnostic.path() + " " + diagnostic.message())
              .reduce("", (left, right) -> left.isBlank() ? right : left + "; " + right);
      throw new WorkflowException("INVALID_PROPOSAL", message);
    }
    var plan = ((WorkflowPlanValidator.Valid) validation).plan();
    return definitions.create(projectId, sessionId, plan.title(), source, createdBy);
  }

  /** 定義案一覧を返す。 */
  public List<WorkflowDefinition> listDefinitions(String projectId, String sessionId) {
    return definitions.list(projectId, sessionId);
  }

  /** 定義案を承認する。 */
  public WorkflowDefinition approve(String id, String approvedBy) {
    var definition = definitions.get(id).orElseThrow(() -> new WorkflowException("DEFINITION_NOT_FOUND", id));
    validateSource(definition.sourceJson());
    return definitions.approve(id, approvedBy);
  }

  /** 定義案を却下する。 */
  public WorkflowDefinition reject(String id, String rejectedBy) {
    definitions.get(id).orElseThrow(() -> new WorkflowException("DEFINITION_NOT_FOUND", id));
    return definitions.reject(id, rejectedBy);
  }

  /** 承認済み定義を実行する。 */
  public WorkflowRun run(String definitionId, String sessionId) {
    var definition = definitions.get(definitionId).orElseThrow(() -> new WorkflowException("DEFINITION_NOT_FOUND", definitionId));
    if (!WorkflowDefinition.APPROVED.equals(definition.status()))
      throw new WorkflowException("DEFINITION_NOT_APPROVED", definition.status());
    var plan = validateSource(definition.sourceJson());
    validateAssignees(definition.projectId(), plan);
    var project = requireProject(definition.projectId());
    var ownerRunId = "workflow-" + UUID.randomUUID();
    var run = runs.create(definition, plan.title(), ownerRunId, String.valueOf(definition.sourceJson().hashCode()));
    runs.updateStatus(run.id(), WorkflowRun.Status.RUNNING, ownerRunId, null, 0, false);
    return execute(run.id(), sessionId == null ? definition.sessionId() : sessionId);
  }

  /** 実行 ID の現在の状態を返す。 */
  public WorkflowRun getRun(String id) {
    return runs.get(id).orElseThrow(() -> new WorkflowException("RUN_NOT_FOUND", id));
  }

  /** 実行を一覧にする。 */
  public List<WorkflowRun> listRuns(String projectId, String sessionId) {
    return runs.list(projectId, sessionId);
  }

  /** 失敗した工程を再試行し、チェックポイントから後続を再開する。 */
  public WorkflowRun retry(String id) {
    var run = getRun(id);
    if (run.steps().stream().noneMatch(step -> "FAILED".equals(step.state()) || "NOT_RUN".equals(step.state())))
      throw new WorkflowException("NO_FAILED_STEP", "Retry requires a failed step");
    runs.updateStatus(run.id(), WorkflowRun.Status.RUNNING, run.runId(), run.checkpointJson(), run.attemptCount() + 1, false);
    return execute(run.id(), run.sessionId());
  }

  /** 実行を停止する。 */
  public WorkflowRun cancel(String id) {
    var run = getRun(id);
    if (isTerminal(run.status())) return run;
    runs.updateStatus(run.id(), WorkflowRun.Status.CANCELLED, run.runId(), run.checkpointJson(), run.attemptCount(), true);
    return getRun(id);
  }

  private WorkflowRun execute(String id, String sessionId) {
    var run = getRun(id);
    var plan = validateSource(run.sourceJson());
    var definition = definitions.get(run.definitionId()).orElseThrow(() -> new WorkflowException("DEFINITION_NOT_FOUND", run.definitionId()));
    var project = requireProject(definition.projectId());
    var scheduler = new WorkflowScheduler(plan);
    restoreCheckpoint(run, scheduler);
    try {
      if (run.status().equals(WorkflowRun.Status.CANCELLED.name())) return run;
      while (true) {
        var ready = scheduler.readySteps();
        if (ready.isEmpty()) break;
        var claimed = new ArrayList<String>();
        var limit = Math.min(2, ready.stream().mapToInt(stepId -> concurrency(plan, stepId)).max().orElse(1));
        for (int i = 0; i < limit; i++) {
          var next = scheduler.claimNext();
          if (next == null) break;
          if (!conditionAllows(plan, next, scheduler)) {
            scheduler.skip(next);
            runs.saveStep(run.id(), new WorkflowRun.StepResult(next, "NOT_RUN", null, null, null, "CONDITION_FALSE", 0, clock.instant(), clock.instant(), null, null));
            continue;
          }
          claimed.add(next);
        }
        if (claimed.isEmpty()) continue;
        var outcomes = new ArrayList<StepOutcome>();
        for (var stepId : claimed) outcomes.add(executeStep(run, project, plan, stepId, scheduler, sessionId));
        boolean failed = false;
        for (var outcome : outcomes) {
          scheduler.complete(outcome.stepId(), outcome.success() ? WorkflowScheduler.Outcome.SUCCEEDED : WorkflowScheduler.Outcome.FAILED);
          if (!outcome.success()) failed = true;
        }
        if (failed) {
          markRemainingNotRun(run, plan, scheduler);
          break;
        }
      }
      var status = scheduler.status();
      var overall = switch (status) {
        case SUCCEEDED -> WorkflowRun.Status.SUCCEEDED;
        case FAILED -> WorkflowRun.Status.FAILED;
        case CANCELLED -> WorkflowRun.Status.CANCELLED;
        case RUNNING -> WorkflowRun.Status.FAILED;
      };
      runs.updateStatus(run.id(), overall, run.runId(), checkpointJson(plan, scheduler), run.attemptCount(), true);
      return getRun(run.id());
    } catch (RuntimeException error) {
      if (!isTerminal(run.status()))
        runs.updateStatus(run.id(), WorkflowRun.Status.FAILED, run.runId(), run.checkpointJson(), run.attemptCount(), true);
      return getRun(run.id());
    }
  }

  private StepOutcome executeStep(
      WorkflowRun run, ProjectContext project, WorkflowPlan plan, String stepId, WorkflowScheduler scheduler, String sessionId) {
    var step = plan.steps().stream().filter(candidate -> candidate.id().equals(stepId)).findFirst().orElseThrow();
    int maxAttempts = step.retry() == null ? 1 : step.retry().maxAttempts();
    var started = clock.instant();
    var previous = run.steps().stream().filter(item -> item.stepId().equals(stepId)).findFirst().orElse(null);
    int attempts = (previous == null ? 0 : previous.attempts()) + 1;
    if (attempts > maxAttempts) attempts = maxAttempts;
    var assignee = step.assignee();
    for (int attempt = attempts; attempt <= maxAttempts; attempt++) {
      var result =
          host.execute(
              project.id(),
              project.root(),
              sessionId == null ? "" : sessionId,
              assignee == null ? null : assignee.kind().name().toLowerCase(),
              assignee == null ? step.id() : assignee.label(),
              taskFor(step, run),
              null);
      if (result.success()) {
        runs.saveStep(
            run.id(),
            new WorkflowRun.StepResult(
                stepId,
                "SUCCEEDED",
                assignee == null ? null : assignee.kind().name().toLowerCase(),
                assignee == null ? null : assignee.label(),
                result.output(),
                result.detail(),
                attempt,
                started,
                clock.instant(),
                null,
                null));
        if (step.checkpoint())
          runs.updateStatus(run.id(), WorkflowRun.Status.RUNNING, run.runId(), checkpointJson(plan, scheduler), run.attemptCount(), false);
        return new StepOutcome(stepId, true);
      }
      if (attempt == maxAttempts) {
        runs.saveStep(
            run.id(),
            new WorkflowRun.StepResult(
                stepId,
                "FAILED",
                assignee == null ? null : assignee.kind().name().toLowerCase(),
                assignee == null ? null : assignee.label(),
                result.output(),
                result.detail(),
                attempt,
                started,
                clock.instant(),
                null,
                null));
        return new StepOutcome(stepId, false);
      }
    }
    return new StepOutcome(stepId, false);
  }

  private boolean conditionAllows(WorkflowPlan plan, String stepId, WorkflowScheduler scheduler) {
    var step = plan.steps().stream().filter(candidate -> candidate.id().equals(stepId)).findFirst().orElseThrow();
    if (step.condition() == null || "always".equals(step.condition().type())) return true;
    var target = step.condition().stepId();
    if (target == null) target = step.dependsOn().size() == 1 ? step.dependsOn().getFirst() : null;
    if (target == null) return true;
    var state = scheduler.state(target);
    if (step.condition().type().contains("failed")) return state == WorkflowStepState.FAILED;
    if (step.condition().type().contains("succeeded")) return state == WorkflowStepState.SUCCEEDED;
    return true;
  }

  private String checkpointJson(WorkflowPlan plan, WorkflowScheduler scheduler) {
    var result = new StringBuilder();
    for (var step : plan.steps()) {
      if (result.length() > 0) result.append(",");
      result.append(step.id()).append("=").append(scheduler.state(step.id()).name());
    }
    return result.toString();
  }

  private void restoreCheckpoint(WorkflowRun run, WorkflowScheduler scheduler) {
    if (run.checkpointJson() == null || run.checkpointJson().isBlank()) return;
    for (var part : run.checkpointJson().split(",")) {
      var pair = part.split("=", 2);
      if (pair.length == 2 && "SUCCEEDED".equals(pair[1])) scheduler.restoreSucceeded(pair[0]);
    }
  }

  private void markRemainingNotRun(WorkflowRun run, WorkflowPlan plan, WorkflowScheduler scheduler) {
    for (var step : plan.steps()) {
      if (scheduler.state(step.id()) == WorkflowStepState.NOT_RUN) {
        var persisted = run.steps().stream().filter(item -> item.stepId().equals(step.id())).findFirst().orElse(null);
        if (persisted == null || !"NOT_RUN".equals(persisted.state()))
          runs.saveStep(run.id(), new WorkflowRun.StepResult(step.id(), "NOT_RUN", null, null, null, "DEPENDENCY_STOPPED", 0, null, null, null, null));
      }
    }
  }

  private int concurrency(WorkflowPlan plan, String stepId) {
    return plan.steps().stream()
        .filter(step -> step.id().equals(stepId))
        .map(WorkflowPlan.Step::maxConcurrency)
        .filter(java.util.Objects::nonNull)
        .findFirst()
        .orElse(1);
  }

  private String taskFor(WorkflowPlan.Step step, WorkflowRun run) {
    var input = new StringBuilder(step.title()).append(": ").append(step.description());
    if (run.checkpointJson() != null && !run.checkpointJson().isBlank())
      input.append("\n前回のチェックポイント: ").append(run.checkpointJson());
    return input.toString();
  }

  private boolean isTerminal(String status) {
    return "SUCCEEDED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
  }

  private void validateAssignees(String projectId, WorkflowPlan plan) {
    for (var step : plan.steps()) {
      var assignee = step.assignee();
      if (assignee == null) continue;
      if (assignee.kind() == WorkflowPlan.Assignee.Kind.TEAM && !host.teamExists(projectId, assignee.label()))
        throw new WorkflowException("ASSIGNEE_UNKNOWN", "Team not found: " + assignee.label());
      if (assignee.kind() == WorkflowPlan.Assignee.Kind.AGENT && !host.agentExists(assignee.label()))
        throw new WorkflowException("ASSIGNEE_UNKNOWN", "Agent not found: " + assignee.label());
    }
  }

  private WorkflowPlan validateSource(String source) {
    var validation = WorkflowPlanValidator.validate(source);
    if (validation instanceof WorkflowPlanValidator.Valid valid) return valid.plan();
    throw new WorkflowException("INVALID_DEFINITION", "Workflow definition is not valid");
  }

  private ProjectContext requireProject(String projectId) {
    return projects.workflowProject(projectId).orElseThrow(() -> new WorkflowException("PROJECT_NOT_FOUND", projectId));
  }

  private record StepOutcome(String stepId, boolean success) {}
}
