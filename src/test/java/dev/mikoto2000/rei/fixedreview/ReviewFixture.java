package dev.mikoto2000.rei.fixedreview;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.core.policy.ApprovalCommand;
import dev.mikoto2000.rei.delegationplan.PlanShellExecution;
import dev.mikoto2000.rei.implementation.ImplementationWorkflowTest;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.testsupport.AdjustableClock;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ReviewFixture {
  public static void prepareReviewSchema(javax.sql.DataSource source, ParentBoot boot) {
    new ReviewHistory(source, boot);
  }

  private final String mode;

  private boolean auditing() {
    return mode.contains("audit") || mode.equals("evaluation");
  }

  private boolean proposing() {
    return mode.startsWith("proposal-audit") && auditingDone;
  }

  private volatile int round = 1;
  private volatile boolean auditingDone;

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private ReviewService service;
  private ReadingRun selected;
  private ApprovalCommand approvals;
  private final AtomicReference<Boolean> enabled = new AtomicReference<>(true);

  private String proposalMode;

  public ReviewFixture(String mode, String proposalMode) {
    this(mode);
    this.proposalMode = proposalMode;
  }

  public ReviewFixture(String mode) {
    this.mode = mode;
  }

  private volatile String reviewed;
  private volatile String finding;
  private final java.util.concurrent.atomic.AtomicInteger epoch =
      new java.util.concurrent.atomic.AtomicInteger(1);
  private org.springframework.jdbc.core.JdbcTemplate business;
  private StorageDatabase storage;

  public boolean disconnect() {
    return mode.equals("disconnect");
  }

  public Map<String, Object> response(JsonNode input, Map<String, Object> normal) {
    var result = new HashMap<>(normal);
    var sources = input.path("sources");
    List<Map<String, String>> refs = new ArrayList<>();
    List<String> scope = new ArrayList<>();
    for (var src : sources) {
      String path = src.path("path").asString();
      scope.add(path);
      refs.add(
          Map.of(
              "path",
              path,
              "referenceId",
              src.path("referenceId").asString(),
              "sha256",
              src.path("sha256").asString(),
              "quote",
              path.equals("docs/b.md")
                  ? "second"
                  : round == 2 || round == 3 ? "corrected" : "original"));
    }
    if (mode.equals("invalid-reference")) refs.clear();
    result.put("references", refs);
    result.put("scope", scope);
    if (reviewed != null && auditing() && !auditingDone) {
      var subagent = new HashMap<>((Map<?, ?>) normal.get("subagent"));
      var copy = new HashMap<Object, Object>(subagent);
      copy.put("summary", "PASS " + reviewed);
      result.put("subagent", copy);
      result.put("conclusion", "PASS " + reviewed);
    } else if (reviewed != null
        && (proposing() || Set.of("proposal", "abort-save").contains(mode))) {
      result.put(
          "proposals",
          List.of(
              Map.of(
                  "path",
                  "docs/a.md",
                  "finding",
                  finding,
                  "replacement",
                  "proposed",
                  "sha256",
                  refs.getFirst().get("sha256"))));
    } else {
      result.put(
          "findings",
          List.of(
              Map.of(
                  "message",
                  "unsupported",
                  "location",
                  "docs/a.md:1",
                  "criterion",
                  "accuracy",
                  "severity",
                  "high",
                  "referenceId",
                  "source-1")));
    }
    if (round == 2)
      result.put(
          "findings",
          List.of(
              Map.of(
                  "referenceId",
                  "source-1",
                  "criterion",
                  "accuracy",
                  "location",
                  "docs/a.md:1",
                  "severity",
                  "high",
                  "quote",
                  "corrected",
                  "message",
                  "unsupported",
                  "previous",
                  finding,
                  "resolution",
                  "RESOLVED")));
    if (round == 3) result.put("findings", List.of());
    if (mode.equals("multi-evidence")) {
      result.put(
          "findings",
          List.of(
              Map.of(
                  "referenceId",
                  "source-1",
                  "criterion",
                  "accuracy",
                  "location",
                  "docs/a.md:1",
                  "quote",
                  "original",
                  "message",
                  "same",
                  "severity",
                  "high"),
              Map.of(
                  "referenceId",
                  "source-1",
                  "criterion",
                  "accuracy",
                  "location",
                  "docs/a.md:2",
                  "quote",
                  "second",
                  "message",
                  "same",
                  "severity",
                  "high")));
    }
    return result;
  }

  private JsonNode call(int expected, String... args) {
    var out = new StringWriter();
    var cli = new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"));
    ReviewCommand.install(cli, service, () -> selected, null);
    cli.setOut(new PrintWriter(out, true));
    var invocation = new ArrayList<>(List.of("review"));
    invocation.addAll(List.of(args));
    int status = cli.execute(invocation.toArray(String[]::new));
    assertThat(status).as(mode + " " + Arrays.toString(args) + " " + out).isEqualTo(expected);
    return JSON.readTree(out.toString()).path("data");
  }

  private JsonNode prepare(String id, String rev) {
    var planned = call(0, "plan", id, "--rev", rev, "--profile", "personal");
    if (mode.startsWith("repo-")) {
      assertThat(planned.path("scope").path("declaredRepository").asString()).isEqualTo("repo");
      assertThat(planned.path("scope").path("gitVerification").asString()).isEqualTo("UNVERIFIED");
      assertThat(planned.path("manifest").get(0).path("path").asString()).isEqualTo("docs/a.md");
    }
    var ticket = planned.path("plan");
    assertThat(call(0, "plan", id, "--rev", rev, "--profile", "personal").path("plan"))
        .isEqualTo(ticket);
    return ticket;
  }

  private String approve(JsonNode ticket) {
    assertThat(new CommandLine(approvals).execute("approve", ticket.path("approval").asString()))
        .isZero();
    return ticket.path("plan").asString();
  }

  private int count(String sql) {
    return storage.read(c -> {
      try (var query = c.prepareStatement(sql);
          var rs = query.executeQuery()) {
        assertThat(rs.next()).isTrue();
        return rs.getInt(1);
      }
    });
  }

  private int total(String sql) {
    return business.queryForObject(sql, Integer.class);
  }

  private void ledger(int n, int accepts, int changes) {
    assertThat(total("SELECT count(*) FROM review_jobs")).isEqualTo(n);
    assertThat(total("SELECT count(*) FROM review_events WHERE state='ACCEPTED'"))
        .isEqualTo(accepts);
    assertThat(total("SELECT count(*) FROM text_change_sets")).isEqualTo(changes);
    assertThat(total("SELECT count(*) FROM checkpoint_parent_commands WHERE state='SAVED'"))
        .isEqualTo(n);
    assertThat(
            count(
                "SELECT count(*) FROM delegation_operations WHERE state='TERMINAL' AND observed_tokens=34 AND result_ref IS NOT NULL AND validated_ref IS NOT NULL"))
        .isEqualTo(n);
    assertThat(count("SELECT count(*) FROM delegation_parent_usage WHERE tokens=34")).isEqualTo(n);
    assertThat(count("SELECT count(*) FROM delegation_preparations")).isEqualTo(n);
    assertThat(count("SELECT count(*) FROM delegation_parent_roots")).isEqualTo(n);
    assertThat(
            count(
                "SELECT count(*) FROM delegation_shell_activations WHERE reserved=1 AND call_slots=1"))
        .isEqualTo(n);
    assertThat(
            count(
                "SELECT count(*) FROM delegation_parent_admissions WHERE adopted=1 AND path='review' AND version=1"))
        .isEqualTo(n);
    assertThat(count("SELECT count(*) FROM delegation_grant_debits")).isZero();
    assertThat(count("SELECT count(*) FROM delegation_attempts WHERE state='COMPLETE'"))
        .isEqualTo(n);
    assertThat(count("SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE'")).isZero();
    System.out.println(
        "review-ledger "
            + mode
            + " roots="
            + n
            + " reservations="
            + n
            + " observed="
            + (n * 34)
            + " accepted="
            + accepts
            + " proposals="
            + changes);
  }

  private String request() {
    if (mode.startsWith("tutorial"))
      return call(
              0,
              "tutorial",
              "request",
              "input-1",
              "--target",
              "course",
              "--source",
              "docs/a.md",
              "--source",
              "docs/b.md",
              "--criterion",
              "accuracy")
          .path("id")
          .asString();
    var args =
        new ArrayList<>(
            List.of(
                "request",
                "input-1",
                "--target",
                (mode.equals("repository") || mode.startsWith("repo-"))
                    ? "repo@" + "1".repeat(40)
                    : "v1",
                "--source",
                "docs/a.md",
                "--criterion",
                "accuracy"));
    if (mode.equals("repository") || mode.startsWith("repo-"))
      args.addAll(List.of("--kind", "REPOSITORY"));
    if (auditing()) args.add("--evaluate");
    return call(0, args.toArray(String[]::new)).path("id").asString();
  }

  private void attemptChange(String id, String digest) {
    call(6, "accept", id, "--rev", "1", "--digest", "f".repeat(64));
    call(0, "accept", id, "--rev", "1", "--digest", digest);
    call(0, "accept", id, "--rev", "1", "--digest", digest);
  }

  private ReviewService.Selection selection(ReadingRun owner) {
    if (mode.equals("claim") && count("SELECT count(*) FROM delegation_operations") > 0)
      epoch.set(2);
    return !enabled.get()
        ? null
        : new ReviewService.Selection(
            owner.projectId(),
            owner.conversationId(),
            owner.projectRoot().toString(),
            "local-shell",
            epoch.get(),
            Long.MAX_VALUE,
            "inspect",
            "personal",
            "audit");
  }

  public void exercise(
      Path root,
      StorageDatabase db,
      PlanShellExecution plans,
      AdjustableClock clock,
      ReadingRun owner,
      DriverManagerDataSource source,
      ApprovalCommand approval,
      List<String> wire,
      AtomicReference<Runnable> onReceipt,
      CommandLine shell)
      throws Exception {
    business = new org.springframework.jdbc.core.JdbcTemplate(source);
    storage = db;
    var repo = new PersistentCheckpointRepository(source, new CheckpointProperties());
    selected = owner;
    approvals = approval;
    var dir = Files.createDirectory(root.resolve("independent"));
    var changes =
        new dev.mikoto2000.rei.core.TextChangeSetService(
            new dev.mikoto2000.rei.core.TextChangeSetRepository(source));
    String id;
    String completedId = null;
    ImplementationWorkflowTest completed = null;
    try (var boot = new ParentBoot(db, repo.parentOrigin(), dir)) {
      service =
          new ReviewService(source, boot, plans, clock, this::selection, changes::reviewProposal);
      if (mode.equals("blank-repo")) {
        call(
            2,
            "request",
            "invalid",
            "--target",
            " @" + "a".repeat(40),
            "--kind",
            "REPOSITORY",
            "--source",
            "docs/a.md",
            "--criterion",
            "literal");
        assertThat(total("SELECT count(*) FROM review_jobs")).isZero();
        return;
      }
      if (mode.equals("writer-guard")) {
        String key = request();
        try (var connection = source.getConnection();
            var statement = connection.createStatement()) {
          org.sqlite.Function.create(
              connection,
              "rei_fixed_review_v1",
              new org.sqlite.Function() {
                @Override
                protected void xFunc() throws java.sql.SQLException {
                  result(1);
                }
              },
              0);
          for (String sql :
              List.of(
                  "INSERT INTO review_events SELECT id,rev,2,state,event FROM review_events",
                  "INSERT INTO review_jobs SELECT 'old',rev,owner,project,session,principal,'s','p','a','r',job FROM review_jobs")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> statement.executeUpdate(sql))
                .isInstanceOf(java.sql.SQLException.class)
                .hasMessageContaining("rei_fixed_review_v2");
          }
        }
        assertThat(call(0, "status", key).path("state").asString()).isEqualTo("DRAFT");
        return;
      }
      if (mode.equals("legacy-record")) {
        var history = new ReviewHistory(source, boot);
        var key = Review.hash("before-r98");
        var job =
            new ReviewHistory.Job(
                key,
                1,
                UUID.randomUUID().toString(),
                "before",
                selection(owner),
                new Review.Spec(
                    "DOCUMENT", "old", List.of("docs/a.md"), List.of("accuracy"), false),
                "REVIEW",
                null,
                null,
                null);
        var version =
            new ReviewHistory.Version(
                "legacy-reference",
                "legacy-digest",
                "old-operation",
                12L,
                List.of(new ReviewHistory.Index("before-id", "old-index", "RESOLVED", 1, null)),
                null,
                null);
        history.exclusive(() -> {
          history.start(job);
          return history.save(
              new ReviewHistory.Entry(
                  job, 2, "ACCEPTED", null, version, "legacy-receipt", null, null, null));
        });
        var saved =
            business.queryForObject("SELECT event FROM review_events WHERE seq=2", String.class);
        assertThat(saved).doesNotContain("format", "manifest", "confirmations", "basis");
        var legacy = call(0, "status", key);
        assertThat(legacy.path("legacyFindings").get(0).path("id").asString())
            .isEqualTo("before-id");
        assertThat(legacy.path("proof").asString()).isEqualTo("UNVERIFIED");
        assertThat(legacy.path("receiptRecorded").asBoolean()).isTrue();
        assertThat(legacy.has("report")).isFalse();
        call(
            6,
            "propose-fix",
            key,
            "--rev",
            "1",
            "--digest",
            "legacy-digest",
            "--finding",
            "before-id");
        call(6, "run", key, "--rev", "1", "--plan", "other");
        assertThat(total("SELECT count(*) FROM review_events")).isEqualTo(2);
        assertThat(wire).isEmpty();
        return;
      }
      if (mode.equals("different-database")) {
        var other = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("other.db"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                new ReviewService(
                    other, boot, plans, clock, this::selection, changes::reviewProposal))
            .isInstanceOf(dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
        return;
      }
      if (mode.equals("unselected")) {
        enabled.set(false);
        call(
            3,
            "request",
            "input-1",
            "--target",
            "v1",
            "--source",
            "docs/a.md",
            "--criterion",
            "accuracy");
        assertThat(new CommandLine(new ReviewCommand()).execute("status", "any")).isEqualTo(4);
        assertThat(total("SELECT count(*) FROM review_jobs")).isZero();
        return;
      }
      var path = owner.projectRoot().resolve("docs/a.md");
      if (mode.startsWith("tutorial")) {
        Files.writeString(path, "original\n# Concepts\n- A: First concept");
        Files.writeString(path.resolveSibling("b.md"), "second\n# Prerequisites\n- A\n- B");
      }
      if (mode.equals("multi-evidence")) Files.writeString(path, "original\nsecond");
      if (mode.equals("large")) Files.writeString(path, "original " + "a".repeat(28000));
      if (mode.equals("concurrent")) {
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
          java.util.concurrent.Callable<String> issue =
              () -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return request();
              };
          var one = pool.submit(issue);
          var two = pool.submit(issue);
          assertThat(one.get()).isEqualTo(two.get());
        }
      }
      id = request();
      assertThat(request()).isEqualTo(id);
      if (mode.equals("document")) {
        var tools =
            new ReviewTools(
                service, () -> selected, (command, request, rev) -> !command.equals("result"));
        assertThat(
                tools
                    .requestFixedReview(
                        "input-1",
                        new Review.Spec(
                            "DOCUMENT", "v1", List.of("docs/a.md"), List.of("accuracy"), false))
                    .get("id"))
            .isEqualTo(id);
        assertThat(tools.fixedReviewStatus(id, 1)).doesNotContainKeys("report", "plan");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tools.fixedReviewResult(id, 1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(
                Arrays.stream(ReviewTools.class.getDeclaredMethods())
                    .filter(m ->
                        m.isAnnotationPresent(org.springframework.ai.tool.annotation.Tool.class))
                    .map(java.lang.reflect.Method::getName))
            .containsExactlyInAnyOrder(
                "requestFixedReview",
                "fixedReviewStatus",
                "fixedReviewResult",
                "requestFixedProposal");
      }
      call(
          6,
          "request",
          "input-1",
          "--target",
          "v1",
          "--source",
          "docs/a.md",
          "--criterion",
          "other");
      if (mode.equals("wrong-owner")) {
        for (var other :
            List.of(
                dev.mikoto2000.rei.subagent.SubAgentRunner.shellDelegationOwner(
                    "run", "other", owner.projectRoot(), owner.projectId()),
                dev.mikoto2000.rei.subagent.SubAgentRunner.shellDelegationOwner(
                    "run",
                    owner.conversationId(),
                    owner.projectRoot(),
                    UUID.randomUUID().toString()))) {
          selected = other;
          call(3, "status", id);
          call(3, "plan", id, "--profile", "personal", "--rev", "1");
        }
        return;
      }
      var ticket = prepare(id, "1");
      String plan = ticket.path("plan").asString();
      call(3, "run", id, "--rev", "1", "--plan", plan);
      assertThat(wire).isEmpty();
      if (mode.equals("document"))
        assertThat(
                shell.execute(
                    "attempt", "disclosure", plan, "--source", "source-1", "--format", "json"))
            .isZero();
      approve(ticket);
      if (mode.equals("document")) Files.writeString(path, "edited");
      assertThat(shell.execute("run", "--plan", plan)).isNotZero();
      if (mode.equals("claim")) {
        call(6, "run", id, "--rev", "1", "--plan", plan);
        assertThat(count("SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE'"))
            .isOne();
        assertThat(count("SELECT count(*) FROM delegation_attempts WHERE state='UNKNOWN'")).isOne();
        assertThat(wire).isEmpty();
        call(3, "run", id, "--rev", "1", "--plan", plan);
        return;
      }
      if (mode.equals("epoch") || mode.equals("expiry")) {
        if (mode.equals("epoch")) epoch.incrementAndGet();
        else clock.advance(java.time.Duration.ofDays(1));
        call(3, "run", id, "--rev", "1", "--plan", plan);
        assertThat(wire).isEmpty();
        return;
      }
      if (mode.equals("authority")) {
        enabled.set(false);
        call(3, "run", id, "--rev", "1", "--plan", plan);
        assertThat(wire).isEmpty();
        return;
      }
      if (mode.equals("late-stop")) onReceipt.set(() -> service.stop(selected, id, 1));
      if (mode.equals("revoked")) onReceipt.set(() -> epoch.incrementAndGet());
      if (Set.of("lost-projection", "adopt-stop").contains(mode))
        business.execute(
            "CREATE TRIGGER lost BEFORE INSERT ON review_events WHEN NEW.state='REVIEWABLE' BEGIN SELECT RAISE(ABORT,'lost'); END");
      if (Set.of("late-stop", "revoked", "disconnect", "invalid-reference").contains(mode)) {
        call(
            Set.of("invalid-reference", "revoked").contains(mode) ? 5 : 6,
            "run",
            id,
            "--rev",
            "1",
            "--plan",
            plan);
        call(mode.equals("revoked") ? 3 : 6, "run", id, "--rev", "1", "--plan", plan);
        assertThat(wire).hasSize(1);
        assertThat(total("SELECT count(*) FROM review_findings")).isZero();
        assertThat(count("SELECT count(*) FROM delegation_operations")).isOne();
        assertThat(count("SELECT count(*) FROM delegation_parent_admissions WHERE adopted=1"))
            .isZero();
        if (disconnect())
          assertThat(
                  count(
                      "SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE' AND observed_tokens IS NULL"))
              .isOne();
        return;
      }
      JsonNode done;
      if (Set.of("lost-projection", "adopt-stop").contains(mode)) {
        call(6, "run", id, "--rev", "1", "--plan", plan);
        assertThat(total("SELECT count(*) FROM review_findings")).isZero();
        ledger(1, 0, 0);
        business.execute("DROP TRIGGER lost");
        if (mode.equals("adopt-stop")) {
          call(0, "stop", id, "--rev", "1");
          call(6, "reconcile", id, "--rev", "1");
          assertThat(total("SELECT count(*) FROM review_findings")).isZero();
          ledger(1, 0, 0);
          return;
        }
        done = call(0, "reconcile", id, "--rev", "1");
      } else done = call(0, "run", id, "--rev", "1", "--plan", plan);
      assertThat(done.path("state").asString()).as(mode + " " + done).isEqualTo("REVIEWABLE");
      assertThat(wire).singleElement().asString().contains("original").doesNotContain("edited");
      String digest = done.path("digest").asString();
      finding = done.path("findings").get(0).path("id").asString();
      reviewed = digest;
      if (mode.equals("restore-backup"))
        business.update("VACUUM INTO ?", root.resolve("before-accept.db").toString());
      if (mode.equals("multi-evidence")) {
        assertThat(
                total("SELECT count(distinct json_extract(finding,'$.id')) FROM review_findings"))
            .isEqualTo(2);
        assertThat(done.path("report").path("findings").get(1).path("quoteHash").asString())
            .isEqualTo(Review.hash("second"));
        attemptChange(id, digest);
        ledger(1, 1, 0);
        return;
      }
      if (mode.equals("repo-evidence")) {
        assertThat(done.path("scope").path("gitVerification").asString()).isEqualTo("UNVERIFIED");
        assertThat(done.path("scope").path("declaredSha").asString()).isEqualTo("1".repeat(40));
        assertThat(done.path("manifest").get(0).path("digest").asString())
            .isEqualTo(Review.hash("original"));
      }
      assertThat(total("SELECT count(*) FROM review_findings")).isOne();
      ledger(1, 0, 0);
      if (mode.equals("repository")) assertThat(done.toString()).contains("No build");
      if (mode.startsWith("tutorial"))
        assertThat(done.toString()).contains("Prerequisite not established: B");
      if (mode.equals("stop")) {
        call(0, "stop", id, "--rev", "1");
        call(6, "accept", id, "--rev", "1", "--digest", digest);
        assertThat(call(0, "status", id).path("active").asBoolean()).isFalse();
        ledger(1, 0, 0);
        return;
      }
      if (mode.equals("root-gap") || mode.equals("stop-gap")) {
        boolean doneBefore = mode.equals("stop-gap");
        if (doneBefore) call(0, "stop", id, "--rev", "1");
        try (var files = Files.list(dir)) {
          var stamp =
              files
                  .filter(f ->
                      f.getFileName()
                          .toString()
                          .matches(doneBefore ? "root-[0-9a-f]{64}[.]done" : "root-[0-9a-f]{64}"))
                  .findFirst()
                  .orElseThrow();
          Files.move(stamp, root.resolve("missing"));
          assertThat(call(0, "status", id).has("report")).isFalse();
          call(doneBefore ? 6 : 0, "stop", id, "--rev", "1");
          assertThat(Files.notExists(stamp)).isTrue();
          assertThat(call(0, "status", id).has("report")).isFalse();
          assertThat(count("SELECT count(*) FROM delegation_parent_stops")).isOne();
          assertThat(wire).hasSize(1);
        }
        return;
      }
      if (mode.equals("disabled")) {
        enabled.set(false);
        assertThat(call(0, "status", id).has("report")).isFalse();
        call(0, "stop", id, "--rev", "1");
        assertThat(count("SELECT count(*) FROM delegation_parent_stops")).isOne();
        return;
      }
      if (mode.equals("large")) {
        long started = System.nanoTime();
        for (int i = 0; i < 5; i++)
          assertThat(service.status(selected, id, 1, true)).containsKey("report");
        long elapsed = System.nanoTime() - started;
        System.out.println(
            "review-measure reads=5 elapsedMicros="
                + elapsed / 1000
                + " C="
                + Files.size(root.resolve("approvals.db"))
                + " S="
                + Files.size(root.resolve("data/storage.db")));
      }
      if (Set.of(
              "approval-withdrawn",
              "wrong-input",
              "wrong-batch",
              "approval-aged",
              "missing-result",
              "wrong-route")
          .contains(mode)) {
        switch (mode) {
          case "wrong-input" ->
              business.update("UPDATE checkpoint_parent_commands SET input='wrong'");
          case "wrong-batch" -> business.update("UPDATE checkpoint_parent_steps SET batch='wrong'");
          case "approval-withdrawn" ->
              business.update(
                  "UPDATE tool_approvals SET status='DENIED' WHERE id=?",
                  ticket.path("approval").asString());
          case "approval-aged" -> clock.advance(java.time.Duration.ofDays(1));
          case "missing-result" ->
              storage.transaction(c -> {
                try (var q =
                    c.prepareStatement("UPDATE delegation_operations SET validated_ref=NULL")) {
                  q.executeUpdate();
                  return true;
                }
              });
          case "wrong-route" ->
              storage.transaction(c -> {
                try (var q =
                    c.prepareStatement("UPDATE delegation_verified_plan_routes SET enabled=0")) {
                  q.executeUpdate();
                  return true;
                }
              });
          default -> throw new AssertionError();
        }
        assertThat(call(0, "status", id).has("report")).as(mode).isFalse();
        call(mode.equals("wrong-route") ? 4 : 6, "accept", id, "--rev", "1", "--digest", digest);
        assertThat(wire).hasSize(1);
        return;
      }
      if (Set.of("lost-proof", "rewind-c", "rewind-s").contains(mode)) {
        if (mode.equals("lost-proof")) {
          try (var files = Files.list(dir)) {
            var witness =
                files
                    .filter(file -> file.toString().endsWith(".1000000"))
                    .findFirst()
                    .orElseThrow();
            Files.move(witness, root.resolve("lost-proof"));
          }
        } else if (mode.equals("rewind-c")) {
          org.assertj.core.api.Assertions.assertThatThrownBy(
                  () -> business.update("DELETE FROM review_events WHERE seq=5"))
              .isInstanceOf(org.springframework.dao.DataAccessException.class);
          business.execute("DROP TRIGGER review_events_DELETE");
          business.update("DELETE FROM review_events WHERE seq=5");
        } else
          storage.transaction(c -> {
            try (var q =
                c.prepareStatement("UPDATE delegation_operations SET observed_tokens=33")) {
              q.executeUpdate();
              return true;
            }
          });
        call(6, "accept", id, "--rev", "1", "--digest", digest);
        var held = call(0, "status", id);
        assertThat(held.has("report")).isFalse();
        if (mode.equals("rewind-s")) assertThat(held.path("lastObserved").asInt()).isEqualTo(34);
        call(6, "run", id, "--rev", "1", "--plan", plan);
        assertThat(wire).hasSize(1);
        return;
      }
      if (Set.of("old-stop", "past-permit", "rewind-successor").contains(mode)) {
        call(
            0,
            "rerun",
            id,
            "--rev",
            "1",
            "--key",
            "input-2",
            "--target",
            "other",
            "--source",
            "docs/a.md",
            "--criterion",
            "accuracy");
        if (mode.equals("rewind-successor")) {
          int events = total("SELECT count(*) FROM review_events WHERE rev=1");
          business.execute("CREATE TABLE saved_jobs AS SELECT * FROM review_jobs WHERE rev=2");
          business.execute("CREATE TABLE saved_events AS SELECT * FROM review_events WHERE rev=2");
          business.execute("DROP TRIGGER review_events_DELETE");
          business.execute("DROP TRIGGER review_jobs_DELETE");
          business.update("DELETE FROM review_events WHERE rev=2");
          business.update("DELETE FROM review_jobs WHERE rev=2");
          call(6, "stop", id, "--rev", "1");
          assertThat(total("SELECT count(*) FROM review_events WHERE rev=1")).isEqualTo(events);
          assertThat(dir.resolve("review-" + ReviewHistory.slotFor(id, 1) + "." + (events + 1)))
              .doesNotExist();
          assertThat(call(0, "status", id).path("proof").asString()).isEqualTo("UNVERIFIED");
          new ReviewHistory(source, boot)
              .exclusive(() -> {
                business.update("INSERT INTO review_jobs SELECT * FROM saved_jobs");
                business.update("INSERT INTO review_events SELECT * FROM saved_events");
                return true;
              });
          assertThat(call(0, "status", id, "--rev", "1").path("active").asBoolean(true)).isFalse();
        }
        if (mode.equals("old-stop")) {
          int events = total("SELECT count(*) FROM review_events WHERE rev=1");
          call(0, "stop", id, "--rev", "1");
          assertThat(total("SELECT count(*) FROM review_events WHERE rev=1")).isEqualTo(events);
        }
        var second = prepare(id, "2");
        var result = call(0, "run", id, "--rev", "2", "--plan", approve(second));
        assertThat(result.path("findings").size()).isEqualTo(2);
        var tools = new ReviewTools(service, () -> selected, (command, request, rev) -> rev == 2);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tools.fixedReviewResult(id, 2))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(
                new ReviewTools(service, () -> selected, (command, request, rev) -> true)
                    .fixedReviewResult(id, 2)
                    .findings())
            .hasSize(2);
        ledger(2, 0, 0);
        return;
      }
      String evaluationId = null;
      if (auditing()) {
        call(3, "accept", id, "--rev", "1", "--digest", digest);
        String audit =
            call(0, "evaluate", id, "--rev", "1", "--digest", digest).path("id").asString();
        evaluationId = audit;
        var other = prepare(audit, "1");
        call(3, "run", audit, "--rev", "1", "--plan", other.path("plan").asString());
        assertThat(
                call(0, "run", audit, "--rev", "1", "--plan", approve(other))
                    .path("state")
                    .asString())
            .isEqualTo("EVALUATED");
        ledger(2, 0, 0);
        auditingDone = true;
      }
      if (mode.equals("race")) {
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
          java.util.concurrent.Callable<JsonNode> action =
              () -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return call(0, "accept", id, "--rev", "1", "--digest", digest);
              };
          var one = pool.submit(action);
          var two = pool.submit(action);
          assertThat(one.get()).isEqualTo(two.get());
        }
      }
      attemptChange(id, digest);
      assertThat(call(0, "run", id, "--rev", "1", "--plan", plan).path("state").asString())
          .isEqualTo("ACCEPTED");
      int n = auditing() ? 2 : 1;
      ledger(n, 1, 0);
      assertThat(wire).hasSize(n);
      if (auditing() && !mode.equals("evaluation") && !mode.equals("audit-reopen")) {
        String proposalId = null;
        if (proposing()) {
          proposalId =
              call(0, "propose-fix", id, "--rev", "1", "--digest", digest, "--finding", finding)
                  .path("id")
                  .asString();
          var ticket2 = prepare(proposalId, "1");
          call(0, "run", proposalId, "--rev", "1", "--plan", approve(ticket2));
          ledger(3, 1, 1);
          if (Set.of("proposal-audit-stop", "proposal-audit-merge", "proposal-audit-interrupted")
              .contains(mode)) {
            var delivery =
                ImplementationWorkflowTest.handoff(
                    selected,
                    root,
                    db,
                    source,
                    boot,
                    service,
                    id,
                    digest,
                    finding,
                    proposalMode == null ? null : plans);
            if (proposalMode != null) {
              var disclosure = delivery.external();
              assertThat(shell.execute("run", "--plan", disclosure.get("plan").asText()))
                  .isNotZero();
              if (!proposalMode.equals("no-approval"))
                assertThat(
                        new CommandLine(approvals)
                            .execute("approve", disclosure.get("approval").asText()))
                    .isZero();
            }
            if (!mode.equals("proposal-audit-stop")) {
              var receipt = call(0, "status", id).get("receipt").asString();
              var change = call(0, "status", proposalId).get("change").asString();
              var approvalId = delivery.approveHandoff(id, digest, finding, receipt, change);
              assertThat(approvalId).isNotEqualTo(receipt);
              assertThat(total("SELECT count(*) FROM implementation_events WHERE state='APPROVED'"))
                  .isOne();
              if (mode.equals("proposal-audit-interrupted")) {
                call(0, "stop", id, "--rev", "1");
                delivery.refuseStoppedOrigin(approvalId);
                assertThat(total("SELECT count(*) FROM implementation_events WHERE state='MERGED'"))
                    .isZero();
                ledger(3, 1, 1);
              } else {
                if (proposalMode != null && !proposalMode.equals("ok")) {
                  var linkId = id;
                  delivery.exerciseProposal(
                      proposalMode, approvalId, () -> call(0, "stop", linkId, "--rev", "1"));
                  return;
                }
                delivery.deliver(approvalId, dir);
                assertThat(call(0, "status", id).get("receipt").asString()).isEqualTo(receipt);
                assertThat(
                        business.queryForObject(
                            "SELECT id FROM text_change_sets WHERE status='PROPOSED'",
                            String.class))
                    .isEqualTo(change);
                completedId = id;
                completed = delivery;
              }
              assertThat(wire).hasSize(3);
              assertThat(Files.readString(path)).isEqualTo("original");
              return;
            }
          }
        }
        if (mode.equals("audit-stop-child")) {
          call(0, "stop", evaluationId, "--rev", "1");
          var parent = call(0, "status", id, "--rev", "1");
          assertThat(parent.path("proof").asString()).isEqualTo("MATCHED");
          assertThat(parent.has("receipt")).isTrue();
          call(6, "propose-fix", id, "--rev", "1", "--digest", digest, "--finding", finding);
          ledger(2, 1, 0);
          return;
        }
        if (mode.equals("proposal-audit-stop")) {
          call(0, "stop", id, "--rev", "1");
          var saved = call(0, "status", proposalId);
          assertThat(saved.path("from").path("finding").asString()).isEqualTo(finding);
          assertThat(saved.path("sourceCurrent").asBoolean()).isTrue();
          assertThat(saved.path("sourceActive").asBoolean(true)).isFalse();
          assertThat(saved.path("proof").asString()).isEqualTo("MATCHED");
          assertThat(saved.has("change")).isTrue();
          ledger(3, 1, 1);
          return;
        }
        if (mode.equals("old-audit"))
          call(
              0,
              "rerun",
              id,
              "--rev",
              "1",
              "--key",
              "history",
              "--target",
              "v1",
              "--source",
              "docs/a.md",
              "--criterion",
              "accuracy");
        if (mode.equals("stopped-audit")) call(0, "stop", id, "--rev", "1");
        var before = call(0, "status", id, "--rev", "1");
        assertThat(before.has("report")).isTrue();
        String auditSlot =
            business.queryForObject(
                "SELECT slot FROM review_jobs WHERE id=?", String.class, evaluationId);
        String approvalReceipt =
            business.queryForObject(
                "SELECT json_extract(event,'$.receipt') FROM review_events WHERE state='ACCEPTED'",
                String.class);
        if (mode.equals("audit-digest") || mode.equals("audit-target") || mode.equals("audit-c")) {
          business.execute("DROP TRIGGER review_events_UPDATE");
          String key =
              mode.equals("audit-digest")
                  ? "$.result.digest"
                  : mode.equals("audit-target") ? "$.job.from.revision" : "$.state";
          business.update(
              "UPDATE review_events SET event=json_set(event,?,?) WHERE id=? AND state='EVALUATED'",
              key,
              mode.equals("audit-target") ? (Object) 2 : "wrong",
              evaluationId);
        } else if (mode.equals("audit-s")) {
          String op =
              business.queryForObject(
                  "SELECT json_extract(event,'$.result.operation') FROM review_events WHERE state='EVALUATED'",
                  String.class);
          storage.transaction(c -> {
            try (var st =
                c.prepareStatement(
                    "UPDATE delegation_operations SET validated_ref=NULL WHERE id=?")) {
              st.setString(1, op);
              assertThat(st.executeUpdate()).isOne();
              return true;
            }
          });
        } else
          Files.move(
              dir.resolve("review-" + auditSlot + ".1000000"), root.resolve("lost-eval-proof"));
        var after = call(0, "status", id, "--rev", "1");
        assertThat(after.has("report")).isFalse();
        assertThat(after.path("proof").asString()).isEqualTo("UNVERIFIED");
        assertThat(after.path("receiptRecorded").asBoolean()).isTrue();
        assertThat(before.path("proof").asString()).isEqualTo("MATCHED");
        assertThat(
                business.queryForObject(
                    "SELECT json_extract(event,'$.receipt') FROM review_events WHERE state='ACCEPTED'",
                    String.class))
            .isEqualTo(approvalReceipt);
        call(6, "propose-fix", id, "--rev", "1", "--digest", digest, "--finding", finding);
        if (proposalId != null) {
          var saved = call(0, "status", proposalId);
          assertThat(saved.has("report")).isFalse();
          assertThat(saved.path("proposalRecorded").asBoolean()).isTrue();
          ledger(3, 1, 1);
        }
        assertThat(wire).hasSize(proposing() ? 3 : 2);
        return;
      }
      if (mode.equals("repo-rerun")) {
        for (int next = 2; next <= 3; next++) {
          if (next == 3) Files.writeString(path, "original changed");
          String rev = Integer.toString(next);
          call(
              0,
              "rerun",
              id,
              "--rev",
              Integer.toString(next - 1),
              "--key",
              "repo" + rev,
              "--kind",
              "REPOSITORY",
              "--target",
              "repo@" + "2".repeat(40),
              "--source",
              "docs/a.md",
              "--criterion",
              "accuracy");
          var nextTicket = prepare(id, rev);
          var result = call(0, "run", id, "--rev", rev, "--plan", approve(nextTicket));
          var item = result.path("report").path("findings").get(0);
          assertThat(item.path("id").asString()).isEqualTo(finding);
          assertThat(item.path("state").asString()).isEqualTo(next == 2 ? "CONTINUING" : "CHANGED");
          assertThat(item.path("evidence").path("gitVerification").asString())
              .isEqualTo("UNVERIFIED");
          assertThat(item.path("evidence").path("declaredSha").asString())
              .isEqualTo("2".repeat(40));
          ledger(next, 1, 0);
        }
        assertThat(
                total(
                    "SELECT count(distinct json_extract(event,'$.manifest[0].digest')) FROM review_revisions"))
            .isEqualTo(2);
        assertThat(
                total("SELECT count(distinct json_extract(job,'$.spec.target')) FROM review_jobs"))
            .isEqualTo(2);
        assertThat(wire).hasSize(3);
      }
      if (mode.equals("lifecycle")) {
        String secondProof = null;
        for (int current = 2; current <= 4; current++) {
          round = current;
          Files.writeString(path, current == 4 ? "original" : "corrected");
          var rev = Integer.toString(current);
          call(
              0,
              "rerun",
              id,
              "--rev",
              Integer.toString(current - 1),
              "--key",
              "r" + rev,
              "--target",
              "v1",
              "--source",
              "docs/a.md",
              "--criterion",
              "accuracy");
          var updated = prepare(id, rev);
          var status = call(0, "run", id, "--rev", rev, "--plan", approve(updated));
          var item = status.path("report").path("findings").get(0);
          assertThat(item.path("id").asString()).isEqualTo(finding);
          if (current == 2) {
            var md = status.path("digest").asString();
            assertThat(item.path("state").asString()).isEqualTo("RESOLUTION_PROPOSED");
            secondProof = item.path("proposal").path("proof").asString();
            String[] confirm = {
              "confirm-resolution",
              id,
              "--rev",
              rev,
              "--digest",
              md,
              "--finding",
              finding,
              "--proof",
              secondProof
            };
            call(6, confirm);
            var receipt = call(0, "accept", id, "--rev", rev, "--digest", md);
            assertThat(
                    call(0, "status", id)
                        .path("report")
                        .path("findings")
                        .get(0)
                        .path("lifecycle")
                        .asString())
                .isEqualTo("OPEN");
            confirm[9] = "wrong";
            call(6, confirm);
            confirm[9] = secondProof;
            assertThat(call(0, confirm)).isEqualTo(call(0, confirm));
            assertThat(call(0, "accept", id, "--rev", rev, "--digest", md)).isEqualTo(receipt);
            assertThat(
                    total(
                        "SELECT count(*) FROM review_events WHERE state='RESOLUTION_CONFIRMED' AND json_extract(event,'$.confirmations[0].proof') IS NOT NULL"))
                .isOne();
          } else {
            assertThat(item.path("state").asString())
                .isEqualTo(current == 3 ? "UNEVALUATED" : "REOPENED");
            assertThat(item.path("lifecycle").asString())
                .isEqualTo(current == 3 ? "RESOLVED" : "OPEN");
          }
          assertThat(wire).hasSize(current);
          ledger(current, 2, 0);
        }
        assertThat(
                call(0, "status", id, "--rev", "2")
                    .path("report")
                    .path("findings")
                    .get(0)
                    .path("proposal")
                    .path("proof")
                    .asString())
            .isEqualTo(secondProof);
        assertThat(
                total(
                    "SELECT count(*) FROM review_revisions WHERE json_extract(event,'$.manifest[0].digest') IS NOT NULL"))
            .isEqualTo(4);
      }
      if (mode.equals("receipt")) {
        business.execute("DROP TRIGGER review_events_UPDATE");
        business.update(
            "UPDATE review_events SET event=json_set(event,'$.receipt','other') WHERE state='ACCEPTED'");
        call(6, "propose-fix", id, "--rev", "1", "--digest", digest, "--finding", finding);
        assertThat(call(0, "status", id).has("report")).isFalse();
      }
      if (mode.equals("tutorial-reordered")) {
        call(
            6,
            "tutorial",
            "request",
            "input-1",
            "--target",
            "course",
            "--source",
            "docs/b.md",
            "--source",
            "docs/a.md",
            "--criterion",
            "accuracy");
        call(
            0,
            "rerun",
            id,
            "--rev",
            "1",
            "--key",
            "reorder",
            "--kind",
            "TUTORIAL",
            "--target",
            "course",
            "--source",
            "docs/b.md",
            "--source",
            "docs/a.md",
            "--criterion",
            "accuracy");
        var another = prepare(id, "2");
        assertThat(another.path("approval")).isNotEqualTo(ticket.path("approval"));
        call(3, "run", id, "--rev", "2", "--plan", another.path("plan").asString());
        assertThat(wire).hasSize(1);
      }
      if (mode.equals("rerun")) {
        String[] rerun = {
          "rerun",
          id,
          "--rev",
          "1",
          "--key",
          "input-2",
          "--target",
          "v1",
          "--source",
          "docs/a.md",
          "--criterion",
          "accuracy"
        };
        Files.writeString(path, "original changed");
        assertThat(call(0, rerun)).isEqualTo(call(0, rerun));
        call(6, "accept", id, "--rev", "1", "--digest", digest);
        call(6, "run", id, "--rev", "1", "--plan", plan);
        var other = prepare(id, "2");
        call(3, "run", id, "--rev", "2", "--plan", other.path("plan").asString());
        var next = call(0, "run", id, "--rev", "2", "--plan", approve(other));
        assertThat(wire.getLast()).contains(finding);
        assertThat(next.path("findings").get(0).path("id").asString()).isEqualTo(finding);
        assertThat(next.path("findings").get(0).path("state").asString()).isEqualTo("CHANGED");
        assertThat(call(0, "status", id, "--rev", "1").path("digest").asString()).isEqualTo(digest);
        ledger(2, 1, 0);
        assertThat(wire).hasSize(2);
      }
      if (Set.of("proposal", "bad-fix", "abort-save").contains(mode)) {
        String[] request = {
          "propose-fix", id, "--rev", "1", "--digest", digest, "--finding", finding
        };
        String proposal = call(0, request).path("id").asString();
        assertThat(call(0, request).path("id").asString()).isEqualTo(proposal);
        call(6, "run", proposal, "--rev", "1", "--plan", plan);
        if (mode.equals("bad-fix")) {
          Files.writeString(path, "changed");
          call(6, "plan", proposal, "--rev", "1", "--profile", "personal");
          assertThat(wire).hasSize(1);
          return;
        }
        var other = prepare(proposal, "1");
        String[] run = {"run", proposal, "--rev", "1", "--plan", other.path("plan").asString()};
        call(3, run);
        approve(other);
        if (mode.equals("abort-save")) {
          business.execute(
              "CREATE TRIGGER lose_save BEFORE INSERT ON review_events WHEN NEW.state='PROPOSED' BEGIN SELECT RAISE(ABORT,'lost'); END");
          call(6, run);
          ledger(2, 1, 0);
          business.execute("DROP TRIGGER lose_save");
          call(0, "reconcile", proposal, "--rev", "1");
        } else call(0, run);
        String change = call(0, run).path("change").asString();
        assertThat(change)
            .isEqualTo(
                business.queryForObject(
                    "SELECT id FROM text_change_sets WHERE status='PROPOSED'", String.class));
        assertThat(wire).hasSize(2);
        ledger(2, 1, 1);
        assertThat(Files.readString(path)).isEqualTo("original");
      }
    } finally {
      if (completed == null && "disconnect".equals(proposalMode)) {
        storage = new StorageDatabase(root.resolve("data"));
        try (var reopened = new ParentBoot(storage, repo.parentOrigin(), dir)) {
          assertThat(reopened.installed()).isTrue();
          assertThat(count("SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE'"))
              .isOne();
          assertThat(count("SELECT count(*) FROM delegation_attempts WHERE state='UNKNOWN'"))
              .isOne();
        }
      }
      if (completed != null) {
        storage = new StorageDatabase(root.resolve("data"));
        try (var again = new ParentBoot(storage, repo.parentOrigin(), dir)) {
          service =
              new ReviewService(
                  source, again, plans, clock, this::selection, changes::reviewProposal);
          var saved = call(0, "status", completedId);
          assertThat(saved.get("digest").asString()).isEqualTo(reviewed);
          assertThat(saved.get("proof").asString()).isEqualTo("MATCHED");

          assertThat(wire).hasSize(3);
          assertThat(total("SELECT count(*) FROM review_events WHERE state='ACCEPTED'")).isOne();
          assertThat(total("SELECT count(*) FROM checkpoint_parent_commands WHERE state='SAVED'"))
              .isEqualTo(5);
          assertThat(count("SELECT count(*) FROM delegation_parent_roots WHERE state='CLOSED'"))
              .isEqualTo(5);
          assertThat(count("SELECT count(*) FROM delegation_parent_admissions WHERE adopted=1"))
              .isEqualTo(5);
          assertThat(
                  count(
                      "SELECT count(*) FROM delegation_operations WHERE state='TERMINAL' AND observed_tokens=34"))
              .isEqualTo(3);
          assertThat(count("SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE'"))
              .isZero();
          if (proposalMode != null) {
            assertThat(
                    count(
                        "SELECT count(*) FROM delegation_copilot_sessions c JOIN delegation_operations o ON c.operation=o.id JOIN delegation_parent_admissions a ON a.attempt=o.attempt_id WHERE a.path='implementation' AND a.adopted=1 AND a.local_reserved=0 AND c.observed_tokens=14 AND c.idle_event IS NOT NULL AND o.validated_ref IS NOT NULL AND o.observed_tokens IS NULL"))
                .isOne();
            System.out.println(
                "copilot-implementation-ledger review=3 sdk=1 sdkSubtotal=14 local=1 adopted=5 possible=0 merged=1");
          } else
            System.out.println(
                "handoff-ledger review=3 observed=102 local=2 tokens=20 adopted=5 possible=0 merged=1");
          completed.verifyReopened(storage, again, service);
        }
      }
    }
    if (mode.equals("restore-backup")) {
      source.setUrl("jdbc:sqlite:" + root.resolve("before-accept.db"));
      assertThat(total("SELECT count(*) FROM review_events WHERE state='ACCEPTED'")).isZero();
      try (var restored =
          new ParentBoot(new StorageDatabase(root.resolve("data")), repo.parentOrigin(), dir)) {
        service =
            new ReviewService(
                source, restored, plans, clock, this::selection, changes::reviewProposal);
        var status = call(0, "status", id);
        assertThat(status.path("state").asString()).isEqualTo("HELD");
        assertThat(status.has("report")).isFalse();
        call(6, "accept", id, "--rev", "1", "--digest", reviewed);
        call(6, "propose-fix", id, "--rev", "1", "--digest", reviewed, "--finding", finding);
        assertThat(wire).hasSize(1);
        assertThat(count("SELECT count(*) FROM delegation_attempts WHERE state='COMPLETE'"))
            .isOne();
      }
    }
    if (mode.equals("reopen") || mode.equals("audit-reopen")) {
      try (var again =
          new ParentBoot(new StorageDatabase(root.resolve("data")), repo.parentOrigin(), dir)) {
        service =
            new ReviewService(
                source, again, plans, clock, this::selection, changes::reviewProposal);
        var status = call(0, "status", id);
        assertThat(status.path("digest").asString()).isEqualTo(reviewed);
        assertThat(status.path("active").asBoolean()).isFalse();
        call(6, "propose-fix", id, "--rev", "1", "--digest", reviewed, "--finding", finding);
        ledger(auditing() ? 2 : 1, 1, 0);
        if (auditing()) assertThat(status.path("proof").asString()).isEqualTo("MATCHED");
      }
    }
  }
}
