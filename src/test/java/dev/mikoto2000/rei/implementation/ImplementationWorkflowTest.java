package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.Failure;
import static dev.mikoto2000.rei.implementation.Evidence.JSON;
import static dev.mikoto2000.rei.implementation.Evidence.json;
import static dev.mikoto2000.rei.implementation.Evidence.sha;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.externalagent.ImplementationRequestRepository;
import dev.mikoto2000.rei.implementation.ImplementationHost.Actor;
import dev.mikoto2000.rei.implementation.ImplementationHost.Registration;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.subagent.delegation.ImplementationLocal;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

public class ImplementationWorkflowTest {
  @TempDir Path temp;
  Path root, repo;
  StorageMigrationCoordinator migration;
  StorageDatabase db;
  ParentBoot boot;
  ManagedGit git;
  Clock clock = Clock.systemUTC();
  ReadingRun owner;
  DriverManagerDataSource data;
  JdbcClient c;
  Registration host;
  DelegationAdministration admin;
  AtomicInteger calls = new AtomicInteger();
  String base;

  @BeforeEach
  void setup() throws Exception {
    root = temp.toRealPath();
    repo = root.resolve("synthetic.git");
    migration = new StorageMigrationCoordinator(root.resolve("data"));
    migration.prepare();
    db = new StorageDatabase(root.resolve("data"));
    data = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("c.db"));
    c = JdbcClient.create(data);
    boot =
        new ParentBoot(
            db,
            new PersistentCheckpointRepository(data, new CheckpointProperties()).parentOrigin(),
            Files.createDirectory(root.resolve("proof")));
    owner = SubAgentRunner.shellDelegationOwner("request", "session", root, "project");
    prepareRepo("before\n");
  }

  private void prepareRepo(String text) throws Exception {
    admin =
        ImplementationLocal.create(
            root,
            clock,
            this::reply,
            model -> fallback && model.equals("auditor") ? "different" : model);
    admin.registerParentAuthority(boot);
    registerRepository(root, text);
  }

  private void registerRepository(Path home, String text) throws Exception {
    repo = home.resolve("synthetic.git");
    baseline = text;
    var binary =
        java.util.Arrays.stream(System.getenv("PATH").split(java.io.File.pathSeparator))
            .map(dir ->
                Path.of(
                    dir, System.getProperty("os.name").startsWith("Windows") ? "git.exe" : "git"))
            .filter(Files::isExecutable)
            .findFirst()
            .orElseThrow()
            .toRealPath();
    Files.createDirectory(repo);
    host =
        new Registration(
            owner.projectId(),
            owner.conversationId(),
            owner.projectRoot().toString(),
            revision,
            clock.millis() + 300000,
            repo.toString(),
            ManagedGit.identity(repo, true),
            binary.toString(),
            dev.mikoto2000.rei.externalagent.ImplementationProposal.sha256(
                Files.readAllBytes(binary)),
            "managed",
            "disposable",
            true,
            true,
            false,
            "literal-v1",
            sha("copy-only"),
            "after",
            "allowed",
            null,
            "v1",
            proposals == null
                ? actor("write")
                : ImplementationHost.proposalAuthor(
                    proposals.proposalIdentity(owner, "maker", "maker"),
                    admin.safetyRevision(false),
                    "sdk-author",
                    "sdk-controller",
                    "copilot"),
            List.of(actor("judge")));
    git = new ManagedGit(host, () -> {});
    git.git(
        home,
        "",
        "init",
        "--template=",
        "--bare",
        "--object-format=sha256",
        "--initial-branch=unused",
        repo.toString());
    Files.writeString(repo.resolve("config"), ManagedGit.CONFIG);
    Files.writeString(Files.createDirectory(home.resolve("seed")).resolve("note.txt"), text);
    String blob = git.git(repo, text, "hash-object", "-w", "--stdin").strip();
    String tree = git.git(repo, "100644 blob " + blob + "\tnote.txt\n", "mktree").strip();
    String who = "Fixture <f@invalid> 1700000000 +0000\n";
    base =
        git.git(
                repo,
                "tree " + tree + "\nauthor " + who + "committer " + who + "\n\nbase\n",
                "hash-object",
                "-w",
                "-t",
                "commit",
                "--stdin")
            .strip();
    for (var ref : List.of(ManagedGit.SOURCE, ManagedGit.TARGET)) git.bare("update-ref", ref, base);
  }

  @AfterEach
  void close() throws Exception {
    if (boot != null) boot.close();
    if (migration != null) migration.close();
  }

  Actor actor(String id) {
    return new Actor(
        admin.implementationBinding(id),
        id,
        id,
        id,
        id,
        id,
        "generation",
        "local",
        "fixed",
        1,
        true,
        true);
  }

  boolean fallback;
  String artifact;
  String verdict = "VERIFIED";
  String baseline;
  String replacement = "after\n";

  java.util.function.Consumer<String> modelGate = ignored -> {};
  boolean measure;
  java.util.function.Consumer<Timing> timings;

  record Timing(
      String operation,
      int revision,
      int exitCode,
      String state,
      String current,
      long elapsedNanos) {}

  @picocli.CommandLine.Command(name = "fixture")
  static final class FixtureShell {}

  String reply(String model, String input) {
    calls.incrementAndGet();
    modelGate.accept(model);
    Object body;
    if (model.equals("author")) {
      assertThat(input).contains(baseline.strip());
      body =
          Map.of(
              "edits",
              List.of(
                  Map.of(
                      "path",
                      "note.txt",
                      "expectedSha256",
                      sha(baseline),
                      "replacement",
                      replacement)));
    } else {
      assertThat(input)
          .contains(artifact, "+after", "C1")
          .doesNotContain("synthetic.git", "generation");
      var answer = new java.util.LinkedHashMap<String, Object>();
      answer.put("criterion", "C1");
      answer.put("verdict", verdict);
      answer.put("reason", "the patch includes the expected literal");
      answer.put("missing", List.of());
      if (!omitBasis) {
        assertThat(input).contains(sha(DESCRIPTION), "literal-v1");
        answer.put("criterionDigest", wrongCriterion ? sha("other") : sha(DESCRIPTION));
        answer.put("quote", "+after");
      }
      body = Map.of("artifact", artifact, "criteria", List.of(answer));
    }
    return json(
        Map.of(
            "status", "SUCCESS", "summary", "text review", "result", body, "warnings", List.of()));
  }

  ImplementationService service() {
    var service =
        new ImplementationService(
            new ImplementationRequestRepository(data, clock),
            db,
            boot,
            clock,
            admin,
            new ImplementationHost() {
              public dev.mikoto2000.rei.delegationplan.PlanShellExecution proposalHost() {
                return proposals;
              }

              public dev.mikoto2000.rei.toolcontract.FixedPatchChecks checks(
                  dev.mikoto2000.rei.externalagent.ExternalAgentProcessRunner runner) {
                return new dev.mikoto2000.rei.core.GitPatchInspector(runner)::verifyFixed;
              }

              public Registration current(ReadingRun selected) {
                return host;
              }

              public boolean permits(ReadingRun selected, String purpose) {
                return !purpose.equals(denied);
              }
            },
            review);
    service.probe = probe;
    service.ticks = ticks;
    return service;
  }

  java.util.function.LongSupplier ticks = System::nanoTime;
  java.util.function.Consumer<String> probe = ignored -> {};
  dev.mikoto2000.rei.fixedreview.ReviewService review;
  String denied = "";
  int revision = 1;
  String request;

  String spec() {
    return json(
        new dev.mikoto2000.rei.externalagent.ImplementationSpecification(
            1,
            "Update text",
            List.of("use after"),
            "note.txt",
            List.of("note.txt"),
            List.of(),
            List.of(
                new dev.mikoto2000.rei.externalagent.ImplementationSpecification
                    .AcceptanceCriterion("C1", DESCRIPTION)),
            List.of(),
            "REPLACE_EXISTING_TEXT"));
  }

  com.fasterxml.jackson.databind.JsonNode cli(int exit, String op, String... args)
      throws Exception {
    var output = new java.io.StringWriter();
    var command =
        timings == null
            ? new picocli.CommandLine(new ImplementationCommand(service(), () -> owner))
            : new picocli.CommandLine(new FixtureShell());
    if (timings != null) ImplementationCommand.install(command, service(), () -> owner);
    command.setOut(new java.io.PrintWriter(output, true));
    var words =
        new java.util.ArrayList<>(
            List.of(
                op,
                op.equals("request") ? "delivery" : request,
                "--rev",
                String.valueOf(revision)));
    words.addAll(List.of(args));
    if (timings != null) words.addFirst("implementation");
    long start = System.nanoTime();
    int actual = command.execute(words.toArray(String[]::new));
    long elapsed = System.nanoTime() - start;
    if (measure && timings == null)
      System.out.println("implementation-ms " + op + " " + actual + " " + (elapsed / 1000000));
    assertThat(actual).as(op + " " + output).isEqualTo(exit);
    var envelope = JSON.readTree(output.toString());
    var data = envelope.path("data");
    if (timings != null) {
      assertThat(data.isObject()).isTrue();
      if (actual == 0) {
        assertThat(envelope.path("code").asText()).isEqualTo("OK");
        assertThat(data.path("scope").asText()).isEqualTo("SYNTHETIC_LOCAL_ONLY");
        if (op.equals("status")) assertThat(data.path("current").asText()).isEqualTo("MATCHED");
      }
      timings.accept(
          new Timing(
              op,
              revision,
              actual,
              data.path("state").textValue(),
              data.path("current").textValue(),
              elapsed));
    }
    return data;
  }

  String approved() throws Exception {
    request = cli(0, "request", spec()).get("id").asText();
    var digest = cli(0, "plan").get("plan").asText();
    cli(6, "approve-run", sha("other"));
    return cli(0, "approve-run", digest).get("approval").asText();
  }

  void tested() throws Exception {
    var patch = cli(0, "run", approved()).get("patch").asText();
    assertThat(cli(0, "diff").get("diff").asText()).contains("+after");
    artifact = cli(0, "test", patch).get("artifact").asText();
    git.refs(base, base);
  }

  @Test
  void independentReceiptAndSeparateGitDecisions() throws Exception {
    measure = true;
    tested();
    finishDelivery(root.resolve("proof"));
  }

  private void finishDelivery(Path proofs) throws Exception {
    cli(6, "accept", artifact, sha("absent"));
    var evaluation = cli(0, "evaluate", artifact).get("evaluation").asText();
    assertThat(cli(0, "evaluate", artifact).get("evaluation").asText()).isEqualTo(evaluation);
    var assessed = cli(0, "status");
    assertThat(assessed.path("state").asText()).isEqualTo("EVALUATED");
    assertThat(assessed.path("checks").asText()).isEqualTo("VERIFIED_CHECKS");
    var basis = assessed.path("assessment").path("answers").get(0).path("basis");
    assertThat(basis.path("criterionDigest").asText()).isEqualTo(sha(DESCRIPTION));
    assertThat(basis.path("literalVerified").asBoolean()).isTrue();
    assertThat(basis.path("quote").asText()).isEqualTo("+after");
    assertThat(basis.path("version").asText()).isEqualTo(sha(replacement));
    cli(6, "commit", artifact, ManagedGit.SOURCE, base);
    cli(0, "accept", artifact, evaluation);
    git.refs(base, base);
    String commit = cli(0, "commit", artifact, ManagedGit.SOURCE, base).get("commit").asText();
    assertThat(cli(0, "commit", artifact, ManagedGit.SOURCE, base).path("commit").asText())
        .isEqualTo(commit);
    git.refs(commit, base);
    String merge =
        cli(0, "merge", commit, ManagedGit.SOURCE, ManagedGit.TARGET, base).get("merge").asText();
    assertThat(
            cli(0, "merge", commit, ManagedGit.SOURCE, ManagedGit.TARGET, base)
                .path("merge")
                .asText())
        .isEqualTo(merge);
    git.refs(commit, merge);
    assertThat(git.bare("rev-list", "--parents", "-n", "1", merge))
        .isEqualTo(merge + " " + base + " " + commit);
    assertThat(calls.get()).isEqualTo(proposals == null ? 2 : 1);
    assertThat(
            c.sql(
                    "SELECT count(*) FROM implementation_events WHERE state IN ('ACCEPTED','COMMIT_CLAIMED','MERGE_CLAIMED','COMMITTED','MERGED')")
                .query(Integer.class)
                .single())
        .isEqualTo(5);
    var sequence =
        c.sql("SELECT state FROM implementation_events WHERE id=? AND rev=1 ORDER BY seq")
            .param(request)
            .query(String.class)
            .list();
    assertThat(sequence)
        .containsExactly(
            "REQUESTED",
            "PLANNED",
            "APPROVED",
            "ALLOCATING",
            "ALLOCATED",
            "RUNNING",
            "PROPOSED",
            "APPLYING",
            "PATCHED",
            "TESTING",
            "TESTED",
            "EVALUATION_APPROVED",
            "EVALUATING",
            "ASSESSED",
            "EVALUATED",
            "ACCEPTED",
            "COMMIT_APPROVED",
            "COMMIT_CLAIMED",
            "COMMIT_OBJECT",
            "COMMITTED",
            "MERGE_APPROVED",
            "MERGE_CLAIMED",
            "MERGE_OBJECT",
            "MERGED");
    for (int n = 1; n <= sequence.size(); n++) {
      assertThat(proofs.resolve("implementation-" + request + "." + n)).isRegularFile();
    }
    var history =
        boot.reviewFence(() ->
            new ImplementationHistory(
                    new ImplementationRequestRepository(data, clock), db, boot, clock)
                .load(owner, request));
    var fixed = history.event("TESTED").as(ImplementationService.Artifact.class);
    var evaluationJob = history.event("EVALUATING").as(ImplementationService.Evaluation.class);
    assertThat(Evidence.hash(fixed)).isEqualTo(artifact);
    assertThat(fixed.tests().logs()).hasSize(2);
    assertThat(evaluationJob.artifact()).isEqualTo(artifact);
    assertThat(evaluationJob.selection().evaluator().subject()).isEqualTo("judge");
    assertThat(evaluationJob.selection().reason()).isEqualTo("DISTINCT_FIRST");
    assertThat(Evidence.hash(history.event("EVALUATED").as(Assessment.class)))
        .isEqualTo(evaluation);
    if (proposals == null)
      System.out.println("implementation-ledger roots=2 local=2 tokens=20 accepted=1 git=2");

    var status = cli(0, "status");
    assertThat(status.get("state").asText()).isEqualTo("MERGED");
    assertThat(status.get("deployment").asText()).isEqualTo("NOT READY");
    assertThat(status.get("legacyParity").asText()).isEqualTo("PARTIAL");
    assertThat(status.get("retirement").asText()).isEqualTo("HOLD");
    var bytes =
        db.<Long>read(conn -> {
          try (var st = conn.createStatement();
              var row =
                  st.executeQuery(
                      "SELECT sum(size) FROM delegation_snapshots WHERE principal='implementation/local-shell'")) {
            return row.getLong(1);
          }
        });
    System.out.println("implementation-bytes " + bytes);
    assertThat(bytes).isPositive();
    assertThat(
            c.sql("SELECT count(*) FROM implementation_events WHERE root IS NOT NULL")
                .query(Integer.class)
                .single())
        .isEqualTo(2);
    assertThat(
            db.<Integer>read(conn -> {
              try (var st = conn.createStatement();
                  var row =
                      st.executeQuery(
                          "SELECT count(DISTINCT child) FROM delegation_parent_admissions WHERE path='implementation' AND local_reserved=1 AND local_calls=1 AND local_tokens=10 AND local_unknown=0 AND adopted=1 AND version=1")) {
                return row.getInt(1);
              }
            }))
        .isEqualTo(proposals == null ? 2 : 1);
  }

  @Test
  void baseMustMatchFixedSeed() throws Exception {
    assertThat(git.locked(git::inspect).oid()).isEqualTo(base);
    Files.writeString(root.resolve("seed/note.txt"), "different");
    assertThatThrownBy(() -> git.locked(git::inspect)).isInstanceOf(Failure.class);
  }

  @Test
  void detachedReplacementAndVerificationNeverCommit() throws Exception {
    git.locked(() -> {
      var work = new WorkArea(git, git.inspect(), sha("job"), () -> {});
      var area = work.allocate();
      var patch =
          work.apply(
              area,
              new dev.mikoto2000.rei.externalagent.ImplementationProposal(
                  List.of(
                      new dev.mikoto2000.rei.externalagent.ImplementationProposal.Edit(
                          "note.txt", sha("before\n"), "after\n"))));
      assertThat(
              work.test(patch, new dev.mikoto2000.rei.core.GitPatchInspector(git)::verifyFixed)
                  .status())
          .isEqualTo("VERIFIED_CHECKS");
      git.refs(base, base);
      Files.writeString(Path.of(area.path()).resolve("extra"), "untracked");
      assertThatThrownBy(() -> work.verify(patch)).isInstanceOf(Failure.class);
      return null;
    });
  }

  public static ImplementationWorkflowTest handoff(
      ReadingRun selected,
      Path fixture,
      StorageDatabase storage,
      DriverManagerDataSource source,
      ParentBoot parent,
      dev.mikoto2000.rei.fixedreview.ReviewService service,
      String id,
      String digest,
      String finding,
      dev.mikoto2000.rei.delegationplan.PlanShellExecution plans)
      throws Exception {
    var test = new ImplementationWorkflowTest();
    test.proposals = plans;
    test.root = Files.createDirectory(fixture.resolve("isolated")).toRealPath();
    test.repo = test.root.resolve("synthetic.git");
    test.owner = selected;
    test.data = source;
    test.c = JdbcClient.create(source);
    test.db = storage;
    test.boot = parent;
    test.review = service;
    test.prepareRepo("original");
    var spec = JSON.readTree(test.spec());
    ((com.fasterxml.jackson.databind.node.ObjectNode) spec)
        .putArray("references")
        .addObject()
        .put("sourceType", "CODE_FACT")
        .put("locator", "docs/a.md")
        .put("excerpt", sha("original"));
    test.request =
        test.cli(0, "request", spec.toString(), id, "1", digest, finding).path("id").asText();
    assertThat(test.cli(0, "plan").path("state").asText()).isEqualTo("PLANNED");
    test.cli(6, "run", sha("not approved"));
    assertThat(test.calls.get()).isZero();
    test.git.refs(test.base, test.base);
    return test;
  }

  private com.fasterxml.jackson.databind.JsonNode origin;
  private String completedMerge;

  private dev.mikoto2000.rei.delegationplan.PlanShellExecution proposals;

  public com.fasterxml.jackson.databind.JsonNode external() throws Exception {
    var ticket = cli(0, "status").path("proposal");
    assertThat(ticket.path("approval").asText()).isNotBlank();
    return ticket;
  }

  public void exerciseProposal(String mode, String approval, Runnable stopOrigin) throws Exception {
    if (mode.endsWith("-race")) {
      var trigger = mode.equals("origin-race") ? "RUNNING" : "EVALUATING";
      probe =
          point -> {
            if (point.equals(trigger)) stopOrigin.run();
          };
    }
    if (mode.endsWith("-managed") || mode.equals("evaluator-race")) {
      var patch = cli(0, "run", approval).path("patch").asText();
      artifact = cli(0, "test", patch).path("artifact").asText();
      boolean publish = mode.equals("changed-managed");
      if (publish) {
        var verdict = cli(0, "evaluate", artifact).path("evaluation").asText();
        cli(0, "accept", artifact, verdict);
      }
      if (mode.endsWith("-managed")) {
        var marker = managed();
        if (publish) Files.writeString(marker, "foreign");
        else Files.move(marker, root.resolve("lost-managed"));
        assertThat(cli(0, "status").path("usageEvidence").asText()).isEqualTo("HELD");
      }
      if (publish) cli(6, "commit", artifact, ManagedGit.SOURCE, base);
      else cli(6, "evaluate", artifact);
      assertThat(calls.get()).isEqualTo(publish ? 1 : 0);
      git.refs(base, base);
      assertThat(issued("1")).isOne();
      return;
    }
    if (mode.equals("reject")) {
      var patch = cli(0, "run", approval).path("patch").asText();
      artifact = cli(0, "test", patch).path("artifact").asText();
      var verdict = cli(0, "evaluate", artifact).path("evaluation").asText();
      cli(0, "reject", artifact, verdict);
      cli(6, "commit", artifact, ManagedGit.SOURCE, base);
      assertThat(calls.get()).isOne();
    } else {
      if (mode.equals("revoke")) denied = "run";
      var stopping = new java.util.concurrent.CompletableFuture<Void>();
      if (mode.equals("stop"))
        Thread.ofVirtual()
            .start(() -> {
              try {
                org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> issued("stage='RECEIVED'") == 1);
                assertThat(cli(0, "cancel").path("stopped").asBoolean()).isTrue();
                stopping.complete(null);
              } catch (Throwable failure) {
                stopping.completeExceptionally(failure);
              }
            });
      else stopping.complete(null);
      int expected =
          switch (mode) {
            case "invalid" -> 5;
            case "no-approval", "revoke" -> 3;
            default -> 6;
          };
      cli(expected, "run", approval);
      stopping.get(32, java.util.concurrent.TimeUnit.SECONDS);
      assertThat(calls.get()).isZero();
      var status = cli(0, "status");
      assertThat(status.has("patch")).isFalse();
      if (mode.equals("launch-loss")) {
        assertThat(managed().resolveSibling("lost-during-launch")).isRegularFile();
        assertThat(issued("message IS NULL AND stage='LAUNCH'")).isOne();
      }
      if (mode.equals("disconnect")) {
        assertThat(status.path("outcome").asText()).isEqualTo("UNKNOWN");
        assertThat(issued("message IS NULL AND stage='SEND_INTENT'")).isOne();
        cli(6, "run", approval);
      }
      if (mode.equals("invalid") || mode.equals("stop"))
        assertThat(issued("observed_tokens=14")).isOne();
      if (mode.equals("stop")) assertThat(issued("abort_requested=1")).isOne();
    }
    assertThat(issued("1"))
        .isEqualTo(java.util.Set.of("revoke", "no-approval", "origin-race").contains(mode) ? 0 : 1);
    git.refs(base, base);
    assertThat(
            c.sql(
                    "SELECT count(*) FROM implementation_events WHERE state IN ('ACCEPTED','COMMITTED','MERGED')")
                .query(Integer.class)
                .single())
        .isZero();
  }

  private Path managed() {
    var scope =
        db.read(conn -> {
          try (var st = conn.createStatement();
              var rows =
                  st.executeQuery(
                      "SELECT exposure_scope FROM delegation_attempts WHERE plan_ref LIKE 'copilot-v1:proposal:%'")) {
            assertThat(rows.next()).isTrue();
            String id = rows.getString(1);
            assertThat(rows.next()).isFalse();
            return id;
          }
        });
    var marker =
        root.getParent()
            .resolve("credentials/delegation-witnesses")
            .resolve(scope)
            .resolve("managed");
    return marker;
  }

  private int issued(String condition) {
    return db.read(c1 -> {
      try (var st = c1.createStatement();
          var rs =
              st.executeQuery(
                  "SELECT count(*) FROM delegation_copilot_sessions WHERE " + condition)) {
        rs.next();
        return rs.getInt(1);
      }
    });
  }

  public String approveHandoff(
      String id, String digest, String finding, String receipt, String change) throws Exception {
    var status = cli(0, "status");
    origin = status.path("review");
    assertThat(origin.path("request").asText()).isEqualTo(id);
    assertThat(origin.path("revision").asInt()).isOne();
    assertThat(origin.path("result").asText()).isEqualTo(digest);
    assertThat(origin.path("finding").path("id").asText()).isEqualTo(finding);
    assertThat(origin.path("receipt").asText()).isEqualTo(receipt);
    assertThat(origin.path("change").asText()).isEqualTo(change);
    assertThat(origin.path("evaluation").asText()).isNotBlank();
    assertThat(origin.path("criteria").get(0).asText()).isEqualTo("accuracy");
    var source = origin.path("manifest").get(0);
    assertThat(source.path("path").asText()).isEqualTo("docs/a.md");
    assertThat(source.path("digest").asText()).isEqualTo(sha("original"));
    assertThat(origin.path("baseline").asText()).isEqualTo(source.path("digest").asText());
    assertThat(status.path("manifest").path("note.txt")).isEqualTo(origin.path("baseline"));
    cli(6, "run", receipt);
    assertThat(calls.get()).isZero();
    return cli(0, "approve-run", status.get("plan").asText()).get("approval").asText();
  }

  public void deliver(String approval, Path proofs) throws Exception {
    var patch = cli(0, "run", approval).get("patch").asText();
    assertThat(cli(0, "run", approval).path("patch").asText()).isEqualTo(patch);
    assertThat(cli(0, "diff").get("diff").asText()).contains("+after");
    artifact = cli(0, "test", patch).get("artifact").asText();
    git.refs(base, base);
    finishDelivery(proofs);
    var result = cli(0, "status");
    assertThat(result.get("review")).isEqualTo(origin);
    completedMerge = result.get("merge").asText();
    assertThat(git.bare("show", completedMerge + ":note.txt").strip()).isEqualTo("after");
  }

  public void refuseStoppedOrigin(String approval) throws Exception {
    cli(6, "run", approval);
    assertThat(cli(0, "status").path("current").asText()).isEqualTo("HELD");
    assertThat(cli(0, "cancel").path("stopped").asBoolean()).isTrue();
    assertThat(cli(0, "status").path("state").asText()).isEqualTo("STOPPED");
    git.refs(base, base);
    assertThat(calls.get()).isZero();
  }

  public void verifyReopened(
      StorageDatabase storage,
      ParentBoot parent,
      dev.mikoto2000.rei.fixedreview.ReviewService service)
      throws Exception {
    db = storage;
    boot = parent;
    review = service;
    var saved = cli(0, "status");
    assertThat(saved.get("review")).isEqualTo(origin);
    assertThat(saved.get("state").asText()).isEqualTo("MERGED");
    assertThat(saved.get("merge").asText()).isEqualTo(completedMerge);
    assertThat(saved.get("artifact").asText()).isEqualTo(artifact);
    assertThat(saved.has("usageEvidence")).isFalse();
    if (proposals != null) {
      var marker = managed();
      var held = root.resolve("after-merge");
      Files.move(marker, held);
      var changed = cli(0, "status");
      assertThat(changed.path("usageEvidence").asText()).isEqualTo("HELD");
      assertThat(changed.path("merge").asText()).isEqualTo(completedMerge);
      Files.move(held, marker);
      db.transaction(conn -> {
        try (var st = conn.createStatement()) {
          assertThat(st.executeUpdate("UPDATE delegation_copilot_sessions SET observed_tokens=13"))
              .isOne();
          return null;
        }
      });
      var drift = cli(0, "status");
      assertThat(drift.path("usageEvidence").asText()).isEqualTo("HELD");
      assertThat(drift.path("merge").asText()).isEqualTo(completedMerge);
      assertThat(issued("1")).isOne();
    }
    assertThat(calls.get()).isEqualTo(proposals == null ? 2 : 1);
  }

  @Test
  void ambiguousStaleOrUnapprovedNeverAllocates() throws Exception {
    cli(2, "request", spec().replace("Update text", ""));
    String approval = approved();
    cli(6, "approve-run", approval);
    denied = "approve-run";
    cli(3, "run", approval);
    denied = "";
    revision = 2;
    registerRepository(Files.createDirectory(root.resolve("next")), "revised base\n");
    cli(0, "request", spec().replace("Update text", "Revised objective"));
    revision = 1;
    cli(6, "run", approval);
    revision = 2;
    cli(6, "run", approval);
    var human = owner;
    owner = SubAgentRunner.shellDelegationOwner("foreign", "other", root, "project");
    cli(3, "status");
    owner = human;
    cli(0, "cancel");
    cli(3, "plan");
    assertThat(calls.get()).isZero();
    git.refs(base, base);
  }

  @Test
  void isolationAndLeaseAreMandatory() throws Exception {
    var selected = host;
    host = changed("exclusive", false);
    cli(4, "request", spec());
    host = changed("protectedTarget", true);
    cli(3, "request", spec());
    host = selected;
    String approval = approved();
    clock = Clock.fixed(java.time.Instant.ofEpochMilli(host.expires()), java.time.ZoneOffset.UTC);
    cli(3, "run", approval);
    assertThat(calls.get()).isZero();
  }

  Registration changed(String field, Object value) throws Exception {
    var node = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.valueToTree(host);
    node.set(field, JSON.valueToTree(value));
    return JSON.treeToValue(node, Registration.class);
  }

  @Test
  void failedRequiredCheckAndUndeliveredResultCannotAdvance() throws Exception {
    replacement = "not accepted";
    String proof = approved();
    var patch = cli(0, "run", proof).get("patch").asText();
    cli(1, "test", patch);
    cli(6, "test", patch);
    cli(6, "run", proof);
    cli(6, "evaluate", patch);
    assertThat(cli(0, "status").get("state").asText()).isEqualTo("TEST_FAILED");
    git.refs(base, base);
    assertThat(calls.get()).isOne();
  }

  @Test
  void stoppingBeforeModelAdmissionCannotBeRedelivered() throws Exception {
    var approval = approved();
    probe =
        point -> {
          if (point.equals("RUNNING")) service().execute(owner, "cancel", request, 1, List.of());
        };
    cli(6, "run", approval);
    cli(6, "run", approval);
    assertThat(cli(0, "status").path("state").asText()).isEqualTo("STOPPED");
    assertThat(calls.get()).isZero();
  }

  @Test
  void testInterruptedBeforeCompletionIsNotReplayable() throws Exception {
    var patch = cli(0, "run", approved()).get("patch").asText();
    probe =
        point -> {
          if (point.equals("TESTING")) throw new IllegalStateException();
        };
    cli(6, "test", patch);
    cli(6, "test", patch);
    assertThat(cli(0, "status").path("state").asText()).isEqualTo("TESTING");
    cli(0, "cancel");
    cli(3, "evaluate", patch);
    git.refs(base, base);
  }

  @Test
  void negativeEvaluationStaysPinnedAndCannotBeOverridden() throws Exception {
    verdict = "FAILED";
    tested();
    String result = cli(0, "evaluate", artifact).path("evaluation").asText();
    cli(3, "accept", artifact, result);
    cli(3, "evaluate", artifact, "choose-another");
    cli(0, "reject", artifact, result);
    cli(6, "accept", artifact, result);
    assertThat(cli(0, "evaluate", artifact).path("evaluation").asText()).isEqualTo(result);
    assertThat(calls.get()).isEqualTo(2);
    git.refs(base, base);
  }

  @Test
  void changedArtifactAndPolicyBlockReceipt() throws Exception {
    tested();
    String result = cli(0, "evaluate", artifact).path("evaluation").asText();
    cli(6, "accept", sha("other"), result);
    cli(6, "accept", artifact, sha("wrong"));
    denied = "evaluate";
    cli(3, "accept", artifact, result);
    denied = "";
    try (var entries = Files.list(root)) {
      Files.writeString(
          entries
              .filter(p -> p.getFileName().toString().startsWith("work-"))
              .findFirst()
              .orElseThrow()
              .resolve("note.txt"),
          "later");
    }
    cli(6, "accept", artifact, result);
    cli(6, "commit", artifact, ManagedGit.SOURCE, base);
    git.refs(base, base);
  }

  String accepted() throws Exception {
    tested();
    var evaluation = cli(0, "evaluate", artifact).path("evaluation").asText();
    cli(0, "accept", artifact, evaluation);
    return evaluation;
  }

  @Test
  void raceForHumanReceiptAndRestoreOldBusinessImage() throws Exception {
    tested();
    var eval = cli(0, "evaluate", artifact).path("evaluation").asText();
    var barrier = new java.util.concurrent.CyclicBarrier(2);
    var left = service();
    var right = service();
    try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var futures =
          List.of(left, right).stream()
              .map(instance ->
                  threads.submit(() -> {
                    barrier.await(20, java.util.concurrent.TimeUnit.SECONDS);
                    try {
                      instance.execute(owner, "accept", request, 1, List.of(artifact, eval));
                      return 0;
                    } catch (Failure f) {
                      return f.code;
                    }
                  }))
              .toList();
      assertThat(List.of(futures.get(0).get(), futures.get(1).get()))
          .containsExactlyInAnyOrder(0, 6);
    }
    assertThat(c.sql("DELETE FROM implementation_events WHERE state='ACCEPTED'").update()).isOne();
    cli(6, "accept", artifact, eval);
    cli(6, "status");
    git.refs(base, base);
  }

  @Test
  void missingIndependentWitnessCannotBeRegenerated() throws Exception {
    String approval = approved();
    var witness = root.resolve("proof/implementation-" + request + ".3");
    Files.move(witness, witness.resolveSibling("saved"));
    cli(6, "run", approval);
    cli(6, "status");
    assertThat(witness).doesNotExist();
    assertThat(calls.get()).isZero();
  }

  @Test
  void restoreOldStorageAdmissionRejectsGitEvenAfterHumanDecision() throws Exception {
    accepted();
    db.transaction(conn -> {
      try (var st = conn.createStatement()) {
        assertThat(
                st.executeUpdate(
                    "UPDATE delegation_parent_admissions SET local_tokens=9 WHERE path='implementation'"))
            .isEqualTo(2);
        return null;
      }
    });
    assertThat(cli(0, "status").path("current").asText()).isEqualTo("HELD");
    cli(6, "commit", artifact, ManagedGit.SOURCE, base);
    git.refs(base, base);
  }

  @Test
  void objectOnlyAndConcurrentRefMoveAreNotSuccessfulPublication() throws Exception {
    accepted();
    probe =
        phase -> {
          if (phase.equals("COMMIT_OBJECT")) git.bare("update-ref", "-d", ManagedGit.TARGET, base);
        };
    cli(6, "commit", artifact, ManagedGit.SOURCE, base);
    String claim = cli(0, "status").get("claim").asText();
    cli(6, "reconcile", claim);
    cli(6, "commit", artifact, ManagedGit.SOURCE, base);
    assertThat(git.bare("rev-parse", ManagedGit.SOURCE)).isEqualTo(base);
  }

  @Test
  void commitAndMergePublicationSurviveBusinessInsertFailure() throws Exception {
    accepted();
    c.sql(
            "CREATE TRIGGER lose_completion BEFORE INSERT ON implementation_events WHEN NEW.state IN ('COMMITTED','MERGED') BEGIN SELECT RAISE(ABORT,'stop'); END")
        .update();
    cli(6, "commit", artifact, ManagedGit.SOURCE, base);
    var commit = git.bare("rev-parse", ManagedGit.SOURCE);
    assertThat(commit).isNotEqualTo(base);
    String claim = cli(0, "status").path("claim").asText();
    cli(6, "commit", artifact, ManagedGit.SOURCE, base);
    c.sql("DROP TRIGGER lose_completion").update();
    cli(0, "reconcile", claim);
    cli(0, "reconcile", claim);
    probe =
        phase -> {
          if (phase.equals("MERGE_PUBLISHED")) throw new IllegalStateException();
        };
    cli(6, "merge", commit, ManagedGit.SOURCE, ManagedGit.TARGET, base);
    var merged = git.bare("rev-parse", ManagedGit.TARGET);
    assertThat(merged).isNotEqualTo(base);
    cli(0, "cancel");
    cli(6, "reconcile", claim);
    var second = cli(0, "status").path("claim").asText();
    assertThat(cli(0, "reconcile", second).get("merge").asText()).isEqualTo(merged);
    git.refs(commit, merged);
    assertThat(
            c.sql("SELECT count(*) FROM implementation_events WHERE state LIKE '%_CLAIMED'")
                .query(Integer.class)
                .single())
        .isEqualTo(2);
  }

  @Test
  void claimConsumesAuthorityBeforeRevocation() throws Exception {
    accepted();
    probe =
        phase -> {
          if (phase.equals("COMMIT_CLAIMED")) denied = "commit";
        };
    cli(3, "commit", artifact, ManagedGit.SOURCE, base);
    denied = "";
    cli(6, "commit", artifact, ManagedGit.SOURCE, base);
    cli(6, "reconcile", cli(0, "status").path("claim").asText());
    git.refs(base, base);
  }

  @Test
  void fallbackPreservesUsageButCannotBeAcceptedOrRetried() throws Exception {
    tested();
    fallback = true;
    cli(4, "evaluate", artifact);
    var result = cli(0, "status");
    assertThat(result.path("current").asText()).isEqualTo("HELD");
    assertThat(result.path("EVALUATING").path("tokens").asLong()).isEqualTo(10);
    fallback = false;
    cli(4, "evaluate", artifact);
    assertThat(calls.get()).isEqualTo(2);
    git.refs(base, base);
  }

  @Test
  void aliasAndUnknownLineageDoNotOpenARequiredEvaluation() throws Exception {
    var a = actor("judge");
    var opaque =
        new Actor(
            a.binding(),
            a.subject(),
            a.controller(),
            a.runtime(),
            null,
            a.destination(),
            a.accountGeneration(),
            a.funding(),
            a.certificate(),
            1,
            true,
            true);
    host = changed("floor", "required");
    host = changed("evaluators", List.of(opaque));
    tested();
    cli(4, "evaluate", artifact);
    assertThat(calls.get()).isOne();
    assertThat(cli(0, "status").path("selection").path("reason").asText()).isEqualTo("HELD");
    git.refs(base, base);
  }

  @Test
  void deletionOfPublishedReceiptHoldsMergeAfterRestart() throws Exception {
    accepted();
    var result = cli(0, "commit", artifact, ManagedGit.SOURCE, base);
    String commit = result.path("commit").asText();
    boot.close();
    boot =
        new ParentBoot(
            db,
            new PersistentCheckpointRepository(data, new CheckpointProperties()).parentOrigin(),
            root.resolve("proof"));
    var witness = root.resolve("proof/implementation-" + result.path("claim").asText() + ".1");
    assertThat(cli(0, "status").path("current").asText()).isEqualTo("MATCHED");
    Files.move(witness, witness.resolveSibling("offline"));
    cli(6, "merge", commit, ManagedGit.SOURCE, ManagedGit.TARGET, base);
    git.refs(commit, base);
  }

  @Test
  void cancelWhileEvaluatorHasSubscribedNeverReopensReceipt() throws Exception {
    tested();
    var entered = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    modelGate =
        ignored -> {
          entered.countDown();
          try {
            assertThat(release.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
        };
    var evaluator = service();
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var outcome =
          pool.submit(() -> {
            try {
              evaluator.execute(owner, "evaluate", request, 1, List.of(artifact));
              return true;
            } catch (RuntimeException stopped) {
              return false;
            }
          });
      try {
        assertThat(entered.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        measure = true;
        cli(0, "cancel");
      } finally {
        release.countDown();
      }
      assertThat(outcome.get(30, java.util.concurrent.TimeUnit.SECONDS)).isFalse();
    }
    var status = cli(0, "status");
    assertThat(status.path("state").asText()).isEqualTo("STOPPED");
    assertThat(status.path("EVALUATING").path("calls").asInt()).isOne();
    assertThat(status.has("evaluation")).isFalse();
    cli(3, "evaluate", artifact);
    cli(3, "accept", artifact, sha("fake"));
    git.refs(base, base);
  }

  @Test
  void failedTestAndUnownedDirtyWorktreeNeverOpenGit() throws Exception {
    String approval = approved();
    git.bare("worktree", "add", "--detach", root.resolve("foreign").toString(), base);
    Path other = Files.writeString(root.resolve("foreign/untracked"), "preserve");
    var claim = Files.writeString(root.resolve("legacy.merge-claim"), "never remove");
    cli(6, "run", approval);
    assertThat(other).hasContent("preserve");
    assertThat(claim).hasContent("never remove");
    assertThat(calls.get()).isZero();
    git.refs(base, base);
  }

  @Test
  void sourceMovementAfterMergeObjectPreservesTarget() throws Exception {
    accepted();
    String commit = cli(0, "commit", artifact, ManagedGit.SOURCE, base).get("commit").asText();
    probe =
        phase -> {
          if (phase.equals("MERGE_OBJECT")) git.bare("update-ref", "-d", ManagedGit.SOURCE, commit);
        };
    cli(6, "merge", commit, ManagedGit.SOURCE, ManagedGit.TARGET, base);
    var status = cli(0, "status");
    assertThat(status.path("outcome").asText()).isEqualTo("UNKNOWN");
    cli(6, "reconcile", status.path("claim").asText());
    assertThat(git.bare("rev-parse", ManagedGit.TARGET)).isEqualTo(base);
  }

  @Test
  void changedFundingOrAuthorityCannotReuseDecision() throws Exception {
    var approval = approved();
    var a = host.author();
    var alternate =
        new Actor(
            a.binding(),
            a.subject(),
            a.controller(),
            a.runtime(),
            a.lineage(),
            a.destination(),
            a.accountGeneration(),
            "api",
            a.certificate(),
            1,
            true,
            true);
    host = changed("author", alternate);
    cli(3, "run", approval);
    host = changed("author", a);
    host = changed("epoch", 2);
    cli(3, "run", approval);
    assertThat(calls.get()).isZero();
  }

  @Test
  void proposalOutOfBoundsNeverWrites() throws Exception {
    replacement = "x".repeat(1025);
    String approval = approved();
    cli(6, "run", approval);
    cli(6, "run", approval);
    try (var paths = Files.list(root)) {
      var output =
          paths
              .filter(dir -> dir.getFileName().toString().startsWith("work-"))
              .findFirst()
              .orElseThrow();
      assertThat(output.resolve("note.txt")).hasContent("before");
    }
    git.refs(base, base);
  }

  @Test
  void appliedButUnsavedPatchStaysUnknownAndCannotBeReissued() throws Exception {
    var approval = approved();
    c.sql(
            "CREATE TRIGGER lose_patch BEFORE INSERT ON implementation_events WHEN NEW.state='PATCHED' BEGIN SELECT RAISE(ABORT,'lost'); END")
        .update();
    cli(6, "run", approval);
    c.sql("DROP TRIGGER lose_patch").update();
    var status = cli(0, "status");
    assertThat(status.path("state").asText()).isEqualTo("APPLYING");
    assertThat(status.path("outcome").asText()).isEqualTo("UNKNOWN");
    assertThat(status.path("current").asText()).isEqualTo("HELD");
    assertThat(status.path("RUNNING").path("tokens").asInt()).isEqualTo(10);
    cli(6, "run", approval);
    cli(6, "test", sha("unconfirmed"));
    assertThat(calls.get()).isOne();
    try (var entries = Files.list(root)) {
      var dir =
          entries
              .filter(p -> p.getFileName().toString().startsWith("work-"))
              .findFirst()
              .orElseThrow();
      assertThat(Files.readString(dir.resolve("note.txt"))).isEqualTo("after\n");
    }
    git.refs(base, base);
  }

  @Test
  void stopWithMissingEvidenceClosesAdmissionAndPreservesGap() throws Exception {
    var approval = approved();
    var missing = root.resolve("proof/implementation-" + request + ".2");
    var backup = Files.move(missing, missing.resolveSibling("old"));
    var stop = cli(0, "cancel");
    assertThat(stop.path("stopped").asBoolean()).isTrue();
    assertThat(stop.path("stop").asText()).isEqualTo("CONFIRMED");
    assertThat(stop.has("spec")).isFalse();
    assertThat(missing).doesNotExist();
    Files.move(backup, missing);
    cli(3, "run", approval);
    assertThat(cli(0, "cancel").path("stop").asText()).isEqualTo("CONFIRMED");
    assertThat(calls.get()).isZero();
  }

  @Test
  void cancelledWithLostReceiptCanBePresentedAgain() throws Exception {
    var approval = approved();
    c.sql(
            "CREATE TRIGGER block_stop BEFORE INSERT ON implementation_events WHEN NEW.state='STOPPED' BEGIN SELECT RAISE(ABORT,'lost'); END")
        .update();
    assertThat(cli(0, "cancel").path("stop").asText()).isEqualTo("CONFIRMED");
    c.sql("DROP TRIGGER block_stop").update();
    cli(3, "run", approval);
    cli(0, "cancel");
    cli(0, "cancel");
    assertThat(
            c.sql("SELECT count(*) FROM implementation_events WHERE state='STOPPED'")
                .query(Integer.class)
                .single())
        .isOne();
    assertThat(calls.get()).isZero();
  }

  @Test
  void observedExpiryCannotBeRolledBack() throws Exception {
    var approval = approved();
    var previous = clock;
    clock = Clock.fixed(java.time.Instant.ofEpochMilli(host.expires()), java.time.ZoneOffset.UTC);
    assertThat(cli(0, "status").path("current").asText()).isEqualTo("HELD");
    clock = previous;
    boot.close();
    boot =
        new ParentBoot(
            db,
            new PersistentCheckpointRepository(data, new CheckpointProperties()).parentOrigin(),
            root.resolve("proof"));
    cli(3, "run", approval);
    cli(0, "cancel");
    assertThat(calls.get()).isZero();
  }

  boolean omitBasis;
  private static final String DESCRIPTION = "contains after";
  boolean wrongCriterion;

  @Test
  void unsupportedEvaluationNeedsAnAnchor() throws Exception {
    tested();
    omitBasis = true;
    var result = cli(0, "evaluate", artifact);
    assertThat(result.path("assessment").path("passed").asBoolean()).isFalse();
    cli(3, "accept", artifact, result.get("evaluation").asText());
    cli(0, "reject", artifact, result.get("evaluation").asText());
    git.refs(base, base);
  }

  @Test
  void nextRevisionCannotClaimRejectedRepository() throws Exception {
    verdict = "FAILED";
    tested();
    var evaluation = cli(0, "evaluate", artifact).get("evaluation").asText();
    cli(0, "reject", artifact, evaluation);
    revision = 2;
    cli(6, "request", spec());
    assertThat(calls.get()).isEqualTo(2);
  }

  @Test
  void authorStopReconcilesPendingParentWithoutRestoringBusinessProof() throws Exception {
    interruptParent(false);
  }

  @Test
  void pendingOriginCannotRecreateMissingParentIntent() throws Exception {
    interruptParent(true);
  }

  private void interruptParent(boolean interruptStorage) throws Exception {
    var approval = approved();
    var inModel = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    modelGate =
        model -> {
          inModel.countDown();
          try {
            assertThat(release.await(45, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
          } catch (InterruptedException interrupt) {
            Thread.currentThread().interrupt();
          }
        };
    var author = service();
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var outcome =
          pool.submit(() -> {
            try {
              author.execute(owner, "run", request, 1, List.of(approval));
              return true;
            } catch (RuntimeException stopped) {
              return false;
            }
          });
      try {
        assertThat(inModel.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        var missing = root.resolve("proof/implementation-" + request + ".3");
        Files.move(missing, missing.resolveSibling("offline-approval"));
        if (interruptStorage) {
          db.transaction(conn -> {
            try (var st = conn.createStatement()) {
              st.execute(
                  "CREATE TRIGGER block_s BEFORE INSERT ON delegation_parent_stops BEGIN SELECT RAISE(ABORT,'hold'); END");
            }
            return null;
          });
          assertThat(cli(0, "cancel").path("stop").asText()).isEqualTo("REQUESTED");
          assertThat(
                  c.sql(
                          "SELECT count(*) FROM checkpoint_parent_origins WHERE intent IS NOT NULL AND confirmed IS NULL")
                      .query(Integer.class)
                      .single())
              .isOne();
          db.transaction(conn -> {
            try (var st = conn.createStatement()) {
              st.execute("DROP TRIGGER block_s");
            }
            return null;
          });
          try (var files = Files.list(root.resolve("proof"))) {
            var pending =
                files.filter(p -> p.toString().endsWith(".pending")).findFirst().orElseThrow();
            var original = Files.move(pending, pending.resolveSibling("disconnected"));
            assertThat(cli(0, "cancel").path("stop").asText()).isEqualTo("REQUESTED");
            assertThat(pending).doesNotExist();
            Files.move(original, pending);
          }
        }
        c.sql(
                "CREATE TRIGGER delay_confirm BEFORE UPDATE OF confirmed ON checkpoint_parent_origins BEGIN SELECT RAISE(ABORT,'hold'); END")
            .update();
        assertThat(cli(0, "cancel").path("stop").asText()).isEqualTo("REQUESTED");
        c.sql("DROP TRIGGER delay_confirm").update();
        var result = cli(0, "cancel");
        assertThat(result.path("stop").asText()).isEqualTo("CONFIRMED");
        assertThat(result.path("business").asText()).isEqualTo("HELD");
        assertThat(missing).doesNotExist();
        assertThat(
                c.sql("SELECT count(*) FROM checkpoint_parent_origins WHERE confirmed=intent")
                    .query(Integer.class)
                    .single())
            .isOne();
      } finally {
        release.countDown();
      }
      assertThat(outcome.get(45, java.util.concurrent.TimeUnit.SECONDS)).isFalse();
    }
    assertThat(calls.get()).isOne();
    git.refs(base, base);
  }

  @Test
  void onlyOwnerMayStopAndUnverifiableIdentityIsHeld() throws Exception {
    var approval = approved();
    var saved = owner;
    owner = SubAgentRunner.shellDelegationOwner("stranger", "other", root, "project");
    cli(3, "cancel");
    owner = saved;
    for (int j = 1; j <= 3; j++) {
      var path = root.resolve("proof/implementation-" + request + "." + j);
      Files.move(path, path.resolveSibling("lost-" + j));
    }
    cli(5, "cancel");
    cli(6, "run", approval);
    assertThat(calls.get()).isZero();
  }

  @Test
  void monotonicDeadlineSurvivesStaticWallAndNewCommandInstances() throws Exception {
    var elapsed = new java.util.concurrent.atomic.AtomicLong();
    ticks = elapsed::get;
    clock = Clock.fixed(clock.instant(), java.time.ZoneOffset.UTC);
    var approval = approved();
    elapsed.set(java.time.Duration.ofMinutes(6).toNanos());
    cli(3, "run", approval);
    elapsed.set(0);
    cli(3, "run", approval);
    assertThat(calls.get()).isZero();
    cli(0, "cancel");
  }

  @Test
  void revokedRunCannotBeResurrectedByPermissionOrClockChange() throws Exception {
    var approval = approved();
    denied = "approve-run";
    cli(3, "run", approval);
    denied = "";
    cli(6, "run", approval);
    host = changed("expires", host.expires() + 300000);
    cli(3, "run", approval);
    assertThat(calls.get()).isZero();
    cli(0, "cancel");
  }

  @Test
  void expiredMergeNeverPublishesButAnEarlierPublicationCanStillBeReconciled() throws Exception {
    accepted();
    probe =
        point -> {
          if (point.equals("COMMIT_PUBLISHED")) throw new IllegalStateException();
        };
    cli(6, "commit", artifact, ManagedGit.SOURCE, base);
    var previous = clock;
    clock = Clock.fixed(java.time.Instant.ofEpochMilli(host.expires()), java.time.ZoneOffset.UTC);
    var status = cli(0, "status");
    assertThat(status.path("outcome").asText()).isEqualTo("UNKNOWN");
    String commit = cli(0, "reconcile", status.path("claim").asText()).get("commit").asText();
    clock = previous;
    cli(3, "merge", commit, ManagedGit.SOURCE, ManagedGit.TARGET, base);
    cli(0, "cancel");
    git.refs(commit, base);
    assertThat(calls.get()).isEqualTo(2);
  }

  @Test
  void aModelVerdictWithTheWrongCriterionDigestCannotBeAccepted() throws Exception {
    wrongCriterion = true;
    tested();
    var result = cli(0, "evaluate", artifact);
    var assessment = result.path("assessment");
    assertThat(assessment.path("passed").asBoolean(true)).isFalse();
    var answer = assessment.path("answers").get(0);
    assertThat(answer.path("modelVerdict").asText()).isEqualTo("VERIFIED");
    assertThat(answer.path("evaluation").path("status").asText()).isEqualTo("NOT_VERIFIED");
    assertThat(answer.path("basis").path("criterionDigest").asText()).isEqualTo(sha(DESCRIPTION));
    assertThat(answer.path("basis").path("version").asText()).isEqualTo(sha(replacement));
    assertThat(answer.path("missing").isEmpty()).isFalse();
    cli(3, "accept", artifact, result.get("evaluation").asText());
    git.refs(base, base);
    assertThat(calls.get()).isEqualTo(2);
  }

  @Test
  void revisionTwoOwnsAnotherRepositoryAndCannotReplayRevisionOne() throws Exception {
    verdict = "FAILED";
    tested();
    String original = request;
    String oldArtifact = artifact;
    var old = cli(0, "evaluate", artifact);
    String judgment = old.path("evaluation").asText();
    String proof = old.get("approval").asText();
    cli(0, "reject", artifact, judgment);
    var first = git;
    String firstBase = base;
    var oldWork = root.resolve("work-" + old.path("area").asText().substring(0, 24));
    var oldWitnesses =
        c.sql("SELECT evidence FROM implementation_events WHERE rev=1 ORDER BY seq")
            .query(String.class)
            .list();
    revision = 2;
    verdict = "VERIFIED";
    registerRepository(Files.createDirectory(root.resolve("next")), "second before\n");
    String next = spec().replace("Update text", "Correct the rejected text");
    var fresh = cli(0, "request", next);
    assertThat(fresh.get("id").asText()).isEqualTo(original);
    assertThat(fresh.path("previous").path("decision").asText()).isEqualTo("REJECTED");
    assertThat(cli(0, "request", next).path("revision").asInt()).isEqualTo(2);
    var plan = cli(0, "plan");
    cli(6, "approve-run", old.get("plan").asText());
    cli(6, "run", proof);
    var approval = cli(0, "approve-run", plan.get("plan").asText()).get("approval").asText();
    cli(6, "run", proof);
    var patch = cli(0, "run", approval).get("patch").asText();
    cli(0, "run", approval);
    artifact = cli(0, "test", patch).get("artifact").asText();
    cli(6, "evaluate", oldArtifact);
    var eval = cli(0, "evaluate", artifact).get("evaluation").asText();
    cli(0, "evaluate", artifact);
    cli(6, "accept", artifact, judgment);
    cli(0, "accept", artifact, eval);
    cli(6, "commit", oldArtifact, ManagedGit.SOURCE, firstBase);
    var commit = cli(0, "commit", artifact, ManagedGit.SOURCE, base).get("commit").asText();
    cli(6, "merge", commit, ManagedGit.SOURCE, ManagedGit.TARGET, firstBase);
    var merge =
        cli(0, "merge", commit, ManagedGit.SOURCE, ManagedGit.TARGET, base).get("merge").asText();
    git.refs(commit, merge);
    first.refs(firstBase, firstBase);
    revision = 1;
    var prior = cli(0, "status");
    assertThat(prior.get("state").asText()).isEqualTo("REJECTED");
    assertThat(prior.get("evaluation").asText()).isEqualTo(judgment);
    assertThat(prior.get("successor").asInt()).isEqualTo(2);
    assertThat(prior.path("assessment").path("passed").asBoolean()).isFalse();
    assertThat(prior.path("EVALUATING").path("tokens").asInt()).isEqualTo(10);
    assertThat(Files.readString(oldWork.resolve("note.txt"))).isEqualTo("after\n");
    assertThat(
            c.sql("SELECT evidence FROM implementation_events WHERE rev=1 ORDER BY seq")
                .query(String.class)
                .list())
        .isEqualTo(oldWitnesses);
    cli(6, "run", proof);
    cli(6, "cancel");
    assertThat(calls.get()).isEqualTo(4);
    assertThat(
            c.sql("SELECT count(DISTINCT root) FROM implementation_events")
                .query(Integer.class)
                .single())
        .isEqualTo(4);
    db.read(conn -> {
      try (var st = conn.createStatement();
          var row =
              st.executeQuery(
                  "SELECT count(*),sum(local_reserved),sum(local_tokens) FROM delegation_parent_admissions WHERE path='implementation'")) {
        assertThat(row.next()).isTrue();
        assertThat(row.getInt(1)).isEqualTo(4);
        assertThat(row.getInt(2)).isEqualTo(4);
        assertThat(row.getLong(3)).isEqualTo(40);
      }
      return null;
    });
    System.out.println("revision-ledger roots=4 reserved=4 tokens=40 rejected=1 accepted=1 git=2");
    db.transaction(conn -> {
      try (var st =
          conn.prepareStatement(
              "UPDATE delegation_parent_admissions SET local_tokens=8 WHERE child=?")) {
        st.setString(1, prior.path("EVALUATING").path("child").asText());
        assertThat(st.executeUpdate()).isOne();
        return null;
      }
    });
    var drift = cli(0, "status");
    assertThat(drift.path("current").asText()).isEqualTo("HELD");
    assertThat(drift.path("EVALUATING").path("tokens").asInt()).isEqualTo(10);
    assertThat(drift.path("usageEvidence").asText()).isEqualTo("HELD");
    assertThat(drift.path("successor").asInt()).isEqualTo(2);
    revision = 2;
    assertThat(c.sql("DELETE FROM implementation_events WHERE rev=2 AND state='MERGED'").update())
        .isOne();
    cli(6, "status");
    cli(6, "merge", commit, ManagedGit.SOURCE, ManagedGit.TARGET, base);
    first.refs(firstBase, firstBase);
    git.refs(commit, merge);
  }

  @Test
  void failedChecksAllowFreshRequestOnlyWithPreservedPriorOwnership() throws Exception {
    replacement = "unsatisfactory";
    var proof = approved();
    var patch = cli(0, "run", proof).get("patch").asText();
    cli(1, "test", patch);
    var previous = host;
    revision = 2;
    registerRepository(Files.createDirectory(root.resolve("second")), "new base\n");
    String spec2 = spec().replace("Update text", "Correct previous failure");
    cli(0, "request", spec2);
    var key = Evidence.hash("synthetic-repo/v1", previous.repo());
    var prior = root.resolve("proof/implementation-" + key + ".1");
    Files.move(prior, prior.resolveSibling("missing-owner"));
    cli(6, "plan");
    assertThat(prior).doesNotExist();
    assertThat(calls.get()).isOne();
    git.refs(base, base);
  }

  String generationKey() {
    return Evidence.hash(
        "implementation-generation/v1",
        owner.projectId(),
        owner.conversationId(),
        "local-shell",
        request,
        revision);
  }

  @Test
  void missingStopIntentCannotReopenOrBeRecreated() throws Exception {
    var approval = approved();
    c.sql(
            "CREATE TRIGGER block_receipt BEFORE INSERT ON implementation_events WHEN NEW.state='STOPPED' BEGIN SELECT RAISE(ABORT,'lost'); END")
        .update();
    assertThat(cli(0, "cancel").path("stop").asText()).isEqualTo("CONFIRMED");
    var intent = root.resolve("proof/implementation-stop-" + generationKey());
    Files.move(intent, intent.resolveSibling("missing-intent"));
    cli(3, "run", approval);
    assertThat(cli(0, "status").path("current").asText()).isEqualTo("HELD");
    revision = 2;
    registerRepository(Files.createDirectory(root.resolve("replacement")), "new base\n");
    cli(3, "request", spec());
    revision = 1;
    assertThat(cli(0, "cancel").path("current").asText()).isEqualTo("HELD");
    assertThat(intent).doesNotExist();
    assertThat(calls.get()).isZero();
  }

  @Test
  void authorProfileRestorationCannotResurrectApproval() throws Exception {
    var approval = approved();
    admin.denyProfile("pro", true);
    assertThat(cli(0, "status").path("current").asText()).isEqualTo("HELD");
    admin.denyProfile("pro", false);
    cli(6, "run", approval);
    assertThat(calls.get()).isZero();
  }

  @Test
  void evaluatorProfileRestorationCannotResurrectAcceptance() throws Exception {
    tested();
    var proof = cli(0, "evaluate", artifact).path("evaluation").asText();
    admin.denyProfile("eval", true);
    assertThat(cli(0, "status").path("current").asText()).isEqualTo("HELD");
    admin.denyProfile("eval", false);
    cli(6, "accept", artifact, proof);
    git.refs(base, base);
  }

  @Test
  void requestDenialInvalidatesOldApproval() throws Exception {
    var approval = approved();
    denied = "request";
    cli(3, "request", spec());
    denied = "";
    cli(6, "run", approval);
    assertThat(calls.get()).isZero();
  }

  @Test
  void restoredLifetimeAloneDoesNotEraseAnObservedExpiry() throws Exception {
    var approval = approved();
    var file = root.resolve("proof/implementation-lifetime-" + generationKey());
    var original = Files.readString(file);
    var previous = clock;
    clock = Clock.fixed(java.time.Instant.ofEpochMilli(host.expires()), java.time.ZoneOffset.UTC);
    cli(3, "run", approval);
    Files.writeString(file, original);
    clock = previous;
    cli(3, "run", approval);
    assertThat(calls.get()).isZero();
  }

  @Test
  void confirmedStopDoesNotReconstructLostConfirmation() throws Exception {
    var approval = approved();
    assertThat(cli(0, "cancel").path("stop").asText()).isEqualTo("CONFIRMED");
    var receipt =
        root.resolve("proof/implementation-stop-" + Evidence.hash(generationKey(), "confirmed"));
    Files.move(receipt, receipt.resolveSibling("missing-confirmation"));
    assertThat(cli(0, "cancel").path("current").asText()).isEqualTo("HELD");
    assertThat(receipt).doesNotExist();
    cli(6, "run", approval);
    assertThat(calls.get()).isZero();
  }

  @Test
  void originalAssessmentDigestDoesNotChangeWhenAnswerGainsFields() throws Exception {
    var old =
        JSON.readTree(
            """
            {"artifact":"original","attempt":"attempt","answers":[{"evaluation":null,"missing":["unknown"]}],"passed":false}
            """);
    var event = new ImplementationHistory.Event(1, 1, "EVALUATED", old.toString(), "image", null);
    assertThat(event.valueDigest())
        .isEqualTo(Evidence.hash(old))
        .isNotEqualTo(Evidence.hash(event.as(Assessment.class)));
  }

  @Test
  void noSuccessfulAcknowledgementWithoutAnyDurableStop() throws Exception {
    var approval = approved();
    var file = root.resolve("proof/implementation-lifetime-" + generationKey());
    var original = Files.readString(file);
    Files.writeString(file, "?".repeat(129));
    c.sql(
            "CREATE TRIGGER unavailable BEFORE INSERT ON implementation_events WHEN NEW.state='STOPPED' BEGIN SELECT RAISE(ABORT,'lost'); END")
        .update();
    cli(6, "cancel");
    c.sql("DROP TRIGGER unavailable").update();
    Files.writeString(file, original);
    assertThat(cli(0, "cancel").path("stop").asText()).isEqualTo("CONFIRMED");
    cli(6, "run", approval);
    assertThat(calls.get()).isZero();
  }
}
