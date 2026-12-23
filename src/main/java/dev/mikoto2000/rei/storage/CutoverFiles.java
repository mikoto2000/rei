package dev.mikoto2000.rei.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

/** Single installation inventory. Never follow an installation into another ownership domain. */
final class CutoverFiles {
  static final String S = "storage.db", C = "memory-consolidation.db", M = "memory.db";
  static final String CONTROL = ".storage/phase9-cutover",
      FENCE = ".phase9-fence",
      LOCK = ".storage/instance.lock";
  private static final Set<String> EXCLUDED =
      Set.of(
          ".git",
          "isolated-implementations",
          ".parent-owner",
          ".parent-owner.identity",
          "plan-route-witnesses",
          "delegation-witnesses");

  private CutoverFiles() {}

  static final class Hold extends IOException {
    private static final long serialVersionUID = 1L;

    Hold(String reason) {
      super(reason);
    }
  }

  static void require(boolean ok, String reason) throws IOException {
    if (!ok) throw new Hold(reason);
  }

  static MessageDigest hash() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String hex(MessageDigest hash) {
    return HexFormat.of().formatHex(hash.digest());
  }

  static String digest(String text) {
    var h = hash();
    h.update(text.getBytes(StandardCharsets.UTF_8));
    return hex(h);
  }

  static String fileHash(Path file, long bytes) throws IOException {
    var h = hash();
    if (bytes > 0)
      try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) != -1; ) h.update(buf, 0, n);
      }
    return hex(h);
  }

  static String installation(Path root) throws IOException {
    var id = new StringBuilder("rei/phase9/v1\n").append(root);
    for (var name : List.of("", ".storage", S, C, M)) {
      var p = root.resolve(name);
      StorageBackup.requireSafePath(p);
      if (!name.isEmpty() && !name.equals(".storage")) ParentOwnerLock.requirePrivateFile(p);
      id.append('\n').append(ParentOwnerLock.identity(p));
    }
    return digest(id.toString());
  }

  record Entry(long size, String sha) {}

  record Snapshot(SortedMap<String, Entry> entries, long bytes) {
    String seal() {
      var h = hash();
      entries.forEach((name, entry) ->
          h.update(
              (name.length() + ":" + name + ":" + entry.size() + ":" + entry.sha() + "\n")
                  .getBytes(StandardCharsets.UTF_8)));
      return hex(h);
    }

    void backup(Path root, Path target) throws IOException {
      Files.createDirectory(target);
      for (var item : entries.entrySet()) {
        var key = item.getKey();
        var dest = target.resolve(key);
        if (item.getValue().size() < 0) Files.createDirectory(dest);
        else if (key.equals(LOCK)) Files.createFile(dest);
        else {
          Files.copy(root.resolve(key), dest, LinkOption.NOFOLLOW_LINKS);
          try (var file =
              java.nio.channels.FileChannel.open(
                  dest, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            file.force(true);
          }
        }
      }
      require(equals(scan(target, false)), "backup mismatch");
    }

    void verifyAfter(Snapshot after) throws IOException {
      var expected = new TreeMap<>(entries);
      expected.put(C, after.entries.get(C));
      require(expected.equals(after.entries), "preservation");
    }
  }

  static Snapshot scan(Path root, boolean started) throws IOException {
    StorageBackup.requireSafePath(root);
    require(root.equals(root.toRealPath()), "root");
    var entries = new TreeMap<String, Entry>();
    Files.walkFileTree(
        root,
        new SimpleFileVisitor<>() {
          private String key(Path p) {
            return root.relativize(p).toString().replace(java.io.File.separatorChar, '/');
          }

          private void check(Path p, BasicFileAttributes a) throws IOException {
            var entry = p.getFileName();
            if (entry == null) throw new Hold("root");
            var name = entry.toString().toLowerCase(Locale.ROOT);
            require(
                !EXCLUDED.contains(name),
                "linked installation, Git, parent witness or legacy isolation");
            require(!a.isSymbolicLink() && !a.isOther() && entries.size() < 100000, "unsafe entry");

            require(
                !name.endsWith("-wal") && !name.endsWith("-shm") && !name.endsWith("-journal"),
                "sidecar");
          }

          @Override
          public FileVisitResult preVisitDirectory(Path p, BasicFileAttributes a)
              throws IOException {
            check(p, a);
            if (!p.equals(root)) {
              if (started && key(p).equals(CONTROL)) return FileVisitResult.SKIP_SUBTREE;
              entries.put(key(p), new Entry(-1, ""));
            }
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path p, BasicFileAttributes a) throws IOException {
            check(p, a);
            require(a.isRegularFile(), "special");
            if (started && key(p).equals(FENCE)) return FileVisitResult.CONTINUE;
            ParentOwnerLock.requirePrivateFile(p);
            entries.put(key(p), new Entry(a.size(), fileHash(p, a.size())));
            return FileVisitResult.CONTINUE;
          }
        });
    require(entries.containsKey(LOCK) && entries.get(LOCK).size() == 0, "missing lease");
    long total = 0;
    for (var entry : entries.values()) total = Math.addExact(total, Math.max(0, entry.size()));
    return new Snapshot(Collections.unmodifiableSortedMap(entries), total);
  }
}
