package dev.mikoto2000.rei.delegationplan;

/** Human-approved, fixed-input Claude Code review. */
@org.springframework.stereotype.Component
public final class ClaudeCodeBackend extends FixedSnapshotBackend {
  public ClaudeCodeBackend() {
    super("claude-code");
  }
}
