package dev.mikoto2000.rei.delegationplan;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import org.junit.jupiter.api.Test;

class CopilotSnapshotAccountingTest {
  private static final String OBSERVED =
      """
      {"calls":[{"request":"fixture","input":10,"output":4}]}
      """;

  @Test
  void partialAndUnknownCountersKeepFinalUsageUnknown() {
    var partial = new CopilotSnapshot.Accounting(OBSERVED, "14");
    partial.requirePreserved(partial, null);
    var unknown =
        new CopilotSnapshot.Accounting(
            """
            {"calls":[{"request":"fixture","input":null,"output":null}]}
            """,
            null);
    unknown.requirePreserved(unknown, null);
  }

  @Test
  void matchingButMalformedOrInconsistentAccountingIsAConflict() {
    for (String malformed :
        new String[] {
          "{broken",
          "null",
          "[]",
          "{\"calls\":{}}",
          "{\"calls\":[{\"request\":\"fixture\",\"input\":\"10\",\"output\":4}]}",
          "{\"calls\":[{\"request\":\"fixture\",\"input\":-1,\"output\":14}]}",
          "{\"calls\":[{\"request\":\"fixture\",\"input\":9223372036854775807,\"output\":1}]}",
          "{\"calls\":[{\"request\":\"fixture\",\"input\":3,\"input\":10,\"output\":4}]}",
          OBSERVED + "{}"
        }) {
      var value = new CopilotSnapshot.Accounting(malformed, "14");
      assertConflict(() -> value.requirePreserved(value, null));
    }
    var inconsistent = new CopilotSnapshot.Accounting(OBSERVED, "15");
    assertConflict(() -> inconsistent.requirePreserved(inconsistent, null));
  }

  @Test
  void coherentRewriteAndInventedFinalTokensAreConflicts() {
    var accepted = new CopilotSnapshot.Accounting(OBSERVED, "14");
    var rewritten = new CopilotSnapshot.Accounting(OBSERVED.replace("10", "11"), "15");
    assertConflict(() -> rewritten.requirePreserved(accepted, null));
    assertConflict(() -> accepted.requirePreserved(accepted, 14L));
    assertConflict(() -> accepted.requirePreserved(null, null));
  }

  private static void assertConflict(Runnable work) {
    assertThatThrownBy(work::run)
        .isInstanceOfSatisfying(
            DelegationProblem.class,
            error ->
                org.assertj.core.api.Assertions.assertThat(error.code())
                    .isEqualTo(DelegationProblem.Code.CONFLICT));
  }
}
