package dev.mikoto2000.rei.event;

import dev.mikoto2000.rei.core.diagnostic.FailureDiagnostics;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Diagnostic;
import dev.mikoto2000.rei.toolcontract.FileResultFailure;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * ToolCallback の実行前後で Agent Event を発行する Decorator。
 *
 * <p>各 Tool 実装に個別追加するのではなく、共通実行境界である {@code call} をラップして tool.started / tool.completed /
 * tool.failed を発行する。 結果全文は payload に格納せず、要約情報のみを保持する。
 */
public class ToolEventCallbackDecorator
    implements dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration.Registered {

  // Only requested filesystem operations may recover. A missing internal resource in
  // another tool (for example checkpoint storage) must still fail the Run.
  /** ファイルツール一覧。 */
  private static final java.util.Set<String> FILE_TOOLS =
      java.util.Set.of(
          "readMultiFile",
          "readFile",
          "readTextFile",
          "readTextFileRange",
          "readPdfFile",
          "readBinaryFile",
          "countFileLines",
          "findFile",
          "listFile",
          "grepMultiQuery",
          "searchAndRead",
          "searchFilePage",
          "readSkillResource",
          "writeMultiFile",
          "writeTextFile",
          "writeBinaryFile",
          "applyTextDiff",
          "deleteFile",
          "copyFile",
          "moveFile",
          "createDirectories");

  /** 委譲先。 */
  private final ToolCallback delegate;

  /** 実行状況の通知を生成する窓口。 */
  private final AgentEventFactory eventFactory;

  /** 実行状況の通知先。 */
  private final AgentEventPublisher eventPublisher;

  /** 指定された値や利用先を使って、ToolEventCallbackDecoratorを初期化する。 */
  public ToolEventCallbackDecorator(
      ToolCallback delegate, AgentEventFactory eventFactory, AgentEventPublisher eventPublisher) {
    this.delegate = delegate;
    this.eventFactory = eventFactory;
    this.eventPublisher = eventPublisher;
  }

  /** 実行状況の通知において、レビューページに該当するか判定する。 */
  @Override
  public boolean reviewPage() {
    return delegate
            instanceof
            dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration.Registered registered
        && registered.reviewPage();
  }

  /** 実行状況の通知で用いる配信種類を返す。 */
  @Override
  public dev.mikoto2000.rei.core.contextbudget.ResultDelivery.Kind deliveryKind() {
    return dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration.kind(delegate);
  }

  /** 実行状況の通知で参照するツール定義を返す。 */
  @Override
  public ToolDefinition getToolDefinition() {
    return delegate.getToolDefinition();
  }

  /** 実行状況の通知の要求を実行し、呼び出し元へ結果を返す。 */
  @Override
  public String call(String toolInput) {
    return emitAndCall(toolInput, null, () -> delegate.call(toolInput));
  }

  /** 実行状況の通知の要求を実行し、呼び出し元へ結果を返す。 */
  @Override
  public String call(String toolInput, ToolContext toolContext) {
    return emitAndCall(toolInput, toolContext, () -> delegate.call(toolInput, toolContext));
  }

  /** 実行状況の通知で用いる通知および呼び出しを返す。 */
  private String emitAndCall(String toolInput, ToolContext toolContext, Supplier<String> caller) {
    var owner = dev.mikoto2000.rei.core.chat.AgentRunScope.current();
    if (toolContext != null
        && toolContext
                .getContext()
                .get(dev.mikoto2000.rei.core.chat.AgentRunContext.class.getName())
            instanceof dev.mikoto2000.rei.core.chat.AgentRunContext captured) owner = captured;
    RunExecutionContext execution =
        toolContext != null
                && toolContext.getContext().get(RunExecutionContext.KEY)
                    instanceof RunExecutionContext captured
            ? captured
            : null;
    var modelBudget =
        execution == null
            ? dev.mikoto2000.rei.llm.ModelCallBudgetScope.current()
            : execution.modelCallBudget();
    var scope = dev.mikoto2000.rei.core.chat.AgentRunScope.open(owner);
    try (scope) {
      var budgetScope = dev.mikoto2000.rei.llm.ModelCallBudgetScope.open(modelBudget);
      try (budgetScope) {
        String toolName = delegate.getToolDefinition().name();
        String toolCallId = resolveToolCallId(toolContext);
        long startedAtNanos = System.nanoTime();

        publishBoundary(
            toolContext, eventFactory.toolStarted(toolCallId, toolName, summarize(toolInput)));
        String result;
        try {
          // Cancellation can arrive while the durable STARTED boundary is being written.
          if (Thread.currentThread().isInterrupted())
            throw new java.util.concurrent.CancellationException();
          if (execution != null) execution.checkActive();
          result = caller.get();
        } catch (RuntimeException | Error e) {
          var fileFailure = FileResultFailure.forTool(toolName);
          Diagnostic fileBudget = null;
          String fileBudgetResult = null;
          if (fileFailure != null && e instanceof RuntimeException) {
            var exceeded = fileResultBudget(e);
            if (exceeded != null) {
              fileBudget = exceeded.diagnostic();
              fileBudgetResult = fileFailure.result(fileBudget);
            }
          }
          String searchFailure =
              e instanceof RuntimeException runtime ? searchFailureResult(toolName, runtime) : null;
          String structuredFailure =
              e instanceof RuntimeException
                      && !Thread.currentThread().isInterrupted()
                      && !RunExecutionContext.isControlFailure(e)
                  ? FailureDiagnostics.toolFailureResult(e)
                  : null;
          var diagnostic = FailureDiagnostics.safeError(e);
          ErrorInformation reported = diagnostic;
          if (fileBudgetResult != null) {
            reported =
                new ErrorInformation(
                    FileResultBudgetExceededException.class.getSimpleName(),
                    fileFailure.display(fileBudget),
                    FileResultBudgetExceededException.CODE);
          } else if (searchFailure == null
              && structuredFailure == null
              && !FailureDiagnostics.GOOGLE_REAUTHORIZATION_REQUIRED.equals(diagnostic.code())) {
            reported =
                new ErrorInformation(e.getClass().getSimpleName(), summarize(e.getMessage()), null);
          }
          try {
            publishBoundary(
                toolContext, eventFactory.toolFailed(toolCallId, toolName, reported, fileBudget));
          } catch (RuntimeException | Error recording) {
            if (e instanceof Error) {
              if (recording != e) e.addSuppressed(recording);
              throw e;
            }
            throw recording;
          }
          if (fileBudgetResult != null) {
            if (Thread.currentThread().isInterrupted())
              throw new java.util.concurrent.CancellationException();
            if (execution != null) execution.checkActive();
            return fileBudgetResult;
          }
          if (searchFailure != null) return searchFailure;
          if (structuredFailure != null) return structuredFailure;
          if (e instanceof RuntimeException
              && FILE_TOOLS.contains(toolName)
              && !Thread.currentThread().isInterrupted()) {
            if (diagnostic.code().equals("source_missing")
                || diagnostic.code().equals("file_unavailable")) {
              // Return an explicit failure to the model, never a successful/empty read.
              // Keep TOOL_FAILED above; do not emit TOOL_COMPLETED for this invocation.
              return "{\"success\":false,\"error\":\""
                  + diagnostic.code()
                  + "\",\"message\":\""
                  + diagnostic.message()
                  + "\",\"guidance\":\"findFile または listFile で実際のパスを確認してください。同じ存在しないパスへの再試行を繰り返さず、見つからない場合は未確認として記録し、他の対象の作業を続けてください。操作が成功したとは扱わないでください。\"}\n";
            }
          }
          throw e;
        }
        long duration = Duration.ofNanos(System.nanoTime() - startedAtNanos).toMillis();
        // Storage failure after the side effect must leave STARTED, never falsely record FAILED.
        publishBoundary(
            toolContext,
            eventFactory.toolCompleted(
                toolCallId,
                toolName,
                duration,
                toolName.equals("readMultiFile")
                    ? ReadMultiFileLogSummary.summarize(toolInput, result)
                    : summarize(result)));
        return result;
      }
    }
  }

  private static FileResultBudgetExceededException fileResultBudget(Throwable error) {
    if (Thread.currentThread().isInterrupted() || RunExecutionContext.isControlFailure(error))
      return null;
    FileResultBudgetExceededException budgetFailure = null;
    for (int depth = 0; error != null && depth < 16; depth++, error = error.getCause()) {
      if (error instanceof java.util.concurrent.TimeoutException
          || error instanceof java.io.InterruptedIOException
          || error instanceof java.net.http.HttpTimeoutException
          || error instanceof java.sql.SQLTimeoutException
          || error instanceof dev.mikoto2000.rei.toolcontract.ToolReadRejectedException
          || error instanceof dev.mikoto2000.rei.toolcontract.ToolAccessDeniedException)
        return null;
      if (error instanceof FileResultBudgetExceededException exceeded) budgetFailure = exceeded;
    }
    return budgetFailure;
  }

  private void publishBoundary(ToolContext context, AgentEvent event) {
    if (context != null
        && context.getContext().get(dev.mikoto2000.rei.core.stagnation.RunExecutionContext.KEY)
            instanceof dev.mikoto2000.rei.core.stagnation.RunExecutionContext execution) {
      dev.mikoto2000.rei.persistence.SqliteSaveBudget.withCancellation(
          execution::isCancelled, () -> eventPublisher.publishBoundary(event));
    } else {
      eventPublisher.publishBoundary(event);
    }
  }

  /** 検索先の障害は失敗結果として返し、独立したローカル作業を続行できるようにする。 */
  private String searchFailureResult(String toolName, RuntimeException error) {
    if (!java.util.Set.of("webSearch", "webSearchAndRead").contains(toolName)
        || Thread.currentThread().isInterrupted()
        || RunExecutionContext.isControlFailure(error)) return null;
    Integer status = null;
    boolean recoverable = false;
    Throwable cause = error;
    for (int depth = 0; cause != null && depth < 16; depth++, cause = cause.getCause()) {
      if (cause instanceof dev.mikoto2000.rei.toolcontract.ExternalReadFailure external) {
        status = external.httpStatus();
        recoverable = true;
      }
      if (cause instanceof java.io.IOException) recoverable = true;
    }
    if (!recoverable) return null;
    var diagnostic = FailureDiagnostics.classify(error);
    if (FileResultBudgetExceededException.CODE.equals(diagnostic.code())) return null;
    return """
    {"success":false,"error":"%s","httpStatus":%s,"message":"%s","guidance":"検索結果は取得できていません。同じ検索の再試行を繰り返さず、既知の公式URLを取得するか、外部確認が不要なローカルのレビュー・修正を続けてください。外部確認が必要な項目は未確認として記録し、推測で確定しないでください。"}
    """
        .stripTrailing()
        .formatted(diagnostic.code(), status, diagnostic.message());
  }

  /** ToolContext から toolCallId を取得する。無ければ UUID を生成する。 */
  private String resolveToolCallId(ToolContext toolContext) {
    if (toolContext != null && toolContext.getContext() != null) {
      Object id = toolContext.getContext().get("toolCallId");
      if (id != null) {
        return id.toString();
      }
    }
    return UUID.randomUUID().toString();
  }

  /** 引数・結果の要約。全文を payload に入れないための summary を返す。 */
  private String summarize(String value) {
    if (value == null) {
      return "";
    }
    String sanitized = CredentialRedactor.redact(value);
    int maxLength = 120;
    if (sanitized.length() <= maxLength) {
      return sanitized;
    }
    return sanitized.substring(0, maxLength) + "... (" + sanitized.length() + " chars)";
  }
}
