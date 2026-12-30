package dev.mikoto2000.rei.application.run;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;
import java.util.Comparator;
import java.util.Objects;

/** Run ownership and state without the request context or exception text. */
public record RunDiagnosticState(
    String projectId,
    String sessionId,
    String runId,
    RunStatus status,
    @JsonFormat(shape = JsonFormat.Shape.STRING) Instant startedAt,
    @JsonFormat(shape = JsonFormat.Shape.STRING) Instant completedAt) {

  public static final Comparator<RunDiagnosticState> DISPLAY_ORDER =
      Comparator.comparing((RunDiagnosticState state) -> state.status().isTerminal())
          .thenComparing(
              state -> state.completedAt() == null ? state.startedAt() : state.completedAt(),
              Comparator.nullsLast(Comparator.reverseOrder()))
          .thenComparing(RunDiagnosticState::runId);

  public boolean belongsTo(String project, String session) {
    return project.equals(projectId) && Objects.equals(session, sessionId);
  }

  public boolean expiredAt(Instant cutoff) {
    return completedAt != null && !completedAt.isAfter(cutoff);
  }
}
