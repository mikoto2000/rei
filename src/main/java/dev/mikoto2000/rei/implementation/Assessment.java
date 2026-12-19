package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.hash;
import static dev.mikoto2000.rei.implementation.Evidence.parse;
import static dev.mikoto2000.rei.implementation.Evidence.same;

import dev.mikoto2000.rei.externalagent.AcceptanceEvaluation;
import dev.mikoto2000.rei.externalagent.ImplementationSpecification;
import java.util.List;

record Assessment(String artifact, String attempt, List<Answer> answers, boolean passed) {
  record Answer(AcceptanceEvaluation evaluation, List<String> missing) {}

  record Judgment(String criterion, String verdict, String reason, List<String> missing) {}

  record Report(String artifact, List<Judgment> criteria) {}

  static Assessment assess(
      ImplementationSpecification spec,
      String artifact,
      LocalAttempt.Result attempt,
      Selection selected) {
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
              var j = matching.getFirst();
              same(
                  j.reason() != null
                      && !j.reason().isBlank()
                      && j.reason().length() <= 512
                      && j.missing() != null
                      && j.missing().size() <= 8
                      && j.missing().stream().allMatch(s -> !s.isBlank() && s.length() <= 256));
              var evidence =
                  new AcceptanceEvaluation(
                      c.id(),
                      j.verdict(),
                      List.of(hash(c), attempt.proof()),
                      j.reason(),
                      selected.evaluator().subject(),
                      artifact);
              return new Answer(evidence, List.copyOf(j.missing()));
            })
            .toList();
    return new Assessment(
        artifact,
        attempt.sample().child(),
        answers,
        answers.stream()
            .allMatch(a -> a.missing().isEmpty() && a.evaluation().status().equals("VERIFIED")));
  }
}
