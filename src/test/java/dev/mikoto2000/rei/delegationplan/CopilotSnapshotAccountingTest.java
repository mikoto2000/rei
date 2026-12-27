package dev.mikoto2000.rei.delegationplan;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CopilotSnapshotAccountingTest {
  private static final String CALLS = "[{\"request\":\"fixture\",\"input\":10,\"output\":4}]";
  private static final String JOURNAL = "{\"calls\":" + CALLS + "}";
  private static final CopilotSnapshot.ObservedAccounting OBSERVED =
      new CopilotSnapshot.ObservedAccounting(CALLS, 14L);

  @Test
  void partialAndUnknownCountersKeepFinalUsageUnknown() {
    OBSERVED.requirePreserved(journal(JOURNAL, "14"), null);
    String calls = "[{\"request\":\"fixture\",\"input\":null,\"output\":null}]";
    var unknown = new CopilotSnapshot.ObservedAccounting(calls, null);
    unknown.requirePreserved(journal("{\"calls\":" + calls + "}", null), null);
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
          JOURNAL + "{}"
        }) {
      assertConflict(() -> OBSERVED.requirePreserved(journal(malformed, "14"), null));
    }
    assertConflict(() -> OBSERVED.requirePreserved(journal(JOURNAL, "15"), null));
    String overflowing = "[{\"request\":\"fixture\",\"input\":9223372036854775807,\"output\":1}]";
    var invalid = new CopilotSnapshot.ObservedAccounting(overflowing, Long.MIN_VALUE);
    assertConflict(() ->
        invalid.requirePreserved(
            journal("{\"calls\":" + overflowing + "}", "-9223372036854775808"), null));
  }

  @Test
  void coherentRewriteAndInventedFinalTokensAreConflicts() {
    assertConflict(
        () -> OBSERVED.requirePreserved(journal(JOURNAL.replace("10", "11"), "15"), null));
    assertConflict(() -> OBSERVED.requirePreserved(journal(JOURNAL, "14"), 14L));
    assertConflict(() -> OBSERVED.requirePreserved(Map.of(), null));
  }

  private static Map<String, String> journal(String samples, String subtotal) {
    var journal = new HashMap<String, String>();
    journal.put("usage_samples", samples);
    journal.put("observed_tokens", subtotal);
    return journal;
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
