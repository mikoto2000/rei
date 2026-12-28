package dev.mikoto2000.rei.terminal;

import dev.mikoto2000.rei.cli.BackendClient;
import dev.mikoto2000.rei.cli.TerminalClient;
import dev.mikoto2000.rei.core.datasource.ReiDataDirectory;
import dev.mikoto2000.rei.launcher.BackendConnectionProbe;
import dev.mikoto2000.rei.launcher.BackendEndpoint;
import dev.mikoto2000.rei.launcher.BackendEndpointStore;
import dev.mikoto2000.rei.launcher.BackendOwnership;
import dev.mikoto2000.rei.launcher.StartupDiagnostic;
import dev.mikoto2000.rei.launcher.StartupDiagnostic.Reason;
import dev.mikoto2000.rei.launcher.StartupDiagnostic.Stage;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** バックエンドの利用可否を確認し、軽量CLIを起動して終了まで管理する。 */
public final class Launcher {
  private Path root;
  private Stage stage = Stage.CONFIGURATION;

  public static void main(String[] args) {
    var launcher = new Launcher();
    System.exit(launcher.run(args));
  }

  private int run(String[] args) {
    LauncherOptions options;
    try {
      options = LauncherOptions.parse(args);
    } catch (InvalidPathException invalid) {
      System.err.println("Invalid path for --project or --backend-jar. Check the path and retry.");
      return 2;
    } catch (IllegalArgumentException invalid) {
      System.err.println(invalid.getMessage());
      return 2;
    }
    try {
      return execute(options);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return 130;
    } catch (IOException | RuntimeException | LinkageError failure) {
      var diagnostic =
          failure instanceof StartupDiagnostic.Failure known
              ? known.diagnostic()
              : new StartupDiagnostic(stage, reasonFor(failure));
      diagnostic.save(root, failure).print(root);
      return 1;
    }
  }

  private Reason reasonFor(Throwable failure) {
    if (failure instanceof BackendClient.ApiException response
        && (response.status() == 401 || response.status() == 403)) return Reason.AUTHENTICATION;
    return switch (stage) {
      case CONFIGURATION -> Reason.CONFIGURATION;
      case PROJECT -> Reason.PROJECT;
      case TERMINAL -> Reason.TERMINAL;
      default -> Reason.UNKNOWN;
    };
  }

  private int execute(LauncherOptions options) throws IOException, InterruptedException {
    if (options.help()) {
      System.out.println(
          "rei --mode auto|client|server|legacy-shell [--project LOCAL_PATH] [--no-history] [--backend-jar JAR]\nrei server status\nrei server stop --yes\nlegacy-shell preserves the existing Shell; arguments after -- are passed to it.");
      return 0;
    }
    if ("stop".equals(options.action()) && !options.confirmed()) {
      System.err.println(
          "Stopping Backend affects every client. Use server stop --yes to confirm.");
      return 2;
    }
    if (options.mode().equals("legacy-shell")) {
      // The application's help does not need the Rei data directory.
      return legacyShell(options);
    }
    String key = System.getenv("REI_API_KEY");
    if (key == null || key.isBlank()) {
      System.err.println(new StartupDiagnostic(Stage.CONFIGURATION, Reason.REI_KEY).message());
      return 2;
    }
    root = ReiDataDirectory.current();
    stage = Stage.DISCOVERY;
    try (var http =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(java.net.ProxySelector.of(null))
            .build()) {
      var probe = new BackendConnectionProbe(http);
      var discovery = new BackendEndpointStore(root);
      boolean owned = BackendOwnership.isOwned(root);
      var endpoint = readEndpoint(discovery);
      if ("status".equals(options.action())) {
        System.out.println(
            endpoint.isPresent()
                ? probe.check(endpoint.get(), key, owned).status()
                : owned ? "STARTING_OR_LEGACY_SHELL" : "STOPPED");
        return 0;
      }
      if ("stop".equals(options.action())) {
        stop(probe, endpoint, key, owned);
        return 0;
      }
      if (endpoint.isPresent() && owned) {
        var status = probe.check(endpoint.get(), key, true).status();
        if (status == BackendConnectionProbe.Status.READY)
          return connect(options, endpoint.get(), key);
        checkStatus(status);
      }
      if (!owned && options.mode().equals("client")) throw failure(stage, Reason.NO_BACKEND);
      try (var attempt = owned ? null : startBackend(options)) {
        stage = Stage.BACKEND_READY;
        return awaitBackend(options, discovery, probe, key, attempt, Duration.ofSeconds(90));
      }
    }
  }

  private int legacyShell(LauncherOptions options) throws IOException, InterruptedException {
    stage = Stage.BACKEND_START;
    var command = backendCommand(options.backendJar());
    command.add("--mode=legacy-shell");
    if (options.project() != null) {
      command.add("--project");
      command.add(options.project().toString());
    }
    command.addAll(options.backendArguments());
    Process child;
    try {
      child = new ProcessBuilder(command).inheritIO().start();
    } catch (IOException | RuntimeException failure) {
      throw new StartupDiagnostic.Failure(
          new StartupDiagnostic(stage, Reason.SHELL_START), failure);
    }
    return child.waitFor();
  }

  private ArrayList<String> backendCommand(Path jar) throws IOException {
    if (!Files.isRegularFile(jar) || !Files.isReadable(jar))
      throw failure(stage, Reason.BACKEND_JAR);
    String java =
        System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")
            ? "java.exe"
            : "java";
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", java).toString(),
                "--enable-native-access=ALL-UNNAMED",
                "-Djava.net.preferIPv4Stack=true",
                "-Djava.awt.headless=false",
                "-Drei.computer-use.diagnostics.enabled=true"));
    String configuredRoot = root == null ? System.getProperty("rei.data-dir") : root.toString();
    if (configuredRoot != null) command.add("-Drei.data-dir=" + configuredRoot);
    // Preserve an isolated or explicitly overridden JVM home across the launcher boundary.
    command.add("-Duser.home=" + System.getProperty("user.home"));
    command.add("-jar");
    command.add(jar.toString());
    return command;
  }

  private StartedBackend startBackend(LauncherOptions options) throws IOException {
    stage = Stage.BACKEND_START;
    var command = backendCommand(options.backendJar());
    StartupDiagnostic.Attempt attempt;
    try {
      attempt = StartupDiagnostic.Attempt.create();
    } catch (IOException | RuntimeException failure) {
      throw new StartupDiagnostic.Failure(new StartupDiagnostic(stage, Reason.DETACH), failure);
    }
    try {
      // A system property, not an application argument visible to Spring configuration binding.
      command.add(
          command.size() - 2,
          "-D" + StartupDiagnostic.ATTEMPT_PROPERTY + "=" + attempt.directory());
      // Both processes resolve a temporary diagnostic reference against the same directory.
      command.add(command.size() - 2, "-Djava.io.tmpdir=" + attempt.directory().getParent());
      Path log = root.resolve("logs/backend.log");
      command.addAll(
          List.of(
              "--mode=server",
              "--server.address=127.0.0.1",
              "--server.port=0",
              "--logging.file.name=" + log,
              "--rei.conversation.concurrent-enabled=true"));
      long pid = DetachedBackend.start(command, Path.of("").toAbsolutePath(), log);
      return new StartedBackend(attempt, ProcessHandle.of(pid).orElse(null));
    } catch (IOException | RuntimeException | LinkageError failure) {
      attempt.close();
      throw new StartupDiagnostic.Failure(new StartupDiagnostic(stage, Reason.DETACH), failure);
    }
  }

  private record StartedBackend(StartupDiagnostic.Attempt attempt, ProcessHandle process)
      implements AutoCloseable {
    boolean exited() {
      return process == null || !process.isAlive();
    }

    @Override
    public void close() {
      attempt.close();
    }
  }

  private int awaitBackend(
      LauncherOptions options,
      BackendEndpointStore discovery,
      BackendConnectionProbe probe,
      String key,
      StartedBackend started,
      Duration timeout)
      throws IOException, InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    StartupDiagnostic.Report report = null;
    while (System.nanoTime() < deadline) {
      var endpoint = readEndpoint(discovery);
      boolean owned = BackendOwnership.isOwned(root);
      if (endpoint.isPresent() && owned) {
        var status = probe.check(endpoint.get(), key, true).status();
        if (status == BackendConnectionProbe.Status.READY)
          return connect(options, endpoint.get(), key);
        checkStatus(status);
      }
      if (started != null) {
        // If the child exits, read after observing that exit so a final report cannot be missed.
        boolean exited = started.exited();
        if (report == null) report = started.attempt().read();
        if (!owned) {
          if (report != null) {
            report.print(root);
            return 1;
          }
          if (exited) throw failure(stage, Reason.EARLY_EXIT);
        }
      }
      Thread.sleep(200);
    }
    if (report != null) {
      report.print(root);
      return 1;
    }
    if (started == null && BackendOwnership.isOwned(root) && readEndpoint(discovery).isEmpty())
      throw failure(stage, Reason.STORAGE_IN_USE);
    throw failure(stage, Reason.TIMEOUT);
  }

  private Optional<BackendEndpoint> readEndpoint(BackendEndpointStore discovery)
      throws IOException {
    var endpoint = discovery.read();
    if (endpoint.isPresent()
        && discovery.readStorageId().filter(endpoint.get().storageId()::equals).isEmpty())
      throw failure(stage, Reason.IDENTITY);
    return endpoint;
  }

  private void checkStatus(BackendConnectionProbe.Status status) throws IOException {
    switch (status) {
      case AUTHENTICATION_FAILED, KEY_MISSING -> throw failure(stage, Reason.AUTHENTICATION);
      case IDENTITY_MISMATCH, STALE -> throw failure(stage, Reason.IDENTITY);
      case INCOMPATIBLE -> throw failure(stage, Reason.INCOMPATIBLE);
      default -> {}
    }
  }

  private void stop(
      BackendConnectionProbe probe, Optional<BackendEndpoint> endpoint, String key, boolean owned)
      throws IOException, InterruptedException {
    stage = Stage.SERVER_CONTROL;
    if (endpoint.isEmpty()) throw failure(stage, Reason.STOP_UNAVAILABLE);
    var expected = endpoint.get();
    var status = probe.check(expected, key, owned).status();
    if (status != BackendConnectionProbe.Status.READY) {
      checkStatus(status);
      throw failure(stage, Reason.STOP_UNAVAILABLE);
    }
    try (var client = new BackendClient(expected.uri(), key)) {
      client.post(
          "/api/v1/instance/stop",
          Map.of("instanceId", expected.instanceId(), "storageId", expected.storageId()));
    }
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (BackendOwnership.isOwned(root)) {
      if (System.nanoTime() >= deadline) throw failure(stage, Reason.STOP_TIMEOUT);
      Thread.sleep(100);
    }
    System.out.println("Backend stopped");
  }

  private int connect(LauncherOptions options, BackendEndpoint ready, String key)
      throws IOException, InterruptedException {
    if (options.mode().equals("server")) {
      System.out.println("Backend READY: " + ready.instanceId() + " pid=" + ready.pid());
      return 0;
    }
    stage = Stage.TERMINAL;
    Path clientData = Path.of(System.getProperty("user.home"), ".rei-cli/history");
    try (var backend = new BackendClient(ready.uri(), key);
        var client = new TerminalClient(backend, clientData, options.noHistory())) {
      stage = Stage.PROJECT;
      client.selectInitialProject(options.project());
      stage = Stage.CLIENT;
      client.run();
    }
    return 0;
  }

  private static StartupDiagnostic.Failure failure(Stage stage, Reason reason) {
    return new StartupDiagnostic.Failure(new StartupDiagnostic(stage, reason), null);
  }
}
