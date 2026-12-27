package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.storage.ProtectedDelegationSnapshots;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.subagent.ExternalDelegationContentGuard;
import dev.mikoto2000.rei.subagent.PlanReviewResultContract;
import dev.mikoto2000.rei.subagent.SubAgentDefinition;
import dev.mikoto2000.rei.subagent.SubAgentOutput;
import dev.mikoto2000.rei.subagent.SubAgentResult;
import dev.mikoto2000.rei.subagent.ValidationError;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Raw terminal evidence and a host-validated result are independent protected records. */
final class ProtectedPlanOutcomes implements FixedSnapshotOperation.Outcomes {
  private final ProtectedDelegationSnapshots storage;
  private final SqliteDelegationLedger.Scope owner;
  private final String attempt;
  private final PlanDisclosure.Document document;
  private final SubAgentDefinition definition;
  private final Clock clock;
  private final Instant started;
  private final java.util.function.Consumer<String> reviewCheck;

  ProtectedPlanOutcomes(
      ProtectedDelegationSnapshots storage,
      SqliteDelegationLedger.Scope owner,
      String attempt,
      PlanDisclosure.Document document,
      SubAgentDefinition definition,
      Clock clock) {
    this(storage, owner, attempt, document, definition, clock, null);
  }

  ProtectedPlanOutcomes(
      ProtectedDelegationSnapshots storage,
      SqliteDelegationLedger.Scope owner,
      String attempt,
      PlanDisclosure.Document document,
      SubAgentDefinition definition,
      Clock clock,
      java.util.function.Consumer<String> reviewCheck) {
    this.reviewCheck = reviewCheck;
    this.storage = storage;
    this.owner = owner;
    this.attempt = attempt;
    this.document = document;
    this.definition = definition;
    this.clock = clock;
    this.started = clock.instant();
  }

  @Override
  public String preserve(SnapshotObservation result) {
    return save(result.evidence());
  }

  @Override
  public FixedSnapshotOperation.Validation validate(SnapshotObservation result) {
    if (result.text() == null
        || ExternalDelegationContentGuard.hasUnmaskedCredentials(result.text()))
      throw new IllegalArgumentException("Restricted review result");
    var errors = new ArrayList<ValidationError>();
    var expected =
        document.expectedResult() == null
            ? tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()
            : dev.mikoto2000.rei.subagent.ExpectedOutputConditions.validate(
                document.expectedResult(), definition.resultSchema());
    var parsed =
        PlanReviewResultContract.verify(
            result.text(), definition, expected, document.sources(), errors, true);
    if (!errors.isEmpty() || parsed == null || parsed.status() != SubAgentOutput.Status.SUCCESS)
      throw new dev.mikoto2000.rei.subagent.SubAgentValidationException(errors);
    var accepted =
        new SubAgentResult(
            document.agent(),
            attempt,
            SubAgentResult.Status.COMPLETED,
            parsed.summary(),
            started,
            clock.instant(),
            parsed,
            List.of());
    if (reviewCheck != null) reviewCheck.accept(result.text());
    return new FixedSnapshotOperation.Validation(
        save(reviewCheck == null ? parsed.summary() : result.text()), accepted);
  }

  private String save(Object value) {
    try {
      return storage.save(owner, StorageDatabase.JSON.writeValueAsBytes(value)).encoded();
    } catch (java.io.IOException error) {
      throw new IllegalStateException("Cannot preserve protected result", error);
    }
  }

  void requireCommittedSummary(SqliteDelegationLedger.Operation operation, SubAgentResult result) {
    var ref = ProtectedDelegationSnapshots.Ref.parse(operation.validatedRef());
    try {
      var summary = StorageDatabase.JSON.readValue(storage.read(owner, ref), String.class);
      if (result.status() != SubAgentResult.Status.COMPLETED || !result.output().equals(summary))
        throw new DelegationProblem(DelegationProblem.Code.CONFLICT);
    } catch (java.io.IOException invalid) {
      throw new IllegalStateException("Protected result unreadable", invalid);
    }
  }
}
