package dev.mikoto2000.rei.dot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Shared synthetic S, POLL clients and retention phases for the R92 probes. */
public final class DotPerformanceFixture {
  static final Instant BASE = Instant.parse("2026-10-12T00:00:00Z");
  static final String POLL = "r92-poll";
  static final String EMPTY = "r92-empty";
  static final String LIFECYCLE = "r92-lifecycle";
  static final Map<String, Object> PUBLICATION =
      Map.of("category", "REVIEW", "instruction", "Check synthetic input");

  enum Phase {
    BEFORE,
    DURING,
    AFTER
  }

  static final class TrialClock extends Clock {
    private final ThreadLocal<String> maintenance = new ThreadLocal<>();
    private final AtomicReference<String> first = new AtomicReference<>();
    private volatile Instant now = BASE;

    @Override
    public Instant instant() {
      String source = maintenance.get();
      if (source != null) first.compareAndSet(null, source);
      return now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return Clock.fixed(instant(), zone);
    }
  }

  private static final class TimedRepository extends DotRequestRepository {
    private final TrialClock clock;
    private final DotPerformanceEvidence.Trial trace;
    private final ThreadLocal<Long> prelude = new ThreadLocal<>();
    private final ThreadLocal<String> source = ThreadLocal.withInitial(() -> "request");

    TimedRepository(Path root, TrialClock clock, DotPerformanceEvidence.Trial trace) {
      super(root, clock);
      this.clock = clock;
      this.trace = trace;
    }

    @Override
    public void maintain() {
      long start = System.nanoTime();
      clock.maintenance.set(source.get());
      try {
        trace.run("retention." + source.get(), super::maintain);
      } finally {
        clock.maintenance.remove();
        if (prelude.get() != null) prelude.set(System.nanoTime() - start);
      }
    }

    @Override
    public List<Map<String, Object>> list(
        Set<String> projects, String status, String after, int limit) {
      prelude.set(0L);
      source.set("list");
      long start = System.nanoTime();
      try {
        var page = super.list(projects, status, after, limit);
        long end = System.nanoTime();
        trace.add("poll.list.repository", start, end, "OK", page.size());
        // Removing the prelude leaves Java validation, read, SQL and row mapping.
        trace.add("poll.list.search", start + prelude.get(), end, "OK", page.size());
        return page;
      } finally {
        prelude.remove();
        source.remove();
      }
    }

    void background(String label) {
      source.set(label);
      try {
        maintain();
      } finally {
        source.remove();
      }
    }
  }

  private static final List<String> COUNTS =
      List.of(
          "dot_requests WHERE id GLOB 'r92-history-*' AND publication IS NULL",
          "dot_receipts WHERE request GLOB 'r92-history-*' AND result IS NULL",
          "dot_audit WHERE request GLOB 'r92-history-*'",
          "dot_requests",
          "dot_receipts",
          "dot_audit",
          "dot_members",
          "dot_members WHERE adopted IS NOT NULL",
          "dot_members WHERE notified IS NOT NULL",
          "dot_members WHERE resumed IS NOT NULL",
          "delegation_parent_admissions WHERE path='dot' AND local_calls=1",
          "delegation_parent_admissions WHERE path='dot' AND adopted=1",
          "dot_resume_intents",
          "delegation_parent_admissions WHERE path='dot'",
          "delegation_operations WHERE attempt_id IN (SELECT attempt FROM"
              + " delegation_parent_admissions WHERE path='dot')",
          "delegation_grant_debits WHERE attempt_id IN (SELECT attempt FROM"
              + " delegation_parent_admissions WHERE path='dot')",
          "dot_requests WHERE publication IS NOT NULL",
          "dot_requests WHERE review_note IS NOT NULL",
          "dot_requests WHERE status='UNKNOWN'",
          "dot_receipts WHERE result IS NOT NULL");

  private final DotPerformanceEvidence.Trial trace;
  private final TimedRepository repo;
  private final TrialClock clock;
  private final DotMcpTools clients;
  private final Phase phase;
  private final int pollers;
  private final int calls;
  private final Path app;
  private String pendingId;
  private String lifecycleId;

  DotPerformanceFixture(
      Path app, Phase phase, int pollers, int calls, DotPerformanceEvidence.Trial trace) {
    this.app = app;
    this.phase = phase;
    this.pollers = pollers;
    this.calls = calls;
    this.trace = trace;
    clock = new TrialClock();
    repo = new TimedRepository(app.resolve("data"), clock, trace);
    clients = new DotMcpTools(repo, Set.of(POLL, EMPTY, LIFECYCLE), true);
  }

  static void seed(Path root, int history, int expirePercent) throws IOException {
    Files.createDirectories(root);
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    var db = new StorageDatabase(root);
    int expired = history * expirePercent / 100;
    db.transaction(c -> {
      if (history == 0) return null;
      // Live HOST and POLL sentinels use product APIs. These closed POLL rows are load only.
      try (var statement =
          c.prepareStatement(
              """
              WITH RECURSIVE seed(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seed WHERE n<?)
              INSERT INTO dot_requests(id,project,root,status,created,expires,creation_fingerprint,publication,review_note,validation)
              SELECT 'r92-history-'||n,?,?, 'VERIFIED',CASE WHEN n<=? AND n%2=0 THEN ? WHEN n<=? THEN ? ELSE ? END,
                CASE WHEN n<=? AND n%2=0 THEN ? WHEN n<=? THEN ? ELSE ? END,'synthetic','{"category":"REVIEW","instruction":"Synthetic"}',
                '{"note":"Synthetic"}','VERIFIED' FROM seed
              """)) {
        statement.setInt(1, history);
        statement.setString(2, POLL);
        statement.setString(3, root.toString());
        long old = BASE.minus(Duration.ofDays(90)).plusSeconds(1).toEpochMilli();
        long fresh = BASE.minus(Duration.ofDays(1)).toEpochMilli();
        long resultBoundary = BASE.minus(Duration.ofDays(30)).plusSeconds(1).toEpochMilli();
        statement.setInt(4, expired);
        statement.setLong(5, old);
        statement.setInt(6, expired);
        statement.setLong(7, resultBoundary);
        statement.setLong(8, fresh);
        statement.setInt(9, expired);
        statement.setLong(10, old + 3600000);
        statement.setInt(11, expired);
        statement.setLong(12, resultBoundary + 3600000);
        statement.setLong(13, fresh + 3600000);
        assertEquals(history, statement.executeUpdate());
      }
      try (var s = c.createStatement()) {
        try (var receipts =
            c.prepareStatement(
                """
                INSERT INTO dot_receipts(request,submission,fingerprint,result,receipt,received)
                SELECT id,'receipt-'||id,'synthetic',CASE WHEN created>? THEN '{"summary":"Synthetic"}' END,
                  json_object('receipt_id','receipt-'||id),created
                FROM dot_requests
                """)) {
          receipts.setLong(1, BASE.minus(Duration.ofDays(30)).toEpochMilli());
          assertEquals(history, receipts.executeUpdate());
        }
        assertEquals(
            history,
            s.executeUpdate(
                """
                INSERT INTO dot_audit(id,request,project,actor,operation,outcome,created)
                SELECT 'audit-'||id,id,project,'synthetic','VERIFY','VERIFIED',created FROM dot_requests
                """));
      }
      return null;
    });
    checkpoint(root.resolve("storage.db"));
    assertEquals(history, DotJobFixture.rows(db, "dot_requests"));
    assertEquals(history, DotJobFixture.rows(db, "dot_receipts JOIN dot_requests ON id=request"));
    assertEquals(
        history, DotJobFixture.rows(db, "dot_audit JOIN dot_requests ON dot_requests.id=request"));
  }

  static void cloneSeed(Path seed, Path app) throws IOException {
    var target = Files.createDirectories(app.resolve("data"));
    for (var name : List.of("storage.db", ".dot-cursor-key")) {
      if (Files.exists(seed.resolve(name))) Files.copy(seed.resolve(name), target.resolve(name));
    }
  }

  Map<String, Object> preparePoll() {
    if (pollers > 0) {
      pendingId = create(POLL);
      lifecycleId = create(LIFECYCLE);
    }
    clock.first.set(null);
    if (phase == Phase.AFTER) {
      clock.now = BASE.plusSeconds(2);
      repo.background("precommitted");
    }
    return snapshot();
  }

  private String create(String project) {
    return (String)
        repo.create(project, null, null, app.toString(), PUBLICATION, Duration.ofHours(1))
            .get("request_id");
  }

  Instant currentTime() {
    return clock.now;
  }

  void run(Runnable hosted) throws Exception {
    run(hosted, null);
  }

  void run(Runnable hosted, Runnable backgroundWork) throws Exception {
    var release = new CountDownLatch(1);
    int parties = pollers + (phase == Phase.DURING ? 1 : 0) + (backgroundWork == null ? 0 : 1);
    var ready = new CountDownLatch(parties);
    try (var pool =
        Executors.newFixedThreadPool(
            Math.max(1, parties), Thread.ofPlatform().name("r92-client-", 0).factory())) {
      var tasks = new ArrayList<Future<?>>();
      for (int i = 0; i < pollers; i++) {
        tasks.add(queue(pool, ready, release, this::poll));
      }
      if (phase == Phase.DURING)
        tasks.add(queue(pool, ready, release, () -> repo.background("barrier")));
      if (backgroundWork != null) tasks.add(queue(pool, ready, release, backgroundWork));
      try {
        assertTrue(ready.await(10, TimeUnit.SECONDS), "clients ready");
        if (phase == Phase.DURING) {
          clock.first.set(null);
          clock.now = BASE.plusSeconds(2);
        }
      } catch (InterruptedException | RuntimeException | AssertionError failure) {
        tasks.forEach(task -> task.cancel(true));
        release.countDown();
        throw failure;
      }
      var event = trace.event("workload");
      long start = System.nanoTime();
      release.countDown();
      trace.add("workload.release", start, start, "OK", 1);

      Throwable failure = null;
      try {
        try {
          if (hosted != null) hosted.run();
        } catch (RuntimeException | AssertionError stopped) {
          failure = stopped;
        }
        for (var task : tasks) {
          try {
            task.get(60, TimeUnit.SECONDS);
          } catch (java.util.concurrent.ExecutionException stopped) {
            if (failure == null) failure = stopped;
            else failure.addSuppressed(stopped);
          }
        }
        if (failure instanceof Exception e) throw e;
        if (failure instanceof AssertionError e) throw e;
      } finally {
        trace.add("workload.wall", start, System.nanoTime(), "ENDED", (long) pollers * calls * 3);
        event.commit();
        pool.shutdownNow();
      }
    }
  }

  private static Future<?> queue(
      ExecutorService pool, CountDownLatch ready, CountDownLatch release, Runnable action) {
    return pool.submit(() -> {
      ready.countDown();
      if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("workload barrier");
      action.run();
      return null;
    });
  }

  private void poll() {
    for (int i = 0; i < calls; i++) {
      var page =
          trace.measure(
              "poll.list.match",
              () -> call(clients, "rei_requests_list", Map.of("project_id", POLL, "limit", 1)));
      var rows = (List<?>) page.get("requests");
      assertEquals(1, rows.size());
      assertEquals(pendingId, ((Map<?, ?>) rows.getFirst()).get("request_id"));
      var next =
          trace.measure(
              "poll.list.cursor",
              () ->
                  call(
                      clients,
                      "rei_requests_list",
                      Map.of("project_id", POLL, "limit", 1, "cursor", page.get("next_cursor"))));
      assertEquals(List.of(), next.get("requests"));
      var empty =
          trace.measure(
              "poll.list.empty",
              () -> call(clients, "rei_requests_list", Map.of("project_id", EMPTY, "limit", 1)));
      assertEquals(List.of(), empty.get("requests"));
    }
  }

  void assertHostHidden(String project, String id) {
    var tools = new DotMcpTools(repo, Set.of(project), true);
    var page = call(tools, "rei_requests_list", Map.of("status", "PENDING"));
    assertEquals(List.of(), page.get("requests"));
    String claim = UUID.randomUUID().toString();
    var operations =
        Map.<String, Map<String, Object>>of(
            "rei_request_get", Map.of("request_id", id),
            "rei_request_claim", Map.of("request_id", id, "claim_id", claim),
            "rei_request_result_submit",
                Map.of(
                    "request_id",
                    id,
                    "claim_id",
                    claim,
                    "submission_id",
                    UUID.randomUUID().toString(),
                    "outcome",
                    "COMPLETED",
                    "summary",
                    "Synthetic unauthorized result"));
    operations.forEach((name, input) -> {
      var denied = tools.call(name, input);
      assertTrue(denied.isError(), name);
      var details = (Map<?, ?>) ((Map<?, ?>) denied.structuredContent()).get("error");
      assertEquals("NOT_FOUND", details.get("code"), name);
    });
  }

  Map<String, ?> restorePoll(Path output) throws IOException {
    if (pollers == 0) return Map.of("applicable", false);
    String claim = UUID.randomUUID().toString();
    String submission = UUID.randomUUID().toString();
    trace.measure(
        "poll.claim",
        () ->
            call(
                clients,
                "rei_request_claim",
                Map.of("request_id", lifecycleId, "claim_id", claim)));
    var input =
        Map.<String, Object>of(
            "request_id",
            lifecycleId,
            "claim_id",
            claim,
            "submission_id",
            submission,
            "outcome",
            "COMPLETED",
            "summary",
            "Synthetic report");
    var receipt =
        trace.measure("poll.submit", () -> call(clients, "rei_request_result_submit", input));
    assertEquals(
        receipt,
        trace.measure("poll.replay", () -> call(clients, "rei_request_result_submit", input)));
    String uncertain = create(LIFECYCLE);
    String uncertainClaim = UUID.randomUUID().toString();
    call(clients, "rei_request_claim", Map.of("request_id", uncertain, "claim_id", uncertainClaim));
    // Copy only closed, checkpointed S for this POLL receipt test. HOST has its own evidence.
    checkpoint(app.resolve("data/storage.db"));
    cloneSeed(app.resolve("data"), output);
    Path restored = output.resolve("data/storage.db");
    var sourceHash = sha256(app.resolve("data/storage.db"));
    assertEquals(sourceHash, sha256(restored));
    var current = new TrialClock();
    current.now = clock.now.plus(Duration.ofDays(91));
    assertEquals("ok", sqlite(restored, "PRAGMA integrity_check"));
    var copy = new DotRequestRepository(restored.getParent(), current);
    copy.maintain();
    var tool = new DotMcpTools(copy, Set.of(LIFECYCLE), true);
    assertEquals(receipt, call(tool, "rei_request_result_submit", input));
    var changed = new LinkedHashMap<>(input);
    changed.put("summary", "Different report");
    assertTrue(tool.call("rei_request_result_submit", changed).isError());
    assertEquals(
        1L,
        copy.inspect(c ->
                DotRequestRepository.count(
                    c,
                    "SELECT count(*) FROM dot_receipts WHERE request=? AND result IS NULL",
                    lifecycleId))
            .longValue());
    assertEquals(
        1L,
        copy.inspect(c ->
                DotRequestRepository.count(
                    c,
                    "SELECT count(*) FROM dot_requests WHERE id=? AND status='UNKNOWN' AND claim=?",
                    uncertain,
                    uncertainClaim))
            .longValue());
    assertEquals(
        0L,
        copy.inspect(c ->
                DotRequestRepository.count(
                    c, "SELECT count(*) FROM dot_receipts WHERE request=?", uncertain))
            .longValue());
    return Map.of(
        "integrity",
        "ok",
        "sha256",
        sourceHash,
        "retainedUnknown",
        1,
        "receiptReplay",
        true,
        "changedReceiptRejected",
        true,
        "retainedTombstonesForSentinel",
        1,
        "clock",
        current.instant().toString());
  }

  Map<String, Object> snapshot() {
    var counts = new LinkedHashMap<String, Long>();
    for (String key : COUNTS) {
      counts.put(
          key, repo.inspect(c -> DotRequestRepository.count(c, "SELECT count(*) FROM " + key)));
    }
    long protectedBytes =
        repo.inspect(c ->
            DotRequestRepository.count(
                c,
                """
                SELECT coalesce(sum(size),0) FROM delegation_snapshots
                WHERE id IN (SELECT response FROM delegation_parent_admissions WHERE path='dot')
                """));
    return Map.of(
        "rows",
        counts,
        "clock",
        clock.instant().toString(),
        "files",
        media(app),
        "protectedResponseBytes",
        protectedBytes,
        "firstRetentionTransaction",
        java.util.Objects.toString(clock.first.get(), "NONE"),
        "pageCount",
        sqlite(app.resolve("data/storage.db"), "PRAGMA page_count"),
        "freelistCount",
        sqlite(app.resolve("data/storage.db"), "PRAGMA freelist_count"));
  }

  void assertRetention(int history, int expiry) {
    long old = history * expiry / 100;
    long requests = phase == Phase.BEFORE ? 0 : old / 2;
    long results = phase == Phase.BEFORE ? old / 2 : old;
    assertEquals(
        requests,
        repo.inspect(c ->
                DotRequestRepository.count(
                    c,
                    "SELECT count(*) FROM dot_requests WHERE id GLOB 'r92-history-*' AND"
                        + " publication IS NULL"))
            .longValue());
    assertEquals(
        results,
        repo.inspect(c ->
                DotRequestRepository.count(
                    c,
                    "SELECT count(*) FROM dot_receipts WHERE request GLOB 'r92-history-*' AND"
                        + " result IS NULL"))
            .longValue());
    assertEquals(
        history - requests,
        repo.inspect(c ->
                DotRequestRepository.count(
                    c, "SELECT count(*) FROM dot_audit WHERE request GLOB 'r92-history-*'"))
            .longValue());
  }

  static String sha256(Path file) throws IOException {
    final java.security.MessageDigest digest;
    try {
      digest = java.security.MessageDigest.getInstance("SHA-256");
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    try (var stream = Files.newInputStream(file)) {
      byte[] buffer = new byte[65536];
      for (int read; (read = stream.read(buffer)) != -1; ) digest.update(buffer, 0, read);
    }
    return java.util.HexFormat.of().formatHex(digest.digest());
  }

  static Map<String, Long> media(Path app) {
    var result = new LinkedHashMap<String, Long>();
    try (var files = Files.walk(app)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        String name = file.getFileName().toString();
        if (name.startsWith("storage.db")
            || name.startsWith("dot.db")
            || name.startsWith(".dot-host-")
            || file.startsWith(app.resolve("dot-proof"))) {
          result.put(app.relativize(file).toString().replace('\\', '/'), Files.size(file));
        }
      }
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
    return result;
  }

  static Map<String, Object> sqliteSettings(Path s) {
    var storage = new StorageDatabase(s.getParent());
    return Map.of(
        "reader", storage.read(DotPerformanceFixture::connectionSettings),
        "writer", storage.transaction(DotPerformanceFixture::connectionSettings),
        "jdbcVersion", org.sqlite.SQLiteJDBCLoader.getVersion());
  }

  private static Map<String, String> connectionSettings(java.sql.Connection connection)
      throws java.sql.SQLException {
    var settings = new LinkedHashMap<String, String>();
    try (var statement = connection.createStatement()) {
      try (var rows = statement.executeQuery("SELECT sqlite_version()")) {
        assertTrue(rows.next());
        settings.put("sqlite_version", rows.getString(1));
      }
      for (String pragma :
          List.of(
              "journal_mode",
              "user_version",
              "schema_version",
              "page_size",
              "busy_timeout",
              "synchronous",
              "wal_autocheckpoint",
              "foreign_keys",
              "locking_mode",
              "read_uncommitted")) {
        try (var rows = statement.executeQuery("PRAGMA " + pragma)) {
          assertTrue(rows.next(), pragma);
          settings.put(pragma, rows.getString(1));
        }
      }
    }
    return Map.copyOf(settings);
  }

  private Map<String, String> checkpointSettings = Map.of();

  void observeCheckpointSettings(javax.sql.DataSource source) throws java.sql.SQLException {
    try (var connection = source.getConnection()) {
      checkpointSettings = connectionSettings(connection);
    }
  }

  Map<String, String> checkpointSettings() {
    return checkpointSettings;
  }

  static Map<String, List<String>> queryPlans(Path s) {
    var queries =
        Map.of(
            "poll",
                """
                SELECT id,project,publication,status,created,expires FROM dot_requests
                WHERE project IN (SELECT value FROM json_each('["r92-poll"]')) AND delivery='POLL'
                  AND NOT EXISTS(SELECT 1 FROM dot_members WHERE request=dot_requests.id)
                  AND status='PENDING' AND id>'' AND publication IS NOT NULL AND published=1
                ORDER BY id LIMIT 1
                """,
            "lease",
                "UPDATE dot_requests SET status='UNKNOWN' WHERE status='CLAIMED' AND (lease<=0 OR"
                    + " expires<=0)",
            "pending",
                "UPDATE dot_requests SET status='EXPIRED' WHERE status='PENDING' AND expires<=0",
            "result",
                "UPDATE dot_receipts SET result=NULL WHERE result IS NOT NULL AND received<=0",
            "request",
                """
                UPDATE dot_requests SET publication=NULL,review_note=NULL
                WHERE (publication IS NOT NULL OR review_note IS NOT NULL) AND created<=0
                """,
            "audit", "DELETE FROM dot_audit WHERE created<=0");
    return new StorageDatabase(s.getParent())
        .transaction(connection -> {
          var plans = new LinkedHashMap<String, List<String>>();
          try (var statement = connection.createStatement()) {
            for (var query : queries.entrySet()) {
              var lines = new ArrayList<String>();
              try (var result = statement.executeQuery("EXPLAIN QUERY PLAN " + query.getValue())) {
                while (result.next()) lines.add(result.getString("detail"));
              }
              plans.put(query.getKey(), lines);
            }
          }
          return plans;
        });
  }

  static String sqlite(Path db, String query) {
    try (var connection =
            DriverManager.getConnection("jdbc:sqlite:" + db.toUri().toASCIIString() + "?mode=ro");
        var statement = connection.createStatement();
        var result = statement.executeQuery(query)) {
      assertTrue(result.next());
      return result.getString(1);
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(query, e);
    }
  }

  static void checkpoint(Path db) {
    try (var connection =
            DriverManager.getConnection("jdbc:sqlite:" + db.toUri().toASCIIString() + "?mode=rw");
        var statement = connection.createStatement();
        var result = statement.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
      assertTrue(result.next());
      assertEquals(0, result.getInt(1), "checkpoint was busy");
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException("checkpoint", e);
    }
  }

  DotRequestRepository repository() {
    return repo;
  }

  private Map<String, Object> hosted = Map.of();
  private Map<String, Object> before = Map.of();
  private int partials;
  private boolean reject;
  private int responseChars;
  private int planDelayMs;
  private boolean hostRestore;

  void hostRestore(boolean enabled) {
    hostRestore = enabled;
  }

  boolean hostRestore() {
    return hostRestore;
  }

  static Map<String, Long> checkpointFacts(javax.sql.DataSource source) {
    var client = org.springframework.jdbc.core.simple.JdbcClient.create(source);
    var counts = new LinkedHashMap<String, Long>();
    for (String table :
        List.of(
            "agent_dependencies",
            "agent_dependency_facts",
            "checkpoint_heads",
            "checkpoint_revisions",
            "checkpoint_parent_origins",
            "checkpoint_parent_commands",
            "agent_schedules",
            "agent_schedule_history",
            "agent_schedule_dot_writer")) {
      counts.put(table, client.sql("SELECT count(*) FROM " + table).query(Long.class).single());
    }
    counts.put("schema", client.sql("PRAGMA user_version").query(Long.class).single());
    counts.put("busyTimeoutMs", client.sql("PRAGMA busy_timeout").query(Long.class).single());
    return counts;
  }

  public String fakeText(String base) {
    return base + "x".repeat(responseChars);
  }

  public void fakePlanWait() throws IOException {
    if (planDelayMs == 0) return;
    long begin = System.nanoTime();
    try {
      Thread.sleep(planDelayMs);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException(interrupted);
    } finally {
      trace.add("fake.plan.wait", begin, System.nanoTime(), "WAIT", 1);
    }
  }

  private boolean dot = true;
  private Background background;
  private final CountDownLatch schedulerDone = new CountDownLatch(1);

  @FunctionalInterface
  public interface Background {
    PreparedBackground prepare(BackgroundContext context) throws Exception;
  }

  public record PreparedBackground(Runnable work, AutoCloseable resources)
      implements AutoCloseable {
    @Override
    public void close() throws Exception {
      resources.close();
    }
  }

  public final class BackgroundContext {
    public final StorageDatabase storage;
    public final org.springframework.jdbc.datasource.DriverManagerDataSource checkpoints;
    public final dev.mikoto2000.rei.storage.ParentBoot boot;

    BackgroundContext(
        StorageDatabase storage,
        org.springframework.jdbc.datasource.DriverManagerDataSource checkpoints,
        dev.mikoto2000.rei.storage.ParentBoot boot) {
      this.storage = storage;
      this.checkpoints = checkpoints;
      this.boot = boot;
    }

    public void stage(String stage, java.util.concurrent.Callable<Void> work) {
      trace.run(
          "background." + stage,
          () -> {
            try {
              work.call();
            } catch (RuntimeException failure) {
              throw failure;
            } catch (Exception failure) {
              throw new IllegalStateException(failure);
            }
          });
    }

    public void schedulerReady() {
      schedulerDone.countDown();
    }
  }

  public boolean sharedBackgroundPolicy() {
    return Boolean.getBoolean("rei.dot.sharedBackgroundPolicy");
  }

  public boolean backgroundRequested() {
    return backgroundRequested;
  }

  private boolean backgroundRequested;

  public void setBackground(Background background) {
    this.background = background;
  }

  void backgroundMode(boolean dot) {
    backgroundRequested = true;
    this.dot = dot;
  }

  boolean hostsDot() {
    return dot;
  }

  void awaitScheduler() {
    if (background == null) return;
    trace.run(
        "host.background.schedulerGate",
        () -> {
          try {
            assertTrue(schedulerDone.await(45, TimeUnit.SECONDS), "background scheduler");
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
          }
        });
  }

  PreparedBackground prepareBackground(
      StorageDatabase storage,
      org.springframework.jdbc.datasource.DriverManagerDataSource checkpoints,
      dev.mikoto2000.rei.storage.ParentBoot boot)
      throws Exception {
    return background == null
        ? null
        : background.prepare(new BackgroundContext(storage, checkpoints, boot));
  }

  void variant(int partials, boolean reject, int responseChars, int planDelayMs) {
    this.partials = partials;
    this.reject = reject;
    this.responseChars = responseChars;
    this.planDelayMs = planDelayMs;
  }

  public void host(
      Path root,
      StorageDatabase storage,
      dev.mikoto2000.rei.core.chat.AgentRunContext owner,
      java.util.function.Function<
              dev.mikoto2000.rei.storage.ParentBoot,
              dev.mikoto2000.rei.toolcontract.ParentCommands.Member>
          select,
      java.util.function.IntSupplier calls,
      boolean external)
      throws Exception {
    before = preparePoll();
    hosted =
        DotJobFixture.performance(
            root, storage, owner, select, calls, external, this, trace, partials, reject);
  }

  Map<String, Object> before() {
    return before;
  }

  Map<String, Object> hosted() {
    return hosted;
  }

  private static Map<?, ?> call(DotMcpTools tools, String name, Map<String, Object> input) {
    CallToolResult response = tools.call(name, input);
    assertFalse(response.isError(), () -> String.valueOf(response.structuredContent()));
    return (Map<?, ?>) response.structuredContent();
  }
}
