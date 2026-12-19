package dev.mikoto2000.rei.fixedreview;

import static dev.mikoto2000.rei.fixedreview.Review.Finding;
import static dev.mikoto2000.rei.fixedreview.Review.Report;
import static dev.mikoto2000.rei.fixedreview.Review.Source;
import static dev.mikoto2000.rei.fixedreview.Review.Spec;
import static dev.mikoto2000.rei.fixedreview.Review.hash;
import static dev.mikoto2000.rei.fixedreview.Review.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class ReviewReportTest {
  private final Spec spec = new Spec("DOCUMENT", "v1", List.of("a.md"), List.of("accuracy"), false);
  private final Source source = new Source("source-1", "a.md", hash("literal"), "literal");
  private final String json =
      """
      {"conclusion":"checked","findings":[{"message":"unsupported", "location":"a.md:1",
      "severity":"high","criterion":"accuracy","referenceId":"source-1"}],
      "references":[{"referenceId":"source-1","quote":"literal","path":"a.md","sha256":"HASH"}],
      "unverified":[], "proposals":[]}
      """
          .replace("HASH", source.digest());

  private Report review(String input, List<Finding> old) {
    return ReviewReport.parse("id", 2, spec, List.of(source), old, input);
  }

  @Test
  void missingEvidenceAndWrongLocationNeverBecomeFacts() {
    for (String bad :
        List.of(
            json.replace("literal", "absent"),
            json.replace("a.md:1", "a.md:2"),
            json.replace("accuracy", "new"),
            json.replace("source-1", "source-2"),
            json + "{}"))
      assertThatThrownBy(() -> review(bad, List.of())).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void omissionIsNotResolutionAndNumbersAreNotIdentity() {
    var first = review(json, List.of()).findings();
    var before = first.getFirst();
    assertThat(before.state()).isEqualTo("NEW");
    var continued = review(json, first).findings().getFirst();
    assertThat(continued.id()).isEqualTo(before.id());
    assertThat(continued.state()).isEqualTo("CONTINUING");
    var absent = review(json.replaceFirst("(?s)\\[\\{.+?\\}\\]", "[]"), first);
    assertThat(absent.findings().getFirst().state()).isEqualTo("UNEVALUATED");
  }

  @Test
  void aResolutionRequiresChangedEvidenceAndReappearanceKeepsTheId() {
    var old = review(json, List.of()).findings();
    var changed = new Source("source-1", "a.md", hash("changed"), "changed");
    String answer = json.replace("literal", "changed").replace(source.digest(), changed.digest());
    String resolution = answer.replace("\"severity\"", "\"resolution\":\"RESOLVED\",\"severity\"");
    assertThatThrownBy(() ->
            review(json.replace("\"severity\"", "\"resolution\":\"RESOLVED\",\"severity\""), old))
        .isInstanceOf(IllegalArgumentException.class);
    resolution =
        resolution.replace(
            "\"severity\"", "\"previous\":\"" + old.getFirst().id() + "\",\"severity\"");
    var claim =
        ReviewReport.parse("id", 3, spec, List.of(changed), old, resolution).findings().getFirst();
    assertThat(claim.state()).isEqualTo("RESOLUTION_PROPOSED");
    var resolved = List.of(claim.confirm(claim.proposal().proof()));
    assertThat(resolved.getFirst().state()).isEqualTo("RESOLVED");
    var pending =
        ReviewReport.parse(
                "id",
                3,
                spec,
                List.of(changed),
                old,
                resolution.replace("\"unverified\":[]", "\"unverified\":[\"partial\"]"))
            .findings()
            .getFirst();
    assertThatThrownBy(() -> pending.confirm(pending.proposal().proof()))
        .isInstanceOf(IllegalArgumentException.class);
    var back =
        ReviewReport.parse("id", 4, spec, List.of(source), resolved, json).findings().getFirst();
    assertThat(back.id()).isEqualTo(old.getFirst().id());
    assertThat(back.state()).isEqualTo("REOPENED");
    var different = new Spec("DOCUMENT", "v1", List.of("a.md"), List.of("other"), false);
    var replacement =
        ReviewReport.parse(
            "id", 5, different, List.of(source), old, json.replace("accuracy", "other"));
    assertThat(replacement.findings())
        .extracting(Finding::state)
        .containsExactly("NEW", "OUT_OF_SCOPE");
  }

  @Test
  void refusesNonFixedRepositoryAndOversizedOrAmbiguousManifests() {
    for (var names :
        List.of(
            List.of("a.md"),
            List.of("../a"),
            List.of("a", "a"),
            java.util.stream.IntStream.range(0, 17).mapToObj(i -> "doc" + i).toList())) {
      assertThatThrownBy(() ->
              new Spec(
                  "REPOSITORY",
                  names.equals(List.of("a.md")) ? "branch" : "repo@" + "1".repeat(40),
                  names,
                  List.of("a"),
                  false))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }
}
