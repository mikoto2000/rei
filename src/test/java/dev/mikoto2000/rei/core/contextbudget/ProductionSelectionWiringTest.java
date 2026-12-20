package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.llm.LlmModelProvider;
import dev.mikoto2000.rei.modeloptions.AuxiliaryChatRequest;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

@Tag("integration")
class ProductionSelectionWiringTest {
  @TempDir Path root;

  @Test
  void productionFactoryMakesNoStartupModelCallAndWiresStrictScoring() throws Exception {
    var provider = mock(LlmModelProvider.class);
    var model = mock(ChatModel.class);
    when(provider.scoringRequest(eq("chat"), isNull()))
        .thenReturn(
            new AuxiliaryChatRequest(
                model, OpenAiChatOptions.builder().model("fixture").maxTokens(2048).build()));
    when(model.stream(org.mockito.ArgumentMatchers.any(Prompt.class)))
        .thenAnswer(invocation -> {
          Prompt prompt = invocation.getArgument(0);
          assertThat(prompt.getContents())
              .contains("integer 0 through 100")
              .doesNotContain("Previous summary");
          var matcher =
              java.util.regex.Pattern.compile("candidate id=([0-9a-f]{64})")
                  .matcher(prompt.getContents());
          var ids = new java.util.TreeSet<String>();
          while (matcher.find()) ids.add(matcher.group(1));
          String response =
              ContextBlock.encode(ids.stream().map(id -> Map.of("id", id, "score", 100)).toList());
          return reactor.core.publisher.Flux.just(
              new ChatResponse(
                  List.of(new Generation(new AssistantMessage(response))),
                  ChatResponseMetadata.builder().usage(new DefaultUsage(10, 5)).build()));
        });
    var working = mock(dev.mikoto2000.rei.core.working.WorkingSet.class);
    when(working.renderForPrompt()).thenReturn("");
    var beans =
        new org.springframework.beans.factory.support.StaticListableBeanFactory(
            Map.of("models", provider, "working", working));
    try (var gate = new StorageMigrationCoordinator(root)) {
      gate.prepare();
      var p = new ContextCompressionProperties();
      p.setThreshold(256);
      p.setHardLimit(20000);
      p.setRecentTokens(128);
      p.setSummaryTokens(600);
      p.setSummaryInputTokens(2048);
      p.setSummaryGenerationReserve(0);
      var config = new ContextCompressionConfiguration();
      var repo = config.conversationSummaryRepository(root.toString());
      assertThat(repo).isInstanceOf(SelectionHistoryRepository.class);
      var assembler =
          config.contextAssembler(
              p,
              TokenEstimator.conservative(),
              repo,
              new RawToolResultStore(root),
              beans.getBeanProvider(LlmModelProvider.class),
              null,
              null,
              beans.getBeanProvider(dev.mikoto2000.rei.core.working.WorkingSet.class),
              beans.getBeanProvider(dev.mikoto2000.rei.review.ReviewTools.class),
              new ToolResultDeliveryProperties(),
              null);
      verifyNoInteractions(provider, model);
      var prompt =
          new Prompt(
              List.of(
                  new SystemMessage("policy"),
                  ContextHistoryAdvisor.historical(new UserMessage("hold deployment"), 1),
                  ContextHistoryAdvisor.historical(new AssistantMessage("ack"), 2),
                  ContextHistoryAdvisor.historical(
                      new UserMessage("obsolete log ".repeat(1000)), 3),
                  ContextHistoryAdvisor.historical(new AssistantMessage("resolved"), 4),
                  ContextHistoryAdvisor.historical(new UserMessage("recent ".repeat(100)), 5),
                  ContextHistoryAdvisor.historical(
                      new AssistantMessage("recent answer ".repeat(60)), 6),
                  new UserMessage("current")));
      assertThat(assembler.assemble(prompt, "conversation", "run", () -> {}).getContents())
          .contains("hold deployment", "source");
      assertThat(((SelectionHistoryRepository) repo).snapshot("conversation").throughSequence())
          .isPositive();
    }
  }
}
