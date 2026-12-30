package dev.mikoto2000.rei.checkpoint;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.mikoto2000.rei.persistence.SqliteSaveBudget;
import dev.mikoto2000.rei.persistence.ToolOutcomeEvidence.ToolCall;
import dev.mikoto2000.rei.persistence.ToolOutcomeEvidence.ToolResult;
import dev.mikoto2000.rei.toolcontract.ParentOrigin;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 保存される再開用の記録を保存・検索するための窓口。 */
@Repository
public class PersistentCheckpointRepository {
  private static final org.slf4j.Logger LOG =
      org.slf4j.LoggerFactory.getLogger(PersistentCheckpointRepository.class);

  /** データベースへのアクセス。 */
  private final JdbcClient db;

  /** 一連の更新。 */
  private final TransactionTemplate transaction;

  private final CheckpointSaveTransaction saveManager;
  private final TransactionTemplate saveTransaction;
  private final DataSource source;

  /** 設定。 */
  private final CheckpointProperties settings;

  /** 対象データ一覧。 */
  private record CheckpointReferences(
      java.util.function.BiConsumer<PersistentCheckpoint, Map<ToolCall, ToolResult>> protect,
      java.util.function.Consumer<List<String>> release) {}

  private CheckpointReferences checkpointReferences;

  /** 作業の中断と再開で使用する保存対象データ登録台帳を設定する。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setStorageObjectRegistry(dev.mikoto2000.rei.storage.StorageObjectRegistry objects) {
    this.checkpointReferences =
        objects == null
            ? null
            : new CheckpointReferences(
                objects::protectCheckpoint, objects::releaseCheckpointHistory);
  }

  private org.springframework.beans.factory.ObjectProvider<
          dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore>
      protocolPayloads;

  /** Lazily resolved only for checkpoints containing protocol payload references. */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void configureModelMessagePayloads(
      org.springframework.beans.factory.ObjectProvider<
              dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore>
          payloads) {
    protocolPayloads = payloads;
  }

  private dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore protocolPayloads() {
    if (protocolPayloads == null)
      throw new IllegalStateException("Protocol checkpoint storage unavailable");
    return protocolPayloads.getObject();
  }

  /** 保存や受け渡しに用いるデータ形式の変換。 */
  private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());

  /** 所有者。 */
  static final String OWNER =
      ProcessHandle.current().pid()
          + "@"
          + ProcessHandle.current().info().startInstant().orElseThrow();

  /** 指定された値や利用先を使って、PersistentCheckpointRepositoryを初期化する。 */
  @org.springframework.beans.factory.annotation.Autowired
  public PersistentCheckpointRepository(
      @Qualifier("memoryConsolidationDataSource") DataSource source,
      CheckpointProperties settings) {
    this(initialize(source), source, settings);
  }

  private PersistentCheckpointRepository(
      JdbcClient initialized, DataSource source, CheckpointProperties settings) {
    this.settings = settings;
    db = initialized;
    this.source = source;
    transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    saveManager = new CheckpointSaveTransaction(source);
    saveTransaction = new TransactionTemplate(saveManager);
  }

  /** Finish fallible migration before constructing the repository instance. */
  private static JdbcClient initialize(DataSource source) {
    var db =
        JdbcClient.create(
            new org.springframework.jdbc.core.JdbcTemplate(source) {
              @Override
              protected void applyStatementSettings(java.sql.Statement statement)
                  throws SQLException {
                if (!CheckpointSaveTransaction.guardedStatements())
                  super.applyStatementSettings(statement);
              }
            });
    var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    db.sql(
            "CREATE TABLE IF NOT EXISTS checkpoint_heads(project TEXT NOT NULL,task TEXT NOT NULL,revision INTEGER NOT NULL DEFAULT 0,owner TEXT,lease_run TEXT,PRIMARY KEY(project,task))")
        .update();
    db.sql(
            "CREATE TABLE IF NOT EXISTS checkpoint_revisions(project TEXT NOT NULL,task TEXT NOT NULL,revision INTEGER NOT NULL,event TEXT NOT NULL,snapshot TEXT NOT NULL,created TEXT NOT NULL,PRIMARY KEY(project,task,revision),UNIQUE(project,task,event))")
        .update();
    db.sql(
            "CREATE TABLE IF NOT EXISTS checkpoint_event_keys(project TEXT NOT NULL,task TEXT NOT NULL,event TEXT NOT NULL,PRIMARY KEY(project,task,event))")
        .update();
    db.sql(
            "INSERT OR IGNORE INTO checkpoint_event_keys(project,task,event) SELECT project,task,event FROM checkpoint_revisions")
        .update();
    // Bootstrap once; triggers account atomically for every writer.
    transaction.executeWithoutResult(tx -> {
      // Reserve the writer before a no-op schema check can establish a read transaction.
      db.sql("UPDATE checkpoint_heads SET revision=revision WHERE 0").update();
      db.sql(
              "CREATE TABLE IF NOT EXISTS checkpoint_history_usage(id INTEGER PRIMARY KEY CHECK(id=1),revisions INTEGER NOT NULL,bytes INTEGER NOT NULL,keys INTEGER NOT NULL)")
          .update();
      db.sql(
              "INSERT INTO checkpoint_history_usage SELECT 1,(SELECT COUNT(*) FROM checkpoint_revisions),(SELECT COALESCE(SUM(length(CAST(snapshot AS BLOB))),0) FROM checkpoint_revisions),(SELECT COUNT(*) FROM checkpoint_event_keys) WHERE NOT EXISTS(SELECT 1 FROM checkpoint_history_usage WHERE id=1)")
          .update();
      db.sql(
              "CREATE TRIGGER IF NOT EXISTS checkpoint_usage_insert AFTER INSERT ON checkpoint_revisions BEGIN UPDATE checkpoint_history_usage SET revisions=revisions+1,bytes=bytes+length(CAST(NEW.snapshot AS BLOB)) WHERE id=1; END")
          .update();
      db.sql(
              "CREATE TRIGGER IF NOT EXISTS checkpoint_usage_delete AFTER DELETE ON checkpoint_revisions BEGIN UPDATE checkpoint_history_usage SET revisions=revisions-1,bytes=bytes-length(CAST(OLD.snapshot AS BLOB)) WHERE id=1; END")
          .update();
      db.sql(
              "CREATE TRIGGER IF NOT EXISTS checkpoint_usage_update AFTER UPDATE OF snapshot ON checkpoint_revisions BEGIN UPDATE checkpoint_history_usage SET bytes=bytes+length(CAST(NEW.snapshot AS BLOB))-length(CAST(OLD.snapshot AS BLOB)) WHERE id=1; END")
          .update();
      db.sql(
              "CREATE TRIGGER IF NOT EXISTS checkpoint_keys_insert AFTER INSERT ON checkpoint_event_keys BEGIN UPDATE checkpoint_history_usage SET keys=keys+1 WHERE id=1; END")
          .update();
      db.sql(
              "CREATE TRIGGER IF NOT EXISTS checkpoint_keys_delete AFTER DELETE ON checkpoint_event_keys BEGIN UPDATE checkpoint_history_usage SET keys=keys-1 WHERE id=1; END")
          .update();
    });
    return db;
  }

  /** 指定された対象の情報を、呼び出し元が参照できる形で返す。 */
  LifecycleAccess lifecycleAccess() {
    return new LifecycleAccess();
  }

  /** Checkpoint lifecycle persistence, independent of overview and storage maintenance queries. */
  final class LifecycleAccess {
    private LifecycleAccess() {}

    List<String> tasksForRun(String project, String run) {
      return PersistentCheckpointRepository.this.tasksForRun(project, run);
    }

    PersistentCheckpoint get(String project, String task) {
      return PersistentCheckpointRepository.this.get(project, task);
    }

    ReadSnapshot readSnapshot(String project, String task) {
      return PersistentCheckpointRepository.this.readSnapshot(project, task);
    }

    Optional<String> startedTask(String project, String event) {
      var tasks =
          db.sql("SELECT task FROM checkpoint_event_keys WHERE project=? AND event=? LIMIT 2")
              .params(project, event)
              .query(String.class)
              .list();
      if (tasks.size() > 1)
        throw new CheckpointException(
            CheckpointException.Code.RECONCILIATION_REQUIRED,
            "Multiple tasks recorded this Run start");
      return tasks.stream().findFirst();
    }

    Optional<PersistentCheckpoint> initialStart(String project, String task, String event) {
      return db.sql(
              """
              SELECT r.revision,r.snapshot
              FROM checkpoint_heads h JOIN checkpoint_revisions r USING(project,task,revision)
              JOIN checkpoint_event_keys k USING(project,task,event)
              WHERE h.project=? AND h.task=? AND h.revision=1 AND r.event=?
              """)
          .params(project, task, event)
          .query((row, index) -> new Row(row.getLong(1), row.getString(2)))
          .optional()
          .map(row -> decode(row, project, task));
    }

    List<PersistentCheckpoint> list(String project) {
      return PersistentCheckpointRepository.this.list(project);
    }

    SaveResult save(PersistentCheckpoint state, long expected, String event, String lease) {
      return save(state, expected, event, lease, Map.of());
    }

    SaveResult save(
        PersistentCheckpoint state,
        long expected,
        String event,
        String lease,
        Map<ToolCall, ToolResult> results) {
      return PersistentCheckpointRepository.this.saveResult(state, expected, event, lease, results);
    }

    Map<String, Object> fields(PersistentCheckpoint state) {
      return PersistentCheckpointRepository.this.fields(state);
    }

    PersistentCheckpoint fields(Map<String, Object> fields) {
      return PersistentCheckpointRepository.this.fields(fields);
    }

    List<String> diagnostics(String project, String task) {
      return PersistentCheckpointRepository.this.diagnostics(project, task);
    }

    boolean recordedEvent(String project, String task, String event) {
      return PersistentCheckpointRepository.this.recordedEvent(project, task, event);
    }

    boolean acquire(String project, String task, String run) {
      return PersistentCheckpointRepository.this.acquire(project, task, run);
    }

    boolean holds(String project, String task, long revision, String run) {
      return PersistentCheckpointRepository.this.holds(project, task, revision, run);
    }

    boolean leased(String project, String task) {
      return PersistentCheckpointRepository.this.leased(project, task);
    }

    void release(String project, String task, String run) {
      PersistentCheckpointRepository.this.release(project, task, run);
    }

    CheckpointHistory.Usage historyUsage() {
      return PersistentCheckpointRepository.this.historyUsage();
    }

    CheckpointHistory.Cleanup cleanupHistory(boolean apply) {
      return PersistentCheckpointRepository.this.cleanupHistory(apply);
    }

    CheckpointHistory.Cleanup cleanupHistory(boolean apply, boolean force) {
      return PersistentCheckpointRepository.this.cleanupHistory(apply, force);
    }
  }

  public String revisionDigest(
      String project, String task, long revision, boolean head, String lease) {
    // An exact row, never the fallback to an older decodable checkpoint.
    var saved =
        db.sql(
                """
                SELECT r.event,r.snapshot,r.created FROM checkpoint_revisions r
                JOIN checkpoint_heads h ON h.project=r.project AND h.task=r.task
                JOIN checkpoint_event_keys k ON k.project=r.project AND k.task=r.task AND k.event=r.event
                WHERE r.project=? AND r.task=? AND r.revision=? AND h.revision>=r.revision
                  AND (?=0 OR (h.revision=r.revision AND h.owner IS ? AND h.lease_run IS ?))
                """)
            .params(project, task, revision, head ? 1 : 0, lease == null ? null : OWNER, lease)
            .query(PersistentCheckpointRepository::savedRevision)
            .single();
    try {
      var digest = java.security.MessageDigest.getInstance("SHA-256");
      for (var field : List.of(saved.event(), saved.snapshot(), saved.created())) {
        digest.update(field.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        digest.update((byte) 0);
      }
      return java.util.HexFormat.of().formatHex(digest.digest());
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public PersistentCheckpoint get(String project, String task) {
    return readSnapshot(project, task).state();
  }

  record ReadSnapshot(PersistentCheckpoint state, List<String> diagnostics) {}

  private ReadSnapshot readSnapshot(String project, String task) {
    CheckpointException invalid = null;
    var diagnostics = new ArrayList<String>();
    try (var rows = rows(project, task)) {
      var iterator = rows.iterator();
      while (iterator.hasNext()) {
        var row = iterator.next();
        try {
          return new ReadSnapshot(decode(row, project, task), List.copyOf(diagnostics));
        } catch (CheckpointException e) {
          diagnostics.add(e.getMessage());
          invalid = e;
        }
      }
    }
    if (invalid != null) throw invalid;
    throw new IllegalArgumentException("Checkpoint task not found");
  }

  /** 作業の中断と再開で用いる診断情報を返す。 */
  public List<String> diagnostics(String project, String task) {
    var warnings = new ArrayList<String>();
    try (var rows = rows(project, task)) {
      var iterator = rows.iterator();
      while (iterator.hasNext()) {
        var row = iterator.next();
        try {
          decode(row, project, task);
          break;
        } catch (CheckpointException error) {
          warnings.add(error.getMessage());
        }
      }
    }
    return List.copyOf(warnings);
  }

  /** 条件に合う対象を一覧にして、呼び出し元が参照できるようにする。 */
  public List<PersistentCheckpoint> list(String project) {
    return db
        .sql(
            "SELECT task FROM checkpoint_heads WHERE project=? AND revision>0 ORDER BY task LIMIT 1000")
        .param(project)
        .query(String.class)
        .list()
        .stream()
        .map(t -> get(project, t))
        .toList();
  }

  /**
   * 作業の中断と再開で受け渡す概要選択内容を表す。
   *
   * @param count 件数
   * @param latest 最新
   */
  public record OverviewSelection(long count, ResumeOverview.Candidate latest) {}

  /** 概要HEADS。 */
  private static final String OVERVIEW_HEADS =
      """
      WITH heads AS MATERIALIZED (
        SELECT h.task,h.revision AS head_revision,h.owner,r.created,
          CASE WHEN json_valid(r.snapshot) THEN r.snapshot END AS snapshot
        FROM checkpoint_heads h LEFT JOIN checkpoint_revisions r
          ON r.project=h.project AND r.task=h.task AND r.revision=h.revision
        WHERE h.project=:project AND h.revision>0
      )
      """;

  /** 有効概要先頭。 */
  private static final String VALID_OVERVIEW_HEAD =
      """
      snapshot IS NOT NULL AND json_extract(snapshot,'$.schemaVersion')=1
      AND json_extract(snapshot,'$.projectId')=:project AND json_extract(snapshot,'$.taskId')=task
      AND json_extract(snapshot,'$.revision')=head_revision
      AND (json_type(snapshot,'$.createdAt') IN ('integer','real') OR datetime(json_extract(snapshot,'$.createdAt')) IS NOT NULL)
      AND json_type(snapshot,'$.request')='text' AND json_type(snapshot,'$.status')='text'
      AND json_type(snapshot,'$.projectRoot')='text' AND json_type(snapshot,'$.sessionId')='text'
      AND json_type(snapshot,'$.originalRunId')='text' AND json_type(snapshot,'$.runId')='text'
      AND json_type(snapshot,'$.instructions')='array' AND json_type(snapshot,'$.acceptanceCriteria')='array'
      AND json_type(snapshot,'$.plan')='array' AND json_type(snapshot,'$.evidence')='array'
      AND json_type(snapshot,'$.operations')='array' AND json_type(snapshot,'$.files')='object'
      AND json_type(snapshot,'$.git')='object' AND json_type(snapshot,'$.processes')='array'
      AND json_type(snapshot,'$.blockers')='array'
      AND NOT EXISTS(SELECT 1 FROM json_each(snapshot) WHERE key NOT IN (
        'schemaVersion','revision','createdAt','taskId','projectId','projectRoot','sessionId','originalRunId','runId',
        'resumedFromRunId','resumedFromRevision','request','instructions','acceptanceCriteria','plan','currentStep',
        'status','interruptionReason','nextAction','evidence','operations','files','git','processes','blockers','reconciliation','mode','voiceInput','progress','taskState','toolScope'))
      AND COALESCE(json_type(snapshot,'$.toolScope'),'null') IN ('null','text')
      AND COALESCE(json_extract(snapshot,'$.mode'),'EXCLUSIVE') IN ('EXCLUSIVE','READ_ONLY','CONVERSATION')
      AND COALESCE(json_extract(snapshot,'$.toolScope'),'STANDARD') IN ('STANDARD','DRAFT_CONTEXT_ONLY','DRAFT_WITH_WEB_SEARCH')
      AND COALESCE(json_type(snapshot,'$.nextAction'),'null') IN ('text','null')
      AND NOT EXISTS(SELECT 1 FROM json_each(snapshot,'$.instructions') WHERE type<>'text')
      AND NOT EXISTS(SELECT 1 FROM json_each(snapshot,'$.acceptanceCriteria') WHERE type<>'text')
      AND NOT EXISTS(SELECT 1 FROM json_each(snapshot,'$.blockers') WHERE type<>'text')
      AND NOT EXISTS(SELECT 1 FROM json_each(snapshot,'$.files') WHERE type<>'text')
      AND NOT EXISTS(SELECT 1 FROM json_each(snapshot,'$.git') WHERE type<>'text')
      AND NOT EXISTS(SELECT 1 FROM json_each(snapshot,'$.evidence') WHERE type<>'object')
      AND NOT EXISTS(SELECT 1 FROM json_each(snapshot,'$.plan') WHERE type<>'object')
      AND NOT EXISTS(SELECT 1 FROM json_each(snapshot,'$.processes') WHERE type<>'object')
      AND NOT EXISTS(SELECT 1 FROM json_each(snapshot,'$.operations')
        WHERE type<>'object' OR COALESCE(json_extract(CASE WHEN type='object' THEN value END,'$.status'),'PLANNED')
          NOT IN ('PLANNED','STARTED','SUCCEEDED','FAILED','RETRYABLE','UNKNOWN'))
      """;

  /**
   * 作業の中断と再開で用いる概要検索条件を返す。
   *
   * <p>Normal heads are projected in SQLite; only damaged heads need the existing decoder/fallback.
   */
  private JdbcClient.StatementSpec overviewQuery(
      String project, Instant failedCutoff, boolean latestOnly, boolean explain) {
    var fallbacks = new LinkedHashMap<String, String>();
    var damaged =
        db.sql(
                OVERVIEW_HEADS
                    + "SELECT task FROM heads WHERE NOT COALESCE(("
                    + VALID_OVERVIEW_HEAD
                    + "),0)")
            .param("project", project)
            .query(String.class)
            .list();
    for (String task : damaged) {
      try {
        var recovered = get(project, task);
        var fields = fields(recovered);
        fields.put("createdAt", recovered.createdAt().toString());
        fallbacks.put(task, json.writeValueAsString(fields));
      } catch (RuntimeException | java.io.IOException invalid) {
        // No valid history: keep a read-only review candidate rather than imply completion.
        fallbacks.put(task, "{\"revision\":0,\"status\":\"UNAVAILABLE\"}");
      }
    }
    var live =
        db
            .sql(
                "SELECT DISTINCT owner FROM checkpoint_heads WHERE project=? AND owner IS NOT NULL")
            .param(project)
            .query(String.class)
            .list()
            .stream()
            .filter(PersistentCheckpointRepository::alive)
            .toList();
    String sql =
        OVERVIEW_HEADS
            + """
            , restored AS MATERIALIZED (
              SELECT *,COALESCE((SELECT value FROM json_each(:fallbacks) WHERE key=task),snapshot) AS state,
                EXISTS(SELECT 1 FROM json_each(:fallbacks) WHERE key=task) AS fallback
              FROM heads
            ), projected AS MATERIALIZED (
              SELECT task,head_revision,owner,created,fallback,
                json_extract(state,'$.revision') AS revision,
                CASE WHEN fallback THEN COALESCE(json_extract(state,'$.createdAt'),created) ELSE created END AS saved_at,
                substr(created,1,19)||substr(CASE WHEN substr(created,20,1)='.' THEN substr(created,21,length(created)-21) ELSE '' END||'000000000',1,9) AS saved_sort,
                json_extract(state,'$.status') AS status,
                EXISTS(SELECT 1 FROM json_each(state,'$.operations') WHERE
                  (json_extract(value,'$.status')='UNKNOWN'
                    OR (json_extract(state,'$.status')='RUNNING' AND json_extract(value,'$.status')='STARTED'))
                  AND COALESCE(json_extract(value,'$.toolName'),'') NOT IN (SELECT value FROM json_each(:retryableReads))) AS unknown,
                state
              FROM restored
            ), candidates AS MATERIALIZED (
              SELECT * FROM projected WHERE status NOT IN ('ABANDONED','CANCELLED')
                AND NOT (COALESCE(json_extract(state,'$.mode'),'EXCLUSIVE')='READ_ONLY'
                  AND (COALESCE(json_extract(state,'$.toolScope'),'STANDARD') IN ('DRAFT_CONTEXT_ONLY','DRAFT_WITH_WEB_SEARCH')
                    OR instr(char(10)||replace(replace(COALESCE(json_extract(state,'$.request'),''),char(13)||char(10),char(10)),char(13),char(10))||char(10),
                      char(10)||:draftRequest||char(10))>0))
                AND (status IN ('INTERRUPTED','WAITING','WAITING_APPROVAL','UNAVAILABLE') OR unknown OR fallback
                  OR (status='FAILED' AND saved_sort>=:cutoff)
                  OR (status='RUNNING' AND NOT EXISTS(SELECT 1 FROM json_each(:live) WHERE value=owner)))
                AND NOT (status='RUNNING' AND EXISTS(SELECT 1 FROM json_each(:live) WHERE value=owner))
            )
            SELECT task,revision,head_revision,saved_at,status,fallback,unknown,
              json_extract(state,'$.request') AS request,json_extract(state,'$.nextAction') AS remaining,
              COALESCE((SELECT json_extract(value,'$.description') FROM json_each(state,'$.plan')
                WHERE json_extract(value,'$.status')='DONE' ORDER BY key DESC LIMIT 1),
                (SELECT json_extract(value,'$.summary')||'（保存された申告）' FROM json_each(state,'$.evidence')
                  WHERE json_extract(value,'$.origin')='ASSISTANT_CLAIM' ORDER BY key DESC LIMIT 1)) AS completed,
              COUNT(*) OVER () AS total
            FROM candidates ORDER BY saved_sort DESC,task
            """
            + (latestOnly ? " LIMIT 1" : "");
    String cutoff =
        java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss")
                .withZone(ZoneOffset.UTC)
                .format(failedCutoff)
            + String.format(Locale.ROOT, "%09d", failedCutoff.getNano());
    try {
      return db.sql((explain ? "EXPLAIN QUERY PLAN " : "") + sql)
          .param("project", project)
          .param("cutoff", cutoff)
          .param("draftRequest", dev.mikoto2000.rei.autonomous.DraftRequest.INSTRUCTION)
          .param(
              "retryableReads",
              json.writeValueAsString(CheckpointOperationRecovery.RETRYABLE_READS))
          .param("fallbacks", json.writeValueAsString(fallbacks))
          .param("live", json.writeValueAsString(live));
    } catch (java.io.IOException error) {
      throw new IllegalStateException(error);
    }
  }

  /** 作業の中断と再開で用いる概要候補を返す。 */
  private ResumeOverview.Candidate overviewCandidate(java.sql.ResultSet row)
      throws java.sql.SQLException {
    boolean fallback = row.getBoolean("fallback"), unknown = row.getBoolean("unknown");
    String status = row.getString("status");
    String notice =
        "UNAVAILABLE".equals(status)
            ? "正常revisionが見つかりません。保存状態は未確認、要確認"
            : fallback
                ? "新しいrevisionが破損・非対応。過去の正常revisionは参考情報、要確認" + (unknown ? "。結果不明の操作あり" : "")
                : unknown
                    ? "結果不明の操作あり・要確認。再実行前の照合が必要"
                    : "RUNNING".equals(status) ? "実行所有権喪失・中断候補。再開前の照合が必要" : "再開前の照合が必要";
    return new ResumeOverview.Candidate(
        row.getString("task"),
        row.getLong("revision"),
        row.getLong("head_revision"),
        overviewInstant(row.getString("saved_at")),
        "UNAVAILABLE".equals(status) ? "未記録" : ResumeOverview.safe(status, 24),
        ResumeOverview.safe(row.getString("request"), 80),
        ResumeOverview.safe(row.getString("completed"), 120),
        ResumeOverview.safe(row.getString("remaining"), 120),
        notice,
        fallback);
  }

  /** 作業の中断と再開で用いる概要日時を返す。 */
  private Instant overviewInstant(String value) {
    if (value.matches("-?\\d+(?:\\.\\d+)?")) {
      var seconds = new java.math.BigDecimal(value);
      long whole = seconds.setScale(0, java.math.RoundingMode.FLOOR).longValueExact();
      return Instant.ofEpochSecond(
          whole,
          seconds.subtract(java.math.BigDecimal.valueOf(whole)).movePointRight(9).longValue());
    }
    return Instant.parse(value);
  }

  /** 作業の中断と再開で用いる概要選択内容を返す。 */
  public OverviewSelection overviewSelection(String project, Instant cutoff) {
    // A deferred read transaction keeps damage, lease and candidate reads on one SQLite snapshot.
    return transaction.execute(tx ->
        overviewQuery(project, cutoff, true, false)
            .query((row, n) -> new OverviewSelection(row.getLong("total"), overviewCandidate(row)))
            .optional()
            .orElse(new OverviewSelection(0, null)));
  }

  /** 作業の中断と再開で用いる概要候補一覧を返す。 */
  List<ResumeOverview.Candidate> overviewCandidates(String project, Instant cutoff) {
    return transaction.execute(tx ->
        overviewQuery(project, cutoff, false, false)
            .query((row, n) -> overviewCandidate(row))
            .list());
  }

  /** 作業の中断と再開で用いる概要検索条件計画を返す。 */
  List<String> overviewQueryPlan(String project, Instant cutoff) {
    return overviewQuery(project, cutoff, true, true)
        .query((row, n) -> row.getString("detail"))
        .list();
  }

  /**
   * 作業の中断と再開で用いるタスクページを返す。
   *
   * <p>Page immutable original Run identities, including a valid older revision of a damaged head.
   */
  public List<PersistentCheckpoint> taskPage(
      String project, String root, String session, String after, int limit) {
    if (limit < 1 || limit > 101)
      throw new IllegalArgumentException("Invalid projection page limit");
    return db
        .sql(
            """
            WITH valid AS (SELECT task,CASE WHEN json_valid(snapshot) THEN snapshot END AS snapshot
              FROM checkpoint_revisions WHERE project=:project)
            SELECT task,MIN(json_extract(snapshot,'$.originalRunId')) AS original FROM valid
            WHERE json_extract(snapshot,'$.projectRoot')=:root AND (:session IS NULL OR json_extract(snapshot,'$.sessionId')=:session)
            GROUP BY task HAVING original>:after ORDER BY original,task LIMIT :limit
            """)
        .param("project", project)
        .param("root", root)
        .param("session", session)
        .param("after", after)
        .param("limit", limit)
        .query((rs, n) -> rs.getString("task"))
        .list()
        .stream()
        .map(task -> get(project, task))
        .toList();
  }

  /** 対象を特定できるよう、別実行を探す。 */
  private List<String> tasksForRun(String project, String run) {
    return db.sql(
            """
            WITH valid AS (
              SELECT task, revision, CASE WHEN json_valid(snapshot) THEN snapshot END AS snapshot
              FROM checkpoint_revisions WHERE project=:project
            )
            SELECT DISTINCT task FROM valid
            WHERE json_extract(snapshot,'$.schemaVersion')=1
              AND json_extract(snapshot,'$.projectId')=:project
              AND json_extract(snapshot,'$.taskId')=task
              AND json_extract(snapshot,'$.revision')=revision
              AND :run IN (json_extract(snapshot,'$.runId'), json_extract(snapshot,'$.originalRunId'),
                           json_extract(snapshot,'$.resumedFromRunId'))
            ORDER BY task
            """)
        .param("project", project)
        .param("run", run)
        .query(String.class)
        .list();
  }

  public Optional<PersistentCheckpoint> findByRun(String project, String run) {
    return db.sql(
            """
            WITH valid AS (SELECT task,revision,CASE WHEN json_valid(snapshot) THEN snapshot END AS snapshot
              FROM checkpoint_revisions WHERE project=:project)
            SELECT task FROM valid WHERE json_extract(snapshot,'$.runId')=:run OR json_extract(snapshot,'$.originalRunId')=:run
            ORDER BY revision DESC LIMIT 1
            """)
        .param("project", project)
        .param("run", run)
        .query(String.class)
        .optional()
        .map(task -> get(project, task));
  }

  /** 後から参照できるよう、指定された情報を保存する。 */
  public dev.mikoto2000.rei.toolcontract.ParentOrigin parentOrigin() {
    return new CheckpointParentOrigin(db, transaction);
  }

  public PersistentCheckpoint save(PersistentCheckpoint state, long expected, String event) {
    return saveResult(state, expected, event, null, Map.of()).state();
  }

  enum SaveStatus {
    COMMITTED,
    SUPERSEDED,
    EXISTING,
    PARTICIPATING
  }

  static final class RevisionConflict extends ConcurrentModificationException {
    RevisionConflict() {
      super("Checkpoint revision changed");
    }
  }

  record SaveResult(PersistentCheckpoint state, SaveStatus status) {}

  private record Head(long revision, String owner, String lease) {
    Head at(long revision) {
      return new Head(revision, owner, lease);
    }
  }

  private record SavedRevision(String event, String snapshot, String created) {}

  private static SavedRevision savedRevision(java.sql.ResultSet row, int index)
      throws SQLException {
    return new SavedRevision(row.getString(1), row.getString(2), row.getString(3));
  }

  private static final class SaveWrite {
    final PersistentCheckpoint next;
    final SavedRevision record;
    final ParentOrigin.Ack ack;
    final List<HistoricalRow> removed = new ArrayList<>();
    Head before;
    DatabaseFileIdentity database;
    List<CheckpointParentOrigin.AcknowledgedCommand> acknowledgements;

    SaveWrite(PersistentCheckpoint next, String encoded, String event) {
      this.next = next;
      record = new SavedRevision(event, encoded, next.createdAt().toString());
      ack = CheckpointParentOrigin.acknowledgementFor(event);
    }
  }

  private SaveResult saveResult(
      PersistentCheckpoint state,
      long expected,
      String event,
      String lease,
      Map<ToolCall, ToolResult> results) {
    var caller = CheckpointSaveTransaction.caller(source);
    if (caller == null) return saveWithDeadline(state, expected, event, lease, results);
    if (!TransactionSynchronizationManager.isSynchronizationActive())
      throw new IllegalStateException("Checkpoint requires a synchronized parent transaction");
    return SqliteSaveBudget.withCallerDeadline(
        CheckpointSaveTransaction.deadline(caller),
        () -> CheckpointSaveTransaction.checkCaller(caller),
        () -> saveWithDeadline(state, expected, event, lease, results));
  }

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "THROWS_METHOD_THROWS_RUNTIMEEXCEPTION",
      justification = "Return the safe error appropriate to the checkpoint write outcome.")
  private SaveResult saveWithDeadline(
      PersistentCheckpoint state,
      long expected,
      String event,
      String lease,
      Map<ToolCall, ToolResult> results) {
    SqliteSaveBudget.checkActive();
    var next = state.revision(expected + 1);
    String encoded = encode(next);
    long incomingBytes = encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    if (incomingBytes > settings.getMaxSnapshotBytes())
      throw CheckpointException.snapshotCapacity(incomingBytes, settings.getMaxSnapshotBytes());
    var budget = new SqliteSaveBudget();
    budget.beginAttempt();
    try {
      protectReferences(next, expected, results);
    } catch (RuntimeException failure) {
      budget.logFailure(LOG, "checkpoint.protection", failure, "checkpoint_not_committed");
      throw safeFailure(failure);
    }

    budget = new SqliteSaveBudget();
    while (true) {
      budget.beginAttempt();
      var write = new SaveWrite(next, encoded, event);
      var attempt = new CheckpointSaveTransaction.Attempt(budget);
      SaveResult result = null;
      try {
        result =
            saveManager.execute(
                attempt,
                () ->
                    saveTransaction.execute(tx ->
                        writeInTransaction(write, attempt, expected, incomingBytes, lease, tx)));
      } catch (RuntimeException failure) {
        // A failed rollback can replace the application or commit exception in Spring.
        if (attempt.failure == null) attempt.failed(failure);
      }
      if (attempt.failure == null) {
        if (result.status() == SaveStatus.COMMITTED) releaseReferences(write.removed);
        return result;
      }
      if (attempt.participates) {
        budget.logFailure(LOG, attempt.failureStage, attempt.failure, "outer_transaction");
        throw safeFailure(attempt.failure);
      }
      boolean absent =
          !attempt.commitStarted && attempt.closed && (!attempt.began || attempt.rolledBack);
      if (!absent) {
        var confirmed = reconcileWrite(write, attempt);
        if (confirmed != null) return confirmed;
      }
      budget.logFailure(LOG, attempt.failureStage, attempt.failure, "not_committed");
      if (attempt.cleanupFailed || !budget.retry(attempt.failure))
        throw safeFailure(attempt.failure);
    }
  }

  private SaveResult writeInTransaction(
      SaveWrite write,
      CheckpointSaveTransaction.Attempt attempt,
      long expected,
      long incomingBytes,
      String lease,
      org.springframework.transaction.TransactionStatus transaction) {
    boolean newTransaction = transaction.isNewTransaction();
    attempt.participates = !newTransaction;
    attempt.stage = "checkpoint.write";
    try {
      SaveResult result;
      SqliteSaveBudget.checkActive();
      if (newTransaction) {
        result = writeRevision(write, expected, incomingBytes, lease, true);
      } else {
        var holder = CheckpointSaveTransaction.caller(source);
        if (holder == null || !TransactionSynchronizationManager.isSynchronizationActive())
          throw new IllegalStateException("Checkpoint requires a synchronized parent transaction");
        CheckpointSaveTransaction.guardCallerCommit(holder);
        try (var locks = attempt.budget.limitLocks(holder.getConnection(), false)) {
          result = writeRevision(write, expected, incomingBytes, lease, false);
          SqliteSaveBudget.checkActive();
        }
      }
      if (!newTransaction && !write.removed.isEmpty()) {
        TransactionSynchronizationManager.registerSynchronization(
            new TransactionSynchronization() {
              @Override
              public void afterCompletion(int completion) {
                if (completion == STATUS_COMMITTED) releaseReferences(write.removed);
              }
            });
      }
      return result;
    } catch (SQLException | RuntimeException failure) {
      attempt.failed(
          failure instanceof RuntimeException runtime
              ? runtime
              : new IllegalStateException("Checkpoint connection failed", failure));
      // Spring can log a transaction exception if rollback also fails. Retain the original
      // inside this attempt, and give the transaction manager a body-free error.
      throw new org.springframework.transaction.TransactionSystemException(
          "Checkpoint write failed");
    }
  }

  private static RuntimeException safeFailure(RuntimeException failure) {
    if (failure instanceof RevisionConflict) return new RevisionConflict();
    if (failure instanceof CheckpointException checkpoint) {
      if (checkpoint.getCause() == null && checkpoint.getSuppressed().length == 0)
        return checkpoint;
      var safe = new CheckpointException(checkpoint.code(), checkpoint.getMessage());
      var cause = SqliteSaveBudget.safeCause(checkpoint);
      if (cause != null) safe.initCause(cause);
      return safe;
    }
    if (failure instanceof java.util.concurrent.CancellationException
        || SqliteSaveBudget.isCancelled())
      return new java.util.concurrent.CancellationException("Checkpoint save cancelled");
    if (failure instanceof org.springframework.transaction.TransactionTimedOutException)
      return new org.springframework.transaction.TransactionTimedOutException(
          "Checkpoint transaction timed out");
    if ("Model message persistence rejected".equals(failure.getMessage()))
      return new IllegalStateException("Model message persistence rejected");
    return new IllegalStateException(
        "Checkpoint persistence rejected", SqliteSaveBudget.safeCause(failure));
  }

  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "THROWS_METHOD_THROWS_RUNTIMEEXCEPTION",
      justification =
          "Allow the caller to record the unmodified storage failure before sanitizing it.")
  private void protectReferences(
      PersistentCheckpoint next, long expected, Map<ToolCall, ToolResult> results) {
    // Cross-DB order deliberately favors extra protection if this save fails.
    if (checkpointReferences != null) {
      try {
        checkpointReferences.protect().accept(next, results);
      } catch (RuntimeException unavailable) {
        if (results.isEmpty()
            || unavailable instanceof java.util.concurrent.CancellationException
            || unavailable instanceof org.springframework.transaction.TransactionTimedOutException)
          throw unavailable;
        var error =
            new CheckpointException(
                CheckpointException.Code.RECONCILIATION_REQUIRED,
                "Checkpoint tool evidence could not be protected");
        error.initCause(unavailable);
        throw error;
      }
    } else if (!results.isEmpty()) {
      throw new CheckpointException(
          CheckpointException.Code.RECONCILIATION_REQUIRED,
          "Checkpoint tool evidence protection is unavailable");
    }
    SqliteSaveBudget.checkActive();
    if (next.protocolHistory() != null) {
      var history = next.protocolHistory();
      var scope =
          new dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Scope(
              "project:" + next.projectId(),
              java.nio.file.Path.of(next.projectRoot()).toAbsolutePath().normalize().toString(),
              next.sessionId());
      String owner =
          dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.checkpointOwner(
              next.projectId(), next.taskId(), next.revision());
      var prior = expected > 0 ? get(next.projectId(), next.taskId()) : null;
      if (prior != null
          && prior.revision() == expected
          && prior.projectRoot().equals(next.projectRoot())
          && prior.sessionId().equals(next.sessionId())
          && java.util.Objects.equals(prior.protocolHistory(), history)) {
        // The prior revision proves ownership even across repeated resumes that never save input.
        protocolPayloads()
            .transferCheckpoint(
                scope,
                history,
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.checkpointOwner(
                    prior.projectId(), prior.taskId(), prior.revision()),
                owner);
      } else {
        if (!history.run().equals(next.runId())
            && !history.run().equals(next.originalRunId())
            && !history.run().equals(next.resumedFromRunId()))
          throw new IllegalStateException("Protocol checkpoint ownership mismatch");
        protocolPayloads().protectCheckpoint(scope, history, owner);
      }
    }
  }

  private SaveResult writeRevision(
      SaveWrite write, long expected, long incomingBytes, String lease, boolean own) {
    var next = write.next;
    String event = write.record.event();
    String project = next.projectId();
    String task = next.taskId();
    db.sql("UPDATE checkpoint_heads SET revision=revision WHERE project=? AND task=?")
        .params(project, task)
        .update();
    if (recordedEvent(project, task, event))
      return new SaveResult(get(project, task), SaveStatus.EXISTING);
    write.before = head(db, project, task);
    if ((write.before == null ? 0 : write.before.revision()) != expected)
      throw new RevisionConflict();
    if (lease != null && !new Head(expected, OWNER, lease).equals(write.before))
      throw new CheckpointException(
          CheckpointException.Code.RECONCILIATION_REQUIRED, "Checkpoint lease changed");
    if (own) write.database = databaseFile(db);
    if (write.before == null)
      db.sql("INSERT INTO checkpoint_heads(project,task,revision) VALUES(?,?,0)")
          .params(project, task)
          .update();
    var usage = historyUsage();
    var originalUsage = usage;
    Instant cutoff = Instant.now().minus(Duration.ofDays(settings.getRetentionDays()));
    // Ordinary tool boundaries need not decode every task or inspect approval snapshots.
    boolean expiredHistory =
        db.sql(
                    "SELECT EXISTS(SELECT 1 FROM checkpoint_revisions WHERE"
                        + " julianday(created)<julianday(?))")
                .param(cutoff.toString())
                .query(Integer.class)
                .single()
            != 0;
    var history = exceeds(usage, incomingBytes) || expiredHistory ? historyCandidates(next) : null;
    for (var candidate : history == null ? List.<HistoricalRow>of() : history.rows()) {
      boolean expired;
      try {
        expired = Instant.parse(candidate.created()).isBefore(cutoff);
      } catch (RuntimeException invalid) {
        expired = false;
      }
      if (!expired && !exceeds(usage, incomingBytes)) continue;
      remove(candidate);
      write.removed.add(candidate);
      usage = afterRemoval(usage, 1, candidate.bytes());
    }
    // Throwing rolls back all tentative deletions, so report the actually retained usage.
    if (exceeds(usage, incomingBytes))
      throw CheckpointException.storageCapacity(
          originalUsage.revisions(),
          originalUsage.maxRevisions(),
          originalUsage.snapshotBytes(),
          incomingBytes,
          originalUsage.maxBytes(),
          history.protectedRevisions(),
          history.protectedBytes());
    if (db.sql("UPDATE checkpoint_heads SET revision=? WHERE project=? AND task=? AND revision=?")
            .params(next.revision(), project, task, expected)
            .update()
        != 1) throw new RevisionConflict();
    db.sql(
            "INSERT INTO checkpoint_revisions(project,task,revision,event,snapshot,created)"
                + " VALUES(?,?,?,?,?,?)")
        .params(
            project, task, next.revision(), event, write.record.snapshot(), write.record.created())
        .update();
    db.sql("INSERT INTO checkpoint_event_keys(project,task,event) VALUES(?,?,?)")
        .params(project, task, event)
        .update();
    CheckpointParentOrigin.acknowledge(db, next, write.ack);
    write.acknowledgements = CheckpointParentOrigin.acknowledgedCommands(db, next, write.ack);
    return new SaveResult(next, own ? SaveStatus.COMMITTED : SaveStatus.PARTICIPATING);
  }

  private static Head head(JdbcClient client, String project, String task) {
    return client
        .sql("SELECT revision,owner,lease_run FROM checkpoint_heads WHERE project=? AND task=?")
        .params(project, task)
        .query((row, index) -> new Head(row.getLong(1), row.getString(2), row.getString(3)))
        .optional()
        .orElse(null);
  }

  private static DatabaseFileIdentity databaseFile(JdbcClient client) {
    String file =
        client
            .sql("SELECT file FROM pragma_database_list WHERE name='main'")
            .query(String.class)
            .single();
    if (file.isEmpty()) return null;
    try {
      return DatabaseFileIdentity.read(Path.of(file));
    } catch (IOException unavailable) {
      return null;
    }
  }

  private SaveResult reconcileWrite(SaveWrite write, CheckpointSaveTransaction.Attempt attempt) {
    SaveResult confirmed = null;
    var removed = new ArrayList<HistoricalRow>();
    boolean absent = false;
    if (attempt.closed && !SqliteSaveBudget.isCancelled() && stillExists(write.database)) {
      try (var connection = attempt.budget.open(source);
          var lockWait = attempt.budget.limitLocks(connection, true)) {
        connection.setAutoCommit(false);
        var read = JdbcClient.create(new SingleConnectionDataSource(connection, true));
        if (write.database.equals(databaseFile(read))) {
          var next = write.next;
          String project = next.projectId();
          String task = next.taskId();
          var current = head(read, project, task);
          var exact = revision(read, project, task, next.revision());
          boolean key = recordedEvent(read, project, task, write.record.event());
          if (key
              && write.record.equals(exact)
              && current != null
              && current.revision() >= next.revision()
              && write.acknowledgements != null
              && write.acknowledgements.equals(
                  CheckpointParentOrigin.acknowledgedCommands(read, next, write.ack))) {
            var expectedHead = write.before == null ? new Head(0, null, null) : write.before;
            confirmed =
                new SaveResult(
                    next,
                    current.equals(expectedHead.at(next.revision()))
                        ? SaveStatus.COMMITTED
                        : SaveStatus.SUPERSEDED);
            for (var candidate : write.removed)
              if (revision(read, candidate.project(), candidate.task(), candidate.revision())
                  == null) removed.add(candidate);
          } else {
            absent =
                attempt.rolledBack
                    && !key
                    && exact == null
                    && Objects.equals(write.before, current)
                    && !CheckpointParentOrigin.hasAcknowledgement(read, next, write.ack);
          }
          if (!write.database.equals(databaseFile(read))) {
            confirmed = null;
            absent = false;
          }
        }
      } catch (SQLException | RuntimeException failure) {
        attempt.budget.logFailure(LOG, "checkpoint.read_back", failure, "unknown");
        attempt.failed(new IllegalStateException("Could not verify checkpoint save", failure));
        confirmed = null;
        absent = false;
      }
    }
    if (!SqliteSaveBudget.isCancelled()) {
      if (absent) return null;
      if (confirmed != null) {
        attempt.budget.logFailure(LOG, attempt.failureStage, attempt.failure, "committed");
        releaseReferences(removed);
        return confirmed;
      }
    }
    attempt.budget.logFailure(LOG, attempt.failureStage, attempt.failure, "unknown");
    var error =
        new CheckpointException(
            CheckpointException.Code.RECONCILIATION_REQUIRED, "Checkpoint save outcome is unknown");
    var safeCause = SqliteSaveBudget.safeCause(attempt.failure);
    if (safeCause != null) error.initCause(safeCause);
    throw error;
  }

  private static boolean stillExists(DatabaseFileIdentity expected) {
    if (expected == null) return false;
    try {
      return expected.equals(DatabaseFileIdentity.read(expected.path()));
    } catch (IOException unavailable) {
      return false;
    }
  }

  private static SavedRevision revision(
      JdbcClient client, String project, String task, long revision) {
    return client
        .sql(
            "SELECT event,snapshot,created FROM checkpoint_revisions WHERE project=? AND task=? AND"
                + " revision=?")
        .params(project, task, revision)
        .query(PersistentCheckpointRepository::savedRevision)
        .optional()
        .orElse(null);
  }

  /** 作業の中断と再開で用いる履歴使用状況を返す。 */
  public CheckpointHistory.Usage historyUsage() {
    return db.sql("SELECT revisions,bytes,keys FROM checkpoint_history_usage WHERE id=1")
        .query((row, index) ->
            new CheckpointHistory.Usage(
                row.getLong("revisions"),
                row.getLong("keys"),
                row.getLong("bytes"),
                settings.getMaxRevisions(),
                settings.getMaxBytes()))
        .single();
  }

  /**
   * 作業の中断と再開で用いる後片付け履歴を返す。
   *
   * <p>Preview and apply share the same eligibility rules; apply re-evaluates under SQLite's writer
   * lock.
   */
  public CheckpointHistory.Cleanup cleanupHistory(boolean apply) {
    return cleanupHistory(apply, false);
  }

  /** 作業の中断と再開で用いる後片付け履歴を返す。 */
  public CheckpointHistory.Cleanup cleanupHistory(boolean apply, boolean force) {
    if (force) return clearHistory(apply);
    var removed = new ArrayList<HistoricalRow>();
    var result =
        transaction.execute(tx -> {
          if (apply) db.sql("UPDATE checkpoint_heads SET revision=revision").update();
          var before = historyUsage();
          var history = historyCandidates(null);
          long bytes = 0;
          for (var row : history.rows()) {
            bytes += row.bytes();
            if (apply) {
              remove(row);
              removed.add(row);
            }
          }
          return new CheckpointHistory.Cleanup(
              history.rows().size(),
              bytes,
              history.protectedTasks(),
              before,
              afterRemoval(before, history.rows().size(), bytes),
              apply,
              history.protectedRevisions(),
              history.protectedBytes());
        });
    releaseReferences(removed);
    return result;
  }

  /**
   * 保持している情報を初期状態へ戻すため、履歴を消去する。
   *
   * <p>Explicit reset of checkpoint snapshots/heads; durable replay keys and approval receipts
   * survive.
   */
  private CheckpointHistory.Cleanup clearHistory(boolean apply) {
    var removed = new ArrayList<HistoricalRow>();
    var result =
        transaction.execute(tx -> {
          if (apply) db.sql("UPDATE checkpoint_heads SET revision=revision").update();
          var before = historyUsage();
          if (apply) {
            removed.addAll(
                db.sql(
                        "SELECT project,task,revision,length(CAST(snapshot AS BLOB)) AS bytes,created,CASE WHEN json_valid(snapshot) THEN json_type(snapshot,'$.progress.protocolHistory')='object' ELSE 0 END AS protocol FROM checkpoint_revisions")
                    .query((row, index) ->
                        new HistoricalRow(
                            row.getString("project"),
                            row.getString("task"),
                            row.getLong("revision"),
                            row.getLong("bytes"),
                            row.getString("created"),
                            row.getBoolean("protocol")))
                    .list());
            db.sql("DELETE FROM checkpoint_revisions").update();
            db.sql("DELETE FROM checkpoint_heads").update();
          }
          return new CheckpointHistory.Cleanup(
              before.revisions(),
              before.snapshotBytes(),
              0,
              before,
              new CheckpointHistory.Usage(
                  0, before.eventKeys(), 0, before.maxRevisions(), before.maxBytes()),
              apply,
              0,
              0,
              true);
        });
    releaseReferences(removed);
    return result;
  }

  /** 作業の中断と再開において、recordedイベントに該当するか判定する。 */
  public boolean recordedEvent(String project, String task, String event) {
    return recordedEvent(db, project, task, event);
  }

  private static boolean recordedEvent(
      JdbcClient client, String project, String task, String event) {
    return client
            .sql(
                "SELECT EXISTS(SELECT 1 FROM checkpoint_event_keys WHERE project=? AND task=? AND"
                    + " event=?)")
            .params(project, task, event)
            .query(Integer.class)
            .single()
        != 0;
  }

  /**
   * 作業の中断と再開で受け渡すタスクキーを表す。
   *
   * @param project プロジェクト
   * @param task タスク
   */
  private record TaskKey(String project, String task) {}

  /**
   * 作業の中断と再開で受け渡す改訂番号キーを表す。
   *
   * @param project プロジェクト
   * @param task タスク
   * @param revision 改訂番号
   */
  private record RevisionKey(String project, String task, long revision) {}

  /**
   * 作業の中断と再開で受け渡すHistorical行を表す。
   *
   * @param project プロジェクト
   * @param task タスク
   * @param revision 改訂番号
   * @param bytes バイト数
   * @param created 作成
   */
  private record HistoricalRow(
      String project, String task, long revision, long bytes, String created, boolean protocol) {}

  /**
   * 作業の中断と再開で受け渡す履歴候補一覧を表す。
   *
   * @param rows 行一覧
   * @param protectedTasks 保護されたタスク一覧
   * @param protectedRevisions 保護された改訂一覧
   * @param protectedBytes 保護されたバイト数
   */
  private record HistoryCandidates(
      List<HistoricalRow> rows,
      long protectedTasks,
      long protectedRevisions,
      long protectedBytes) {}

  /**
   * 作業の中断と再開で受け渡す承認参照先を表す。
   *
   * @param project プロジェクト
   * @param task タスク
   * @param run 実行
   * @param session 会話
   * @param root 作業ルート
   */
  private record ApprovalReference(
      String project, String task, String run, String session, String root) {}

  /**
   * 作業の中断と再開で用いる履歴候補一覧を返す。
   *
   * <p>Called under the save/apply writer lock, or the preview's consistent read transaction.
   */
  private HistoryCandidates historyCandidates(PersistentCheckpoint incoming) {
    var protectedRevisions = new HashSet<RevisionKey>();
    // The raw-results revision of a managed Goal remains part of its ACK proof, even after a new
    // head.
    if (db.sql(
                "SELECT count(*) FROM sqlite_schema WHERE type='table' AND name='checkpoint_parent_steps'")
            .query(Integer.class)
            .single()
        != 0) {
      protectedRevisions.addAll(
          db.sql(
                  """
                  SELECT p.project,p.task,s.ack FROM checkpoint_parent_origins p
                  JOIN checkpoint_parent_steps s USING(root)
                  WHERE p.authority GLOB 'goal/v2/*' AND s.ack IS NOT NULL
                  """)
              .query((row, index) ->
                  new RevisionKey(row.getString(1), row.getString(2), row.getLong(3)))
              .list());
    }
    var heads = new HashMap<TaskKey, Long>();
    // Snapshots are self-contained. A live lease or WAITING_APPROVAL never pins an entire task.
    db.sql(
            "SELECT h.project,h.task,h.revision,r.snapshot FROM checkpoint_heads h LEFT JOIN checkpoint_revisions r ON r.project=h.project AND r.task=h.task AND r.revision=h.revision WHERE h.revision>0")
        .query((row, index) -> {
          var key = new TaskKey(row.getString("project"), row.getString("task"));
          long revision = row.getLong("revision");
          heads.put(key, revision);
          try {
            var head =
                decode(new Row(revision, row.getString("snapshot")), key.project(), key.task());
            if (!replaces(incoming, key)) protectState(protectedRevisions, head);
          } catch (RuntimeException damaged) {
            // Keep the actual damaged head and the newest usable fallback, not all damaged
            // history.
            protectedRevisions.add(new RevisionKey(key.project(), key.task(), revision));
            try (var history = rows(key.project(), key.task())) {
              var iterator = history.iterator();
              while (iterator.hasNext())
                try {
                  protectState(
                      protectedRevisions, decode(iterator.next(), key.project(), key.task()));
                  break;
                } catch (RuntimeException invalid) {
                  /* Continue to the newest usable fallback. */
                }
            }
          }
          return key;
        })
        .list();
    if (incoming != null) protectResumeSource(protectedRevisions, incoming);
    if (db.sql(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='approval_continuations'")
                .query(Long.class)
                .single()
            > 0
        && db.sql(
                    "SELECT EXISTS(SELECT 1 FROM approval_continuations WHERE state NOT IN ('COMPLETED','CANCELLED','DENIED'))")
                .query(Integer.class)
                .single()
            != 0) {
      // Old databases/tests may only contain a Run identity; modern receipts also scope its owner.
      boolean hasDocument =
          db.sql(
                      "SELECT COUNT(*) FROM pragma_table_info('approval_continuations') WHERE name='document'")
                  .query(Integer.class)
                  .single()
              > 0;
      String ownerScope =
          """
          AND (json_extract(a.document,'$.owner.projectId') IS NULL
            OR (json_extract(a.document,'$.owner.projectId')=r.project
              AND (json_extract(a.document,'$.owner.conversationId') IS NULL
                OR json_extract(a.document,'$.owner.conversationId')=json_extract(r.snapshot,'$.sessionId'))))
          """;
      String approvalRows =
          hasDocument
              ? "SELECT run,state,CASE WHEN json_valid(document) THEN document END AS document FROM approval_continuations"
              : "SELECT run,state,NULL AS document FROM approval_continuations";
      var references =
          db.sql(
                  """
                  WITH snapshots AS MATERIALIZED (
                    SELECT project,task,CASE WHEN json_valid(snapshot) THEN snapshot END AS snapshot
                    FROM checkpoint_revisions), approvals AS MATERIALIZED (
                  """
                      + approvalRows
                      + """
                      )
                      SELECT DISTINCT r.project,r.task,a.run,json_extract(a.document,'$.owner.conversationId') AS session,
                        json_extract(a.document,'$.owner.projectRoot') AS root FROM snapshots r
                      JOIN approvals a ON a.run=json_extract(CASE WHEN json_valid(r.snapshot) THEN r.snapshot END,'$.runId')
                        OR a.run=json_extract(CASE WHEN json_valid(r.snapshot) THEN r.snapshot END,'$.originalRunId')
                        OR a.run=json_extract(CASE WHEN json_valid(r.snapshot) THEN r.snapshot END,'$.resumedFromRunId')
                      WHERE a.state NOT IN ('COMPLETED','CANCELLED','DENIED')
                      """
                      + ownerScope)
              .query((row, index) ->
                  new ApprovalReference(
                      row.getString(1),
                      row.getString(2),
                      row.getString(3),
                      row.getString(4),
                      row.getString(5)))
              .list();
      for (var reference : references) {
        // The new snapshot can replace this Run's old anchor in the very same transaction.
        if (replaces(incoming, new TaskKey(reference.project(), reference.task()))
            && incoming.runId().equals(reference.run())
            && approvalOwnerMatches(reference, incoming)) continue;
        protectApprovalRun(protectedRevisions, reference);
      }
    }
    var rows = new ArrayList<HistoricalRow>();
    var protectedTasks = new HashSet<TaskKey>();
    long protectedCount = 0, protectedBytes = 0;
    var all =
        db.sql(
                "SELECT project,task,revision,length(CAST(snapshot AS BLOB)) AS bytes,created,CASE WHEN json_valid(snapshot) THEN json_type(snapshot,'$.progress.protocolHistory')='object' ELSE 0 END AS protocol FROM checkpoint_revisions")
            .query((row, index) ->
                new HistoricalRow(
                    row.getString("project"),
                    row.getString("task"),
                    row.getLong("revision"),
                    row.getLong("bytes"),
                    row.getString("created"),
                    row.getBoolean("protocol")))
            .list();
    for (var row : all) {
      var task = new TaskKey(row.project(), row.task());
      Long head = heads.get(task);
      // Orphans/future revisions cannot be classified safely and remain available for repair.
      if (head == null
          || row.revision() > head
          || protectedRevisions.contains(
              new RevisionKey(row.project(), row.task(), row.revision()))) {
        protectedTasks.add(task);
        protectedCount++;
        protectedBytes += row.bytes();
      } else rows.add(row);
    }
    rows.sort(
        Comparator.comparing((HistoricalRow row) -> historyTime(row.created()))
            .thenComparing(HistoricalRow::project)
            .thenComparing(HistoricalRow::task)
            .thenComparingLong(HistoricalRow::revision));
    return new HistoryCandidates(
        List.copyOf(rows), protectedTasks.size(), protectedCount, protectedBytes);
  }

  /** 作業の中断と再開において、replacesに該当するか判定する。 */
  private boolean replaces(PersistentCheckpoint incoming, TaskKey task) {
    // Unknown schemas must not evict the last readable state. Deletions and insert commit together.
    return incoming != null
        && incoming.schemaVersion() == 1
        && incoming.projectId().equals(task.project())
        && incoming.taskId().equals(task.task());
  }

  /** 作業の中断と再開に関する保護状態を処理する。 */
  private void protectState(Set<RevisionKey> protectedRevisions, PersistentCheckpoint state) {
    protectedRevisions.add(new RevisionKey(state.projectId(), state.taskId(), state.revision()));
    protectResumeSource(protectedRevisions, state);
  }

  /** 作業の中断と再開に関する保護再開取得元を処理する。 */
  private void protectResumeSource(
      Set<RevisionKey> protectedRevisions, PersistentCheckpoint state) {
    // This is lineage, not an incremental snapshot chain: do not recursively pin all ancestors.
    if (state.resumedFromRevision() != null && state.resumedFromRevision() > 0)
      protectedRevisions.add(
          new RevisionKey(state.projectId(), state.taskId(), state.resumedFromRevision()));
  }

  /** 作業の中断と再開に関する保護承認実行を処理する。 */
  private void protectApprovalRun(
      Set<RevisionKey> protectedRevisions, ApprovalReference reference) {
    for (String field : List.of("runId", "originalRunId", "resumedFromRunId")) {
      var matches =
          db.sql(
                  "SELECT revision,snapshot FROM checkpoint_revisions WHERE project=? AND task=? AND json_extract(CASE WHEN json_valid(snapshot) THEN snapshot END,'$."
                      + field
                      + "')=? ORDER BY revision DESC")
              .params(reference.project(), reference.task(), reference.run())
              .query((row, index) -> new Row(row.getLong(1), row.getString(2)));
      try (var history = matches.stream()) {
        var iterator = history.iterator();
        while (iterator.hasNext())
          try {
            var state = decode(iterator.next(), reference.project(), reference.task());
            if (approvalOwnerMatches(reference, state)) {
              protectState(protectedRevisions, state);
              return;
            }
          } catch (RuntimeException invalid) {
            /* Preserve the newest valid anchor, never a whole Run's history. */
          }
      }
    }
  }

  /** 作業の中断と再開において、承認所有者一致結果に該当するか判定する。 */
  private boolean approvalOwnerMatches(ApprovalReference reference, PersistentCheckpoint state) {
    if (reference.session() != null && !reference.session().equals(state.sessionId())) return false;
    if (reference.root() == null) return true;
    try {
      // Jackson stores a Path as a file URI; checkpoint.projectRoot is the native path string.
      var root =
          reference.root().startsWith("file:")
              ? java.nio.file.Path.of(java.net.URI.create(reference.root()))
              : java.nio.file.Path.of(reference.root());
      return root.toAbsolutePath()
          .normalize()
          .equals(java.nio.file.Path.of(state.projectRoot()).toAbsolutePath().normalize());
    } catch (RuntimeException invalid) {
      return true;
    } // A damaged receipt must not cause evidence deletion.
  }

  /** 作業の中断と再開で用いる履歴時刻を返す。 */
  private Instant historyTime(String created) {
    try {
      return Instant.parse(created);
    } catch (RuntimeException invalid) {
      return Instant.MAX;
    }
  }

  /** 作業の中断と再開において、exceedsに該当するか判定する。 */
  private boolean exceeds(CheckpointHistory.Usage usage, long incomingBytes) {
    return usage.revisions() >= usage.maxRevisions()
        || incomingBytes > usage.maxBytes() - usage.snapshotBytes();
  }

  /** 実行結果を後続の処理へ渡すため、Removalを反映する。 */
  private CheckpointHistory.Usage afterRemoval(
      CheckpointHistory.Usage usage, long count, long bytes) {
    return new CheckpointHistory.Usage(
        usage.revisions() - count,
        usage.eventKeys(),
        usage.snapshotBytes() - bytes,
        usage.maxRevisions(),
        usage.maxBytes());
  }

  /** 指定された対象を管理から取り除く。 */
  private void remove(HistoricalRow row) {
    db.sql("DELETE FROM checkpoint_revisions WHERE project=? AND task=? AND revision=?")
        .params(row.project(), row.task(), row.revision())
        .update();
    // Keep deduplication keys: a late event must never resurrect a removed revision or side effect.
  }

  /** 後続の処理が利用できるよう、参照先一覧を解放する。 */
  private void releaseReferences(List<HistoricalRow> removed) {
    var protocolOwners =
        removed.stream()
            .filter(HistoricalRow::protocol)
            .map(row ->
                dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.checkpointOwner(
                    row.project(), row.task(), row.revision()))
            .toList();
    if (!protocolOwners.isEmpty())
      try {
        protocolPayloads().releaseCheckpointHistory(protocolOwners);
      } catch (RuntimeException unavailable) {
        // Failed cleanup keeps extra pins; it cannot expose live checkpoint evidence to GC.
      }
    if (checkpointReferences != null && !removed.isEmpty())
      try {
        checkpointReferences
            .release()
            .accept(
                removed.stream()
                    .map(row -> row.project() + ":" + row.task() + ":" + row.revision())
                    .toList());
      } catch (RuntimeException unavailable) {
        /* Cross-DB failure leaves extra protection, never unprotected live evidence. */
      }
  }

  /** 作業の中断と再開において、確保に該当するか判定する。 */
  public boolean acquire(String project, String task, String run) {
    return Boolean.TRUE.equals(
        transaction.execute(tx -> {
          db.sql("UPDATE checkpoint_heads SET revision=revision WHERE project=? AND task=?")
              .params(project, task)
              .update();
          var owner =
              db.sql("SELECT owner FROM checkpoint_heads WHERE project=? AND task=?")
                  .params(project, task)
                  .query(String.class)
                  .optional();
          if (owner.isPresent() && alive(owner.get())) return false;
          return db.sql(
                      "UPDATE checkpoint_heads SET owner=?,lease_run=? WHERE project=? AND task=?")
                  .params(OWNER, run, project, task)
                  .update()
              == 1;
        }));
  }

  /** 作業の中断と再開において、leasedに該当するか判定する。 */
  boolean holds(String project, String task, long revision, String run) {
    return db.sql(
            "SELECT EXISTS(SELECT 1 FROM checkpoint_heads WHERE project=? AND task=? AND revision=? AND owner=? AND lease_run=?)")
        .params(project, task, revision, OWNER, run)
        .query(Boolean.class)
        .single();
  }

  public boolean leased(String project, String task) {
    return db.sql("SELECT owner FROM checkpoint_heads WHERE project=? AND task=?")
        .params(project, task)
        .query(String.class)
        .optional()
        .map(PersistentCheckpointRepository::alive)
        .orElse(false);
  }

  /** 後続の処理が利用できるよう、保存される再開用の記録保存と検索の窓口を解放する。 */
  public void release(String project, String task, String run) {
    db.sql(
            "UPDATE checkpoint_heads SET owner=NULL,lease_run=NULL WHERE project=? AND task=? AND owner=? AND lease_run=?")
        .params(project, task, OWNER, run)
        .update();
  }

  /** 作業の中断と再開において、稼働中に該当するか判定する。 */
  static boolean alive(String owner) {
    try {
      var parts = owner.split("@", 2);
      return ProcessHandle.of(Long.parseLong(parts[0]))
          .filter(ProcessHandle::isAlive)
          .flatMap(p -> p.info().startInstant())
          .map(i -> i.toString().equals(parts[1]))
          .orElse(false);
    } catch (RuntimeException e) {
      return false;
    }
  }

  /** 作業の中断と再開で用いる項目一覧を返す。 */
  public Map<String, Object> fields(PersistentCheckpoint state) {
    return json.convertValue(state, new com.fasterxml.jackson.core.type.TypeReference<>() {});
  }

  /** 作業の中断と再開で用いる項目一覧を返す。 */
  public PersistentCheckpoint fields(Map<String, Object> fields) {
    return json.convertValue(fields, PersistentCheckpoint.class);
  }

  /**
   * 作業の中断と再開で受け渡す行を表す。
   *
   * @param revision 改訂番号
   * @param snapshot 状態の記録
   */
  private record Row(long revision, String snapshot) {}

  /** 作業の中断と再開で用いる行一覧を返す。 */
  private java.util.stream.Stream<Row> rows(String project, String task) {
    return db
        .sql(
            "SELECT revision,snapshot FROM checkpoint_revisions WHERE project=? AND task=? ORDER BY revision DESC")
        .params(project, task)
        .query((row, index) -> new Row(row.getLong(1), row.getString(2)))
        .stream();
  }

  /** 受け取った形式の内容を復元し、後続の処理で利用できるようにする。 */
  private PersistentCheckpoint decode(Row row, String project, String task) {
    try {
      var state =
          row.snapshot() == null
              ? null
              : json.readValue(row.snapshot(), PersistentCheckpoint.class);
      if (state == null)
        throw new CheckpointException(
            CheckpointException.Code.CORRUPT_CHECKPOINT, "Corrupt checkpoint");
      if (state.schemaVersion() != 1)
        throw new CheckpointException(
            CheckpointException.Code.INCOMPATIBLE_SCHEMA,
            "Unsupported checkpoint schema: " + state.schemaVersion());
      if (state.revision() != row.revision()
          || !state.projectId().equals(project)
          || !state.taskId().equals(task))
        throw new CheckpointException(
            CheckpointException.Code.CORRUPT_CHECKPOINT, "Checkpoint identity/revision mismatch");
      return state;
    } catch (java.io.IOException e) {
      throw new CheckpointException(
          CheckpointException.Code.CORRUPT_CHECKPOINT, "Corrupt checkpoint");
    }
  }

  /** 受け渡し先が扱える形式へ、指定された内容を変換する。 */
  public String encode(PersistentCheckpoint state) {
    try {
      return json.writeValueAsString(state);
    } catch (java.io.IOException e) {
      throw new IllegalStateException("Cannot encode checkpoint", e);
    }
  }
}
