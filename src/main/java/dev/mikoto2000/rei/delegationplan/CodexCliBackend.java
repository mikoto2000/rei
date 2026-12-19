package dev.mikoto2000.rei.delegationplan;

/** Human-approved, fixed-input Codex exec review. */
@org.springframework.stereotype.Component
public final class CodexCliBackend extends FixedSnapshotBackend {
  public CodexCliBackend() {
    super("codex-cli");
  }
}
