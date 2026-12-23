package dev.mikoto2000.rei.core;

import static org.assertj.core.api.Assertions.*;
import dev.mikoto2000.rei.core.project.ProjectContext;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;

public final class ProposalLimits {
  public static void exercise(Path root) throws Exception {
    Files.writeString(root.resolve("one.txt"), "before");
    for (int count : List.of(0, 5, 127, 128)) {
      for (String state : count < 127 ? List.of("pending") : List.of("pending","terminal","guard")) {
        for (boolean old : List.of(true,false)) {
          check(root, count, state, old);
        }
      }
    }
  }

  static void check(Path root, int n, String kind, boolean old) throws Exception {
    var file = root.resolve(n + "-" + kind + "-" + old + ".db");
    assertThat(file).doesNotExist();
    var c = new DriverManagerDataSource("jdbc:sqlite:" + file);
    var jdbc = new JdbcTemplate(c);
    var repo = new TextChangeSetRepository(c);
    var tx = new TransactionTemplate(new DataSourceTransactionManager(c));
    var project = new ProjectContext(UUID.randomUUID().toString(), "synthetic", root);
    var change = new TextChangeSetService(repo);
    var request = new TextChangeSetService.Request("one.txt", "before", "after");
    var oldest = new TextChangeSetService(repo, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
        () -> UUID.randomUUID().toString());
    var ids = new HashSet<String>();
    String first = null;
    if (n > 0) {
      var initial = oldest.propose(project, request);
      first = initial.id();
      ids.add(first);
      for (int index = 1; index < n; index++) ids.add(change.propose(project, request).id());
      if (!kind.equals("pending")) {
        change.discard(project, first, initial.proposalSha256());
        if (kind.equals("guard")) repo.protectDiagnosed(project.id(), first);
      }
    }
    assertThat(ids).hasSize(n);
    var before = jdbc.queryForList("SELECT * FROM text_change_sets ORDER BY id");
    boolean prune = old && kind.equals("terminal");
    boolean full = n == 128 && !prune;
    java.util.concurrent.Callable<String> attempt = () -> old
        ? change.propose(project, request).id()
        : tx.execute(status -> {
          try {
            return change.reviewProposal(c, project.id(), root.toString(), "one.txt", "before", "after");
          } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
          }
        });
    if (full) {
      for (int i = 0; i < 2; i++) {
        assertThatThrownBy(attempt::call).isInstanceOf(IllegalStateException.class)
            .hasMessage("Change Set capacity reached; inspect existing proposals");
        assertThat(jdbc.queryForList("SELECT * FROM text_change_sets ORDER BY id")).isEqualTo(before);
      }
    } else {
      var next = attempt.call();
      assertThat(ids.add(next)).isTrue();
      if (prune) ids.remove(first);
      assertThat(jdbc.queryForList("SELECT id FROM text_change_sets", String.class))
          .containsExactlyInAnyOrderElementsOf(ids);
      for (var row : before) {
        if (prune && first.equals(row.get("id"))) continue;
        assertThat(jdbc.queryForMap("SELECT * FROM text_change_sets WHERE id=?",row.get("id")))
            .isEqualTo(row);
      }
    }
    if (kind.equals("guard")) assertThat(repo.applyGuard(project.id(), first)).isEqualTo("DIAGNOSED_REPAIR");
    assertThat(Files.readString(root.resolve("one.txt"))).isEqualTo("before");
    System.out.printf("LIMIT %d %s %s %s %d%n", n, kind, old ? "legacy" : "fixed",
        full ? "refused-twice" : prune ? "pruned-one" : "added", ids.size());
  }
}
