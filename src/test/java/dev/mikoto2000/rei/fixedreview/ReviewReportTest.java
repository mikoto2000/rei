package dev.mikoto2000.rei.fixedreview;

import static dev.mikoto2000.rei.fixedreview.Review.*;
import static org.assertj.core.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class ReviewReportTest {
  private final Spec spec = new Spec("DOCUMENT", "v1", List.of("a.md"), List.of("accuracy"), false);
  private final Source source = new Source("source-1","a.md",hash("literal"),"literal");
  private final String json = """
      {"conclusion":"checked","findings":[{"message":"unsupported", "location":"a.md:1",
      "severity":"high","criterion":"accuracy","referenceId":"source-1"}],
      "references":[{"referenceId":"source-1","quote":"literal","path":"a.md","sha256":"HASH"}],
      "unverified":[], "proposals":[]}
      """.replace("HASH",source.digest());

  private Report review(String input,List<Finding> old) {
    return ReviewReport.parse("id", 2, spec, List.of(source), old, input);
  }

  @Test void missingEvidenceAndWrongLocationNeverBecomeFacts() {
    for(String bad:List.of(json.replace("literal","absent"),json.replace("a.md:1","a.md:2"),
        json.replace("accuracy","new"),json.replace("source-1","source-2"),json.replace("HASH","HASH")+"{}"))
      assertThatThrownBy(()->review(bad,List.of())).isInstanceOf(IllegalArgumentException.class);
  }

  @Test void omissionIsNotResolutionAndNumbersAreNotIdentity() {
    var first=review(json,List.of()).findings();
    var before=first.getFirst();
    assertThat(before.state()).isEqualTo("NEW");
    var continued=review(json,first).findings().getFirst();
    assertThat(continued.id()).isEqualTo(before.id());
    assertThat(continued.state()).isEqualTo("CONTINUING");
    var absent=review(json.replaceFirst("(?s)\\[\\{.+?\\}\\]","[]"),first);
    assertThat(absent.findings().getFirst().state()).isEqualTo("UNEVALUATED");
  }
}
