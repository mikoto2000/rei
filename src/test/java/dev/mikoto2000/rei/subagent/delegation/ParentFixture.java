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

  static void copilot(
      Path root,
      StorageDatabase db,
      dev.mikoto2000.rei.delegationplan.PlanShellExecution plans,
      RunExecutionContext run,
      String mode)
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
      var args = new java.util.TreeMap<String, Object>();
      args.put("agent", "inspect");
      args.put("task", mode.endsWith("mismatch") ? "different" : "review");
      args.put("sourceRefs", List.of("docs/a.md"));
      args.put("accountRef", "default");
      args.put("modelId", "fixture-model");
      args.put("backendId", "copilot");
      args.put("expectedOutput", "{\"checked\":true}");
      var input =
          new dev.mikoto2000.rei.toolcontract.StandingPlanDispatch.Input(
              "inspect",
              "review",
              "default",
              "fixture-model",
              List.of("docs/a.md"),
              (String) args.get("expectedOutput"));
      var quota = run.sharedLlmReservation();
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> plans.dispatch(owner, quota, run::checkActive, input))
          .isInstanceOf(RuntimeException.class);
      activation.beforeModel();
      activation.accept(
          "protected",
          List.of(
              new dev.mikoto2000.rei.toolcontract.ParentCommands.Call(
                  "one", "delegateTask", StorageDatabase.JSON.writeValueAsString(args))),
          List.of());
      java.util.function.Supplier<String> send =
          () -> plans.dispatch(owner, quota, run::checkActive, input).toString();
      int before = quota.remaining();
      var cancelled = new java.util.concurrent.CompletableFuture<Void>();
      if (mode.endsWith("stop"))
        Thread.ofVirtual()
            .start(() -> {
              try {
                org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(15))
                    .until(() ->
                        count(
                                db,
                                "SELECT count(*) FROM delegation_copilot_sessions WHERE stage='RECEIVED'")
                            == 1);
                activation.stop();
                cancelled.complete(null);
              } catch (Throwable failure) {
                cancelled.completeExceptionally(failure);
              }
            });
      else cancelled.complete(null);
      if (mode.endsWith("ok")) {
        var answer = activation.invoke(0, send);
        assertThat(answer).contains("checked");
        assertThat(
                activation.invoke(
                    0,
                    () -> {
                      throw new AssertionError("duplicate");
                    }))
            .isEqualTo(answer);
        db.transaction(c -> {
          try (var st = c.createStatement()) {
            st.executeUpdate("UPDATE delegation_copilot_sessions SET observed_tokens=1");
            return null;
          }
        });
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> activation.invoke(0, send))
            .isInstanceOf(RuntimeException.class);
        db.transaction(c -> {
          try (var st = c.createStatement()) {
            st.executeUpdate("UPDATE delegation_copilot_sessions SET observed_tokens=14");
            return null;
          }
        });
        activation.checkpoint(List.of(answer), () -> repo.save(state, state.revision(), "results"));
        assertThat(
                count(
                    db,
                    "SELECT count(*) FROM delegation_parent_admissions a JOIN delegation_attempts t ON t.id=a.attempt JOIN delegation_shell_activations s ON s.attempt=t.id JOIN delegation_operations o ON o.attempt_id=t.id JOIN delegation_copilot_sessions c ON c.operation=o.id WHERE a.adopted=1 AND s.reserved=1 AND s.call_slots=1 AND o.validated_ref IS NOT NULL AND c.observed_tokens=14 AND c.idle_event IS NOT NULL AND o.observed_tokens IS NULL AND t.grant_lineage=a.lineage AND t.activation=a.root"))
            .isOne();
      } else {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> activation.invoke(0, send))
            .isInstanceOf(RuntimeException.class);
        cancelled.get(18, java.util.concurrent.TimeUnit.SECONDS);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> activation.invoke(0, send))
            .isInstanceOf(RuntimeException.class);
        assertThat(count(db, "SELECT count(*) FROM delegation_parent_admissions WHERE adopted=1"))
            .isZero();
        if (mode.endsWith("disconnect"))
          assertThat(count(db, "SELECT count(*) FROM delegation_attempts WHERE state='UNKNOWN'"))
              .isOne();
      }
      int expected = mode.endsWith("mismatch") ? 0 : 1;
      assertThat(quota.remaining()).isEqualTo(before - expected);
      assertThat(count(db, "SELECT count(*) FROM delegation_grant_debits")).isEqualTo(expected);
      assertThat(count(db, "SELECT count(*) FROM delegation_operations")).isEqualTo(expected);
    }
  }

  private static int count(StorageDatabase db, String sql) {
    return db.read(c -> {
      try (var st = c.createStatement();
          var row = st.executeQuery(sql)) {
        row.next();
        return row.getInt(1);
      }
    });
  }

  static String dispatch(
      Path root, StorageDatabase db, SubAgentTools tools, RunExecutionContext run, String arguments)
      throws Exception {
    return dispatch(root, db, tools, run, arguments, false);
  }

  static String dispatch(
      Path root,
      StorageDatabase db,
      SubAgentTools tools,
      RunExecutionContext run,
      String arguments,
      boolean modelLoop)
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
      var head = new java.util.concurrent.atomic.AtomicReference<>(state);
      run.setToolResultsCheckpoint(messages -> {
        var previous = head.get();
        head.set(repo.save(previous, previous.revision(), "raw-results:" + previous.revision()));
      });
      var callback =
          java.util.Arrays.stream(
                  dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration.provider(tools)
                      .getToolCallbacks())
              .filter(c -> "delegateTask".equals(c.getToolDefinition().name()))
              .findFirst()
              .orElseThrow();
      var store = new ModelMessagePayloadStore(data);
      var boundary = store.newExchange(owner);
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
                          boundary,
                          ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY,
                          new ModelMessagePayloadStore.Origin(boundary.ownerKey(), "fixture")))
                  .build());

      var calls =
          List.of(
              new AssistantMessage.ToolCall("one", "function", "delegateTask", arguments),
              new AssistantMessage.ToolCall("two", "function", "delegateTask", arguments));
      var assistant = AssistantMessage.builder().content("").toolCalls(calls).build();
      var response = new ChatResponse(List.of(new Generation(assistant)));
      if (modelLoop) {
        // ChatExecutionService reserves the first prompt. StagnationChatModel owns subsequent
        // turns.
        assertThat(run.sharedLlmReservation().tryReserve()).isTrue();
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        var parent =
            new org.springframework.ai.chat.model.ChatModel() {
              public ChatResponse call(Prompt ignored) {
                throw new AssertionError("Unexpected synchronous call");
              }

              public reactor.core.publisher.Flux<ChatResponse> stream(Prompt actual) {
                int step = requests.incrementAndGet();
                assertThat(
                        org.springframework.jdbc.core.simple.JdbcClient.create(data)
                            .sql("SELECT count(*) FROM checkpoint_parent_steps")
                            .query(Integer.class)
                            .single())
                    .isEqualTo(step);
                return reactor.core.publisher.Flux.just(
                    step == 1
                        ? response
                        : new ChatResponse(
                            List.of(new Generation(new AssistantMessage("reviewed")))));
              }
            };
        new dev.mikoto2000.rei.core.stagnation.StagnationChatModel(parent)
            .stream(prompt).blockLast(java.time.Duration.ofSeconds(30));
        assertThat(requests).hasValue(2);
      } else {
        run.beforeParentModel();
        run.planTools(calls);
        var loop = new ToolLoopSupport();
        var first = loop.executeResumable(prompt, response, run);
        var results = (ToolResponseMessage) first.conversationHistory().getLast();
        assertThat(results.getResponses()).hasSize(2);
        assertThat(loop.executeResumable(prompt, response, run).conversationHistory().getLast())
            .isEqualTo(results);
        var prefix = List.of(results.getResponses().getFirst());
        var prefixRef =
            boundary
                .withKey("fixture-prefix")
                .reference(
                    ToolResponseMessage.builder()
                        .responses(prefix)
                        .metadata(
                            Map.of(
                                "rei.deliveryPolicies",
                                Map.of(
                                    "one",
                                    ((Map<?, ?>) results.getMetadata().get("rei.deliveryPolicies"))
                                        .get("one"))))
                        .build());
        var pending =
            new dev.mikoto2000.rei.core.chat.RunContinuation.PendingTools(
                "",
                calls,
                prefix,
                java.util.Set.of(),
                2,
                boundary.reference(assistant),
                prefix.size(),
                prefixRef);
        var resumed = loop.executePending(prompt, pending, run);
        assertThat(((ToolResponseMessage) resumed.conversationHistory().getLast()).getResponses())
            .isEqualTo(results.getResponses());
        run.preserveToolResults(first.conversationHistory());
      }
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
