package dev.mikoto2000.rei.dot;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import dev.mikoto2000.rei.storage.StorageDatabase;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 状態表示要求を保存・検索するための窓口。
 *
 * <p>One serialized application writer. Receipt and resume intent commit together.
 */
public class DotRequestRepository {
  /** データベースへのアクセス。 */
  final StorageDatabase db;

  interface JobWork<T> {
    T run(Connection c) throws SQLException;
  }

  <T> T inspect(JobWork<T> work) {
    return read(work::run);
  }

  <T> T transaction(JobWork<T> work) {
    return db.transaction(work::run);
  }

  <T> T fenced(
      dev.mikoto2000.rei.toolcontract.ParentCommands.DotInstallation boot,
      java.util.function.Supplier<T> action) {
    return boot.dotFence(() -> {
      DotJob.require(db.ownsInstallation(boot));
      return action.get();
    });
  }

  static String digest(String value) {
    return dev.mikoto2000.rei.conversation.ConversationAdmissionStore.hash(value);
  }

  /** 期限や記録日時の判定に使う時刻の取得元。 */
  final Clock clock;

  /** 利用者の状態表示において、親利用可能に該当するか判定する。 */
  static boolean parentAvailable(Connection c, Owner owner) throws SQLException {
    if (owner.run() == null) return true;
    return count(
            c,
            "SELECT count(*) FROM conversation_admissions WHERE run_id=? AND status='WAITING' AND"
                + " json_extract(context,'$.runId')=? AND json_extract(context,'$.projectId')=? AND"
                + " json_extract(context,'$.sessionId')=? AND json_extract(context,'$.root')=? AND"
                + " json_extract(context,'$.mode')='EXCLUSIVE' AND"
                + " json_extract(context,'$.source')!='MCP' AND"
                + " json_extract(context,'$.voiceInput')=0",
            owner.run(),
            owner.run(),
            owner.project(),
            owner.session(),
            owner.root())
        == 1;
  }

  /** 活動中上限／実行待ち上限。 */
  record Delivery(
      String generation,
      String receipt,
      String member,
      String role,
      String definition,
      String epoch) {}

  // Bound only around repository operations by the selected Host. Never set for MCP or the model.
  private static final ScopedValue<String> HOST = ScopedValue.newInstance();

  static <T> T hosted(String id, java.util.function.Supplier<T> work) {
    return ScopedValue.where(HOST, id).call(work::get);
  }

  static boolean managed(String id) {
    return HOST.isBound() && HOST.get().equals(id);
  }

  boolean hostRequest(String project, String id) {
    return read(c ->
        count(
                c,
                "SELECT count(*) FROM dot_requests WHERE id=? AND project=? AND delivery='HOST'",
                id,
                project)
            == 1);
  }

  String fixedReceipt(String id) {
    return inspect(c -> {
      try (var st = c.prepareStatement("SELECT receipt FROM dot_members WHERE request=?")) {
        st.setString(1, id);
        try (var row = st.executeQuery()) {
          DotJob.require(row.next());
          return row.getString(1);
        }
      }
    });
  }

  private final Path directory;

  // A POLL-only repository must reject reuse even without a live ParentBoot.
  private void deliveryFence(String id, String run, boolean reserve) {
    var keys = new java.util.ArrayList<String>();
    keys.add(DotJob.hash("request", id));
    if (run != null) keys.add(DotJob.hash("run", run));
    for (var key : keys) {
      var marker = directory.resolve(".dot-host-" + key);
      if (!java.nio.file.Files.notExists(marker, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        throw new DotException("REQUEST_CONFLICT");
      if (reserve) {
        try (var channel =
            java.nio.channels.FileChannel.open(
                marker,
                java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE)) {
          channel.force(true);
        } catch (java.io.IOException unavailable) {
          throw new DotException("REQUEST_CONFLICT");
        }
      }
    }
  }

  private int activeLimit = 2, queueLimit = 8;

  /** 利用権／結果保持期間／要求保持期間。 */
  private Duration lease = Duration.ofMinutes(30),
      resultRetention = Duration.ofDays(30),
      requestRetention = Duration.ofDays(90);

  /** 指定された値や利用先を使って、DotRequestRepositoryを初期化する。 */
  public DotRequestRepository(Path root, Clock clock) {
    directory = root.toAbsolutePath().normalize();
    db = new StorageDatabase(root);
    this.clock = clock;
  }

  /** 利用者の状態表示に関する上限一覧を処理する。 */
  public void limits(int active, int queue, Duration lease, Duration result, Duration requests) {
    activeLimit = active;
    queueLimit = queue;
    this.lease = lease;
    resultRetention = result;
    requestRetention = requests;
  }

  /**
   * 利用者の状態表示で受け渡す所有者を表す。
   *
   * @param id 識別子
   * @param project プロジェクト
   * @param session 会話
   * @param run 実行
   * @param root 作業ルート
   * @param task タスク
   * @param dependency 依存条件
   * @param status 状態
   * @param expires 有効期限
   * @param validation 検証
   */
  public record Owner(
      String id,
      String project,
      String session,
      String run,
      String root,
      String task,
      String dependency,
      String status,
      long expires,
      String validation) {}

  /** 利用者の状態表示で用いる保存・受け渡しに使うJSON変換を返す。 */
  static String json(Object value) {
    try {
      return StorageDatabase.JSON.writeValueAsString(value);
    } catch (Exception e) {
      throw new DotException("INVALID_ARGUMENT");
    }
  }

  /** 利用者の状態表示で用いる文書を返す。 */
  static Map<String, Object> document(String text) {
    try {
      return text == null
          ? Map.of()
          : StorageDatabase.JSON.readValue(text, new TypeReference<>() {});
    } catch (JsonProcessingException | RuntimeException e) {
      throw new IllegalStateException("Invalid saved Dot document");
    }
  }

  /** 指定された変更を、管理中の情報へ反映する。 */
  static int update(Connection c, String sql, Object... values) throws SQLException {
    try (var s = c.prepareStatement(sql)) {
      for (int i = 0; i < values.length; i++) s.setObject(i + 1, values[i]);
      return s.executeUpdate();
    }
  }

  /** 対象の規模を判断するため、状態表示要求保存と検索の窓口を数える。 */
  static long count(Connection c, String sql, Object... values) throws SQLException {
    try (var s = c.prepareStatement(sql)) {
      for (int i = 0; i < values.length; i++) s.setObject(i + 1, values[i]);
      try (var r = s.executeQuery()) {
        r.next();
        return r.getLong(1);
      }
    }
  }

  /** 利用者の状態表示で用いる所有者を返す。 */
  static Owner owner(Connection c, String project, String id) throws SQLException {
    try (var s =
        c.prepareStatement(
            "SELECT *,EXISTS(SELECT 1 FROM dot_members WHERE request=dot_requests.id) AS fixed FROM dot_requests WHERE id=? AND project=?")) {
      s.setString(1, id);
      s.setString(2, project);
      try (var r = s.executeQuery()) {
        if (!r.next()
            || !(managed(id) ? "HOST" : "POLL").equals(r.getString("delivery"))
            || managed(id) != r.getBoolean("fixed")) throw new DotException("NOT_FOUND");
        return new Owner(
            id,
            project,
            r.getString("session"),
            r.getString("run"),
            r.getString("root"),
            r.getString("task"),
            r.getString("dependency"),
            r.getString("status"),
            r.getLong("expires"),
            r.getString("validation"));
      }
    }
  }

  /** 利用者の状態表示で用いる所有者を返す。 */
  public Owner owner(String project, String id) {
    maintain();
    return read(c -> owner(c, project, id));
  }

  /** 利用者の状態表示で用いる続きの取得位置キーを返す。 */
  public byte[] cursorKey() {
    return read(c -> {
      try (var s = c.createStatement();
          var r = s.executeQuery("SELECT value FROM mcp_settings WHERE name='cursor_key'")) {
        if (!r.next()) throw new IllegalStateException("Missing cursor key");
        return HexFormat.of().parseHex(r.getString(1));
      }
    });
  }

  /** 利用者の状態表示で用いるプロジェクトを返す。 */
  public Optional<String> project(String id) {
    return read(c -> {
      try (var s =
          c.prepareStatement(
              "SELECT project FROM dot_requests WHERE id=? AND delivery='POLL' AND NOT EXISTS(SELECT 1 FROM dot_members WHERE request=dot_requests.id)")) {
        s.setString(1, id);
        try (var r = s.executeQuery()) {
          return r.next() ? Optional.of(r.getString(1)) : Optional.empty();
        }
      }
    });
  }

  /** 利用者の状態表示に関する監査記録を処理する。 */
  void audit(
      Connection c, String id, String project, String actor, String operation, String outcome)
      throws SQLException {
    update(
        c,
        "INSERT INTO dot_audit VALUES(?,?,?,?,?,?,?)",
        UUID.randomUUID().toString(),
        id,
        project,
        actor,
        operation,
        outcome,
        clock.millis());
  }

  /** 利用者の状態表示に関する監査記録を処理する。 */
  public void audit(String project, String id, String actor, String operation, String outcome) {
    db.transaction(c -> {
      audit(c, id, project, actor, operation, outcome);
      return null;
    });
  }

  /** 指定された内容から新しい対象を作成する。 */
  public Map<String, Object> create(
      String project,
      String session,
      String run,
      String root,
      Map<String, Object> publication,
      Duration timeout) {
    return create(project, session, run, root, publication, timeout, null);
  }

  /** 指定された内容から新しい対象を作成する。 */
  public Map<String, Object> create(
      String project,
      String session,
      String run,
      String root,
      Map<String, Object> publication,
      Duration timeout,
      String requestId) {
    return create(project, session, run, root, publication, timeout, requestId, null, null);
  }

  Map<String, Object> create(
      String project,
      String session,
      String run,
      String root,
      Map<String, Object> publication,
      Duration timeout,
      String requestId,
      Delivery delivery,
      DotHost selected) {
    DotJob.require((selected != null) == (delivery != null));
    if ((delivery != null) != managed(requestId)) throw new DotException("REQUEST_CONFLICT");
    if (timeout == null
        || timeout.compareTo(Duration.ofSeconds(1)) < 0
        || timeout.compareTo(Duration.ofHours(24)) > 0) throw new DotException("INVALID_ARGUMENT");
    maintain();
    String id =
        requestId == null
            ? UUID.randomUUID().toString()
            : DotPayload.id(Map.of("request_id", requestId), "request_id");
    String fingerprint =
        dev.mikoto2000.rei.conversation.ConversationAdmissionStore.hash(
            json(Arrays.asList(project, session, run, root, publication, timeout.toMillis())));
    String creation =
        delivery == null
            ? fingerprint
            : dev.mikoto2000.rei.conversation.ConversationAdmissionStore.hash(
                json(List.of(id, fingerprint, delivery)));
    return db.transaction(c -> {
      if (delivery == null) deliveryFence(id, run, false);
      try (var query =
          c.prepareStatement("SELECT project,creation_fingerprint FROM dot_requests WHERE id=?")) {
        query.setString(1, id);
        try (var existing = query.executeQuery()) {
          if (existing.next()) {
            if (!project.equals(existing.getString(1)) || !creation.equals(existing.getString(2)))
              throw new DotException("REQUEST_CONFLICT");
            audit(c, id, project, "human", "CREATE", "REPLAYED");
            return get(c, project, id);
          }
        }
      }
      if (count(
              c,
              "SELECT count(*) FROM dot_requests WHERE status IN"
                  + " ('PENDING','CLAIMED','RESULT_RECEIVED','UNKNOWN')")
          >= activeLimit + queueLimit) throw new DotException("CAPACITY_EXCEEDED");
      if (run != null && count(c, "SELECT count(*) FROM dot_requests WHERE run=?", run) > 0)
        throw new DotException("DELEGATION_ALREADY_USED");
      update(
          c,
          "INSERT INTO"
              + " dot_requests(id,project,session,run,root,publication,status,created,expires,published,creation_fingerprint,delivery)"
              + " VALUES(?,?,?,?,?,?,'PENDING',?,?,?,?,?)",
          id,
          project,
          session,
          run,
          root,
          json(publication),
          clock.millis(),
          clock.instant().plus(timeout).toEpochMilli(),
          run == null ? 1 : 0,
          creation,
          delivery == null ? "POLL" : "HOST");
      if (delivery != null) {
        update(
            c,
            "INSERT INTO dot_members(request,generation,receipt,member,role,ordinal,definition,epoch) VALUES(?,?,?,?,?,0,?,?)",
            id,
            delivery.generation(),
            delivery.receipt(),
            delivery.member(),
            delivery.role(),
            delivery.definition(),
            delivery.epoch());
        deliveryFence(id, run, true);
        selected.origin(owner(c, project, id), delivery.receipt());
      }
      audit(c, id, project, run == null ? "human" : "parent-llm", "CREATE", "PENDING");
      return get(c, project, id);
    });
  }

  /** 条件に合う対象を一覧にして、呼び出し元が参照できるようにする。 */
  public List<Map<String, Object>> list(
      Set<String> projects, String status, String after, int limit) {
    if (limit < 1
        || limit > 20
        || status == null
        || !Set.of(
                "PENDING",
                "CLAIMED",
                "RESULT_RECEIVED",
                "VERIFIED",
                "PARTIALLY_VERIFIED",
                "REJECTED",
                "FAILED",
                "CANCELLED",
                "EXPIRED",
                "UNKNOWN")
            .contains(status)) throw new DotException("INVALID_ARGUMENT");
    maintain();
    if (projects.isEmpty()) return List.of();
    return read(c -> {
      var out = new ArrayList<Map<String, Object>>();
      try (var s =
          c.prepareStatement(
              """
              SELECT id,project,publication,status,created,expires FROM dot_requests
              WHERE project IN (SELECT value FROM json_each(?)) AND delivery='POLL' AND NOT EXISTS(SELECT 1 FROM dot_members WHERE request=dot_requests.id)
                AND status=? AND id>? AND publication IS NOT NULL AND published=1
              ORDER BY id LIMIT ?
              """)) {
        s.setString(1, StorageDatabase.JSON.writeValueAsString(projects));
        s.setString(2, status);
        s.setString(3, after == null ? "" : after);
        s.setInt(4, limit);
        try (var r = s.executeQuery()) {
          while (r.next())
            out.add(
                Map.of(
                    "request_id",
                    r.getString("id"),
                    "project_id",
                    r.getString("project"),
                    "category",
                    document(r.getString("publication")).get("category"),
                    "status",
                    r.getString("status"),
                    "created_at",
                    Instant.ofEpochMilli(r.getLong("created")).toString(),
                    "expires_at",
                    Instant.ofEpochMilli(r.getLong("expires")).toString()));
        }
      }
      return List.copyOf(out);
    });
  }

  /** 指定された対象の情報を、呼び出し元が参照できる形で返す。 */
  private Map<String, Object> get(Connection c, String project, String id) throws SQLException {
    owner(c, project, id);
    try (var s =
        c.prepareStatement(
            "SELECT q.*,i.status AS resume_status,i.run AS resume_run FROM dot_requests q LEFT JOIN"
                + " dot_resume_intents i ON q.id=i.request WHERE q.id=? AND q.project=?")) {
      s.setString(1, id);
      s.setString(2, project);
      try (var r = s.executeQuery()) {
        r.next();
        if (r.getString("publication") == null) throw new DotException("REQUEST_EXPIRED");
        var out = new LinkedHashMap<String, Object>(document(r.getString("publication")));
        out.put("schema_version", 1);
        out.put("request_id", id);
        out.put("project_id", project);
        out.put("status", r.getString("status"));
        out.put("created_at", Instant.ofEpochMilli(r.getLong("created")).toString());
        out.put("expires_at", Instant.ofEpochMilli(r.getLong("expires")).toString());
        out.put("validation_status", r.getString("validation"));
        out.put("resume_status", Objects.toString(r.getString("resume_status"), "NOT_REQUESTED"));
        return out;
      }
    }
  }

  /** 指定された対象の情報を、呼び出し元が参照できる形で返す。 */
  public Map<String, Object> get(String project, String id) {
    maintain();
    return read(c -> get(c, project, id));
  }

  /** 対象を処理する担当を決めるため、状態表示要求保存と検索の窓口の利用権を確保する。 */
  public Map<String, Object> claim(String project, String id, String claim) {
    maintain();
    return claim(project, id, claim, 0, null);
  }

  Map<String, Object> claim(String project, String id, String claim, long revision, Runnable seal) {
    DotJob.require(managed(id) == (seal != null));

    return db.transaction(c -> {
      var o = owner(c, project, id);
      if (seal == null) deliveryFence(id, o.run(), false);
      try (var s = c.prepareStatement("SELECT claim,claim_json FROM dot_requests WHERE id=?")) {
        s.setString(1, id);
        try (var r = s.executeQuery()) {
          r.next();
          if (claim.equals(r.getString(1))) return document(r.getString(2));
          if (r.getString(1) != null) throw new DotException("CLAIM_CONFLICT");
        }
      }
      if (count(
              c,
              "SELECT count(*) FROM dot_requests WHERE id=? AND published=?",
              id,
              managed(id) ? 2 : 1)
          != 1) throw new DotException("NOT_FOUND");
      if (!parentAvailable(c, o)) throw new DotException("PARENT_NOT_WAITING");
      if (!o.status().equals("PENDING") || o.expires() <= clock.millis())
        throw new DotException("REQUEST_NOT_PENDING");
      if (count(
              c,
              "SELECT count(*) FROM dot_requests WHERE status IN"
                  + " ('CLAIMED','RESULT_RECEIVED','UNKNOWN')")
          >= activeLimit) throw new DotException("CAPACITY_EXCEEDED");
      long deadline = Math.min(o.expires(), clock.instant().plus(lease).toEpochMilli());
      var response =
          Map.<String, Object>of(
              "schema_version",
              1,
              "request_id",
              id,
              "claim_id",
              claim,
              "status",
              "CLAIMED",
              "lease_expires_at",
              Instant.ofEpochMilli(deadline).toString());
      if (update(
              c,
              "UPDATE dot_requests SET claim=?,claim_json=?,lease=?,status='CLAIMED' WHERE id=?"
                  + " AND status='PENDING'",
              claim,
              json(response),
              deadline,
              id)
          != 1) throw new DotException("CLAIM_CONFLICT");
      audit(c, id, project, managed(id) ? "rei-dot" : "local-mcp", "CLAIM", "CLAIMED");
      if (seal != null) {
        DotJob.require(
            revision > 0
                && update(
                        c,
                        "UPDATE dot_members SET checkpoint=? WHERE request=? AND receipt=? AND stopped=0 AND checkpoint IS NULL",
                        revision,
                        id,
                        claim)
                    == 1);
        // Write the independent fence last, still before SQL commit and publication.
        seal.run();
      }
      return response;
    });
  }

  /** 依頼を受け付け、実行を担当する処理へ引き渡す。 */
  public Map<String, Object> submit(
      String project,
      String id,
      String claim,
      String submission,
      Map<String, Object> result,
      String fingerprint) {
    return submit(project, id, claim, submission, result, fingerprint, null, null);
  }

  Map<String, Object> submit(
      String project,
      String id,
      String claim,
      String submission,
      Map<String, Object> result,
      String fingerprint,
      dev.mikoto2000.rei.toolcontract.ParentCommands.Projection output,
      String proof) {
    if ((output != null) != managed(id)) throw new DotException("CLAIM_MISMATCH");
    maintain();
    return db.transaction(c -> {
      var o = owner(c, project, id);
      try (var s =
          c.prepareStatement(
              "SELECT submission,fingerprint,receipt,result FROM dot_receipts WHERE request=?")) {
        s.setString(1, id);
        try (var r = s.executeQuery()) {
          if (r.next()) {
            if (submission.equals(r.getString(1))
                && fingerprint.equals(r.getString(2))
                && (output == null || json(result).equals(r.getString(4))))
              return document(r.getString(3));
            throw new DotException("SUBMISSION_CONFLICT");
          }
        }
      }
      try (var s = c.prepareStatement("SELECT claim,lease FROM dot_requests WHERE id=?")) {
        s.setString(1, id);
        try (var r = s.executeQuery()) {
          r.next();
          if (!claim.equals(r.getString(1))) throw new DotException("CLAIM_MISMATCH");
          if (r.getLong(2) <= clock.millis()) throw new DotException("LATE_RESULT");
        }
      }
      if (!parentAvailable(c, o)) throw new DotException("PARENT_NOT_WAITING");
      if (!o.status().equals("CLAIMED") || o.expires() <= clock.millis())
        throw new DotException("LATE_RESULT");
      if (count(c, "SELECT count(*) FROM dot_receipts WHERE submission=?", submission) > 0)
        throw new DotException("SUBMISSION_CONFLICT");
      if (output != null
          && update(
                  c,
                  "UPDATE dot_members SET admission=?,child=?,response=?,digest=?,proof=? WHERE request=? AND receipt=? AND stopped=0 AND proof IS NULL",
                  output.receipt(),
                  output.child(),
                  output.reference(),
                  output.digest(),
                  proof,
                  id,
                  claim)
              != 1) throw new DotException("LATE_RESULT");
      var receipt =
          Map.<String, Object>of(
              "schema_version",
              1,
              "request_id",
              id,
              "submission_id",
              submission,
              "receipt_id",
              UUID.randomUUID().toString(),
              "persisted",
              true,
              "validation_status",
              "PENDING_REVIEW",
              "resume_status",
              "NOT_REQUESTED");
      update(
          c,
          "INSERT INTO dot_receipts VALUES(?,?,?,?,?,?)",
          id,
          submission,
          fingerprint,
          json(result),
          json(receipt),
          clock.millis());
      update(
          c,
          "INSERT INTO dot_resume_intents(request,status,run,updated)"
              + " VALUES(?,'NOT_REQUESTED',NULL,?)",
          id,
          clock.millis());
      update(
          c,
          "UPDATE dot_requests SET status='RESULT_RECEIVED',validation='PENDING_REVIEW' WHERE"
              + " id=?",
          id);
      audit(c, id, project, managed(id) ? "rei-dot" : "local-mcp", "RESULT_SUBMIT", "PERSISTED");
      return receipt;
    });
  }

  /** 対象の実行をキャンセルする。 */
  public Map<String, Object> cancel(String project, String id) {
    maintain();
    return db.transaction(c -> {
      var o = owner(c, project, id);
      if (Set.of("VERIFIED", "PARTIALLY_VERIFIED", "REJECTED", "FAILED", "EXPIRED")
          .contains(o.status())) throw new DotException("REQUEST_TERMINAL");
      if (!o.status().equals("CANCELLED")) {
        update(c, "UPDATE dot_requests SET status='CANCELLED' WHERE id=?", id);
        audit(c, id, project, "human", "CANCEL", "CANCELLED");
      }
      update(
          c,
          "UPDATE dot_resume_intents SET status='CANCELLED',updated=? WHERE request=? AND"
              + " status IN ('NOT_REQUESTED','REQUESTED')",
          clock.millis(),
          id);
      return status(c, project, id);
    });
  }

  /** 利用者の状態表示で用いる結果を返す。 */
  public Map<String, Object> result(String project, String id) {
    maintain();
    return read(c -> {
      var owner = owner(c, project, id);
      try (var s = c.prepareStatement("SELECT result,receipt FROM dot_receipts WHERE request=?")) {
        s.setString(1, id);
        try (var r = s.executeQuery()) {
          if (!r.next()) throw new DotException("RESULT_NOT_READY");
          if (r.getString(1) == null) throw new DotException("RESULT_EXPIRED");
          var out = new LinkedHashMap<String, Object>(document(r.getString(1)));
          out.put("receipt", document(r.getString(2)));
          out.put("untrusted", true);
          out.put("validation_status", owner.validation());
          return out;
        }
      }
    });
  }

  /** 利用者の状態表示において、公開に該当するか判定する。 */
  public boolean published(String project, String id) {
    return read(c ->
        count(
                c,
                "SELECT count(*) FROM dot_requests WHERE id=? AND project=? AND published=1 AND delivery='POLL' AND NOT EXISTS(SELECT 1 FROM dot_members WHERE request=dot_requests.id)",
                id,
                project)
            == 1);
  }

  /** 利用者の状態表示で用いる別実行を返す。 */
  public Optional<Owner> byRun(String project, String run) {
    return read(c -> {
      try (var s = c.prepareStatement("SELECT id FROM dot_requests WHERE project=? AND run=?")) {
        s.setString(1, project);
        s.setString(2, run);
        try (var r = s.executeQuery()) {
          return r.next() ? Optional.of(owner(c, project, r.getString(1))) : Optional.empty();
        }
      }
    });
  }

  /** 後続の照会で対応する対象を見つけられるよう、状態表示要求保存と検索の窓口を関連付ける。 */
  public void bind(
      String id, String project, String task, String dependency, Map<String, Object> authority) {
    db.transaction(c -> {
      owner(c, project, id);
      update(
          c,
          "UPDATE dot_requests SET task=?,dependency=?,authority=? WHERE id=? AND project=? AND"
              + " published=0",
          task,
          dependency,
          json(authority),
          id,
          project);
      return null;
    });
  }

  /** 状態や結果を購読先へ通知する。 */
  public void publish(String project, String id) {
    db.transaction(c -> {
      var o = owner(c, project, id);
      if (o.task() == null || o.dependency() == null || !o.status().equals("PENDING"))
        throw new DotException("ADMISSION_UNKNOWN");
      update(
          c,
          "UPDATE dot_requests SET published=? WHERE id=? AND project=? AND published=0",
          managed(id) ? 2 : 1,
          id,
          project);
      audit(c, id, project, "parent-llm", "WAIT", "PUBLISHED");
      return null;
    });
  }

  /** 利用者の状態表示に関するabandon受付を処理する。 */
  public void abandonAdmission(String project, String id) {
    db.transaction(c -> {
      owner(c, project, id);
      update(
          c,
          "UPDATE dot_requests SET status='UNKNOWN',published=0 WHERE id=? AND project=?",
          id,
          project);
      return null;
    });
  }

  /** 処理を継続できる状態に戻すため、受付台帳を復旧する。 */
  public void recoverAdmissions() {
    db.transaction(c -> {
      update(c, "UPDATE dot_requests SET status='UNKNOWN' WHERE published=0 AND status='PENDING'");
      return null;
    });
  }

  /** 利用者の状態表示に関するmaintainを処理する。 */
  public void maintain() {
    db.transaction(c -> {
      long now = clock.millis();
      update(
          c,
          "UPDATE dot_requests SET status='UNKNOWN' WHERE status='CLAIMED' AND (lease<=? OR"
              + " expires<=?)",
          now,
          now);
      update(
          c, "UPDATE dot_requests SET status='EXPIRED' WHERE status='PENDING' AND expires<=?", now);
      update(
          c,
          "UPDATE dot_receipts SET result=NULL WHERE result IS NOT NULL AND received<=?",
          now - resultRetention.toMillis());
      update(
          c,
          "UPDATE dot_requests SET publication=NULL,review_note=NULL WHERE (publication IS NOT NULL OR review_note IS NOT NULL) AND created<=?",
          now - requestRetention.toMillis());
      update(c, "DELETE FROM dot_audit WHERE created<=?", now - requestRetention.toMillis());
      return null;
    });
  }

  /** 利用者の状態表示で用いるレビューを返す。 */
  public Map<String, Object> review(
      String project, String id, String status, List<Integer> satisfied, String note) {
    return review(project, id, status, satisfied, note, null);
  }

  Map<String, Object> review(
      String project,
      String id,
      String status,
      List<Integer> satisfied,
      String note,
      DotReviews.Change change) {
    DotJob.require(managed(id) == (change != null));
    maintain();
    return db.transaction(c -> {
      var o = owner(c, project, id);
      if (!Set.of("VERIFIED", "PARTIALLY_VERIFIED", "REJECTED", "FAILED").contains(status)
          || !Set.of("RESULT_RECEIVED", "PARTIALLY_VERIFIED").contains(o.status()))
        throw new DotException("REVIEW_NOT_ALLOWED");
      if (count(c, "SELECT count(*) FROM dot_receipts WHERE request=? AND result IS NOT NULL", id)
          != 1) throw new DotException("RESULT_EXPIRED");
      var criteria = (List<?>) get(c, project, id).get("acceptance_criteria");
      var unique = new HashSet<Integer>(satisfied);
      if (unique.size() != satisfied.size()
          || unique.stream().anyMatch(n -> n < 0 || n >= criteria.size())
          || status.equals("VERIFIED") && unique.size() != criteria.size())
        throw new DotException("ACCEPTANCE_NOT_VERIFIED");
      String safe = DotPayload.safe(note == null ? "" : note);
      if (safe.isBlank() || safe.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 4096)
        throw new DotException("REVIEW_NOTE_REQUIRED");
      update(
          c,
          "UPDATE dot_requests SET status=?,validation=?,review_note=? WHERE id=?",
          status,
          status,
          json(
              change == null
                  ? Map.of("note", safe, "satisfied", satisfied)
                  : Map.of("note", safe, "satisfied", satisfied, "history", change.history())),
          id);
      if (change != null) {
        DotJob.require(
            parentAvailable(c, o)
                && o.expires() > clock.millis()
                && update(
                        c,
                        "UPDATE dot_members SET reviewed=? WHERE request=? AND stopped=0 AND proof IS NOT NULL AND adopted IS NULL AND reviewed IS ?",
                        change.key(),
                        id,
                        change.expected())
                    == 1);
      }
      audit(c, id, project, "human", "VERIFY", status);
      if (change != null) change.seal().run();
      return get(c, project, id);
    });
  }

  /** 利用者の状態表示において、要求再開に該当するか判定する。 */
  public boolean requestResume(String project, String id, long revision) {
    maintain();
    return db.transaction(c -> {
      var o = owner(c, project, id);
      if (!o.status().equals("VERIFIED")
          || count(
                  c, "SELECT count(*) FROM dot_receipts WHERE request=? AND result IS NOT NULL", id)
              != 1) throw new DotException("VERIFIED_RESULT_REQUIRED");
      if (update(
              c,
              "UPDATE dot_resume_intents SET status='REQUESTED',revision=?,updated=? WHERE"
                  + " request=? AND status='NOT_REQUESTED'",
              revision,
              clock.millis(),
              id)
          == 1) {
        audit(c, id, project, "human", "RESUME", "REQUESTED");
        return true;
      }
      return false;
    });
  }

  /** 利用者の状態表示に関する関連付け実行予定を処理する。 */
  public void attachSchedule(String project, String id, String schedule) {
    db.transaction(c -> {
      owner(c, project, id);
      if (update(
              c,
              "UPDATE dot_resume_intents SET schedule=?,updated=? WHERE request=? AND"
                  + " status='REQUESTED' AND schedule IS NULL",
              schedule,
              clock.millis(),
              id)
          != 1) throw new DotException("RESUME_CONFLICT");
      return null;
    });
  }

  /** 要求された処理を利用できるよう、再開を開始する。 */
  public boolean startResume(String project, String id, String schedule, String run) {
    return db.transaction(c -> {
      var o = owner(c, project, id);
      if (!o.status().equals("VERIFIED")) throw new DotException("VERIFIED_RESULT_REQUIRED");
      return update(
              c,
              "UPDATE dot_resume_intents SET status='STARTED',run=?,updated=? WHERE request=?"
                  + " AND schedule=? AND status='REQUESTED'",
              run,
              clock.millis(),
              id,
              schedule)
          == 1;
    });
  }

  /** 利用者の状態表示で用いる意図を返す。 */
  public Map<String, Object> intent(String project, String id) {
    return read(c -> {
      owner(c, project, id);
      try (var s = c.prepareStatement("SELECT * FROM dot_resume_intents WHERE request=?")) {
        s.setString(1, id);
        try (var r = s.executeQuery()) {
          if (!r.next()) throw new DotException("RESULT_NOT_READY");
          var out = new LinkedHashMap<String, Object>();
          out.put("status", r.getString("status"));
          out.put("run", r.getString("run"));
          out.put("schedule", r.getString("schedule"));
          out.put("revision", r.getLong("revision"));
          return out;
        }
      }
    });
  }

  /** 終了時の状態を確定するため、再開を完了させる。 */
  public void finishResume(String project, String id, String status) {
    db.transaction(c -> {
      owner(c, project, id);
      update(
          c,
          "UPDATE dot_resume_intents SET status=?,updated=? WHERE request=? AND status IN"
              + " ('REQUESTED','STARTED')",
          status,
          clock.millis(),
          id);
      audit(c, id, project, "scheduler", "RESUME", status);
      return null;
    });
  }

  /** 処理を継続できる状態に戻すため、再開Intentsを復旧する。 */
  public void recoverResumeIntents() {
    db.transaction(c -> {
      update(
          c,
          "UPDATE dot_resume_intents SET status='UNKNOWN',updated=? WHERE status='STARTED' OR"
              + " (status='REQUESTED' AND schedule IS NULL)",
          clock.millis());
      return null;
    });
  }

  /**
   * 必要な対象を利用できるよう、状態表示要求保存と検索の窓口の利用を開始する。
   *
   * <p>Human-only unfinished metadata, including unpublished/expired snapshots needing
   * cancellation.
   */
  public List<Map<String, Object>> open(String project) {
    maintain();
    return read(c -> {
      var out = new ArrayList<Map<String, Object>>();
      try (var q =
          c.prepareStatement(
              "SELECT q.id,q.status,q.validation,q.publication,q.created,q.expires,i.status AS"
                  + " resume_status FROM dot_requests q LEFT JOIN dot_resume_intents i ON"
                  + " q.id=i.request WHERE q.project=? AND q.delivery='POLL' AND NOT EXISTS(SELECT 1 FROM dot_members WHERE request=q.id) AND q.status IN"
                  + " ('PENDING','CLAIMED','RESULT_RECEIVED','UNKNOWN') ORDER BY q.created,q.id"
                  + " LIMIT 20")) {
        q.setString(1, project);
        try (var r = q.executeQuery()) {
          while (r.next())
            out.add(
                Map.of(
                    "request_id",
                    r.getString("id"),
                    "project_id",
                    project,
                    "status",
                    r.getString("status"),
                    "validation_status",
                    r.getString("validation"),
                    "resume_status",
                    Objects.toString(r.getString("resume_status"), "NOT_REQUESTED"),
                    "snapshot_expired",
                    r.getString("publication") == null,
                    "created_at",
                    Instant.ofEpochMilli(r.getLong("created")).toString(),
                    "expires_at",
                    Instant.ofEpochMilli(r.getLong("expires")).toString()));
        }
      }
      return List.copyOf(out);
    });
  }

  /** 指定された対象の内容を読み取り、後続の処理で参照できるようにする。 */
  private <T> T read(StorageDatabase.Work<T> work) {
    try {
      return db.read(work);
    } catch (IllegalStateException failure) {
      if (failure.getCause() instanceof DotException domain) throw domain;
      throw failure;
    }
  }

  /** 対象の現在の状態を、照会用の情報として返す。 */
  private Map<String, Object> status(Connection c, String project, String id) throws SQLException {
    try {
      return get(c, project, id);
    } catch (DotException expired) {
      if (!expired.code.equals("REQUEST_EXPIRED")) throw expired;
      var owner = owner(c, project, id);
      String resume = "NOT_REQUESTED";
      try (var q = c.prepareStatement("SELECT status FROM dot_resume_intents WHERE request=?")) {
        q.setString(1, id);
        try (var r = q.executeQuery()) {
          if (r.next()) resume = r.getString(1);
        }
      }
      return Map.of(
          "schema_version",
          1,
          "request_id",
          id,
          "project_id",
          project,
          "status",
          owner.status(),
          "validation_status",
          owner.validation(),
          "resume_status",
          resume,
          "snapshot_expired",
          true,
          "expires_at",
          Instant.ofEpochMilli(owner.expires()).toString());
    }
  }

  /** 対象の現在の状態を、照会用の情報として返す。 */
  public Map<String, Object> status(String project, String id) {
    maintain();
    return read(c -> status(c, project, id));
  }

  /**
   * 利用者の状態表示で用いる再送受付記録を返す。
   *
   * <p>Immutable acknowledgement only; never grants a new claim, validation or resume.
   */
  public Optional<Map<String, Object>> replayReceipt(
      String project, String id, String submission, String fingerprint) {
    return read(c -> {
      owner(c, project, id);
      try (var q =
          c.prepareStatement(
              "SELECT submission,fingerprint,receipt FROM dot_receipts WHERE request=?")) {
        q.setString(1, id);
        try (var r = q.executeQuery()) {
          if (!r.next()) return Optional.empty();
          if (!submission.equals(r.getString(1)) || !fingerprint.equals(r.getString(2)))
            throw new DotException("SUBMISSION_CONFLICT");
          return Optional.of(document(r.getString(3)));
        }
      }
    });
  }
}
