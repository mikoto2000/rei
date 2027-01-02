package dev.mikoto2000.rei.web;

import dev.mikoto2000.rei.workflow.WorkflowException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Workflow の明示的なエラーを HTTP 応答へ変換する。 */
@RestControllerAdvice(assignableTypes = WorkflowController.class)
public final class WorkflowExceptionHandler {
  /** Workflow 例外を状態コードへ変換する。 */
  @ExceptionHandler(WorkflowException.class)
  public ResponseEntity<Map<String, String>> handle(WorkflowException error) {
    int status = switch (error.code()) {
      case "DEFINITION_NOT_FOUND", "PROJECT_NOT_FOUND", "RUN_NOT_FOUND" -> 404;
      case "DEFINITION_NOT_APPROVED", "INVALID_DEFINITION", "ASSIGNEE_UNKNOWN", "NO_FAILED_STEP" -> 409;
      case "LLM_UNAVAILABLE" -> 503;
      default -> 400;
    };
    return ResponseEntity.status(status).body(Map.of("code", error.code(), "message", error.getMessage()));
  }
}
