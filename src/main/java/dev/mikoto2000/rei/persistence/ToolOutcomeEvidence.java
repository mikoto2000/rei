package dev.mikoto2000.rei.persistence;

/** Body-free event evidence shared by checkpoint and storage. */
public final class ToolOutcomeEvidence {
  private ToolOutcomeEvidence() {}

  /** Identity recorded at a checkpoint's persisted TOOL_STARTED boundary. */
  public record ToolCall(String runId, String callId, String toolName, String startedId) {}

  public record Terminal(
      String eventId,
      String runId,
      String callId,
      String toolName,
      boolean failed,
      String summary) {}

  /** Original registration digests bind both records when rechecking the result before pinning. */
  public record ToolResult(String startedDigest, String terminalDigest, Terminal terminal) {}
}
