package dev.mikoto2000.rei.workcontext;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.RunCancellation;
import dev.mikoto2000.rei.modeloptions.WorkContextInput;
import java.time.Instant;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.stereotype.Component;

/** 作業文脈の引き継ぎに必要な作業文脈対話の補助を扱う。 */
@Component
public class WorkContextAdvisor implements BaseAdvisor {
  /** サービス。 */
  private final WorkContextService service;

  /** この機能の動作設定。 */
  private final WorkContextProperties properties;

  /** Gitの情報。 */
  private final WorkContextGit git;

  /** 指定された値や利用先を使って、WorkContextAdvisorを初期化する。 */
  public WorkContextAdvisor(
      WorkContextService service, WorkContextProperties properties, WorkContextGit git) {
    this.service = service;
    this.properties = properties;
    this.git = git;
  }

  /** 作業文脈の引き継ぎの本処理へ渡す文脈を準備する。 */
  @Override
  public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
    var owner = request.context().get(AgentRunContext.class.getName());
    if (!(owner instanceof AgentRunContext run) || run.projectId() == null) return request;
    try {
      var saved = service.current(run.projectId()).orElse(null);
      if (saved == null)
        return request
            .mutate()
            .prompt(WorkContextInput.observed(request.prompt(), run, ""))
            .build();
      if (!run.projectId().equals(saved.projectId()))
        throw new IllegalStateException("Stored work context project mismatch");
      if (request.context().get(dev.mikoto2000.rei.context.CancelledTaskHistory.KEY)
          instanceof dev.mikoto2000.rei.context.CancelledTaskHistory cancelled) {
        saved = forPrompt(saved, cancelled);
      }
      String text =
          new WorkContextFormatter()
              .context(
                  saved,
                  git.capture(run.projectRoot(), Instant.now()),
                  properties.maxContextTokens());
      return request
          .mutate()
          .prompt(WorkContextInput.observed(request.prompt(), run, text))
          .build();
    } catch (RuntimeException error) {
      RunCancellation.propagate(error);
      org.slf4j.LoggerFactory.getLogger(getClass())
          .warn(
              "Work Context unavailable; continuing chat: {} /work show で保存状態を確認してください。",
              dev.mikoto2000.rei.core.diagnostic.FailureDiagnostics.classify(error).display());
      return request.mutate().prompt(WorkContextInput.unavailable(request.prompt(), run)).build();
    }
  }

  /** 作業文脈の引き継ぎの実行結果を受け取り、後続の処理へ反映する。 */
  @Override
  public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
    return response;
  }

  /** 他の補助処理と組み合わせる際の適用順序を返す。 */
  @Override
  public int getOrder() {
    return -109;
  }

  /** Omit abandoned execution intent while retaining observed effects in the prompt. */
  static WorkContext forPrompt(
      WorkContext saved, dev.mikoto2000.rei.context.CancelledTaskHistory cancelled) {
    if (cancelled.runIds().isEmpty()) return saved;
    var items =
        saved.items().stream()
            .filter(item -> {
              if (switch (item.kind()) {
                case ARTIFACT, COMPLETED_WORK, VERIFICATION, DECISION -> true;
                default -> false;
              }) return true;
              return !item.evidence().isEmpty()
                  && item.evidence().stream().noneMatch(e -> cancelled.runIds().contains(e.runId()))
                  && item.evidence().stream().anyMatch(e -> cancelled.allowsState(e.runId()));
            })
            .toList();
    return new WorkContext(
        saved.projectId(),
        saved.revision(),
        saved.createdAt(),
        saved.updatedAt(),
        saved.git(),
        items,
        saved.processedRuns());
  }
}
