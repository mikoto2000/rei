package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.Failure;
import static dev.mikoto2000.rei.implementation.Evidence.capable;
import static dev.mikoto2000.rei.implementation.Evidence.hash;
import static dev.mikoto2000.rei.implementation.Evidence.same;
import static dev.mikoto2000.rei.implementation.Evidence.sha;

import dev.mikoto2000.rei.externalagent.ExternalAgentProcessRunner;
import dev.mikoto2000.rei.externalagent.ExternalAgentResult.Status;
import dev.mikoto2000.rei.externalagent.ImplementationProposal;
import dev.mikoto2000.rei.implementation.ImplementationHost.Registration;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * A single private SHA-256 bare repo. No inherited credential, checkout, hook, network or user
 * configuration.
 */
final class ManagedGit extends ExternalAgentProcessRunner {
  static final String CONFIG =
      "[core]\n\trepositoryformatversion = 1\n\tbare = true\n[extensions]\n\tobjectformat = sha256\n";
  static final String SOURCE = "refs/rei/implementation";
  static final String TARGET = "refs/rei/integration";
  final Registration host;
  final Path root;
  final Path repo;
  final Path seed;
  private final Path executable;
  private final Runnable active;

  ManagedGit(Registration host, Runnable active) {
    this.host = host;
    this.active = active;
    repo = Path.of(host.repo());
    root = java.util.Objects.requireNonNull(repo.getParent());
    seed = root.resolve("seed");
    executable = Path.of(host.git());
  }

  static String identity(Path path, boolean directory) throws IOException {
    var a = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    capable(
        path.isAbsolute()
            && path.equals(path.toRealPath())
            && !a.isSymbolicLink()
            && !a.isOther()
            && (directory ? a.isDirectory() : a.isRegularFile()));
    if (com.sun.jna.Platform.isWindows()) return windowsIdentity(path, directory);
    capable(a.fileKey() != null);
    if (!directory && path.getFileSystem().supportedFileAttributeViews().contains("unix"))
      capable(
          Integer.valueOf(1)
              .equals(Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS)));
    return hash(path.toString(), a.fileKey().toString(), a.creationTime().toString());
  }

  private interface FileInfo extends com.sun.jna.win32.StdCallLibrary {
    FileInfo API = com.sun.jna.Native.load("kernel32", FileInfo.class);

    boolean GetFileInformationByHandle(com.sun.jna.platform.win32.WinNT.HANDLE handle, int[] info);
  }

  private static String windowsIdentity(Path path, boolean directory) {
    var kernel = com.sun.jna.platform.win32.Kernel32.INSTANCE;
    var handle = kernel.CreateFile(path.toString(), 0, 7, null, 3, 0x02200000, null);
    capable(!com.sun.jna.platform.win32.WinBase.INVALID_HANDLE_VALUE.equals(handle));
    try {
      // BY_HANDLE_FILE_INFORMATION. Do not follow reparse points or shared file links.
      int[] info = new int[13];
      capable(
          FileInfo.API.GetFileInformationByHandle(handle, info)
              && (info[0] & 0x400) == 0
              && (directory || info[10] == 1));
      return hash(path.toString(), info[7], info[11], info[12], info[1], info[2]);
    } finally {
      kernel.CloseHandle(handle);
    }
  }

  static String read(Path file) throws IOException {
    identity(file, false);
    same(Files.size(file) <= 16384);
    var text = Files.readString(file);
    same(!text.contains("\u0000") && !text.contains("\r"));
    return text;
  }

  @FunctionalInterface
  interface Work<T> {
    T execute() throws IOException;
  }

  <T> T locked(Work<T> action) {
    try {
      identity(root, true);
      same(
          identity(repo, true).equals(host.identity())
              && Path.of("synthetic.git").equals(repo.getFileName()));
      capable(
          executable.isAbsolute()
              && executable.equals(executable.toRealPath())
              && Files.isRegularFile(executable, LinkOption.NOFOLLOW_LINKS));
      capable(
          Files.isExecutable(executable)
              && Files.size(executable) < 134217728
              && ImplementationProposal.sha256(Files.readAllBytes(executable))
                  .equals(host.gitHash()));
      try (var c =
              FileChannel.open(
                  root.resolve("host.lock"),
                  StandardOpenOption.CREATE,
                  StandardOpenOption.WRITE,
                  LinkOption.NOFOLLOW_LINKS);
          var lock = c.tryLock()) {
        same(lock != null);
        same(read(repo.resolve("config")).equals(CONFIG));
        try (var paths = Files.walk(repo)) {
          var inventory = paths.limit(1025).toList();
          same(inventory.size() <= 1024);
          for (var p : inventory) {
            identity(p, Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS));
          }
        }
        for (String name :
            List.of(
                "objects/info/alternates",
                "info/attributes",
                "info/grafts",
                "config.worktree",
                "refs/replace",
                "no-global",
                "hooks",
                "modules",
                "shallow")) same(Files.notExists(repo.resolve(name), LinkOption.NOFOLLOW_LINKS));
        return action.execute();
      }
    } catch (IOException failure) {
      throw new Failure(6);
    }
  }

  @Override
  protected void configureEnvironment(Map<String, String> env) {
    String system = env.get("SystemRoot");
    env.clear();
    if (system != null) env.put("SystemRoot", system);
    env.put("GIT_CONFIG_NOSYSTEM", "1");
    env.put("GIT_ATTR_NOSYSTEM", "1");
    env.put("GIT_CONFIG_GLOBAL", repo.resolve("no-global").toString());
    env.put("GIT_TERMINAL_PROMPT", "0");
    env.put("GIT_NO_REPLACE_OBJECTS", "1");
    env.put("LC_ALL", "C");
  }

  @Override
  public Output run(
      List<String> command,
      Path dir,
      String input,
      Duration total,
      Duration idle,
      int maxBytes,
      BooleanSupplier cancelled) {
    same(command.getFirst().equals("git") && dir.startsWith(root));
    var safe =
        new ArrayList<>(
            List.of(
                executable.toString(),
                "-c",
                "core.hooksPath=" + repo.resolve("hooks"),
                "-c",
                "core.autocrlf=false",
                "-c",
                "core.fsmonitor=false",
                "-c",
                "gc.auto=0",
                "-c",
                "maintenance.auto=false"));
    safe.addAll(command.subList(1, command.size()));
    active.run();
    return super.run(safe, dir, input, total, idle, maxBytes, cancelled);
  }

  String git(Path dir, String stdin, String... args) {
    var command = new ArrayList<>(List.of("git"));
    command.addAll(List.of(args));
    var result =
        run(command, dir, stdin, Duration.ofSeconds(8), Duration.ofSeconds(8), 65536, () -> false);
    same(result.status() == Status.SUCCESS && !result.truncated());
    return result.stdout();
  }

  String bare(String... args) {
    return git(repo, "", args).stripTrailing();
  }

  void refs(String source, String target) {
    same(
        bare("for-each-ref", "--format=%(refname) %(objectname) %(symref)")
            .stripTrailing()
            .equals(SOURCE + " " + source + " \n" + TARGET + " " + target));
    same(bare("symbolic-ref", "HEAD").equals("refs/heads/unused"));
  }

  record Base(String oid, String seedIdentity, String baseline, String text) {}

  Base inspect() throws IOException {
    String base = bare("rev-parse", "--verify", TARGET + "^{commit}");
    same(base.matches("[a-f0-9]{64}"));
    refs(base, base);
    same(
        bare("worktree", "list", "--porcelain")
                .lines()
                .filter(l -> l.startsWith("worktree "))
                .count()
            == 1);
    identity(seed, true);
    var file = seed.resolve("note.txt");
    var text = read(file);
    same(
        !text.isBlank()
            && text.length() <= 1024
            && git(repo, "", "cat-file", "blob", base + ":note.txt").equals(text));
    String blob = git(repo, text, "hash-object", "--stdin").strip();
    same(bare("ls-tree", base).equals("100644 blob " + blob + "\tnote.txt"));
    return new Base(base, identity(file, false), sha(text), text);
  }

  record Intent(
      String kind,
      String operation,
      String artifact,
      String source,
      String target,
      String tree,
      String contents,
      String oid) {}

  Intent prepare(
      boolean merge, String artifact, String source, String base, String tree, String decision) {
    refs(source, base);
    String parents = "parent " + base + "\n" + (merge ? "parent " + source + "\n" : "");
    String kind = merge ? "MERGE" : "COMMIT";
    String who = "Rei Fixture <fixture@invalid> 1700000000 +0000\n";
    String body =
        "tree "
            + tree
            + "\n"
            + parents
            + "author "
            + who
            + "committer "
            + who
            + "\n"
            + kind
            + " "
            + artifact
            + " "
            + decision
            + "\n";
    return new Intent(
        kind,
        hash(decision, kind),
        artifact,
        source,
        base,
        tree,
        body,
        git(repo, body, "hash-object", "-t", "commit", "--stdin").strip());
  }

  void write(Intent intent, String text) {
    refs(intent.source(), intent.target());
    String blob = git(repo, text, "hash-object", "-w", "--stdin").strip();
    same(git(repo, "100644 blob " + blob + "\tnote.txt\n", "mktree").strip().equals(intent.tree()));
    same(
        git(repo, intent.contents(), "hash-object", "-w", "-t", "commit", "--stdin")
            .strip()
            .equals(intent.oid()));
    verifyObject(intent);
  }

  void verifyObject(Intent intent) {
    same(
        git(repo, intent.contents(), "hash-object", "-t", "commit", "--stdin")
            .strip()
            .equals(intent.oid()));
    same(git(repo, "", "cat-file", "commit", intent.oid()).equals(intent.contents()));
    same(bare("rev-parse", intent.oid() + "^{tree}").equals(intent.tree()));
    same(
        bare("rev-list", "--parents", "-n", "1", intent.oid())
            .equals(
                intent.oid()
                    + " "
                    + intent.target()
                    + (intent.kind().equals("MERGE") ? " " + intent.source() : "")));
  }

  void publish(Intent intent) {
    refs(intent.source(), intent.target());
    verifyObject(intent);
    boolean merge = intent.kind().equals("MERGE");
    String commands =
        "start\noption no-deref\nverify "
            + (merge ? SOURCE + " " + intent.source() : TARGET + " " + intent.target())
            + "\noption no-deref\nupdate "
            + (merge ? TARGET : SOURCE)
            + " "
            + intent.oid()
            + " "
            + intent.target()
            + "\nprepare\ncommit\n";
    git(repo, commands, "update-ref", "--stdin");
    published(intent);
  }

  void published(Intent i) {
    verifyObject(i);
    if (i.kind().equals("MERGE")) refs(i.source(), i.oid());
    else refs(i.oid(), i.target());
  }
}
