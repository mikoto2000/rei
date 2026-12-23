package dev.mikoto2000.rei.fixedreview;

import static org.assertj.core.api.Assertions.*;
import dev.mikoto2000.rei.checkpoint.*;
import dev.mikoto2000.rei.core.TextChangeSetRepository;
import dev.mikoto2000.rei.core.TextChangeSetService;
import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.delegationplan.PlanShellExecution;
import dev.mikoto2000.rei.externalagent.ExternalReviewRepository;
import dev.mikoto2000.rei.storage.*;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

public final class ProposalHistory {
  public static void check(Path root, DataSource c, StorageDatabase db, PlanShellExecution plans, String mode)
      throws Exception {
    var origin = new PersistentCheckpointRepository(c, new CheckpointProperties()).parentOrigin();
    var dir = root.resolve("independent");
    if (mode.equals("foreign")) {
      assertThatThrownBy(() -> {
        try (var unexpected = new ParentBoot(db, origin, dir)) {
          throw new AssertionError("foreign activation " + unexpected.getClass());
        }
      }).isInstanceOf(IllegalStateException.class).hasMessage("Parent activation closed or inconsistent");
      OwnerProof.closed(db);
      return;
    }
    assertThat(mode).isIn("read", "stop", "stopped");
    var clock = Clock.systemUTC();
    var changes = new TextChangeSetService(new TextChangeSetRepository(c));
    var active = new AtomicBoolean(true);
    var jdbc = new JdbcTemplate(c);
    try (var boot = new ParentBoot(db, origin, dir)) {
      var history = new ReviewHistory(c, boot);
      var entries = history.exclusive(() -> jdbc.queryForList("SELECT id FROM review_jobs", String.class)
          .stream().map(id -> history.latest(id, 1)).toList());
      assertThat(entries).hasSize(2);
      var base = entries.stream().filter(e -> e.job().purpose().equals("REVIEW")).findFirst().orElseThrow();
      var fix = entries.stream().filter(e -> e.job().purpose().equals("PROPOSE")).findFirst().orElseThrow();
      var selected = base.job().owner();
      var project = new ProjectContext(selected.project(), "synthetic", root.resolve("project"));
      assertThat(Path.of(selected.root())).isEqualTo(project.root());
      assertThat(fix.job().owner()).isEqualTo(selected);
      assertThat(fix.job().from().id()).isEqualTo(base.job().id());
      assertThat(fix.job().from().revision()).isOne();
      assertThat(fix.job().from().digest()).isEqualTo(base.result().digest());
      assertThat(base.receipt()).isNotBlank();
      assertThat(fix.ticket().plan().plan()).isNotEqualTo(base.ticket().plan().plan());
      var owner = SubAgentRunner.shellDelegationOwner("review-command", selected.session(),
          project.root(), project.id());
      var review = new ReviewService(c, boot, plans, clock, o -> active.get() ? selected : null,
          changes::reviewProposal);
      var old = new ExternalReviewRepository(c, clock);
      var prior = old.list(project.id()).stream().filter(e -> e.previousId() != null).findFirst().orElseThrow();
      assertThat(old.get(project.id(), prior.previousId()).result().findings()).hasSize(1);
      var id = fix.job().id();
      var legacy = prior.result().changeSetId();
      var fixed = fix.result().change();
      assertThat(legacy).isNotEqualTo(fixed);
      for (String key : List.of(legacy, fixed)) {
        assertThat(changes.inspect(project, key).status()).isEqualTo("PROPOSED");
        assertThat(changes.exportProposal(project, key)).asString().isEqualTo("proposed");
        assertThatThrownBy(() -> changes.inspect(
            new ProjectContext(project.id(), "other", root), key)).isInstanceOf(IllegalArgumentException.class);
      }
      var wrong = SubAgentRunner.shellDelegationOwner("review-command", "different", project.root(), project.id());
      assertThatThrownBy(() -> review.status(wrong, id, 1, true)).isInstanceOf(RuntimeException.class);
      // No profile is activated after restart. Verify stored evidence under the original fence,
      // separately from whether a user can still open it through the live command.
      assertThat(db.usePlanCredentialDirectory(root.resolve("credentials"))).isTrue();
      assertThat(review.status(owner, id, 1, true)).containsEntry("state","HELD").doesNotContainKey("report");
      for (var entry : entries) {
        var job = entry.job();
        var child = SubAgentRunner.shellDelegationOwner(owner, ParentActivation.reviewChild(job.parent()));
        var files = plans.reviewSources(child, job.authority(), entry.ticket(), job.agent(),
            selected.profile(), false, false);
        assertThat(files).hasSize(1);
        var file = files.getFirst();
        assertThat(file.text()).isEqualTo("original");
        assertThat(file.digest()).isEqualTo(Review.hash("original"));
        assertThat(file.path()).isEqualTo("docs/a.md");
        history.exclusive(() -> {
          var result = history.inspect(entry);
          assertThat(result.active()).isFalse();
          assertThat(result.tokens()).isEqualTo(34L);
          assertThat(result.operation()).isEqualTo(entry.result().operation());
          assertThat(result.digest()).isEqualTo(entry.result().digest());
          assertThat(result.reference()).isEqualTo(entry.result().ref());
          if (entry == fix) {
            assertThat(result.value()).contains("proposed", fix.job().from().finding());
            var frozen = new Review.Source(file.id(), file.path(), file.digest(), file.text());
            assertThat(history.change(fixed, job, frozen, "proposed")).isEqualTo(fix.result().changeHash());
          } else assertThat(result.value()).contains("unsupported");
          return true;
        });
      }
      assertThat(fix.state()).isEqualTo(mode.equals("stopped") ? "CANCELLED" : "PROPOSED");
      if (mode.equals("stop")) {
        review.stop(owner, id, 1);
        assertThat(review.stop(owner, id, 1).get("state")).isEqualTo("CANCELLED");
      }
      assertThatThrownBy(() -> review.run(owner, id, 1, fix.ticket().plan().plan()))
          .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
      active.set(false);
      assertThatThrownBy(() -> review.run(owner, id, 1, fix.ticket().plan().plan()))
          .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
      assertThat(review.status(owner, id, 1, true)).containsEntry("state", "HELD").doesNotContainKey("report");
    }
  }
}
