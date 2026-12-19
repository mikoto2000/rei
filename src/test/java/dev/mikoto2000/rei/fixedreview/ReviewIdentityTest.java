package dev.mikoto2000.rei.fixedreview;

import static dev.mikoto2000.rei.fixedreview.Review.Finding;
import static dev.mikoto2000.rei.fixedreview.Review.Source;
import static dev.mikoto2000.rei.fixedreview.Review.Spec;
import static dev.mikoto2000.rei.fixedreview.Review.hash;
import static dev.mikoto2000.rei.fixedreview.Review.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReviewIdentityTest {
  private final Spec spec =
      new Spec("DOCUMENT", "manual", List.of("a"), List.of("accuracy"), false);

  private static Map<String, String> at(int line, String quote, String message, String... options) {
    var item =
        new HashMap<>(
            Map.of(
                "referenceId",
                "source-1",
                "location",
                "a:" + line,
                "criterion",
                "accuracy",
                "quote",
                quote,
                "message",
                message,
                "severity",
                "high"));
    for (int i = 0; i < options.length; i += 2) item.put(options[i], options[i + 1]);
    return item;
  }

  private static List<Finding> parse(
      Spec spec, int rev, String text, List<Finding> old, List<?> items, String... unknown) {
    var source = new Source("source-1", "a", hash(text), text);
    var refs =
        List.of(
            Map.of(
                "path",
                "a",
                "sha256",
                source.digest(),
                "referenceId",
                source.id(),
                "quote",
                text.lines().findFirst().orElseThrow()));
    return ReviewReport.parse(
            "id",
            rev,
            spec,
            List.of(source),
            old,
            json(
                Map.of(
                    "references",
                    refs,
                    "findings",
                    items,
                    "proposals",
                    List.of(),
                    "conclusion",
                    "ok",
                    "unverified",
                    List.of(unknown))))
        .findings();
  }

  private final Map<String, String> a = at(1, "alpha", "missing");
  private final Map<String, String> b = at(2, "beta", "missing");

  @Test
  void perFindingEvidenceAndPositionsRemainDistinct() {
    var old = parse(spec, 1, "alpha\nbeta", List.of(), List.of(a, b));
    assertThat(old).extracting(Finding::quoteHash).containsExactly(hash("alpha"), hash("beta"));
    assertThat(old).extracting(Finding::id).doesNotHaveDuplicates();
    var next =
        parse(
            spec,
            2,
            "beta\nalpha",
            old,
            List.of(at(1, "beta", "missing"), at(2, "alpha", "missing")));
    assertThat(next).extracting(Finding::id).containsExactly(old.get(1).id(), old.get(0).id());
    assertThat(next).extracting(Finding::state).containsOnly("CHANGED");
  }

  @Test
  void sameMessageIsNotProofAndSameLocationIsNotProof() {
    var old = parse(spec, 1, "alpha", List.of(), List.of(a));
    for (var next :
        List.of(
            parse(spec, 2, "beta", old, List.of(at(1, "beta", "missing"))),
            parse(spec, 2, "alpha", old, List.of(at(1, "alpha", "other"))))) {
      assertThat(next).extracting(Finding::state).containsExactly("NEW", "UNEVALUATED");
      assertThat(next.getFirst().id()).isNotEqualTo(old.getFirst().id());
    }
  }

  @Test
  void noCrossSeriesInheritance() {
    var first = new Spec("REPOSITORY", "A@" + "1".repeat(40), spec.paths(), spec.criteria(), false);
    var old = parse(first, 1, "alpha", List.of(), List.of(a));
    var other = new Spec("REPOSITORY", "B@" + "1".repeat(40), spec.paths(), spec.criteria(), false);
    for (var target : List.of(spec, other))
      assertThat(parse(target, 2, "alpha", old, List.of(a)))
          .extracting(Finding::state)
          .containsExactly("NEW", "OUT_OF_SCOPE");
  }

  @Test
  void rejectsUnknownPriorAndMissingOrAmbiguousEvidence() {
    for (var item :
        List.of(
            at(1, "absent", "missing"),
            at(1, "alpha", "missing", "previous", "x"),
            at(1, "", "missing")))
      assertThatThrownBy(() -> parse(spec, 1, "alpha", List.of(), List.of(item)))
          .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> parse(spec, 1, "alpha\nalpha", List.of(), List.of(a)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void modelCannotConfirmResolutionOnBehalfOfTheOwner() {
    var old = parse(spec, 1, "alpha", List.of(), List.of(a));
    var claim =
        at(1, "fixed", "missing", "previous", old.getFirst().id(), "resolution", "RESOLVED");
    var next = parse(spec, 2, "fixed", old, List.of(claim));
    assertThat(next.getFirst().state()).isEqualTo("RESOLUTION_PROPOSED");
  }

  @Test
  void explicitRewordingAndSplitsAreCandidatesOnly() {
    var old = parse(spec, 1, "alpha", List.of(), List.of(a));
    String key = old.getFirst().id();
    var reword = at(1, "alpha", "absent", "previous", key);
    var next = parse(spec, 2, "alpha", old, List.of(reword));
    assertThat(next.getFirst().match()).isEqualTo("UNVERIFIED_CANDIDATE");
    assertThat(next.getFirst().candidates()).containsExactly(key);
    assertThat(next.getFirst().id()).isNotEqualTo(key);
    var split = parse(spec, 2, "alpha", old, List.of(reword, a));
    assertThat(split).extracting(Finding::state).containsExactly("NEW", "NEW", "UNEVALUATED");
    var ambiguous = parse(spec, 3, "alpha", split, List.of(a));
    assertThat(ambiguous.getFirst().candidates()).hasSize(2);
    assertThat(ambiguous.getFirst().match()).isEqualTo("UNVERIFIED_CANDIDATE");
    var sameLine = parse(spec, 1, "alpha beta", List.of(), List.of(a, at(1, "beta", "other")));
    assertThat(sameLine).extracting(Finding::id).doesNotHaveDuplicates();
    assertThat(sameLine).extracting(f -> f.evidence().offset()).containsExactly(0, 6);
  }

  @Test
  void omissionsAndScopeChangesDoNotEraseAConfirmedResolution() {
    var old = parse(spec, 1, "alpha", List.of(), List.of(a));
    String id = old.getFirst().id();
    var claim = at(1, "fixed", "missing", "previous", id, "resolution", "RESOLVED");
    var fresh = parse(spec, 2, "fixed", old, List.of(claim)).getFirst();
    assertThatThrownBy(() -> fresh.confirm("incorrect"))
        .isInstanceOf(IllegalArgumentException.class);
    var done = fresh.confirm(fresh.proposal().proof());
    var other = new Spec("DOCUMENT", "manual", spec.paths(), List.of("another"), false);
    for (var scope : List.of(spec, other)) {
      var omitted = parse(scope, 3, "fixed", List.of(done), List.of());
      assertThat(omitted.getFirst().state())
          .isEqualTo(scope == spec ? "UNEVALUATED" : "OUT_OF_SCOPE");
      assertThat(omitted.getFirst().lifecycle()).isEqualTo("RESOLVED");
      assertThat(omitted.getFirst().proposal()).isEqualTo(done.proposal());
      var back = parse(spec, 4, "alpha", omitted, List.of(a));
      assertThat(back.getFirst().state()).isEqualTo("REOPENED");
      assertThat(back.getFirst().id()).isEqualTo(id);
      var again = parse(spec, 5, "fixed", back, List.of(claim)).getFirst();
      var confirmed = again.confirm(again.proposal().proof());
      assertThat(parse(spec, 6, "alpha", List.of(confirmed), List.of(a)).getFirst().state())
          .isEqualTo("REOPENED");
    }
    var missed = parse(spec, 2, "fixed", old, List.of());
    assertThat(missed.getFirst().lifecycle()).isEqualTo("OPEN");
    assertThat(parse(spec, 3, "alpha", missed, List.of(a)).getFirst().state())
        .isEqualTo("CONTINUING");
    assertThatThrownBy(() -> parse(spec, 2, "fixed alpha", old, List.of(claim)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            parse(
                spec,
                2,
                "alpha",
                old,
                List.of(at(1, "alp", "missing", "previous", id, "resolution", "RESOLVED"))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void unknownImpactBlocksConfirmationExceptForIndependentLiteralChecks() {
    for (String criterion : List.of("literal", "accuracy")) {
      var repo =
          new Spec("REPOSITORY", "A@" + "a".repeat(40), spec.paths(), List.of(criterion), false);
      var old =
          parse(
              repo,
              1,
              "alpha",
              List.of(),
              List.of(at(1, "alpha", "missing", "criterion", criterion)));
      var claim =
          at(
              1,
              "fixed",
              "missing",
              "criterion",
              criterion,
              "previous",
              old.getFirst().id(),
              "resolution",
              "RESOLVED");
      var pending = parse(repo, 2, "fixed", old, List.of(claim)).getFirst();
      assertThat(pending.proposal().eligible()).isEqualTo(criterion.equals("literal"));
      var unverified = parse(repo, 2, "fixed", old, List.of(claim), "unknown").getFirst();
      assertThat(unverified.proposal().eligible()).isFalse();
      assertThatThrownBy(() -> unverified.confirm(unverified.proposal().proof()))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void gitDeclarationCannotDetermineMaterialVersion() {
    var first = new Spec("REPOSITORY", "A@" + "1".repeat(40), spec.paths(), spec.criteria(), false);
    var old = parse(first, 1, "alpha", List.of(), List.of(a));
    for (String sha : List.of("1".repeat(40), "a".repeat(64))) {
      var declared = new Spec("REPOSITORY", "A@" + sha, spec.paths(), spec.criteria(), false);
      for (var text : List.of("alpha", "alpha changed")) {
        var next = parse(declared, 2, text, old, List.of(a)).getFirst();
        assertThat(next.id()).isEqualTo(old.getFirst().id());
        assertThat(next.state()).isEqualTo(text.equals("alpha") ? "CONTINUING" : "CHANGED");
        assertThat(next.evidence().declaredSha()).isEqualTo(sha);
        assertThat(next.evidence().gitVerification()).isEqualTo("UNVERIFIED");
        assertThat(next.digest()).isEqualTo(hash(text));
      }
    }
  }
}
