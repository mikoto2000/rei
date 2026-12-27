package dev.mikoto2000.rei.dot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/** An explicitly selected synthetic Dot performance measurement. */
@EnabledIfSystemProperty(named = "rei.dot.perf", matches = "smoke|full")
class DotPerformanceMeasurement {
  enum Mode {
    POLL,
    HOST,
    MIXED,
    BACKGROUND,
    FULL_MIXED
  }

  enum Backend {
    LOCAL,
    PLAN
  }

  @TempDir(
      cleanup = org.junit.jupiter.api.io.CleanupMode.ON_SUCCESS,
      factory = TrialDirectory.class)
  Path temp;

  static final class TrialDirectory implements org.junit.jupiter.api.io.TempDirFactory {
    @Override
    public Path createTempDirectory(
        org.junit.jupiter.api.extension.AnnotatedElementContext element,
        org.junit.jupiter.api.extension.ExtensionContext context)
        throws java.io.IOException {
      String location = System.getProperty("rei.dot.temp");
      if (location == null) return Files.createTempDirectory("dot-r92-");
      var root = Files.createDirectories(Path.of(location).toAbsolutePath()).toRealPath();
      return Files.createTempDirectory(root, "dot-r92-");
    }
  }

  @Test
  void matrix() throws Exception {
    boolean smoke = "smoke".equals(System.getProperty("rei.dot.perf"));
    List<Integer> histories =
        smoke
            ? integers("rei.dot.histories", "0,1000", Set.of(0, 1000))
            : integers("rei.dot.histories", "0,1000", Set.of(0, 1000, 10000, 100000));
    List<Integer> pollers =
        smoke ? List.of(1) : integers("rei.dot.pollers", "1,8,32", Set.of(1, 8, 32));
    List<Integer> expiry =
        smoke ? List.of(50) : integers("rei.dot.expiry", "50", Set.of(0, 10, 50, 100));
    List<Integer> partials =
        smoke ? List.of(0) : integers("rei.dot.partials", "0", Set.of(0, 1, 4, 16));
    var phases =
        options(
            "rei.dot.phases",
            smoke ? "BEFORE,DURING" : "BEFORE,DURING,AFTER",
            DotPerformanceFixture.Phase.class);
    var modes = options("rei.dot.modes", "POLL,HOST,MIXED", Mode.class);
    var backends = options("rei.dot.backends", "LOCAL", Backend.class);
    assertTrue(
        !backends.contains(Backend.PLAN)
            || !modes.contains(Mode.BACKGROUND) && !modes.contains(Mode.FULL_MIXED),
        "PLAN accepts POLL, HOST and MIXED. Background modes require LOCAL.");
    boolean reject = Boolean.getBoolean("rei.dot.reject");
    int repeats = smoke ? 1 : bounded("rei.dot.repeats", 10, 1, 200);
    int warmups = smoke ? 0 : bounded("rei.dot.warmups", 2, 0, 20);
    int calls = smoke ? 2 : bounded("rei.dot.calls", 8, 1, 1000);
    int responseChars = bounded("rei.dot.responseChars", 0, 0, 2048);
    int planDelayMs = bounded("rei.dot.planDelayMs", 0, 0, 1000);

    var provenance = pins();
    Path base = Path.of(System.getProperty("rei.dot.output", "target/dot-r92")).toAbsolutePath();
    Files.createDirectories(base);
    Path output = Files.createDirectory(base.resolve("run-" + UUID.randomUUID()));
    System.out.println("Dot R92 evidence " + output);
    var manifest = new LinkedHashMap<String, Object>();
    manifest.put("startedUtc", Instant.now().toString());
    manifest.put("provenance", provenance);
    manifest.put("kind", System.getProperty("rei.dot.perf"));
    manifest.put("fixture", "fixed synthetic Local or 127.0.0.1 Plan");
    manifest.put(
        "os",
        List.of(
            System.getProperty("os.name"),
            System.getProperty("os.version"),
            System.getProperty("os.arch")));
    manifest.put("cpu", System.getenv().getOrDefault("PROCESSOR_IDENTIFIER", "unreported"));
    manifest.put("logicalCpus", Runtime.getRuntime().availableProcessors());
    manifest.put("java", Runtime.version().toString());
    manifest.put("maxHeapBytes", Runtime.getRuntime().maxMemory());
    manifest.put("trialDirectory", temp.toString());
    manifest.put("dataVolume", Files.getFileStore(temp).type());
    manifest.put("evidenceVolume", Files.getFileStore(output).type());
    manifest.put("dataFreeBytes", Files.getFileStore(temp).getUsableSpace());
    manifest.put("evidenceFreeBytes", Files.getFileStore(output).getUsableSpace());
    manifest.put("histories", histories);
    manifest.put("pollers", pollers);
    manifest.put("phase", phases);
    manifest.put("expiry", expiry);
    manifest.put("partialRevisions", partials);
    manifest.put("reject", reject);
    manifest.put("modes", modes);
    manifest.put("backends", backends);
    manifest.put("sharedBackgroundPolicy", Boolean.getBoolean("rei.dot.sharedBackgroundPolicy"));
    manifest.put("callsPerPoller", calls);
    manifest.put("responseChars", responseChars);
    manifest.put("planDelayMs", planDelayMs);
    manifest.put("hostRestore", Boolean.getBoolean("rei.dot.hostRestore"));
    manifest.put("warmupsPerCell", warmups);
    manifest.put("repeatsPerCell", repeats);
    manifest.put("clockStart", DotPerformanceFixture.BASE.toString());
    manifest.put(
        "limits",
        Map.of(
            "active",
            2,
            "queue",
            8,
            "leaseMinutes",
            30,
            "ttlHours",
            1,
            "resultDays",
            30,
            "requestDays",
            90));
    manifest.put("traced", Boolean.getBoolean("rei.dot.trace"));
    String guard = System.getProperty("rei.dot.resourceGuard");
    if (guard != null) manifest.put("resourceGuard", true);

    try (var evidence = new DotPerformanceEvidence(output, manifest);
        var recording = recording()) {
      try {
        for (int history : histories) {
          for (int expired : expiry) {
            awaitResourceGuard(guard, "seed " + history + " " + expired);
            Path seed = temp.resolve("seed-" + history + "-" + expired);
            long start = System.nanoTime();
            DotPerformanceFixture.seed(seed, history, expired);
            evidence.fact(
                Map.of("history", history, "expiry", expired),
                "seed",
                Map.of(
                    "elapsedNs",
                    System.nanoTime() - start,
                    "bytes",
                    Files.size(seed.resolve("storage.db")),
                    "sqlite",
                    DotPerformanceFixture.sqliteSettings(seed.resolve("storage.db")),
                    "queryPlan",
                    DotPerformanceFixture.queryPlans(seed.resolve("storage.db"))));
            for (Backend backend : backends) {
              for (int partial : partials) {
                for (var phase : phases) {
                  for (int clients : pollers) {
                    for (int rep = -warmups; rep < repeats; rep++) {
                      for (Mode mode : modes) {
                        if ((mode == Mode.HOST || mode == Mode.BACKGROUND)
                            && clients != pollers.getFirst()) continue;
                        awaitResourceGuard(
                            guard,
                            "%s %s %s history=%d expiry=%d partials=%d pollers=%d repetition=%d"
                                .formatted(
                                    mode, backend, phase, history, expired, partial, clients, rep));
                        trial(
                            evidence,
                            seed,
                            backend,
                            history,
                            expired,
                            partial,
                            reject,
                            phase,
                            clients,
                            calls,
                            rep,
                            mode,
                            responseChars,
                            planDelayMs);
                      }
                    }
                  }
                }
              }
            }
          }
        }
      } finally {
        if (recording != null) recording.dump(output.resolve("trace.jfr"));
      }
    }
  }

  private static void awaitResourceGuard(String destination, String step) throws Exception {
    if (destination == null) return;
    Path directory = Path.of(destination);
    Path request = Files.createTempFile(directory, "request-", ".txt");
    Files.writeString(request, step);
    Path permission = request.resolveSibling(request.getFileName() + ".go");
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(45);
    while (!Files.exists(permission)) {
      assertTrue(!Files.exists(directory.resolve("stop")), "Resource guard stopped before " + step);
      assertTrue(System.nanoTime() < deadline, "Resource guard did not authorize " + step);
      Thread.sleep(100);
    }
    assertTrue(!Files.exists(directory.resolve("stop")), "Resource guard stopped before " + step);
  }

  private void trial(
      DotPerformanceEvidence evidence,
      Path seed,
      Backend backend,
      int history,
      int expired,
      int partial,
      boolean reject,
      DotPerformanceFixture.Phase phase,
      int clients,
      int calls,
      int rep,
      Mode mode,
      int responseChars,
      int planDelayMs)
      throws Exception {
    Path app = Files.createTempDirectory(temp, "trial-");
    String id = app.getFileName().toString();
    var metadata = new LinkedHashMap<String, Object>();
    metadata.put("id", id);
    metadata.put("history", history);
    metadata.put("expiry", expired);
    metadata.put("partials", partial);
    metadata.put("reject", reject);
    metadata.put("phase", phase);
    metadata.put("repetition", rep);
    metadata.put("mode", mode);
    metadata.put("backend", backend);
    int activePollers = mode == Mode.HOST || mode == Mode.BACKGROUND ? 0 : clients;
    metadata.put("pollers", activePollers);
    var trace = new DotPerformanceEvidence.Trial(metadata);
    DotPerformanceFixture.cloneSeed(seed, app);
    var workload = new DotPerformanceFixture(app, phase, activePollers, calls, trace);
    if (mode == Mode.FULL_MIXED || mode == Mode.BACKGROUND)
      workload.backgroundMode(mode == Mode.FULL_MIXED);
    workload.variant(partial, reject, responseChars, planDelayMs);
    workload.hostRestore(
        mode == Mode.HOST && rep == 0 && Boolean.getBoolean("rei.dot.hostRestore"));
    try {
      Map<String, Object> before;
      if (mode == Mode.POLL) {
        before = workload.preparePoll();
        workload.run(null);
      } else {
        hosted(backend, app, workload);
        before = workload.before();
        evidence.fact(metadata, "host", workload.hosted());
      }
      workload.assertRetention(history, expired);
      var after = workload.snapshot();
      evidence.fact(metadata, "before", before);
      evidence.fact(metadata, "after", after);
      if (rep == 0 && activePollers == 1) {
        evidence.fact(metadata, "pollRestore", workload.restorePoll(app.resolve("restored")));
      }
      deleteTrial(app);
      evidence.fact(metadata, "trialOutcome", "OK");
    } catch (Exception | AssertionError failure) {
      evidence.fact(metadata, "trialOutcome", failure.getClass().getName());
      try {
        evidence.fact(metadata, "failureSnapshot", workload.snapshot());
      } catch (Exception | AssertionError snapshotFailure) {
        failure.addSuppressed(snapshotFailure);
      }
      throw failure;
    } finally {
      evidence.fact(metadata, "checkpointSettings", workload.checkpointSettings());
      evidence.save(trace);
    }
  }

  private static Map<String, String> pins() throws java.io.IOException {
    String file = System.getProperty("rei.dot.pins");
    assertTrue(file != null && !file.isBlank(), "Supply rei.dot.pins from pin-dot-r92.py");
    var json =
        dev.mikoto2000.rei.storage.StorageDatabase.JSON.readTree(Files.readString(Path.of(file)));
    var pins = new LinkedHashMap<String, String>();
    for (String key :
        List.of(
            "productSha", "productSourceTree", "harnessSha", "harnessTree", "summarizerSha256")) {
      String value = json.path(key).asText();
      int length = key.equals("summarizerSha256") ? 64 : 40;
      assertTrue(value.matches("[0-9a-f]{" + length + "}"), "Invalid pin " + key);
      pins.put(key, value);
    }
    return Map.copyOf(pins);
  }

  private static void hosted(Backend backend, Path app, DotPerformanceFixture workload)
      throws Exception {
    switch (backend) {
      case LOCAL ->
          new dev.mikoto2000.rei.subagent.delegation.DelegationShellIntegrationTest()
              .performance(app, workload);
      case PLAN ->
          new dev.mikoto2000.rei.subagent.delegation.PlanShellExecutionTest()
              .performance(app, workload);
    }
  }

  private void deleteTrial(Path trial) throws Exception {
    assertEquals(temp.toRealPath(), trial.toRealPath().getParent());
    try (var paths = Files.walk(trial)) {
      for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }

  private static int bounded(String property, int fallback, int min, int max) {
    int value = Integer.parseInt(System.getProperty(property, Integer.toString(fallback)));
    assertTrue(value >= min && value <= max, property);
    return value;
  }

  private static List<Integer> integers(String property, String fallback, Set<Integer> allowed) {
    var result =
        Arrays.stream(System.getProperty(property, fallback).split(","))
            .map(Integer::valueOf)
            .distinct()
            .toList();
    assertTrue(!result.isEmpty() && allowed.containsAll(result), property);
    return result;
  }

  private static <E extends Enum<E>> List<E> options(
      String property, String fallback, Class<E> type) {
    return Arrays.stream(System.getProperty(property, fallback).split(","))
        .map(value -> Enum.valueOf(type, value))
        .distinct()
        .toList();
  }

  private static Recording recording() {
    if (!Boolean.getBoolean("rei.dot.trace")) return null;
    var recording = new Recording();
    recording.enable("rei.DotTrial");
    recording
        .enable("jdk.JavaMonitorEnter")
        .withThreshold(java.time.Duration.ZERO)
        .withStackTrace();
    recording.enable("jdk.GarbageCollection");
    recording
        .enable("jdk.MethodTrace")
        .withThreshold(java.time.Duration.ZERO)
        .withStackTrace()
        .with(
            "filter",
            String.join(
                ";",
                List.of(
                    "dev.mikoto2000.rei.dot.DotJob::read",
                    "dev.mikoto2000.rei.dot.DotJob::check",
                    "dev.mikoto2000.rei.dot.DotHost",
                    "dev.mikoto2000.rei.dot.DotResumeService",
                    "dev.mikoto2000.rei.subagent.delegation.DelegationAdministration::parentLocal",
                    "dev.mikoto2000.rei.storage.ParentBoot::inspectDot",
                    "dev.mikoto2000.rei.storage.ParentBoot::installationFence",
                    "dev.mikoto2000.rei.storage.ParentBoot::dotFence",
                    "dev.mikoto2000.rei.storage.ParentBoot::dotWitness",
                    "dev.mikoto2000.rei.storage.StorageDatabase::transactionGuarded",
                    "org.sqlite.SQLiteConnection::commit",
                    "org.sqlite.jdbc3.JDBC3PreparedStatement::executeUpdate",
                    "org.sqlite.jdbc3.JDBC3PreparedStatement::executeQuery",
                    "dev.mikoto2000.rei.temporal.PersistentAgentScheduler::createdByRun",
                    "dev.mikoto2000.rei.temporal.PersistentAgentScheduler::singleFireEvidence")));
    recording.start();
    return recording;
  }
}
