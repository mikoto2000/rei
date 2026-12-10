package dev.mikoto2000.rei.subagent.delegation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Atomic YAML reload and independent persistent denial for Local profiles. */
public final class DelegationConfiguration {
  private final DelegationConfigLoader loader;
  private volatile DelegationDefinitions effective =
      new DelegationDefinitions("empty", Map.of(), Map.of(), Map.of(), Map.of());

  public record Problem(
      String code, String file, int line, int column, String field, String safeHint) {}

  public record Report(
      boolean valid, String candidateRevision, String effectiveRevision, Problem problem) {}

  DelegationConfiguration(DelegationConfigLoader loader) {
    this.loader = loader;
  }

  DelegationDefinitions snapshot() {
    return effective;
  }

  Report validate() {
    try {
      return new Report(true, loader.load().revision(), effective.revision(), null);
    } catch (DelegationConfigLoader.Diagnostic error) {
      return invalid(error);
    }
  }

  synchronized Report reload() {
    try {
      var candidate = loader.load();
      effective = candidate;
      return new Report(true, candidate.revision(), candidate.revision(), null);
    } catch (DelegationConfigLoader.Diagnostic error) {
      return invalid(error);
    }
  }

  private Report invalid(DelegationConfigLoader.Diagnostic error) {
    return new Report(
        false,
        null,
        effective.revision(),
        new Problem(
            error.code(),
            error.file(),
            error.line(),
            error.column(),
            error.field(),
            "Check the v1 definition. The previous effective revision is retained."));
  }

  void requireAllowed(String agentId, String profileId) {
    var snapshot = effective;
    var agent = snapshot.agents().get(agentId);
    var profile = snapshot.profiles().get(profileId);
    if (agent == null
        || profile == null
        || !agent.enabled()
        || !profile.enabled()
        || !agent.allowedProfiles().contains(profileId)
        || !snapshot.roles().get(agent.role()).enabled()
        || !snapshot.policies().get(agent.policy()).enabled())
      throw new IllegalStateException("EXECUTION_DISABLED");
    requireProfileAllowed(profileId);
  }

  void requireProfileAllowed(String profileId) {
    if (denials().contains(profileId)) throw new IllegalStateException("PROFILE_REVOKED");
  }

  synchronized void setDenied(String profileId, boolean denied) {
    DelegationConfigLoader.id(profileId, "profile");
    if (!effective.profiles().containsKey(profileId))
      throw new IllegalArgumentException("PROFILE_UNKNOWN");
    var root = loader.directory();
    java.nio.file.Path temporary = null;
    try {
      DelegationConfigFiles.directory(root);
      try (var channel =
              FileChannel.open(
                  root.resolve(".local-deny.lock"),
                  StandardOpenOption.CREATE,
                  StandardOpenOption.WRITE,
                  LinkOption.NOFOLLOW_LINKS);
          var lock = channel.lock()) {
        if (!lock.isValid()) throw new IOException("Invalid denial lock");
        var updated = new HashSet<>(denials());
        if (denied) updated.add(profileId);
        else updated.remove(profileId);
        temporary = Files.createTempFile(root, ".local-deny-", ".tmp");
        var encoded = String.join("\n", updated.stream().sorted().toList()) + "\n";
        try (var output =
            FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
          var buffer = StandardCharsets.UTF_8.encode(encoded);
          while (buffer.hasRemaining()) output.write(buffer);
          output.force(true);
        }
        DelegationConfigFiles.directory(root);
        Files.move(
            temporary,
            root.resolve(".local-deny"),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException error) {
      throw new IllegalStateException("DENY_STORE_UNAVAILABLE");
    } finally {
      if (temporary != null) {
        try {
          Files.deleteIfExists(temporary);
        } catch (IOException ignored) {
          /* Only an unreferenced temporary file remains. */
        }
      }
    }
  }

  private Set<String> denials() {
    var file = loader.directory().resolve(".local-deny");
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return Set.of();
    try {
      var ids = new HashSet<String>();
      var text =
          StandardCharsets.UTF_8
              .newDecoder()
              .decode(ByteBuffer.wrap(DelegationConfigFiles.read(file)))
              .toString();
      for (String line : text.split("\\R"))
        if (!line.isEmpty() && !ids.add(DelegationConfigLoader.id(line, "deny")))
          throw new IllegalArgumentException("DUPLICATE_DENY");
      return Set.copyOf(ids);
    } catch (IOException | RuntimeException error) {
      throw new IllegalStateException("DENY_STORE_UNAVAILABLE");
    }
  }
}
