package dev.mikoto2000.rei.temporal;

import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.CredentialRedactor;
import dev.mikoto2000.rei.event.DependencyStatusPayload;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 時刻と期間の解釈に必要な保存されるエージェント実行予定の管理を扱う。
 *
 * <p>Persistent bounded continuations. A claimed action is never automatically retried after
 * uncertain execution.
 */
@Component
public class PersistentAgentScheduler
    implements AgentScheduler, dev.mikoto2000.rei.secretary.SecretaryContext {
  @Override
  public List<dev.mikoto2000.rei.secretary.SecretaryContext.Item> context(
      String project, java.time.LocalDate date, java.time.ZoneId zone) {
    return list(project).stream()
        .filter(entry -> entry.task().executeAt().atZone(zone).toLocalDate().equals(date))
        .map(entry ->
            new dev.mikoto2000.rei.secretary.SecretaryContext.Item(
                "scheduler",
                entry.task().id(),
                entry.task().action(),
                entry.status(),
                "scheduled; execution success does not verify the whole work",
                dev.mikoto2000.rei.secretary.SecretaryContext.Reliability.FACT,
                java.util.List.of(),
                new dev.mikoto2000.rei.secretary.SecretaryContext.Observation(
                    "scheduler:" + entry.task().id(),
                    null,
                    entry.status().equals("CANCELLED")
                        ? "CANCELLED"
                        : java.util.Set.of("PENDING", "SCHEDULED").contains(entry.status())
                            ? "PENDING"
                            : entry.status().equals("RUNNING")
                                ? "IN_PROGRESS"
                                : entry.status().equals("WAITING_EVENT") ? "WAITING" : "UNKNOWN",
                    !java.util.Set.of("COMPLETED", "FAILED", "UNKNOWN").contains(entry.status()),
                    null,
                    entry.task().executeAt().atZone(zone).toLocalDate(),
                    "SCHEDULE")))
        .toList();
  }

  /**
   * 時刻と期間の解釈で受け渡す項目を表す。
   *
   * @param task タスク
   * @param projectId 所属プロジェクトの識別子
   * @param projectRoot 作業対象のルートディレクトリ
   * @param status 状態
   * @param runId 実行の識別子
   * @param outcome 最終結果
   */
  public record Entry(
      ScheduledAgentTask task,
      String projectId,
      String projectRoot,
      String status,
      String runId,
      String outcome) {}

  /**
   * 時刻と期間の解釈で受け渡す履歴を表す。
   *
   * @param status 状態
   * @param timestamp 記録日時
   * @param detail 詳細
   */
  public record History(String status, Instant timestamp, String detail) {}

  final ScheduleReceipts receipts;
  private volatile ScheduleDelegations managed;

  private volatile java.util.function.Consumer<Entry> revocation;

  /** Local invalidation only. The observer must not acquire a Host lock or access a database. */
  public synchronized void observeCancellation(java.util.function.Consumer<Entry> observer) {
    if (revocation != null) throw new IllegalStateException("Timer revocation already installed");
    revocation = java.util.Objects.requireNonNull(observer);
  }

  static boolean outsideRun() {
    return AgentRunScope.current() == null;
  }

  static <T> T inRun(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner, java.util.function.Supplier<T> work) {
    if (!(owner instanceof dev.mikoto2000.rei.core.chat.AgentRunContext run))
      throw new IllegalArgumentException("Expected a trusted scheduler run");
    try (var scope = AgentRunScope.open(run)) {
      return work.get();
    }
  }

  ScheduleDelegations managedService() {
    return managed;
  }

  synchronized void install(ScheduleDelegations selected) {
    if (managed != null) throw new IllegalStateException("Schedule Host already installed");
    managed = selected;
  }

  void dispatchManaged(Entry claim, Runnable done) {
    var selected = managed;
    if (selected == null) {
      history(claim.task().id(), "UNVERIFIED", "Host unavailable");
      done.run();
    } else selected.dispatch(claim, done);
  }

  /** データベースへのアクセス。 */
  private final JdbcClient db;

  /** 期限や記録日時の判定に使う時刻の取得元。 */
  private final Clock clock;

  /** 一連の更新。 */
  private final TransactionTemplate transaction;

  /** イベント続きの取得位置一覧。 */
  private dev.mikoto2000.rei.storage.SqliteEventCursorStore eventCursors;

  /** 保存対象データ一覧。 */
  private java.util.function.BiConsumer<String, String> protectScheduleSignal;

  /** 時刻と期間の解釈で使用するイベント続きの取得位置保存先を設定する。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setEventCursorStore(dev.mikoto2000.rei.storage.SqliteEventCursorStore cursors) {
    eventCursors = cursors;
  }

  /** 時刻と期間の解釈で使用する保存対象データ一覧を設定する。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setStorageObjects(dev.mikoto2000.rei.storage.StorageObjectRegistry objects) {
    protectScheduleSignal =
        objects == null ? null : (id, owner) -> objects.addReference(id, "SCHEDULE_SIGNAL", owner);
  }

  /** 指定された値や利用先を使って、PersistentAgentSchedulerを初期化する。 */
  public PersistentAgentScheduler(
      @Qualifier("memoryConsolidationDataSource") DataSource source, Clock clock) {
    db = ScheduleWriter.client(source);
    this.clock = clock;
    transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    db.sql(
            "CREATE TABLE IF NOT EXISTS agent_schedules(id TEXT PRIMARY KEY,created INTEGER NOT NULL,due INTEGER NOT NULL,action TEXT NOT NULL,session TEXT NOT NULL,project TEXT NOT NULL,root TEXT NOT NULL,status TEXT NOT NULL,run TEXT,outcome TEXT NOT NULL DEFAULT '')")
        .update();
    db.sql("CREATE INDEX IF NOT EXISTS agent_schedules_due ON agent_schedules(status,due)")
        .update();
    if (!db.sql("PRAGMA table_info(agent_schedules)")
        .query((rs, n) -> rs.getString("name"))
        .list()
        .contains("creator_run"))
      db.sql("ALTER TABLE agent_schedules ADD COLUMN creator_run TEXT").update();
    db.sql(
            "CREATE UNIQUE INDEX IF NOT EXISTS agent_schedules_session_running ON agent_schedules(project,session) WHERE status='RUNNING'")
        .update();
    db.sql(
            "CREATE TABLE IF NOT EXISTS agent_schedule_events(id TEXT PRIMARY KEY,source_run TEXT NOT NULL,type TEXT NOT NULL,expires INTEGER NOT NULL,activated INTEGER,matched_event TEXT)")
        .update();
    db.sql(
            "CREATE INDEX IF NOT EXISTS agent_schedule_events_source ON agent_schedule_events(source_run,type)")
        .update();
    db.sql(
            "CREATE TABLE IF NOT EXISTS agent_schedule_event_cursors(project TEXT PRIMARY KEY,offset INTEGER NOT NULL,discard INTEGER NOT NULL,generation INTEGER NOT NULL)")
        .update();
    db.sql(
            "CREATE TABLE IF NOT EXISTS agent_schedule_crons(id TEXT PRIMARY KEY,expression TEXT NOT NULL,zone TEXT NOT NULL,remaining INTEGER NOT NULL)")
        .update();
    db.sql(
            "CREATE TABLE IF NOT EXISTS agent_schedule_intervals(id TEXT PRIMARY KEY,interval_ms INTEGER NOT NULL,remaining INTEGER NOT NULL)")
        .update();
    db.sql(
            "CREATE TABLE IF NOT EXISTS agent_schedule_history(sequence INTEGER PRIMARY KEY AUTOINCREMENT,id TEXT NOT NULL,status TEXT NOT NULL,timestamp INTEGER NOT NULL,detail TEXT NOT NULL)")
        .update();
    receipts = new ScheduleReceipts(source, db, transaction, clock);
  }

  /** 行。 */
  static final RowMapper<Entry> ROW =
      (rs, n) ->
          new Entry(
              new ScheduledAgentTask(
                  rs.getString("id"),
                  Instant.ofEpochMilli(rs.getLong("created")),
                  Instant.ofEpochMilli(rs.getLong("due")),
                  rs.getString("action"),
                  rs.getString("session")),
              rs.getString("project"),
              rs.getString("root"),
              rs.getString("status"),
              rs.getString("run"),
              rs.getString("outcome"));

  /** 指定された時刻や条件で実行できるよう、変更後を予約する。 */
  @Override
  public ScheduledAgentTask scheduleAfter(Duration duration, String action, String conversationId) {
    if (duration == null || duration.isNegative() || duration.compareTo(Duration.ofDays(366)) > 0)
      throw new IllegalArgumentException("Duration must be 0..366 days");
    Instant createdAt = clock.instant();
    return scheduleAt(createdAt.plus(duration), action, conversationId, createdAt);
  }

  /** 指定された時刻や条件で実行できるよう、日時を予約する。 */
  @Override
  public ScheduledAgentTask scheduleAt(Instant executeAt, String action, String conversationId) {
    return scheduleAt(executeAt, action, conversationId, clock.instant());
  }

  /** 相対時間の計算、検証、作成日時には同じ基準時刻を使う。 */
  private ScheduledAgentTask scheduleAt(
      Instant executeAt, String action, String conversationId, Instant createdAt) {
    var owner = AgentRunScope.current();
    if (owner == null
        || owner.projectId() == null
        || owner.projectId().isBlank()
        || !owner.conversationId().equals(conversationId))
      throw new IllegalArgumentException(
          "Schedule requires the current owning project and exact conversationId");
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (action == null || action.isBlank() || action.length() > 4096)
      throw new IllegalArgumentException("Action must contain 1..4096 characters");
    if (executeAt == null
        || executeAt.isBefore(createdAt)
        || executeAt.isAfter(createdAt.plus(Duration.ofDays(366))))
      throw new IllegalArgumentException("Execute time must be now..366 days in the future");
    var task =
        new ScheduledAgentTask(
            (receipts.registering.isBound() ? "timer-managed-" : "timer-") + UUID.randomUUID(),
            createdAt,
            executeAt,
            action,
            conversationId);
    transaction.executeWithoutResult(status -> {
      int count =
          db.sql(
                  "INSERT INTO agent_schedules(id,created,due,action,session,project,root,status) SELECT ?,?,?,?,?,?,?,'PENDING' WHERE (SELECT COUNT(*) FROM agent_schedules WHERE project=? AND status IN ('PENDING','SCHEDULED','RUNNING','WAITING_EVENT','ARMED'))<256")
              .params(
                  task.id(),
                  task.createdAt().toEpochMilli(),
                  executeAt.toEpochMilli(),
                  action,
                  conversationId,
                  owner.projectId(),
                  owner.projectRoot().toString(),
                  owner.projectId())
              .update();
      if (count != 1) throw new IllegalStateException("Project schedule limit reached (256)");
      db.sql("UPDATE agent_schedules SET creator_run=? WHERE project=? AND id=?")
          .params(owner.runId(), owner.projectId(), task.id())
          .update();
      history(task.id(), "PENDING", "");
    });
    return task;
  }

  /**
   * 時刻と期間の解釈で受け渡す実行間隔を表す。
   *
   * @param interval 実行間隔
   * @param remaining 残量
   */
  public record Interval(Duration interval, int remaining) {}

  /** 時刻と期間の解釈で用いる実行間隔を返す。 */
  public Optional<Interval> interval(String project, String id) {
    get(project, id);
    return db.sql("SELECT interval_ms,remaining FROM agent_schedule_intervals WHERE id=?")
        .param(id)
        .query((rs, n) -> new Interval(Duration.ofMillis(rs.getLong(1)), rs.getInt(2)))
        .optional();
  }

  /**
   * 指定された時刻や条件で実行できるよう、実行間隔を予約する。
   *
   * <p>Bounded repeat; successful occurrences coalesce missed time from completion.
   */
  public ScheduledAgentTask scheduleInterval(
      Duration interval, int occurrences, String action, String conversationId) {
    if (interval == null
        || interval.compareTo(Duration.ofMinutes(1)) < 0
        || interval.compareTo(Duration.ofDays(366)) > 0)
      throw new IllegalArgumentException("Interval must be 1 minute..366 days");
    if (occurrences < 2 || occurrences > 100)
      throw new IllegalArgumentException("Occurrences must be 2..100");
    return transaction.execute(status -> {
      var task = scheduleAfter(interval, action, conversationId);
      db.sql("INSERT INTO agent_schedule_intervals(id,interval_ms,remaining) VALUES(?,?,?)")
          .params(task.id(), interval.toMillis(), occurrences)
          .update();
      return task;
    });
  }

  /**
   * 時刻と期間の解釈で受け渡す定期実行条件を表す。
   *
   * @param expression 条件式
   * @param zone タイムゾーン
   * @param remaining 残量
   */
  public record Cron(String expression, String zone, int remaining) {}

  /** 時刻と期間の解釈で用いる定期実行条件を返す。 */
  public Optional<Cron> cron(String project, String id) {
    get(project, id);
    return db.sql("SELECT expression,zone,remaining FROM agent_schedule_crons WHERE id=?")
        .param(id)
        .query((rs, n) -> new Cron(rs.getString(1), rs.getString(2), rs.getInt(3)))
        .optional();
  }

  /**
   * 指定された時刻や条件で実行できるよう、定期実行条件を予約する。
   *
   * <p>Six-field cron at minute granularity; wall clock evaluated in the explicit zone.
   */
  public ScheduledAgentTask scheduleCron(
      String expression, String zone, int occurrences, String action, String conversationId) {
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (expression == null || expression.length() > 256 || !expression.trim().matches("0\\s+.*"))
      throw new IllegalArgumentException("Cron must have six fields and seconds fixed to 0");
    if (zone == null || zone.length() > 128)
      throw new IllegalArgumentException("Explicit time zone is required");
    if (occurrences < 2 || occurrences > 100)
      throw new IllegalArgumentException("Occurrences must be 2..100");
    final Instant due;
    try {
      due = nextCron(expression, zone, clock.instant());
    } catch (java.time.DateTimeException error) {
      throw new IllegalArgumentException("Invalid cron time zone", error);
    }
    if (due == null) throw new IllegalArgumentException("Cron has no future occurrence");
    return transaction.execute(status -> {
      var task = scheduleAt(due, action, conversationId);
      db.sql("INSERT INTO agent_schedule_crons(id,expression,zone,remaining) VALUES(?,?,?,?)")
          .params(task.id(), expression.trim(), zone, occurrences)
          .update();
      return task;
    });
  }

  /** 時刻と期間の解釈で用いる次定期実行条件を返す。 */
  private static Instant nextCron(String expression, String zone, Instant after) {
    var next =
        org.springframework.scheduling.support.CronExpression.parse(expression)
            .next(after.atZone(ZoneId.of(zone)));
    return next == null ? null : next.toInstant();
  }

  /** 指定された時刻や条件で実行できるよう、次を予約する。 */
  private void scheduleNext(String id, Instant due, String reason) {
    if (ScheduleReceipts.managed(id) && receipts.cancelled(id)) return;
    db.sql("UPDATE agent_schedules SET status='SCHEDULED',due=?,run=NULL WHERE id=?")
        .params(due.toEpochMilli(), id)
        .update();
    if (ScheduleReceipts.managed(id)) receipts.advance(id, due);
    history(id, "SCHEDULED", reason);
  }

  /** 終端イベント一覧。 */
  private static final Set<AgentEventType> TERMINAL_EVENTS =
      Set.of(
          AgentEventType.GITHUB_PR_UPDATED,
          AgentEventType.GITHUB_PR_MERGED,
          AgentEventType.GITHUB_REVIEW_SUBMITTED,
          AgentEventType.GITHUB_CI_FAILED,
          AgentEventType.GITHUB_WORKFLOW_COMPLETED,
          AgentEventType.AGENT_RUN_COMPLETED,
          AgentEventType.AGENT_RUN_FAILED,
          AgentEventType.AGENT_RUN_CANCELLED,
          AgentEventType.EXECUTION_COMPLETED,
          AgentEventType.EXECUTION_FAILED,
          AgentEventType.EXECUTION_CANCELLED,
          AgentEventType.DEPENDENCY_COMPLETED,
          AgentEventType.DEPENDENCY_FAILED,
          AgentEventType.DEPENDENCY_CANCELLED);

  /**
   * 時刻と期間の解釈で受け渡すイベント実行条件を表す。
   *
   * @param sourceRunId 取得元実行の識別子
   * @param type 種別
   * @param expiresAt 有効期限
   * @param activatedAt activated日時
   * @param matchedEventId 一致したイベントの識別子
   */
  public record EventTrigger(
      String sourceRunId,
      AgentEventType type,
      Instant expiresAt,
      Long activatedAt,
      String matchedEventId) {}

  /** 時刻と期間の解釈で用いるイベント実行条件を返す。 */
  public Optional<EventTrigger> eventTrigger(String project, String id) {
    get(project, id);
    return db.sql("SELECT * FROM agent_schedule_events WHERE id=?")
        .param(id)
        .query((rs, n) -> {
          long activated = rs.getLong("activated");
          boolean absent = rs.wasNull();
          return new EventTrigger(
              rs.getString("source_run"),
              AgentEventType.valueOf(rs.getString("type")),
              Instant.ofEpochMilli(rs.getLong("expires")),
              absent ? null : activated,
              rs.getString("matched_event"));
        })
        .optional();
  }

  /** 指定された時刻や条件で実行できるよう、通知時イベントを予約する。 */
  public ScheduledAgentTask scheduleOnEvent(
      String sourceRun,
      AgentEventType type,
      Duration expiresAfter,
      String action,
      String conversationId) {
    if (sourceRun == null
        || sourceRun.isBlank()
        || sourceRun.length() > 128
        || type == null
        || !TERMINAL_EVENTS.contains(type))
      throw new IllegalArgumentException(
          "An exact source Run ID and supported terminal event are required");
    if (expiresAfter == null
        || expiresAfter.compareTo(Duration.ofSeconds(1)) < 0
        || expiresAfter.compareTo(Duration.ofDays(366)) > 0)
      throw new IllegalArgumentException("Event wait expiry must be 1 second..366 days");
    return transaction.execute(status -> {
      var task = scheduleAfter(expiresAfter, action, conversationId);
      db.sql("INSERT INTO agent_schedule_events(id,source_run,type,expires) VALUES(?,?,?,?)")
          .params(task.id(), sourceRun, type.name(), task.executeAt().toEpochMilli())
          .update();
      return task;
    });
  }

  /**
   * 時刻と期間の解釈で用いるイベント取得元を返す。
   *
   * <p>Event facts make an activated wait due; no model or external action executes here.
   */
  private static String eventSource(AgentEvent event) {
    if (event.type().name().startsWith("GITHUB_")) {
      if (!(event.payload() instanceof dev.mikoto2000.rei.event.GitHubLifecyclePayload payload)
          || payload.sourceId() == null
          || payload.fact() == null
          || !payload.sourceId().equals(payload.fact().sourceId())
          || !payload.sourceId().equals(event.correlationId())
          || event.runId() != null
          || !("GITHUB_" + payload.fact().type()).equals(event.type().name())) return null;
      return payload.sourceId();
    }
    String state =
        switch (event.type()) {
          case DEPENDENCY_COMPLETED -> "COMPLETED";
          case DEPENDENCY_FAILED -> "FAILED";
          case DEPENDENCY_CANCELLED -> "CANCELLED";
          default -> null;
        };
    if (state == null) return event.runId();
    if (!(event.payload() instanceof DependencyStatusPayload dependency)
        || !state.equals(dependency.state())
        || dependency.revision() < 0
        || dependency.dependencyId() == null
        || !dependency.dependencyId().equals(event.correlationId())) return null;
    return dependency.dependencyId();
  }

  /** 時刻と期間の解釈に関する通知イベントを処理する。 */
  public void signalEvent(AgentEvent event) {
    signalExternalEvent(event, null);
  }

  /** 時刻と期間の解釈に関する通知外部イベントを処理する。 */
  public void signalExternalEvent(AgentEvent event, java.nio.file.Path root) {
    if (event == null
        || !TERMINAL_EVENTS.contains(event.type())
        || event.projectId() == null
        || event.sessionId() == null
        || event.id().length() > 128
        || event.timestamp().isAfter(clock.instant())) return;
    String source = eventSource(event);
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (source == null || source.length() > 128) return;
    // Protect a fact before another DB can publish a durable pointer to it.
    if (protectScheduleSignal != null)
      protectScheduleSignal.accept(
          "event:"
              + dev.mikoto2000.rei.event.SqliteProjectAgentEventStore.scope(event.projectId())
              + ":"
              + event.id(),
          event.projectId() + ":" + source + ":" + event.id());
    transaction.executeWithoutResult(status -> {
      var entries =
          db.sql(
                  "UPDATE agent_schedules SET status='SCHEDULED',due=? WHERE project=? AND session=? AND (? IS NULL OR root=?) AND status='WAITING_EVENT' AND id IN (SELECT id FROM agent_schedule_events WHERE source_run=? AND type=? AND activated<=? AND expires>? AND expires>=?) RETURNING *")
              .params(
                  clock.millis(),
                  event.projectId(),
                  event.sessionId(),
                  root == null ? null : root.toString(),
                  root == null ? null : root.toString(),
                  source,
                  event.type().name(),
                  event.timestamp().toEpochMilli(),
                  clock.millis(),
                  event.timestamp().toEpochMilli())
              .query(ROW)
              .list();
      for (var entry : entries) {
        db.sql("UPDATE agent_schedule_events SET matched_event=? WHERE id=?")
            .params(event.id(), entry.task().id())
            .update();
        history(entry.task().id(), "SCHEDULED", "event:" + event.id());
      }
    });
  }

  /** 時刻と期間の解釈に関するexpireイベント待機一覧を処理する。 */
  public void expireEventWaits() {
    try {
      // A zero-row UPDATE still takes SQLite's writer lock. Read outside the write transaction.
      if (!db.sql(
              "SELECT EXISTS(SELECT 1 FROM agent_schedules WHERE status='WAITING_EVENT' AND due<=?)")
          .param(clock.millis())
          .query(Boolean.class)
          .single()) return;
      transaction.executeWithoutResult(status -> {
        var expired =
            db.sql(
                    "UPDATE agent_schedules SET status='FAILED',outcome='event_wait_expired' WHERE id IN (SELECT id FROM agent_schedules WHERE status='WAITING_EVENT' AND due<=? ORDER BY due,id LIMIT 256) RETURNING *")
                .param(clock.millis())
                .query(ROW)
                .list();
        expired.forEach(entry -> history(entry.task().id(), "FAILED", "event_wait_expired"));
      });
    } catch (org.springframework.dao.DataAccessException unavailable) {
      if (!databaseBusy(unavailable)) throw unavailable;
      // Failed writes roll back with their history; failed preflights have no effects. Retry next
      // tick.
      org.slf4j.LoggerFactory.getLogger(getClass())
          .debug("Schedule expiry deferred: sqlite_busy; retry on the next scheduler check");
    }
  }

  static boolean databaseBusy(Throwable failure) {
    var visited =
        java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
    for (int depth = 0;
        failure != null && depth < 16 && visited.add(failure);
        depth++, failure = failure.getCause()) {
      if (failure instanceof java.sql.SQLException sql
          && ((sql.getErrorCode() & 255) == 5 || (sql.getErrorCode() & 255) == 6)) return true;
    }
    return false;
  }

  /**
   * 時刻と期間の解釈で受け渡す再送続きの取得位置を表す。
   *
   * @param offset 開始位置
   * @param discardingLine discarding行
   * @param generation 生成
   */
  public record ReplayCursor(long offset, boolean discardingLine, long generation) {}

  /** 時刻と期間の解釈で用いる再送続きの取得位置を返す。 */
  ReplayCursor replayCursor(String project) {
    if (eventCursors != null) {
      var cursor = eventCursors.get(project);
      return new ReplayCursor(cursor.sequence(), false, cursor.generation());
    }
    return db.sql("SELECT * FROM agent_schedule_event_cursors WHERE project=?")
        .param(project)
        .query((rs, n) ->
            new ReplayCursor(
                rs.getLong("offset"), rs.getInt("discard") != 0, rs.getLong("generation")))
        .single();
  }

  /** 後から参照できるよう、再送続きの取得位置を保存する。 */
  void saveReplayCursor(String project, ReplayCursor expected, long offset, boolean discard) {
    if (eventCursors != null) {
      if (discard)
        throw new IllegalArgumentException("SQLite cursors do not discard partial lines");
      eventCursors.compareAndSet(
          project,
          new dev.mikoto2000.rei.storage.SqliteEventCursorStore.Cursor(
              expected.offset(), expected.generation()),
          offset);
      return;
    }
    db.sql(
            "UPDATE agent_schedule_event_cursors SET offset=?,discard=? WHERE project=? AND offset=? AND generation=?")
        .params(offset, discard ? 1 : 0, project, expected.offset(), expected.generation())
        .update();
  }

  /** 時刻と期間の解釈で用いる待機中イベントプロジェクト一覧を返す。 */
  List<String> waitingEventProjects(String after) {
    return db.sql(
            "SELECT DISTINCT project FROM agent_schedules WHERE status='WAITING_EVENT' AND project>? ORDER BY project LIMIT 8")
        .param(after)
        .query(String.class)
        .list();
  }

  /** 条件に合う対象を一覧にして、呼び出し元が参照できるようにする。 */
  @Override
  public List<ScheduledAgentTask> list() {
    var owner = AgentRunScope.current();
    if (owner == null || owner.projectId() == null)
      throw new IllegalArgumentException("Owning project is required");
    return db
        .sql(
            "SELECT * FROM agent_schedules WHERE id NOT GLOB 'timer-managed-*' AND project=? AND session=? AND status IN ('PENDING','SCHEDULED','RUNNING','WAITING_EVENT','ARMED') ORDER BY due,id LIMIT 256")
        .params(owner.projectId(), owner.conversationId())
        .query(ROW)
        .list()
        .stream()
        .map(Entry::task)
        .toList();
  }

  /** 条件に合う対象を一覧にして、呼び出し元が参照できるようにする。 */
  public List<Entry> list(String project) {
    return db.sql(
            "SELECT * FROM agent_schedules WHERE id NOT GLOB 'timer-managed-*' AND project=? ORDER BY created DESC,id LIMIT 256")
        .param(project)
        .query(ROW)
        .list();
  }

  /** 時刻と期間の解釈で用いるタスクページを返す。 */
  public List<Entry> taskPage(
      String project, String root, String session, String after, int limit) {
    if (limit < 1 || limit > 101)
      throw new IllegalArgumentException("Invalid projection page limit");
    return db.sql(
            "SELECT * FROM agent_schedules WHERE id NOT GLOB 'timer-managed-*' AND project=:project AND root=:root AND (:session IS NULL OR session=:session) AND id>:after ORDER BY id LIMIT :limit")
        .param("project", project)
        .param("root", root)
        .param("session", session)
        .param("after", after)
        .param("limit", limit)
        .query(ROW)
        .list();
  }

  /** 時刻と期間の解釈で用いる作成別実行を返す。 */
  public List<Entry> createdByRun(String project, String root, String session, String run) {
    return db.sql(
            "SELECT * FROM agent_schedules WHERE id NOT GLOB 'timer-managed-*' AND project=:project AND root=:root AND session=:session AND creator_run=:run ORDER BY id LIMIT 101")
        .param("project", project)
        .param("root", root)
        .param("session", session)
        .param("run", run)
        .query(ROW)
        .list();
  }

  /** 時刻と期間の解釈で用いるタスク起点を返す。 */
  public Optional<Entry> taskOrigin(String project, String root, String session, String run) {
    return db.sql(
            "SELECT * FROM agent_schedules WHERE id NOT GLOB 'timer-managed-*' AND project=:project AND root=:root AND session=:session AND (run=:run OR id IN (SELECT id FROM agent_schedule_history WHERE status='RUNNING' AND detail=:run)) ORDER BY id LIMIT 1")
        .param("project", project)
        .param("root", root)
        .param("session", session)
        .param("run", run)
        .query(ROW)
        .optional();
  }

  /** 時刻と期間の解釈で用いるcreator実行を返す。 */
  public String creatorRun(String project, String id) {
    get(project, id);
    return db.sql("SELECT creator_run FROM agent_schedules WHERE project=? AND id=?")
        .params(project, id)
        .query(String.class)
        .optional()
        .orElse(null);
  }

  /** 指定された対象の情報を、呼び出し元が参照できる形で返す。 */
  public Entry get(String project, String id) {
    if (receipts.internal.isBound()) return receipts.entry(project, id);
    return db.sql(
            "SELECT * FROM agent_schedules WHERE id NOT GLOB 'timer-managed-*' AND project=? AND id=?")
        .params(project, id)
        .query(ROW)
        .optional()
        .orElseThrow(() -> new IllegalArgumentException("Schedule not found in this project"));
  }

  /**
   * 時刻と期間の解釈に関するactivateを処理する。
   *
   * <p>Human-facing control only; no Tool exposes activation.
   */
  public void activate(String project, String id) {
    // Rewind before activation publishes WAITING_EVENT. A failed activation may
    // cause extra idempotent replay, but cannot skip a newly activated wait.
    if (eventCursors != null) {
      var trigger = eventTrigger(project, id);
      if (trigger.isPresent()
          && trigger.get().expiresAt().isAfter(clock.instant())
          && get(project, id).status().equals("PENDING")) eventCursors.reset(project);
    }
    transaction.executeWithoutResult(status -> {
      var trigger = eventTrigger(project, id);
      if (trigger.isEmpty()) {
        transition(project, id, "PENDING", "SCHEDULED");
        return;
      }
      if (!trigger.get().expiresAt().isAfter(clock.instant()))
        throw new IllegalStateException("Event wait already expired");
      transition(project, id, "PENDING", "WAITING_EVENT");
      db.sql("UPDATE agent_schedule_events SET activated=? WHERE id=?")
          .params(clock.millis(), id)
          .update();
      if (eventCursors == null)
        db.sql(
                "INSERT INTO agent_schedule_event_cursors(project,offset,discard,generation) VALUES(?,0,0,0) ON CONFLICT(project) DO UPDATE SET offset=0,discard=0,generation=generation+1")
            .param(project)
            .update();
    });
  }

  /** 対象の実行をキャンセルする。 */
  @Override
  public void cancel(String id) {
    if (id == null || id.isBlank()) throw new IllegalArgumentException("timerId is required");
    var owner = AgentRunScope.current();
    if (owner == null || owner.projectId() == null)
      throw new IllegalArgumentException("Owning project is required");
    transaction.executeWithoutResult(status -> {
      var entry = get(owner.projectId(), id);
      if (!Objects.equals(entry.task().conversationId(), owner.conversationId())
          || !Objects.equals(entry.projectRoot(), owner.projectRoot().toString()))
        throw new IllegalArgumentException("Schedule not found in this Project/Session");
      cancel(owner.projectId(), id);
    });
  }

  /** 対象の実行をキャンセルする。 */
  public void cancel(String project, String id) {
    cancel(project, id, (Long) null);
  }

  /** 対象の実行をキャンセルする。 */
  public void cancel(String project, String id, long expectedRevision) {
    cancel(project, id, Long.valueOf(expectedRevision));
  }

  /** 対象の実行をキャンセルする。 */
  private void cancel(String project, String id, Long expectedRevision) {
    transaction.executeWithoutResult(status -> {
      var entry = get(project, id);
      if (db.sql(
                  "UPDATE agent_schedules SET status='CANCELLED' WHERE project=:project AND id=:id AND status IN ('PENDING','SCHEDULED','WAITING_EVENT') AND (:revision IS NULL OR (SELECT COUNT(*) FROM agent_schedule_history WHERE id=:id)=:revision)")
              .param("project", project)
              .param("id", id)
              .param("revision", expectedRevision)
              .update()
          != 1) {
        if (expectedRevision != null)
          throw new dev.mikoto2000.rei.application.state.OperationConflictException();
        throw new IllegalStateException(
            "Only unclaimed schedules can be cancelled; stop a running Run separately");
      }
      history(id, "CANCELLED", "");
      var observer = revocation;
      if (observer != null) observer.accept(entry);
    });
  }

  /** 時刻と期間の解釈に関する状態の遷移を処理する。 */
  void transition(String project, String id, String from, String to) {
    transaction.executeWithoutResult(status -> {
      get(project, id);
      if (db.sql("UPDATE agent_schedules SET status=? WHERE project=? AND id=? AND status=?")
              .params(to, project, id, from)
              .update()
          != 1) throw new IllegalStateException("Schedule already activated or terminal");
      history(id, to, "");
    });
  }

  /** 対象を処理する担当を決めるため、期限の利用権を確保する。 */
  public Optional<Entry> claimDue() {
    expireEventWaits();
    boolean selected = managed != null && managed.available();
    if (!db.sql(
            "SELECT EXISTS(SELECT 1 FROM agent_schedules candidate WHERE (candidate.status='SCHEDULED' AND candidate.id NOT GLOB 'timer-managed-*' OR candidate.status='ARMED' AND candidate.id GLOB 'timer-managed-*' AND (?=1 OR NOT EXISTS(SELECT 1 FROM agent_schedule_bindings b WHERE b.id=candidate.id))) AND candidate.due<=? AND NOT EXISTS(SELECT 1 FROM agent_schedules active WHERE active.project=candidate.project AND active.session=candidate.session AND active.status='RUNNING'))")
        .params(selected, clock.millis())
        .query(Boolean.class)
        .single()) return Optional.empty();
    return transaction.execute(status -> {
      var result =
          db.sql(
                  "UPDATE agent_schedules SET status='RUNNING',run=? WHERE id=(SELECT candidate.id FROM agent_schedules candidate WHERE (candidate.status='SCHEDULED' AND candidate.id NOT GLOB 'timer-managed-*' OR candidate.status='ARMED' AND candidate.id GLOB 'timer-managed-*' AND (?=1 OR NOT EXISTS(SELECT 1 FROM agent_schedule_bindings b WHERE b.id=candidate.id))) AND candidate.due<=? AND NOT EXISTS(SELECT 1 FROM agent_schedules active WHERE active.project=candidate.project AND active.session=candidate.session AND active.status='RUNNING') ORDER BY candidate.due,candidate.id LIMIT 1) AND status IN ('SCHEDULED','ARMED') RETURNING *")
              .params(UUID.randomUUID().toString(), selected, clock.millis())
              .query(ROW)
              .optional();
      return result.filter(entry -> {
        var id = entry.task().id();
        history(id, "RUNNING", entry.runId());
        if (!ScheduleReceipts.managed(id) || receipts.claim(entry)) return true;
        ScheduleReceipts.require(
            db.sql(
                        "UPDATE agent_schedules SET status='UNKNOWN' WHERE id=? AND run=? AND status='RUNNING'")
                    .params(id, entry.runId())
                    .update()
                == 1);
        history(id, "UNKNOWN", "Invalid timer binding");
        return false;
      });
    });
  }

  /** 時刻と期間の解釈において、活動中利用権の確保に該当するか判定する。 */
  public boolean activeClaim(Entry claim) {
    return db.sql(
                "SELECT COUNT(*) FROM agent_schedules WHERE project=? AND id=? AND run=? AND status='RUNNING'")
            .params(claim.projectId(), claim.task().id(), claim.runId())
            .query(Integer.class)
            .single()
        == 1;
  }

  /**
   * 現在の状態と記録を照合し、差異に応じて管理状態を整える。
   *
   * <p>Explicit human reconciliation; unknown effects are never reported as successful or replayed.
   */
  public Entry reconcile(String project, String id, String expectedRunId) {
    transaction.executeWithoutResult(status -> {
      get(project, id);
      if (db.sql(
                  "UPDATE agent_schedules SET status='FAILED',outcome='uncertain_run_reconciled' WHERE project=? AND id=? AND run=? AND status='RUNNING'")
              .params(project, id, expectedRunId)
              .update()
          != 1)
        throw new IllegalStateException("Schedule is no longer running with the specified Run ID");
      history(id, "FAILED", "uncertain_run_reconciled");
    });
    return get(project, id);
  }

  private Instant continuationBase(Entry claim) {
    var now = clock.instant();
    // A wall clock correction cannot give the same managed occurrence a second receipt.
    return ScheduleReceipts.managed(claim.task().id()) && now.isBefore(claim.task().executeAt())
        ? claim.task().executeAt()
        : now;
  }

  /** 終了時に必要な状態を反映し、処理を完了させる。 */
  public void finish(Entry claim, String state, String detail) {
    if (ScheduleReceipts.managed(claim.task().id()) && !receipts.internal.isBound())
      throw new IllegalStateException("Managed schedule requires its result receipt");
    if (!Set.of("COMPLETED", "FAILED", "CANCELLED").contains(state))
      throw new IllegalArgumentException("Invalid terminal status");
    transaction.executeWithoutResult(status -> {
      String outcome = preview(detail);
      if (db.sql(
                  "UPDATE agent_schedules SET status=?,outcome=? WHERE id=? AND project=? AND run=? AND status='RUNNING'")
              .params(state, outcome, claim.task().id(), claim.projectId(), claim.runId())
              .update()
          != 1) throw new IllegalStateException("Claim no longer active");
      history(claim.task().id(), state, outcome);
      if (state.equals("COMPLETED")) {
        var interval =
            db.sql("SELECT interval_ms,remaining FROM agent_schedule_intervals WHERE id=?")
                .param(claim.task().id())
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)})
                .optional();
        if (interval.isPresent()) {
          long[] repeat = interval.get();
          db.sql("UPDATE agent_schedule_intervals SET remaining=remaining-1 WHERE id=?")
              .param(claim.task().id())
              .update();
          if (repeat[1] > 1)
            scheduleNext(
                claim.task().id(),
                continuationBase(claim).plusMillis(repeat[0]),
                "interval continuation; missed occurrences coalesced");
        }
        var cron = cron(claim.projectId(), claim.task().id());
        if (cron.isPresent()) {
          var repeat = cron.get();
          db.sql("UPDATE agent_schedule_crons SET remaining=remaining-1 WHERE id=?")
              .param(claim.task().id())
              .update();
          if (repeat.remaining() > 1) {
            Instant due = nextCron(repeat.expression(), repeat.zone(), continuationBase(claim));
            if (due != null
                && due.isAfter(clock.instant())
                && !due.isAfter(clock.instant().plus(Duration.ofDays(366))))
              scheduleNext(
                  claim.task().id(), due, "cron continuation; missed occurrences coalesced");
          }
        }
      }
    });
  }

  /** 過去の記録を、条件に従って参照できる形で返す。 */
  /** One-shot timer only. Keep operation history types in the scheduler. */
  public List<Long> singleFireEvidence(Entry expected) {
    return transaction.execute(tx -> {
      var id = expected.task().id();
      String project = expected.projectId();
      if (!get(project, id).equals(expected))
        throw new java.util.ConcurrentModificationException("Timer advanced");
      if (db.sql(
              """
              SELECT EXISTS(SELECT id FROM agent_schedule_events WHERE id=?
              UNION ALL SELECT id FROM agent_schedule_intervals WHERE id=?
              UNION ALL SELECT id FROM agent_schedule_crons WHERE id=?)
              """)
          .params(id, id, id)
          .query(Boolean.class)
          .single()) throw new IllegalStateException("Timer changed");
      var events = history(project, id);
      var states = new java.util.ArrayList<>(List.of("PENDING"));
      boolean fired = expected.runId() != null;
      if (!"PENDING".equals(expected.status())
          && !(events.size() == 2 && "CANCELLED".equals(expected.status()) && !fired))
        states.add("SCHEDULED");
      if (fired) states.add("RUNNING");
      if (Set.of("CANCELLED", "FAILED", "COMPLETED").contains(expected.status()))
        states.add(expected.status());
      if (!states.getLast().equals(expected.status()) || states.size() != events.size())
        throw new IllegalStateException("Timer history changed");
      for (int i = 0; i < states.size(); i++) {
        var event = events.get(i);
        String detail =
            switch (states.get(i)) {
              case "RUNNING" -> expected.runId();
              case "FAILED", "COMPLETED", "CANCELLED" -> expected.outcome();
              default -> "";
            };
        if (!event.status().equals(states.get(i)) || !event.detail().equals(detail))
          throw new IllegalStateException("Timer content changed");
      }
      return events.stream().map(e -> e.timestamp().toEpochMilli()).toList();
    });
  }

  public List<History> history(String project, String id) {
    get(project, id);
    return db.sql("SELECT * FROM agent_schedule_history WHERE id=? ORDER BY sequence")
        .param(id)
        .query((rs, n) ->
            new History(
                rs.getString("status"),
                Instant.ofEpochMilli(rs.getLong("timestamp")),
                rs.getString("detail")))
        .list();
  }

  /** 過去の記録を、条件に従って参照できる形で返す。 */
  void history(String id, String status, String detail) {
    db.sql("INSERT INTO agent_schedule_history(id,status,timestamp,detail) VALUES(?,?,?,?)")
        .params(id, status, clock.millis(), preview(detail))
        .update();
  }

  /** 時刻と期間の解釈で用いる事前確認を返す。 */
  static String preview(String text) {
    String safe = CredentialRedactor.redact(text == null ? "" : text);
    return safe.substring(0, Math.min(512, safe.length()));
  }
}
