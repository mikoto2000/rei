package dev.mikoto2000.rei.subagent;

import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.subagent.delegation.DelegationConfiguration;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Shared shell response including a contract-level diagnosis, separate from the process exit. */
public record DelegationCliResult(int exitCode, Envelope envelope) {
  public record Envelope(
      String apiVersion,
      String code,
      String message,
      Object data,
      List<DelegationConfiguration.Problem> diagnostics,
      List<String> actions,
      String correlationId) {
    public Envelope {
      diagnostics = List.copyOf(diagnostics);
      actions = List.copyOf(actions);
    }
  }

  static DelegationCliResult completed(Object value) {
    if (value instanceof DelegationConfiguration.Report report && !report.valid()) {
      var problem = report.problem();
      var reason =
          "OWNERSHIP_UNAVAILABLE".equals(problem.code())
              ? Code.OWNERSHIP_UNAVAILABLE
              : Code.INVALID_CONFIGURATION;
      return make(
          reason,
          problem.code(),
          Map.of("effectiveRevision", report.effectiveRevision()),
          List.of(problem),
          null);
    }
    if (value instanceof DelegationAdministration.Catalog catalog) {
      var code =
          switch (catalog.state()) {
            case "UNAVAILABLE" -> Code.UNAVAILABLE;
            case "UNVERIFIED" -> Code.CAPABILITY_UNVERIFIED;
            default -> Code.OK;
          };
      return make(code, code.name(), value, List.of(), null);
    }
    if (value instanceof DelegationAdministration.Result run) {
      var code =
          switch (run.state()) {
            case "COMPLETED" -> Code.OK;
            case "QUEUED", "RUNNING" -> Code.ACCEPTED;
            case "TIMEOUT", "MAX_STEPS_EXCEEDED" -> Code.TIMEOUT;
            case "CANCELLED" -> Code.CANCEL_REQUESTED;
            case "UNKNOWN" -> Code.OUTCOME_UNKNOWN;
            default -> Code.LOCAL_EXECUTION_FAILED;
          };
      return make(code, code.name(), value, List.of(), run.runId());
    }
    return make(Code.OK, Code.OK.name(), value, List.of(), null);
  }

  static DelegationCliResult failed(RuntimeException error) {
    var problem = DelegationProblem.find(error);
    var code = problem == null ? Code.INTERNAL_ERROR : problem.code();
    var detail =
        problem != null && problem.reason() != null
            ? Map.of("reason", problem.reason().name())
            : Map.of();
    return make(code, code.name(), detail, List.of(), null);
  }

  public static DelegationCliResult status(Code code, Object data) {
    return make(code, code.name(), data, List.of(), null);
  }

  private static DelegationCliResult make(
      Code classification,
      String code,
      Object data,
      List<DelegationConfiguration.Problem> diagnostics,
      String correlationId) {
    String message =
        switch (classification.exitCode()) {
          case 0 ->
              classification == Code.ACCEPTED ? "Operation accepted." : "Operation completed.";
          case 2 -> "The request or configuration is invalid.";
          case 3 -> "The operation is outside the effective authorization.";
          case 4 -> "The required capability is unavailable or unverified.";
          case 5 -> "The operation is currently unavailable.";
          case 6 -> "The operation conflicts with existing work or needs reconciliation.";
          default -> "The operation failed.";
        };
    String action =
        switch (classification.exitCode()) {
          case 0 -> "";
          case 2 -> "/subagent config validate";
          case 3, 4, 5 -> "/subagent backend status <profile>";
          case 6 -> "/runs";
          default -> "/doctor";
        };
    return new DelegationCliResult(
        classification.exitCode(),
        new Envelope(
            "rei.delegation/v1",
            code,
            message,
            data == null ? Map.of() : data,
            diagnostics,
            action.isEmpty() ? List.of() : List.of(action),
            correlationId == null ? UUID.randomUUID().toString() : correlationId));
  }
}
