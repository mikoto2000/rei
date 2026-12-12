package dev.mikoto2000.rei.delegationplan;

import dev.mikoto2000.rei.externalagent.ExternalAgentProcessRunner;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Launch and submission of the immutable stdin buffer belong to the same claimed operation. */
final class ClaimedCliProcess {
  private ClaimedCliProcess() {}

  interface Setup {
    ProcessBuilder prepare(Path root) throws IOException, InterruptedException;
  }

  interface Events {
    void read(InputStream input) throws IOException;

    void closeObservation();

    SnapshotObservation finish(boolean clean, boolean active);
  }

  interface Exit {
    void record(Integer code, boolean drained, String inputIssue);
  }

  static SnapshotObservation execute(
      String prefix,
      String product,
      Setup setup,
      Runnable verify,
      byte[] input,
      Supplier<Duration> remaining,
      BooleanSupplier stopped,
      Consumer<Runnable> claim,
      Runnable launchIntent,
      Events events,
      Exit exit,
      int limit) {
    Path root = null;
    Process[] child = new Process[1];
    boolean keepHome = false;
    var haltInput = new java.util.concurrent.atomic.AtomicBoolean();
    try {
      root = Files.createTempDirectory(prefix).toRealPath();
      var builder = setup.prepare(root);
      claim.accept(() -> {
        verify.run();
        if (stopped.getAsBoolean() || !remaining.get().isPositive())
          throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
              dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CAPABILITY_UNVERIFIED);
        launchIntent.run();
        try {
          child[0] = builder.start();
        } catch (IOException unavailable) {
          throw new IllegalStateException(product + " exec could not start");
        }
      });
      Process process = child[0];
      var tree = new ExternalAgentProcessRunner.OwnedTree(process);
      var stdout = read(() -> events.read(process.getInputStream()));
      var stderr = read(() -> discard(process.getErrorStream(), Math.min(65536, limit)));
      var stdin =
          read(() ->
              send(
                  process,
                  input,
                  () ->
                      haltInput.get() || stopped.getAsBoolean() || !remaining.get().isPositive()));
      var io = CompletableFuture.allOf(stdin, stdout, stderr);
      boolean active = true;
      boolean reaped = false;
      boolean drained = false;
      try {
        while (process.isAlive()) {
          if (tree.hasDescendants()
              || stopped.getAsBoolean()
              || !remaining.get().isPositive()
              || stdin.isCompletedExceptionally()
              || stdout.isCompletedExceptionally()
              || stderr.isCompletedExceptionally()) {
            active = false;
            break;
          }
          process.waitFor(25, TimeUnit.MILLISECONDS);
        }
      } finally {
        haltInput.set(true);
        try {
          tree.close();
          reaped = true;
        } finally {
          try {
            io.get(2, TimeUnit.SECONDS);
            drained = true;
          } catch (java.util.concurrent.TimeoutException
              | java.util.concurrent.ExecutionException incomplete) {
            // A failed writer does not close the receipt channel before the shared drain deadline.
          } finally {
            events.closeObservation();
            keepHome = !reaped || !io.isDone();
            String inputIssue = null;
            if (!stdin.isDone()) inputIssue = "STDIN_UNCONFIRMED";
            else if (stdin.isCompletedExceptionally()) inputIssue = "STDIN_INCOMPLETE";
            exit.record(
                process.isAlive() ? null : process.exitValue(), drained && reaped, inputIssue);
          }
        }
      }
      if (!drained) throw new IllegalStateException("Incomplete " + product + " stream");
      return events.finish(
          process.exitValue() == 0,
          active && !stopped.getAsBoolean() && remaining.get().isPositive());
    } catch (IOException e) {
      throw new IllegalStateException(product + " runtime I/O failed");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(product + " runtime interrupted");
    } finally {
      if (child[0] != null) {
        if (child[0].isAlive()) {
          keepHome = true;
          new ExternalAgentProcessRunner.OwnedTree(child[0]).close();
        }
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
      if (root != null && !keepHome) remove(root, product);
    }
  }

  private static void send(Process process, byte[] input, BooleanSupplier revoked)
      throws IOException {
    try (var stream = process.getOutputStream()) {
      for (int offset = 0; offset < input.length; ) {
        if (revoked.getAsBoolean()) throw new IOException("CLI input revoked");
        int count = Math.min(8192, input.length - offset);
        stream.write(input, offset, count);
        offset += count;
      }
    }
  }

  static ProcessBuilder builder(
      Path binary, Path home, Path cwd, List<String> args, String configHome) {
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
            configHome, "HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TMPDIR", "TEMP", "TMP"))
      env.put(key, home.toString());
    return builder;
  }

  static void probe(ProcessBuilder builder, Duration remaining, String expectedVersion)
      throws IOException, InterruptedException {
    if (!remaining.isPositive())
      throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
          dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CAPABILITY_UNVERIFIED);
    Process p = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start();
    try (var tree = new ExternalAgentProcessRunner.OwnedTree(p)) {
      p.getOutputStream().close();
      long deadline =
          System.nanoTime() + Math.min(remaining.toNanos(), TimeUnit.SECONDS.toNanos(3));
      while (p.isAlive()) {
        if (tree.hasDescendants() || System.nanoTime() >= deadline)
          throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
              dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CAPABILITY_UNVERIFIED);
        p.waitFor(25, TimeUnit.MILLISECONDS);
      }
      if (p.exitValue() != 0)
        throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
            dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CAPABILITY_UNVERIFIED);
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
            .equals(expectedVersion))
          throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
              dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CAPABILITY_UNVERIFIED);
      } catch (java.util.concurrent.ExecutionException
          | java.util.concurrent.TimeoutException invalid) {
        throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
            dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CAPABILITY_UNVERIFIED);
      }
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
        if ((bytes += n) > limit) throw new IOException("CLI stderr limit");
    }
  }

  private static void remove(Path owned, String product) {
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
      throw new IllegalStateException(product + " runtime cleanup incomplete");
    }
  }
}
