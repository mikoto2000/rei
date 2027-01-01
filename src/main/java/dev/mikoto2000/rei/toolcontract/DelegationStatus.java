package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.util.List;
import java.util.Map;

/** R23 presentation shared by commands without depending on a particular backend. */
public record DelegationStatus(String message, List<String> actions) {
  public DelegationStatus {
    actions = List.copyOf(actions);
  }

  public static final String VERSION = "rei.delegation/v1";

  public static DelegationStatus of(Code classification) {
    if (classification == Code.WIZARD_INTERACTIVE_REQUIRED)
      return new DelegationStatus(
          "Open an interactive Rei Shell and enter /subagent wizard.",
          List.of("/subagent plan --help", "/subagent run --help"));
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

    return new DelegationStatus(message, action.isEmpty() ? List.of() : List.of(action));
  }

  public record Result(int exitCode, Map<String, Object> envelope) {
    public Result {
      envelope = Map.copyOf(envelope);
    }
  }

  public static Result status(Code code, Object data) {
    var status = of(code);
    return new Result(
        code.exitCode(),
        Map.of(
            "apiVersion",
            VERSION,
            "code",
            code.name(),
            "message",
            status.message(),
            "data",
            data,
            "diagnostics",
            List.of(),
            "actions",
            status.actions(),
            "correlationId",
            java.util.UUID.randomUUID().toString()));
  }
}
