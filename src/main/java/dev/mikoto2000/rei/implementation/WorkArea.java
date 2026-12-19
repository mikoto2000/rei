package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.*;

import dev.mikoto2000.rei.core.GitPatchInspector;
import dev.mikoto2000.rei.core.SelfPatchReviewService;
import dev.mikoto2000.rei.externalagent.ImplementationProposal;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Physical identity and content are checked independently. Never execute repository code. */
final class WorkArea {
  private final ManagedGit git;
  private final ManagedGit.Base base;
  private final Path dir;
  private final Path file;
  private final Runnable active;
  private static final String NAME = "note.txt";

  WorkArea(ManagedGit git, ManagedGit.Base base, String id, Runnable active) {
    this.git = git;
    this.base = base;
    this.active = active;
    same(id.matches("[a-f0-9]{64}"));
    dir = git.root.resolve("work-" + id.substring(0, 24));
    file = dir.resolve(NAME);
  }

  record Area(String path, String ownership, String fileId, String mode) {}

  record Patch(Area area, String post, String text, String diff, String tree) {}

  record Tests(
      String environment,
      String recipe,
      String status,
      List<String> logs,
      String digest,
      String patch) {}

  private String mode() throws IOException {
    if (file.getFileSystem().supportedFileAttributeViews().contains("unix"))
      return Files.getAttribute(file, "unix:mode", LinkOption.NOFOLLOW_LINKS).toString();
    return Files.getAttribute(file, "dos:readonly", LinkOption.NOFOLLOW_LINKS).toString();
  }

  private Area inventory() throws IOException {
    String key = ManagedGit.identity(dir, true);
    try (var list = Files.list(dir)) {
      same(list.limit(3).count() == 2);
    }
    Path marker = dir.resolve(".git");
    Path meta = git.repo.resolve("worktrees").resolve(dir.getFileName());
    String physical = ManagedGit.identity(meta, true);
    String link = ManagedGit.read(marker).strip();
    same(link.startsWith("gitdir: ") && Path.of(link.substring(8)).equals(meta));
    same(
        Path.of(ManagedGit.read(meta.resolve("gitdir")).strip()).equals(marker)
            && ManagedGit.read(meta.resolve("commondir")).strip().equals("../..")
            && ManagedGit.read(meta.resolve("HEAD")).strip().equals(base.oid()));
    same(Files.notExists(meta.resolve("config.worktree"), LinkOption.NOFOLLOW_LINKS));
    try (var trees = Files.list(meta.getParent())) {
      same(trees.limit(2).count() == 1);
    }
    return new Area(
        dir.toString(),
        hash(
            key,
            physical,
            link,
            ManagedGit.identity(marker, false),
            ImplementationProposal.sha256(Files.readAllBytes(meta.resolve("index")))),
        ManagedGit.identity(file, false),
        mode());
  }

  Area allocate() throws IOException {
    same(base.equals(git.inspect()) && Files.notExists(dir, LinkOption.NOFOLLOW_LINKS));
    active.run();
    git.bare("worktree", "add", "--detach", dir.toString(), base.oid());
    var area = inventory();
    same(ManagedGit.read(file).equals(base.text()));
    return area;
  }

  Patch apply(Area before, ImplementationProposal proposal) throws IOException {
    same(before.equals(inventory()) && proposal.edits().size() == 1);
    var edit = proposal.edits().getFirst();
    same(
        edit.path().equals(NAME)
            && edit.expectedSha256().equals(base.baseline())
            && !edit.replacement().equals(base.text())
            && edit.replacement().length() <= 1024
            && !edit.replacement().isBlank()
            && !edit.replacement().contains("\r"));
    git.refs(base.oid(), base.oid());
    active.run();
    proposal.apply(dir, Map.of(NAME, base.baseline()));
    var area = inventory();
    same(
        before.ownership().equals(area.ownership())
            && before.mode().equals(area.mode())
            && edit.replacement().equals(ManagedGit.read(file)));
    String text = edit.replacement();
    String blob = git.git(git.repo, text, "hash-object", "--stdin").strip();
    byte[] prefix = "tree 48\000100644 note.txt\000".getBytes(StandardCharsets.US_ASCII);
    var bytes = java.util.Arrays.copyOf(prefix, prefix.length + 32);
    System.arraycopy(java.util.HexFormat.of().parseHex(blob), 0, bytes, prefix.length, 32);
    String tree = ImplementationProposal.sha256(bytes);
    String diff =
        git.git(
            dir,
            "",
            "diff",
            "--no-ext-diff",
            "--no-textconv",
            "--full-index",
            "--no-color",
            "HEAD",
            "--",
            NAME);
    same(!diff.isBlank());
    return new Patch(area, sha(text), text, diff, tree);
  }

  void verify(Patch p) throws IOException {
    same(
        p.area().equals(inventory())
            && ManagedGit.read(file).equals(p.text())
            && p.post().equals(sha(p.text())));
  }

  Tests test(Patch patch) throws IOException {
    verify(patch);
    var inspector = new GitPatchInspector(git);
    var logs = new java.util.ArrayList<String>();
    var verifier =
        new SelfPatchReviewService(
            inspector::capture,
            inspector::review,
            (path, command, timeout) -> {
              active.run();
              verify(patch);
              same(command.equals("literal-v1") && logs.size() < 2);
              var copy = Files.createTempDirectory(git.root, "verify-");
              String area = ManagedGit.identity(copy, true);
              Path data =
                  Files.writeString(
                      copy.resolve(NAME), patch.text(), StandardOpenOption.CREATE_NEW);
              // Literal check only. No interpreter, command construction, plugins or build
              // discovery.
              String actual = ManagedGit.read(data);
              same(sha(actual).equals(patch.post()));
              int code = actual.contains(git.host.requiredText()) ? 0 : 1;
              logs.add(json(List.of(area, patch.post(), command, code)));
              return new SelfPatchReviewService.TestObservation(
                  "completed", code, false, false, null);
            });
    var result =
        verifier.verify(
            dir,
            new SelfPatchReviewService.Request(git.host.recipe(), 5),
            System.nanoTime() + Duration.ofSeconds(45).toNanos());
    verify(patch);
    active.run();
    same(result.changedFiles().equals(List.of(NAME)));
    if ("VERIFIED_CHECKS".equals(result.status())) same(logs.size() == 2);
    return new Tests(
        git.host.environment(),
        git.host.recipe(),
        result.status(),
        List.copyOf(logs),
        hash(logs, result.status(), result.currentVersion()),
        hash(patch));
  }
}
