package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.hash;
import static dev.mikoto2000.rei.implementation.Evidence.json;
import static dev.mikoto2000.rei.implementation.Evidence.sha;
import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.externalagent.ImplementationSpecification;
import dev.mikoto2000.rei.externalagent.ImplementationSpecification.AcceptanceCriterion;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration.ImplementationBinding;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class AssessmentTest {
  private static final String LITERAL = "after";
  private static final String DESCRIPTION = "contains after";
  private static final String HEADER = "+++ b/note.txt";
  private static final String TEXT = "after\n";
  private static final String QUOTE = "+after";

  @Test
  void verifiesMatchingLiteralEvidence() {
    var assessment = assess(DESCRIPTION, sha(DESCRIPTION), TEXT, QUOTE, List.of());

    assertThat(assessment.passed()).isTrue();
    assertThat(assessment.answers())
        .singleElement()
        .satisfies(answer -> {
          assertThat(answer.modelVerdict()).isEqualTo("VERIFIED");
          assertThat(answer.evaluation().status()).isEqualTo("VERIFIED");
          assertThat(answer.basis().criterionDigest()).isEqualTo(sha(DESCRIPTION));
          assertThat(answer.basis().version()).isEqualTo(sha(TEXT));
          assertThat(answer.basis().quote()).isEqualTo(QUOTE);
          assertThat(answer.missing()).isEmpty();
        });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("insufficientEvidence")
  void aModelVerdictAloneDoesNotProveTheCriterion(
      String problem,
      String description,
      String digest,
      String text,
      String quote,
      List<String> reportedMissing,
      String expectedMissing) {
    var assessment = assess(description, digest, text, quote, reportedMissing);

    assertThat(assessment.passed()).isFalse();
    assertThat(assessment.answers())
        .singleElement()
        .satisfies(answer -> {
          assertThat(answer.modelVerdict()).isEqualTo("VERIFIED");
          assertThat(answer.evaluation().status()).isEqualTo("NOT_VERIFIED");
          assertThat(answer.basis().criterionDigest()).isEqualTo(sha(description));
          assertThat(answer.basis().version()).isEqualTo(sha(text));
          assertThat(answer.missing()).containsExactly(expectedMissing);
        });
  }

  private static Stream<Arguments> insufficientEvidence() {
    String digest = sha(DESCRIPTION);
    String outside = "the build works offline";
    return Stream.of(
        Arguments.of(
            "description", DESCRIPTION, sha("other"), TEXT, QUOTE, List.of(), "CRITERION_DIGEST"),
        Arguments.of(
            "removed", DESCRIPTION, digest, TEXT, "-before", List.of(), "UNIQUE_ADDED_LINE"),
        Arguments.of(
            "outside", outside, sha(outside), TEXT, QUOTE, List.of(), "OUTSIDE_LITERAL_CHECK"),
        Arguments.of("gap", DESCRIPTION, digest, TEXT, QUOTE, List.of("unknown"), "unknown"),
        Arguments.of(
            "ambiguous",
            DESCRIPTION,
            digest,
            "after\nafter\n",
            QUOTE,
            List.of(),
            "UNIQUE_ADDED_LINE"),
        Arguments.of("header", DESCRIPTION, digest, TEXT, HEADER, List.of(), "UNIQUE_ADDED_LINE"));
  }

  private static Assessment assess(
      String description, String digest, String text, String quote, List<String> reportedMissing) {
    var criterion = new AcceptanceCriterion("C1", description);
    var spec =
        new ImplementationSpecification(
            1,
            "Update text",
            List.of(),
            "note.txt",
            List.of("note.txt"),
            List.of(),
            List.of(criterion),
            List.of(),
            "REPLACE_EXISTING_TEXT");
    var addedLines = text.lines().toList();
    var diff =
        new StringBuilder("--- a/note.txt\n")
            .append(HEADER)
            .append('\n')
            .append("@@ -1 +1,")
            .append(addedLines.size())
            .append(" @@\n-before\n");
    for (String line : addedLines) {
      diff.append('+').append(line).append('\n');
    }
    var patch = new WorkArea.Patch(null, sha(text), text, diff.toString(), "patched-tree");
    List<String> logs = List.of("baseline-check", "repeat-check");
    String status = "VERIFIED_CHECKS";
    var tests =
        new WorkArea.Tests(
            "test-environment",
            "literal-v1",
            status,
            logs,
            hash(logs, status, patch.post()),
            hash(patch));
    var artifact =
        new ImplementationService.Artifact("request", 1, "plan", null, null, patch, tests);
    var judgment =
        new Assessment.Judgment("C1", "VERIFIED", "text review", reportedMissing, digest, quote);
    var report = new Assessment.Report(hash(artifact), List.of(judgment));
    var sample =
        new LocalAttempt.Sample(
            "receipt",
            "child",
            "response",
            "test-model",
            json(Map.of("status", "SUCCESS", "result", report)));
    var attempt =
        new LocalAttempt.Result(sample, "proof", new LocalAttempt.Usage("child", 1, 1, 5L, false));
    var binding =
        new ImplementationBinding(
            "evaluator",
            "revision",
            "review",
            "profile",
            "policy",
            "allowed",
            "test-model",
            "fingerprint");
    var evaluator =
        new ImplementationHost.Actor(
            binding,
            "evaluator-subject",
            "controller",
            "runtime",
            "lineage",
            "destination",
            "generation",
            "funding",
            "certificate",
            0,
            true,
            true);
    var selected = new Selection("catalog", "allowed", List.of(), evaluator, "PRIORITY");
    return Assessment.assess(spec, artifact, LITERAL, attempt, selected);
  }
}
