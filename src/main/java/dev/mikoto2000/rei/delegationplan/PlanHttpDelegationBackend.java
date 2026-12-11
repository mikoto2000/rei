package dev.mikoto2000.rei.delegationplan;

/** Typed SPI entry point for plan-http fixed-snapshot runs. */
@org.springframework.stereotype.Component
public final class PlanHttpDelegationBackend extends FixedSnapshotBackend {
  public PlanHttpDelegationBackend() {
    super("plan-http");
  }
}
