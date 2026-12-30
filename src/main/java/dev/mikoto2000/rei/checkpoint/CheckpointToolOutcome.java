package dev.mikoto2000.rei.checkpoint;

import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint.Evidence;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint.Operation;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint.OperationStatus;
import dev.mikoto2000.rei.persistence.ToolOutcomeEvidence.Terminal;
import java.util.List;

/** Checkpoint interpretation of a typed terminal event, shared by live saves and recovery. */
record CheckpointToolOutcome(Operation operation, Evidence evidence) {
  static CheckpointToolOutcome from(Terminal terminal) {
    // Failure may already have caused partial side effects.
    return new CheckpointToolOutcome(
        new Operation(
            terminal.callId(),
            terminal.toolName(),
            terminal.failed() ? OperationStatus.FAILED : OperationStatus.SUCCEEDED,
            terminal.eventId(),
            terminal.runId()),
        new Evidence(
            terminal.failed() ? "TOOL_FAILED" : "TOOL_CONFIRMED",
            PersistentCheckpointService.bounded(terminal.summary(), 1000),
            terminal.eventId(),
            terminal.runId(),
            terminal.callId()));
  }

  void addEvidence(List<Evidence> target) {
    if (target.stream().noneMatch(item -> evidence.eventId().equals(item.eventId())))
      target.add(evidence);
  }
}
