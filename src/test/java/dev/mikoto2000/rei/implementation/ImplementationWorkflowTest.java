package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.*;
import static org.assertj.core.api.Assertions.*;

import dev.mikoto2000.rei.checkpoint.*;
import dev.mikoto2000.rei.implementation.ImplementationHost.*;
import dev.mikoto2000.rei.storage.*;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.subagent.delegation.*;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.*;
import java.time.Clock;
import java.util.List;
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

  String reply(String model, String input) {
    calls.incrementAndGet();
    throw new IllegalStateException();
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
