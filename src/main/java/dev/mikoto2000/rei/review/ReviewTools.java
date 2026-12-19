package dev.mikoto2000.rei.review;

import dev.mikoto2000.rei.core.Tools;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.contextbudget.RawToolResultStore;
import dev.mikoto2000.rei.core.contextbudget.ResultDelivery;
import dev.mikoto2000.rei.core.contextbudget.TokenEstimator;
import dev.mikoto2000.rei.durable.WorkItemStore.RunNotBoundException;
import dev.mikoto2000.rei.review.ReviewCoverageLedger.Finding;
import dev.mikoto2000.rei.review.ReviewCoverageLedger.Job;
import dev.mikoto2000.rei.review.ReviewCoverageLedger.Range;
import dev.mikoto2000.rei.review.ReviewCoverageLedger.Scope;
import dev.mikoto2000.rei.review.ReviewCoverageLedger.Span;
import dev.mikoto2000.rei.review.ReviewCoverageLedger.Target;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.toolcontract.ArgumentIssue;
import dev.mikoto2000.rei.toolcontract.ToolAccessDeniedException;
import dev.mikoto2000.rei.toolcontract.ToolReadRejectedException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.ai.tool.annotation.Tool;

/**
 * レビューをモデルから呼び出せるツールとして提供する。
 *
 * <p>Explicit review protocol. Reading never means delivery, and delivery never means reviewed.
 */
public final class ReviewTools {
  /**
   * 変更内容のレビューで受け渡すページを表す。
   *
   * @param reviewJobId レビュー実行する作業識別子
   * @param range 対象範囲
   * @param offset 開始位置
   * @param nextOffset 次開始位置
   * @param truncated 省略の有無
   * @param content 内容
   * @param reviewed 現在の台帳で同じ版の範囲が評価済みと確認できたか
   */
  public record Page(
      String reviewJobId,
      Range range,
      int offset,
      int nextOffset,
      boolean truncated,
      String content,
      boolean reviewed) {
    public Page(
        String reviewJobId,
        Range range,
        int offset,
        int nextOffset,
        boolean truncated,
        String content) {
      this(reviewJobId, range, offset, nextOffset, truncated, content, false);
    }

    @com.fasterxml.jackson.annotation.JsonProperty(
        access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
    public String workItemId() {
      return reviewJobId != null && reviewJobId.startsWith("durable:")
          ? reviewJobId.split(":")[1]
          : reviewJobId == null || range == null ? null : legacyWorkId(reviewJobId, range);
    }

    @com.fasterxml.jackson.annotation.JsonProperty(
        access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
    public String attempt() {
      return reviewJobId != null && reviewJobId.startsWith("durable:")
          ? reviewJobId.split(":")[2]
          : range == null ? null : range.version();
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public dev.mikoto2000.rei.tooldelivery.SourceEvidence evidence() {
      return new dev.mikoto2000.rei.tooldelivery.SourceEvidence(
          range.path(),
          range.version(),
          range.span().startLine(),
          range.span().endLine(),
          null,
          "review:" + reviewJobId,
          null);
    }
  }

  /**
   * 変更内容のレビューで受け渡す受付記録を表す。
   *
   * @param job 実行する作業
   * @param range 対象範囲
   * @param serializedHash serializedハッシュ値
   */
  public record Receipt(String job, Range range, String serializedHash)
      implements dev.mikoto2000.rei.tooldelivery.ToolResultMetadata.ReceiptValue {}

  /** 記録台帳。 */
  private final java.util.function.Function<
          ReviewCoverageLedger.Scope, ReviewCoverageLedger.OwnedReview>
      scopedReview;

  private final java.util.function.BiFunction<
          dev.mikoto2000.rei.durable.DurableTaskStore.Scope, String, String>
      taskGoal;

  /** 元の。 */
  private final Consumer<String> clearRawResults;

  /** ファイル一覧。 */
  private final java.util.function.Supplier<Tools> files;

  /** 概算。 */
  private final TokenEstimator estimator;

  private final dev.mikoto2000.rei.durable.DurableTaskStore tasks;

  // Production wiring supplies model-specific limits; retain the standalone default hard limit.
  private java.util.function.ToIntFunction<org.springframework.ai.chat.prompt.Prompt>
      readingInputLimit = prompt -> 85000;
  private int reviewMaxTokens = 100000;
  private static final org.slf4j.Logger METRICS =
      org.slf4j.LoggerFactory.getLogger("rei.review.metrics");

  public void configureReading(
      java.util.function.ToIntFunction<org.springframework.ai.chat.prompt.Prompt> inputLimit,
      int maximum) {
    if (maximum < 256 || maximum > 100000)
      throw new IllegalArgumentException("INVALID_REVIEW_BUDGET");
    readingInputLimit = java.util.Objects.requireNonNull(inputLimit);
    reviewMaxTokens = maximum;
  }

  private int readingBudget(Integer requested) {
    if (requested != null && (requested < 256 || requested > reviewMaxTokens))
      throw new ToolReadRejectedException(
          "INVALID_TOKEN_BUDGET",
          "Use tokenBudget=null for the host-selected review budget, or 256.."
              + reviewMaxTokens
              + ".",
          new ArgumentIssue(
              "tokenBudget", "must be null or an integer from 256 to " + reviewMaxTokens));
    int limit = requested == null ? reviewMaxTokens : requested;
    if (!dev.mikoto2000.rei.tooldelivery.FileReadContext.active())
      return Math.min(
          limit,
          Math.min(
                  800000,
                  readingInputLimit.applyAsInt(new org.springframework.ai.chat.prompt.Prompt("")))
              / 8);
    return dev.mikoto2000.rei.tooldelivery.FileReadContext.bulkBudget(
        limit,
        prompt -> Math.min(800000, readingInputLimit.applyAsInt(prompt)),
        prompt -> prompt.getInstructions().stream().mapToLong(estimator::message).sum(),
        estimator::text,
        8);
  }

  /** 変更内容のレビューを利用するため、指定を補って共通の初期化へ引き渡す。 */
  public ReviewTools(
      ReviewCoverageLedger ledger, RawToolResultStore raw, Tools files, TokenEstimator estimator) {
    this(ledger, raw, () -> files, estimator);
  }

  /** 指定された値や利用先を使って、ReviewToolsを初期化する。 */
  public ReviewTools(
      ReviewCoverageLedger ledger,
      RawToolResultStore raw,
      java.util.function.Supplier<Tools> files,
      TokenEstimator estimator) {
    this.scopedReview = scope -> ledger.forScope(scope);
    this.taskGoal = (scope, run) -> ledger.goalForTask(scope, run);
    this.clearRawResults = run -> raw.clearRun(run);
    this.files = files;
    this.estimator = estimator;
    this.tasks = ledger.durableTasks();
  }

  private static dev.mikoto2000.rei.durable.DurableTaskStore.Scope taskScope(
      AgentRunContext owner) {
    scope(owner);
    return new dev.mikoto2000.rei.durable.DurableTaskStore.Scope(
        owner.projectId(), owner.conversationId(), owner.projectRoot().toString());
  }

  @Tool(
      description =
          "Begin a durable whole-repository review. COMMIT captures the immutable HEAD tree; WORKTREE preserves current contents including uncommitted files. Omitted mode prefers COMMIT at a Git root. target, node_modules, .rei and .worktrees directories are excluded at every depth; excludes adds explicit glob patterns to these defaults, with recorded reasons. Continue scanReviewSnapshot until SEALED; enumeration and processing are distinct. The owning Run and Goal cannot finish while required work remains.")
  public dev.mikoto2000.rei.durable.DurableTaskStore.Task beginRepositoryReview(
      @org.springframework.ai.tool.annotation.ToolParam(required = false) String snapshotMode,
      @org.springframework.ai.tool.annotation.ToolParam(required = false) List<String> excludes,
      @org.springframework.ai.tool.annotation.ToolParam(required = false) Integer maxFiles,
      @org.springframework.ai.tool.annotation.ToolParam(required = false) Long maxBytes)
      throws java.io.IOException {
    var owner = AgentRunScope.current();
    var capturedScope = taskScope(owner);
    String mode = snapshotMode == null ? "AUTO" : snapshotMode;
    String reference = "";
    if (!mode.equals("WORKTREE")) {
      try {
        reference = dev.mikoto2000.rei.durable.GitSnapshotSource.head(owner.projectRoot());
        if (mode.equals("AUTO")) mode = "COMMIT";
      } catch (java.io.IOException unavailable) {
        if (!mode.equals("AUTO")) throw unavailable;
        mode = "WORKTREE";
      }
    }
    return tasks.beginForRun(
        capturedScope,
        owner.runId(),
        taskGoal.apply(capturedScope, owner.runId()),
        mode,
        reference,
        repositoryReviewExclusions(excludes),
        maxFiles == null ? 100000 : maxFiles,
        maxBytes == null ? 2L * 1024 * 1024 * 1024 : maxBytes);
  }

  private static List<String> repositoryReviewExclusions(List<String> excludes) {
    var patterns = new java.util.LinkedHashSet<String>();
    for (var directory : List.of("target", "node_modules", ".rei", ".worktrees")) {
      patterns.add(directory + "/**");
      patterns.add("**/" + directory + "/**");
    }
    if (excludes != null) patterns.addAll(excludes);
    return List.copyOf(patterns);
  }

  @Tool(
      description =
          "Capture the next bounded page of a durable review Snapshot. maxEntries defaults to 128 and is 1..1000. Continue until enumeration is SEALED. FAILED includes an explicit error or capacity reason; never claim complete enumeration in that state.")
  public dev.mikoto2000.rei.durable.DurableTaskStore.Task scanReviewSnapshot(
      String taskId,
      @org.springframework.ai.tool.annotation.ToolParam(required = false) Integer maxEntries) {
    try {
      return new dev.mikoto2000.rei.durable.SnapshotEnumerator(tasks)
          .step(taskScope(AgentRunScope.current()), taskId, maxEntries == null ? 128 : maxEntries);
    } catch (IllegalArgumentException rejected) {
      if ("PAGE_LIMIT_1_TO_1000".equals(rejected.getMessage()))
        throw new ToolReadRejectedException("PAGE_LIMIT_1_TO_1000", "Set maxEntries to 1..1000.");
      throw taskAccessFailure(rejected);
    }
  }

  @Tool(
      description =
          "Inspect durable review identity, frozen Snapshot ID, enumeration status, errors, exclusion count and unscanned directories. SEALED only proves target enumeration, not completed review. Use listReviewTaskResults to summarize saved assessments and findings.")
  public dev.mikoto2000.rei.durable.DurableTaskStore.Task reviewTaskStatus(String taskId) {
    try {
      return tasks.status(taskScope(AgentRunScope.current()), taskId);
    } catch (IllegalArgumentException rejected) {
      throw taskAccessFailure(rejected);
    }
  }

  @Tool(
      description =
          "Discover durable repository review Tasks owned by this Project, session and root, even when Checkpoints are missing. Pass nextCursor as afterTask. limit 1..1000, default 100.")
  public dev.mikoto2000.rei.durable.DurableTaskStore.Page<
          dev.mikoto2000.rei.durable.DurableTaskStore.Task>
      listReviewTasks(
          @org.springframework.ai.tool.annotation.ToolParam(required = false) String afterTask,
          @org.springframework.ai.tool.annotation.ToolParam(required = false) Integer limit) {
    return tasks.tasks(taskScope(AgentRunScope.current()), afterTask, limit == null ? 100 : limit);
  }

  @Tool(
      description =
          "Explicitly resume a durable review Task in this Run without a Checkpoint. Preserves results, recovers unfinished read-only review work and retires old Run authority. Cancelled or failed Tasks cannot be resumed implicitly.")
  public dev.mikoto2000.rei.durable.DurableTaskStore.Task resumeRepositoryReview(String taskId) {
    var owner = AgentRunScope.current();
    try {
      return workItems().resume(taskScope(owner), taskId, owner.runId());
    } catch (IllegalArgumentException rejected) {
      throw taskAccessFailure(rejected);
    }
  }

  private static String resumeWorkGuidance(RunNotBoundException unbound) {
    return "To continue this saved review, call resumeRepositoryReview with taskId "
        + unbound.taskId()
        + " to bind it to this Run. Then call readNextReviewWorkItem with the same taskId"
        + " and use the newly returned workItemId and attempt. Saved assessments are preserved.";
  }

  private static IllegalArgumentException taskAccessFailure(IllegalArgumentException rejected) {
    if (!"TASK_ACCESS_DENIED".equals(rejected.getMessage())) return rejected;
    return new ToolAccessDeniedException(
        "TASK_ACCESS_DENIED",
        "現在の Project・会話で参照可能なレビュータスクが見つかりません。",
        "listReviewTasks で現在の Project・会話の taskId を確認してください。");
  }

  private static IllegalArgumentException workReadFailure(IllegalArgumentException rejected) {
    if (rejected instanceof RunNotBoundException unbound)
      return new ToolReadRejectedException(unbound.getMessage(), resumeWorkGuidance(unbound));
    String code = java.util.Objects.toString(rejected.getMessage(), "");
    return switch (code) {
      case "ENUMERATION_NOT_SEALED" ->
          new ToolReadRejectedException(
              code,
              "Use reviewTaskStatus; for an unfinished scan call scanReviewSnapshot with the"
                  + " same taskId until enumeration is SEALED. If FAILED, report the scan reason.");
      case "STALE_CLAIM" ->
          new ToolReadRejectedException(
              code,
              "To recover this exact unfinished work item, call readReviewWorkItem with the"
                  + " same workItemId and omit attempt. Use the newly returned attempt.");
      case "WORK_ITEM_NOT_FOUND", "WORK_NOT_RUNNING" ->
          new ToolReadRejectedException(
              code,
              "Use the current workItemId and attempt, or read the"
                  + " pending work again. For completed work, inspect listReviewTaskResults.");
      case "REVIEW_PAGE_BUDGET_TOO_SMALL", "REVIEW_BATCH_BUDGET_TOO_SMALL" ->
          new ToolReadRejectedException(
              code,
              "Omit tokenBudget for the host-selected budget, or free space in the active prompt.");
      default -> taskAccessFailure(rejected);
    };
  }

  private dev.mikoto2000.rei.durable.WorkItemStore workItems() {
    return new dev.mikoto2000.rei.durable.WorkItemStore(tasks);
  }

  @Tool(
      description =
          "Page saved assessments and findings for a durable repository review taskId from listReviewTasks. Use this to summarize work so far, even while the task is incomplete. Results refer to the frozen Snapshot. No resume, claim, or source reread is needed. Omit afterWork for the first page, then pass nextCursor unchanged as afterWork until null. limit is 1..10, default 1.")
  public dev.mikoto2000.rei.durable.DurableTaskStore.Page<
          dev.mikoto2000.rei.durable.WorkItemStore.Result>
      listReviewTaskResults(
          String taskId,
          @org.springframework.ai.tool.annotation.ToolParam(required = false) String afterWork,
          @org.springframework.ai.tool.annotation.ToolParam(required = false) Integer limit) {
    try {
      return workItems()
          .results(
              taskScope(AgentRunScope.current()),
              taskId,
              afterWork,
              limit == null ? 1 : Math.max(1, Math.min(10, limit)));
    } catch (IllegalArgumentException failure) {
      throw taskAccessFailure(failure);
    }
  }

  @Tool(
      description =
          "Claim one pending frozen review range at a semantic boundary. Omit tokenBudget for the host-selected budget (up to 100000 estimated tokens, at most 1/8 of the input window and current free space). Prefer readNextReviewWorkItem to claim and read in one call. Read with readReviewWorkItem and assess with submitReviewWorkItem using IDs; a claim is not review completion.")
  public dev.mikoto2000.rei.durable.WorkItemStore.Claim claimReviewWorkItem(
      String taskId,
      @org.springframework.ai.tool.annotation.ToolParam(required = false) Integer tokenBudget) {
    try {
      return claimReviewWorkItemWithinBudget(taskId, readingBudget(tokenBudget));
    } catch (IllegalArgumentException rejected) {
      throw workReadFailure(rejected);
    }
  }

  private dev.mikoto2000.rei.durable.WorkItemStore.Claim claimReviewWorkItemWithinBudget(
      String taskId, int budget) {
    if (budget < 256)
      throw new ToolReadRejectedException(
          "CONTEXT_BUDGET_INSUFFICIENT",
          "No work was claimed. Reduce the active prompt before reading another review unit.");
    var owner = AgentRunScope.current();
    return workItems()
        .claim(
            taskScope(owner),
            taskId,
            owner.runId(),
            (item, source, attempt) -> claimEnd(item, source, attempt, budget));
  }

  private int claimEnd(
      dev.mikoto2000.rei.durable.WorkItemStore.Item item,
      String source,
      String attempt,
      int budget) {
    var positions = new SourcePositions(source);
    int low = item.start(), high = Math.min(item.end(), item.start() + budget * 4);
    while (low < high) {
      int middle = low + (high - low + 1) / 2;
      if (estimate(durablePage(item, attempt, source, middle, positions)) <= budget) low = middle;
      else high = middle - 1;
    }
    if (low > item.start()
        && low < source.length()
        && Character.isHighSurrogate(source.charAt(low - 1))
        && Character.isLowSurrogate(source.charAt(low))) low--;
    low = SemanticReviewSplitter.end(source, item.start(), low, item.end());
    if (low == item.start() && low < item.end()
        || estimate(durablePage(item, attempt, source, low, positions)) > budget)
      throw new IllegalArgumentException("REVIEW_PAGE_BUDGET_TOO_SMALL");
    return low;
  }

  @ResultDelivery(ResultDelivery.Kind.FILE_CONTENT)
  @Tool(
      description =
          "Claim and read the next semantic review unit in ONE call. To continue an existing durable task in a new Run, first call resumeRepositoryReview with the same taskId. Use after the repository snapshot is SEALED. Existing legacy reviewJobId: pass taskId=legacy:<reviewJobId> to keep its original ledger and assess only missing coverage. Omit tokenBudget to use up to 100000 estimated tokens, bounded by 1/8 of the model input window and free context. Small files are read whole; long files split at headings/paragraphs outside fences, then lines, with hard splitting only for oversized blocks. Returns workItemId and attempt for submitReviewWorkItem; never retype page coordinates. null means no pending work (inspect reviewTaskStatus; running claims can still remain). Submit assessments before requesting more units; batch submissions first and next reads in one response. Reading is not assessment.")
  public Page readNextReviewWorkItem(
      String taskId,
      @org.springframework.ai.tool.annotation.ToolParam(required = false) Integer tokenBudget) {
    int budget = readingBudget(tokenBudget);
    if (taskId.startsWith("legacy:")) {
      try {
        return readNextLegacyUnit(taskId.substring(7), budget);
      } catch (java.io.IOException error) {
        throw new java.io.UncheckedIOException(error);
      }
    }
    if (reviewTaskStatus(taskId).state().equals("COMPLETE")) return null;
    var owner = AgentRunScope.current();
    dev.mikoto2000.rei.durable.WorkItemStore.Claim claim;
    try {
      claim = workItems().running(taskScope(owner), taskId, owner.runId());
      if (claim == null) claim = claimReviewWorkItemWithinBudget(taskId, budget);
    } catch (IllegalArgumentException rejected) {
      throw workReadFailure(rejected);
    }
    if (claim == null) return null;
    return readReviewWorkItem(claim.item().id(), claim.attempt(), budget);
  }

  @ResultDelivery(value = ResultDelivery.Kind.FILE_CONTENT, reviewPages = true)
  @Tool(
      description =
          "Claim and read up to 4 small frozen files in ONE call using one shared token budget. Durable tasks only: resumeRepositoryReview first in a new Run, and scan until SEALED. Omit maxItems (default 4) and tokenBudget for automatic sizing. A long first file returns one semantic chunk. Each page has its own workItemId/attempt: assess every delivered page with submitReviewWorkItem, omitting finding start/end for unique exact evidence quotes. Submit all assessments first and request the next batch in the same response. Unsubmitted claims are redelivered before new work; [] means no pending work, not proof of completion (check reviewTaskStatus). Reading is not assessment.")
  public List<Page> readNextReviewWorkItems(
      String taskId,
      @org.springframework.ai.tool.annotation.ToolParam(required = false) Integer maxItems,
      @org.springframework.ai.tool.annotation.ToolParam(required = false) Integer tokenBudget) {
    int limit = maxItems == null ? 4 : maxItems;
    if (taskId == null || taskId.startsWith("legacy:") || limit < 1 || limit > 4)
      throw new ToolReadRejectedException(
          "INVALID_REVIEW_BATCH_ARGUMENTS",
          "Use a durable taskId and maxItems=null or 1..4. Legacy jobs use readNextReviewWorkItem.");
    int budget = readingBudget(tokenBudget);
    if (budget < 256)
      throw new ToolReadRejectedException(
          "CONTEXT_BUDGET_INSUFFICIENT",
          "No work was claimed. Free prompt space before reading a batch.");
    var pages = new ArrayList<Page>();
    var owner = AgentRunScope.current();
    try {
      workItems()
          .claimBatch(
              taskScope(owner),
              taskId,
              owner.runId(),
              limit,
              (item, source, attempt) -> {
                boolean recovery = item.state().equals("RUNNING");
                int end =
                    !recovery && pages.isEmpty()
                        ? claimEnd(item, source, attempt, Math.max(1, budget - 32))
                        : item.end();
                var page = durablePage(item, attempt, source, end);
                if (estimatePages(pages, page) > budget) {
                  if (pages.isEmpty() && !recovery) throw insufficientReviewPage();
                  return -1;
                }
                pages.add(page);
                return end;
              });
    } catch (IllegalArgumentException rejected) {
      throw workReadFailure(rejected);
    }
    for (var page : pages)
      METRICS.info(
          "review_read run={} task={} work={} attempt={} chars={} estimatedTokens={}",
          owner.runId(),
          taskId,
          page.workItemId(),
          page.attempt(),
          page.content().length(),
          estimate(page));
    return List.copyOf(pages);
  }

  private static String legacyWorkId(String job, Range range) {
    return "legacy:" + job + ":" + hash(StorageDatabase.JSON.valueToTree(range).toString());
  }

  /** Keep the original coverage ledger and findings when continuing an existing review job. */
  private Page readNextLegacyUnit(String id, int budget) throws java.io.IOException {
    if (budget < 256)
      throw new ToolReadRejectedException(
          "CONTEXT_BUDGET_INSUFFICIENT",
          "No source was acquired. Compact the active prompt before reading another unit.");
    var job = reviewStatus(id);
    if (job.status().equals("STALE_VERSION")) throw staleReviewRead();
    var unfinished = pending(job);
    if (unfinished.isEmpty()) return null;
    var next = unfinished.getFirst();
    var target =
        job.targets().stream().filter(t -> t.path().equals(next.path())).findFirst().orElseThrow();
    var source = readSource(next.path());
    if (!source.version().equals(next.version())) throw staleReviewRead();
    var fitted =
        sizedPage(id, target, source.text(), source.positions(), next.start(), budget, null);
    int end =
        SemanticReviewSplitter.end(
            source.text(), next.start(), Math.min(next.end(), fitted.nextOffset()), next.end());
    var page =
        pageAt(
            id,
            target,
            source.text(),
            next.start(),
            end,
            source.positions().at(next.start()),
            source.positions().at(end));
    if (estimate(page) > budget) throw insufficientReviewPage();
    scopedReview.apply(scope(AgentRunScope.current())).fetched(id, page.range());
    METRICS.info(
        "review_read run={} task={} work={} attempt={} chars={} estimatedTokens={}",
        AgentRunScope.current().runId(),
        "legacy:" + id,
        page.workItemId(),
        page.attempt(),
        page.content().length(),
        estimate(page));
    return page;
  }

  private dev.mikoto2000.rei.durable.WorkItemStore.Result submitLegacyUnit(
      String workItemId,
      String attempt,
      String assessment,
      List<dev.mikoto2000.rei.durable.WorkItemStore.Finding> findings)
      throws java.io.IOException {
    String[] parts = workItemId.split(":", -1);
    if (parts.length != 3) throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
    var job = reviewStatus(parts[1]);
    var range =
        job.ranges().stream()
            .map(ReviewCoverageLedger.Entry::range)
            .filter(r -> legacyWorkId(job.id(), r).equals(workItemId))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("REVIEW_RESULT_INVALID"));
    if (!range.version().equals(attempt) || findings == null)
      throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
    // Legacy continuation uses the existing exact-quote locator instead of model-counted offsets.
    var saved =
        submitReviewPage(
            job.id(),
            range.path(),
            range.span().start(),
            range.span().end(),
            assessment,
            findings.stream()
                .map(f -> new PageFinding(f.id(), f.severity(), f.evidence(), f.assessment()))
                .toList());
    var located =
        saved.findings().stream()
            .map(f ->
                new dev.mikoto2000.rei.durable.WorkItemStore.Finding(
                    f.id(),
                    f.severity(),
                    f.location().start(),
                    f.location().end(),
                    f.evidence(),
                    f.assessment()))
            .toList();
    var body =
        new dev.mikoto2000.rei.durable.WorkItemStore.ReviewResult(
            workItemId,
            job.id(),
            range.path(),
            range.span().start(),
            range.span().end(),
            range.version(),
            job.criteriaVersion(),
            assessment,
            located);
    return new dev.mikoto2000.rei.durable.WorkItemStore.Result(
        body,
        hash(StorageDatabase.JSON.valueToTree(body).toString()),
        StorageDatabase.JSON.convertValue(
            saved,
            new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String, Object>>() {}));
  }

  @ResultDelivery(ResultDelivery.Kind.FILE_CONTENT)
  @Tool(
      description =
          "Read the exact frozen range. After explicitly resuming its task, omit attempt to recover the same previously claimed unfinished workItemId and receive its current attempt. Reading does not mark it delivered; trusted host model-delivery confirmation is required before submitReviewWorkItem.")
  public Page readReviewWorkItem(
      String workItemId,
      @org.springframework.ai.tool.annotation.ToolParam(required = false) String attempt) {
    return readReviewWorkItem(workItemId, attempt, readingBudget(null));
  }

  private Page readReviewWorkItem(String workItemId, String attempt, int budget) {
    var owner = AgentRunScope.current();
    var work = workItems();
    var scope = taskScope(owner);
    SizedDurablePage fitted;
    try {
      if (attempt == null) {
        fitted =
            work.reacquire(
                scope,
                workItemId,
                owner.runId(),
                (claim, source) -> fittedDurablePage(claim, source, budget));
      } else {
        var claim = work.current(scope, workItemId, owner.runId(), attempt);
        if (!claim.item().state().equals("RUNNING"))
          throw new IllegalArgumentException("WORK_NOT_RUNNING");
        fitted = fittedDurablePage(claim, work.source(scope, claim.item()), budget);
      }
    } catch (IllegalArgumentException rejected) {
      if (rejected instanceof RunNotBoundException unbound)
        throw new ToolReadRejectedException(
            unbound.getMessage(),
            "Call resumeRepositoryReview with taskId "
                + unbound.taskId()
                + ", then call readReviewWorkItem with the same workItemId and omit attempt.");
      throw workReadFailure(rejected);
    }
    var page = fitted.page();
    METRICS.info(
        "review_read run={} task={} work={} attempt={} chars={} estimatedTokens={}",
        owner.runId(),
        fitted.task(),
        workItemId,
        page.attempt(),
        page.content().length(),
        fitted.tokens());
    return page;
  }

  private record SizedDurablePage(Page page, String task, int tokens) {}

  private SizedDurablePage fittedDurablePage(
      dev.mikoto2000.rei.durable.WorkItemStore.Claim claim, String source, int budget) {
    var page = durablePage(claim.item(), claim.attempt(), source, claim.item().end());
    int tokens = estimate(page);
    if (tokens > budget)
      throw new ToolReadRejectedException(
          "CONTEXT_BUDGET_INSUFFICIENT",
          "The frozen range does not fit the current context. Preserve its IDs and free prompt space"
              + " or use a larger model context before redelivery.");
    return new SizedDurablePage(page, claim.item().task(), tokens);
  }

  @Tool(
      description =
          "Commit an assessment and optional structured findings using the workItemId/attempt returned by a review read. Omit finding start/end: the host locates each unique exact evidence quote inside the delivered frozen unit. If a quote repeats, extend it until unique or provide both absolute UTF-16 coordinates. Durable claims and legacy continuation IDs keep their original ledger. Saves atomically, rejects conflicting replay, and never equates reading with reviewing.")
  public dev.mikoto2000.rei.durable.WorkItemStore.Result submitReviewWorkItem(
      String workItemId,
      String attempt,
      @org.springframework.ai.tool.annotation.ToolParam(
              description =
                  "Required assessment, 1 to 16384 characters; summarize conclusions concisely.")
          String assessment,
      @org.springframework.ai.tool.annotation.ToolParam(
              description =
                  "Required array; use [] when there are no findings. At most 100 findings with unique IDs. Supply an exact evidence quote and omit start/end for host location. For repeated quotes, extend the quote or provide both absolute UTF-16 coordinates.")
          List<dev.mikoto2000.rei.durable.WorkItemStore.Finding> findings) {
    var owner = AgentRunScope.current();
    var work = workItems();
    try {
      var result =
          workItemId != null && workItemId.startsWith("legacy:")
              ? submitLegacyUnit(workItemId, attempt, assessment, findings)
              : work.commit(
                  taskScope(owner),
                  work.current(taskScope(owner), workItemId, owner.runId(), attempt),
                  assessment,
                  findings);
      METRICS.info(
          "review_submit run={} work={} attempt={} outcome=accepted chars={} findings={}",
          owner.runId(),
          workItemId,
          attempt,
          result.body().end() - result.body().start(),
          result.body().findings().size());
      return result;
    } catch (java.io.IOException error) {
      throw new java.io.UncheckedIOException(error);
    } catch (IllegalArgumentException invalid) {
      METRICS.info(
          "review_submit run={} work={} attempt={} outcome=rejected reason={}",
          owner.runId(),
          workItemId,
          attempt,
          invalid.getMessage());
      if (invalid instanceof RunNotBoundException unbound)
        throw new ReviewResultRejectedException(
            unbound.getMessage(), "No assessment was accepted. " + resumeWorkGuidance(unbound));
      if ("REVIEW_EVIDENCE_AMBIGUOUS".equals(invalid.getMessage())
          || "REVIEW_EVIDENCE_NOT_FOUND".equals(invalid.getMessage()))
        throw new ReviewResultRejectedException(
            invalid.getMessage(),
            "No assessment was accepted. Use a unique exact quote inside this delivered frozen unit. "
                + "Extend repeated evidence with surrounding source, or provide both absolute UTF-16 coordinates. "
                + "Keep the same workItemId and attempt; do not reread or recount the whole file.");
      if ("SOURCE_NOT_DELIVERED".equals(invalid.getMessage()))
        throw new ReviewResultRejectedException(
            "SOURCE_NOT_DELIVERED",
            "No assessment was accepted. Read the same work item and wait for the source to"
                + " appear in the next model request before submitting its assessment.");
      if ("RESULT_CONFLICT".equals(invalid.getMessage()))
        throw new ReviewResultRejectedException(
            "RESULT_CONFLICT",
            "This work item already has a different saved assessment. Use listReviewTaskResults"
                + " to inspect it and continue pending work. The saved assessment was preserved.");
      if ("STALE_CLAIM".equals(invalid.getMessage())
          || "WORK_ITEM_NOT_FOUND".equals(invalid.getMessage()))
        throw new ReviewResultRejectedException(
            invalid.getMessage(),
            "No assessment was accepted. If the workItemId is known, call readReviewWorkItem"
                + " with that ID and omit attempt to recover the exact range."
                + " Otherwise call readNextReviewWorkItem with the same taskId."
                + " Assess the returned content and submit with the workItemId and attempt from"
                + " that response. If it returns null, inspect reviewTaskStatus and"
                + " listReviewTaskResults.");
      if (!"REVIEW_RESULT_INVALID".equals(invalid.getMessage())) throw taskAccessFailure(invalid);
      throw new ReviewResultRejectedException(
          dev.mikoto2000.rei.durable.WorkItemStore.resultValidationHint(
                  assessment, findings, workItemId != null && workItemId.startsWith("legacy:"))
              + " No assessment was accepted. Keep the current workItemId and attempt; provide an"
              + " assessment of 1..16384 characters and findings=[] or at most 100 findings with"
              + " unique IDs and exact source evidence (omit both coordinates for host location) inside"
              + " the delivered claim.");
    }
  }

  private Page durablePage(
      dev.mikoto2000.rei.durable.WorkItemStore.Item item, String attempt, String source, int end) {
    return durablePage(item, attempt, source, end, new SourcePositions(source));
  }

  private Page durablePage(
      dev.mikoto2000.rei.durable.WorkItemStore.Item item,
      String attempt,
      String source,
      int end,
      SourcePositions positions) {
    int[] from = positions.at(item.start()), to = positions.at(end);
    return pageAt(
        "durable:" + item.id() + ":" + attempt,
        new Target(
            item.path(),
            item.version(),
            positions.at(source.length())[0],
            List.of(new Span(item.start(), end, from[0], to[0], from[1], to[1]))),
        source,
        item.start(),
        end,
        from,
        to);
  }

  @Tool(
      description =
          "Page frozen review targets, exclusions and source errors. Pass nextCursor unchanged as afterPath; null starts at the beginning. limit is 1..1000, default 100. Reading a page never completes work.")
  public dev.mikoto2000.rei.durable.DurableTaskStore.Page<
          dev.mikoto2000.rei.durable.DurableTaskStore.FileEntry>
      listReviewTargets(
          String taskId,
          @org.springframework.ai.tool.annotation.ToolParam(required = false) String afterPath,
          @org.springframework.ai.tool.annotation.ToolParam(required = false) Integer limit) {
    return tasks.files(
        taskScope(AgentRunScope.current()), taskId, afterPath, limit == null ? 100 : limit);
  }

  /** 変更内容のレビューで用いる対象範囲を返す。 */
  public static Scope scope(AgentRunContext owner) {
    if (owner == null || owner.projectId() == null)
      throw new IllegalStateException("A Project run is required");
    return new Scope(owner.projectId(), owner.conversationId(), owner.runId());
  }

  /** 変更内容のレビューで用いる開始レビューを返す。 */
  @Tool(
      description =
          "Begin a coverage-verified review of 1 to 64 explicit Project text/PDF file paths. Criteria and criteriaVersion are required. Read pages with readReviewFile, then submit one structured result for each delivered range. Reading alone never completes a review.")
  public Job beginReview(List<String> paths, String criteria, String criteriaVersion)
      throws java.io.IOException {
    var owner = AgentRunScope.current();
    var scope = scope(owner);
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (paths == null
        || paths.isEmpty()
        || paths.size() > dev.mikoto2000.rei.core.policy.FileBatchArguments.MAX_PATHS)
      throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
    var targets = new ArrayList<Target>();
    int bytes = 0;
    for (var path : paths) {
      var snapshot = files.get().reviewSnapshot(path);
      bytes += snapshot.text().getBytes(StandardCharsets.UTF_8).length;
      if (bytes > 8 * 1024 * 1024)
        throw new IllegalArgumentException("Review snapshot budget exceeded");
      var end = position(snapshot.text(), snapshot.text().length());
      targets.add(
          new Target(
              snapshot.path(),
              snapshot.version(),
              end[0],
              List.of(new Span(0, snapshot.text().length(), 1, end[0], 0, end[1]))));
    }
    return scopedReview.apply(scope).create(criteria, criteriaVersion, targets);
  }

  /** 変更内容のレビューで用いる再開レビューを返す。 */
  @Tool(
      description =
          "Revalidate source versions and rebuild a STALE_VERSION review job from its original files. Preserves historical findings, marks old-version ranges stale and starts the changed files again; never reuses old-version reviews. If no restart is needed, follow the returned guidance to continue the existing job.")
  public Job restartReview(String reviewJobId) throws java.io.IOException {
    var scope = scope(AgentRunScope.current());
    var old = reviewStatus(reviewJobId);
    if (!"STALE_VERSION".equals(old.status())) {
      String next =
          switch (old.status()) {
            case "COMPLETE" ->
                "The review is already complete. Use reviewFindings to inspect preserved findings and report the result.";
            case "REVIEW_CANCELLED", "FAILED" ->
                "This job is terminal. Use beginReview with the authorized targets and criteria if a new review is needed.";
            default ->
                "Use reviewPending to select unfinished ranges, then readReviewFile and submitReviewPage. "
                    + "If a delivered page is awaiting assessment, submit it first; re-read that same page if its body left the prompt.";
          };
      throw new ReviewResultRejectedException(
          "No restart was performed: current status="
              + old.status()
              + ". Source versions have been revalidated and the job is not STALE_VERSION. "
              + "Preserve saved assessments and do not repeat restartReview without a source change. "
              + next);
    }
    var targets = new ArrayList<Target>();
    for (var target : old.targets()) {
      var snapshot = files.get().reviewSnapshot(target.path());
      var end = position(snapshot.text(), snapshot.text().length());
      targets.add(
          new Target(
              snapshot.path(),
              snapshot.version(),
              end[0],
              List.of(new Span(0, snapshot.text().length(), 1, end[0], 0, end[1]))));
    }
    return scopedReview.apply(scope).rebuild(reviewJobId, targets);
  }

  /** 必要な内容を参照できるよう、レビューファイルを読み取る。 */
  @ResultDelivery(ResultDelivery.Kind.FILE_CONTENT)
  @Tool(
      description =
          "Read an exact decoded review page. Pass reviewJobId, path, expectedVersion, UTF-16 offset, and tokenBudget 256..2048. Start at offset 0 and follow nextOffset while truncated. A version change invalidates the job. reviewed=true confirms existing saved assessment coverage; use reviewPending for the next unfinished range instead of resubmitting it. Otherwise prefer submitReviewPage with this page's offset/nextOffset; the server preserves exact hashes and coordinates. Batch related assessments first and reads at their known nextOffset afterwards in one tool-call response.")
  public Page readReviewFile(
      String reviewJobId, String path, String expectedVersion, int offset, int tokenBudget)
      throws java.io.IOException {
    var owner = AgentRunScope.current();
    var scope = scope(owner);
    var job = scopedReview.apply(scope).get(reviewJobId);
    var target =
        job.targets().stream()
            .filter(t -> t.path().equals(path))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("REVIEW_RESULT_INVALID"));
    if (!target.version().equals(expectedVersion)) throw staleReviewRead();
    if (tokenBudget < 256 || tokenBudget > 2048)
      throw new ToolReadRejectedException(
          "CONTEXT_BUDGET_INSUFFICIENT", "Set tokenBudget to 256..2048.");
    var snapshot = files.get().reviewSnapshot(path);
    if (!target.version().equals(snapshot.version())) {
      scopedReview.apply(scope).invalidate(reviewJobId, path, snapshot.version());
      throw staleReviewRead();
    }
    String source = snapshot.text();
    if (offset < 0
        || offset > source.length()
        || offset > 0
            && offset < source.length()
            && Character.isHighSurrogate(source.charAt(offset - 1))
            && Character.isLowSurrogate(source.charAt(offset))) throw invalidReviewCursor();
    var page =
        sizedPage(
            reviewJobId, target, source, new SourcePositions(source), offset, tokenBudget, null);
    scopedReview.apply(scope).fetched(reviewJobId, page.range());
    return withReviewedCoverage(job, page);
  }

  @ResultDelivery(value = ResultDelivery.Kind.FILE_CONTENT, reviewPages = true)
  @Tool(
      description =
          "Read up to 4 adjacent review pages from one immutable decoded source. maxPages 1..4; totalTokenBudget 512..2048 bounds the ENTIRE serialized result. Start at offset 0, then follow the last nextOffset while truncated. Reading creates no assessment. reviewed=true confirms existing saved coverage; use reviewPending for unfinished ranges. Prefer submitReviewPages for delivered unassessed pages.")
  public List<Page> readReviewPages(
      String reviewJobId,
      String path,
      String expectedVersion,
      int offset,
      int maxPages,
      int totalTokenBudget)
      throws java.io.IOException {
    var issues = new ArrayList<ArgumentIssue>();
    if (maxPages < 1 || maxPages > 4)
      issues.add(new ArgumentIssue("maxPages", "must be an integer from 1 to 4"));
    if (totalTokenBudget < 512 || totalTokenBudget > 2048)
      issues.add(new ArgumentIssue("totalTokenBudget", "must be an integer from 512 to 2048"));
    if (!issues.isEmpty())
      throw new ToolReadRejectedException(
          "INVALID_REVIEW_READ_ARGUMENTS",
          "No pages were fetched or delivered. Keep reviewJobId/path/expectedVersion/offset unchanged; set maxPages to 1..4 and totalTokenBudget to 512..2048 for the entire batch. Split larger requests into bounded reads, following the returned nextOffset.",
          issues.toArray(ArgumentIssue[]::new));
    var scope = scope(AgentRunScope.current());
    var job = scopedReview.apply(scope).get(reviewJobId);
    var target =
        job.targets().stream()
            .filter(t -> t.path().equals(path))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("REVIEW_RESULT_INVALID"));
    if (!target.version().equals(expectedVersion)) throw staleReviewRead();
    var source = readSource(path);
    if (!target.version().equals(source.version())) {
      scopedReview.apply(scope).invalidate(reviewJobId, path, source.version());
      throw staleReviewRead();
    }
    if (!boundary(source.text(), offset)) throw invalidReviewCursor();
    int count = Math.min(maxPages, Math.max(1, (totalTokenBudget - 64) / 256));
    var pages = new ArrayList<Page>();
    for (int i = 0; i < count; i++) {
      int allowance =
          i == count - 1
              ? totalTokenBudget
              : Math.min(
                  totalTokenBudget,
                  estimate(pages) + (totalTokenBudget - estimate(pages)) / (count - i));
      Page page;
      try {
        page =
            sizedPage(
                reviewJobId, target, source.text(), source.positions(), offset, allowance, pages);
      } catch (ToolReadRejectedException insufficient) {
        if (pages.isEmpty()) throw insufficient;
        break;
      }
      pages.add(withReviewedCoverage(job, page));
      offset = page.nextOffset();
      if (!page.truncated()) break;
    }
    if (estimate(pages) > totalTokenBudget) throw insufficientReviewPage();
    scopedReview.apply(scope).fetchedBatch(reviewJobId, pages.stream().map(Page::range).toList());
    return List.copyOf(pages);
  }

  private static ToolReadRejectedException invalidReviewCursor() {
    return new ToolReadRejectedException(
        "INVALID_CURSOR",
        "Use offset=0 initially or the last returned nextOffset at a UTF-16 code point boundary.",
        new ArgumentIssue("offset", "use 0 or the previous page's nextOffset"));
  }

  private static ToolReadRejectedException staleReviewRead() {
    return new ToolReadRejectedException(
        "STALE_VERSION",
        "Check reviewStatus and reuse the exact version for this file. If the job is STALE_VERSION,"
            + " call restartReview for that reviewJobId before reading again.");
  }

  private static ToolReadRejectedException insufficientReviewPage() {
    return new ToolReadRejectedException(
        "CONTEXT_BUDGET_INSUFFICIENT",
        "Increase the review page budget within its supported range.");
  }

  /** Fresh source validation plus saved assessments, rather than read history, proves coverage. */
  private Page withReviewedCoverage(Job job, Page page) {
    if ((!job.status().equals("REVIEW_PARTIAL") && !job.status().equals("COMPLETE"))
        || page.nextOffset() <= page.offset()) return page;
    int covered = page.offset();
    for (var range :
        job.ranges().stream()
            .filter(e -> e.reviewed() && e.delivered() && !e.stale())
            .map(e -> e.range())
            .filter(r ->
                r.path().equals(page.range().path()) && r.version().equals(page.range().version()))
            .sorted(Comparator.comparingInt(r -> r.span().start()))
            .toList()) {
      if (range.span().start() > covered) break;
      covered = Math.max(covered, range.span().end());
      if (covered >= page.nextOffset())
        return new Page(
            page.reviewJobId(),
            page.range(),
            page.offset(),
            page.nextOffset(),
            page.truncated(),
            page.content(),
            true);
    }
    return page;
  }

  private Page sizedPage(
      String reviewJobId,
      Target target,
      String source,
      SourcePositions positions,
      int offset,
      int tokenBudget,
      List<Page> prefix) {
    int maxEnd = Math.min(source.length(), offset + tokenBudget * 4);
    if (maxEnd > offset
        && maxEnd < source.length()
        && Character.isLowSurrogate(source.charAt(maxEnd))) maxEnd--;
    int[] from = positions.at(offset);
    int low = 0, high = source.codePointCount(offset, maxEnd);
    while (low < high) {
      int middle = low + (high - low + 1) / 2;
      int end = source.offsetByCodePoints(offset, middle);
      var candidate = pageAt(reviewJobId, target, source, offset, end, from, positions.at(end));
      if (estimatePages(prefix, candidate) <= tokenBudget) low = middle;
      else high = middle - 1;
    }
    int end = source.offsetByCodePoints(offset, low);
    var page = pageAt(reviewJobId, target, source, offset, end, from, positions.at(end));
    if (estimatePages(prefix, page) > tokenBudget || low == 0 && offset < source.length())
      throw insufficientReviewPage();
    return page;
  }

  private int estimatePages(List<Page> prefix, Page page) {
    if (prefix == null) return estimate(page);
    var pages = new ArrayList<>(prefix);
    pages.add(page);
    return estimate(pages);
  }

  /** 依頼を実行経路へ渡すため、レビュー結果を受け付ける。 */
  @Tool(
      description =
          "Submit a structured review for exactly one delivered range returned by readReviewFile. Provide assessment even if there are no findings. Findings must cite exact source evidence inside the range. Undelivered, changed-version, malformed or invented ranges are rejected.")
  public Job submitReviewResult(
      String reviewJobId, Range range, String assessment, List<Finding> findings)
      throws java.io.IOException {
    try {
      return submitExactReviewResult(reviewJobId, range, assessment, findings);
    } catch (IllegalArgumentException invalid) {
      if (!"REVIEW_RESULT_INVALID".equals(invalid.getMessage())) throw invalid;
      throw new ReviewResultRejectedException(
          "No assessment was accepted. Prefer submitReviewPage using the delivered page's path, offset and nextOffset. "
              + "Do not reconstruct hashes or source coordinates. Re-read the same page if its body left the prompt.");
    }
  }

  private Job submitExactReviewResult(
      String reviewJobId, Range range, String assessment, List<Finding> findings)
      throws java.io.IOException {
    var owner = AgentRunScope.current();
    var scope = scope(owner);
    var job = reviewStatus(reviewJobId);
    if ("STALE_VERSION".equals(job.status())) throw staleReviewSubmission();
    var source = readSource(range.path());
    return submitVerifiedReviewResult(reviewJobId, scope, range, assessment, findings, source);
  }

  private Job submitVerifiedReviewResult(
      String reviewJobId,
      Scope scope,
      Range range,
      String assessment,
      List<Finding> findings,
      Source source) {
    validateEvidence(range, findings, source);
    return scopedReview.apply(scope).reviewed(reviewJobId, range, assessment, findings);
  }

  private void validateEvidence(Range range, List<Finding> findings, Source source) {
    if (!range.version().equals(source.version())
        || range.span().end() > source.text().length()
        || !hash(source.text().substring(range.span().start(), range.span().end()))
            .equals(range.contentHash()))
      throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
    if (findings == null) throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
    for (var finding : findings) {
      if (!boundary(source.text(), finding.location().start())
          || !boundary(source.text(), finding.location().end()))
        throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
      if (finding.location().start() < range.span().start()
          || finding.location().end() > range.span().end()
          || finding.location().end() > source.text().length())
        throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
      int[] from = source.positions().at(finding.location().start()),
          to = source.positions().at(finding.location().end());
      if (finding.location().startLine() != from[0]
          || finding.location().endLine() != to[0]
          || finding.location().startOffset() != from[1]
          || finding.location().endOffset() != to[1])
        throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
      if (finding.location().start() < range.span().start()
          || finding.location().end() > range.span().end()
          || !source
              .text()
              .substring(finding.location().start(), finding.location().end())
              .equals(finding.evidence()))
        throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
    }
  }

  public record PageFinding(String id, String severity, String evidence, String assessment) {}

  public record FindingDisposition(
      String id, String status, List<Finding> findings, long revision, boolean changed) {
    public FindingDisposition {
      findings = List.copyOf(findings);
    }
  }

  @Tool(
      description =
          "Dismiss one owned review finding only after corroborating metadata, referenced source or rendered output disproves the alleged defect. "
              + "Provide its findingId, path and a nonempty reason citing that counterevidence. Optional evidence must be the ORIGINAL finding quote from reviewFindings, not counterevidence; omit it when findingId/path are unique. "
              + "Preserves original quote/assessment and records DISMISSED plus the reason. Does not modify source files or mark unread ranges reviewed. Repeated dismissal is idempotent.")
  public FindingDisposition dismissReviewFinding(
      String reviewJobId,
      String findingId,
      String path,
      String reason,
      @org.springframework.ai.tool.annotation.ToolParam(
              required = false,
              description =
                  "Optional exact ORIGINAL finding.evidence from reviewFindings; omit or leave blank for a unique findingId/path. Put counterevidence in reason, not here.")
          String evidence) {
    String originalEvidence = evidence == null || evidence.isBlank() ? null : evidence;
    try {
      var transition =
          scopedReview
              .apply(scope(AgentRunScope.current()))
              .dismissFindingTransition(reviewJobId, findingId, path, originalEvidence, reason);
      var job = transition.job();
      return new FindingDisposition(
          job.id(),
          job.status(),
          job.findings().stream()
              .filter(f ->
                  f.id().equals(findingId)
                      && f.path().equals(path)
                      && (originalEvidence == null || f.evidence().equals(originalEvidence)))
              .toList(),
          job.revision(),
          transition.changed());
    } catch (IllegalArgumentException invalid) {
      if (!"REVIEW_RESULT_INVALID".equals(invalid.getMessage())) throw invalid;
      throw new ReviewResultRejectedException(
          "No finding was dismissed. Copy findingId and path from reviewFindings. Omit optional evidence for a unique ID/path, or copy the exact ORIGINAL finding.evidence to disambiguate. Put the counterevidence disproving the finding in reason (1..4096 characters), not in evidence. Do not change saved coverage or invent a finding.");
    }
  }

  public record VerifiedRange(Range range, boolean delivered, boolean reviewed, boolean stale) {}

  /** A receipt for this submission; the full assessments remain in the durable ledger. */
  public record PageSubmission(
      String id,
      String status,
      boolean accepted,
      List<VerifiedRange> ranges,
      List<Finding> findings,
      int reviewedRanges,
      int targetFiles,
      long revision) {
    public PageSubmission {
      ranges = List.copyOf(ranges);
      findings = List.copyOf(findings);
    }
  }

  @Tool(
      description =
          "Assess one delivered readReviewFile page using its path, offset and nextOffset unchanged. "
              + "The server selects its exact saved source range, hashes and coordinates. Provide an assessment even with no findings. "
              + "Each finding needs id, severity, an exact unique evidence quote within this page, and assessment; the server locates it. "
              + "Undelivered, stale, ambiguous or invented pages/quotes are rejected. No source files are changed.")
  public PageSubmission submitReviewPage(
      String reviewJobId,
      String path,
      int offset,
      int nextOffset,
      String assessment,
      List<PageFinding> findings)
      throws java.io.IOException {
    try {
      if (path == null) throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
      var validated = validateSources(reviewJobId, java.util.Set.of(path));
      var job = validated.job();
      if (job.status().equals("STALE_VERSION"))
        throw new ReviewResultRejectedException(
            "No assessment was accepted: source version changed. Use restartReview, then read the new page.");
      var prepared =
          prepareAssessment(
              job, path, offset, nextOffset, assessment, findings, validated.snapshots().get(path));
      var range = prepared.range();
      var located = prepared.findings();
      verifyUnchanged(reviewJobId, validated, path);
      var saved =
          submitVerifiedReviewResult(
              reviewJobId,
              scope(AgentRunScope.current()),
              range,
              assessment,
              located,
              validated.snapshots().get(path));
      return submission(saved, range, located);
    } catch (IllegalArgumentException invalid) {
      if (!"REVIEW_RESULT_INVALID".equals(invalid.getMessage())) throw invalid;
      throw new ReviewResultRejectedException(
          "No assessment was accepted. Use an owned delivered page, nonempty assessment, and findings=[] or exact unique evidence quotes.");
    }
  }

  public record PageAssessment(
      String path, int offset, int nextOffset, String assessment, List<PageFinding> findings) {
    public PageAssessment {
      findings = findings == null ? null : List.copyOf(findings);
    }
  }

  @Tool(
      description =
          "Atomically assess 1..4 delivered review pages. Copy each exact path/offset/nextOffset and supply a nonempty assessment and findings (or []). All pages must be owned, delivered, unchanged and have exact unique evidence. One invalid page rejects the whole batch; retries are idempotent. No source files change.")
  public List<PageSubmission> submitReviewPages(String reviewJobId, List<PageAssessment> pages)
      throws java.io.IOException {
    if (pages == null
        || pages.isEmpty()
        || pages.size() > 4
        || pages.stream().anyMatch(p -> p == null || p.path() == null))
      throw new ReviewResultRejectedException(
          "No assessment was accepted. Submit 1..4 pages per call with nonnull paths. Split larger"
              + " batches into calls of at most 4 pages; preserve saved assessments.");
    try {
      return submitExactReviewPages(reviewJobId, pages);
    } catch (IllegalArgumentException invalid) {
      if (!"REVIEW_RESULT_INVALID".equals(invalid.getMessage())) throw invalid;
      throw new ReviewResultRejectedException(
          "No assessment was accepted; the entire batch was rejected. Submit 1..4 distinct"
              + " delivered pages with their exact path/offset/nextOffset, a nonempty assessment of"
              + " at most 16384 characters, and findings=[] or valid findings with exact unique"
              + " evidence quotes. Correct the rejected batch and preserve saved assessments.");
    }
  }

  private List<PageSubmission> submitExactReviewPages(
      String reviewJobId, List<PageAssessment> pages) throws java.io.IOException {
    var paths =
        pages.stream().map(PageAssessment::path).collect(java.util.stream.Collectors.toSet());
    var validated = validateSources(reviewJobId, paths);
    if (validated.job().status().equals("STALE_VERSION"))
      throw new ReviewResultRejectedException(
          "No assessment was accepted: source version changed. Use restartReview, then read the new"
              + " pages.");
    var prepared = new ArrayList<ReviewCoverageLedger.Assessment>();
    for (var page : pages)
      prepared.add(
          prepareAssessment(
              validated.job(),
              page.path(),
              page.offset(),
              page.nextOffset(),
              page.assessment(),
              page.findings(),
              validated.snapshots().get(page.path())));
    verifyUnchanged(reviewJobId, validated, pages.getLast().path());
    var saved =
        scopedReview.apply(scope(AgentRunScope.current())).reviewedBatch(reviewJobId, prepared);
    return prepared.stream().map(p -> submission(saved, p.range(), p.findings())).toList();
  }

  private ReviewCoverageLedger.Assessment prepareAssessment(
      Job job,
      String path,
      int offset,
      int nextOffset,
      String assessment,
      List<PageFinding> findings,
      Source snapshot) {
    var matching =
        job.ranges().stream()
            .filter(e ->
                e.delivered()
                    && !e.stale()
                    && e.range().path().equals(path)
                    && e.range().span().start() == offset
                    && e.range().span().end() == nextOffset)
            .toList();
    if (matching.size() != 1)
      throw new ReviewResultRejectedException(
          "No assessment was accepted. Use the exact path, offset and nextOffset of one delivered readReviewFile page. Re-read that page if necessary.");
    var range = matching.getFirst().range();
    var source = snapshot.text();
    if (findings == null) throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
    var located = new ArrayList<Finding>();
    for (var finding : findings) {
      String quote = finding.evidence();
      if (quote == null || quote.isBlank())
        throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
      int start = source.indexOf(quote, offset);
      int other = start < 0 ? -1 : source.indexOf(quote, start + 1);
      if (start < offset
          || start + quote.length() > nextOffset
          || other >= 0 && other + quote.length() <= nextOffset)
        throw new ReviewResultRejectedException(
            "No assessment was accepted. Each evidence quote must match exactly once inside this delivered page; supply a longer unique quote if needed.");
      int end = start + quote.length();
      var from = snapshot.positions().at(start);
      var to = snapshot.positions().at(end);
      located.add(
          new Finding(
              finding.id(),
              finding.severity(),
              path,
              range.version(),
              new Span(start, end, from[0], to[0], from[1], to[1]),
              quote,
              finding.assessment(),
              "VERIFIED"));
    }
    validateEvidence(range, located, snapshot);
    return new ReviewCoverageLedger.Assessment(range, assessment, List.copyOf(located));
  }

  private PageSubmission submission(Job saved, Range range, List<Finding> located) {
    var entry =
        saved.ranges().stream().filter(e -> e.range().equals(range)).findFirst().orElseThrow();
    var acceptedFindings =
        saved.findings().stream()
            .filter(f ->
                located.stream()
                    .anyMatch(l ->
                        l.path().equals(f.path())
                            && l.version().equals(f.version())
                            && l.location().equals(f.location())
                            && l.evidence().equals(f.evidence())))
            .toList();
    return new PageSubmission(
        saved.id(),
        saved.status(),
        true,
        List.of(
            new VerifiedRange(entry.range(), entry.delivered(), entry.reviewed(), entry.stale())),
        acceptedFindings,
        (int)
            saved.ranges().stream()
                .filter(e -> e.reviewed() && e.delivered() && !e.stale())
                .count(),
        saved.targets().size(),
        saved.revision());
  }

  /** 変更内容のレビューで用いるレビュー状態を返す。 */
  @Tool(
      description =
          "Inspect persisted review coverage and findings. Revalidates each current source version. COMPLETE only means verified range coverage; semantic review quality requires human judgment. Unreviewed/stale/failed ranges remain visible.")
  public Job reviewStatus(String reviewJobId) throws java.io.IOException {
    return validateSources(reviewJobId, java.util.Set.of()).job();
  }

  /** Operation-local decoded text; build coordinates only when a page or quote needs them. */
  private static final class Source {
    private final String version;
    private final String text;
    private SourcePositions positions;

    private Source(String version, String text) {
      this.version = version;
      this.text = text;
    }

    private String version() {
      return version;
    }

    private String text() {
      return text;
    }

    private SourcePositions positions() {
      if (positions == null) positions = new SourcePositions(text);
      return positions;
    }
  }

  private Source readSource(String path) throws java.io.IOException {
    var snapshot = files.get().reviewSnapshot(path);
    return new Source(snapshot.version(), snapshot.text());
  }

  private record Validated(Job job, Map<String, Source> snapshots) {
    private Validated {
      snapshots = Map.copyOf(snapshots);
    }
  }

  /** Decode only requested evidence, retaining fresh byte-hash checks for every target. */
  private Validated validateSources(String reviewJobId, java.util.Set<String> decoded)
      throws java.io.IOException {
    var scope = scope(AgentRunScope.current());
    var job = scopedReview.apply(scope).get(reviewJobId);
    var snapshots = new LinkedHashMap<String, Source>();
    for (var target : job.targets()) {
      String version;
      try {
        if (decoded.contains(target.path())) {
          var snapshot = readSource(target.path());
          snapshots.put(target.path(), snapshot);
          version = snapshot.version();
        } else version = files.get().reviewVersion(target.path());
      } catch (java.io.IOException missing) {
        job = scopedReview.apply(scope).invalidate(reviewJobId, target.path(), "unavailable");
        continue;
      }
      if (!target.version().equals(version))
        job = scopedReview.apply(scope).invalidate(reviewJobId, target.path(), version);
    }
    return new Validated(job, snapshots);
  }

  /** Recheck current ownership and all source hashes immediately before accepting evidence. */
  private void verifyUnchanged(String id, Validated prior, String lastPath)
      throws java.io.IOException {
    var scope = scope(AgentRunScope.current());
    var job = scopedReview.apply(scope).get(id);
    boolean changed = "STALE_VERSION".equals(job.status());
    for (var target :
        job.targets().stream()
            .sorted(Comparator.comparing(t -> t.path().equals(lastPath)))
            .toList()) {
      String version;
      try {
        version = files.get().reviewVersion(target.path());
      } catch (java.io.IOException missing) {
        scopedReview.apply(scope).invalidate(id, target.path(), "unavailable");
        changed = true;
        continue;
      }
      if (!target.version().equals(version)) {
        scopedReview.apply(scope).invalidate(id, target.path(), version);
        changed = true;
      }
      var snapshot = prior.snapshots().get(target.path());
      if (snapshot != null && !snapshot.version().equals(version)) changed = true;
    }
    if (changed) throw staleReviewSubmission();
  }

  private static ReviewResultRejectedException staleReviewSubmission() {
    return new ReviewResultRejectedException(
        "STALE_VERSION",
        "Check reviewStatus. If the job is STALE_VERSION, use restartReview, then read and assess"
            + " the current source before submitting again.");
  }

  /** Coverage-free, paginated access to preserved candidate findings. */
  public record FindingsPage(
      String id,
      String status,
      int offset,
      Integer nextOffset,
      int totalFindings,
      List<Finding> findings) {
    public FindingsPage {
      findings = List.copyOf(findings);
    }
  }

  /** Return candidates without replaying every target and saved assessment. */
  @Tool(
      description =
          "Get preserved findings for a legacy reviewJobId returned by beginReview. "
              + "For a durable taskId returned by beginRepositoryReview or listReviewTasks, use listReviewTaskResults instead. "
              + "Use offset=0 and limit=5 initially, then nextOffset until null. Includes original evidence, "
              + "assessment and verificationStatus (VERIFIED means source quote matched, not semantic correctness). "
              + "Revalidates current source versions; corroborate candidates before repairs or dismissReviewFinding.")
  public FindingsPage reviewFindings(String reviewJobId, int offset, int limit)
      throws java.io.IOException {
    Job job;
    try {
      job = reviewStatus(reviewJobId);
    } catch (IllegalArgumentException failure) {
      if (!"REVIEW_JOB_NOT_FOUND".equals(failure.getMessage())) throw failure;
      throw new dev.mikoto2000.rei.toolcontract.ToolAccessDeniedException(
          "REVIEW_JOB_NOT_FOUND",
          "指定された reviewJobId のレビューを参照できません。",
          "永続レビューの taskId で保存済みの評価・指摘を取得する場合は listReviewTaskResults を使ってください。taskId は listReviewTasks で確認できます。");
    }
    int start = Math.min(Math.max(0, offset), job.findings().size());
    int end = Math.min(start + Math.max(1, Math.min(10, limit)), job.findings().size());
    return new FindingsPage(
        job.id(),
        job.status(),
        start,
        end < job.findings().size() ? end : null,
        job.findings().size(),
        List.copyOf(job.findings().subList(start, end)));
  }

  /**
   * 変更内容のレビューに関する確認済みを処理する。
   *
   * <p>Called only after a model request containing these exact pages has successfully completed.
   */
  public void confirmed(AgentRunContext owner, List<Page> pages) {
    var grouped = new LinkedHashMap<String, List<Range>>();
    for (var page : pages) {
      if (!hash(page.content()).equals(page.range().contentHash()))
        throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
      if (page.reviewJobId().startsWith("durable:")) {
        confirmDurable(owner, page);
      } else
        grouped.computeIfAbsent(page.reviewJobId(), ignored -> new ArrayList<>()).add(page.range());
    }
    grouped.forEach((job, ranges) -> scopedReview.apply(scope(owner)).delivered(job, ranges));
  }

  private void confirmDurable(AgentRunContext owner, Page page) {
    String[] receipt = page.reviewJobId().split(":", -1);
    if (receipt.length != 3) throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
    var work = workItems();
    dev.mikoto2000.rei.durable.WorkItemStore.Claim claim;
    try {
      claim = work.current(taskScope(owner), receipt[1], owner.runId(), receipt[2]);
    } catch (IllegalArgumentException stale) {
      if ("STALE_CLAIM".equals(stale.getMessage())
          || "TASK_RUN_NOT_BOUND".equals(stale.getMessage())) return;
      throw stale;
    }
    var item = claim.item();
    if (!page.range().path().equals(item.path())
        || !page.range().version().equals(item.version())
        || page.range().span().start() != item.start()
        || page.range().span().end() != item.end())
      throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
    work.delivered(taskScope(owner), claim, page.range().contentHash());
  }

  /** 受信した内容を利用できるよう、ページを復元する。 */
  private static List<Page> decodePages(String result) throws java.io.IOException {
    var tree = StorageDatabase.JSON.readTree(result);
    if (tree.has("output")) {
      if (!tree.path("output").isTextual()
          || tree.path("truncated").asBoolean(true)
          || !hash(tree.path("output").asText()).equals(tree.path("outputSha256").asText()))
        throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
      tree = StorageDatabase.JSON.readTree(tree.path("output").asText());
    }
    var nodes = new ArrayList<com.fasterxml.jackson.databind.JsonNode>();
    if (tree.isArray()) {
      if (tree.isEmpty() || tree.size() > 4)
        throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
      tree.forEach(nodes::add);
    } else nodes.add(tree);
    var pages = new ArrayList<Page>();
    for (var node : nodes) {
      var page = StorageDatabase.JSON.treeToValue(node, Page.class);
      if (page == null
          || page.reviewJobId() == null
          || page.range() == null
          || page.content() == null
          || !hash(page.content()).equals(page.range().contentHash()))
        throw new IllegalArgumentException("REVIEW_RESULT_INVALID");
      pages.add(page);
    }
    return List.copyOf(pages);
  }

  /** 変更内容のレビューで用いる受付記録を返す。 */
  public static Receipt receipt(String result) {
    try {
      var page = decodePages(result).getFirst();
      return new Receipt(page.reviewJobId(), page.range(), hash(result));
    } catch (java.io.IOException invalid) {
      throw new IllegalArgumentException("REVIEW_RESULT_INVALID", invalid);
    }
  }

  /**
   * 変更内容のレビューで受け渡す待機中を表す。
   *
   * @param path パス
   * @param version 形式のバージョン
   * @param start 開始
   * @param end 終了
   * @param startLine 開始行
   * @param startOffset 開始開始位置
   * @param state 状態
   */
  public record Pending(
      String path,
      String version,
      int start,
      int end,
      int startLine,
      int startOffset,
      String state) {}

  /** 変更内容のレビューで用いるレビュー待機中を返す。 */
  @Tool(
      description =
          "Return missing review spans with exact source version and next character offset. Stale, undelivered and unreviewed spans remain pending. Use reviewFindings for preserved findings and restartReview for changed sources.")
  public List<Pending> reviewPending(String reviewJobId) throws java.io.IOException {
    return pending(reviewStatus(reviewJobId));
  }

  private List<Pending> pending(Job job) {
    var pending = new ArrayList<Pending>();
    for (var target : job.targets())
      for (var required : target.required()) {
        var complete =
            job.ranges().stream()
                .filter(e ->
                    e.reviewed()
                        && e.delivered()
                        && !e.stale()
                        && e.range().path().equals(target.path())
                        && e.range().version().equals(target.version()))
                .map(e -> e.range().span())
                .sorted(Comparator.comparingInt(Span::start))
                .toList();
        int cursor = required.start();
        for (var span : complete) {
          if (span.end() <= cursor || span.start() >= required.end()) continue;
          if (span.start() > cursor)
            pending.add(
                pending(target, cursor, Math.min(span.start(), required.end()), job.status()));
          cursor = Math.max(cursor, Math.min(span.end(), required.end()));
        }
        if (cursor < required.end() || required.start() == required.end() && complete.isEmpty())
          pending.add(pending(target, cursor, required.end(), job.status()));
      }
    return List.copyOf(pending);
  }

  /** 後続の処理で判断できるよう、未完了の対象を返す。 */
  private Pending pending(Target target, int start, int end, String state) {
    int[] position = {1, 0};
    try {
      var text = files.get().reviewSnapshot(target.path()).text();
      if (start <= text.length()) position = position(text, start);
    } catch (java.io.IOException unavailable) {
      /* Old-version coordinates remain visible on unavailable source. */
    }
    return new Pending(
        target.path(), target.version(), start, end, position[0], position[1], state);
  }

  /** 変更内容のレビューに関する確認済みプロンプトを処理する。 */
  public void confirmedPrompt(
      org.springframework.ai.chat.prompt.Prompt prompt, AgentRunContext owner) {
    var pages = new ArrayList<Page>();
    for (var message : prompt.getInstructions())
      if (message instanceof org.springframework.ai.chat.messages.ToolResponseMessage tool
          && tool.getMetadata().get("rei.reviewReceipts") instanceof Map<?, ?> receipts) {
        for (var response : tool.getResponses())
          if (receipts.get(response.id())
                  instanceof dev.mikoto2000.rei.tooldelivery.ToolResultMetadata.ReceiptValue receipt
              && hash(response.responseData()).equals(receipt.serializedHash())) {
            try {
              pages.addAll(decodePages(response.responseData()));
            } catch (java.io.IOException invalid) {
              throw new IllegalArgumentException("REVIEW_RESULT_INVALID", invalid);
            }
          }
      }
    if (!pages.isEmpty()) confirmed(owner, pages);
  }

  private Page pageAt(
      String job, Target target, String source, int start, int end, int[] from, int[] to) {
    String body = source.substring(start, end);
    return new Page(
        job,
        new Range(
            target.path(),
            target.version(),
            new Span(start, end, from[0], to[0], from[1], to[1]),
            hash(body)),
        start,
        end,
        end < source.length(),
        body);
  }

  /** 利用量や必要量を判断するため、レビューツール一覧を概算する。 */
  private int estimate(Object page) {
    try {
      String wire = StorageDatabase.JSON.writeValueAsString(page);
      var owner = AgentRunScope.current();
      if (owner != null && owner.conversationId().startsWith("subagent:"))
        wire =
            StorageDatabase.JSON.writeValueAsString(
                Map.of(
                    "evidenceId",
                    "00000000-0000-0000-0000-000000000000",
                    "tool",
                    page instanceof List<?> ? "readReviewPages" : "readReviewFile",
                    "inputSha256",
                    "0".repeat(64),
                    "outputSha256",
                    "0".repeat(64),
                    "output",
                    wire,
                    "truncated",
                    false));
      return estimator.text(wire);
    } catch (java.io.IOException error) {
      throw new IllegalStateException(error);
    }
  }

  /** 変更内容のレビューにおいて、境界に該当するか判定する。 */
  private static boolean boundary(String source, int offset) {
    return offset >= 0
        && offset <= source.length()
        && (offset == 0
            || offset == source.length()
            || !Character.isHighSurrogate(source.charAt(offset - 1))
            || !Character.isLowSurrogate(source.charAt(offset)));
  }

  /** 変更内容のレビューで用いる位置を返す。 */
  private static int[] position(String source, int offset) {
    int line = 1, beginning = 0;
    for (int i = 0; i < offset; i++)
      if (source.charAt(i) == '\n') {
        line++;
        beginning = i + 1;
      }
    return new int[] {line, offset - beginning};
  }

  /** 条件を満たさない操作を拒否するため、完了の前提条件を確認する。 */
  public void requireComplete(AgentRunContext owner) {
    String cursor = null;
    do {
      var page = tasks.forRun(taskScope(owner), owner.runId(), cursor, 100);
      for (var task : page.entries())
        if (!tasks.verify(taskScope(owner), task.id()).complete())
          throw new dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException(
              dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.REVIEW_PARTIAL);
      cursor = page.nextCursor();
    } while (cursor != null);
    for (var id : scopedReview.apply(scope(owner)).jobs())
      try {
        if (!reviewStatus(id).status().equals("COMPLETE"))
          throw new dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException(
              dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.REVIEW_PARTIAL);
      } catch (java.io.IOException error) {
        throw new dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException(
            dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason.REVIEW_PARTIAL);
      }
  }

  /** Select recovery operations from persisted state, without claiming or completing any work. */
  public java.util.Set<String> recoveryTools(AgentRunContext owner) {
    var scope = taskScope(owner);
    String cursor = null;
    do {
      var page = tasks.forRun(scope, owner.runId(), cursor, 100);
      for (var task : page.entries()) {
        if (tasks.verify(scope, task.id()).complete()) continue;
        if (task.enumeration().equals("SCANNING") || task.enumeration().equals("VALIDATING"))
          return java.util.Set.of("scanReviewSnapshot");
        if (task.enumeration().equals("SEALED")) {
          var running = workItems().running(scope, task.id(), owner.runId());
          return running == null
              ? java.util.Set.of("readNextReviewWorkItem", "readNextReviewWorkItems")
              : java.util.Set.of("submitReviewWorkItem", "readReviewWorkItem");
        }
      }
      cursor = page.nextCursor();
    } while (cursor != null);
    for (var id : scopedReview.apply(scope(owner)).jobs()) {
      var job = scopedReview.apply(scope(owner)).get(id);
      if (!job.status().equals("COMPLETE"))
        return java.util.Set.of(
            "reviewStatus",
            "reviewPending",
            "restartReview",
            "readReviewFile",
            "readReviewPages",
            "readNextReviewWorkItem",
            "submitReviewWorkItem",
            "submitReviewResult",
            "submitReviewPage",
            "submitReviewPages");
    }
    return java.util.Set.of();
  }

  /** Saved range assessments survive prompt eviction; this snapshot does not mark new reviews. */
  public String continuationSummary(AgentRunContext owner) {
    var durable = tasks.tasks(taskScope(owner), null, 3);
    var current = tasks.forRun(taskScope(owner), owner.runId(), null, 3);
    var jobs =
        scopedReview.apply(scope(owner)).jobs().stream()
            .map(id -> scopedReview.apply(scope(owner)).get(id))
            .toList();
    var incomplete = jobs.stream().filter(job -> !job.status().equals("COMPLETE")).toList();
    var rows = new ArrayList<Map<String, Object>>();
    for (var job : incomplete) {
      var row =
          Map.<String, Object>of(
              "reviewJobId",
              job.id(),
              "status",
              job.status(),
              "targetFiles",
              job.targets().size(),
              "reviewedRanges",
              job.ranges().stream()
                  .filter(e -> e.reviewed() && e.delivered() && !e.stale())
                  .count(),
              "pendingSample",
              pending(job).stream().limit(3).toList());
      rows.add(row);
      if (StorageDatabase.JSON.valueToTree(rows).toString().length() > 3500) {
        rows.removeLast();
        break;
      }
      if (rows.size() >= 3) break;
    }
    return StorageDatabase.JSON
        .valueToTree(
            Map.of(
                "currentRunTasks",
                current.entries(),
                "currentRunTasksNextCursor",
                current.nextCursor() == null ? "" : current.nextCursor(),
                "durableTasks",
                durable.entries().stream()
                    .map(task ->
                        Map.of(
                            "taskId",
                            task.id(),
                            "state",
                            task.state(),
                            "enumeration",
                            task.enumeration(),
                            "nextAction",
                            "Use listReviewTaskResults(taskId) to report saved assessments and findings. Only if more review work is requested, resumeRepositoryReview, scan until SEALED, then readNextReviewWorkItem and submitReviewWorkItem by IDs."))
                    .toList(),
                "durableTasksNextCursor",
                durable.nextCursor() == null ? "" : durable.nextCursor(),
                "registeredJobs",
                jobs.size(),
                "completedJobs",
                jobs.size() - incomplete.size(),
                "incompleteJobs",
                incomplete.size(),
                "findingJobs",
                jobs.stream()
                    .filter(job -> !job.findings().isEmpty())
                    .limit(3)
                    .map(job ->
                        Map.of(
                            "reviewJobId",
                            job.id(),
                            "status",
                            job.status(),
                            "findings",
                            job.findings().size(),
                            "nextAction",
                            "Use reviewFindings(offset=0,limit=5); corroborate and resolve candidates. "
                                + "Coverage COMPLETE alone does not mean requested repairs are finished."))
                    .toList(),
                "savedPendingSample",
                rows))
        .toString();
  }

  /** 終了時の状態を確定するため、実行を完了させる。 */
  public void finishRun(
      AgentRunContext owner, boolean cancelled, boolean failed, AgentRunContext parent) {
    if (owner == null || owner.projectId() == null) return;
    var scope = scope(owner);
    for (var id : scopedReview.apply(scope).jobs()) {
      var job = scopedReview.apply(scope).get(id);
      if (!job.participants().contains(scope)) continue;
      if (!job.status().equals("COMPLETE") && (cancelled || failed))
        scopedReview.apply(scope).stop(id, cancelled);
      if (parent != null
          && parent.projectId() != null
          && parent.projectId().equals(owner.projectId())
          && job.owner().equals(scope)) scopedReview.apply(scope).grant(id, scope(parent));
    }
    clearRawResults.accept(owner.runId());
  }

  /** 内容の同一性を照合するためのハッシュ値を求める。 */
  public static String hash(String content) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(content.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException error) {
      throw new IllegalStateException(error);
    }
  }
}
