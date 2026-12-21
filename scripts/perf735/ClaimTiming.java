package dev.mikoto2000.rei.storage;

import java.util.List;

/** A fixed-size buffer active only during the measured claim on the calling thread. */
final class ClaimTiming implements AutoCloseable {
  enum Part {
    WAIT("S.writer.wait"), HOLD("S.writer.hold"),
    VERIFY("grant.verify"), SEAL("grant.seal"), COMMIT("S.commit"),
    EXPOSURE("exposure.sql"), VERIFY_PROJECTION("grant.verify.projection");

    final String label;

    Part(String label) {
      this.label = label;
    }
  }

  private static final ThreadLocal<ClaimTiming> ACTIVE = new ThreadLocal<>();

  private final long[] starts = new long[Part.values().length];
  private final long[] ends = new long[Part.values().length];
  private final int[] counts = new int[Part.values().length];

  private final boolean history;

  private ClaimTiming(boolean history) {
    this.history = history;
  }

  static ClaimTiming begin() {
    return begin(false);
  }

  static ClaimTiming beginHistory() {
    return begin(true);
  }

  private static ClaimTiming begin(boolean history) {
    if (active() != null) throw new IllegalStateException("Nested claim timing");
    var timing = new ClaimTiming(history);
    ACTIVE.set(timing);
    return timing;
  }

  static ClaimTiming active() {
    return ACTIVE.get();
  }

  static ClaimTiming history() {
    var active = active();
    return active != null && active.history ? active : null;
  }

  void record(Part part, long start, long end) {
    int index = part.ordinal();
    if (++counts[index] == 1) {
      starts[index] = start;
      ends[index] = end;
    }
  }

  int missing() {
    int missing = 0;
    for (var part : Part.values()) {
      if (!history && (part == Part.EXPOSURE || part == Part.VERIFY_PROJECTION)) continue;
      if (counts[part.ordinal()] == 0) missing++;
    }
    return missing;
  }

  int dropped() {
    int dropped = 0;
    for (int count : counts) dropped += Math.max(0, count - 1);
    return dropped;
  }

  List<Object> spans(long origin) {
    if (missing() != 0 || dropped() != 0) return List.of();
    var verify = span(Part.VERIFY, origin,
        history ? List.of(span(Part.VERIFY_PROJECTION, origin, List.of())) : List.of());
    var seal = span(Part.SEAL, origin, List.of());
    var commit = span(Part.COMMIT, origin, List.of());
    var children = history ? List.of(verify, span(Part.EXPOSURE, origin, List.of()), seal, commit)
        : List.of(verify, seal, commit);
    return List.of(span(Part.WAIT, origin, List.of()), span(Part.HOLD, origin, children));
  }

  private List<Object> span(Part part, long origin, List<?> children) {
    int index = part.ordinal();
    return List.of(part.label, starts[index] - origin, ends[index] - origin, children);
  }

  @Override
  public void close() {
    ACTIVE.remove();
  }
}
