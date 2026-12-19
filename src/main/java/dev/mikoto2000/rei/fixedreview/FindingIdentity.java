package dev.mikoto2000.rei.fixedreview;

import static dev.mikoto2000.rei.fixedreview.Review.check;
import static dev.mikoto2000.rei.fixedreview.Review.field;
import static dev.mikoto2000.rei.fixedreview.Review.hash;
import static dev.mikoto2000.rei.fixedreview.Review.json;

import com.fasterxml.jackson.databind.JsonNode;
import dev.mikoto2000.rei.fixedreview.Review.Evidence;
import dev.mikoto2000.rei.fixedreview.Review.Finding;
import dev.mikoto2000.rei.fixedreview.Review.Resolution;
import dev.mikoto2000.rei.fixedreview.Review.Source;
import dev.mikoto2000.rei.fixedreview.Review.Spec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Match a whole batch before assigning IDs. Output order cannot break ties. */
final class FindingIdentity {
  private FindingIdentity() {}

  private record Observation(
      Source source,
      String location,
      String criterion,
      String message,
      String severity,
      Evidence evidence,
      String prior,
      boolean resolution) {
    boolean compatible(Finding f) {
      return f.evidence().series().equals(evidence.series()) && f.criterion().equals(criterion);
    }

    boolean exact(Finding f) {
      return compatible(f)
          && f.message().equals(message)
          && f.evidence().quote().equals(evidence.quote());
    }
  }

  static List<Finding> match(
      String id,
      int revision,
      Spec spec,
      List<Source> sources,
      List<Finding> old,
      JsonNode items,
      Map<String, String> quotes,
      List<String> unknown) {
    var previous = new LinkedHashMap<String, Finding>();
    for (var f : old) check(previous.put(f.id(), f) == null);
    var counts = new HashMap<String, Integer>();
    for (var item : items) counts.merge(field(item, "referenceId", 40), 1, Integer::sum);
    var batch = new ArrayList<Observation>();
    var links = new HashMap<String, Integer>();
    for (var item : items) {
      String key = field(item, "referenceId", 40);
      var src =
          sources.stream()
              .filter(s -> s.id().equals(key))
              .findFirst()
              .orElseThrow(() -> new IllegalArgumentException("Unknown material"));
      check(item.has("quote") || counts.get(key) == 1);
      String quote = item.has("quote") ? field(item, "quote", 2048) : quotes.get(key);
      int start = src.text().indexOf(quote);
      String location = field(item, "location", 550);
      check(
          start >= 0
              && src.text().indexOf(quote, start + 1) < 0
              && location.equals(
                  src.path()
                      + ":"
                      + (1
                          + src.text()
                              .substring(0, start)
                              .chars()
                              .filter(c -> c == '\n')
                              .count())));
      String criterion = field(item, "criterion", 256);
      String severity = field(item, "severity", 16);
      check(
          spec.criteria().contains(criterion)
              && Set.of("high", "medium", "low", "info", "critical").contains(severity));
      var scope = spec.scope();
      var evidence =
          new Evidence(
              spec.series(src.path()),
              revision,
              quote,
              start,
              scope.declaredSha(),
              scope.gitVerification());
      String prior = item.has("previous") ? field(item, "previous", 64) : null;
      var o =
          new Observation(
              src,
              location,
              criterion,
              field(item, "message", 1024),
              severity,
              evidence,
              prior,
              item.has("resolution"));
      if (prior != null) check(previous.containsKey(prior) && o.compatible(previous.get(prior)));
      if (o.resolution()) check(prior != null && "RESOLVED".equals(field(item, "resolution", 16)));
      batch.add(o);
      for (var f : old)
        if (f.id().equals(prior) || o.exact(f)) links.merge(f.id(), 1, Integer::sum);
    }
    var used = new HashSet<String>();
    var findings = new ArrayList<Finding>();
    for (var o : batch) {
      var candidates = old.stream().filter(f -> o.exact(f) || f.id().equals(o.prior())).toList();
      var before =
          candidates.size() == 1 && links.get(candidates.getFirst().id()) == 1
              ? candidates.getFirst()
              : null;
      if (o.resolution()) {
        check(before != null);
        findings.add(propose(id, o, before, unknown, spec));
        used.add(before.id());
        continue;
      }
      var src = o.source();
      boolean matched = before != null && o.exact(before);
      String key =
          matched
              ? before.id()
              : hash(
                  json(
                      List.of(
                          id,
                          revision,
                          findings.size(),
                          o.evidence(),
                          o.message(),
                          o.criterion())));
      String state = "NEW";
      if (matched) {
        used.add(key);
        state =
            "RESOLVED".equals(before.lifecycle())
                ? "REOPENED"
                : before.digest().equals(src.digest()) && before.location().equals(o.location())
                    ? "CONTINUING"
                    : "CHANGED";
      }
      String reason =
          matched ? "UNIQUE_EVIDENCE" : candidates.isEmpty() ? "NO_MATCH" : "UNVERIFIED_CANDIDATE";
      findings.add(
          new Finding(
              key,
              matched ? before.discovered() : revision,
              state,
              src.path(),
              src.id(),
              src.digest(),
              o.location(),
              hash(o.evidence().quote()),
              o.criterion(),
              o.severity(),
              o.message(),
              o.evidence(),
              reason,
              candidates.stream().map(Finding::id).toList(),
              "OPEN",
              null));
    }
    for (var f : old)
      if (!used.contains(f.id())) {
        boolean inScope =
            spec.paths().contains(f.path())
                && spec.series(f.path()).equals(f.evidence().series())
                && spec.criteria().contains(f.criterion());
        findings.add(
            f.transition(
                inScope ? "UNEVALUATED" : "OUT_OF_SCOPE",
                "NOT_REASSESSED",
                f.lifecycle().equals("RESOLVED") ? f.proposal() : null));
      }
    check(
        findings.size() <= 256
            && findings.stream().map(Finding::id).distinct().count() == findings.size());
    return List.copyOf(findings);
  }

  private static Finding propose(
      String id, Observation o, Finding f, List<String> unknown, Spec spec) {
    var src = o.source();
    check(
        "OPEN".equals(f.lifecycle())
            && f.message().equals(o.message())
            && !src.digest().equals(f.digest())
            && !src.text().contains(f.evidence().quote())
            && !f.quoteHash().equals(hash(o.evidence().quote())));
    // Only a single-file literal check is independent of host build/discovery checks.
    boolean eligible =
        unknown.isEmpty()
            || (spec.kind().equals("REPOSITORY")
                && f.criterion().equals("literal")
                && unknown.equals(List.of("No build, tests or repository discovery")));
    String proof =
        hash(
            json(
                List.of(
                    id,
                    f.id(),
                    f.evidence(),
                    f.digest(),
                    src.digest(),
                    o.location(),
                    o.evidence())));
    var proposal =
        new Resolution(
            src.path(),
            src.id(),
            src.digest(),
            o.location(),
            hash(o.evidence().quote()),
            o.evidence(),
            proof,
            eligible);
    return f.transition("RESOLUTION_PROPOSED", "MODEL_CLAIM", proposal);
  }
}
