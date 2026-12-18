package dev.mikoto2000.rei.fixedreview;

import static dev.mikoto2000.rei.fixedreview.Review.Finding;
import static dev.mikoto2000.rei.fixedreview.Review.Page;
import static dev.mikoto2000.rei.fixedreview.Review.Report;
import static dev.mikoto2000.rei.fixedreview.Review.Source;
import static dev.mikoto2000.rei.fixedreview.Review.Spec;
import static dev.mikoto2000.rei.fixedreview.Review.check;
import static dev.mikoto2000.rei.fixedreview.Review.field;
import static dev.mikoto2000.rei.fixedreview.Review.hash;
import static dev.mikoto2000.rei.fixedreview.Review.json;
import static dev.mikoto2000.rei.fixedreview.Review.valid;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Mechanical evidence checks. No claim of semantic completeness across pages. */
final class ReviewReport {
  private ReviewReport() {}

  static Report parse(
      String id, int revision, Spec spec, List<Source> sources, List<Finding> old, String text) {
    JsonNode response = Review.parse(text, JsonNode.class);
    var quotes = references(response, sources);
    var previous = new LinkedHashMap<String, Finding>();
    for (var finding : old) check(previous.put(finding.id(), finding) == null);
    var findings = new ArrayList<Finding>();
    var items = response.path("findings");
    check(
        items.isArray()
            && items.size() <= 128
            && response.path("proposals").isArray()
            && response.path("proposals").isEmpty()
            && response.path("unverified").isArray());
    var unknown = new ArrayList<String>();
    for (var item : response.path("unverified")) {
      check(valid(item.textValue(), 512) && unknown.size() < 64);
      unknown.add(item.textValue());
    }
    if (spec.kind().equals("REPOSITORY")) unknown.add("No build, tests or repository discovery");
    if (sources.size() > 1) unknown.add("Cross-source meaning not independently verified");
    var pages = new ArrayList<Page>();
    if (spec.kind().equals("TUTORIAL")) {
      unknown.add("No exercise execution or verification of referenced files");
      var knowledge = new java.util.LinkedHashSet<String>();
      for (var file : sources) {
        var chapter =
            dev.mikoto2000.rei.externalagent.BeginnerMaterialAnalyzer.fixedChapter(
                file.path(), file.text(), knowledge);
        var required =
            java.util.stream.Stream.concat(
                    chapter.required().stream(), chapter.implicitPrerequisites().stream())
                .map(e -> e.value())
                .distinct()
                .toList();
        for (var term : required)
          if (!knowledge.contains(term)) unknown.add("Prerequisite not established: " + term);
        var explained = chapter.explained().stream().map(e -> e.value()).toList();
        pages.add(
            new Page(
                file.path(),
                file.digest(),
                required,
                explained,
                chapter.environment().stream().map(e -> e.value()).toList()));
        knowledge.addAll(explained);
      }
    }
    for (var item : items) {
      var source = source(sources, field(item, "referenceId", 40));
      String quote = quotes.get(source.id());
      String criterion = field(item, "criterion", 256);
      String location = field(item, "location", 550);
      String message = field(item, "message", 1024);
      String severity = field(item, "severity", 16);
      check(
          spec.criteria().contains(criterion)
              && Set.of("high", "medium", "low", "info", "critical").contains(severity));
      int offset = source.text().indexOf(quote);
      check(
          offset >= 0
              && source.text().indexOf(quote, offset + 1) < 0
              && location.equals(
                  source.path()
                      + ":"
                      + (1
                          + source
                              .text()
                              .substring(0, offset)
                              .chars()
                              .filter(ch -> ch == '\n')
                              .count())));
      var same =
          previous.values().stream()
              .filter(f ->
                  f.path().equals(source.path())
                      && f.criterion().equals(criterion)
                      && f.message().equals(message))
              .toList();
      String prior = item.has("previous") ? field(item, "previous", 128) : null;
      check(prior != null || same.size() < 2);
      if (prior == null && same.size() == 1) prior = same.getFirst().id();
      var before = prior == null ? null : previous.remove(prior);
      check(
          prior == null
              || before != null
                  && before.path().equals(source.path())
                  && before.criterion().equals(criterion)
                  && before.message().equals(message));
      boolean resolved = item.has("resolution");
      if (resolved)
        check(
            "RESOLVED".equals(field(item, "resolution", 16))
                && before != null
                && !before.digest().equals(source.digest())
                && !before.quoteHash().equals(hash(quote))
                && unknown.stream().noneMatch(criterion::equals));
      String state =
          before == null
              ? "NEW"
              : resolved
                  ? "RESOLVED"
                  : before.state().equals("RESOLVED")
                      ? "REOPENED"
                      : before.digest().equals(source.digest())
                              && before.quoteHash().equals(hash(quote))
                              && before.location().equals(location)
                          ? "CONTINUING"
                          : "CHANGED";
      findings.add(
          new Finding(
              before == null
                  ? hash(json(List.of(id, revision, findings.size(), message, location)))
                  : before.id(),
              before == null ? revision : before.discovered(),
              state,
              source.path(),
              source.id(),
              source.digest(),
              location,
              hash(quote),
              criterion,
              severity,
              message));
    }
    for (var before : previous.values()) {
      boolean included =
          spec.paths().contains(before.path()) && spec.criteria().contains(before.criterion());
      findings.add(before.state(included ? "UNEVALUATED" : "OUT_OF_SCOPE"));
    }
    check(
        findings.size() <= 256
            && findings.stream().map(Finding::id).distinct().count() == findings.size());
    return new Report(field(response, "conclusion", 2048), findings, unknown, pages);
  }

  private static Source source(List<Source> sources, String id) {
    return sources.stream()
        .filter(s -> s.id().equals(id))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Reference outside manifest"));
  }

  static java.util.Map<String, String> references(JsonNode response, List<Source> sources) {
    var refs = response.path("references");
    check(refs.isArray() && refs.size() == sources.size());
    var quotes = new HashMap<String, String>();
    for (int i = 0; i < sources.size(); i++) {
      var src = sources.get(i);
      var ref = refs.get(i);
      String quote = ref.path("quote").textValue();
      check(
          src.id().equals(ref.path("referenceId").textValue())
              && src.path().equals(ref.path("path").textValue())
              && src.digest().equals(ref.path("sha256").textValue())
              && valid(quote, 2048)
              && src.text().contains(quote));
      quotes.put(src.id(), quote);
    }
    return quotes;
  }
}
