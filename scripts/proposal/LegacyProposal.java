package dev.mikoto2000.rei.externalagent;

import static org.assertj.core.api.Assertions.assertThat;
import dev.mikoto2000.rei.core.*;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

public final class LegacyProposal {
  public static void make(Path root, DataSource c) {
    var fixture = new ExternalReviewHistoryTest();
    fixture.root = root;
    var history = new ExternalReviewRepository(c, Clock.systemUTC());
    var project = new JdbcTemplate(c).queryForObject("SELECT project_id FROM text_change_sets", String.class);
    assertThat(UUID.fromString(project).toString()).isEqualTo(project);
    var calls = new AtomicInteger();
    var service = fixture.service((request, cancelled) -> {
      calls.incrementAndGet();
      var draft = request.action() == ExternalAgentRequest.Action.PROPOSE_FIX
          ? new TextChangeSetService.Request("docs/a.md", "original", "proposed") : null;
      var finding = new ExternalAgentFinding(ExternalAgentFinding.Severity.high,
          "unsupported", "missing source", "correct wording", "docs/a.md");
      return new ExternalAgentResult(ExternalAgentResult.Status.SUCCESS, "reviewed",
          List.of(finding), List.of(), 1, 0, "", null, null, draft, null);
    }, history);
    service.changeSets(new TextChangeSetService(new TextChangeSetRepository(c)));
    var first = service.review(fixture.run("Codex にレビューして", project), "review", "docs/a.md", null);
    assertThat(first.success()).isTrue();
    var ordinary = fixture.run("Codex にレビューして", project);
    assertThat(service.proposeFix(ordinary, first.reviewId(), "fix", null).status())
        .isEqualTo(ExternalAgentResult.Status.REJECTED);
    assertThat(ordinary.externalDelegationUsed()).isFalse();
    var run = fixture.run("Codex に修正案を提案して", project);
    var result = service.proposeFix(run, first.reviewId(), "prepare a minimal fix", null);
    assertThat(result.success()).isTrue();
    assertThat(history.get(project, result.reviewId()).previousId()).isEqualTo(first.reviewId());
    assertThat(history.get(project, result.reviewId()).result().changeSetId()).isNotBlank();
    assertThat(service.proposeFix(run, first.reviewId(), "prepare a minimal fix", null).status())
        .isEqualTo(ExternalAgentResult.Status.REJECTED);
    assertThat(history.list(project)).hasSize(2);
    assertThat(calls.get()).isEqualTo(2);
  }
}
