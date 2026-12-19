package dev.mikoto2000.rei.delegationplan;

/** Typed SPI entry point for codex-app-server fixed-snapshot runs. */
@org.springframework.stereotype.Component
public final class CodexAppServerBackend extends FixedSnapshotBackend {
  public CodexAppServerBackend() {
    super("codex-app-server");
  }
}
