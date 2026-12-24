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
    return provider(root, clock, mode, () -> {});
  }

  public static CopilotDelegation provider(Path root, Clock clock, String mode, Runnable beforeOpen)
      throws Exception {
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
        new CopilotDelegation.Isolated() {
          public CopilotRuntime open(
              CopilotInstallation ignored,
              String credential,
              java.time.Duration time,
              java.util.function.BooleanSupplier stop) {
            beforeOpen.run();
            var path =
                mode.equals("product-implementation-launch-loss")
                    ? root.resolve("credentials/delegation-witnesses")
                        .resolve(
                            "copilot-" + CopilotAccounts.key("github.com", account.billingOwner()))
                    : root.resolve("peer-history");
            return CopilotRuntimeTest.peer(mode, stop, credential, path.toString());
          }

          public CopilotSource.Endpoint bind(
              CopilotRuntime runtime, CopilotSource.Request request) {
            return new CopilotSource.Endpoint() {
              private final Path pending = runtime.home().resolve("pending");

              private String read(String name) {
                try {
                  return Files.readString(runtime.home().resolve(name));
                } catch (java.io.IOException missing) {
                  throw CopilotRuntime.unavailable();
                }
              }

              public void current() {
                if (!read("pending")
                    .equals(
                        String.join(
                            "/",
                            request.session(),
                            request.turn(),
                            request.call(),
                            request.request(),
                            request.event()))) throw CopilotRuntime.unavailable();
              }

              private String expected;

              public synchronized void submit(String frame, Runnable release) {
                current();
                if (expected != null) throw CopilotRuntime.unavailable();
                expected = frame;
                if (mode.endsWith("generation-lost")) throw CopilotRuntime.unavailable();
                release.run();
              }

              public CopilotSource.Effects effects() {
                try {
                  if (Files.exists(pending)
                      || !json.readTree(expected).equals(json.readTree(read("applied"))))
                    throw CopilotRuntime.unavailable();
                  var ids = read("effects").split("/");
                  return new CopilotSource.Effects(ids[0], ids[1].equals("-") ? null : ids[1]);
                } catch (java.io.IOException bad) {
                  throw CopilotRuntime.unavailable();
                }
              }
            };
          }
        });
  }
}
