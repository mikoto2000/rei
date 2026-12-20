package dev.mikoto2000.rei.goalstop;

/** The Goal stop contract shared with Shell and HTTP clients. */
public final class GoalStop {
  private GoalStop() {}

  /** Identity observed by a caller before asking to stop a Goal. */
  public record Target(long generation, String runId) {}

  /** Saved request identity for recovery without a client-held response. */
  public record Receipt(String requestId, Target target, String requestResult) {}

  /** Acceptance, saved Goal state and Run observations are independent. */
  public record Result(
      String requestId,
      Target target,
      String acceptance,
      String savedGoalState,
      String requestResult,
      String runState,
      String externalState,
      String diagnostic) {}
}
