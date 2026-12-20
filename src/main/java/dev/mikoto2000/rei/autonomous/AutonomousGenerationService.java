package dev.mikoto2000.rei.autonomous;

import dev.mikoto2000.rei.event.CredentialRedactor;
import dev.mikoto2000.rei.llm.LlmFeature;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Bounded consideration ending in a review draft. This service has no publishing capability. */
@Service
@ConditionalOnProperty(
    prefix = "rei.autonomous-action",
    name = {"enabled", "bluesky.enabled"},
    havingValue = "true")
public final class AutonomousGenerationService {
  private static final Logger log = LoggerFactory.getLogger(AutonomousGenerationService.class);

  public enum Status {
    SKIPPED,
    DRAFT_CREATED,
    DRAFT_REGENERATED,
    FAILED
  }

  public record Result(Status status, String reason, String draftId, AutonomousDraft draft) {
    public Result(Status status, String reason, String draftId) {
      this(status, reason, draftId, null);
    }
  }

  private final AutonomousDraftStore drafts;
  private final AutonomousPublicSources sources;
  private final AutonomousTargetResolver targets;
  private final AutonomousPostGenerator generator;

  public AutonomousGenerationService(
      AutonomousDraftStore drafts,
      AutonomousPublicSources sources,
      AutonomousTargetResolver targets,
      AutonomousPostGenerator generator) {
    this.drafts = drafts;
    this.sources = sources;
    this.targets = targets;
    this.generator = generator;
  }

  public Result manual() {
    return manual(false);
  }

  public Result manual(boolean webSearch) {
    return consider("manual:" + UUID.randomUUID(), AutonomousDraft.Trigger.MANUAL, webSearch);
  }

  public Result regenerate(String draftId, int expectedRevision) {
    var result = considerRegeneration(draftId, expectedRevision);
    if (result.draft() != null) return result;
    var current = drafts.get(draftId);
    return new Result(result.status(), result.reason(), current.id(), current);
  }

  private Result considerRegeneration(String draftId, int expectedRevision) {
    if (drafts.isStopping()) return skipped("stopping");
    AutonomousDraft.Target target;
    try {
      target = targets.resolve();
    } catch (RuntimeException unavailable) {
      return new Result(Status.FAILED, "target_unavailable", null);
    }
    var consideration =
        drafts.reserveRegeneration(
            "regenerate:" + UUID.randomUUID(),
            draftId,
            expectedRevision,
            target == null ? "" : target.did(),
            target == null ? "" : target.handle());
    if (!consideration.decision().shouldConsider())
      return skipped(consideration.decision().reason());
    return generate(consideration.claim(), true, generator::generate);
  }

  public Result consider(String opportunityId, AutonomousDraft.Trigger trigger) {
    return consider(opportunityId, trigger, false);
  }

  private Result consider(
      String opportunityId, AutonomousDraft.Trigger trigger, boolean webSearch) {
    if (drafts.isStopping()) return skipped("stopping");
    AutonomousDraft.Target target;
    try {
      target = targets.resolve();
    } catch (RuntimeException unavailable) {
      return new Result(Status.FAILED, "target_unavailable", null);
    }
    var consideration =
        drafts.reserve(
            opportunityId,
            trigger,
            target == null ? "" : target.did(),
            target == null ? "" : target.handle());
    if (!consideration.decision().shouldConsider())
      return skipped(consideration.decision().reason());
    if (trigger == AutonomousDraft.Trigger.SCHEDULED)
      return generate(consideration.claim(), false, generator::generateScheduled);
    return generate(
        consideration.claim(),
        false,
        webSearch ? generator::generateWithWebSearch : generator::generate);
  }

  private Result generate(
      AutonomousDraftStore.Claim claim,
      boolean regeneration,
      java.util.function.Function<java.util.List<AutonomousPublicSources.PublicSource>, String>
          generate) {
    try {
      var snapshot = sources.publicSnapshot();
      if (drafts.isStopping()) {
        drafts.skip(claim, "stopping");
        return skipped("stopping");
      }
      var raw = generate.apply(snapshot);
      if (drafts.isStopping()) {
        drafts.skip(claim, "stopping");
        return skipped("stopping");
      }
      var decision =
          AutonomousPostResponse.decode(
              raw,
              snapshot.stream()
                  .map(AutonomousPublicSources.PublicSource::id)
                  .collect(Collectors.toUnmodifiableSet()));
      if (decision instanceof AutonomousPostResponse.Skip skip) {
        drafts.skip(claim, skip.reason());
        log.info(
            "[{}] decision=SKIP reason={}",
            LlmFeature.AUTONOMOUS_BLUESKY,
            CredentialRedactor.redact(skip.reason()).replaceAll("\\R", " "));
        return skipped(skip.reason());
      }
      var content = ((AutonomousPostResponse.Proposal) decision).content();
      var saved =
          regeneration
              ? drafts.completeRegeneration(
                  claim, content.text(), content.reason(), content.sourceIds())
              : drafts.complete(claim, content.text(), content.reason(), content.sourceIds());
      if (saved.isEmpty()) return skipped("consideration_aborted");
      var draft = saved.get();
      var status = regeneration ? Status.DRAFT_REGENERATED : Status.DRAFT_CREATED;
      log.info(
          "[{}] decision=PROPOSE_POST status={} draftId={}",
          LlmFeature.AUTONOMOUS_BLUESKY,
          status,
          draft.id());
      return new Result(status, "pending_review", draft.id(), draft);
    } catch (RuntimeException failed) {
      // Never copy provider errors, response fragments or stack traces into UI/audit messages.
      drafts.fail(claim);
      log.warn("[{}] draft generation failed", LlmFeature.AUTONOMOUS_BLUESKY);
      return new Result(Status.FAILED, "generation_failed", null);
    }
  }

  private static Result skipped(String reason) {
    return new Result(Status.SKIPPED, reason, null);
  }
}
