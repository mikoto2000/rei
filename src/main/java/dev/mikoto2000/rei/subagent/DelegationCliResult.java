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

  public static DelegationCliResult completed(Object value) {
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

  public static DelegationCliResult failed(RuntimeException error) {
    var problem = DelegationProblem.find(error);
    var code = problem == null ? Code.INTERNAL_ERROR : problem.code();
    var detail =
        problem != null && problem.reason() != null
            ? Map.of("reason", problem.reason().name())
            : Map.of();
    return make(code, code.name(), detail, List.of(), null);
  }

  private static DelegationCliResult make(
      Code classification,
      String code,
      Object data,
      List<DelegationConfiguration.Problem> diagnostics,
      String correlationId) {
    var status = dev.mikoto2000.rei.toolcontract.DelegationStatus.of(classification);
    return new DelegationCliResult(
        classification.exitCode(),
        new Envelope(
            dev.mikoto2000.rei.toolcontract.DelegationStatus.VERSION,
            code,
            status.message(),
            data == null ? Map.of() : data,
            diagnostics,
            status.actions(),
            correlationId == null ? UUID.randomUUID().toString() : correlationId));
  }
}
