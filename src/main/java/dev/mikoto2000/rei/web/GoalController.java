package dev.mikoto2000.rei.web;

import dev.mikoto2000.rei.application.state.OperationConflictException;
import dev.mikoto2000.rei.goal.GoalCompletionGate;
import dev.mikoto2000.rei.goal.GoalCompletionProgress;
import dev.mikoto2000.rei.goal.GoalLoopService;
import dev.mikoto2000.rei.goal.GoalRepository;
import dev.mikoto2000.rei.goal.GoalWaitRepository;
import dev.mikoto2000.rei.goal.GoalWaitService;
import dev.mikoto2000.rei.goalstop.GoalStop;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 目標をWeb APIの操作として受け付ける。 */
@RestController
@ConditionalOnProperty(name = "rei.web.enabled", havingValue = "true")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RequestMapping("/api/v1/projects/{projectId}/goals")
public class GoalController {
  /** 保存と検索の窓口。 */
  private final GoalRepository repository;

  private final GoalLoopService loop;

  /** 繰り返し。 */
  private final BiFunction<String, String, GoalCompletionProgress> readProgress;

  private final BiFunction<String, String, dev.mikoto2000.rei.goal.GoalStageService.Progress>
      readStages;
  private final BiFunction<String, String, GoalLoopService.Inspection> verifyGoal;
  private final BiFunction<String, String, GoalRepository.Goal> runGoal;
  private final BiFunction<String, String, GoalRepository.Goal> cancelGoal;

  private record GoalKey(String project, String id) {}

  private final BiFunction<
          GoalKey, StagePlanRequest, List<dev.mikoto2000.rei.goal.GoalStageRepository.Stage>>
      defineStagePlan;
  private final BiFunction<
          GoalKey, StageEvidence, dev.mikoto2000.rei.goal.GoalStageService.Progress>
      attachStageProof;
  private final BiFunction<GoalKey, GoalCompletionGate.Definition, GoalRepository.Goal>
      defineGoalCompletion;
  private final BiFunction<GoalKey, GoalCompletionGate.Proof, GoalRepository.Goal>
      attachGoalCompletion;
  private final BiFunction<
          dev.mikoto2000.rei.core.chat.AgentRunContext, Creation, GoalRepository.Goal>
      createGoal;

  private record StageEvidence(String stageId, StageEvidenceRequest request) {}

  private record Creation(CreateRequest request, int runs, int calls) {}

  /** 指定された値や利用先を使って、GoalControllerを初期化する。 */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "HTTP and Shell use the same injected Goal service.")
  public GoalController(GoalRepository repository, GoalLoopService loop) {
    this.repository = repository;
    this.loop = loop;
    this.readProgress = (project, id) -> loop.progress(project, id);
    this.readStages = (project, id) -> loop.stageProgress(project, id);
    this.verifyGoal = (project, id) -> loop.verify(project, id);
    this.runGoal = (project, id) -> loop.run(project, id);
    this.cancelGoal = (project, id) -> loop.cancel(project, id);
    this.defineStagePlan =
        (key, plan) ->
            loop.defineStages(key.project(), key.id(), plan.expectedPlanVersion(), plan.stages());
    this.attachStageProof =
        (key, evidence) ->
            loop.attachStageEvidence(
                key.project(),
                key.id(),
                evidence.stageId(),
                evidence.request().expectedVersion(),
                evidence.request().proof());
    this.defineGoalCompletion =
        (key, definition) -> loop.defineCompletion(key.project(), key.id(), definition);
    this.attachGoalCompletion =
        (key, proof) -> loop.attachCompletion(key.project(), key.id(), proof);
    this.createGoal = (owner, creation) -> createGoal(loop, owner, creation);
  }

  /** プロジェクト一覧。 */
  private java.util.function.Function<String, java.util.Optional<ProjectChoice>> findProject;

  private record ProjectChoice(String id, java.nio.file.Path root) {}

  /** 会話一覧。 */
  private BiConsumer<String, String> validateSession;

  /** Web APIによる操作に関する設定Creationを処理する。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void configureCreation(
      dev.mikoto2000.rei.core.project.ProjectRegistry projects,
      dev.mikoto2000.rei.application.session.SessionLifecycle sessions) {
    this.findProject =
        projects == null
            ? null
            : id ->
                projects
                    .resolveById(id)
                    .map(project -> new ProjectChoice(project.id(), project.root()));
    this.validateSession =
        sessions == null ? null : (id, project) -> sessions.validate(id, project);
  }

  /**
   * Web APIによる操作で受け渡す作成要求を表す。
   *
   * @param sessionId 会話の識別子
   * @param objective 目的
   * @param file ファイル
   * @param sha256 内容の同一性を照合するSHA-256ハッシュ
   * @param criteriaJson 判断基準一覧JSON変換
   * @param completionJson 完了条件JSON変換
   * @param maxRuns 最大実行一覧
   * @param maxLlmCalls 最大言語モデル呼び出し回数
   */
  public record CreateRequest(
      String sessionId,
      String objective,
      String file,
      String sha256,
      String criteriaJson,
      String completionJson,
      Integer maxRuns,
      Integer maxLlmCalls)
      implements StrictApiRequest {}

  /** 指定された内容から新しい対象を作成する。 */
  @PostMapping
  @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
  public GoalRepository.Goal create(
      @PathVariable String projectId, @RequestBody CreateRequest request) {
    if (request == null
        || request.sessionId() == null
        || request.sessionId().isBlank()
        || request.sessionId().length() > 256
        || request.objective() == null
        || request.objective().isBlank()
        || request.objective().length() > 4096
        || request.criteriaJson() != null && (request.file() != null || request.sha256() != null)
        || request.completionJson() != null && request.completionJson().length() > 32768)
      throw new IllegalArgumentException("Invalid Goal creation request");
    int runs = request.maxRuns() == null ? 3 : request.maxRuns(),
        calls = request.maxLlmCalls() == null ? 20 : request.maxLlmCalls();
    if (runs < 1 || runs > 10 || calls < 1 || calls > 100)
      throw new IllegalArgumentException("Goal budgets: 1..10 Runs and 1..100 LLM calls");
    if (findProject == null || validateSession == null)
      throw new IllegalStateException("Goal creation unavailable");
    var project =
        findProject
            .apply(projectId)
            .orElseThrow(
                () -> new dev.mikoto2000.rei.application.run.ResourceNotFoundException("Project"));
    validateSession.accept(request.sessionId(), project.id());
    var owner =
        new dev.mikoto2000.rei.core.chat.AgentRunContext(
            java.util.UUID.randomUUID().toString(),
            request.sessionId(),
            project.root(),
            project.id(),
            dev.mikoto2000.rei.core.chat.AgentRunContext.RequestSource.WEB);
    return createGoal.apply(owner, new Creation(request, runs, calls));
  }

  private static GoalRepository.Goal createGoal(
      GoalLoopService loop, dev.mikoto2000.rei.core.chat.AgentRunContext owner, Creation creation) {
    var request = creation.request();
    int runs = creation.runs(), calls = creation.calls();
    if (request.criteriaJson() == null && request.completionJson() == null)
      return control(() ->
          loop.create(owner, request.objective(), request.file(), request.sha256(), runs, calls));
    var criteria =
        request.criteriaJson() == null
            ? List.of(new GoalRepository.FileCriterion(request.file(), request.sha256()))
            : GoalRepository.parseCriteria(request.criteriaJson());
    if (request.completionJson() == null)
      return control(() -> loop.create(owner, request.objective(), criteria, runs, calls));
    var definition = GoalRepository.parseCompletion(request.completionJson());
    return control(
        () -> loop.create(owner, request.objective(), criteria, definition, runs, calls));
  }

  /** 条件に合う対象を一覧にして、呼び出し元が参照できるようにする。 */
  @GetMapping
  public List<GoalRepository.Goal> list(@PathVariable String projectId) {
    return repository.list(projectId);
  }

  /** 利用者が対象の情報を確認できるように表示する。 */
  public GoalRepository.Goal show(String projectId, String id) {
    return repository.get(projectId, id);
  }

  public record GoalDetails<T>(
      @com.fasterxml.jackson.annotation.JsonUnwrapped T goal,
      GoalStop.Target stopTarget,
      GoalStop.Receipt latestStop) {}

  @GetMapping("/{id}")
  public GoalDetails<GoalRepository.Goal> details(
      @PathVariable String projectId, @PathVariable String id) {
    return repository.inspectStopTarget(
        projectId,
        id,
        (goal, target) -> new GoalDetails<>(goal, target, repository.latestStop(projectId, id)));
  }

  /** Web APIによる操作で用いる進捗を返す。 */
  @GetMapping("/{id}/completion-progress")
  public GoalCompletionProgress progress(@PathVariable String projectId, @PathVariable String id) {
    return control(() -> readProgress.apply(projectId, id));
  }

  /** Web APIによる操作で用いる段階一覧を返す。 */
  @GetMapping("/{id}/stages")
  public dev.mikoto2000.rei.goal.GoalStageService.Progress stages(
      @PathVariable String projectId, @PathVariable String id) {
    return control(() -> readStages.apply(projectId, id));
  }

  /**
   * Web APIによる操作で受け渡す段階計画要求を表す。
   *
   * @param expectedPlanVersion 期待する内容計画形式のバージョン
   * @param stages 段階一覧
   */
  public record StagePlanRequest(
      long expectedPlanVersion, List<dev.mikoto2000.rei.goal.GoalStageDefinition> stages)
      implements StrictApiRequest {
    /** 受け取った情報からStagePlanRequestを作成する。 */
    public StagePlanRequest {
      stages = stages == null ? null : List.copyOf(stages);
    }
  }

  /** Web APIによる操作で用いる定義段階一覧を返す。 */
  @PutMapping("/{id}/stages")
  public List<dev.mikoto2000.rei.goal.GoalStageRepository.Stage> defineStages(
      @PathVariable String projectId,
      @PathVariable String id,
      @RequestBody StagePlanRequest request) {
    if (request == null || request.expectedPlanVersion() < 0 || request.stages() == null)
      throw new IllegalArgumentException("Stage plan and observed version required");
    return control(() -> defineStagePlan.apply(new GoalKey(projectId, id), request));
  }

  /**
   * Web APIによる操作で受け渡す段階根拠要求を表す。
   *
   * @param expectedVersion 期待する内容形式のバージョン
   * @param proof 確認の根拠
   */
  public record StageEvidenceRequest(long expectedVersion, GoalCompletionGate.Proof proof)
      implements StrictApiRequest {}

  /** Web APIによる操作で用いる段階根拠を返す。 */
  @PostMapping("/{id}/stages/{stageId}/evidence")
  public dev.mikoto2000.rei.goal.GoalStageService.Progress stageEvidence(
      @PathVariable String projectId,
      @PathVariable String id,
      @PathVariable String stageId,
      @RequestBody StageEvidenceRequest request) {
    if (request == null || request.expectedVersion() < 1 || request.proof() == null)
      throw new IllegalArgumentException("Stage proof and observed version required");
    return control(() ->
        attachStageProof.apply(new GoalKey(projectId, id), new StageEvidence(stageId, request)));
  }

  /**
   * Web APIによる操作で受け渡す履歴を表す。
   *
   * @param history 履歴
   * @param attempts 試行回数
   */
  public record History(
      List<GoalRepository.History> history, List<GoalRepository.Attempt> attempts) {
    public History {
      history = history == null ? null : Collections.unmodifiableList(new ArrayList<>(history));
      attempts = attempts == null ? null : Collections.unmodifiableList(new ArrayList<>(attempts));
    }
  }

  /** 過去の記録を、条件に従って参照できる形で返す。 */
  @GetMapping("/{id}/history")
  public History history(@PathVariable String projectId, @PathVariable String id) {
    return new History(repository.history(projectId, id), repository.attempts(projectId, id));
  }

  /** 要求された条件を満たすことを確認する。 */
  @PostMapping("/{id}/verify")
  public GoalLoopService.Inspection verify(
      @PathVariable String projectId, @PathVariable String id) {
    return control(() -> verifyGoal.apply(projectId, id));
  }

  /** Web APIによる操作で用いる定義完了条件JSON変換を返す。 */
  @PutMapping("/{id}/completion")
  public GoalRepository.Goal defineCompletionJson(
      @PathVariable String projectId, @PathVariable String id, @RequestBody String json) {
    return defineCompletion(projectId, id, GoalRepository.parseCompletion(json));
  }

  /** Web APIによる操作で用いる定義完了条件を返す。 */
  public GoalRepository.Goal defineCompletion(
      String projectId, String id, GoalCompletionGate.Definition definition) {
    return control(() -> defineGoalCompletion.apply(new GoalKey(projectId, id), definition));
  }

  /** Web APIによる操作で用いる関連付け完了条件JSON変換を返す。 */
  @PostMapping("/{id}/completion-evidence")
  public GoalRepository.Goal attachCompletionJson(
      @PathVariable String projectId, @PathVariable String id, @RequestBody String json) {
    return attachCompletion(projectId, id, GoalRepository.parseCompletionProof(json));
  }

  /** Web APIによる操作で用いる関連付け完了条件を返す。 */
  public GoalRepository.Goal attachCompletion(
      String projectId, String id, GoalCompletionGate.Proof proof) {
    return control(() -> attachGoalCompletion.apply(new GoalKey(projectId, id), proof));
  }

  /** Web APIによる操作の操作を実行する。 */
  public GoalRepository.Goal run(String projectId, String id) {
    return control(() -> runGoal.apply(projectId, id));
  }

  @PostMapping("/{id}/run")
  public GoalDetails<GoalRepository.Goal> runDetails(
      @PathVariable String projectId, @PathVariable String id) {
    run(projectId, id);
    return details(projectId, id);
  }

  /** 対象の実行をキャンセルする。 */
  public GoalRepository.Goal cancel(String projectId, String id) {
    return control(() -> cancelGoal.apply(projectId, id));
  }

  public record StopInput(UUID requestId, Long generation, String runId)
      implements StrictApiRequest {}

  public record StopResponse<T>(
      @com.fasterxml.jackson.annotation.JsonUnwrapped T goal, GoalStop.Result stop) {}

  /** Cancel or replay the same request against its observed execution generation. */
  @PostMapping("/{id}/cancel")
  public org.springframework.http.ResponseEntity<StopResponse<GoalRepository.Goal>> requestStop(
      @PathVariable String projectId,
      @PathVariable String id,
      @RequestBody(required = false) StopInput input) {
    boolean first =
        input == null
            || (input.requestId() == null && input.generation() == null && input.runId() == null);
    if (!first
        && (input.requestId() == null || input.generation() == null || input.generation() < 0))
      throw new IllegalArgumentException("Stop request ID and observed generation required");
    var stop =
        control(() ->
            loop.requestStop(
                projectId,
                id,
                first ? UUID.randomUUID() : input.requestId(),
                first ? null : new GoalStop.Target(input.generation(), input.runId())));
    // The receipt supplies the stop outcome even if a fresh full Goal read is unavailable.
    var goal = stop.savedGoalState() == null ? null : repository.stopReplyGoal(projectId, id);
    var body = new StopResponse<>(goal, stop);
    return switch (stop.acceptance()) {
      case "REJECTED" -> org.springframework.http.ResponseEntity.status(409).body(body);
      case "UNCONFIRMED" -> org.springframework.http.ResponseEntity.status(202).body(body);
      default ->
          stop.requestResult() == null
              ? org.springframework.http.ResponseEntity.status(202).body(body)
              : org.springframework.http.ResponseEntity.ok(body);
    };
  }

  @GetMapping("/{id}/stop-target")
  public GoalStop.Target stopTarget(@PathVariable String projectId, @PathVariable String id) {
    return repository.stopTarget(projectId, id);
  }

  @GetMapping("/{id}/stops/{requestId}")
  public GoalStop.Result stopStatus(
      @PathVariable String projectId, @PathVariable String id, @PathVariable UUID requestId) {
    return control(() -> loop.stopStatus(projectId, id, requestId));
  }

  /**
   * Web APIによる操作で受け渡す状態の照合要求を表す。
   *
   * @param expectedRunId 期待する内容実行の識別子
   * @param acknowledgeUncertainSideEffects acknowledge不確実なSideEffects
   */
  public record ReconcileRequest(
      String expectedRunId, boolean acknowledgeUncertainSideEffects, Long expectedGeneration)
      implements StrictApiRequest {}

  /** 現在の状態と記録を照合し、差異に応じて管理状態を整える。 */
  @PostMapping("/{id}/reconcile")
  public GoalRepository.Goal reconcile(
      @PathVariable String projectId,
      @PathVariable String id,
      @RequestBody ReconcileRequest request) {
    if (request == null
        || !request.acknowledgeUncertainSideEffects()
        || request.expectedGeneration() == null
        || request.expectedGeneration() < 0
        || request.expectedRunId() == null
        || request.expectedRunId().isBlank())
      throw new IllegalArgumentException(
          "Inspect effects and acknowledge the exact saved generation and Run before reconciliation");
    return control(() ->
        loop.reconcile(
            projectId,
            id,
            new GoalStop.Target(
                request.expectedGeneration(),
                request.expectedRunId().equals("none") ? null : request.expectedRunId())));
  }

  /** 待機一覧。 */
  private GoalWaitService waits;

  /** Web APIによる操作に関する設定待機一覧を処理する。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void configureWaits(GoalWaitService waits) {
    this.waits = waits;
  }

  /** Web APIによる操作で用いる待機一覧を返す。 */
  private GoalWaitService waits() {
    if (waits == null) throw new IllegalStateException("Goal waiting unavailable");
    return waits;
  }

  /**
   * Web APIによる操作で受け渡す待機要求を表す。
   *
   * @param dependencyId 依存条件識別子
   * @param reason 理由
   * @param sessionId 会話の識別子
   */
  public record WaitRequest(String dependencyId, String reason, String sessionId)
      implements StrictApiRequest {
    /** Web APIによる操作を利用するため、指定を補って共通の初期化へ引き渡す。 */
    public WaitRequest(String dependencyId, String reason) {
      this(dependencyId, reason, null);
    }
  }

  /**
   * Web APIによる操作で受け渡す待機形式のバージョンを表す。
   *
   * @param expectedVersion 期待する内容形式のバージョン
   */
  public record WaitVersion(long expectedVersion) {
    /** 受け取った情報からWaitVersionを作成する。 */
    public WaitVersion {
      if (expectedVersion < 1) throw new IllegalArgumentException("Positive wait version required");
    }
  }

  /** 必要な状態が整ってから先へ進むため、対象を待つ。 */
  @PostMapping("/{id}/wait")
  public GoalWaitRepository.Wait waitFor(
      @PathVariable String projectId, @PathVariable String id, @RequestBody WaitRequest request) {
    if (request == null) throw new IllegalArgumentException("Dependency and reason required");
    if (request.sessionId() != null
        && !request.sessionId().equals(repository.get(projectId, id).sessionId()))
      throw new IllegalArgumentException("Select the owning Goal Session");
    return control(() -> waits().waitFor(projectId, id, request.dependencyId(), request.reason()));
  }

  /** Web APIによる操作で用いる待機中を返す。 */
  @GetMapping("/{id}/wait")
  public GoalWaitRepository.Wait waiting(@PathVariable String projectId, @PathVariable String id) {
    return control(() -> waits().show(projectId, id));
  }

  /** Web APIによる操作で用いるactivate待機を返す。 */
  @PostMapping("/{id}/wait/activate")
  public GoalWaitRepository.Wait activateWait(
      @PathVariable String projectId, @PathVariable String id, @RequestBody WaitVersion request) {
    return control(() -> waits().activate(projectId, id, version(request)));
  }

  /** 中断した作業を引き継ぐため、待機を再開する。 */
  @PostMapping("/{id}/wait/resume")
  public GoalWaitRepository.Wait resumeWait(
      @PathVariable String projectId, @PathVariable String id, @RequestBody WaitVersion request) {
    return control(() -> waits().resume(projectId, id, version(request)));
  }

  /** 利用者が不要とした実行を止めるため、待機をキャンセルする。 */
  @PostMapping("/{id}/wait/cancel")
  public GoalWaitRepository.Wait cancelWait(
      @PathVariable String projectId, @PathVariable String id, @RequestBody WaitVersion request) {
    return control(() -> waits().cancel(projectId, id, version(request)));
  }

  /** Web APIによる操作で用いる形式のバージョンを返す。 */
  private long version(WaitVersion request) {
    if (request == null) throw new IllegalArgumentException("Wait revision required");
    return request.expectedVersion();
  }

  /** Web APIによる操作で用いる制御を返す。 */
  private static <T> T control(Supplier<T> action) {
    try {
      return action.get();
    } catch (IllegalStateException conflict) {
      throw new OperationConflictException();
    }
  }
}
