package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.allowed;
import static dev.mikoto2000.rei.implementation.Evidence.capable;
import static dev.mikoto2000.rei.implementation.Evidence.valid;

import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration.ImplementationBinding;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.Comparator;
import java.util.List;

/** Installed explicitly on an isolated test host. No production implementation or CLI override. */
public interface ImplementationHost {
  /**
   * Only an isolated installation may select a proposal author. No SDK object enters the evaluator.
   */
  default dev.mikoto2000.rei.delegationplan.PlanShellExecution proposalHost() {
    return null;
  }

  static Actor proposalAuthor(
      dev.mikoto2000.rei.delegationplan.PlanShellExecution.ProposalIdentity id,
      String localRevision,
      String subject,
      String controller,
      String lineage) {
    return new Actor(
        new ImplementationBinding(
            id.agent(),
            localRevision,
            id.role(),
            id.profile(),
            "proposal",
            "allowed",
            id.model(),
            Evidence.hash(id)),
        subject,
        controller,
        id.runtime(),
        lineage,
        id.route(),
        id.registration(),
        id.scope(),
        "copilot",
        1,
        true,
        true);
  }

  // Resolved from authoritative, monotonic registrations. All changes take the ParentBoot change
  // fence.
  dev.mikoto2000.rei.toolcontract.FixedPatchChecks checks(
      dev.mikoto2000.rei.externalagent.ExternalAgentProcessRunner git);

  Registration current(ReadingRun selected);

  /**
   * Current purpose-specific decision. Revocation, narrower bounds or re-grant must advance epoch.
   */
  boolean permits(ReadingRun selected, String purpose);

  record Actor(
      ImplementationBinding binding,
      String subject,
      String controller,
      String runtime,
      String lineage,
      String destination,
      String accountGeneration,
      String funding,
      String certificate,
      int priority,
      boolean freshReadOnly,
      boolean permitted) {
    public Actor {
      java.util.Objects.requireNonNull(binding);
    }
  }

  record Registration(
      String project,
      String session,
      String projectRoot,
      long epoch,
      long expires,
      String repo,
      String identity,
      String git,
      String gitHash,
      String protection,
      String isolation,
      boolean disposable,
      boolean exclusive,
      boolean protectedTarget,
      String recipe,
      String environment,
      String requiredText,
      String floor,
      String rule,
      String catalog,
      Actor author,
      List<Actor> evaluators) {
    public Registration {
      evaluators =
          List.copyOf(
              evaluators.stream()
                  .sorted(
                      Comparator.comparingInt(Actor::priority)
                          .thenComparing(a -> a.binding().agent()))
                  .toList());
    }

    void verify(ReadingRun owner, long now) {
      allowed(
          project.equals(owner.projectId())
              && session.equals(owner.conversationId())
              && projectRoot.equals(owner.projectRoot().toString())
              && epoch > 0
              && expires > now
              && !protectedTarget);
      capable(
          disposable
              && exclusive
              && identity != null
              && !identity.isBlank()
              && gitHash.matches("[0-9a-f]{64}")
              && valid(protection)
              && valid(isolation)
              && valid(catalog)
              && "literal-v1".equals(recipe)
              && environment.matches("[0-9a-f]{64}")
              && !requiredText.isBlank()
              && requiredText.length() < 512
              && evaluators.size() <= 16
              && evaluators.stream().map(a -> a.binding().agent()).distinct().count()
                  == evaluators.size());
    }
  }
}
