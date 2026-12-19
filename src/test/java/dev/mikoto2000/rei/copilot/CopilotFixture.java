package dev.mikoto2000.rei.copilot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.List;
import java.util.Set;

/** A protected synthetic registration and local SDK peer. */
public final class CopilotFixture {
  private CopilotFixture() {}

  public static CopilotDelegation provider(Path root, Clock clock, String mode) throws Exception {
    var token =
        Files.writeString(root.resolve("copilot-test-token"), "offline-fixture-token").toRealPath();
    if (Files.getFileAttributeView(token, PosixFileAttributeView.class) != null) {
      Files.setPosixFilePermissions(token, PosixFilePermissions.fromString("rw-------"));
    } else {
      var acl = Files.getFileAttributeView(token, AclFileAttributeView.class);
      var owner = acl.getOwner();
      acl.setAcl(
          List.of(
              AclEntry.newBuilder()
                  .setType(AclEntryType.ALLOW)
                  .setPrincipal(owner)
                  .setPermissions(java.util.EnumSet.allOf(AclEntryPermission.class))
                  .build()));
    }
    var install =
        new CopilotInstallation(root, "a".repeat(64), CopilotInstallation.platform(), "1.0.125");
    var distribution = new CopilotSettings.Install("local", "b".repeat(64), install);
    var account =
        new CopilotSettings.Account(
            "default",
            token,
            CopilotAccounts.digest(Files.readAllBytes(token)),
            "fixture-generation",
            "fixture",
            "fixture-payer");
    var evidence = root.resolve("copilot-fixture-evidence.json");
    var verified = new java.util.HashMap<String, Boolean>();
    CopilotEvidence.REQUIRED.forEach(check -> verified.put(check, true));
    var json = new com.fasterxml.jackson.databind.ObjectMapper();
    Files.write(
        evidence,
        json.writeValueAsBytes(
            java.util.Map.of(
                "expires",
                clock.instant().plusSeconds(3600).toString(),
                "reportSha256",
                "f".repeat(64),
                "verified",
                verified,
                "binding",
                CopilotEvidence.tuple(
                    "fixture", "fixture-model", account, "fixture-plan", distribution))));
    var config =
        new CopilotSettings(
            true,
            Set.of("inspect"),
            root.resolve("credentials"),
            List.of(distribution),
            List.of(account),
            List.of(
                new CopilotSettings.Environment(
                    "fixture",
                    "local",
                    "default",
                    "fixture-plan",
                    true,
                    Set.of("fixture-model"),
                    evidence,
                    CopilotAccounts.digest(Files.readAllBytes(evidence)))));
    return new CopilotDelegation(
        config,
        clock,
        (ignored, credential, time, stop) -> CopilotRuntimeTest.peer(mode, stop, credential));
  }
}
