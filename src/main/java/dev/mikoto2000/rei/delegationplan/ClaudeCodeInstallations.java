package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.copilot.CopilotInstallation;
import dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Administrator-owned installation inventory. A matching inventory is necessary for admission. */
@ConfigurationProperties("rei.delegation.claude-code")
public record ClaudeCodeInstallations(
    boolean enabled,
    Path witnessDirectory,
    java.util.Set<String> allowedRoles,
    List<Installation> installations) {
  // All API-key profiles share this constraint until independent payer lineage is proven.
  static final String SCOPE = "anthropic-api-shared";

  public static final String VERSION = "2.1.341";

  public ClaudeCodeInstallations {
    allowedRoles = allowedRoles == null ? java.util.Set.of() : java.util.Set.copyOf(allowedRoles);
    installations = installations == null ? List.of() : List.copyOf(installations);
  }

  public record Installation(
      String id,
      String installRef,
      Path directory,
      String treeSha256,
      String binarySha256,
      String platform,
      String version,
      String account,
      String generation,
      String principal,
      Path credentialFile,
      String credentialSha256,
      String billingRoute,
      String model) {
    String credential() {
      return dev.mikoto2000.rei.toolcontract.RegisteredCredentialFile.read(
          credentialFile, credentialSha256);
    }

    String registration() {
      if (principal == null
          || principal.isBlank()
          || generation == null
          || generation.isBlank()
          || credentialSha256 == null
          || !credentialSha256.matches("[a-f0-9]{64}")) throw unavailable();
      return ClaudeCodeSnapshot.digestValue(
          List.of("anthropic-api", principal, generation, credentialSha256));
    }

    Path verify() {
      if (directory == null
          || !directory.isAbsolute()
          || directory.getParent() == null
          || installRef == null
          || !installRef.matches("[a-zA-Z0-9_-]{1,64}")
          || !VERSION.equals(version)
          || !CopilotInstallation.platform().equals(platform)
          || !Objects.equals(treeSha256, CopilotInstallation.treeDigest(directory)))
        throw unavailable();
      var binary = directory.resolve(platform.startsWith("win32") ? "claude.exe" : "claude");
      if (!Files.isRegularFile(binary, LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(binary))
        throw unavailable();
      try {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var in =
            new DigestInputStream(
                Files.newInputStream(binary, LinkOption.NOFOLLOW_LINKS), digest)) {
          in.transferTo(java.io.OutputStream.nullOutputStream());
        }
        if (!HexFormat.of().formatHex(digest.digest()).equals(binarySha256)) throw unavailable();
        return binary;
      } catch (IOException | java.security.NoSuchAlgorithmException invalid) {
        throw unavailable();
      }
    }
  }

  Installation match(DelegationDefinitions.Profile p) {
    if (!enabled) throw unavailable();
    var candidates =
        installations.stream().filter(i -> Objects.equals(i.id(), p.environment())).toList();
    if (candidates.size() != 1) throw unavailable();
    var i = candidates.getFirst();
    if (!p.account().equals(i.account())
        || !p.billingRoute().equals(i.billingRoute())
        || !p.model().equals(i.model())) throw unavailable();
    return i;
  }

  static DelegationProblem unavailable() {
    return new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
  }
}
