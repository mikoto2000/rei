package dev.mikoto2000.rei.dot;

import dev.mikoto2000.rei.application.session.SessionRepository;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.core.project.ProjectService;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

/** 状態表示委譲のユースケースを実現する。 */
@Service
public class DotDelegationService {
  /** リポジトリ。 */
  final DotRequestRepository repo;

  private volatile DotHost host;
  private final Supplier<String> shellProject;
  private final Supplier<String> shellSession;

  synchronized void install(DotHost selected) {
    if (host != null && host.installed()) throw new DotException("HOST_ALREADY_INSTALLED");
    host = selected;
  }

  DotHost selected(String project, String id) {
    if (DotRequestRepository.managed(id) || !repo.hostRequest(project, id)) return null;
    var selected = host;
    if (selected == null) throw new DotException("HOST_NOT_SELECTED");
    return selected;
  }

  boolean sameRoot(String project, String root) {
    return project(project).root().toString().equals(root);
  }

  void human(String project, String session) {
    if (AgentRunContext.inExecutionScope()
        || !project.equals(shellProject.get())
        || !session.equals(shellSession.get())) throw new DotException("NOT_FOUND");
    project(project);
    sessions
        .findById(session)
        .filter(s -> project.equals(s.projectId()))
        .orElseThrow(() -> new DotException("NOT_FOUND"));
  }

  void cancelTimer(String id, String timer) {
    var selected = host;
    if (selected != null) selected.cancelTimer(id, timer);
  }

  void dispatched(DotRequestRepository.Owner owner, String timer, String run) {
    java.util.Objects.requireNonNull(host).dispatched(owner, timer, run);
  }

  Runnable queueGate(DotRequestRepository.Owner owner, String run) {
    DotHost selected = java.util.Objects.requireNonNull(host);
    return () -> selected.queued(owner, run);
  }

  void admitted(DotRequestRepository.Owner owner, String run) {
    java.util.Objects.requireNonNull(host).admitted(owner, run);
  }

  Runnable startGate(DotRequestRepository.Owner owner, String run) {
    DotHost selected = java.util.Objects.requireNonNull(host);
    return () -> selected.enter(owner, run);
  }

  String policy() {
    if (authorization == null
        || !authorization.enforced().getAsBoolean()
        || !properties.parentLlmEnabled()) throw new DotException("OWNER_CHANGED");
    return authorization.fingerprint().get();
  }

  /** この機能の動作設定。 */
  final DotProperties properties;

  /** プロジェクト一覧。 */
  private final Supplier<List<ProjectContext>> registeredProjects;

  /** 会話一覧。 */
  final SessionRepository sessions;

  /** 指定された値や利用先を使って、DotDelegationServiceを初期化する。 */
  public DotDelegationService(
      DotRequestRepository repo,
      DotProperties properties,
      ProjectService projects,
      SessionRepository sessions) {
    this.repo = repo;
    shellProject = () -> projects.currentContext().id();
    shellSession = () -> projects.currentSessionId();
    this.properties = properties;
    this.registeredProjects = () -> projects.registeredProjects();
    this.sessions = sessions;
  }

  /** 利用者の状態表示で用いるプロジェクトを返す。 */
  ProjectContext project(String id) {
    if (!properties.enabled()) throw new DotException("FEATURE_DISABLED");
    if (!properties.allowedProjects().contains(id)) throw new DotException("NOT_FOUND");
    return registeredProjects.get().stream()
        .filter(p -> p.id().equals(id))
        .findFirst()
        .orElseThrow(() -> new DotException("NOT_FOUND"));
  }

  /** 実行環境実行一覧。 */
  private java.util.function.Predicate<AgentRunContext> ownsActiveRun;

  private java.util.function.Predicate<String> transitionToWaiting;

  /** 依存条件一覧。 */
  private dev.mikoto2000.rei.core.dependency.PersistentDependencyRepository dependencies;

  /** 再開用の記録保存と検索の窓口。 */
  private Function<AgentRunContext, Optional<String>> runningCheckpointTask;

  /** 判断基準。 */
  private record DelegationAuthorization(
      java.util.function.BooleanSupplier enforced,
      java.util.function.Supplier<String> fingerprint) {}

  private DelegationAuthorization authorization;

  /** 期限や記録日時の判定に使う時刻の取得元。 */
  private java.time.Clock clock = java.time.Clock.systemUTC();

  /**
   * 利用者の状態表示で受け渡す利用枠を表す。
   *
   * @param owner 所有者
   * @param categories 分類一覧
   * @param expires 有効期限
   * @param inputHash 入力ハッシュ値
   */
  private record Permit(
      dev.mikoto2000.rei.core.chat.AgentRunContext owner,
      Set<String> categories,
      Instant expires,
      String inputHash) {}

  /** 利用枠。 */
  private final java.util.concurrent.ConcurrentMap<String, Permit> permits =
      new java.util.concurrent.ConcurrentHashMap<>();

  /** 利用者の状態表示に関する実行環境を処理する。 */
  @org.springframework.beans.factory.annotation.Autowired
  void runtime(
      org.springframework.beans.factory.ObjectProvider<
              dev.mikoto2000.rei.application.run.RunRegistry>
          runs,
      dev.mikoto2000.rei.core.dependency.PersistentDependencyRepository dependencies,
      dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository checkpoints,
      dev.mikoto2000.rei.core.policy.ToolPermissionPolicy policy,
      java.time.Clock clock) {
    this.clock = clock;
    configureRuntime(runs.getIfAvailable(), dependencies, checkpoints, policy);
  }

  /** 利用者の状態表示に関する設定実行環境を処理する。 */
  public void configureRuntime(
      dev.mikoto2000.rei.application.run.RunRegistry runs,
      dev.mikoto2000.rei.core.dependency.PersistentDependencyRepository dependencies,
      dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository checkpoints,
      dev.mikoto2000.rei.core.policy.ToolPermissionPolicy policy) {
    this.ownsActiveRun =
        runs == null
            ? null
            : owner -> {
              var current = runs.get(owner.runId());
              return current.context().equals(owner)
                  && current.status() == dev.mikoto2000.rei.application.run.RunStatus.RUNNING
                  && runs.ownsExecution(owner.runId());
            };
    this.transitionToWaiting =
        run -> runs.transition(run, dev.mikoto2000.rei.application.run.RunStatus.WAITING, null);
    this.dependencies = dependencies;
    this.runningCheckpointTask =
        checkpoints == null
            ? null
            : owner ->
                checkpoints
                    .findByRun(owner.projectId(), owner.runId())
                    .filter(checkpoint ->
                        checkpoint.projectRoot().equals(owner.projectRoot().toString())
                            && checkpoint.sessionId().equals(owner.conversationId())
                            && checkpoint.status().equals("RUNNING"))
                    .map(checkpoint -> checkpoint.taskId());
    this.authorization =
        policy == null
            ? null
            : new DelegationAuthorization(policy::enforced, policy::authorityFingerprint);
  }

  /**
   * 利用者の状態表示に関するauthorise利用者入力を処理する。
   *
   * <p>Called only by human Web/Shell admission, never from scheduler/model/MCP callbacks. Restart
   * drops permits.
   */
  public void authoriseHumanInput(dev.mikoto2000.rei.core.chat.AgentRunContext owner, String text) {
    permits.entrySet().removeIf(e -> !e.getValue().expires().isAfter(clock.instant()));
    if (!properties.enabled()
        || !properties.parentLlmEnabled()
        || owner == null
        || owner.mode() != dev.mikoto2000.rei.core.chat.AgentRunContext.Mode.EXCLUSIVE
        || owner.voiceInput()
        || owner.requestSource() == dev.mikoto2000.rei.core.chat.AgentRunContext.RequestSource.MCP
        || owner.conversationId().startsWith("subagent:")
        || !properties.allowedProjects().contains(owner.projectId())) return;
    var categories = new HashSet<>(DotAuthorization.categories(text));
    categories.retainAll(properties.allowedCategories());
    if (!categories.isEmpty() && permits.size() < 4096)
      permits.put(
          owner.runId(),
          new Permit(
              owner,
              Set.copyOf(categories),
              clock.instant().plus(properties.defaultTimeout()),
              dev.mikoto2000.rei.conversation.ConversationAdmissionStore.hash(text)));
  }

  /** 利用者の状態表示で用いる要求親を返す。 */
  public Map<String, Object> requestHosted(
      dev.mikoto2000.rei.core.stagnation.RunExecutionContext execution,
      Map<String, Object> input,
      String id,
      dev.mikoto2000.rei.toolcontract.ParentCommands.Member member) {
    var selected = host;
    var run = execution.runContext();
    DotJob.require(
        selected != null
            && run != null
            && run.equals(member.review().owner())
            && run.requestSource() == AgentRunContext.RequestSource.SHELL);
    return java.util.Objects.requireNonNull(selected)
        .request(input, id, member, fixed -> requestParent(execution, input, id, fixed));
  }

  static boolean standalone() {
    return !AgentRunContext.inExecutionScope();
  }

  public Map<String, Object> requestParent(
      dev.mikoto2000.rei.core.stagnation.RunExecutionContext execution, Map<String, Object> input) {
    return requestParent(execution, input, null, null);
  }

  Map<String, Object> requestParent(
      dev.mikoto2000.rei.core.stagnation.RunExecutionContext execution,
      Map<String, Object> input,
      String request,
      DotRequestRepository.Delivery delivery) {
    if (!properties.parentLlmEnabled()
        || execution == null
        || ownsActiveRun == null
        || dependencies == null
        || runningCheckpointTask == null
        || authorization == null
        || !authorization.enforced().getAsBoolean())
      throw new DotException("PARENT_DELEGATION_DISABLED");
    execution.checkActive();
    var owner = execution.runContext();
    if (owner == null
        || owner.mode() != dev.mikoto2000.rei.core.chat.AgentRunContext.Mode.EXCLUSIVE
        || owner.requestSource() == dev.mikoto2000.rei.core.chat.AgentRunContext.RequestSource.MCP
        || owner.conversationId().startsWith("subagent:")
        || owner.voiceInput()) throw new DotException("PARENT_NOT_ALLOWED");
    if (execution.hasParentReservation())
      throw new DotException("MANAGED_GOAL_REQUIRES_EXISTING_CONTINUATION");
    var project = project(owner.projectId());
    if (!project.root().equals(owner.projectRoot())) throw new DotException("OWNER_CHANGED");
    sessions
        .findById(owner.conversationId())
        .filter(s -> s.projectId().equals(owner.projectId()))
        .orElseThrow(() -> new DotException("SESSION_NOT_FOUND"));
    if (!ownsActiveRun.test(owner)) throw new DotException("RUN_NOT_ACTIVE");
    var snapshot = DotPayload.publication(input);
    String category = (String) snapshot.get("category");
    var permit = permits.get(owner.runId());
    if (permit == null
        || !permit.owner().equals(owner)
        || !permit.expires().isAfter(clock.instant())
        || !permit.categories().contains(category)
        || !DotAuthorization.categories(execution.userRequest()).contains(category)
        || !properties.allowedCategories().contains(category))
      throw new DotException("RUN_PERMISSION_REQUIRED");
    var checkpointTask =
        runningCheckpointTask
            .apply(owner)
            .orElseThrow(() -> new DotException("CHECKPOINT_REQUIRED"));
    int timeout =
        DotPayload.integer(
            input.get("timeout"), (int) properties.defaultTimeout().toSeconds(), 1, 86400);
    var specification = new LinkedHashMap<String, Object>(snapshot);
    specification.put("timeout", timeout);
    try {
      execution.checkToolPermission(
          "requestDotResearch",
          dev.mikoto2000.rei.storage.StorageDatabase.JSON.writeValueAsString(specification));
    } catch (java.io.IOException e) {
      throw new DotException("INVALID_ARGUMENT");
    }
    execution.checkModelTokenBudget();
    if (!execution.claimExternalDelegation()) throw new DotException("DELEGATION_ALREADY_USED");
    execution.consumeNextLlmCall();
    var accepted =
        repo.create(
            owner.projectId(),
            owner.conversationId(),
            owner.runId(),
            owner.projectRoot().toString(),
            snapshot,
            Duration.ofSeconds(timeout),
            request,
            delivery,
            delivery == null ? null : host);
    String id = (String) accepted.get("request_id");
    try {
      if (delivery != null) host.boundary("openCreated");
      var dependency =
          dependencies.create(
              owner,
              new dev.mikoto2000.rei.core.dependency.DependencySpec(
                  dev.mikoto2000.rei.core.dependency.DependencySpec.Kind.DOT_REQUEST, id, null),
              Duration.ofDays(properties.resultRetentionDays()),
              List.of());
      if (delivery != null) host.boundary("openDependency");
      repo.bind(
          id,
          owner.projectId(),
          checkpointTask,
          dependency.id(),
          Map.of(
              "budget",
              execution.budgetSnapshot(),
              "authority",
              authorization.fingerprint().get(),
              "human_input_hash",
              permit.inputHash()));
      if (delivery != null) host.boundary("openBind");
      execution.setDotWait(history ->
          delivery == null
              ? suspend(execution, history)
              : host.publish(owner.projectId(), id, () -> suspend(execution, history)));
      return repo.get(owner.projectId(), id);
    } catch (RuntimeException | Error failure) {
      repo.abandonAdmission(owner.projectId(), id);
      throw failure;
    }
  }

  /** 利用者の状態表示において、中断に該当するか判定する。 */
  private boolean suspend(
      dev.mikoto2000.rei.core.stagnation.RunExecutionContext execution,
      List<org.springframework.ai.chat.messages.Message> history) {
    if (history.isEmpty()
        || !(history.getLast()
            instanceof org.springframework.ai.chat.messages.ToolResponseMessage tool)
        || tool.getResponses().stream().noneMatch(r -> r.name().equals("requestDotResearch")))
      return false;
    var owner = execution.runContext();
    var request =
        repo.byRun(owner.projectId(), owner.runId())
            .orElseThrow(() -> new DotException("NOT_FOUND"));
    if (Set.of("CANCELLED", "FAILED", "EXPIRED", "REJECTED").contains(request.status()))
      return false;
    if (!ownsActiveRun.test(owner)) throw new DotException("OWNER_CHANGED");
    if (!transitionToWaiting.test(owner.runId())) throw new DotException("WAIT_FAILED");
    if (DotRequestRepository.managed(request.id())) host.boundary("openWait");
    repo.publish(owner.projectId(), request.id());
    return true;
  }

  /** 処理を継続できる状態に戻すため、状態表示委譲サービスを復旧する。 */
  @jakarta.annotation.PostConstruct
  void recover() {
    repo.recoverAdmissions();
  }

  /** 新たな対象を利用できるよう、利用者を作成する。 */
  public Map<String, Object> createHuman(
      String project, String session, Map<String, Object> input) {
    var owner = project(project);
    if (session != null)
      sessions
          .findById(session)
          .filter(s -> s.projectId().equals(project))
          .orElseThrow(() -> new DotException("SESSION_NOT_FOUND"));
    var creation = new LinkedHashMap<String, Object>(input);
    String requestId =
        creation.containsKey("request_id") ? DotPayload.id(creation, "request_id") : null;
    creation.remove("request_id");
    var snapshot = DotPayload.publication(creation);
    if (!properties.allowedCategories().contains(snapshot.get("category")))
      throw new DotException("CATEGORY_NOT_ALLOWED");
    int timeout =
        DotPayload.integer(
            input.get("timeout"), (int) properties.defaultTimeout().toSeconds(), 1, 86400);
    return repo.create(
        project,
        session,
        null,
        owner.root().toString(),
        snapshot,
        Duration.ofSeconds(timeout),
        requestId);
  }

  /** 条件に合う対象を一覧にして、呼び出し元が参照できるようにする。 */
  public List<Map<String, Object>> list(String project) {
    project(project);
    return repo.open(project);
  }

  /** 指定された対象の情報を、呼び出し元が参照できる形で返す。 */
  public void requirePolling(String project, String id) {
    project(project);
    if (repo.project(id).filter(project::equals).isEmpty()) throw new DotException("NOT_FOUND");
  }

  public Map<String, Object> get(String project, String id) {
    project(project);
    var selected = selected(project, id);
    if (selected != null) return selected.status(project, id);
    return repo.status(project, id);
  }

  /** 利用者の状態表示で用いる結果を返す。 */
  public Map<String, Object> result(String project, String id) {
    project(project);
    var selected = selected(project, id);
    if (selected != null) return selected.result(project, id);
    return repo.result(project, id);
  }

  /** 対象の実行をキャンセルする。 */
  public Map<String, Object> cancel(String project, String id) {
    project(project);
    var selected = selected(project, id);
    if (selected != null) return selected.stop(project, id);
    return repo.cancel(project, id);
  }
}
