package dev.mikoto2000.rei.core.dependency;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.event.CredentialRedactor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 保存される依存条件を保存・検索するための窓口。
 *
 * <p>Immutable conditions and an acyclic graph: prerequisites can only refer to existing entries.
 */
@Component
public class PersistentDependencyRepository
    implements dev.mikoto2000.rei.secretary.SecretaryDependencies {
  @Override
  public java.util.Optional<dev.mikoto2000.rei.secretary.SecretaryDependencies.Fact> fact(
      String project, String id) {
    try {
      var entry = get(project, id);
      return java.util.Optional.of(
          new dev.mikoto2000.rei.secretary.SecretaryDependencies.Fact(
              entry.state().name(), entry.version()));
    } catch (IllegalArgumentException missing) {
      return java.util.Optional.empty();
    }
  }

  /**
   * 外部条件の待機で受け渡す項目を表す。
   *
   * @param id 識別子
   * @param projectId 所属プロジェクトの識別子
   * @param projectRoot 作業対象のルートディレクトリ
   * @param sessionId 会話の識別子
   * @param spec 仕様
   * @param createdAt 作成日時
   * @param deadline 期限
   * @param state 状態
   * @param reason 理由
   * @param version 形式のバージョン
   * @param answer 回答
   * @param prerequisites 前提条件
   */
  public record Entry(
      String id,
      String projectId,
      String projectRoot,
      String sessionId,
      DependencySpec spec,
      Instant createdAt,
      Instant deadline,
      DependencyState state,
      String reason,
      long version,
      String answer,
      List<String> prerequisites) {
    /** 受け取った情報からEntryを作成する。 */
    public Entry {
      prerequisites = List.copyOf(prerequisites);
    }

    private Entry withPrerequisites(List<String> parents) {
      return parents.isEmpty()
          ? this
          : new Entry(
              id,
              projectId,
              projectRoot,
              sessionId,
              spec,
              createdAt,
              deadline,
              state,
              reason,
              version,
              answer,
              parents);
    }
  }

  /**
   * 外部条件の待機で受け渡す事実を表す。
   *
   * @param eventId イベントの識別子
   * @param dependencyId 依存条件識別子
   * @param projectId 所属プロジェクトの識別子
   * @param sessionId 会話の識別子
   * @param kind 種類
   * @param state 状態
   * @param reason 理由
   * @param version 形式のバージョン
   * @param timestamp 記録日時
   */
  public record Fact(
      String eventId,
      String dependencyId,
      String projectId,
      String sessionId,
      String kind,
      DependencyState state,
      String reason,
      long version,
      Instant timestamp) {}

  /** データベースへのアクセス。 */
  private final JdbcClient db;

  /** 一連の更新。 */
  private final TransactionTemplate transaction;

  /** 期限や記録日時の判定に使う時刻の取得元。 */
  private final Clock clock;

  /** 指定された値や利用先を使って、PersistentDependencyRepositoryを初期化する。 */
  public PersistentDependencyRepository(
      @Qualifier("memoryConsolidationDataSource") DataSource source, Clock clock) {
    db = JdbcClient.create(source);
    transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    this.clock = clock;
    db.sql(
            "CREATE TABLE IF NOT EXISTS agent_dependencies(id TEXT PRIMARY KEY,project TEXT NOT NULL,root TEXT NOT NULL,session TEXT NOT NULL,kind TEXT NOT NULL,target TEXT NOT NULL,expected TEXT,created INTEGER NOT NULL,deadline INTEGER NOT NULL,state TEXT NOT NULL,reason TEXT NOT NULL,version INTEGER NOT NULL,answer TEXT)")
        .update();
    db.sql("CREATE INDEX IF NOT EXISTS agent_dependencies_active ON agent_dependencies(state,id)")
        .update();
    if (!db.sql("PRAGMA table_info(agent_dependencies)")
        .query((rs, n) -> rs.getString("name"))
        .list()
        .contains("creator_run"))
      db.sql("ALTER TABLE agent_dependencies ADD COLUMN creator_run TEXT").update();
    db.sql(
            "CREATE TABLE IF NOT EXISTS agent_dependency_edges(child TEXT NOT NULL,parent TEXT NOT NULL,ordinal INTEGER NOT NULL,PRIMARY KEY(child,parent))")
        .update();
    db.sql(
            "CREATE TABLE IF NOT EXISTS agent_dependency_facts(sequence INTEGER PRIMARY KEY AUTOINCREMENT,event TEXT NOT NULL UNIQUE,dependency TEXT NOT NULL,project TEXT NOT NULL,session TEXT NOT NULL,kind TEXT NOT NULL,state TEXT NOT NULL,reason TEXT NOT NULL,version INTEGER NOT NULL,timestamp INTEGER NOT NULL,sent INTEGER NOT NULL DEFAULT 0,UNIQUE(dependency,version))")
        .update();
    db.sql(
            "CREATE INDEX IF NOT EXISTS agent_dependency_pending_facts ON agent_dependency_facts(sent,sequence)")
        .update();
    db.sql(
            "CREATE INDEX IF NOT EXISTS agent_dependency_fact_history ON agent_dependency_facts(dependency,sequence)")
        .update();
  }

  private static Entry entry(ResultSet rs) throws SQLException {
    return new Entry(
        rs.getString("id"),
        rs.getString("project"),
        rs.getString("root"),
        rs.getString("session"),
        new DependencySpec(
            DependencySpec.Kind.valueOf(rs.getString("kind")),
            rs.getString("target"),
            rs.getString("expected")),
        Instant.ofEpochMilli(rs.getLong("created")),
        Instant.ofEpochMilli(rs.getLong("deadline")),
        DependencyState.valueOf(rs.getString("state")),
        rs.getString("reason"),
        rs.getLong("version"),
        rs.getString("answer"),
        List.of());
  }

  private JdbcClient.StatementSpec selectWithPrerequisites(String selection, String order) {
    // Limit dependency rows before expanding prerequisites to keep page boundaries stable.
    return db.sql(
        "WITH selected AS ("
            + selection
            + ") "
            + """
            SELECT d.*, e.parent AS prerequisite_id
            FROM selected d LEFT JOIN agent_dependency_edges e ON e.child=d.id
            """
            + "ORDER BY "
            + order
            + ", e.ordinal");
  }

  private static final ResultSetExtractor<List<Entry>> ENTRIES =
      rs -> {
        var entries = new ArrayList<Entry>();
        boolean hasRow = rs.next();
        while (hasRow) {
          var dependency = entry(rs);
          var parents = new ArrayList<String>();
          do {
            String parent = rs.getString("prerequisite_id");
            if (parent != null) parents.add(parent);
            hasRow = rs.next();
          } while (hasRow && dependency.id().equals(rs.getString("id")));
          entries.add(dependency.withPrerequisites(parents));
        }
        return entries;
      };

  /** 指定された内容から新しい対象を作成する。 */
  public Entry create(
      AgentRunContext owner, DependencySpec spec, Duration lifetime, List<String> prerequisites) {
    if (owner == null
        || owner.projectId() == null
        || owner.projectId().isBlank()
        || owner.conversationId().isBlank())
      throw new IllegalArgumentException("Owning Project/Session required");
    if (spec == null
        || lifetime == null
        || lifetime.compareTo(Duration.ofSeconds(1)) < 0
        || lifetime.compareTo(Duration.ofDays(366)) > 0)
      throw new IllegalArgumentException("Lifetime must be 1 second..366 days");
    var deps = List.copyOf(prerequisites == null ? List.of() : prerequisites);
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (deps.size() > 16 || new HashSet<>(deps).size() != deps.size())
      throw new IllegalArgumentException("At most 16 unique prerequisites");
    return transaction.execute(status -> {
      for (String id : deps) {
        var parent = get(owner.projectId(), id);
        if (!parent.sessionId().equals(owner.conversationId())
            || !parent.projectRoot().equals(owner.projectRoot().toString()))
          throw new IllegalArgumentException("Prerequisites must share Project/root/Session");
      }
      String id = "dep-" + UUID.randomUUID();
      Instant now = clock.instant();
      String state = deps.isEmpty() ? "WAITING" : "BLOCKED";
      String reason = deps.isEmpty() ? "watch_pending" : "dependency_waiting";
      int inserted =
          db.sql(
                  "INSERT INTO agent_dependencies(id,project,root,session,kind,target,expected,created,deadline,state,reason,version) SELECT ?,?,?,?,?,?,?,?,?,?,?,0 WHERE (SELECT COUNT(*) FROM agent_dependencies WHERE project=? AND state IN ('RUNNING','WAITING','BLOCKED'))<256")
              .params(
                  id,
                  owner.projectId(),
                  owner.projectRoot().toString(),
                  owner.conversationId(),
                  spec.kind().name(),
                  spec.target(),
                  spec.expected(),
                  now.toEpochMilli(),
                  now.plus(lifetime).toEpochMilli(),
                  state,
                  reason,
                  owner.projectId())
              .update();
      if (inserted != 1)
        throw new IllegalStateException("Project active dependency limit reached (256)");
      db.sql("UPDATE agent_dependencies SET creator_run=? WHERE project=? AND id=?")
          .params(owner.runId(), owner.projectId(), id)
          .update();
      for (int i = 0; i < deps.size(); i++)
        db.sql("INSERT INTO agent_dependency_edges(child,parent,ordinal) VALUES(?,?,?)")
            .params(id, deps.get(i), i)
            .update();
      var entry = get(owner.projectId(), id);
      fact(entry);
      return entry;
    });
  }

  /** 指定された対象の情報を、呼び出し元が参照できる形で返す。 */
  public Entry get(String project, String id) {
    var entries =
        selectWithPrerequisites("SELECT * FROM agent_dependencies WHERE project=? AND id=?", "d.id")
            .params(project, id)
            .query(ENTRIES);
    if (entries.isEmpty())
      throw new IllegalArgumentException("Dependency not found in this Project");
    return entries.getFirst();
  }

  /** 外部条件の待機で用いるcreator実行を返す。 */
  public String creatorRun(String project, String id) {
    get(project, id);
    return db.sql("SELECT creator_run FROM agent_dependencies WHERE project=? AND id=?")
        .params(project, id)
        .query(String.class)
        .optional()
        .orElse(null);
  }

  /** 条件に合う対象を一覧にして、呼び出し元が参照できるようにする。 */
  public List<Entry> list(String project) {
    return selectWithPrerequisites(
            "SELECT * FROM agent_dependencies WHERE project=? ORDER BY created DESC,id LIMIT 256",
            "d.created DESC,d.id")
        .param(project)
        .query(ENTRIES);
  }

  /** 外部条件の待機で用いるタスクページを返す。 */
  public List<Entry> taskPage(
      String project, String root, String session, String after, int limit) {
    if (limit < 1 || limit > 101)
      throw new IllegalArgumentException("Invalid projection page limit");
    return selectWithPrerequisites(
            "SELECT * FROM agent_dependencies WHERE project=:project AND root=:root AND (:session"
                + " IS NULL OR session=:session) AND id>:after ORDER BY id LIMIT :limit",
            "d.id")
        .param("project", project)
        .param("root", root)
        .param("session", session)
        .param("after", after)
        .param("limit", limit)
        .query(ENTRIES);
  }

  /** 外部条件の待機で用いる作成別実行を返す。 */
  public List<Entry> createdByRun(String project, String root, String session, String run) {
    return selectWithPrerequisites(
            "SELECT * FROM agent_dependencies WHERE project=:project AND root=:root AND"
                + " session=:session AND creator_run=:run ORDER BY id LIMIT 101",
            "d.id")
        .param("project", project)
        .param("root", root)
        .param("session", session)
        .param("run", run)
        .query(ENTRIES);
  }

  /** 外部条件の待機で用いる活動中変更後を返す。 */
  public List<Entry> activeAfter(String after) {
    return selectWithPrerequisites(
            "SELECT * FROM agent_dependencies WHERE state IN ('RUNNING','WAITING','BLOCKED') AND"
                + " id>? ORDER BY id LIMIT 8",
            "d.id")
        .param(after)
        .query(ENTRIES);
  }

  /** 外部条件の待機において、終端に該当するか判定する。 */
  public static boolean terminal(DependencyState state) {
    return state == DependencyState.COMPLETED
        || state == DependencyState.FAILED
        || state == DependencyState.CANCELLED;
  }

  /** 外部条件の待機で用いる準備を返す。 */
  public Entry prepare(String project, String id) {
    var entry = get(project, id);
    if (terminal(entry.state())) return entry;
    if (!entry.deadline().isAfter(clock.instant()))
      return observe(entry, DependencyState.FAILED, "dependency_deadline_expired");
    boolean waiting = false;
    for (String parentId : entry.prerequisites()) {
      var parent = get(project, parentId);
      if (parent.state() != DependencyState.COMPLETED) {
        if (terminal(parent.state()))
          return observe(entry, DependencyState.BLOCKED, "dependency_failed");
        waiting = true;
      }
    }
    if (waiting) return observe(entry, DependencyState.BLOCKED, "dependency_waiting");
    if (entry.reason().startsWith("dependency_"))
      return observe(entry, DependencyState.WAITING, "watch_pending");
    return entry;
  }

  /** 状況を判断する根拠を得るため、保存される依存条件保存と検索の窓口を観測する。 */
  public Entry observe(Entry expected, DependencyState state, String reason) {
    return observe(expected, state, reason, false);
  }

  /** 状況を判断する根拠を得るため、保存される依存条件保存と検索の窓口を観測する。 */
  private Entry observe(Entry expected, DependencyState state, String reason, boolean strict) {
    return observe(expected, state, reason, strict, () -> {});
  }

  /** The independent receipt must exist before the new event becomes visible. */
  public Entry observeSealed(Entry expected, DependencyState state, String reason, Runnable seal) {
    return observe(expected, state, reason, true, seal);
  }

  public String factIdentity(Entry expected) {
    return db.sql(
            """
            SELECT event,timestamp FROM agent_dependency_facts WHERE dependency=? AND version=?
            AND project=? AND session=? AND kind=? AND state=? AND reason=?
            """)
        .params(
            expected.id(),
            expected.version(),
            expected.projectId(),
            expected.sessionId(),
            expected.spec().kind().name(),
            expected.state().name(),
            expected.reason())
        .query((row, n) -> row.getString(1) + "@" + row.getLong(2))
        .single();
  }

  private Entry observe(
      Entry expected, DependencyState state, String reason, boolean strict, Runnable seal) {
    if (state == null || reason == null || !reason.matches("[a-z_]{1,80}"))
      throw new IllegalArgumentException("Structured observation required");
    return transaction.execute(status -> {
      if (expected.state() == state && expected.reason().equals(reason))
        return get(expected.projectId(), expected.id());
      int changed =
          db.sql(
                  "UPDATE agent_dependencies SET state=?,reason=?,version=version+1 WHERE project=? AND id=? AND version=? AND state IN ('RUNNING','WAITING','BLOCKED')")
              .params(state.name(), reason, expected.projectId(), expected.id(), expected.version())
              .update();
      if (changed == 0 && strict)
        throw new dev.mikoto2000.rei.application.state.OperationConflictException();
      var current = get(expected.projectId(), expected.id());
      if (changed == 1) {
        fact(current);
        seal.run();
      }
      return current;
    });
  }

  /** 対象の実行をキャンセルする。 */
  public Entry cancel(String project, String id) {
    var entry = get(project, id);
    if (terminal(entry.state())) throw new IllegalStateException("Dependency is terminal");
    return observe(entry, DependencyState.CANCELLED, "user_cancelled");
  }

  /** 対象の実行をキャンセルする。 */
  public Entry cancel(String project, String id, long expectedVersion) {
    var entry = get(project, id);
    if (entry.version() != expectedVersion || terminal(entry.state()))
      throw new dev.mikoto2000.rei.application.state.OperationConflictException();
    return observe(entry, DependencyState.CANCELLED, "user_cancelled", true);
  }

  /** 外部条件の待機で用いる回答を返す。 */
  public Entry answer(String project, String id, String text) {
    return answer(project, id, text, null);
  }

  /** 外部条件の待機で用いる回答を返す。 */
  public Entry answer(String project, String id, String text, Long expectedVersion) {
    var entry = prepare(project, id);
    if (expectedVersion != null && entry.version() != expectedVersion)
      throw new dev.mikoto2000.rei.application.state.OperationConflictException();
    if (entry.spec().kind() != DependencySpec.Kind.USER_ANSWER
        || text == null
        || text.isBlank()
        || text.length() > 4096)
      throw new IllegalArgumentException(
          "User-answer dependency and 1..4096 character answer required");
    return transaction.execute(status -> {
      if (db.sql(
                  "UPDATE agent_dependencies SET answer=?,version=version+1 WHERE project=? AND id=? AND version=? AND state IN ('RUNNING','WAITING','BLOCKED')")
              .params(CredentialRedactor.redact(text), project, id, entry.version())
              .update()
          != 1) {
        if (expectedVersion != null)
          throw new dev.mikoto2000.rei.application.state.OperationConflictException();
        throw new IllegalStateException("Dependency is terminal or changed");
      }
      var current = get(project, id);
      fact(current);
      return current;
    });
  }

  /** 外部条件の待機に関する事実を処理する。 */
  private void fact(Entry entry) {
    db.sql(
            "INSERT INTO agent_dependency_facts(event,dependency,project,session,kind,state,reason,version,timestamp) VALUES(?,?,?,?,?,?,?,?,?)")
        .params(
            UUID.randomUUID().toString(),
            entry.id(),
            entry.projectId(),
            entry.sessionId(),
            entry.spec().kind().name(),
            entry.state().name(),
            entry.reason(),
            entry.version(),
            clock.millis())
        .update();
  }

  /** 外部条件の待機で用いる待機中事実一覧を返す。 */
  public List<Fact> pendingFacts() {
    return db.sql("SELECT * FROM agent_dependency_facts WHERE sent=0 ORDER BY sequence LIMIT 16")
        .query((rs, n) ->
            new Fact(
                rs.getString("event"),
                rs.getString("dependency"),
                rs.getString("project"),
                rs.getString("session"),
                rs.getString("kind"),
                DependencyState.valueOf(rs.getString("state")),
                rs.getString("reason"),
                rs.getLong("version"),
                Instant.ofEpochMilli(rs.getLong("timestamp"))))
        .list();
  }

  /** 外部条件の待機に関する確認事実を処理する。 */
  public void ackFact(String event) {
    db.sql("UPDATE agent_dependency_facts SET sent=1 WHERE event=?").param(event).update();
  }

  /** 過去の記録を、条件に従って参照できる形で返す。 */
  public List<Fact> history(String project, String id) {
    get(project, id);
    return db.sql(
            "SELECT * FROM agent_dependency_facts WHERE dependency=? ORDER BY sequence DESC LIMIT 256")
        .param(id)
        .query((rs, n) ->
            new Fact(
                rs.getString("event"),
                id,
                project,
                rs.getString("session"),
                rs.getString("kind"),
                DependencyState.valueOf(rs.getString("state")),
                rs.getString("reason"),
                rs.getLong("version"),
                Instant.ofEpochMilli(rs.getLong("timestamp"))))
        .list();
  }
}
