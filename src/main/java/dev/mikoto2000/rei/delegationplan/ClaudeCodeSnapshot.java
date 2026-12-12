package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.storage.ClaudeCodeJournal;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.StorageDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class ClaudeCodeSnapshot {
  private ClaudeCodeSnapshot() {}

  private static final String SYSTEM =
      "Review only the supplied document. The input contains the host review instructions and frozen sources. Return its requested JSON review.";

  static List<String> arguments(String model) {
    return List.of(
        "--bare",
        "--safe-mode",
        "--restricted",
        "--max-turns",
        "1",
        "--print",
        "--verbose",
        "--output-format",
        "stream-json",
        "--tools",
        "",
        "--strict-mcp-config",
        "--mcp-config",
        "{\"mcpServers\":{}}",
        "--permission-mode",
        "dontAsk",
        "--permission-prompts",
        "none",
        "--no-chrome",
        "--no-session-persistence",
        "--setting-sources",
        "",
        "--system-prompt",
        SYSTEM,
        "--model",
        model);
  }

  private record Input(String instructions, String document) {}

  static byte[] input(PlanDisclosure.Document doc) {
    return encode(new Input(doc.instructions(), PlanDisclosure.input(doc).getFirst().content()));
  }

  private static byte[] encode(Object value) {
    try {
      return StorageDatabase.JSON.writeValueAsBytes(value);
    } catch (IOException invalid) {
      throw new IllegalStateException(invalid);
    }
  }

  static String digestValue(Object value) {
    try {
      return HexFormat.of()
          .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(encode(value)));
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  static String digest(
      PlanDisclosure.Document doc, ClaudeCodeInstallations.Installation install, int limit) {
    byte[] bytes = input(doc);
    if (bytes.length > limit) throw ClaudeCodeInstallations.unavailable();
    return digestValue(
        List.of(
            "claude-v1",
            doc.profile(),
            doc.agent(),
            doc.root(),
            install,
            arguments(install.model()),
            bytes));
  }

  static FixedSnapshotOperation operation(
      ClaudeCodeInstallations.Installation install,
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
    return new FixedSnapshotOperation(
        doc.profile().registration(),
        doc.profile().model(),
        digest,
        (cancelled, handoff) -> {
          var journal = new ClaudeCodeJournal(db, lease);
          String credential = install.credential();
          BooleanSupplier stopped =
              () -> {
                if (cancelled.getAsBoolean()) return true;
                try {
                  currentPolicy.run();
                  ledger.requireLiveLease(lease, clock.instant());
                  return false;
                } catch (RuntimeException revoked) {
                  return true;
                }
              };
          var observed =
              ClaimedCliProcess.execute(
                  "rei-claude-code-",
                  "Claude Code",
                  root -> {
                    var probe = Files.createDirectory(root.resolve("probe"));
                    var binary = install.verify();
                    ClaimedCliProcess.probe(
                        ClaimedCliProcess.builder(
                            binary,
                            probe,
                            probe,
                            List.of("--bare", "--version"),
                            "CLAUDE_CONFIG_DIR"),
                        remaining.get(),
                        ClaudeCodeInstallations.VERSION + " (Claude Code)");
                    var home = Files.createDirectory(root.resolve("home"));
                    var cwd = Files.createDirectory(home.resolve("workspace"));
                    var builder =
                        ClaimedCliProcess.builder(
                            binary, home, cwd, arguments(install.model()), "CLAUDE_CONFIG_DIR");
                    builder.environment().put("ANTHROPIC_API_KEY", credential);
                    builder.environment().put("CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC", "1");
                    return builder;
                  },
                  () -> {
                    install.verify();
                    install.credential();
                  },
                  input(doc),
                  remaining,
                  stopped,
                  handoff,
                  journal::launchIntent,
                  new ClaudeCodeEvents(install.model(), limit, credential, journal::observe),
                  journal::exited,
                  limit);
          if (observed.text() != null
              && (observed.text().contains(credential)
                  || dev.mikoto2000.rei.subagent.ExternalDelegationContentGuard
                      .hasUnmaskedCredentials(observed.text())))
            return new SnapshotObservation(
                observed.confirmsTermination(), false, null, null, "RESTRICTED_OUTPUT");
          return observed;
        },
        ledger,
        lease,
        outcomes,
        clock,
        fence);
  }
}
