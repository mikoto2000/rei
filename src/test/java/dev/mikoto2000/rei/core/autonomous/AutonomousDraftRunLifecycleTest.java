package dev.mikoto2000.rei.core.autonomous;

import dev.mikoto2000.rei.context.ToolScope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunService;
import dev.mikoto2000.rei.application.run.RunStatus;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.ChatExecutionResult;
import dev.mikoto2000.rei.core.chat.ChatExecutionService;
import dev.mikoto2000.rei.core.chat.RunContinuation;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class AutonomousDraftRunLifecycleTest {
  @Test
  void anEngineExceptionFailsTheRunAndDetachesTheSharedBudget() {
    var clock = Clock.systemUTC();
    var registry = new RunRegistry(clock);
    var bus = new dev.mikoto2000.rei.event.InMemoryAgentEventBus();
    var continuation = mock(RunContinuation.class);
    var owner =
        new AgentRunContext("failed-draft", "session", java.nio.file.Path.of("."), "project")
            .asReadOnly();
    try (var runs =
        new RunService(
            registry,
            bus,
            new dev.mikoto2000.rei.event.AgentEventFactory(clock),
            new dev.mikoto2000.rei.core.service.CommandCancellationService(),
            id -> true)) {
      var execution =
          ContextualAutonomousPostGenerator.managedExecution(
              (context, prompt, budget) -> {
                throw new IllegalStateException("PRIVATE_PROVIDER_FRAGMENT");
              },
              registry,
              runs,
              () -> continuation);
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> execution.call(owner, "draft", null))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageNotContaining("PRIVATE_PROVIDER_FRAGMENT");
      assertThat(registry.get(owner.runId()).status()).isEqualTo(RunStatus.FAILED);
      verify(continuation).detachParent(owner);
    }
  }

  @Test
  void aWaitingApprovalIsCancelledAndDetachedWhenTheGenerationDeadlineExpires() throws Exception {
    var clock = Clock.systemUTC();
    var registry = new RunRegistry(clock);
    var bus = new dev.mikoto2000.rei.event.InMemoryAgentEventBus();
    var continuation = mock(RunContinuation.class);
    var detached = new java.util.concurrent.CountDownLatch(1);
    var waiting = new java.util.concurrent.CountDownLatch(1);
    var owner =
        new AgentRunContext("waiting-draft", "session", java.nio.file.Path.of("."), "project")
            .asReadOnly()
            .withToolScope(ToolScope.DRAFT_CONTEXT_ONLY);
    doAnswer(
            call -> {
              detached.countDown();
              return null;
            })
        .when(continuation)
        .detachParent(owner);
    try (var runs =
        new RunService(
            registry,
            bus,
            new dev.mikoto2000.rei.event.AgentEventFactory(clock),
            new dev.mikoto2000.rei.core.service.CommandCancellationService(),
            id -> true)) {
      var generator =
          new ContextualAutonomousPostGenerator(
              () -> owner,
              () -> "れい",
              ContextualAutonomousPostGenerator.managedExecution(
                  (context, prompt, budget) -> {
                    assertThat(
                            registry.transition(context.runId(), RunStatus.WAITING_APPROVAL, null))
                        .isTrue();
                    waiting.countDown();
                    return ChatExecutionResult.waiting();
                  },
                  registry,
                  runs,
                  () -> continuation),
              java.time.Duration.ofMillis(500));
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> generator.generate(List.of()))
          .isInstanceOf(IllegalStateException.class);
      assertThat(waiting.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      assertThat(detached.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      assertThat(registry.get(owner.runId()).status()).isEqualTo(RunStatus.CANCELLED);
    }
  }

  @Test
  void productionWiringRegistersAndOwnsTheReadOnlyRunAndAttachesItsSharedBudget() {
    var clock = Clock.systemUTC();
    var registry = new RunRegistry(clock);
    var bus = new dev.mikoto2000.rei.event.InMemoryAgentEventBus();
    var continuations = mock(RunContinuation.class);
    var engine = mock(ChatExecutionService.class);
    var owner = new AtomicReference<AgentRunContext>();
    String answer = "{\"decision\":\"SKIP\",\"reason\":\"今は話題なし\"}";
    when(engine.execute(any(), any(), any(), any()))
        .thenAnswer(call -> {
          AgentRunContext context = call.getArgument(0);
          owner.set(context);
          assertThat(registry.get(context.runId()).context()).isEqualTo(context);
          assertThat(registry.get(context.runId()).status()).isEqualTo(RunStatus.RUNNING);
          assertThat(registry.ownsExecution(context.runId())).isTrue();
          assertThat(context.mode()).isEqualTo(AgentRunContext.Mode.READ_ONLY);
          verify(continuations).attachParent(eq(context), same(call.getArgument(3)), any());
          return ChatExecutionResult.success(answer, false);
        });
    try (var runs =
            new RunService(
                registry,
                bus,
                new dev.mikoto2000.rei.event.AgentEventFactory(clock),
                new dev.mikoto2000.rei.core.service.CommandCancellationService(),
                id -> true);
        var context = new AnnotationConfigApplicationContext()) {
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(
              new org.springframework.core.env.MapPropertySource(
                  "autonomous",
                  java.util.Map.of(
                      "rei.autonomous-action.enabled",
                      "true",
                      "rei.autonomous-action.bluesky.enabled",
                      "true")));
      context.registerBean(RunRegistry.class, () -> registry);
      context.registerBean(RunService.class, () -> runs);
      context.registerBean(RunContinuation.class, () -> continuations);
      context.getBeanFactory().registerSingleton("engine", engine);
      var projects = mock(dev.mikoto2000.rei.core.project.ProjectService.class);
      var project =
          new dev.mikoto2000.rei.core.project.ProjectContext(
              "c6200bc1-ea96-4981-a54a-80d128865187", "rei", java.nio.file.Path.of("."));
      when(projects.notificationSelection())
          .thenReturn(
              new dev.mikoto2000.rei.core.project.ProjectService.NotificationSelection(
                  project, "session"));
      context.getBeanFactory().registerSingleton("projects", projects);
      context.registerBean(
          dev.mikoto2000.rei.application.session.SessionRepository.class,
          () -> mock(dev.mikoto2000.rei.application.session.SessionRepository.class));
      var system = mock(dev.mikoto2000.rei.core.configuration.SystemPromptService.class);
      when(system.systemPrompt()).thenReturn("れい");
      context.getBeanFactory().registerSingleton("system", system);
      context.registerBean(
          dev.mikoto2000.rei.autonomous.AutonomousActionProperties.class,
          () -> new dev.mikoto2000.rei.autonomous.AutonomousActionProperties(true, null));
      context.register(ContextualAutonomousPostGenerator.class);
      context.refresh();
      assertThat(context.getBean(ContextualAutonomousPostGenerator.class).generate(List.of()))
          .isEqualTo(answer);
      assertThat(registry.get(owner.get().runId()).status()).isEqualTo(RunStatus.COMPLETED);
      verify(continuations).detachParent(owner.get());
    }
  }
}
