package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.copilot.CopilotInstallation;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;

/** Checks the complete deployment and the exact native entry point immediately before start. */
final class VerifiedCliExecutable {
  private VerifiedCliExecutable() {}

  static Path verify(
      Path directory,
      String installRef,
      String treeSha256,
      String binarySha256,
      String platform,
      String version,
      String expectedVersion,
      String name) {
    if (directory == null
        || !directory.isAbsolute()
        || directory.getParent() == null
        || installRef == null
        || !installRef.matches("[a-zA-Z0-9_-]{1,64}")
        || !expectedVersion.equals(version)
        || !CopilotInstallation.platform().equals(platform)
        || !Objects.equals(treeSha256, CopilotInstallation.treeDigest(directory)))
      throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
    var binary = directory.resolve(platform.startsWith("win32") ? name + ".exe" : name);
    if (!Files.isRegularFile(binary, LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(binary))
      throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      try (var in =
          new DigestInputStream(Files.newInputStream(binary, LinkOption.NOFOLLOW_LINKS), digest)) {
        in.transferTo(java.io.OutputStream.nullOutputStream());
      }
      if (!HexFormat.of().formatHex(digest.digest()).equals(binarySha256))
        throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
      return binary;
    } catch (IOException | java.security.NoSuchAlgorithmException invalid) {
      throw new DelegationProblem(DelegationProblem.Code.CAPABILITY_UNVERIFIED);
    }
  }
}
