package dev.mikoto2000.rei.toolcontract;

/** Typed failures shared by delegation execution, transport and presentation. */
public final class DelegationProblem extends IllegalArgumentException {
  private static final long serialVersionUID = 1L;

  public enum Code {
    OK(0),
    ACCEPTED(0),
    INTERNAL_ERROR(1),
    LOCAL_EXECUTION_FAILED(1),
    INVALID_TASK(2),
    INVALID_ARGUMENTS(2),
    INVALID_FORMAT(2),
    WIZARD_INTERACTIVE_REQUIRED(2),
    MODEL_FLAGS_CONFLICT(2),
    MODEL_TARGET_CONFLICT(2),
    MODEL_TARGET_REQUIRED(2),
    DEFINITION_KIND_UNKNOWN(2),
    LOCAL_OPTIONS_CONFLICT(2),
    DUPLICATE_BACKEND(2),
    INVALID_INPUT(2),
    INVALID_CONFIGURATION(2),
    PROFILE_UNKNOWN(2),
    AGENT_UNKNOWN(2),
    ROLE_UNKNOWN(2),
    POLICY_UNKNOWN(2),
    CONNECTION_UNKNOWN(2),
    PROFILE_DENIED(3),
    MODEL_DENIED(3),
    DISABLED(3),
    EXECUTION_DISABLED(3),
    PROFILE_DISABLED(3),
    PROFILE_REVOKED(3),
    EXECUTION_OWNER_DENIED(3),
    MANUAL_SHELL_OWNER_REQUIRED(3),
    LOCAL_TOOL_DENIED(3),
    APPROVAL_REQUIRED(3),
    WIZARD_STANDING_GRANT(3),
    WIZARD_ADDITIONAL_DISCLOSURE(3),
    LOCAL_ENDPOINT_DENIED(3),
    BACKEND_UNSUPPORTED(4),
    BACKEND_CONFIG_MISMATCH(4),
    CAPABILITY_UNVERIFIED(4),
    LOCAL_CONNECTION_UNVERIFIED(4),
    DIRECT_FILESYSTEM_UNSUPPORTED(4),
    UNAVAILABLE(5),
    TIMEOUT(5),
    CANCEL_REQUESTED(5),
    DELEGATION_UNAVAILABLE(5),
    DENY_STORE_UNAVAILABLE(5),
    OWNERSHIP_UNAVAILABLE(5),
    MIGRATED_AGENT_UNAVAILABLE(5),
    POLICY_BUSY(6),
    CONFLICT(6),
    OUTCOME_UNKNOWN(6);

    private final int exitCode;

    Code(int exitCode) {
      this.exitCode = exitCode;
    }

    public int exitCode() {
      return exitCode;
    }
  }

  /** Safe local observations that can accompany an unresolved operation. */
  public enum Reason {
    RUNTIME_UNAVAILABLE,
    RUNTIME_VERSION_MISMATCH,
    HANDSHAKE_FAILED,
    AUTHENTICATION_UNVERIFIED,
    CAPABILITY_UNVERIFIED,
    MODEL_UNAVAILABLE
  }

  private final Code code;
  private final Reason reason;

  public DelegationProblem(Code code) {
    this(code, null);
  }

  public DelegationProblem(Code code, Reason reason) {
    super(code.name());
    this.code = code;
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }

  public Code code() {
    return code;
  }

  public static DelegationProblem find(Throwable error) {
    for (int depth = 0; error != null && depth < 12; depth++, error = error.getCause())
      if (error instanceof DelegationProblem problem) return problem;
    return null;
  }
}
