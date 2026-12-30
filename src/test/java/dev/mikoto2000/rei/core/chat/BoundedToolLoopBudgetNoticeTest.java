package dev.mikoto2000.rei.core.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Diagnostic;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Stage;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetNotice;
import dev.mikoto2000.rei.toolcontract.FileResultFailure;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;

/** 上限付きの入口でも、結果上限の案内で同じ Run を終える契約を検証するテスト。 */
class BoundedToolLoopBudgetNoticeTest {
  /** 検証に使う一時ディレクトリ。 */
  @TempDir Path root;

  /** 上限超過の後は、後続ツールを実行せずモデルも呼び直さないことを確認する。 */
  @Test
  void aBudgetFailureEndsTheTurnBeforeAnotherModelCallOrSiblingExecution() {
    String broadArguments = "{\"queries\":[{\"pattern\":\"broad\"}]}";
    String lateArguments = "{\"queries\":[{\"pattern\":\"late\"}]}";
    var diagnostic = new Diagnostic(Stage.SEARCH_BATCH, 8000, 9000, null, null, 1);
    var grepCalls = new AtomicInteger();
    var otherCalls = new AtomicInteger();
    ToolCallback grep =
        callback(
            "grepMultiQuery",
            input -> {
              grepCalls.incrementAndGet();
              return FileResultFailure.GREP.result(diagnostic);
            });
    ToolCallback other =
        callback(
            "countFileLines",
            input -> {
              otherCalls.incrementAndGet();
              return "[]";
            });
    var modelCalls = new AtomicInteger();
    ChatModel model =
        new ChatModel() {
          /** 検証用に、ストリーミングだけを使うことを表明する。 */
          public ChatResponse call(Prompt prompt) {
            throw new UnsupportedOperationException();
          }

          /** 検証用に、上限超過のツール呼び出しだけを返す。 */
          public Flux<ChatResponse> stream(Prompt prompt) {
            modelCalls.incrementAndGet();
            return Flux.just(
                new ChatResponse(
                    List.of(
                        new Generation(
                            AssistantMessage.builder()
                                .toolCalls(
                                    List.of(
                                        new AssistantMessage.ToolCall(
                                            "broad", "function", "grepMultiQuery", broadArguments),
                                        new AssistantMessage.ToolCall(
                                            "late", "function", "grepMultiQuery", lateArguments),
                                        new AssistantMessage.ToolCall(
                                            "other",
                                            "function",
                                            "countFileLines",
                                            "{\"paths\":[\"a.txt\"]}")))
                                .build()))));
          }
        };
    var options = OpenAiChatOptions.builder().toolCallbacks(List.of(grep, other)).build();
    var remaining = new AtomicInteger(4);
    var thrown =
        catchThrowable(() ->
            new BoundedToolLoop()
                .runWithHistory(
                    model,
                    new Prompt("Find the referenced symbols", options),
                    remaining,
                    new AgentRunContext("child", "subagent:child", root),
                    () -> {})
                .block());
    var notice = reactor.core.Exceptions.unwrap(thrown);
    assertThat(notice).isInstanceOf(FileResultBudgetNotice.class);
    assertThat(notice.getMessage()).contains("maxMatches", "新しいメッセージ");
    assertThat(modelCalls).hasValue(1);
    assertThat(grepCalls).hasValue(1);
    assertThat(otherCalls).hasValue(0);
  }

  /** 検証用のツール呼び出しを、指定された名前と結果で用意する。 */
  private static ToolCallback callback(String name, Function<String, String> call) {
    return new ToolCallback() {
      /** 検証用に、ツール定義を返す。 */
      public ToolDefinition getToolDefinition() {
        return ToolDefinition.builder().name(name).description("fixture").inputSchema("{}").build();
      }

      /** 検証用に、指定された結果を返す。 */
      public String call(String input) {
        return call.apply(input);
      }

      /** 検証用に、指定された結果を返す。 */
      public String call(String input, ToolContext context) {
        return call.apply(input);
      }
    };
  }
}
