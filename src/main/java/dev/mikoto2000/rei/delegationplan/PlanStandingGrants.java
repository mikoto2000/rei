package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions;
import dev.mikoto2000.rei.toolcontract.DelegationApprovalPort;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;

final class PlanStandingGrants {
  record Authority(
      String lineage,
      String digest,
      DelegationDefinitions.Grant grant,
      DelegationApprovalPort.Binding binding,
      ReadingRun approver,
      String decision) {}

  private final SqliteDelegationLedger ledger;
  private final DelegationApprovalPort approvals;
  private final Clock clock;
  private final String boot = java.util.UUID.randomUUID().toString();

  PlanStandingGrants(SqliteDelegationLedger ledger, DelegationApprovalPort approvals, Clock clock) {
    this.ledger = ledger;
    this.approvals = approvals;
    this.clock = clock;
  }

  private static String hash(List<String> fields) {
    try {
      return java.util.HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(String.join("\u0000", fields).getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  Authority prepare(
      ReadingRun owner,
      DelegationAdministration.External resolved,
      PlanDisclosure.Profile profile,
      DelegationDefinitions.Grant grant,
      boolean create,
      String subject) {
    if (!grant.expires().isAfter(clock.instant())
        || !grant.projects().contains(owner.projectId())
        || (!create && !grant.subjects().contains(subject))
        || !grant.roles().contains(resolved.role().definition().id())
        || !grant.agents().contains(resolved.agent())
        || !grant.profiles().contains(resolved.profile().id())
        || !grant.accounts().contains(profile.account())
        || !grant.routes().contains(resolved.profile().billingRoute()))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    // One standing authority per verified provider subject. Renames and new sessions cannot mint
    // capacity.
    String lineage = "plan-authority-" + hash(List.of(profile.billingScope()));
    String digest =
        hash(
            List.of(
                lineage,
                owner.projectId(),
                owner.conversationId(),
                grant.id(),
                profile.revision(),
                profile.registration(),
                profile.billingScope(),
                resolved.agent(),
                resolved.profile().id(),
                profile.model()));
    if (!create && !ledger.grantActive(lineage, digest, clock.instant()))
      throw new DelegationProblem(Code.APPROVAL_REQUIRED);
    var record =
        ledger.grantRequest(
            PlanDisclosure.scope(owner),
            new SqliteDelegationLedger.GrantRequest(
                lineage,
                grant.id(),
                resolved.snapshot().revision(),
                digest,
                owner.runId(),
                grant.expires()),
            boot,
            create);
    var approver =
        SubAgentRunner.shellDelegationOwner(
            record.run(), owner.conversationId(), owner.projectRoot(), owner.projectId());
    var binding = new DelegationApprovalPort.Binding(lineage, digest, record.deadline());
    var usage = ledger.grantStatus(lineage, clock.instant());
    String summary =
        String.join(
            " | ",
            "Standing Plan HTTP authorization",
            grant.id(),
            resolved.agent(),
            profile.account(),
            resolved.profile().billingRoute(),
            profile.model(),
            "subjects " + grant.subjects(),
            "project " + owner.projectId(),
            "paths " + grant.paths(),
            "exact task purposes " + grant.purposes(),
            "strict attempts per activation " + grant.perActivation(),
            "lifetime attempts " + grant.lifetime(),
            "already consumed " + usage.getOrDefault("consumed", 0),
            "still exposed " + usage.getOrDefault("exposed", 0),
            "until " + grant.expires(),
            "fixed snapshot reviews and bounded repairs; observed tokens and costs");
    String approval = approvals.requestFixed(approver, binding, summary);
    if (!create && !ledger.grantApproved(lineage, digest, approval, clock.instant()))
      throw new DelegationProblem(Code.APPROVAL_REQUIRED);
    return new Authority(lineage, digest, grant, binding, approver, approval);
  }

  Object apply(Authority authority) {
    if (!ledger.grantApproved(
        authority.lineage(), authority.digest(), authority.decision(), clock.instant())) {
      try {
        approvals.prepareFixed(authority.approver(), authority.binding(), authority.decision());
      } catch (IllegalStateException pending) {
        return Map.of("state", "APPROVAL_REQUIRED", "approval", authority.decision());
      }
      var g = authority.grant();
      ledger.confirmGrant(
          new SqliteDelegationLedger.StandingGrant(
              authority.lineage(),
              authority.digest(),
              authority.decision(),
              g.perActivation(),
              g.lifetime(),
              g.expires()),
          authority.approver().runId(),
          action ->
              approvals.withPreparedFence(
                  authority.approver(), authority.binding(), authority.decision(), action));
    }
    return Map.of(
        "state",
        ledger.grantActive(authority.lineage(), authority.digest(), clock.instant())
            ? "ACTIVE"
            : "REVOKED",
        "grant",
        authority.grant().id(),
        "approval",
        authority.decision());
  }

  Authority matching(
      ReadingRun owner,
      DelegationAdministration.External resolved,
      PlanDisclosure.Profile profile,
      PlanDisclosure.Document document) {
    boolean parent = document.goal().equals("parent-run");
    if (document.expectedResult() != null && !parent)
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var matches =
        resolved.policy().grants().values().stream()
            .filter(g ->
                g.subjects().contains(parent ? "parent-run" : PlanDisclosure.PRINCIPAL)
                    && g.purposes().contains(document.task())
                    && document.sources().stream()
                        .allMatch(s ->
                            g.paths().stream()
                                .anyMatch(p ->
                                    p.endsWith("/**")
                                        ? s.path().startsWith(p.substring(0, p.length() - 2))
                                        : p.equals(s.path()))))
            .toList();
    if (matches.size() != 1) throw new DelegationProblem(Code.PROFILE_DENIED);
    return prepare(
        owner,
        resolved,
        profile,
        matches.getFirst(),
        false,
        parent ? "parent-run" : PlanDisclosure.PRINCIPAL);
  }

  void withFence(Authority grant, Runnable action) {
    if (!ledger.grantApproved(grant.lineage(), grant.digest(), grant.decision(), clock.instant()))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    approvals.withPreparedFence(grant.approver(), grant.binding(), grant.decision(), action);
  }
}
