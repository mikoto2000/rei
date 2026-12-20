package dev.mikoto2000.rei.fixedreview;

import dev.mikoto2000.rei.storage.ParentBoot;
import java.util.List;
import javax.sql.DataSource;
import static dev.mikoto2000.rei.fixedreview.Review.hash;
import static dev.mikoto2000.rei.fixedreview.Review.json;

/** Historical statuses via the real v2 append fence. No ticket, delivery or adoption authority. */
public final class ReviewSeed {
  public static String response() { return hash("fixed response"); }

  public static void restored(DataSource c) {
    var db = new org.springframework.jdbc.core.JdbcTemplate(c);
    for (int rev : List.of(1, 2, 3)) {
      String saved = db.queryForObject(
          "SELECT event FROM review_revisions WHERE id=? AND rev=?", String.class, "old-review", rev);
      var entry = Review.parse(saved, ReviewHistory.Entry.class);
      var j = entry.job();
      org.assertj.core.api.Assertions.assertThat(j.rev()).isEqualTo(rev);
      org.assertj.core.api.Assertions.assertThat(j.owner().principal()).isEqualTo("A");
      org.assertj.core.api.Assertions.assertThat(entry.result().digest()).isEqualTo(response());
      org.assertj.core.api.Assertions.assertThat(entry.receipt()).isNull();
      org.assertj.core.api.Assertions.assertThat(entry.confirmations()).isNullOrEmpty();
    }
  }

  public static void checkHistory(DataSource source, ParentBoot boot) {
    var history = new ReviewHistory(source, boot);
    history.exclusive(() -> {
      var saved = history.latest("old-review", 3);
      org.assertj.core.api.Assertions.assertThat(saved.receipt()).isNull();
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> history.start(saved.job()))
          .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> history.latest("old-review", 2))
          .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
      String receipt = hash(json(List.of(saved.job().root(), "review", "v1:1:0")));
      org.assertj.core.api.Assertions.assertThatThrownBy(() ->
          dev.mikoto2000.rei.storage.ReviewEvidence.inspect(boot, saved.job().key(), receipt))
          .isInstanceOf(IllegalStateException.class);
      return true;
    });
  }

  public static void create(DataSource source, ParentBoot boot) {
    var history = new ReviewHistory(source, boot);
    var owner = new ReviewService.Selection("project", "session", "project", "A",
        1, 1800000000000L, "reader", "fixed", "evaluator");
    for (int rev : List.of(1, 2, 3)) {
      var spec = new Review.Spec("DOCUMENT", "fixed.txt", List.of("fixed.txt"), List.of("rule"), true);
      var job = new ReviewHistory.Job("old-review", rev, "parent-" + rev, "delivery-" + rev,
          owner, spec, "REVIEW", null, rev == 1 ? null : hash("revision-" + (rev - 1)), 2);
      history.exclusive(() -> {
        history.start(job);
        var basis = new ReviewHistory.Basis("series", rev, "fixed.txt:1", hash("quote"),
            rev == 2 ? "RESOLVED" : "OPEN", rev == 1 ? "NO_MATCH" : "UNIQUE_EVIDENCE", null);
        var index = new ReviewHistory.Index("finding", hash("proof-" + rev),
            List.of("NEW","CONTINUING","REOPENED").get(rev - 1), 1, basis);
        var pending = new ReviewHistory.Index("open", hash("pending-" + rev),
            rev == 1 ? "NEW" : rev == 2 ? "CONTINUING" : "RESOLUTION_PROPOSED", 1,
            new ReviewHistory.Basis("series",rev,"fixed.txt:2",hash("second"),"OPEN",
                rev == 3 ? "MODEL_CLAIM" : rev == 1 ? "NO_MATCH" : "UNIQUE_EVIDENCE",
                rev == 3 ? hash("unconfirmed") : null));
        var result = new ReviewHistory.Version("protected/response", hash("fixed response"),
            "op-" + rev, 7L, List.of(index, pending), "proposal", hash("delta"));
        history.save(new ReviewHistory.Entry(job, 2, "REVIEWABLE", null, result, null,
            null, null, null));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> history.start(job))
            .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
        if (rev == 3) {
          var link = new ReviewHistory.Link(job.id(), rev, result.digest(), null);
          var evaluation = new ReviewHistory.Job(hash(json(List.of("EVALUATE", link))), 1,
              "evaluation", "side", owner, new Review.Spec("DOCUMENT","fixed.txt",spec.paths(),
              spec.criteria(),false), "EVALUATE", link, null, 2);
          history.start(evaluation);
          var independent = new ReviewHistory.Version("protected/evaluation",hash("assessment"),
              "auditor",4L,List.of(),null,null);
          history.save(new ReviewHistory.Entry(evaluation,2,"EVALUATED",null,independent,
              null,null,null,null));
        }
        return null;
      });
    }
  }
}
