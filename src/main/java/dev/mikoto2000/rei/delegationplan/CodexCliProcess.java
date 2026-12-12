package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.chatgpt.WslPlanAppServerLauncher;
import dev.mikoto2000.rei.externalagent.ExternalAgentProcessRunner;
import dev.mikoto2000.rei.storage.CodexCliJournal;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Owned CLI process. A pre-opened stdin file makes launch the only disclosure boundary. */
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
    Path home = null;
    Process[] child = new Process[1];
    var descendants = new LinkedHashSet<ProcessHandle>();
    try {
      home = Files.createTempDirectory("rei-codex-cli-").toRealPath();
      Path cwd = Files.createDirectory(home.resolve("workspace"));
      Path stdin = Files.write(home.resolve("approved-input"), input);
      Files.writeString(home.resolve("config.toml"), CONFIG);
      var binary = installation.verify();
      probe(builder(binary, home, cwd, List.of("--version")), remaining.get());
      var builder =
          builder(binary, home, cwd, arguments(installation.model())).redirectInput(stdin.toFile());
      builder.environment().put("REI_PLAN_ACCESS_TOKEN", accessToken);
      claim.accept(() -> {
        installation.verify();
        if (stopped.getAsBoolean() || !remaining.get().isPositive())
          throw CodexCliInstallations.unavailable();
        journal.launchIntent();
        try {
          child[0] = builder.start();
        } catch (IOException unavailable) {
          throw new IllegalStateException("Codex exec could not start");
        }
      });
      Process process = child[0];
      var events = new CodexCliEvents(limit, journal::observe);
      var stdout = read(() -> events.read(process.getInputStream()));
      var stderr = read(() -> discard(process.getErrorStream(), Math.min(65536, limit)));
      boolean active = true;
      while (process.isAlive()) {
        ExternalAgentProcessRunner.rememberDescendants(process, descendants);
        if (!descendants.isEmpty()
            || stopped.getAsBoolean()
            || !remaining.get().isPositive()
            || stdout.isCompletedExceptionally()
            || stderr.isCompletedExceptionally()) {
          active = false;
          break;
        }
        process.waitFor(25, TimeUnit.MILLISECONDS);
      }
      if (process.isAlive() || !descendants.isEmpty())
        ExternalAgentProcessRunner.cleanup(process, descendants);
      boolean drained = false;
      try {
        CompletableFuture.allOf(stdout, stderr).get(2, TimeUnit.SECONDS);
        drained = true;
      } catch (java.util.concurrent.TimeoutException
          | java.util.concurrent.ExecutionException incomplete) {
        // Preserve already journaled observations; both EOFs are required for adoption.
      }
      Integer exit = process.isAlive() ? null : process.exitValue();
      journal.exited(exit, drained);
      if (!drained) throw new IllegalStateException("Incomplete Codex stream");
      return events.finish(Integer.valueOf(0).equals(exit), active && !stopped.getAsBoolean());
    } catch (IOException e) {
      throw new IllegalStateException("Codex runtime I/O failed");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Codex runtime interrupted");
    } finally {
      if (child[0] != null) {
        if (child[0].isAlive() || !descendants.isEmpty())
          ExternalAgentProcessRunner.cleanup(child[0], descendants);
        // Close asynchronously: an inherited pipe held by an escaped child must not delay return.
        Thread.startVirtualThread(() -> {
          try {
            child[0].getInputStream().close();
            child[0].getErrorStream().close();
          } catch (IOException ignored) {
            /* owned process already exited */
          }
        });
      }
      if (home != null) remove(home);
    }
  }

  private static ProcessBuilder builder(Path binary, Path home, Path cwd, List<String> args) {
    var command = new ArrayList<String>();
    command.add(binary.toString());
    command.addAll(args);
    var builder = new ProcessBuilder(command).directory(cwd.toFile());
    var env = builder.environment();
    env.clear();
    for (String key : List.of("SystemRoot", "SystemDrive", "WINDIR")) {
      if (System.getenv(key) != null) env.put(key, System.getenv(key));
    }
    for (String key :
        List.of(
            "CODEX_HOME",
            "HOME",
            "USERPROFILE",
            "APPDATA",
            "LOCALAPPDATA",
            "TMPDIR",
            "TEMP",
            "TMP")) env.put(key, home.toString());
    return builder;
  }

  private static void probe(ProcessBuilder builder, Duration remaining)
      throws IOException, InterruptedException {
    if (!remaining.isPositive()) throw CodexCliInstallations.unavailable();
    Process p = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start();
    try {
      p.getOutputStream().close();
      if (!p.waitFor(Math.min(3000, Math.max(1, remaining.toMillis())), TimeUnit.MILLISECONDS)
          || p.exitValue() != 0) throw CodexCliInstallations.unavailable();
      var output =
          CompletableFuture.supplyAsync(
              () -> {
                try (var stream = p.getInputStream()) {
                  return stream.readNBytes(128);
                } catch (IOException error) {
                  throw new UncheckedIOException(error);
                }
              },
              Thread::startVirtualThread);
      try {
        if (!new String(output.get(1, TimeUnit.SECONDS), StandardCharsets.UTF_8)
            .strip()
            .equals("codex-cli " + CodexCliInstallations.VERSION))
          throw CodexCliInstallations.unavailable();
      } catch (java.util.concurrent.ExecutionException
          | java.util.concurrent.TimeoutException invalid) {
        throw CodexCliInstallations.unavailable();
      }
    } finally {
      if (p.isAlive()) p.destroyForcibly();
    }
  }

  private interface Reader {
    void read() throws IOException;
  }

  private static CompletableFuture<Void> read(Reader action) {
    return CompletableFuture.runAsync(
        () -> {
          try {
            action.read();
          } catch (IOException invalid) {
            throw new UncheckedIOException(invalid);
          }
        },
        Thread::startVirtualThread);
  }

  private static void discard(InputStream stream, int limit) throws IOException {
    try (stream) {
      int bytes = 0;
      var buffer = new byte[4096];
      for (int n; (n = stream.read(buffer)) != -1; )
        if ((bytes += n) > limit) throw new IOException("Codex stderr limit");
    }
  }

  private static void remove(Path owned) {
    try {
      Files.walkFileTree(
          owned,
          new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(
                Path dir, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
              if (attrs.isOther() || !dir.toRealPath().equals(dir))
                throw new IOException("Unexpected runtime directory");
              return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(
                Path file, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
              Files.delete(file);
              return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(Path dir, IOException error)
                throws IOException {
              if (error != null) throw error;
              Files.delete(dir);
              return java.nio.file.FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException invalid) {
      throw new IllegalStateException("Codex runtime cleanup incomplete");
    }
  }
}
