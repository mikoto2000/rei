package dev.mikoto2000.rei.skills;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.chat.model.ChatModel;

/** エージェントスキル暗黙の対象の選択条件の結果と状態の契約を検証するテスト。 */
class AgentSkillImplicitSelectorTest {

  @Test
  void omittedSelectorSettingsUseTheSelectedChatRequest() {
    var provider = Mockito.mock(dev.mikoto2000.rei.llm.LlmModelProvider.class);
    var model = Mockito.mock(ChatModel.class);
    var options =
        org.springframework.ai.openai.OpenAiChatOptions.builder()
            .model("selected-chat")
            .toolContext(
                java.util.Map.of(
                    dev.mikoto2000.rei.modeloptions.ModelOptions.RUN_CONNECTION_CONTEXT_KEY,
                    "fixture-binding"))
            .build();
    when(provider.inheritedChatRequest("agent-skills", null))
        .thenReturn(new dev.mikoto2000.rei.modeloptions.AuxiliaryChatRequest(model, options));
    when(model.stream(Mockito.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenAnswer(invocation -> {
          var prompt = (org.springframework.ai.chat.prompt.Prompt) invocation.getArgument(0);
          assertThat(prompt.getOptions().getModel()).isEqualTo("selected-chat");
          var sent = (org.springframework.ai.model.tool.ToolCallingChatOptions) prompt.getOptions();
          assertThat(sent.getToolCallbacks()).isEmpty();
          assertThat(sent.getToolContext()).containsEntry("rei.modelCallPurpose", "agent-skills");
          return reactor.core.publisher.Flux.just(response("[\"skill-a\"]"));
        });
    var candidate = skill("skill-a");
    var selector =
        new AgentSkillImplicitSelector(
            provider, new InMemoryAgentSkillRepository(List.of(candidate)));
    assertThat(selector.select("request", Set.of(), List.of(candidate))).containsExactly(candidate);
    Mockito.verify(provider, Mockito.never()).chatModel(Mockito.anyString());
  }

  @Test
  void nativeSelectionPreservesTheFeatureLimitAndUsesAnIndependentRequestOwner() {
    var provider = Mockito.mock(dev.mikoto2000.rei.llm.LlmModelProvider.class);
    var model = Mockito.mock(ChatModel.class);
    var nativeOptions =
        org.springframework.ai.openai.responses.OpenAiResponsesChatOptions.builder()
            .model("native-selector")
            .maxOutputTokens(73)
            .build();
    when(provider.requestOptions("agent-skills", null, true)).thenReturn(nativeOptions);
    when(provider.chatModel("agent-skills")).thenReturn(model);
    var candidate = skill("skill-a");
    var owners = new java.util.ArrayList<Object>();
    when(model.stream(Mockito.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenAnswer(invocation -> {
          org.springframework.ai.chat.prompt.Prompt prompt = invocation.getArgument(0);
          assertThat(prompt.getOptions())
              .isInstanceOf(
                  org.springframework.ai.openai.responses.OpenAiResponsesChatOptions.class);
          var sent =
              (org.springframework.ai.openai.responses.OpenAiResponsesChatOptions)
                  prompt.getOptions();
          assertThat(sent.getMaxOutputTokens()).isEqualTo(73);
          assertThat(sent.getToolCallbacks()).isEmpty();
          owners.add(sent.getToolContext().get("rei.llm.replay-owner"));
          assertThat(owners.getLast()).asString().startsWith("feature:");
          assertThat(prompt.getContents()).doesNotContain(candidate.instructions());
          return reactor.core.publisher.Flux.just(response("[\"skill-a\"]"));
        });
    var selector =
        new AgentSkillImplicitSelector(
            provider, new InMemoryAgentSkillRepository(List.of(candidate)));
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    for (int request = 0; request < 2; request++)
      assertThat(selector.select("request", Set.of(), List.of(candidate), calls::incrementAndGet))
          .containsExactly(candidate);
    assertThat(calls).hasValue(2);
    assertThat(owners).hasSize(2).doesNotHaveDuplicates();
    assertThat(nativeOptions.getToolContext()).isNull();
  }

  @Test
  void aggregatesSplitSelectionBeforeParsing() {
    var skill = skill("skill-a");
    var model = Mockito.mock(ChatModel.class);
    when(model.stream(Mockito.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenReturn(reactor.core.publisher.Flux.just(response("[\"skill-"), response("a\"]")));

    var selector =
        new AgentSkillImplicitSelector(model, new InMemoryAgentSkillRepository(List.of(skill)));

    assertThat(selector.select("request", Set.of(), List.of(skill))).containsExactly(skill);
  }

  @Test
  void totalDeadlineCancelsEvenWhenChunksKeepArriving() {
    var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
    var model = Mockito.mock(ChatModel.class);
    when(model.stream(Mockito.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenReturn(
            reactor.core.publisher.Flux.interval(java.time.Duration.ofMillis(10))
                .map(index -> response(" "))
                .doOnCancel(() -> cancelled.set(true)));
    var properties = new AgentSkillsProperties();
    properties.setSelectorTimeout(java.time.Duration.ofMillis(100));
    var selector =
        new AgentSkillImplicitSelector(
            new dev.mikoto2000.rei.llm.LlmModelProvider(
                model, new dev.mikoto2000.rei.llm.LlmProperties()),
            new InMemoryAgentSkillRepository(List.of(skill("a"))),
            properties);

    org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
        java.time.Duration.ofSeconds(3),
        () -> assertThat(selector.select("request", Set.of(), List.of(skill("a")))).isEmpty());
    assertThat(cancelled).isTrue();
  }

  @Test
  void timeoutCannotBypassUnknownUsagePolicy() {
    var model = Mockito.mock(ChatModel.class);
    when(model.stream(Mockito.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenReturn(reactor.core.publisher.Flux.never());
    var properties = new AgentSkillsProperties();
    properties.setSelectorTimeout(java.time.Duration.ofMillis(30));
    var selector =
        new AgentSkillImplicitSelector(
            new dev.mikoto2000.rei.llm.LlmModelProvider(
                model, new dev.mikoto2000.rei.llm.LlmProperties()),
            new InMemoryAgentSkillRepository(List.of(skill("a"))),
            properties);
    var budget = Mockito.mock(dev.mikoto2000.rei.llm.ModelCallBudget.class);
    when(budget.tokenLimitEnabled()).thenReturn(true);
    Mockito.doThrow(
            new dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException(
                dev.mikoto2000.rei.core.stagnation.ExecutionStoppedException.Reason
                    .TOKEN_USAGE_UNKNOWN))
        .when(budget)
        .recordTotalTokens(null);

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> selector.select("request", Set.of(), List.of(skill("a")), budget))
        .hasMessage("TOKEN_USAGE_UNKNOWN");
    Mockito.verify(budget).run();
    Mockito.verify(budget).recordTotalTokens(null);
  }

  @Test
  void cancellationIsNotAnEmptySelectionFallback() {
    var model = Mockito.mock(ChatModel.class);
    when(model.stream(Mockito.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenReturn(
            reactor.core.publisher.Flux.error(new java.util.concurrent.CancellationException()));
    var selector =
        new AgentSkillImplicitSelector(
            model, new InMemoryAgentSkillRepository(List.of(skill("a"))));

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> selector.select("request", Set.of(), List.of(skill("a"))))
        .isInstanceOf(java.util.concurrent.CancellationException.class);
  }

  /** スキルの利用で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void sendsOnlySkillMetadataAndUserRequestOnNormalPath() {
    AgentSkill skill = skill("skill-a");
    ChatModel model = Mockito.mock(ChatModel.class);
    when(model.stream(Mockito.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenReturn(reactor.core.publisher.Flux.just(response("[\"skill-a\"]")));
    var selector =
        new AgentSkillImplicitSelector(model, new InMemoryAgentSkillRepository(List.of(skill)));

    assertThat(selector.select("please use it", Set.of(), null)).containsExactly(skill);

    var prompt =
        org.mockito.ArgumentCaptor.forClass(org.springframework.ai.chat.prompt.Prompt.class);
    Mockito.verify(model).stream(prompt.capture());
    assertSelectionPrompt(prompt.getValue().getContents(), skill);
    assertThat(prompt.getValue().getContents().indexOf("Skills:"))
        .isLessThan(prompt.getValue().getContents().indexOf("User request:"));
    assertThat(new AgentSkillPromptRenderer().render("please use it", List.of(skill)))
        .contains(skill.instructions());
  }

  /** スキルの利用で、使用量と受付量が、設定された予算・上限に従うことを確認する。 */
  @Test
  void sendsOnlySkillMetadataAndUserRequestWithTokenBudget() {
    AgentSkill skill = skill("skill-a");
    ChatModel model = Mockito.mock(ChatModel.class);
    var response =
        new org.springframework.ai.chat.model.ChatResponse(
            List.of(
                new org.springframework.ai.chat.model.Generation(
                    new org.springframework.ai.chat.messages.AssistantMessage("[\"skill-a\"]"))));
    when(model.stream(Mockito.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenReturn(reactor.core.publisher.Flux.just(response));
    var budget = Mockito.mock(dev.mikoto2000.rei.llm.ModelCallBudget.class);
    when(budget.tokenLimitEnabled()).thenReturn(true);
    var selector =
        new AgentSkillImplicitSelector(model, new InMemoryAgentSkillRepository(List.of(skill)));

    assertThat(selector.select("please use it", Set.of(), List.of(skill), budget))
        .containsExactly(skill);

    var prompt =
        org.mockito.ArgumentCaptor.forClass(org.springframework.ai.chat.prompt.Prompt.class);
    Mockito.verify(model).stream(prompt.capture());
    assertSelectionPrompt(prompt.getValue().getContents(), skill);
    Mockito.verify(budget).run();
    Mockito.verify(budget).recordTotalTokens(response.getMetadata().getUsage().getTotalTokens());
    assertThat(prompt.getValue().getContents().indexOf("Skills:"))
        .isLessThan(prompt.getValue().getContents().indexOf("User request:"));
    assertThat(new AgentSkillPromptRenderer().render("please use it", List.of(skill)))
        .contains(skill.instructions());
  }

  /** 複数の検証で共通する期待結果を確認し、要件に合わない状態を検出する。 */
  private void assertSelectionPrompt(String prompt, AgentSkill skill) {
    assertThat(prompt)
        .endsWith("User request:\nplease use it\n")
        .contains(
            "Skills:\n- name: "
                + skill.name()
                + "\n  description: "
                + skill.description()
                + "\n\nReturn format:\n")
        .doesNotContain("excerpt:", skill.instructions());
  }

  /** スキルの利用の中断時に、実行状態と後続の処理が中断の契約に従うことを確認する。 */
  @Test
  void wrappedInterruptionTerminatesSelectionAndRestoresInterrupt() {
    var model = Mockito.mock(ChatModel.class);
    when(model.stream(Mockito.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenThrow(new RuntimeException(new InterruptedException("cancelled")));
    var selector =
        new AgentSkillImplicitSelector(
            model, new InMemoryAgentSkillRepository(List.of(skill("a"))));
    try {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> selector.select("request", Set.of(), List.of(skill("a"))))
          .isInstanceOf(java.util.concurrent.CancellationException.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  /** スキルの利用で、入力や保存形式を契約に従って解釈し、情報を受け渡すことを確認する。 */
  @Test
  void selectsSkillsFromLlmJsonArray() {
    AgentSkill skill = skill("skill-a");
    AgentSkillImplicitSelector selector = selector("[\"skill-a\"]", skill);

    List<AgentSkill> selected = selector.select("please use it", Set.of(), List.of(skill));

    assertThat(selected).containsExactly(skill);
  }

  /** 空のを返すことを確認する。 */
  @Test
  void returnsEmptyWhenLlmReturnsEmptyArray() {
    AgentSkill skill = skill("skill-a");
    AgentSkillImplicitSelector selector = selector("[]", skill);

    assertThat(selector.select("general chat", Set.of(), List.of(skill))).isEmpty();
  }

  /** スキルの利用で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void ignoresUnknownSkillNames() {
    AgentSkill skill = skill("skill-a");
    AgentSkillImplicitSelector selector = selector("[\"missing\"]", skill);

    assertThat(selector.select("please use it", Set.of(), List.of(skill))).isEmpty();
  }

  /** 空のを返すことを確認する。 */
  @Test
  void returnsEmptyWhenJsonParsingFails() {
    AgentSkill skill = skill("skill-a");
    AgentSkillImplicitSelector selector = selector("not json", skill);

    assertThat(selector.select("please use it", Set.of(), List.of(skill))).isEmpty();
  }

  /** スキルの利用で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void cannotSelectSkillOutsideProvidedCandidates() {
    AgentSkill included = skill("included");
    AgentSkill excluded = skill("excluded");
    AgentSkillImplicitSelector selector = selector("[\"excluded\"]", included, excluded);

    assertThat(selector.select("request", Set.of(), List.of(included))).isEmpty();
  }

  /** 選択用の実際の応答形式を返す。 */
  private org.springframework.ai.chat.model.ChatResponse response(String content) {
    return new org.springframework.ai.chat.model.ChatResponse(
        List.of(
            new org.springframework.ai.chat.model.Generation(
                new org.springframework.ai.chat.messages.AssistantMessage(content))));
  }

  /** {@code selector} の条件を再現するための補助情報を返す。 */
  private AgentSkillImplicitSelector selector(String llmResponse, AgentSkill... skills) {
    ChatModel chatModel = Mockito.mock(ChatModel.class);
    when(chatModel.stream(Mockito.any(org.springframework.ai.chat.prompt.Prompt.class)))
        .thenReturn(reactor.core.publisher.Flux.just(response(llmResponse)));
    return new AgentSkillImplicitSelector(
        chatModel, new InMemoryAgentSkillRepository(List.of(skills)));
  }

  /** {@code skill} の条件を再現するための補助情報を返す。 */
  private AgentSkill skill(String name) {
    return new AgentSkill(
        name,
        name + " description",
        true,
        Path.of(name),
        Path.of(name).resolve("SKILL.md"),
        name + " instructions");
  }
}
