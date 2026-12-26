package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.perf699.DagTrace;

/** Adapts the unchanged #735 source anchors to the DAG multi-thread recorder. */
final class ClaimTiming {
  enum Part {
    WAIT("S.writer.wait"), HOLD("S.writer.hold"), VERIFY("grant.verify"), SEAL("grant.seal"),
    COMMIT("S.commit"), EXPOSURE("exposure.sql"), VERIFY_PROJECTION("grant.verify.projection");

    private final String label;
    Part(String label) { this.label = label; }
  }

  private static final ClaimTiming INSTANCE = new ClaimTiming();

  static ClaimTiming active() { return DagTrace.inner() ? INSTANCE : null; }
  static ClaimTiming history() { return active(); }

  void record(Part part, long start, long end) { DagTrace.record(part.label, start, end); }
}
