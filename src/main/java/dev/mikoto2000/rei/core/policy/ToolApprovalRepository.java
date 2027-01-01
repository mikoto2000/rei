package dev.mikoto2000.rei.core.policy;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.event.CredentialRedactor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * ツール承認を保存・検索するための窓口。
 *
 * <p>Exact, expiring grants. Atomic SQL consumption happens before the side effect, never after it.
 */
@Repository
public class ToolApprovalRepository
    implements dev.mikoto2000.rei.secretary.SecretaryPermissions,
        dev.mikoto2000.rei.toolcontract.DelegationApprovalPort {
  static final String DELEGATION_TOOL = "delegation:plan-http";
  private static final String LOCAL_OPERATOR = "local-shell";

  /** The digest covers the immutable plan, disclosure, binding and budget. */
  public record DelegationBinding(String attemptId, String planDigest, Instant expiresAt) {
    public DelegationBinding {
      if (attemptId == null
          || !attemptId.matches("[a-zA-Z0-9_-]{1,128}")
          || planDigest == null
          || !planDigest.matches("[a-f0-9]{64}"))
        throw new IllegalArgumentException("Invalid delegation approval binding");
      expiresAt = Instant.ofEpochMilli(expiresAt.toEpochMilli());
    }
  }

  public sealed interface DelegationReceipt permits PreparedDelegationReceipt {
    String approvalId();

    String approver();

    String attemptId();

    String planDigest();

    Instant expiresAt();
  }

  private record PreparedDelegationReceipt(
      String approvalId, String approver, String attemptId, String planDigest, Instant expiresAt)
      implements DelegationReceipt {}

  @Override
  public String requestSecretaryAction(String project, String action, String canonical) {
    secretaryScope(project, action, canonical);
    String id = UUID.randomUUID().toString();
    db.sql("INSERT INTO tool_approvals VALUES(?,?,?,?,?,?,?,?,?)")
        .params(
            id,
            project,
            "secretary-action:" + id,
            id,
            "secretaryAction:" + action,
            digest(canonical),
            CredentialRedactor.redact(canonical),
            "PENDING",
            clock.instant().plus(Duration.ofMinutes(15)).toEpochMilli())
        .update();
    return id;
  }

  @Override
  public String secretaryActionStatus(String project, String id, String action, String canonical) {
    secretaryScope(project, action, canonical);
    return secretaryGrantStatus(project, id, "secretaryAction:" + action, digest(canonical));
  }

  @Override
  public boolean consumeSecretaryAction(
      String project, String id, String action, String canonical) {
    secretaryScope(project, action, canonical);
    return consumeSecretaryGrant(project, id, "secretaryAction:" + action, digest(canonical));
  }

  @Override
  public String secretaryPreparationStatus(String project, String id, String task, String rule) {
    return secretaryGrantStatus(
        project, id, "secretaryAuto:" + rule, digest(project + "\n" + task + "\n" + rule));
  }

  @Override
  public boolean consumeSecretaryPreparation(String project, String id, String task, String rule) {
    return consumeSecretaryGrant(
        project, id, "secretaryAuto:" + rule, digest(project + "\n" + task + "\n" + rule));
  }

  private static void secretaryScope(String project, String action, String canonical) {
    if (project == null
        || project.isBlank()
        || project.length() > 128
        || project.chars().anyMatch(Character::isISOControl)
        || !java.util.Set.of(
                "DRAFT",
                "UPDATE_TASK",
                "GOAL",
                "ROUTINE",
                "EXTERNAL_CALENDAR_CREATE",
                "EXTERNAL_CALENDAR_UPDATE",
                "EXTERNAL_CALENDAR_CANCEL",
                "EXTERNAL_MAIL_DRAFT",
                "EXTERNAL_MAIL_SEND",
                "EXTERNAL_SLACK_POST",
                "EXTERNAL_SLACK_REPORT",
                "EXTERNAL_REVOKE")
            .contains(action)
        || canonical == null
        || canonical.isBlank()
        || canonical.length() > (action.startsWith("EXTERNAL_") ? 65536 : 16384))
      throw new IllegalArgumentException("Invalid scoped secretary action");
  }

  private String secretaryGrantStatus(String project, String id, String tool, String digest) {
    return db.sql(
            "SELECT status,expires FROM tool_approvals WHERE project=? AND id=? AND tool=? AND digest=?")
        .params(project, id, tool, digest)
        .query((r, n) ->
            r.getLong(2) <= clock.millis()
                    && java.util.Set.of("PENDING", "APPROVED").contains(r.getString(1))
                ? "EXPIRED"
                : r.getString(1))
        .optional()
        .orElse("MISSING");
  }

  private boolean consumeSecretaryGrant(String project, String id, String tool, String digest) {
    return db.sql(
                "UPDATE tool_approvals SET status='CONSUMED' WHERE project=? AND id=? AND tool=? AND digest=? AND status='APPROVED' AND expires>?")
            .params(project, id, tool, digest, clock.millis())
            .update()
        == 1;
  }

  /** Request a narrowly scoped, single-use preparation permit through the existing human UI. */
  @Override
  public String requestSecretaryPermission(String project, String task, String kind) {
    for (String value : new String[] {project, task, kind}) {
      if (value == null
          || value.isBlank()
          || value.length() > 128
          || value.chars().anyMatch(Character::isISOControl))
        throw new IllegalArgumentException("Invalid secretary approval scope");
    }
    if (!java.util.Set.of(
            "OVERDUE",
            "DUE",
            "NEXT_STEP",
            "WAITING",
            "IMPORTANT",
            "NEGLECTED",
            "STALLED",
            "CONTINUATION")
        .contains(kind)) throw new IllegalArgumentException("Unknown secretary preparation kind");
    String id = UUID.randomUUID().toString();
    String scope = project + "\n" + task + "\n" + kind;
    db.sql("INSERT INTO tool_approvals VALUES(?,?,?,?,?,?,?,?,?)")
        .params(
            id,
            project,
            "secretary:" + task,
            id,
            "secretaryAuto:" + kind,
            digest(scope),
            CredentialRedactor.redact(
                "Secretary preparation only: project="
                    + project
                    + ", task="
                    + task
                    + ", kind="
                    + kind
                    + ". One execution within 15 minutes. Existing tool permissions still apply; external or destructive actions need their own approval."),
            "PENDING",
            clock.instant().plus(Duration.ofMinutes(15)).toEpochMilli())
        .update();
    return id;
  }

  /** 時間計測。 */
  private dev.mikoto2000.rei.timing.TimingRecorder timing;

  /** ツール利用の権限制御で使用する時間計測を設定する。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setTiming(dev.mikoto2000.rei.timing.TimingRecorder timing) {
    this.timing = timing;
  }

  /** 状況を判断する根拠を得るため、ツール承認保存と検索の窓口を観測する。 */
  private void observe(Request request, boolean begin, boolean approved) {
    try {
      if (timing == null || !timing.enabled()) return;
      if (begin && request.status().equals("PENDING"))
        timing.beginSpan(
            request.runId(),
            request.id(),
            request.runId(),
            null,
            null,
            dev.mikoto2000.rei.timing.TimingRecorder.Category.APPROVAL_WAIT);
      else if (!begin)
        timing.endSpan(
            request.runId(),
            request.id(),
            approved
                ? dev.mikoto2000.rei.timing.TimingRecorder.Status.SUCCESS
                : dev.mikoto2000.rei.timing.TimingRecorder.Status.FAILED);
    } catch (RuntimeException unavailable) {
      /* Metrics cannot change grants or consumption. */
    }
  }

  /**
   * ツール利用の権限制御で受け渡す要求を表す。
   *
   * @param id 識別子
   * @param projectId 所属プロジェクトの識別子
   * @param sessionId 会話の識別子
   * @param runId 実行の識別子
   * @param tool ツール
   * @param argumentsPreview 引数事前確認
   * @param status 状態
   * @param expiresAt 有効期限
   */
  public record Request(
      String id,
      String projectId,
      String sessionId,
      String runId,
      String tool,
      String argumentsPreview,
      String status,
      Instant expiresAt) {}

  /** データベースへのアクセス。 */
  private final JdbcClient db;

  private final org.springframework.transaction.support.TransactionTemplate approvalTransaction;

  /** 期限や記録日時の判定に使う時刻の取得元。 */
  private final Clock clock;

  /** 指定された値や利用先を使って、ToolApprovalRepositoryを初期化する。 */
  public ToolApprovalRepository(
      @Qualifier("memoryConsolidationDataSource") DataSource source, Clock clock) {
    this.db = JdbcClient.create(source);
    this.approvalTransaction =
        new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
    this.clock = clock;
    db.sql(
            "CREATE TABLE IF NOT EXISTS tool_approvals(id TEXT PRIMARY KEY,project TEXT NOT NULL,session TEXT NOT NULL,run TEXT NOT NULL,tool TEXT NOT NULL,digest TEXT NOT NULL,preview TEXT NOT NULL,status TEXT NOT NULL,expires INTEGER NOT NULL,UNIQUE(project,session,run,tool,digest))")
        .update();
    db.sql(
            "CREATE INDEX IF NOT EXISTS tool_approvals_grants ON tool_approvals(project,session,tool,digest,status,expires)")
        .update();
  }

  /** 行。 */
  private static final org.springframework.jdbc.core.RowMapper<Request> ROW =
      (rs, n) ->
          new Request(
              rs.getString("id"),
              rs.getString("project"),
              rs.getString("session"),
              rs.getString("run"),
              rs.getString("tool"),
              rs.getString("preview"),
              rs.getString("status"),
              Instant.ofEpochMilli(rs.getLong("expires")));

  /** ツール利用の権限制御で用いる要求を返す。 */
  public Request request(String tool, String input, AgentRunContext owner) {
    if (DELEGATION_TOOL.equals(tool)) throw new IllegalArgumentException("Reserved approval type");
    return request(tool, input, input, owner, clock.instant().plus(Duration.ofMinutes(15)));
  }

  /**
   * Creates a pending decision through the ordinary approval store without persisting the payload.
   */
  public Request requestDelegation(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner, DelegationBinding binding, String summary) {
    if (!binding.expiresAt().isAfter(clock.instant()))
      throw new IllegalStateException("Delegation approval has expired");
    return request(DELEGATION_TOOL, delegationInput(binding), summary, owner, binding.expiresAt());
  }

  private Request request(
      String tool,
      String input,
      String summary,
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner,
      Instant expiresAt) {
    validate(owner);
    Objects.requireNonNull(tool);
    Objects.requireNonNull(input);
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (input.length() > 16384 || summary == null || summary.length() > 16384)
      throw new IllegalArgumentException(
          "Approval arguments exceed 16384 characters; split the action before requesting approval");
    String digest = actionDigest(input, owner);
    long expires = expiresAt.toEpochMilli();
    db.sql("INSERT OR IGNORE INTO tool_approvals VALUES(?,?,?,?,?,?,?,?,?)")
        .params(
            UUID.randomUUID().toString(),
            owner.projectId(),
            owner.conversationId(),
            owner.runId(),
            tool,
            digest,
            CredentialRedactor.redact(summary),
            "PENDING",
            expires)
        .update();
    var request =
        db.sql(
                "SELECT * FROM tool_approvals WHERE project=? AND session=? AND run=? AND tool=? AND digest=?")
            .params(owner.projectId(), owner.conversationId(), owner.runId(), tool, digest)
            .query(ROW)
            .single();
    observe(request, true, false);
    return request;
  }

  /** 条件に合う対象を一覧にして、呼び出し元が参照できるようにする。 */
  public List<Request> list(String project) {
    return db.sql(
            "SELECT * FROM tool_approvals WHERE project=? AND tool<>? AND status IN ('PENDING','APPROVED') AND expires>? ORDER BY expires,id LIMIT 256")
        .params(project, DELEGATION_TOOL, clock.millis())
        .query(ROW)
        .list();
  }

  /** 指定された対象の情報を、呼び出し元が参照できる形で返す。 */
  public Request get(String project, String id) {
    return db.sql("SELECT * FROM tool_approvals WHERE project=? AND id=? AND tool<>?")
        .params(project, id, DELEGATION_TOOL)
        .query(ROW)
        .optional()
        .orElseThrow(
            () -> new IllegalArgumentException("Approval request not found in this project"));
  }

  public List<Request> shellDelegations(String project, String session) {
    return db.sql(
            """
            SELECT * FROM tool_approvals WHERE project=? AND session=? AND tool=?
            AND status IN ('PENDING','APPROVED','DELEGATION_PREPARED') AND expires>?
            ORDER BY expires,id LIMIT 256
            """)
        .params(project, session, DELEGATION_TOOL, clock.millis())
        .query(ROW)
        .list();
  }

  java.util.Optional<Request> findShellDelegation(String project, String session, String id) {
    return db.sql(
            """
            SELECT * FROM tool_approvals WHERE project=? AND session=? AND id=? AND tool=?
            """)
        .params(project, session, id, DELEGATION_TOOL)
        .query(ROW)
        .optional();
  }

  /** Read the current state of an owned Wizard approval with the decision clock. */
  @Override
  public WizardApproval wizardApproval(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner, String id) {
    var request = ownedWizardApproval(owner, id);
    String status = request.status();
    if (!request.expiresAt().isAfter(clock.instant())
        && Set.of("PENDING", "APPROVED", "DELEGATION_PREPARED").contains(status))
      status = "EXPIRED";
    return new WizardApproval(status, request.expiresAt());
  }

  @Override
  public String decideWizardApproval(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner, String id, boolean approved) {
    ownedWizardApproval(owner, id);
    return decideShellDelegation(owner.projectId(), owner.conversationId(), id, approved).status();
  }

  private Request ownedWizardApproval(dev.mikoto2000.rei.tooldelivery.ReadingRun owner, String id) {
    validate(owner);
    return findShellDelegation(owner.projectId(), owner.conversationId(), id)
        .filter(row -> owner.runId().equals(row.runId()))
        .orElseThrow(() ->
            new dev.mikoto2000.rei.toolcontract.DelegationProblem(
                dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.EXECUTION_OWNER_DENIED));
  }

  /** Human Shell decision, scoped to the selected project and session. */
  public Request decideShellDelegation(
      String project, String session, String id, boolean approved) {
    if (AgentRunContext.inExecutionScope())
      throw new IllegalStateException("Delegation decision requires the local operator");
    var request =
        findShellDelegation(project, session, id)
            .orElseThrow(
                () -> new IllegalArgumentException("Approval request not found in this session"));
    int changed =
        db.sql(
                """
                UPDATE tool_approvals SET status=? WHERE project=? AND session=? AND id=? AND tool=?
                AND expires>? AND (status='PENDING' OR (?=0 AND status IN ('APPROVED','DELEGATION_PREPARED')))
                """)
            .params(
                approved ? "APPROVED" : "DENIED",
                project,
                session,
                id,
                DELEGATION_TOOL,
                clock.millis(),
                approved ? 1 : 0)
            .update();
    if (changed != 1)
      throw new IllegalStateException("Approval is expired, prepared or already decided");
    var decided = findShellDelegation(project, session, id).orElseThrow();
    observe(request, false, approved);
    return decided;
  }

  /**
   * Reserves the exact human decision in its owning DB before dispatch can claim a send. The
   * reserved row itself is the restartable receipt. No legacy consumer can use it.
   */
  public DelegationReceipt prepareDelegation(
      String id, dev.mikoto2000.rei.tooldelivery.ReadingRun owner, DelegationBinding binding) {
    validate(owner);
    var digest = actionDigest(delegationInput(binding), owner);
    db.sql(
            """
            UPDATE tool_approvals SET status='DELEGATION_PREPARED'
            WHERE id=? AND project=? AND session=? AND run=? AND tool=? AND digest=?
            AND status='APPROVED' AND expires>?
            """)
        .params(
            id,
            owner.projectId(),
            owner.conversationId(),
            owner.runId(),
            DELEGATION_TOOL,
            digest,
            clock.millis())
        .update();
    return preparedReceipt(id, owner, binding, digest);
  }

  private DelegationReceipt preparedReceipt(
      String id,
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner,
      DelegationBinding binding,
      String digest) {
    return db.sql(
            """
            SELECT id,expires FROM tool_approvals WHERE id=? AND project=? AND session=? AND run=?
            AND tool=? AND digest=? AND status='DELEGATION_PREPARED' AND expires>?
            """)
        .params(
            id,
            owner.projectId(),
            owner.conversationId(),
            owner.runId(),
            DELEGATION_TOOL,
            digest,
            clock.millis())
        .query((rs, index) ->
            new PreparedDelegationReceipt(
                rs.getString("id"),
                LOCAL_OPERATOR,
                binding.attemptId(),
                binding.planDigest(),
                Instant.ofEpochMilli(rs.getLong("expires"))))
        .optional()
        .orElseThrow(
            () -> new IllegalStateException("No live human approval for the fixed delegation"));
  }

  @Override
  public String requestFixed(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner,
      dev.mikoto2000.rei.toolcontract.DelegationApprovalPort.Binding binding,
      String disclosureSummary) {
    return requestDelegation(
            owner,
            new DelegationBinding(binding.attempt(), binding.digest(), binding.deadline()),
            disclosureSummary)
        .id();
  }

  @Override
  public dev.mikoto2000.rei.toolcontract.DelegationApprovalPort.Receipt prepareFixed(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner,
      dev.mikoto2000.rei.toolcontract.DelegationApprovalPort.Binding binding,
      String approvalId) {
    var prepared =
        prepareDelegation(
            approvalId,
            owner,
            new DelegationBinding(binding.attempt(), binding.digest(), binding.deadline()));
    return new dev.mikoto2000.rei.toolcontract.DelegationApprovalPort.Receipt(
        prepared.approvalId(), prepared.approver(), prepared.expiresAt());
  }

  @Override
  public boolean pendingFixed(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner,
      dev.mikoto2000.rei.toolcontract.DelegationApprovalPort.Binding binding,
      String approvalId) {
    validate(owner);
    var approved = new DelegationBinding(binding.attempt(), binding.digest(), binding.deadline());
    return db.sql(
                "SELECT count(*) FROM tool_approvals WHERE id=? AND project=? AND session=? AND run=? AND tool=? AND digest=? AND status='PENDING' AND expires>?")
            .params(
                approvalId,
                owner.projectId(),
                owner.conversationId(),
                owner.runId(),
                DELEGATION_TOOL,
                actionDigest(delegationInput(approved), owner),
                clock.millis())
            .query(Integer.class)
            .single()
        == 1;
  }

  @Override
  public void requirePrepared(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner,
      dev.mikoto2000.rei.toolcontract.DelegationApprovalPort.Binding binding,
      String approvalId) {
    validate(owner);
    var approved = new DelegationBinding(binding.attempt(), binding.digest(), binding.deadline());
    preparedReceipt(approvalId, owner, approved, actionDigest(delegationInput(approved), owner));
  }

  @Override
  public boolean usesReviewSource(DataSource source) {
    return approvalTransaction.getTransactionManager()
            instanceof org.springframework.jdbc.datasource.DataSourceTransactionManager manager
        && manager.getDataSource() == source;
  }

  @Override
  public void withPreparedFence(
      dev.mikoto2000.rei.tooldelivery.ReadingRun owner,
      dev.mikoto2000.rei.toolcontract.DelegationApprovalPort.Binding binding,
      String approvalId,
      Runnable start) {
    validate(owner);
    var digest =
        actionDigest(
            delegationInput(
                new DelegationBinding(binding.attempt(), binding.digest(), binding.deadline())),
            owner);
    approvalTransaction.executeWithoutResult(transaction -> {
      // Acquire this DB's writer lock without changing the receipt. A concurrent Shell denial
      // takes effect either before this handoff, or once the asynchronous transport has started.
      int current =
          db.sql(
                  """
                  UPDATE tool_approvals SET status=status WHERE id=? AND project=? AND session=? AND run=?
                  AND tool=? AND digest=? AND status='DELEGATION_PREPARED' AND expires>?
                  """)
              .params(
                  approvalId,
                  owner.projectId(),
                  owner.conversationId(),
                  owner.runId(),
                  DELEGATION_TOOL,
                  digest,
                  clock.millis())
              .update();
      if (current != 1 || !binding.deadline().isAfter(clock.instant()))
        throw new IllegalStateException("Delegation approval is revoked or expired");
      start.run();
    });
  }

  private static String delegationInput(DelegationBinding binding) {
    return String.join(
        "/",
        "plan-http-v1",
        LOCAL_OPERATOR,
        binding.attemptId(),
        binding.planDigest(),
        Long.toString(binding.expiresAt().toEpochMilli()));
  }

  /** Read-only integrity check; status and expiry are checked separately before execution. */
  public boolean matches(String id, String tool, String input, AgentRunContext owner) {
    validate(owner);
    Objects.requireNonNull(id);
    Objects.requireNonNull(tool);
    Objects.requireNonNull(input);
    return db.sql(
                "SELECT COUNT(*) FROM tool_approvals WHERE id=? AND project=? AND session=? AND run=? AND tool=? AND digest=?")
            .params(
                id,
                owner.projectId(),
                owner.conversationId(),
                owner.runId(),
                tool,
                actionDigest(input, owner))
            .query(Integer.class)
            .single()
        == 1;
  }

  /**
   * ツール利用の権限制御で用いる判断を返す。
   *
   * <p>Only human-facing Shell/HTTP entry points call this method; it is not a model Tool.
   */
  public Request decide(String project, String id, boolean approved) {
    get(project, id);
    int changed =
        db.sql(
                "UPDATE tool_approvals SET status=? WHERE project=? AND id=? AND status='PENDING' AND expires>?")
            .params(approved ? "APPROVED" : "DENIED", project, id, clock.millis())
            .update();
    if (changed != 1) throw new IllegalStateException("Approval is expired or already decided");
    var request = get(project, id);
    observe(request, false, approved);
    return request;
  }

  /** ツール利用の権限制御において、consumeに該当するか判定する。 */
  public boolean consume(String tool, String input, AgentRunContext owner) {
    validate(owner);
    if (DELEGATION_TOOL.equals(tool)) return false;
    // One SQL writer operation serializes concurrent clients and processes. Never reuse on callback
    // failure.
    return db.sql(
                "UPDATE tool_approvals SET status='CONSUMED' WHERE id=(SELECT id FROM tool_approvals WHERE project=? AND session=? AND tool=? AND digest=? AND status='APPROVED' AND expires>? ORDER BY expires,id LIMIT 1) AND status='APPROVED'")
            .params(
                owner.projectId(),
                owner.conversationId(),
                tool,
                actionDigest(input, owner),
                clock.millis())
            .update()
        == 1;
  }

  /**
   * ツール利用の権限制御に関するretire継続入力許可を処理する。
   *
   * <p>A completed/uncertain continuation must not leave a reusable grant after a policy became
   * automatic.
   */
  public void retireContinuationGrant(String project, String id) {
    db.sql(
            "UPDATE tool_approvals SET status='CONSUMED' WHERE project=? AND id=? AND status='APPROVED' AND tool<>?")
        .params(project, id, DELEGATION_TOOL)
        .update();
  }

  /** 利用条件に合わない指定を受け付けないよう、入力内容を検証する。 */
  private static void validate(dev.mikoto2000.rei.tooldelivery.ReadingRun owner) {
    if (owner == null
        || owner.projectId() == null
        || owner.projectId().isBlank()
        || owner.conversationId().isBlank())
      throw new IllegalArgumentException("Approval requires an owning project and session");
  }

  /** ツール利用の権限制御で用いる内容の照合値を返す。 */
  private static String digest(String input) {
    try {
      return HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  /** ツール利用の権限制御で用いる操作内容の照合値を返す。 */
  private static String actionDigest(
      String input, dev.mikoto2000.rei.tooldelivery.ReadingRun owner) {
    return digest(owner.projectRoot() + "\u0000" + input);
  }
}
