package dev.mikoto2000.rei.copilot;

import com.microsoft.copilot.CopilotClient;
import com.microsoft.copilot.SdkProtocolVersion;
import com.microsoft.copilot.rpc.ClientGitHubOptions;
import com.microsoft.copilot.rpc.ClientPluginOptions;
import com.microsoft.copilot.rpc.CopilotClientMode;
import com.microsoft.copilot.rpc.CopilotClientOptions;
import com.microsoft.copilot.rpc.RuntimeConnection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** One explicitly owned stdio process and an isolated temporary home per operation. */
final class CopilotRuntime implements AutoCloseable {
  private final Path home;
  private final CopilotClient client;
  private final String expectedVersion;
  private final long deadline;
  private final BooleanSupplier stopped;
  private final Runnable verifyInstallation;

  static CopilotRuntime owned(
      CopilotInstallation install, String token, Duration remaining, BooleanSupplier stopped) {
    if (System.getProperty("org.graalvm.nativeimage.imagecode") != null)
      throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
          dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CAPABILITY_UNVERIFIED);
    long before = System.nanoTime();
    var executable = install.verify();
    return new CopilotRuntime(
        executable,
        List.of(),
        install.version(),
        token,
        remaining.minusNanos(System.nanoTime() - before),
        stopped,
        install::verify);
  }

  CopilotRuntime(
      Path executable,
      List<String> launcherArgs,
      String expectedVersion,
      String token,
      Duration remaining,
      BooleanSupplier stopped) {
    this(executable, launcherArgs, expectedVersion, token, remaining, stopped, () -> {});
  }

  private CopilotRuntime(
      Path executable,
      List<String> launcherArgs,
      String expectedVersion,
      String token,
      Duration remaining,
      BooleanSupplier stopped,
      Runnable verifyInstallation) {
    try (var metadata = CopilotClient.class.getResourceAsStream("/copilot-runtime.properties")) {
      if (metadata == null) throw unavailable();
      var properties = new java.util.Properties();
      properties.load(metadata);
      if (!CopilotInstallation.SDK_VERSION.equals(properties.getProperty("version")))
        throw unavailable();
    } catch (IOException unreadable) {
      throw unavailable();
    }
    this.verifyInstallation = verifyInstallation;
    this.expectedVersion = expectedVersion;
    this.stopped = stopped;
    if (remaining.isNegative() || remaining.isZero()) throw unavailable();
    this.deadline = System.nanoTime() + Math.min(remaining.toNanos(), TimeUnit.MINUTES.toNanos(5));
    try {
      this.home = Files.createTempDirectory("rei-copilot-").toRealPath();
    } catch (IOException failure) {
      throw unavailable();
    }
    try {
      var env = environment(home);
      var transport =
          RuntimeConnection.forSpawnedStdio(executable.toString())
              .setArgs(launcherArgs)
              .setEnvironment(env)
              .setBaseDirectory(home.toString())
              .setWorkingDirectory(home.toString());
      var github = new ClientGitHubOptions().setUseLoggedInUser(false);
      if (token != null) github.setToken(token);
      this.client =
          new CopilotClient(
              new CopilotClientOptions()
                  .setRuntime(transport)
                  .setAutoStart(false)
                  .setMode(CopilotClientMode.EMPTY)
                  .setPlugins(new ClientPluginOptions().setBuiltinDirectories(List.of()))
                  .setGitHub(github));
    } catch (RuntimeException failure) {
      cleanup();
      throw unavailable();
    }
  }

  void start() {
    await(client.start());
    verifyStarted();
  }

  void verifyStarted() {
    verifyInstallation.run();
    var status = await(client.getStatus());
    if (!expectedVersion.equals(status.getVersion())
        || status.getProtocolVersion() != SdkProtocolVersion.get())
      throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(
          dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.UNAVAILABLE,
          dev.mikoto2000.rei.toolcontract.DelegationProblem.Reason.RUNTIME_VERSION_MISMATCH);
  }

  CopilotClient client() {
    return client;
  }

  Path home() {
    return home;
  }

  /**
   * A receipt already delivered at a stop boundary remains evidence. Adoption has its own fence.
   */
  <T> T observation(CompletableFuture<T> future) {
    try {
      return await(future);
    } catch (IllegalStateException stoppedOrFailed) {
      if (future.isDone() && !future.isCompletedExceptionally() && !future.isCancelled())
        return future.join();
      throw stoppedOrFailed;
    }
  }

  <T> T await(CompletableFuture<T> future) {
    while (!stopped.getAsBoolean()) {
      long nanos = deadline - System.nanoTime();
      if (nanos <= 0) break;
      try {
        return future.get(
            Math.min(nanos, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
      } catch (java.util.concurrent.TimeoutException waiting) {
        /* Recheck cancellation and the shared deadline. */
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        break;
      } catch (java.util.concurrent.ExecutionException
          | java.util.concurrent.CancellationException failure) {
        throw unavailable();
      }
    }
    throw unavailable();
  }

  @Override
  public void close() {
    try {
      client.forceStop().get(5, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw unavailable();
    } catch (java.util.concurrent.ExecutionException
        | java.util.concurrent.TimeoutException failure) {
      throw unavailable();
    } finally {
      try {
        client.close();
      } finally {
        cleanup();
      }
    }
  }

  private void cleanup() {
    try (var entries = Files.walk(home)) {
      for (var entry : entries.sorted(java.util.Comparator.reverseOrder()).toList())
        Files.deleteIfExists(entry);
    } catch (IOException failure) {
      throw unavailable();
    }
  }

  private static java.util.Map<String, String> environment(Path home) {
    var env = new HashMap<String, String>();
    for (String name :
        List.of(
            "USERPROFILE",
            "HOME",
            "TEMP",
            "TMP",
            "TMPDIR",
            "LOCALAPPDATA",
            "APPDATA",
            "XDG_CONFIG_HOME",
            "XDG_CACHE_HOME",
            "XDG_DATA_HOME",
            "XDG_STATE_HOME")) env.put(name, home.toString());
    if (System.getProperty("os.name").startsWith("Windows"))
      env.put("SystemRoot", System.getenv("SystemRoot"));
    env.put("COPILOT_TELEMETRY_DISABLED", "true");
    env.put("GIT_CONFIG_NOSYSTEM", "1");
    env.put("GIT_TERMINAL_PROMPT", "0");
    return env;
  }

  static IllegalStateException unavailable() {
    return new IllegalStateException("Copilot runtime unavailable");
  }
}
