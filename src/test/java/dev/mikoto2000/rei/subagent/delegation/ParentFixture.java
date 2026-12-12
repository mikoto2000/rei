package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.core.chat.ToolLoopSupport;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.subagent.SubAgentTools;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

final class ParentFixture {
  private ParentFixture() {}

  static String dispatch(
      Path root, StorageDatabase db, SubAgentTools tools, RunExecutionContext run, String arguments)
      throws Exception {
    var owner = run.runContext();
    var data = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("parent.db"));
    var repo = new PersistentCheckpointRepository(data, new CheckpointProperties());
    var state =
        repo.save(
            PersistentCheckpoint.initial(
                "task",
                owner.projectId(),
                owner.conversationId(),
                owner.runId(),
                owner.projectRoot(),
                "review"),
            0,
            "start");
    assertThat(repo.acquire(owner.projectId(), "task", owner.runId())).isTrue();
    try (var boot =
        new ParentBoot(
            db, repo.parentOrigin(), Files.createDirectory(root.resolve("independent")))) {
      var activation =
          boot.open(
              owner.projectId(),
              owner.conversationId(),
              owner.runId(),
              "task",
              "fixture",
              run::checkActive);
      run.bindParent(activation);
      run.setToolResultsCheckpoint(messages -> repo.save(state, state.revision(), "raw-results:1"));
      var callback =
          java.util.Arrays.stream(
                  dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration.provider(tools)
                      .getToolCallbacks())
              .filter(c -> "delegateTask".equals(c.getToolDefinition().name()))
              .findFirst()
              .orElseThrow();
      var store = new ModelMessagePayloadStore(data);
      var prompt =
          new Prompt(
              "review",
              OpenAiChatOptions.builder()
                  .toolCallbacks(callback)
                  .toolContext(
                      Map.of(
                          RunExecutionContext.KEY,
                          run,
                          ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY,
                          store.newExchange(owner)))
                  .build());
      run.beforeParentModel();
      var calls =
          List.of(
              new AssistantMessage.ToolCall("one", "function", "delegateTask", arguments),
              new AssistantMessage.ToolCall("two", "function", "delegateTask", arguments));
      var assistant = AssistantMessage.builder().content("").toolCalls(calls).build();
      var response = new ChatResponse(List.of(new Generation(assistant)));
      run.planTools(calls);
      var loop = new ToolLoopSupport();
      var first = loop.executeResumable(prompt, response, run);
      var results = (ToolResponseMessage) first.conversationHistory().getLast();
      assertThat(results.getResponses()).hasSize(2);
      assertThat(loop.executeResumable(prompt, response, run).conversationHistory().getLast())
          .isEqualTo(results);
      run.preserveToolResults(first.conversationHistory());
      assertThat(
              org.springframework.jdbc.core.simple.JdbcClient.create(data)
                  .sql("SELECT count(*) FROM checkpoint_parent_commands WHERE state='ACK'")
                  .query(Integer.class)
                  .single())
          .isEqualTo(2);
      run.completeRun();
      return activation.root();
    }
  }
}
