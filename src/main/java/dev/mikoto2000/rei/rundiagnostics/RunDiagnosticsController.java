package dev.mikoto2000.rei.rundiagnostics;

import dev.mikoto2000.rei.application.project.ProjectQueryService;
import dev.mikoto2000.rei.application.run.ResourceNotFoundException;
import dev.mikoto2000.rei.application.session.SessionLifecycle;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated, scoped Run diagnostics. */
@RestController
@RequestMapping("/api/v1/run-diagnostics")
@ConditionalOnProperty(name = "rei.web.enabled", havingValue = "true")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public final class RunDiagnosticsController {
  private final RunDiagnosticsService diagnostics;
  private final Predicate<String> registeredProject;
  private final BiConsumer<String, String> validateSession;

  public RunDiagnosticsController(
      RunDiagnosticsService diagnostics, ProjectQueryService projects, SessionLifecycle sessions) {
    this.diagnostics = diagnostics;
    this.registeredProject = projects::registered;
    this.validateSession = sessions::validate;
  }

  @GetMapping
  public ResponseEntity<RunDiagnosticsService.Listing> list(
      @RequestParam String projectId, @RequestParam(required = false) String sessionId) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(diagnostics.list(validateScope(projectId, sessionId), sessionId));
  }

  @GetMapping("/detail")
  public ResponseEntity<RunDiagnosticsService.Detail> detail(
      @RequestParam String projectId,
      @RequestParam(required = false) String sessionId,
      @RequestParam String runId) {
    if (!runId.matches("[A-Za-z0-9._:-]{1,128}"))
      throw new IllegalArgumentException("Invalid Run ID");
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(diagnostics.detail(validateScope(projectId, sessionId), sessionId, runId));
  }

  private String validateScope(String projectId, String sessionId) {
    if (projectId.isBlank()
        || projectId.length() > 128
        || sessionId != null && (sessionId.isBlank() || sessionId.length() > 4096))
      throw new IllegalArgumentException("Invalid diagnostic scope");
    if (!registeredProject.test(projectId)) throw new ResourceNotFoundException("Project");
    if (sessionId != null) validateSession.accept(sessionId, projectId);
    return projectId;
  }
}
