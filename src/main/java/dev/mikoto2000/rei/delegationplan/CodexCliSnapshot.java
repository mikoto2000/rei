package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.PlanClient;
import dev.mikoto2000.rei.storage.CodexCliJournal;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The approved input is the exact UTF-8 document redirected to the child's stdin. */
final class CodexCliSnapshot {
  private CodexCliSnapshot() {}

  static byte[] input(PlanDisclosure.Document doc) {
    return encode(List.of(doc.instructions(), PlanDisclosure.input(doc).getFirst().content()));
  }

  static String digest(
      PlanDisclosure.Document doc, CodexCliInstallations.Installation install, int limit) {
    var stdin = input(doc);
    if (stdin.length > limit) throw new IllegalArgumentException("Codex CLI input limit");
    return hash(
        encode(
            List.of(
                "cli-v1",
                doc.profile(),
                doc.agent(),
                doc.root(),
                install,
                CodexCliProcess.CONFIG,
                CodexCliProcess.arguments(install.model()),
                hash(stdin))));
  }

  static String identity(CodexCliInstallations.Installation install) {
    return "codex-cli/" + hash(encode(install));
  }

  private static byte[] encode(Object value) {
    try {
      return StorageDatabase.JSON.writeValueAsBytes(value);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String hash(byte[] bytes) {
    try {
      return HexFormat.of()
          .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static FixedSnapshotOperation operation(
      PlanClient client,
      CodexCliInstallations.Installation install,
      PlanDisclosure.Document doc,
      String digest,
      StorageDatabase db,
      SqliteDelegationLedger ledger,
      SqliteDelegationLedger.Lease lease,
      FixedSnapshotOperation.Outcomes outcomes,
      Clock clock,
      Supplier<Duration> remaining,
      int limit,
      Consumer<Runnable> fence,
      Runnable currentPolicy) {
    var p = doc.profile();
    return new FixedSnapshotOperation(
        p.registration(),
        p.model(),
        digest,
        (cancelled, handoff) -> {
          try (var tracking = client.begin(p.account(), p.registration(), p.model())) {
            var auth =
                client.managedAppLease(p.account(), p.registration(), p.model(), p.billingScope());
            var revoked = tracking.invalidated().toCompletableFuture();
            var token = auth.tokens().accessToken();
            var observation =
                CodexCliProcess.execute(
                    install,
                    input(doc),
                    token,
                    remaining,
                    () -> {
                      if (cancelled.getAsBoolean()
                          || revoked.isDone()
                          || !auth.valid().getAsBoolean()) return true;
                      try {
                        currentPolicy.run();
                        ledger.requireLiveLease(lease, clock.instant());
                        return false;
                      } catch (RuntimeException stopped) {
                        return true;
                      }
                    },
                    handoff,
                    new CodexCliJournal(db, lease),
                    limit);
            if (observation.text() != null
                && (observation.text().contains(token)
                    || dev.mikoto2000.rei.subagent.ExternalDelegationContentGuard
                        .hasUnmaskedCredentials(observation.text())))
              return new SnapshotObservation(
                  observation.confirmsTermination(), false, null, null, "RESTRICTED_OUTPUT");
            return observation;
          }
        },
        ledger,
        lease,
        outcomes,
        clock,
        fence);
  }
}
