package dev.mikoto2000.rei.storage;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.UUID;

/** Owned disclosure bytes in the managed database, separate from downloadable artifacts. */
public final class ProtectedDelegationSnapshots {
  public static final int MAX_PAYLOAD_BYTES = 262144;
  private static final int MAX_PROJECT_BYTES = 8 * 1024 * 1024;
  private static final int MAX_STORE_BYTES = 64 * 1024 * 1024;
  private static final int MAX_PROJECT_ROWS = 256;
  private static final int MAX_STORE_ROWS = 4096;

  public record Ref(String id, String sha256) {
    public String encoded() {
      return id + ":" + sha256;
    }

    public static Ref parse(String encoded) {
      var parts = encoded.split(":", -1);
      if (parts.length != 2) throw new IllegalArgumentException("Invalid protected reference");
      return new Ref(parts[0], parts[1]);
    }

    public Ref {
      if (id == null
          || !id.matches("[a-f0-9-]{36}")
          || sha256 == null
          || !sha256.matches("[a-f0-9]{64}"))
        throw new IllegalArgumentException("Invalid snapshot reference");
    }
  }

  private static final String BOOT = UUID.randomUUID().toString();
  private final StorageDatabase database;

  public ProtectedDelegationSnapshots(StorageDatabase database) {
    this.database = database;
  }

  public Ref save(SqliteDelegationLedger.Scope scope, byte[] contents) {
    if (contents.length == 0 || contents.length > MAX_PAYLOAD_BYTES)
      throw new IllegalArgumentException("Delegation snapshot exceeds its byte limit");
    var bytes = contents.clone();
    String hash = digest(bytes);
    return database.transaction(db -> {
      try (var sql =
          db.prepareStatement(
              """
              INSERT INTO delegation_snapshots(id,project,session,principal,digest,size,body)
              SELECT ?,?,?,?,?,?,?
              WHERE (SELECT coalesce(sum(size),0) FROM delegation_snapshots)+? <= ?
              AND (SELECT coalesce(sum(size),0) FROM delegation_snapshots WHERE project=?)+? <= ?
              AND (SELECT count(*) FROM delegation_snapshots) < ?
              AND (SELECT count(*) FROM delegation_snapshots WHERE project=?) < ?
              ON CONFLICT(project,session,principal,digest) DO NOTHING
              """)) {
        sql.setString(1, UUID.randomUUID().toString());
        sql.setString(2, scope.project());
        sql.setString(3, scope.session());
        sql.setString(4, scope.principal());
        sql.setString(5, hash);
        sql.setInt(6, bytes.length);
        sql.setBytes(7, bytes);
        sql.setInt(8, bytes.length);
        sql.setInt(9, MAX_STORE_BYTES);
        sql.setString(10, scope.project());
        sql.setInt(11, bytes.length);
        sql.setInt(12, MAX_PROJECT_BYTES);
        sql.setInt(13, MAX_STORE_ROWS);
        sql.setString(14, scope.project());
        sql.setInt(15, MAX_PROJECT_ROWS);
        sql.executeUpdate();
      }
      try (var sql =
          db.prepareStatement(
              """
              SELECT id FROM delegation_snapshots WHERE project=? AND session=? AND principal=? AND digest=?
              """)) {
        sql.setString(1, scope.project());
        sql.setString(2, scope.session());
        sql.setString(3, scope.principal());
        sql.setString(4, hash);
        try (var rows = sql.executeQuery()) {
          if (!rows.next())
            throw new IllegalStateException("Protected snapshot capacity exhausted");
          var ref = new Ref(rows.getString(1), hash);
          load(db, scope, ref);
          try (var writer =
              db.prepareStatement(
                  """
                  INSERT INTO delegation_snapshot_writers(snapshot,boot) VALUES(?,?)
                  ON CONFLICT(snapshot) DO UPDATE SET boot=excluded.boot
                  """)) {
            writer.setString(1, ref.id());
            writer.setString(2, BOOT);
            writer.executeUpdate();
          }
          return ref;
        }
      }
    });
  }

  /** Reclaims only older, unreferenced content in a fully settled owner scope. */
  public int pruneUnreferenced(SqliteDelegationLedger.Scope scope) {
    return database.transaction(db -> {
      try (var sql =
          db.prepareStatement(
              """
              DELETE FROM delegation_snapshots WHERE id IN (
                SELECT s.id FROM delegation_snapshots s JOIN delegation_snapshot_writers w ON w.snapshot=s.id
                WHERE s.project=? AND s.session=? AND s.principal=? AND w.boot<>?
                AND NOT EXISTS(SELECT 1 FROM delegation_attempts a WHERE a.project=s.project AND a.session=s.session
                    AND a.principal=s.principal AND a.state NOT IN ('STOPPED','COMPLETE'))
                AND NOT EXISTS(SELECT 1 FROM delegation_attempts a WHERE a.snapshot_ref=s.id OR a.plan_ref=s.id)
                AND NOT EXISTS(SELECT 1 FROM delegation_protected_attempts p WHERE p.snapshot_id=s.id)
                AND NOT EXISTS(SELECT 1 FROM delegation_review_steps r WHERE r.source=s.id)
                AND NOT EXISTS(SELECT 1 FROM delegation_parent_admissions p WHERE p.response=s.id)
                AND NOT EXISTS(SELECT 1 FROM delegation_host_calls h WHERE h.frame=s.id||':'||s.digest)
                AND NOT EXISTS(SELECT 1 FROM delegation_operations o
                    WHERE o.result_ref=s.id||':'||s.digest OR o.validated_ref=s.id||':'||s.digest)
                LIMIT 128)
              """)) {
        sql.setString(1, scope.project());
        sql.setString(2, scope.session());
        sql.setString(3, scope.principal());
        sql.setString(4, BOOT);
        return sql.executeUpdate();
      }
    });
  }

  public byte[] read(SqliteDelegationLedger.Scope scope, Ref ref) {
    return database.read(db -> load(db, scope, ref));
  }

  static byte[] load(Connection db, SqliteDelegationLedger.Scope scope, Ref ref)
      throws SQLException {
    try (var sql =
        db.prepareStatement(
            """
            SELECT size,body FROM delegation_snapshots
            WHERE project=? AND session=? AND principal=? AND id=? AND digest=?
            """)) {
      sql.setString(1, scope.project());
      sql.setString(2, scope.session());
      sql.setString(3, scope.principal());
      sql.setString(4, ref.id());
      sql.setString(5, ref.sha256());
      try (var rows = sql.executeQuery()) {
        if (!rows.next())
          throw new IllegalStateException("Protected delegation snapshot unavailable");
        int size = rows.getInt(1);
        if (size < 1 || size > MAX_PAYLOAD_BYTES)
          throw new IllegalStateException("Invalid stored delegation snapshot size");
        byte[] bytes = rows.getBytes(2);
        if (bytes == null || size != bytes.length || !ref.sha256().equals(digest(bytes)))
          throw new IllegalStateException("Protected delegation snapshot hash differs");
        return bytes;
      }
    }
  }

  private static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 unavailable", impossible);
    }
  }
}
