package dev.mikoto2000.rei.subagent.inventory;

import dev.mikoto2000.rei.toolcontract.RegisteredCredentialFile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import org.sqlite.SQLiteConnection;

/**
 * Only detached, private exports. SQLite never receives a filesystem path or a DB-supplied name.
 */
final class OfflineCopy {
  private static final LinkOption NO_LINK = LinkOption.NOFOLLOW_LINKS;
  private static final int MAX_DB = 64 * 1024 * 1024;
  private final Path root;
  private final UserPrincipal owner;
  private final int version;
  private final Map<String, String> media = new TreeMap<>();

  OfflineCopy(Path root, int version) throws IOException {
    this.root = root;
    this.version = version;
    Path parent = root.getRoot();
    for (Path child : root) {
      parent = parent.resolve(child);
      var info = attributes(parent);
      if (!info.isDirectory() || info.isSymbolicLink() || info.isOther()) throw denied();
    }
    if (!root.equals(root.toRealPath())) throw denied();
    owner = Files.getOwner(root, NO_LINK);
    authorize();
  }

  private static AccessDeniedException denied() {
    return new AccessDeniedException("offline-copy");
  }

  private static BasicFileAttributes attributes(Path file) throws IOException {
    return Files.readAttributes(file, BasicFileAttributes.class, NO_LINK);
  }

  private void requirePrivate(Path file) throws IOException {
    var acl =
        Files.getFileAttributeView(
            file, java.nio.file.attribute.AclFileAttributeView.class, NO_LINK);
    if (acl != null && acl.getAcl().isEmpty()) throw denied();
    if (!Files.isReadable(file)
        || !owner.equals(Files.getOwner(file, NO_LINK))
        || !RegisteredCredentialFile.privateAccess(file)) throw denied();
  }

  private void authorize() throws IOException {
    requirePrivate(root);
    Path marker = root.resolve("inventory.scope");
    if (Files.notExists(marker, NO_LINK)
        || !Arrays.equals(
            read(marker, 64),
            ("rei-offline-v1:S" + version + "\n").getBytes(StandardCharsets.US_ASCII)))
      throw denied();
  }

  private byte[] read(Path file, int limit) throws IOException {
    var before = attributes(file);
    if (!before.isRegularFile()
        || before.isSymbolicLink()
        || before.isOther()
        || !file.equals(file.toRealPath())) throw denied();
    requirePrivate(file);
    if (before.size() > limit) throw new IOException();
    byte[] bytes;
    try (var in = Files.newInputStream(file, NO_LINK)) {
      bytes = in.readNBytes(limit + 1);
    }
    var after = attributes(file);
    if (bytes.length != before.size()
        || bytes.length != after.size()
        || !before.lastModifiedTime().equals(after.lastModifiedTime())
        || !java.util.Objects.equals(before.fileKey(), after.fileKey())) throw new IOException();
    return bytes;
  }

  private void database(SQLiteConnection db, String name, String filename)
      throws IOException, SQLException {
    for (String suffix : java.util.List.of("-wal", "-shm", "-journal")) {
      if (!Files.notExists(root.resolve(filename + suffix), NO_LINK)) throw new IOException();
    }
    Path file = root.resolve(filename);
    if (Files.notExists(file, NO_LINK)) {
      if (name.equals("S") || media.containsKey(name)) throw new IOException();
      return;
    }
    byte[] image = read(file, MAX_DB);
    try {
      if (image.length < 100
          || image[18] != 1
          || image[19] != 1
          || !"SQLite format 3\0".equals(new String(image, 0, 16, StandardCharsets.US_ASCII)))
        throw new IOException();
      String stamp = hash(image);
      if (db != null) {
        db.deserialize(name, image);
        media.put(name, stamp);
      } else if (!stamp.equals(media.get(name))) throw new IOException();
    } finally {
      Arrays.fill(image, (byte) 0);
    }
  }

  static String hash(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (java.security.NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException(unavailable);
    }
  }

  private void images(SQLiteConnection db) throws IOException, SQLException {
    database(db, "S", "storage.db");
    database(db, "C", "memory-consolidation.db");
    database(db, "M", "memory.db");
  }

  // Look only inside a deliberately staged copy of PlanRouteWitness, never in credentials.
  private java.util.Set<String> witnesses(boolean verify) throws IOException {
    Path directory = root.resolve("delegation-witnesses");
    if (Files.notExists(directory, NO_LINK)) {
      if (media.containsKey("W")) throw new IOException();
      return null;
    }
    requireDirectory(directory);
    var entries = new TreeMap<String, String>();
    var issues = new java.util.HashSet<String>();
    int count = 0;
    try (var scopes = Files.newDirectoryStream(directory)) {
      for (Path scope : scopes) {
        if (++count > 4096) throw new IOException();
        String name = java.util.Objects.requireNonNull(scope.getFileName()).toString();
        if (name.equals("verified-copilot-payer")) {
          entries.put(name, hash(read(scope, 4096)));
          continue;
        }
        if (!name.matches("(plan|copilot)-[a-f0-9]{64}|anthropic-api-shared")) continue;
        requireDirectory(scope);
        entries.put(name, "directory");
        try (var files = Files.newDirectoryStream(scope)) {
          for (Path file : files) {
            if (++count > 4096) throw new IOException();
            String leaf = java.util.Objects.requireNonNull(file.getFileName()).toString();
            if (!leaf.matches("managed|legacy|retired|grant-[0-9]+|op-[a-f0-9-]{36}")) continue;
            byte[] value = read(file, 4096);
            entries.put(name + "/" + leaf, hash(value));
            if (leaf.startsWith("op-")
                && Arrays.equals(value, "issued".getBytes(StandardCharsets.US_ASCII)))
              issues.add(name + "/" + leaf.substring(3));
          }
        }
      }
    }
    if (entries.isEmpty()) {
      if (media.containsKey("W")) throw new IOException();
      return null;
    }
    String stamp = hash(entries.toString().getBytes(StandardCharsets.US_ASCII));
    if (!verify) media.put("W", stamp);
    else if (!stamp.equals(media.get("W"))) throw new IOException();
    return issues;
  }

  private void requireDirectory(Path directory) throws IOException {
    var a = attributes(directory);
    if (!a.isDirectory()
        || a.isOther()
        || a.isSymbolicLink()
        || !directory.equals(directory.toRealPath())) throw denied();
    requirePrivate(directory);
  }

  Inventory inspect() throws SQLException, IOException {
    try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        var sql = connection.createStatement()) {
      var db = connection.unwrap(SQLiteConnection.class);
      sql.execute("PRAGMA trusted_schema=OFF");
      sql.execute("PRAGMA temp_store=MEMORY");
      sql.execute("ATTACH ':memory:' AS S");
      sql.execute("ATTACH ':memory:' AS C");
      sql.execute("ATTACH ':memory:' AS M");
      images(db);
      sql.execute("PRAGMA query_only=ON");
      org.sqlite.ProgressHandler.setHandler(
          db,
          10000,
          new org.sqlite.ProgressHandler() {
            private int remaining = 4000;

            @Override
            protected int progress() {
              return --remaining <= 0 ? 1 : 0;
            }
          });
      // Do not execute schema-provided views. The three normal C views are never queried.
      try (var rows = sql.executeQuery("PRAGMA table_list")) {
        while (rows.next()) {
          String type = rows.getString("type");
          String name = rows.getString("name");
          if ("view".equals(type)
              && !java.util.Set.of("review_requests", "review_revisions", "review_findings")
                  .contains(name)) throw new IOException();
          if (("virtual".equals(type) || "shadow".equals(type))
              && !name.matches("(episode|long_term_memory|memory|document_chunks)_fts(_[a-z]+)?"))
            throw new IOException();
        }
      }
      try (var row = sql.executeQuery("PRAGMA S.user_version")) {
        if (!row.next() || row.getInt(1) != version) throw new IOException();
      }
      var report = Inventory.assess(db, version, media, witnesses(false));
      witnesses(true);
      images(null);
      authorize();
      return report;
    }
  }
}
