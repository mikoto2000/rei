package dev.mikoto2000.rei.core.contextbudget;

import java.time.Instant;
import java.util.List;

/** Selection, successful cursor and rebuild progress share one atomic record. */
public record ContextSelectionSnapshot(
    int version,
    String scope,
    long revision,
    long throughSequence,
    long legacyThrough,
    String state,
    List<ContextBlock> blocks,
    Instant updatedAt) {
  public ContextSelectionSnapshot {
    blocks = List.copyOf(blocks);
    if (version != 1
        || scope == null
        || scope.isBlank()
        || revision < 0
        || throughSequence < 0
        || legacyThrough < 0
        || updatedAt == null
        || !java.util.Set.of("PENDING", "PARTIAL", "COMPLETE", "BLOCKED").contains(state)
        || blocks.stream().map(ContextBlock::id).distinct().count() != blocks.size())
      throw new IllegalArgumentException("Invalid context selection snapshot");
  }
}
