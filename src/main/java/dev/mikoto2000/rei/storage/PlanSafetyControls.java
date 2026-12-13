package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Operator denials live beside the independent dispatch witnesses. Each scope has its own
 * generation.
 */
public final class PlanSafetyControls {
  private static final int MAX_BYTES = 262144;
  private final StorageDatabase db;

  public PlanSafetyControls(StorageDatabase db) {
    this.db = db;
  }

  private static String key(String kind, String id) {
    if ("external".equals(kind) && id == null) return "external";
    if (kind == null
        || !List.of("account", "project", "profile").contains(kind)
        || id == null
        || id.isBlank()
        || id.length() > 256
        || id.chars().anyMatch(Character::isISOControl))
      throw new DelegationProblem(Code.INVALID_ARGUMENTS);
    return kind + "/" + id;
  }

  /** Pinned into the protected plan. Removing a denial never restores a prior generation. */
  public String bind(String revision, String profile, String account, String project) {
    return db.withWriterLock(() -> {
      var state = read();
      var result = new StringBuilder(revision);
      for (String scope :
          List.of(
              "external",
              key("profile", profile),
              key("account", account),
              key("project", project))) {
        var generation = state.get(scope);
        if (generation != null) {
          if (generation.startsWith("-")) throw new DelegationProblem(Code.PROFILE_REVOKED);
          result.append('/').append(generation);
        }
      }
      if (result.length() == revision.length()) return revision;
      try {
        return java.util.HexFormat.of()
            .formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                    .digest(result.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      } catch (java.security.NoSuchAlgorithmException impossible) {
        throw new IllegalStateException(impossible);
      }
    });
  }

  public Map<String, Object> manage(
      String action,
      String kind,
      String id,
      String expected,
      java.util.function.Supplier<String> currentRevision) {
    return db.withWriterLock(() -> {
      var state = read();
      var yamlRevision = currentRevision.get();
      if ("show".equals(action)) {
        if (kind != null || id != null || expected != null)
          throw new DelegationProblem(Code.INVALID_ARGUMENTS);
      } else {
        var scope = key(kind, id);
        boolean deny = "disable".equals(action);
        if (!deny && !"enable".equals(action)) throw new DelegationProblem(Code.INVALID_ARGUMENTS);
        String revision = revision(state, yamlRevision);
        if ((!deny || expected != null) && !revision.equals(expected))
          throw new DelegationProblem(Code.CONFLICT);
        var old = state.get(scope);
        boolean disabled = old != null && old.startsWith("-");
        if (!deny && disabled) stopMatching(kind, id);
        if (deny != disabled) {
          String generation = UUID.randomUUID().toString();
          state.put(scope, (deny ? "-" : "+") + generation);
          state.put("revision", generation);
          write(state);
        }
        if (deny) stopMatching(kind, id);
      }
      return Map.of(
          "revision",
          revision(state, yamlRevision),
          "disabled",
          state.entrySet().stream()
              .filter(e -> e.getValue().startsWith("-"))
              .map(Map.Entry::getKey)
              .toList());
    });
  }

  private static String revision(Map<String, String> state, String yaml) {
    return yaml + "/" + state.getOrDefault("revision", "initial");
  }

  private Path file() {
    return db.planWitnessDirectory().resolve("managed-safety.json");
  }

  private Map<String, String> read() {
    var file = file();
    try {
      StorageBackup.requireSafePath(file);
      if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return new TreeMap<>();
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_BYTES)
        throw new IOException("Invalid safety controls");
      var state =
          StorageDatabase.JSON.readValue(
              Files.readAllBytes(file),
              new com.fasterxml.jackson.core.type.TypeReference<TreeMap<String, String>>() {});
      if (state == null || !state.containsKey("revision"))
        throw new IOException("Incomplete safety controls");
      for (var e : state.entrySet()) {
        String v = e.getValue();
        if (!"revision".equals(e.getKey())) {
          if (v == null || !(v.startsWith("-") || v.startsWith("+")))
            throw new IOException("Invalid safety generation");
          v = v.substring(1);
        }
        UUID.fromString(v);
      }
      return state;
    } catch (IOException | RuntimeException unreadable) {
      throw new DelegationProblem(Code.DENY_STORE_UNAVAILABLE);
    }
  }

  private void write(Map<String, String> state) {
    var file = file();
    try {
      byte[] bytes = StorageDatabase.JSON.writeValueAsBytes(state);
      if (bytes.length > MAX_BYTES) throw new IOException("Safety capacity exceeded");
      StorageBackup.requireSafePath(file);
      var directory = java.util.Objects.requireNonNull(file.getParent());
      Files.createDirectories(directory);
      Path temp = Files.createTempFile(directory, ".managed-safety-", ".tmp");
      try {
        Files.write(temp, bytes, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temp);
      }
    } catch (IOException error) {
      throw new DelegationProblem(Code.DENY_STORE_UNAVAILABLE);
    }
  }

  private void stopMatching(String kind, String id) {
    db.transaction(c -> {
      var verified = new java.util.HashMap<String, String>();
      try (var q = c.prepareStatement("SELECT scope FROM delegation_grant_books WHERE ceiling>0");
          var scopes = q.executeQuery()) {
        while (scopes.next()) {
          String scope = scopes.getString(1);
          if (GrantBook.intact(db, c, scope)) verified.put(scope, GrantProof.projection(c, scope));
        }
      }
      try (var stop =
          c.prepareStatement(
              """
              UPDATE delegation_attempts AS a SET epoch=epoch+1,worker=NULL,lease_until=NULL,
                state=CASE WHEN EXISTS(SELECT 1 FROM delegation_operations o WHERE o.attempt_id=a.id AND o.state='POSSIBLE') THEN 'UNKNOWN' ELSE 'STOPPED' END
              WHERE state IN ('PREPARED','READY','ACTIVE') AND EXISTS(
                SELECT 1 FROM delegation_shell_activations s JOIN delegation_protected_attempts p ON p.attempt_id=s.attempt
                JOIN delegation_snapshots f ON f.id=p.snapshot_id WHERE s.attempt=a.id AND (
                  ?='external' OR (?='project' AND a.project=?) OR (?='profile' AND s.profile=?)
                  OR (?='account' AND json_extract(CAST(f.body AS TEXT),'$.profile.account')=?)))
              """)) {
        stop.setString(1, kind);
        stop.setString(2, kind);
        stop.setString(3, id);
        stop.setString(4, kind);
        stop.setString(5, id);
        stop.setString(6, kind);
        stop.setString(7, id);
        stop.executeUpdate();
      }
      for (var entry : verified.entrySet()) {
        String scope = entry.getKey();
        if (!entry.getValue().equals(GrantProof.projection(c, scope)))
          GrantBook.safetyEvent(
              db, c, scope, null, "safety-stop", kind, java.time.Instant.now(), "{}");
      }
      return null;
    });
  }
}
