package dev.mikoto2000.rei.toolcontract;

import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;

/**
 * Owner-scoped local observations. Remote stop, billing and retrieval require separate evidence.
 */
public interface DelegationAttemptControl {
  enum Action {
    SHOW,
    STOP,
    RECONCILE
  }

  record Operation(
      int ordinal, boolean terminal, Long observedTokens, boolean adopted, String summary) {}

  record Report(
      String attempt,
      String state,
      List<Operation> operations,
      String remoteStop,
      String remoteLookup,
      java.util.Map<String, String> runtime) {
    public Report(
        String attempt,
        String state,
        List<Operation> operations,
        String remoteStop,
        String remoteLookup) {
      this(attempt, state, operations, remoteStop, remoteLookup, java.util.Map.of());
    }

    public Report {
      operations = List.copyOf(operations);
      runtime = java.util.Map.copyOf(runtime);
    }
  }

  int prune(ReadingRun owner);

  Report apply(ReadingRun owner, String attempt, Action action);
}
