package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.storage.GrantBook;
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

  final GrantBook book;
  private final java.util.function.Function<String, String> generation;

  PlanStandingGrants(
      SqliteDelegationLedger ledger,
      DelegationApprovalPort approvals,
      Clock clock,
      GrantBook book,
      java.util.function.Function<String, String> generation) {
    this.ledger = ledger;
    this.approvals = approvals;
    this.clock = clock;
    this.book = book;
    this.generation = generation;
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

  GrantBook.Candidate candidate(
      ReadingRun owner,
      DelegationAdministration.External resolved,
      PlanDisclosure.Profile profile,
      DelegationDefinitions.Grant grant) {
    if (resolved.profile().spawned() && !"copilot".equals(resolved.profile().type())
        || !grant.projects().contains(owner.projectId()))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var fields = new java.util.TreeMap<String, Object>();
    fields.put(
        "owner", List.of(owner.projectId(), owner.conversationId(), PlanDisclosure.PRINCIPAL));
    fields.put("id", grant.id());
    fields.put("config", resolved.snapshot().revision());
    fields.put("authority", generation.apply(profile.billingScope()));
    fields.put("profileRevision", profile.revision());
    fields.put(
        "identity",
        List.of(
            resolved.role().definition().id(),
            resolved.agent(),
            resolved.profile().id(),
            profile.model(),
            resolved.policy().id()));
    fields.put(
        "destination",
        List.of(
            resolved.profile().type(),
            profile.account(),
            profile.registration(),
            profile.billingScope(),
            resolved.profile().billingRoute()));
    fields.put("operations", List.of("dispatch", "snapshot-send"));
    fields.put("expires", grant.expires().toString());
    fields.put("perActivation", grant.perActivation());
    fields.put("lifetime", grant.lifetime());
    fields.put("subjects", grant.subjects().stream().sorted().toList());
    fields.put("projects", grant.projects().stream().sorted().toList());
    fields.put("roles", grant.roles().stream().sorted().toList());
    fields.put("agents", grant.agents().stream().sorted().toList());
    fields.put("profiles", grant.profiles().stream().sorted().toList());
    fields.put("accounts", grant.accounts().stream().sorted().toList());
    fields.put("routes", grant.routes().stream().sorted().toList());
    fields.put("purposes", grant.purposes().stream().sorted().toList());
    fields.put("paths", grant.paths().stream().sorted().toList());
    try {
      return new GrantBook.Candidate(
          PlanDisclosure.scope(owner),
          profile.billingScope(),
          grant.id(),
          resolved.snapshot().revision(),
          dev.mikoto2000.rei.storage.StorageDatabase.JSON.writeValueAsString(fields),
          grant.lifetime());
    } catch (java.io.IOException failure) {
      throw new IllegalStateException(failure);
    }
  }

  Authority prepare(
      ReadingRun owner,
      DelegationAdministration.External resolved,
      PlanDisclosure.Profile profile,
      DelegationDefinitions.Grant grant,
      boolean create,
      String subject,
      String receipt) {
    if (!grant.expires().isAfter(clock.instant())
        || !grant.projects().contains(owner.projectId())
        || (!create && !grant.subjects().contains(subject))
        || !grant.roles().contains(resolved.role().definition().id())
        || !grant.agents().contains(resolved.agent())
        || !grant.profiles().contains(resolved.profile().id())
        || !grant.accounts().contains(profile.account())
        || !grant.routes().contains(resolved.profile().billingRoute()))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var selection =
        book.select(
            candidate(owner, resolved, profile, grant),
            "plan-authority-" + hash(List.of(profile.billingScope())),
            receipt,
            create,
            boot,
            clock.instant());
    String lineage = selection.lineage();
    String digest = selection.digest();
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
            create,
            selection);
    var approver =
        SubAgentRunner.shellDelegationOwner(
            record.run(), owner.conversationId(), owner.projectRoot(), owner.projectId());
    var binding = new DelegationApprovalPort.Binding(lineage, digest, record.deadline());
    var usage = ledger.grantStatus(lineage, clock.instant());
    String summary =
        String.join(
            " | ",
            "copilot".equals(resolved.profile().type())
                ? "Standing Copilot authorization. One isolated tool-free turn per root, provider calls and cost unknown"
                : "Standing Plan HTTP authorization",
            grant.id(),
            "purpose " + selection.purpose(),
            "lineage " + lineage,
            "review " + selection.receipt(),
            "binding " + digest,
            "owner " + owner.projectId() + "/" + owner.conversationId(),
            "role " + resolved.role().definition().id(),
            "profile " + resolved.profile().id(),
            "revision " + resolved.snapshot().revision(),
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
            "copilot".equals(resolved.profile().type())
                ? "fixed snapshot review only, no repairs, no session continuation"
                : "fixed snapshot reviews and bounded repairs; observed tokens and costs");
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
          clock.instant(),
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
    boolean managed = java.util.Set.of("goal", "dag", "scheduler", "dot").contains(document.goal());
    boolean parent = managed || document.goal().equals("parent-run");
    if (managed && !book.managed(profile.billingScope()))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var subject = parent ? document.goal() : PlanDisclosure.PRINCIPAL;
    if (document.expectedResult() != null && !parent)
      throw new DelegationProblem(Code.PROFILE_DENIED);
    var matches =
        resolved.policy().grants().values().stream()
            .filter(g ->
                g.subjects().contains(subject)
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
    return prepare(owner, resolved, profile, matches.getFirst(), false, subject, null);
  }

  void withFence(Authority grant, Runnable action) {
    if (!ledger.grantApproved(grant.lineage(), grant.digest(), grant.decision(), clock.instant()))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    approvals.withPreparedFence(grant.approver(), grant.binding(), grant.decision(), action);
  }
}
