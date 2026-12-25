package dev.mikoto2000.rei.core.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointService;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.core.project.ProjectContext;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.service.ModelHolderService;
import dev.mikoto2000.rei.core.stagnation.StagnationChatModel;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.goal.FileGoalVerifier;
import dev.mikoto2000.rei.goal.GoalChatGateway;
import dev.mikoto2000.rei.goal.GoalEvents;
import dev.mikoto2000.rei.goal.GoalLoopService;
import dev.mikoto2000.rei.goal.GoalRepository;
import dev.mikoto2000.rei.goalstop.GoalStop;
import dev.mikoto2000.rei.llm.FixedLlmChatClientProvider;
import dev.mikoto2000.rei.llm.FixedLlmModelProvider;
import dev.mikoto2000.rei.llm.LlmProperties;
import dev.mikoto2000.rei.llm.RunAwareToolCallingAdvisor;
import dev.mikoto2000.rei.modelmessage.ModelMessagePayloadStore;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.subagent.SubAgentTools;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import reactor.core.publisher.Flux;

public final class GoalParentFixture {
  private GoalParentFixture() {}

  public static void dispatch(
      Path root, StorageDatabase db, SubAgentTools tools, AgentRunContext owner, String arguments)
      throws Exception {
    dispatch(
        root,
        db,
        tools,
        owner,
        arguments,
        "ok",
        new java.util.concurrent.atomic.AtomicReference<>(),
        () -> {});
  }

  public static void dispatch(
      Path root,
      StorageDatabase db,
      SubAgentTools tools,
      AgentRunContext owner,
      String arguments,
      String mode,
      java.util.concurrent.atomic.AtomicReference<Runnable> received,
      Runnable current)
      throws Exception {
    dispatch(root, db, tools, owner, arguments, mode, received, current, (data, boot) -> {});
  }

  public static void dispatch(
      Path root,
      StorageDatabase db,
      SubAgentTools tools,
      AgentRunContext owner,
      String arguments,
      String mode,
      java.util.concurrent.atomic.AtomicReference<Runnable> received,
      Runnable current,
      java.util.function.BiConsumer<DriverManagerDataSource, ParentBoot> prepare)
      throws Exception {
    var data = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("goal-memory.db"));
    dispatch(root, db, tools, owner, arguments, mode, received, current, prepare, data, null, null);
  }

  public record PerformanceStorage(
      PersistentCheckpointRepository checkpoints,
      ModelMessagePayloadStore payloads,
      GoalRepository goals) {}

  public static PerformanceStorage preparePerformance(DriverManagerDataSource data) {
    return new PerformanceStorage(
        new PersistentCheckpointRepository(data, new CheckpointProperties()),
        new ModelMessagePayloadStore(data),
        new GoalRepository(data, Clock.systemUTC()));
  }

  public static void performance(
      Path root,
      StorageDatabase db,
      SubAgentTools tools,
      AgentRunContext owner,
      String arguments,
      DriverManagerDataSource data,
      ParentBoot shared,
      PerformanceStorage storage)
      throws Exception {
    dispatch(
        root,
        db,
        tools,
        owner,
        arguments,
        "ok",
        new java.util.concurrent.atomic.AtomicReference<>(),
        () -> {},
        (source, boot) -> {},
        data,
        shared,
        storage);
  }

  private static void dispatch(
      Path root,
      StorageDatabase db,
      SubAgentTools tools,
      AgentRunContext owner,
      String arguments,
      String mode,
      java.util.concurrent.atomic.AtomicReference<Runnable> received,
      Runnable current,
      java.util.function.BiConsumer<DriverManagerDataSource, ParentBoot> prepare,
      DriverManagerDataSource data,
      ParentBoot shared,
      PerformanceStorage prepared)
      throws Exception {
    var settings = new CheckpointProperties();
    var checkpoints =
        prepared == null
            ? new PersistentCheckpointRepository(data, settings)
            : prepared.checkpoints();
    var store = prepared == null ? new ModelMessagePayloadStore(data) : prepared.payloads();
    var clock = Clock.systemUTC();
    var parents = new AtomicInteger();
    var model =
        new ChatModel() {
          public ToolCallingChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
          }

          public ChatResponse call(Prompt prompt) {
            throw new AssertionError();
          }

          public Flux<ChatResponse> stream(Prompt prompt) {
            var step = parents.incrementAndGet();
            var origin =
                (ModelMessagePayloadStore.Origin)
                    ((ToolCallingChatOptions) prompt.getOptions())
                        .getToolContext()
                        .get(ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY);
            var meta =
                Map.<String, Object>of(
                    "rei.llm.replay-origin-owner",
                    origin.owner(),
                    "rei.llm.replay-origin-endpoint",
                    origin.endpoint());
            if (step == 1 || mode.equals("last") && step == 3)
              return Flux.just(
                  new ChatResponse(
                      List.of(
                          new Generation(
                              AssistantMessage.builder()
                                  .properties(meta)
                                  .content("")
                                  .toolCalls(
                                      List.of(
                                          new AssistantMessage.ToolCall(
                                              "one", "function", "delegateTask", arguments)))
                                  .build()))));
            assertThat(step).isEqualTo(2);
            assertThat(prompt.getInstructions())
                .anyMatch(
                    org.springframework.ai.chat.messages.ToolResponseMessage.class::isInstance);
            assertThat(count(data, "goal_delegation_receipts")).isOne();
            try {
              if (!mode.equals("unmet"))
                Files.writeString(owner.projectRoot().resolve("achieved.txt"), "correct");
            } catch (java.io.IOException e) {
              throw new IllegalStateException(e);
            }
            return Flux.just(
                new ChatResponse(
                    List.of(
                        new Generation(
                            AssistantMessage.builder()
                                .content("checked")
                                .properties(meta)
                                .build()))));
          }
        };
    var holder = mock(ModelHolderService.class);
    when(holder.get()).thenReturn("test");
    var provider =
        new FixedLlmModelProvider() {
          @Override
          public ToolCallingChatOptions requestOptions(
              String feature,
              String selected,
              boolean stream,
              dev.mikoto2000.rei.tooldelivery.ReadingRun run) {
            var boundary = store.newExchange(run);
            return org.springframework.ai.openai.OpenAiChatOptions.builder()
                .model("test")
                .toolContext(
                    Map.of(
                        ModelMessagePayloadStore.EXCHANGE_CONTEXT_KEY,
                        boundary,
                        ModelMessagePayloadStore.ORIGIN_CONTEXT_KEY,
                        new ModelMessagePayloadStore.Origin(boundary.ownerKey(), "fixture")))
                .build();
          }
        };
    var callback =
        java.util.Arrays.stream(
                dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration.provider(tools)
                    .getToolCallbacks())
            .filter(c -> "delegateTask".equals(c.getToolDefinition().name()))
            .findFirst()
            .orElseThrow();
    var cancellation = new CommandCancellationService();
    var chat =
        new ChatExecutionService(
            new FixedLlmChatClientProvider(
                ChatClient.builder(new StagnationChatModel(model))
                    .defaultAdvisors(new RunAwareToolCallingAdvisor())
                    .defaultTools(callback)
                    .build()),
            holder,
            provider,
            new LlmProperties(),
            cancellation,
            Optional.empty(),
            Optional.empty());
    var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
    factory.registerSingleton("payloadStore", store);
    org.springframework.test.util.ReflectionTestUtils.invokeMethod(
        checkpoints,
        "configureModelMessagePayloads",
        factory.getBeanProvider(ModelMessagePayloadStore.class));
    chat.setConversationLogStore(
        new dev.mikoto2000.rei.conversation.ConversationLogStore(
            root.resolve("goal-history"),
            clock,
            new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules()));
    chat.setCheckpoints(
        new PersistentCheckpointService(
            checkpoints,
            null,
            settings,
            mock(dev.mikoto2000.rei.event.AgentEventBus.class),
            factory.getBeanProvider(ConversationInputRouter.class),
            factory.getBeanProvider(dev.mikoto2000.rei.application.run.RunRegistry.class),
            factory.getBeanProvider(dev.mikoto2000.rei.application.run.RunService.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.actionplan.ActionPlan.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.working.WorkingSet.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.taskstate.TaskState.class),
            factory.getBeanProvider(dev.mikoto2000.rei.core.checkpoint.CheckpointStore.class)));
    var goals = prepared == null ? new GoalRepository(data, clock) : prepared.goals();
    var projects = mock(ProjectService.class);
    var project = new ProjectContext(owner.projectId(), "test", owner.projectRoot());
    when(projects.registeredProjects()).thenReturn(List.of(project));
    when(projects.currentContext()).thenReturn(project);
    when(projects.currentSessionId()).thenReturn(owner.conversationId());
    var sessions = mock(dev.mikoto2000.rei.application.session.SessionRepository.class);
    when(sessions.findById(owner.conversationId()))
        .thenReturn(
            Optional.of(
                new dev.mikoto2000.rei.application.session.SessionMetadata(
                    owner.conversationId(),
                    owner.projectId(),
                    "test",
                    Instant.EPOCH,
                    Instant.EPOCH)));
    var jobs = new ArrayDeque<Runnable>();
    var router = new ConversationInputRouter(jobs::add, (run, prompt, queue) -> {});
    var verifier = new FileGoalVerifier();
    var gateway =
        new GoalChatGateway(
            goals,
            verifier,
            projects,
            sessions,
            router,
            chat,
            cancellation,
            new AgentEventFactory(clock),
            event -> {});
    var loop =
        new GoalLoopService(
            goals,
            verifier,
            gateway,
            new ToolPermissionProperties(true, null, null, null),
            new GoalEvents(event -> {}, clock));
    String digest =
        java.util.HexFormat.of()
            .formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                    .digest("correct".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    int slots = mode.equals("groups") ? 3 : 1;
    var goal =
        loop.create(
            owner,
            "Review and verify",
            "achieved.txt",
            digest,
            3,
            slots + (mode.equals("unmet") ? 3 : 2));
    try (var owned =
            shared == null
                ? new ParentBoot(
                    db,
                    checkpoints.parentOrigin(),
                    Files.createDirectory(root.resolve("goal-proof")))
                : null;
        AutoCloseable closeLoop =
            () ->
                org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    loop, "closeStopConfirmations")) {
      var boot = shared == null ? owned : shared;
      goals
          .delegations()
          .select(
              goal,
              "local-shell",
              "policy-v1",
              clock.instant().plusSeconds(120),
              List.of(arguments),
              boot,
              current);
      prepare.accept(data, boot);
      boolean completed =
          (mode.equals("timer") || mode.equals("dot"))
              || mode.equals("unmet")
              || mode.equals("ok")
              || mode.equals("last")
              || mode.equals("groups");
      UUID stopRequest = mode.equals("stop") ? UUID.randomUUID() : null;
      loop.run(owner.projectId(), goal.id());
      if (stopRequest != null) {
        var target = goals.stopTarget(owner.projectId(), goal.id());
        received.set(() -> requestStopOnReceipt(loop, goal, stopRequest, target));
      }
      jobs.remove().run();
      // The new inspection is a separate CLI request, outside the cancelled worker.
      if (stopRequest != null) {
        Thread.interrupted();
        awaitStopConfirmation(loop, goal, stopRequest);
      }
      var finalGoal = goals.get(owner.projectId(), goal.id());
      var output = new java.io.StringWriter();
      var cli =
          new picocli.CommandLine(new dev.mikoto2000.rei.goal.GoalCommand(goals, loop, projects))
              .setOut(new java.io.PrintWriter(output, true));
      assertThat(cli.execute("progress", goal.id())).as(output.toString()).isZero();
      assertThat(output.toString())
          .contains("root=", "generation=", "remainingCalls=", "received=" + (completed ? 1 : 0))
          .doesNotContain(arguments);
      output.getBuffer().setLength(0);
      assertThat(cli.execute("list")).isZero();
      assertThat(output.toString()).contains(goal.id());
      assertThat(cli.execute("run", goal.id())).isEqualTo(6);
      assertThat(cli.execute("wait-resume", goal.id())).isEqualTo(6);
      assertThat(output.toString()).contains("RECONCILE_ONLY");
      assertThat(jobs).isEmpty();
      when(projects.currentSessionId()).thenReturn("other");
      output.getBuffer().setLength(0);
      assertThat(cli.execute("list")).isZero();
      assertThat(output.toString()).doesNotContain(goal.id());
      output.getBuffer().setLength(0);
      assertThat(cli.execute("progress", goal.id())).isEqualTo(3);
      assertThat(output.toString()).doesNotContain("root=", "generation=");
      when(projects.currentSessionId()).thenReturn(owner.conversationId());
      if (!completed) {
        assertThat(finalGoal.status()).isEqualTo(mode.equals("stop") ? "CANCELLED" : "BLOCKED");
        assertThat(count(data, "goal_delegation_receipts")).isZero();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> loop.run(owner.projectId(), goal.id()))
            .isInstanceOf(RuntimeException.class);
        if (java.util.Set.of("disconnect", "POSSIBLE", "stop").contains(mode)) {
          Files.writeString(owner.projectRoot().resolve("achieved.txt"), "correct");
          var verified = loop.verify(owner.projectId(), goal.id());
          assertThat(verified.verification().reason())
              .isEqualTo("delegation_reconciliation_required");
          assertThat(verified.goal().status()).isEqualTo(finalGoal.status());
        }
        assertThat(parents).hasValue(1);
        assertThat(count(data, "checkpoint_parent_origins WHERE confirmed=intent")).isOne();
      } else {
        if (mode.equals("unmet")) {
          assertThat(finalGoal.status()).isEqualTo("BLOCKED");
          assertThat(finalGoal.attempts()).isOne();
          assertThat(finalGoal.reason()).isEqualTo("delegation_reevaluation_required");
          assertThat(loop.verify(owner.projectId(), goal.id()).verification().satisfied())
              .isFalse();
          Files.writeString(owner.projectRoot().resolve("achieved.txt"), "correct");
          assertThat(loop.verify(owner.projectId(), goal.id()).goal().status())
              .isEqualTo("COMPLETED");
          assertThat(jobs).isEmpty();
        } else assertThat(finalGoal.status()).as(finalGoal.reason()).isEqualTo("COMPLETED");
        assertThat(finalGoal.llmCallsUsed()).isEqualTo(slots + 2);
        assertThat(parents).hasValue(2);
        assertThat(count(data, "goal_delegation_reservations WHERE state='COMMITTED'"))
            .isEqualTo(slots);
        if (mode.equals("groups")) {
          assertThat(
                  count(
                      data,
                      "goal_delegation_reservations b JOIN checkpoint_parent_commands c ON b.id=c.receipt||'.'||b.ordinal WHERE b.ordinal BETWEEN 1 AND 3 AND b.observed_tokens=34"))
              .isEqualTo(3);
        }
        assertThat(count(data, "goal_delegation_receipts")).isOne();
        if (shared == null) {
          assertThat(count(data, "checkpoint_parent_origins WHERE confirmed=intent"))
              .isEqualTo((mode.equals("timer") || mode.equals("dot")) ? 2 : 1);
        } else {
          assertThat(
                  org.springframework.jdbc.core.simple.JdbcClient.create(data)
                      .sql(
                          "SELECT count(*) FROM checkpoint_parent_origins WHERE confirmed=intent"
                              + " AND project=?")
                      .param(owner.projectId())
                      .query(Integer.class)
                      .single())
              .isOne();
        }
        if (mode.equals("last")) {
          var another = loop.create(owner, "Another review", "unmet.txt", digest, 3, 3);
          goals
              .delegations()
              .select(
                  another,
                  "local-shell",
                  "policy-v1",
                  clock.instant().plusSeconds(120),
                  List.of(arguments),
                  boot,
                  current);
          loop.run(owner.projectId(), another.id());
          jobs.remove().run();
          assertThat(goals.get(owner.projectId(), another.id()).status()).isEqualTo("BLOCKED");
          assertThat(parents).hasValue(3);
          assertThat(count(data, "goal_delegation_receipts")).isOne();
          assertThat(count(data, "checkpoint_parent_origins WHERE confirmed=intent")).isEqualTo(2);
        }
      }
    }
    if (shared != null) return;
    // The synchronous test worker cancelled itself. A new boot has no inherited interrupt.
    var reopenedGoals = new GoalRepository(data, clock);
    var reopenedGoal = reopenedGoals.get(owner.projectId(), goal.id());
    try (var reopened =
        new ParentBoot(db, checkpoints.parentOrigin(), root.resolve("goal-proof"))) {
      assertThat(
              reopened.inspectGoal(
                  owner.projectId(), owner.conversationId(), reopenedGoal.currentRunId()))
          .containsEntry("stopFence", "COMMITTED");
      assertThat(count(data, "goal_delegation_receipts"))
          .isEqualTo(reopenedGoal.status().equals("COMPLETED") ? 1 : 0);
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> reopenedGoals.claim(owner.projectId(), goal.id()))
          .isInstanceOf(RuntimeException.class);
    }
  }

  static void requestStopOnReceipt(
      GoalLoopService loop, GoalRepository.Goal goal, UUID request, GoalStop.Target target) {
    // This callback must return before the Run can finish.
    var result = loop.requestStop(goal.projectId(), goal.id(), request, target);
    assertThat(result.acceptance()).isEqualTo("ACCEPTED");
    assertThat(result.requestId()).isEqualTo(request.toString());
    assertThat(result.target()).isEqualTo(target);
  }

  static void awaitStopConfirmation(GoalLoopService loop, GoalRepository.Goal goal, UUID request) {
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() ->
            assertThat(loop.stopStatus(goal.projectId(), goal.id(), request).requestResult())
                .isEqualTo("CANCELLED"));
  }

  private static int count(javax.sql.DataSource data, String table) {
    return org.springframework.jdbc.core.simple.JdbcClient.create(data)
        .sql("SELECT count(*) FROM " + table)
        .query(Integer.class)
        .single();
  }
}
