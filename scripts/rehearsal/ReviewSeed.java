package dev.mikoto2000.rei.fixedreview;

import dev.mikoto2000.rei.storage.ParentBoot;
import java.util.List;
import javax.sql.DataSource;

/** Event fixtures go through the real v2 append fence and independent witness. */
public final class ReviewSeed {
  public static void create(DataSource source, ParentBoot boot) {
    var history = new ReviewHistory(source, boot);
    var owner = new ReviewService.Selection("project", "session", "project", "A",
        1, 1800000000000L, "reader", "fixed", "evaluator");
    for (int rev : List.of(1, 2)) {
      var spec = new Review.Spec("DOCUMENT", "fixed.txt", List.of("fixed.txt"), List.of("rule"), false);
      var job = new ReviewHistory.Job("old-review", rev, "parent-" + rev, "delivery-" + rev,
          owner, spec, "inspect", null, null, 2);
      history.exclusive(() -> {
        history.start(job);
        var index = new ReviewHistory.Index("finding", Review.hash("proof-" + rev),
            rev == 1 ? "OPEN" : "RECURRED", 1, null);
        var result = new ReviewHistory.Version("protected/response", Review.hash("fixed response"),
            "op-" + rev, 7L, List.of(index), "proposal", Review.hash("delta"));
        history.save(new ReviewHistory.Entry(job, 2, "REVIEWABLE", null, result, null,
            "independent-" + rev, null, null));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> history.start(job))
            .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
        return null;
      });
    }
  }
}
