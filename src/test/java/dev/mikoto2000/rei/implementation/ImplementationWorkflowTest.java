package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.*;
import static org.assertj.core.api.Assertions.*;

import dev.mikoto2000.rei.checkpoint.*;
import dev.mikoto2000.rei.externalagent.ImplementationRequestRepository;
import dev.mikoto2000.rei.implementation.ImplementationHost.*;
import dev.mikoto2000.rei.storage.*;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.delegation.*;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.*;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ImplementationWorkflowTest {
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
    admin = ImplementationLocal.create(root, clock, this::reply);
    admin.registerParentAuthority(boot);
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
            "project",
            "session",
            root.toString(),
            1,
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
            actor("write"),
            List.of(actor("judge")));
    git = new ManagedGit(host, () -> {});
    git.git(
        root,
        "",
        "init",
        "--template=",
        "--bare",
        "--object-format=sha256",
        "--initial-branch=unused",
        repo.toString());
    Files.writeString(repo.resolve("config"), ManagedGit.CONFIG);
    Files.writeString(Files.createDirectory(root.resolve("seed")).resolve("note.txt"), "before\n");
    String blob = git.git(repo, "before\n", "hash-object", "-w", "--stdin").strip();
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

  String artifact;
  String verdict = "VERIFIED";
  String replacement = "after\n";

  String reply(String model, String input) {
    calls.incrementAndGet();
    Object body;
    if (model.equals("author")) {
      assertThat(input).contains("before");
      body =
          Map.of(
              "edits",
              List.of(
                  Map.of(
                      "path",
                      "note.txt",
                      "expectedSha256",
                      sha("before\n"),
                      "replacement",
                      replacement)));
    } else {
      assertThat(input)
          .contains(artifact, "+after", "C1")
          .doesNotContain("synthetic.git", "generation");
      body =
          Map.of(
              "artifact",
              artifact,
              "criteria",
              List.of(
                  Map.of(
                      "criterion",
                      "C1",
                      "verdict",
                      verdict,
                      "reason",
                      "the patch includes the expected literal",
                      "missing",
                      List.of())));
    }
    return json(
        Map.of(
            "status", "SUCCESS", "summary", "text review", "result", body, "warnings", List.of()));
  }

  ImplementationService service() {
    return new ImplementationService(
        new ImplementationRequestRepository(data, clock),
        db,
        boot,
        clock,
        admin,
        new ImplementationHost() {
          public Registration current(ReadingRun selected) {
            return host;
          }

          public boolean permits(ReadingRun selected, String purpose) {
            return !purpose.equals(denied);
          }
        },
        null);
  }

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
                    .AcceptanceCriterion("C1", "contains after")),
            List.of(),
            "REPLACE_EXISTING_TEXT"));
  }

  com.fasterxml.jackson.databind.JsonNode cli(int exit, String op, String... args)
      throws Exception {
    var output = new java.io.StringWriter();
    var command = new picocli.CommandLine(new ImplementationCommand(service(), () -> owner));
    command.setOut(new java.io.PrintWriter(output, true));
    var words =
        new java.util.ArrayList<>(
            List.of(
                op,
                op.equals("request") ? "delivery" : request,
                "--rev",
                String.valueOf(revision)));
    words.addAll(List.of(args));
    assertThat(command.execute(words.toArray(String[]::new))).as(op + " " + output).isEqualTo(exit);
    return JSON.readTree(output.toString()).path("data");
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
    tested();
    cli(6, "accept", artifact, sha("absent"));
    var evaluation = cli(0, "evaluate", artifact).get("evaluation").asText();
    assertThat(cli(0, "evaluate", artifact).get("evaluation").asText()).isEqualTo(evaluation);
    cli(0, "accept", artifact, evaluation);
    git.refs(base, base);
    String commit = cli(0, "commit", artifact, ManagedGit.SOURCE, base).get("commit").asText();
    git.refs(commit, base);
    String merge =
        cli(0, "merge", commit, ManagedGit.SOURCE, ManagedGit.TARGET, base).get("merge").asText();
    git.refs(commit, merge);
    assertThat(git.bare("rev-list", "--parents", "-n", "1", merge))
        .isEqualTo(merge + " " + base + " " + commit);
    assertThat(calls.get()).isEqualTo(2);
    assertThat(cli(0, "status").get("state").asText()).isEqualTo("MERGED");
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
        .isEqualTo(2);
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
      assertThat(work.test(patch).status()).isEqualTo("VERIFIED_CHECKS");
      git.refs(base, base);
      Files.writeString(Path.of(area.path()).resolve("extra"), "untracked");
      assertThatThrownBy(() -> work.verify(patch)).isInstanceOf(Failure.class);
      return null;
    });
  }
}
