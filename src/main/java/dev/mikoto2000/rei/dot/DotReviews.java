package dev.mikoto2000.rei.dot;

import static dev.mikoto2000.rei.dot.DotJob.hash;
import static dev.mikoto2000.rei.dot.DotJob.require;

import dev.mikoto2000.rei.toolcontract.ParentCommands.DotInstallation;
import java.util.List;
import java.util.Set;

/** Only the last sanitized note is retained. Earlier decisions are identified by content. */
record DotReviews(List<String> history) {
  record Decision(String status, List<Integer> satisfied, String note) {
    Decision {
      satisfied = List.copyOf(satisfied);
    }

    String key() {
      return hash(status, DotPayload.safe(note), satisfied);
    }

    boolean refused() {
      return Set.of("REJECTED", "FAILED").contains(status);
    }
  }

  record Change(String expected, String key, List<String> history, Runnable seal) {}

  static DotReviews read(
      DotRequestRepository.Owner owner, String proof, String reviewed, String data) {
    if (reviewed == null) {
      require(
          data == null
              && (proof == null ? "NOT_RECEIVED" : "PENDING_REVIEW").equals(owner.validation()));
      return new DotReviews(List.of());
    }
    require(
        proof != null
            && owner.status().equals(owner.validation())
            && Set.of("VERIFIED", "PARTIALLY_VERIFIED", "FAILED", "REJECTED")
                .contains(owner.validation()));
    var saved = DotRequestRepository.document(data);
    var entries = ((List<?>) saved.get("history")).stream().map(String.class::cast).toList();
    require(
        !entries.isEmpty()
            && entries
                .getLast()
                .equals(hash(owner.validation(), saved.get("note"), saved.get("satisfied"))));
    return new DotReviews(entries);
  }

  private static String link(
      DotJob job, int version, String previous, String status, String content) {
    return hash(
        "human/v1",
        "local-shell",
        job.identity(),
        job.proof(),
        job.acknowledgement(),
        job.response(),
        version,
        previous,
        status,
        content);
  }

  void check(DotJob job, DotInstallation boot) {
    String id = job.owner().id();
    boot.requireDotAbsent(id, "review");
    String previous = null;
    for (int n = 1; n <= history.size(); n++) {
      String status = n == history.size() ? job.owner().validation() : "PARTIALLY_VERIFIED";
      previous = link(job, n, previous, status, history.get(n - 1));
      boot.dotWitness(id, "review" + n, previous, false);
    }
    require(java.util.Objects.equals(previous, job.reviewed()));
    boot.requireDotAbsent(id, "review" + (history.size() + 1));
  }

  Change append(DotJob job, DotInstallation boot, Decision decision) {
    int n = history.size() + 1;
    String key = link(job, n, job.reviewed(), decision.status(), decision.key());
    var all = new java.util.ArrayList<>(history);
    all.add(decision.key());
    return new Change(
        job.reviewed(),
        key,
        List.copyOf(all),
        () -> boot.dotWitness(job.owner().id(), "review" + n, key, true));
  }
}
