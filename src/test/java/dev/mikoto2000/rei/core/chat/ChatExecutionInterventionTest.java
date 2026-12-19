package dev.mikoto2000.rei.core.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyList;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.chatmemory.ConversationMemory;
import dev.mikoto2000.rei.core.command.InlineFileAttachmentResolver;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.service.ModelHolderService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/** チャット実行追加入力の結果と状態の契約を検証するテスト。 */
class ChatExecutionInterventionTest {
  /** 会話の実行で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void stalledConsultationTimesOutAndClosesItsMailbox() throws Exception {
    var subscribed = new java.util.concurrent.CountDownLatch(1);
    var cancelled = new java.util.concurrent.CountDownLatch(1);
    ChatModel model =
        new ChatModel() {
          /** 検証用に、会話の実行で参照する選択可能な設定を返す。 */
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build();
          }

          /** 検証用に、会話の実行の要求を実行し、呼び出し元へ結果を返す。 */
          public ChatResponse call(Prompt p) {
            throw new UnsupportedOperationException();
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public Flux<ChatResponse> stream(Prompt p) {
            return Flux.<ChatResponse>never()
                .doOnSubscribe(subscription -> subscribed.countDown())
                .doOnCancel(cancelled::countDown);
          }
        };
    var clients = mock(dev.mikoto2000.rei.llm.LlmChatClientProvider.class);
    when(clients.parallelChatClient(AgentRunContext.Mode.CONVERSATION))
        .thenReturn(ChatClient.builder(model).build());
    var models = mock(dev.mikoto2000.rei.llm.LlmModelProvider.class);
    when(models.requestOptions(anyString(), any(), eq(true), any()))
        .thenReturn(
            org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build());
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    var service =
        new ChatExecutionService(
            clients,
            holder,
            models,
            new dev.mikoto2000.rei.llm.LlmProperties(),
            new CommandCancellationService(),
            Optional.empty(),
            Optional.empty());
    // Include cold advisor initialization without timing out before the source is subscribed.
    service.setConcurrentTimeout(java.time.Duration.ofSeconds(5));
    var queue = new UserInterventionQueue();
    var result =
        service.execute(
            new AgentRunContext(
                "consult",
                "session",
                Path.of("."),
                "A",
                AgentRunContext.RequestSource.WEB,
                AgentRunContext.Mode.CONVERSATION),
            "question",
            queue);
    assertThat(result.success()).isFalse();
    assertThat(result.errorMessage()).contains("timeout");
    assertThat(subscribed.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    assertThat(cancelled.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    assertThat(queue.offer("late")).isFalse();
  }

  /** 会話の実行で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(
      value = AgentRunContext.Mode.class,
      names = {"CONVERSATION", "READ_ONLY"})
  void consultationUsesRestrictedClientAndDoesNotExpandFileAttachmentsOrAutomateWork(
      AgentRunContext.Mode mode) {
    var prompts = new ArrayList<Prompt>();
    ChatModel model =
        new ChatModel() {
          /** 検証用に、会話の実行で参照する選択可能な設定を返す。 */
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build();
          }

          /** 検証用に、会話の実行の要求を実行し、呼び出し元へ結果を返す。 */
          public ChatResponse call(Prompt p) {
            throw new UnsupportedOperationException();
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public Flux<ChatResponse> stream(Prompt p) {
            prompts.add(p);
            return Flux.just(
                new ChatResponse(List.of(new Generation(new AssistantMessage("answer")))));
          }
        };
    var clients = mock(dev.mikoto2000.rei.llm.LlmChatClientProvider.class);
    when(clients.parallelChatClient(mode)).thenReturn(ChatClient.builder(model).build());
    var models = mock(dev.mikoto2000.rei.llm.LlmModelProvider.class);
    when(models.requestOptions(anyString(), any(), eq(true), any()))
        .thenReturn(
            org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build());
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    var service =
        new ChatExecutionService(
            clients,
            holder,
            models,
            new dev.mikoto2000.rei.llm.LlmProperties(),
            new CommandCancellationService(),
            Optional.empty(),
            Optional.empty());
    var automation = mock(dev.mikoto2000.rei.workcontext.WorkContextAutomation.class);
    var attachments = mock(InlineFileAttachmentResolver.class);
    service.setWorkContext(automation);
    var turns = dev.mikoto2000.rei.conversation.ConversationTurnStore.inMemory();
    var previous = new AgentRunContext("previous", "session", Path.of("."));
    turns.start(previous, "earlier question");
    turns.finish(
        previous,
        dev.mikoto2000.rei.conversation.ConversationTurnStore.Status.COMPLETED,
        "earlier answer");
    turns.start(new AgentRunContext("active", "session", Path.of(".")), "unfinished task prompt");
    service.setConversationTurnStore(turns);
    org.springframework.test.util.ReflectionTestUtils.setField(
        service, "inlineFileAttachmentResolver", attachments);
    var result =
        service.execute(
            new AgentRunContext(
                "consult", "session", Path.of("."), "A", AgentRunContext.RequestSource.WEB, mode),
            "@secret.txt question",
            new UserInterventionQueue());
    assertThat(result.success()).isTrue();
    assertThat(prompts.getFirst().getContents())
        .contains("earlier question", "earlier answer")
        .doesNotContain("unfinished task prompt");
    // 追加の処理を依頼していないことも確認し、想定外の副作用を防ぐ。
    verifyNoInteractions(automation, attachments);
    verify(clients, never()).chatClient(anyString());
  }

  /** 会話の実行の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void cancellationAfterCompletedEventDoesNotRewriteCompletedTurn() {
    ChatModel model =
        new ChatModel() {
          /** 検証用に、会話の実行で参照する選択可能な設定を返す。 */
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build();
          }

          /** 検証用に、会話の実行の要求を実行し、呼び出し元へ結果を返す。 */
          public ChatResponse call(Prompt p) {
            throw new UnsupportedOperationException();
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public Flux<ChatResponse> stream(Prompt p) {
            return Flux.just(
                new ChatResponse(List.of(new Generation(new AssistantMessage("done")))));
          }
        };
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    var cancellation = new CommandCancellationService();
    var turns = dev.mikoto2000.rei.conversation.ConversationTurnStore.inMemory();
    var service =
        new ChatExecutionService(
            ChatClient.builder(model).build(),
            holder,
            cancellation,
            Optional.empty(),
            new dev.mikoto2000.rei.event.AgentEventFactory(java.time.Clock.systemUTC()),
            event -> {
              if (event.type() == dev.mikoto2000.rei.event.AgentEventType.AGENT_RUN_COMPLETED)
                cancellation.cancel();
            });
    service.setConversationTurnStore(turns);
    try {
      assertThat(service.execute("work").success()).isTrue();
      assertThat(turns.read("chat:main").getLast().status().name()).isEqualTo("COMPLETED");
    } finally {
      Thread.interrupted();
    }
  }

  /** 会話の実行の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void unrelatedTurnsOmitCancelledTaskAndExplicitResumeCanRetrieveOriginalRequest(
      @org.junit.jupiter.api.io.TempDir Path temp) {
    var turns = dev.mikoto2000.rei.conversation.ConversationTurnStore.inMemory();
    var summaries = new dev.mikoto2000.rei.core.contextbudget.ConversationSummaryRepository(temp);
    var requests = new ArrayList<Prompt>();
    var workingSet = new dev.mikoto2000.rei.core.working.WorkingSet();
    workingSet.recordRead(Path.of("network.md"));
    var memory = dev.mikoto2000.rei.chatmemory.WindowedConversationMemory.builder().build();
    ChatModel model =
        new ChatModel() {
          /** 検証用に、会話の実行で参照する選択可能な設定を返す。 */
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build();
          }

          /** 検証用に、会話の実行の要求を実行し、呼び出し元へ結果を返す。 */
          public ChatResponse call(Prompt p) {
            throw new UnsupportedOperationException();
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public Flux<ChatResponse> stream(Prompt p) {
            requests.add(p);
            return requests.size() == 1
                ? Flux.error(new java.util.concurrent.CancellationException())
                : Flux.just(
                    new ChatResponse(List.of(new Generation(new AssistantMessage("response")))));
          }
        };
    var client =
        ChatClient.builder(model)
            .defaultAdvisors(
                RunScopedAdvisor.wrap(
                    List.of(
                        new dev.mikoto2000.rei.core.contextbudget.ContextHistoryAdvisor(
                            turns, memory, summaries),
                        new dev.mikoto2000.rei.core.working.WorkingSetAdvisor(workingSet))))
            .build();
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    var service =
        new ChatExecutionService(
            client, holder, new CommandCancellationService(), Optional.empty());
    service.setChatMemory(memory);
    service.setConversationTurnStore(turns);
    var queue = new UserInterventionQueue();
    queue.offer("discard this guidance");
    service.execute(new AgentRunContext("A", "chat:main", Path.of(".")), "write network.md", queue);
    for (String input : List.of("こんにちは", "今日もこんにちは", "さっきの作業を続けて")) {
      assertThat(service.execute(input).success()).isTrue();
      var prompt = requests.getLast();
      assertThat(prompt.getSystemMessage().getText())
          .contains("CANCELLED", "getConversationHistory", "explicitly requests resumption")
          .doesNotContain("write network.md");
      assertThat(prompt.getUserMessage().getText()).isEqualTo(input);
      assertThat(prompt.getContents()).contains("network.md");
      assertThat(prompt.getContents()).doesNotContain("discard this guidance");
    }
    assertThat(workingSet.getFiles()).hasSize(1);
    assertThat(turns.read("chat:main").getFirst().request()).isEqualTo("write network.md");
  }

  /** 会話の実行の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void cancelledRunDiscardsPendingGuidanceAndRecordsCancellation() {
    ChatModel model =
        new ChatModel() {
          /** 検証用に、会話の実行で参照する選択可能な設定を返す。 */
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build();
          }

          /** 検証用に、会話の実行の要求を実行し、呼び出し元へ結果を返す。 */
          public ChatResponse call(Prompt p) {
            throw new UnsupportedOperationException();
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public Flux<ChatResponse> stream(Prompt p) {
            return Flux.error(new java.util.concurrent.CancellationException());
          }
        };
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    var service =
        new ChatExecutionService(
            ChatClient.builder(model).build(),
            holder,
            new CommandCancellationService(),
            Optional.empty());
    var memory = mock(ConversationMemory.class);
    service.setChatMemory(memory);
    var queue = new UserInterventionQueue();
    queue.offer("secret pending guidance");
    var result =
        service.execute(
            new AgentRunContext("run", "chat:main", Path.of(".")), "write article", queue);
    assertThat(result.status().name()).isEqualTo("CANCELLED");
    verify(memory, never())
        .add(
            anyString(),
            argThat((List<Message> messages) ->
                messages.stream().anyMatch(m -> m.getText().contains("secret pending guidance"))));
    assertThat(queue.drain()).isEmpty();
    assertThat(queue.offer("late")).isFalse();
  }

  /** 会話の実行の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void cancellationStateIsClearedEvenWhenFinalHistoryWriteFails() {
    ChatModel model =
        new ChatModel() {
          /** 検証用に、会話の実行で参照する選択可能な設定を返す。 */
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build();
          }

          /** 検証用に、会話の実行の要求を実行し、呼び出し元へ結果を返す。 */
          public ChatResponse call(Prompt p) {
            throw new UnsupportedOperationException();
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public Flux<ChatResponse> stream(Prompt p) {
            return Flux.error(new IllegalStateException("request failed"));
          }
        };
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    var cancellation = spy(new CommandCancellationService());
    var service =
        new ChatExecutionService(
            ChatClient.builder(model).build(), holder, cancellation, Optional.empty());
    var memory = mock(ConversationMemory.class);
    doThrow(new IllegalStateException("memory unavailable"))
        .when(memory)
        .add(anyString(), anyList());
    service.setChatMemory(memory);
    var queue = new UserInterventionQueue();
    queue.offer("guidance");
    assertThatThrownBy(() ->
            service.execute(new AgentRunContext("run", "chat:main", Path.of(".")), "start", queue))
        .hasMessage("memory unavailable");
    verify(cancellation).clear();
  }

  /** 会話の実行で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void lateGuidanceContinuesSameRunAndIsSavedAsUserMessage() {
    var queue = new UserInterventionQueue();
    List<Prompt> requests = new ArrayList<>();
    ChatModel model =
        new ChatModel() {
          /** 検証用に、会話の実行で参照する選択可能な設定を返す。 */
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder().model("test").build();
          }

          /** 検証用に、会話の実行の要求を実行し、呼び出し元へ結果を返す。 */
          public ChatResponse call(Prompt p) {
            throw new UnsupportedOperationException();
          }

          /** {@code stream} の条件を再現するための補助情報を返す。 */
          public Flux<ChatResponse> stream(Prompt p) {
            requests.add(p);
            if (requests.size() == 1) queue.offer("keep README");
            return Flux.just(
                new ChatResponse(List.of(new Generation(new AssistantMessage("done")))));
          }
        };
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    var service =
        new ChatExecutionService(
            ChatClient.builder(model).build(),
            holder,
            new CommandCancellationService(),
            Optional.empty());
    var memory = mock(ConversationMemory.class);
    service.setChatMemory(memory);
    assertThat(
            service
                .execute(new AgentRunContext("run", "chat:main", Path.of(".")), "start", queue)
                .success())
        .isTrue();
    assertThat(requests).hasSize(2);
    verify(memory)
        .add(
            eq("chat:main"),
            argThat((List<Message> messages) ->
                messages.size() == 1
                    && messages.getFirst() instanceof UserMessage
                    && messages.getFirst().getText().equals("keep README")));
    assertThat(queue.offer("after completion")).isFalse();
  }

  @Test
  void acceptedModelRemainsStableAcrossInterventionsAndNextRunUsesNewSelection() {
    var selection = new java.util.concurrent.atomic.AtomicReference<>("accepted-model");
    var queue = new UserInterventionQueue();
    var sentModels = new ArrayList<String>();
    ChatModel model =
        new ChatModel() {
          public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
            return org.springframework.ai.openai.OpenAiChatOptions.builder()
                .model("default-model")
                .build();
          }

          public ChatResponse call(Prompt prompt) {
            throw new UnsupportedOperationException();
          }

          public Flux<ChatResponse> stream(Prompt prompt) {
            sentModels.add(prompt.getOptions().getModel());
            if (sentModels.size() == 1) {
              selection.set("next-model");
              queue.offer("continue the accepted task");
            }
            return Flux.just(
                new ChatResponse(List.of(new Generation(new AssistantMessage("done")))));
          }
        };
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenAnswer(ignored -> selection.get());
    var service =
        new ChatExecutionService(
            ChatClient.builder(model).build(),
            holder,
            new CommandCancellationService(),
            Optional.empty());
    assertThat(
            service
                .execute(
                    new AgentRunContext("first-run", "chat:main", Path.of(".")), "start", queue)
                .success())
        .isTrue();
    assertThat(
            service
                .execute(
                    new AgentRunContext("next-run", "chat:main", Path.of(".")),
                    "next",
                    new UserInterventionQueue())
                .success())
        .isTrue();
    assertThat(sentModels).containsExactly("accepted-model", "accepted-model", "next-model");
  }
}
