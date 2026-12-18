package dev.mikoto2000.rei.fixedreview;

import static dev.mikoto2000.rei.fixedreview.Review.Finding;
import static dev.mikoto2000.rei.fixedreview.Review.Page;
import static dev.mikoto2000.rei.fixedreview.Review.Report;
import static dev.mikoto2000.rei.fixedreview.Review.Source;
import static dev.mikoto2000.rei.fixedreview.Review.Spec;
import static dev.mikoto2000.rei.fixedreview.Review.check;
import static dev.mikoto2000.rei.fixedreview.Review.field;
import static dev.mikoto2000.rei.fixedreview.Review.valid;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Mechanical evidence checks. No claim of semantic completeness across pages. */
final class ReviewReport {
  private ReviewReport() {}

  static Report parse(
      String id, int revision, Spec spec, List<Source> sources, List<Finding> old, String text) {
    JsonNode response = Review.parse(text, JsonNode.class);
    var quotes = references(response, sources);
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
    var findings = FindingIdentity.match(id, revision, spec, sources, old, items, quotes, unknown);
    return new Report(field(response, "conclusion", 2048), findings, unknown, pages);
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
