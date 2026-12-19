package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.ManagedAppServerTurn;
import dev.mikoto2000.rei.chatgpt.PlanAppServerClient;
import dev.mikoto2000.rei.chatgpt.PlanAppServerRpc;
import dev.mikoto2000.rei.chatgpt.PlanClient;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Native disclosure fingerprint and per-process correlation. No provider SDK enters the SPI. */
final class AppServerSnapshot {
  private AppServerSnapshot() {}

  static String digest(
      PlanDisclosure.Document document,
      VerifiedAppServerEnvironments.Environment environment,
      int max) {
    try {
      byte[] approved =
          StorageDatabase.JSON.writeValueAsBytes(
              List.of(
                  "app-v1",
                  environment,
                  "rei-read",
                  "rei_plan",
                  "ephemeral",
                  "untrusted",
                  "no-tools",
                  document.profile(),
                  document.instructions(),
                  PlanDisclosure.input(document)));
      if (approved.length > max)
        throw new IllegalArgumentException("App Server input exceeds the send limit");
      return java.util.HexFormat.of()
          .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(approved));
    } catch (java.io.IOException | java.security.NoSuchAlgorithmException error) {
      throw new IllegalStateException("Cannot freeze the App Server disclosure", error);
    }
  }

  static FixedSnapshotOperation operation(
      PlanClient client,
      PlanAppServerClient.Launcher launcher,
      SqliteDelegationLedger ledger,
      SqliteDelegationLedger.Lease lease,
      PlanDisclosure.Document doc,
      String digest,
      FixedSnapshotOperation.Outcomes outcomes,
      Clock clock,
      Supplier<Duration> remaining,
      int receiveLimit,
      Consumer<Runnable> fence,
      Runnable currentPolicy,
      SourceDisclosure extra) {
    return managed(
        client,
        launcher,
        extra == null ? ledger : extra.ledger(),
        lease,
        doc,
        digest,
        outcomes,
        clock,
        remaining,
        receiveLimit,
        extra == null ? fence : extra::gated,
        extra == null ? currentPolicy : extra::check,
        extra);
  }

  private static FixedSnapshotOperation managed(
      PlanClient client,
      PlanAppServerClient.Launcher launcher,
      SqliteDelegationLedger ledger,
      SqliteDelegationLedger.Lease lease,
      PlanDisclosure.Document doc,
      String digest,
      FixedSnapshotOperation.Outcomes outcomes,
      Clock clock,
      Supplier<Duration> remaining,
      int receiveLimit,
      Consumer<Runnable> fence,
      Runnable currentPolicy,
      SourceDisclosure extra) {
    String instance = extra == null ? UUID.randomUUID().toString() : extra.instance;
    var journal =
        new PlanAppServerRpc.Journal() {
          public dev.mikoto2000.rei.chatgpt.HostToolRequest.Handler disclosure() {
            return extra;
          }

          public void submit(String method, Runnable send) {
            // Launch runs inside the durable common claim and its approval transaction.
            Runnable issue =
                () ->
                    ledger.appHandoff(
                        lease,
                        instance,
                        method,
                        clock,
                        "launch".equals(method) ? Runnable::run : fence,
                        send);
            if (extra == null || "launch".equals(method)) issue.run();
            else ledger.disclosure().run(issue);
          }

          public void accepted(String method, String id) {
            ledger.appReceipt(lease, instance, method, id);
          }

          public void observe(Integer tokens, String terminal, String item) {
            ledger.appObservation(lease, instance, tokens, terminal, item);
          }

          public void interrupt(String turn) {
            ledger.appReceipt(lease, instance, "turn/interrupt", turn);
          }
        };
    var profile = doc.profile();
    return new FixedSnapshotOperation(
        profile.registration(),
        profile.model(),
        digest,
        (stopped, handoff) ->
            PlanHttpOperation.observe(
                ManagedAppServerTurn.execute(
                    client,
                    launcher,
                    profile.account(),
                    profile.registration(),
                    profile.billingScope(),
                    profile.model(),
                    doc.instructions(),
                    extra == null ? PlanDisclosure.input(doc) : SourceDisclosure.input(doc),
                    remaining.get(),
                    receiveLimit,
                    () -> {
                      if (stopped.getAsBoolean()) return true;
                      try {
                        currentPolicy.run();
                        ledger.requireLiveLease(lease, clock.instant());
                        return false;
                      } catch (RuntimeException fenced) {
                        return true;
                      }
                    },
                    handoff,
                    journal)),
        ledger,
        lease,
        outcomes,
        clock,
        fence);
  }
}
