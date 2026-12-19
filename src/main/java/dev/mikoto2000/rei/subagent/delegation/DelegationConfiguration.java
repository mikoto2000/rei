package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Atomic YAML reload and independent persistent denial for Local profiles. */
public final class DelegationConfiguration {
  private final DelegationConfigLoader loader;
  private final MigratedAgentIds migrated;
  private volatile DelegationDefinitions effective =
      new DelegationDefinitions("empty", Map.of(), Map.of(), Map.of(), Map.of());

  public record Problem(
      String code, String file, int line, int column, String field, String safeHint) {}

  public record Report(
      boolean valid, String candidateRevision, String effectiveRevision, Problem problem) {}

  DelegationConfiguration(DelegationConfigLoader loader) {
    this.loader = loader;
    this.migrated = new MigratedAgentIds(loader.directory());
  }

  DelegationDefinitions snapshot() {
    return effective;
  }

  synchronized Set<String> migratedIds() {
    return migrated.read();
  }

  Report validate() {
    try {
      return new Report(true, loader.load().revision(), effective.revision(), null);
    } catch (DelegationConfigLoader.Diagnostic error) {
      return invalid(error);
    }
  }

  private volatile String grantEpoch = java.util.UUID.randomUUID().toString();

  String grantEpoch() {
    return grantEpoch;
  }

  synchronized Report reload() {
    try {
      var candidate = loader.load();
      migrated.include(candidate.agents().keySet());
      if (!candidate.revision().equals(effective.revision()))
        grantEpoch = java.util.UUID.randomUUID().toString();
      effective = candidate;
      return new Report(true, candidate.revision(), candidate.revision(), null);
    } catch (DelegationConfigLoader.Diagnostic error) {
      return invalid(error);
    } catch (DelegationProblem error) {
      return new Report(
          false,
          null,
          effective.revision(),
          new Problem(
              error.code().name(),
              ".local-owners",
              1,
              1,
              "ownership",
              "Restore the migration record before reloading."));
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

  synchronized void requireAllowed(String agentId, String profileId) {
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
      throw new DelegationProblem(Code.EXECUTION_DISABLED);
    requireProfileAllowed(profileId);
  }

  synchronized void requireOperation(
      DelegationDefinitions initial,
      DelegationService.Summary plan,
      List<String> names,
      int modelCall,
      Duration elapsed) {
    requireAllowed(plan.agent(), plan.profile());
    var snapshot = effective;
    var activeAgent = snapshot.agents().get(plan.agent());
    var role = snapshot.roles().get(activeAgent.role());
    var policy = snapshot.policies().get(activeAgent.policy());
    if (!initial.profiles().get(plan.profile()).equals(snapshot.profiles().get(plan.profile()))
        || policy.filesystem() != DelegationDefinitions.DirectFilesystem.NONE)
      throw new DelegationProblem(Code.EXECUTION_DISABLED);
    if (elapsed.compareTo(role.definition().timeout()) >= 0
        || elapsed.compareTo(policy.timeout()) >= 0) throw new DelegationProblem(Code.TIMEOUT);
    if (modelCall > Math.min(role.definition().maxSteps(), policy.maxSteps()))
      throw new DelegationProblem(Code.PROFILE_DENIED);
    if (!plan.tools().containsAll(names)
        || !role.definition().requestedTools().containsAll(names)
        || !policy.tools().containsAll(names)) throw new DelegationProblem(Code.LOCAL_TOOL_DENIED);
  }

  synchronized void requireProfileAllowed(String profileId) {
    if (denials().contains(profileId)) throw new DelegationProblem(Code.PROFILE_REVOKED);
  }

  synchronized void setDenied(String profileId, boolean denied) {
    DelegationConfigLoader.id(profileId, "profile");
    if (!effective.profiles().containsKey(profileId))
      throw new DelegationProblem(Code.PROFILE_UNKNOWN);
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
      throw new DelegationProblem(Code.DENY_STORE_UNAVAILABLE);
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
      throw new DelegationProblem(Code.DENY_STORE_UNAVAILABLE);
    }
  }
}
