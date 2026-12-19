package dev.mikoto2000.rei.delegationplan;

/** Typed SPI entry point for copilot fixed-snapshot runs. */
@org.springframework.stereotype.Component
public final class CopilotBackend extends FixedSnapshotBackend {
  public CopilotBackend() {
    super("copilot");
  }
}
