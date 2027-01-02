package dev.mikoto2000.rei.web;

import dev.mikoto2000.rei.workflow.WorkflowDefinition;
import dev.mikoto2000.rei.workflow.WorkflowException;
import dev.mikoto2000.rei.workflow.WorkflowExecutionService;
import dev.mikoto2000.rei.workflow.WorkflowRun;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Workflow の定義案・承認・実行・状態確認を Web API で提供する。 */
@RestController
@ConditionalOnProperty(name = "rei.web.enabled", havingValue = "true")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RequestMapping("/api/v1/workflows")
public final class WorkflowController {
  private final WorkflowExecutionService workflows;

  /** 指定されたサービスを受け付ける。 */
  public WorkflowController(WorkflowExecutionService workflows) {
    this.workflows = workflows;
  }

  /** 定義案の作成・LLM 提案の要求。 */
  public record ProposeRequest(
      String projectId, String sessionId, String purpose, String sourceJson, String createdBy)
      implements StrictApiRequest {}

  /** 承認・却下の要求。 */
  public record DecisionRequest(String by) implements StrictApiRequest {}

  /** 実行の要求。 */
  public record RunRequest(String sessionId) implements StrictApiRequest {}

  /** プロジェクトと会話の定義案一覧。 */
  @GetMapping("/definitions")
  public List<WorkflowDefinition> definitions(
      @org.springframework.web.bind.annotation.RequestParam String projectId,
      @org.springframework.web.bind.annotation.RequestParam(required = false) String sessionId) {
    return workflows.listDefinitions(projectId, sessionId);
  }

  /** 定義案または手動入力を保存する。 */
  @PostMapping("/definitions")
  public WorkflowDefinition propose(@RequestBody ProposeRequest request) {
    if (request == null || request.projectId() == null || request.projectId().isBlank())
      throw new WorkflowException("INVALID_REQUEST", "projectId is required");
    if (request.sourceJson() != null && !request.sourceJson().isBlank())
      return workflows.createDefinition(
          request.projectId(), request.sessionId(), request.sourceJson(),
          request.createdBy() == null ? "user" : request.createdBy());
    if (request.purpose() == null || request.purpose().isBlank())
      throw new WorkflowException("INVALID_REQUEST", "purpose or sourceJson is required");
    return workflows.propose(
        request.projectId(), request.sessionId(), request.purpose(),
        request.createdBy() == null ? "llm" : request.createdBy());
  }

  /** 定義案を承認する。 */
  @PostMapping("/definitions/{id}/approve")
  public WorkflowDefinition approve(@PathVariable String id, @RequestBody(required = false) DecisionRequest request) {
    return workflows.approve(id, request == null || request.by() == null ? "user" : request.by());
  }

  /** 定義案を却下する。 */
  @PostMapping("/definitions/{id}/reject")
  public WorkflowDefinition reject(@PathVariable String id, @RequestBody(required = false) DecisionRequest request) {
    return workflows.reject(id, request == null || request.by() == null ? "user" : request.by());
  }

  /** 承認済み定義を実行する。 */
  @PostMapping("/definitions/{id}/run")
  public WorkflowRun run(@PathVariable String id, @RequestBody(required = false) RunRequest request) {
    return workflows.run(id, request == null ? null : request.sessionId());
  }

  /** 実行一覧。 */
  @GetMapping("/runs")
  public List<WorkflowRun> runs(
      @org.springframework.web.bind.annotation.RequestParam String projectId,
      @org.springframework.web.bind.annotation.RequestParam(required = false) String sessionId) {
    return workflows.listRuns(projectId, sessionId);
  }

  /** 実行の状態と結果。 */
  @GetMapping("/runs/{id}")
  public WorkflowRun run(@PathVariable String id) {
    return workflows.getRun(id);
  }

  /** 失敗工程の再試行とチェックポイント再開。 */
  @PostMapping("/runs/{id}/retry")
  public WorkflowRun retry(@PathVariable String id) {
    return workflows.retry(id);
  }

  /** 実行の停止。 */
  @PostMapping("/runs/{id}/cancel")
  public WorkflowRun cancel(@PathVariable String id) {
    return workflows.cancel(id);
  }
}
