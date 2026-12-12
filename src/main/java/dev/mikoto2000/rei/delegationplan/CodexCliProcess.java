package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.WslPlanAppServerLauncher;
import dev.mikoto2000.rei.storage.CodexCliJournal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Launch and submission of the immutable stdin buffer belong to the same claimed operation. */
final class CodexCliProcess {
  private CodexCliProcess() {}

  static final String CONFIG = WslPlanAppServerLauncher.configuration();

  static List<String> arguments(String model) {
    return List.of(
        "-a",
        "never",
        "exec",
        "--ephemeral",
        "--skip-git-repo-check",
        "--ignore-rules",
        "--json",
        "--model",
        model,
        "-");
  }

  static SnapshotObservation execute(
      CodexCliInstallations.Installation installation,
      byte[] input,
      String accessToken,
      Supplier<Duration> remaining,
      BooleanSupplier stopped,
      Consumer<Runnable> claim,
      CodexCliJournal journal,
      int limit) {
    return ClaimedCliProcess.execute(
        "rei-codex-cli-",
        "Codex",
        root -> {
          var probeHome = Files.createDirectory(root.resolve("probe"));
          var binary = installation.verify();
          ClaimedCliProcess.probe(
              ClaimedCliProcess.builder(
                  binary, probeHome, probeHome, List.of("--version"), "CODEX_HOME"),
              remaining.get(),
              "codex-cli " + CodexCliInstallations.VERSION);
          Path home = Files.createDirectory(root.resolve("home"));
          Path cwd = Files.createDirectory(home.resolve("workspace"));
          Files.writeString(home.resolve("config.toml"), CONFIG);
          var builder =
              ClaimedCliProcess.builder(
                  binary, home, cwd, arguments(installation.model()), "CODEX_HOME");
          builder.environment().put("REI_PLAN_ACCESS_TOKEN", accessToken);
          return builder;
        },
        installation::verify,
        input,
        remaining,
        stopped,
        claim,
        journal::launchIntent,
        new CodexCliEvents(limit, journal::observe),
        journal::exited,
        limit);
  }
}
