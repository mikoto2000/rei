package dev.mikoto2000.rei.delegationplan;

/**
 * Adapter-observed termination, nullable usage and protected native evidence before host adoption.
 */
record SnapshotObservation(
    boolean confirmsTermination,
    boolean successful,
    String text,
    Long totalTokens,
    Object evidence) {
  SnapshotObservation {
    if (evidence == null
        || successful && !confirmsTermination
        || totalTokens != null && totalTokens < 0)
      throw new IllegalArgumentException("Invalid external observation");
  }

  @Override
  public String toString() {
    return "SnapshotObservation[terminal="
        + confirmsTermination
        + ", successful="
        + successful
        + ", totalTokens="
        + totalTokens
        + "]";
  }
}
