package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.hash;
import static dev.mikoto2000.rei.implementation.Evidence.parse;
import static dev.mikoto2000.rei.implementation.Evidence.same;
import static dev.mikoto2000.rei.implementation.Evidence.sha;

import dev.mikoto2000.rei.externalagent.AcceptanceEvaluation;
import dev.mikoto2000.rei.externalagent.ImplementationSpecification;
import java.util.ArrayList;
import java.util.List;

record Assessment(String artifact, String attempt, List<Answer> answers, boolean passed) {
  record Answer(
      AcceptanceEvaluation evaluation, String modelVerdict, Basis basis, List<String> missing) {}

  // The Host, never the evaluator, identifies the actual tested version and check.
  record Basis(
      String criterionDigest,
      String file,
      String version,
      String diffDigest,
      int line,
      String quote,
      String recipe,
      String testDigest,
      boolean literalVerified) {}

  record Judgment(
      String criterion,
      String verdict,
      String reason,
      List<String> missing,
      String criterionDigest,
      String quote) {}

  record Report(String artifact, List<Judgment> criteria) {}

  static Assessment assess(
      ImplementationSpecification spec,
      ImplementationService.Artifact fixed,
      String literal,
      LocalAttempt.Result attempt,
      Selection selected) {
    var artifact = hash(fixed);
    var report = parse(attempt.body().toString(), Report.class);
    same(
        artifact.equals(report.artifact())
            && report.criteria().size() == spec.acceptanceCriteria().size());
    var answers =
        spec.acceptanceCriteria().stream()
            .map(c -> {
              var matching =
                  report.criteria().stream().filter(j -> c.id().equals(j.criterion())).toList();
              same(matching.size() == 1);
              return answer(c, matching.getFirst(), fixed, literal, attempt, selected, artifact);
            })
            .toList();
    return new Assessment(
        artifact,
        attempt.sample().child(),
        answers,
        answers.stream()
            .allMatch(a -> a.missing().isEmpty() && a.evaluation().status().equals("VERIFIED")));
  }

  private static Answer answer(
      ImplementationSpecification.AcceptanceCriterion c,
      Judgment j,
      ImplementationService.Artifact fixed,
      String literal,
      LocalAttempt.Result attempt,
      Selection selected,
      String artifact) {
    same(
        j.reason() != null
            && !j.reason().isBlank()
            && j.reason().length() <= 512
            && j.missing() != null
            && j.missing().size() <= 8
            && j.missing().stream().allMatch(s -> !s.isBlank() && s.length() <= 256));
    var missing = new ArrayList<>(j.missing());
    var p = fixed.patch();
    var tests = fixed.tests();
    String criterion = sha(c.description());
    if (!criterion.equals(j.criterionDigest())) missing.add("CRITERION_DIGEST");
    int line = addedLine(p.diff(), j.quote());
    if (line == 0) missing.add("UNIQUE_ADDED_LINE");
    boolean verified =
        "literal-v1".equals(tests.recipe())
            && tests.logs().size() == 2
            && tests.status().equals("VERIFIED_CHECKS")
            && tests.patch().equals(hash(p))
            && p.text().contains(literal)
            && c.description().equals("contains " + literal);
    if (!verified) missing.add("OUTSIDE_LITERAL_CHECK");
    else if (line != 0 && !j.quote().substring(1).contains(literal)) missing.add("UNRELATED_QUOTE");
    var basis =
        new Basis(
            criterion,
            "note.txt",
            p.post(),
            sha(p.diff()),
            line,
            line == 0 ? "" : j.quote(),
            tests.recipe(),
            tests.digest(),
            verified);
    var status =
        "VERIFIED".equals(j.verdict()) && !missing.isEmpty() ? "NOT_VERIFIED" : j.verdict();
    var evidence =
        new AcceptanceEvaluation(
            c.id(),
            status,
            List.of(hash(c), hash(basis), attempt.proof()),
            j.reason(),
            selected.evaluator().subject(),
            artifact);
    return new Answer(evidence, j.verdict(), basis, List.copyOf(missing));
  }

  /** One exact added line in a hunk. Neither a diff header nor removed/context text qualifies. */
  private static int addedLine(String diff, String quote) {
    if (quote == null
        || !quote.startsWith("+")
        || quote.substring(1).isBlank()
        || quote.length() > 1025) return 0;
    var lines = diff.lines().toList();
    int found = 0;
    boolean hunk = false;
    for (int n = 0; n < lines.size(); n++) {
      String line = lines.get(n);
      if (line.startsWith("@@ ")) hunk = true;
      if (hunk && line.equals(quote)) {
        if (found != 0) return 0;
        found = n + 1;
      }
    }
    return found;
  }
}
