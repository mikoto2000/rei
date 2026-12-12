package dev.mikoto2000.rei.core.chat;

import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.springframework.ai.chat.messages.Message;

/**
 * 会話の実行に必要な実行継続入力を扱う。
 *
 * <p>Narrow asynchronous dependency seam at the existing completed-tool-batch boundary.
 */
public interface RunContinuation {
  /**
   * 会話の実行で受け渡す待機中ツール一覧を表す。
   *
   * @param text テキスト
   * @param calls 呼び出し回数
   * @param completed 完了
   * @param argumentCorrections 引数補正一覧
   * @param schemaVersion 継続形式のバージョン（旧形式は0、保護参照は1、元の親受付を必須とする場合は2）
   * @param assistantReference 元のモデル応答への参照
   * @param completedCount 成功済み prefix の件数
   * @param completedReference 配信属性付き prefix 結果への参照
   */
  record PendingTools(
      String text,
      List<org.springframework.ai.chat.messages.AssistantMessage.ToolCall> calls,
      List<org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse> completed,
      Set<String> argumentCorrections,
      int schemaVersion,
      dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Ref assistantReference,
      int completedCount,
      dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Ref completedReference) {
    /** 受け取った情報からPendingToolsを作成する。 */
    public PendingTools {
      if (schemaVersion < 0
          || schemaVersion > 2
          || (schemaVersion >= 1) != (assistantReference != null))
        throw new IllegalArgumentException("Invalid pending model message reference");
      calls = List.copyOf(calls);
      completed = List.copyOf(completed);
      if (schemaVersion == 0) {
        if (completedReference != null)
          throw new IllegalArgumentException("Invalid pending model message reference");
        completedCount = completed.size();
      } else if (completedCount < 0
          || completedCount > calls.size()
          || (completedCount > 0) != (completedReference != null)
          || (!completed.isEmpty() && completed.size() != completedCount))
        throw new IllegalArgumentException("Invalid completed model message reference");
      argumentCorrections =
          argumentCorrections == null ? Set.of() : Set.copyOf(argumentCorrections);
    }

    public PendingTools(
        String text,
        List<org.springframework.ai.chat.messages.AssistantMessage.ToolCall> calls,
        List<org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse> completed,
        Set<String> argumentCorrections) {
      this(text, calls, completed, argumentCorrections, 0, null, completed.size(), null);
    }

    public PendingTools(
        String text,
        List<org.springframework.ai.chat.messages.AssistantMessage.ToolCall> calls,
        List<org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse> completed,
        Set<String> argumentCorrections,
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Ref assistantReference) {
      this(
          text,
          calls,
          completed,
          argumentCorrections,
          assistantReference == null ? 0 : 1,
          assistantReference,
          completed.size(),
          null);
    }

    public PendingTools(
        String text,
        List<org.springframework.ai.chat.messages.AssistantMessage.ToolCall> calls,
        List<org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse> completed,
        Set<String> argumentCorrections,
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Ref assistantReference,
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.Ref completedReference) {
      this(
          text,
          calls,
          completed,
          argumentCorrections,
          assistantReference == null ? 0 : 1,
          assistantReference,
          completed.size(),
          completedReference);
    }

    /** 会話の実行を利用するため、指定を補って共通の初期化へ引き渡す。 */
    public PendingTools(
        String text,
        List<org.springframework.ai.chat.messages.AssistantMessage.ToolCall> calls,
        List<org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse> completed) {
      this(text, calls, completed, Set.of());
    }
  }

  /**
   * 会話の実行で受け渡す保存済みを表す。
   *
   * @param request 要求
   * @param messages メッセージ一覧
   * @param budget 予算
   * @param pendingTools 待機中ツール一覧
   */
  record Saved(
      String request,
      List<Message> messages,
      OutputLimitRunBudget.Snapshot budget,
      PendingTools pendingTools,
      List<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReplayReference>
          replayReferences,
      dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History protocolHistory,
      @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          dev.mikoto2000.rei.llm.RunLlmConnection connection,
      @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
          boolean inferencePending) {
    public Saved {
      if (inferencePending
          && (pendingTools != null
              || budget == null
              || budget.llmCalls() < 1
              || connection == null
              || !connection.named()
              || messages == null
              || messages.isEmpty()
              || replayReferences == null
              || replayReferences.isEmpty()
              || protocolHistory == null
              || protocolHistory.input() == null
              || protocolHistory.input().entries().isEmpty()))
        throw new IllegalArgumentException("Invalid reserved inference continuation");
      messages = messages == null ? null : Collections.unmodifiableList(new ArrayList<>(messages));
      replayReferences = replayReferences == null ? null : List.copyOf(replayReferences);
    }

    public Saved(
        String request,
        List<Message> messages,
        OutputLimitRunBudget.Snapshot budget,
        PendingTools pendingTools,
        List<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReplayReference>
            replayReferences,
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History protocolHistory,
        dev.mikoto2000.rei.llm.RunLlmConnection connection) {
      this(
          request,
          messages,
          budget,
          pendingTools,
          replayReferences,
          protocolHistory,
          connection,
          false);
    }

    public Saved(
        String request,
        List<Message> messages,
        OutputLimitRunBudget.Snapshot budget,
        PendingTools pendingTools,
        List<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReplayReference>
            replayReferences,
        dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.History protocolHistory) {
      this(request, messages, budget, pendingTools, replayReferences, protocolHistory, null);
    }

    public Saved(
        String request,
        List<Message> messages,
        OutputLimitRunBudget.Snapshot budget,
        PendingTools pendingTools,
        List<dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore.ReplayReference>
            replayReferences) {
      this(request, messages, budget, pendingTools, replayReferences, null);
    }

    public Saved(
        String request,
        List<Message> messages,
        OutputLimitRunBudget.Snapshot budget,
        PendingTools pendingTools) {
      this(request, messages, budget, pendingTools, null);
    }

    /** 会話の実行を利用するため、指定を補って共通の初期化へ引き渡す。 */
    public Saved(String request, List<Message> messages, OutputLimitRunBudget.Snapshot budget) {
      this(request, messages, budget, null);
    }
  }

  /** 保存済みの記録から、利用する状態を復元する。 */
  Saved restore(AgentRunContext owner);

  /** 会話の実行において、中断に該当するか判定する。 */
  boolean suspend(RunExecutionContext execution, List<Message> history);

  /** Empty means durably suspended; named inference requires an explicit continuation. */
  default java.util.Optional<org.springframework.ai.chat.prompt.Prompt> prepareInference(
      RunExecutionContext execution, org.springframework.ai.chat.prompt.Prompt prompt) {
    throw new IllegalStateException("Inference export approval continuation unavailable");
  }

  /** 会話の実行に関する関連付け親を処理する。 */
  default void attachParent(
      AgentRunContext owner,
      OutputLimitRunBudget.LlmCallReservation reservation,
      java.util.function.Consumer<ChatExecutionResult> completed) {}

  /** 会話の実行に関する関連付けの解除親を処理する。 */
  default void detachParent(AgentRunContext owner) {}

  /** 会話の実行に関する終端を処理する。 */
  default void terminal(AgentRunContext owner) {}

  /** 公開状態の終端確定を待たず、終了済み処理の結果を継続台帳へ引き渡す。 */
  default void terminal(AgentRunContext owner, ChatExecutionResult result) {
    terminal(owner);
  }

  /** 要求を後続の処理へ引き渡すため、案内を受け付ける。 */
  default void acceptGuidance(AgentRunContext owner, List<Message> guidance) {}
}
