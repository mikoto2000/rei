package dev.mikoto2000.rei.fixedreview;

import dev.mikoto2000.rei.externalagent.ExternalAgentFinding;
import dev.mikoto2000.rei.externalagent.ExternalReviewRepository;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BiPredicate;

/** Read only. The legacy row lacks a principal. Require a separate positive owner mapping. */
public final class LegacyReviews {
  private final ExternalReviewRepository repository;
  private final BiPredicate<ReadingRun, ExternalReviewRepository.Review> owner;

  public LegacyReviews(
      ExternalReviewRepository repository,
      BiPredicate<ReadingRun, ExternalReviewRepository.Review> owner) {
    this.repository = repository;
    this.owner = owner;
  }

  public record Item(String id, ExternalAgentFinding value) {}

  public record Archive(
      String id,
      String previous,
      String target,
      String session,
      String run,
      String agent,
      String status,
      String summary,
      List<Item> findings,
      String material,
      String change,
      boolean continuationClaimed) {
    public Archive {
      findings = List.copyOf(findings);
    }

    @Override
    public String toString() {
      return "legacy review";
    }
  }

  public Archive read(ReadingRun selected, String id) {
    var row = repository.get(selected.projectId(), id);
    Review.allowed(
        row.projectId().equals(selected.projectId())
            && row.sessionId().equals(selected.conversationId())
            && row.id().equals(id)
            && selected
                .projectRoot()
                .toAbsolutePath()
                .normalize()
                .equals(Path.of(row.projectRoot()))
            && Review.valid(row.runId(), 256)
            && owner.test(selected, row));
    var result = row.result();
    var findings = new java.util.ArrayList<Item>();
    if (result != null)
      for (var f : result.findings())
        findings.add(new Item("legacy:" + id + ":" + (findings.size() + 1), f));
    return new Archive(
        id,
        row.previousId(),
        row.target(),
        row.sessionId(),
        row.runId(),
        row.agent(),
        row.status(),
        result == null ? null : result.summary(),
        findings,
        result == null ? null : result.materialReviewReport(),
        result == null ? null : result.changeSetId(),
        repository.continuationAttempted(id));
  }
}
