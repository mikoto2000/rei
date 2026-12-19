package dev.mikoto2000.rei.core.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.bootstrap.AgentRunConfiguration;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.ui.shell.sound.ChatResponseNarrator;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.Test;

/** 活動中実行Narrationの結果と状態の契約を検証するテスト。 */
class ActiveRunNarrationTest {
  /** 会話の実行で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void optedInVoiceCannotFallBackToUnscopedNarrationWhenSelectionChanged() {
    var tasks = new ArrayList<Runnable>();
    var executor = mock(ExecutorService.class);
    doAnswer(
            call -> {
              tasks.add(call.getArgument(0));
              return null;
            })
        .when(executor)
        .execute(any());
    var execution = mock(ChatExecutionService.class);
    when(execution.execute(any(), anyString(), any()))
        .thenReturn(ChatExecutionResult.success("answer", false));
    var narrator = mock(ChatResponseNarrator.class);
    var playback = mock(dev.mikoto2000.rei.voice.VoicePlaybackService.class);
    when(playback.enabledFor(any())).thenReturn(true);
    when(playback.offer(any(), anyString())).thenReturn(false);
    org.springframework.beans.factory.ObjectProvider<dev.mikoto2000.rei.voice.VoicePlaybackService>
        provider = mock();
    when(provider.getIfAvailable()).thenReturn(playback);
    var config = new AgentRunConfiguration();
    config.setVoicePlayback(provider);
    var router =
        config.conversationInputRouter(
            executor, execution, narrator, new AgentEventFactory(Clock.systemUTC()), event -> {});
    var context = new AgentRunContext("voice", "session", Path.of("."), "project").asVoiceInput();
    router.submit(context, "hello");
    tasks.removeFirst().run();
    assertThat(tasks).isEmpty();
    // 追加の処理を依頼していないことも確認し、想定外の副作用を防ぐ。
    verifyNoInteractions(narrator);
    verify(playback).offer(context, "answer");
  }

  /** 会話の実行で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void webChatDoesNotScheduleNarration(@org.junit.jupiter.api.io.TempDir Path directory) {
    var tasks = new ArrayList<Runnable>();
    var executor = mock(ExecutorService.class);
    doAnswer(
            call -> {
              tasks.add(call.getArgument(0));
              return null;
            })
        .when(executor)
        .execute(any());
    var execution = mock(ChatExecutionService.class);
    when(execution.execute(any(), anyString(), any()))
        .thenReturn(ChatExecutionResult.success("web answer", false));
    var narrator = mock(ChatResponseNarrator.class);
    var clock = Clock.systemUTC();
    var router =
        new AgentRunConfiguration()
            .conversationInputRouter(
                executor, execution, narrator, new AgentEventFactory(clock), event -> {});
    var projects =
        new dev.mikoto2000.rei.core.project.ProjectRegistry(directory.resolve("projects.json"));
    var project = projects.resolve(directory);
    var submit =
        new dev.mikoto2000.rei.application.run.ChatSubmitService(
            projects,
            new dev.mikoto2000.rei.application.run.SessionRegistry(clock),
            new dev.mikoto2000.rei.application.run.RunRegistry(clock),
            new dev.mikoto2000.rei.conversation.FileSessionRepository(
                directory.resolve("sessions.json")),
            clock,
            router::submit);

    submit.submit("work", project.id(), null);
    tasks.removeFirst().run();

    assertThat(router.activeRuns()).isEmpty();
    assertThat(tasks).isEmpty();
    // 追加の処理を依頼していないことも確認し、想定外の副作用を防ぐ。
    verifyNoInteractions(narrator);
  }

  @Test
  void configuredRouterConsultsTheRegistryAndThePromptBeforeAcceptingGuidance() {
    var executor = mock(ExecutorService.class);
    doAnswer(
            invocation -> {
              invocation.<Runnable>getArgument(0).run();
              return null;
            })
        .when(executor)
        .execute(any());
    var registry = new dev.mikoto2000.rei.application.run.RunRegistry(Clock.systemUTC());
    var registries =
        new org.springframework.beans.factory.support.StaticListableBeanFactory(
            java.util.Map.of("runRegistry", registry));
    var config = new AgentRunConfiguration();
    config.setRunRegistry(
        registries.getBeanProvider(dev.mikoto2000.rei.application.run.RunRegistry.class));
    var execution = mock(ChatExecutionService.class);
    when(execution.acceptsGuidance("ordinary")).thenReturn(true);
    var router =
        config.conversationInputRouter(
            executor,
            execution,
            mock(ChatResponseNarrator.class),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    when(execution.execute(any(), anyString(), any()))
        .thenAnswer(invocation -> {
          var context = invocation.<AgentRunContext>getArgument(0);
          if (invocation.getArgument(1).equals("ordinary")) {
            assertThat(router.interventionTargets("project", "session"))
                .containsExactly(context.runId());
            registry.transition(
                context.runId(),
                dev.mikoto2000.rei.application.run.RunStatus.WAITING_APPROVAL,
                null);
          }
          assertThat(router.interventionTargets("project", "session")).isEmpty();
          assertThat(
                  router.offerRunningIntervention(
                      "project", "session", context.runId(), "guidance"))
              .isEqualTo(dev.mikoto2000.rei.runadmission.GuidanceResult.UNAVAILABLE);
          return ChatExecutionResult.waiting();
        });
    for (var prompt : java.util.List.of("ordinary", "structured")) {
      var context = new AgentRunContext(prompt, "session", Path.of("."), "project");
      registry.register(context);
      registry.transition(prompt, dev.mikoto2000.rei.application.run.RunStatus.RUNNING, null);
      router.submit(context, prompt);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(AgentRunContext.RequestSource.class)
  void failingChatBehindAnotherEntryPointDoesNotScheduleShellNarration(
      AgentRunContext.RequestSource source) {
    var jobs = new ArrayList<Runnable>();
    var executor = mock(ExecutorService.class);
    doAnswer(
            call -> {
              jobs.add(call.getArgument(0));
              return null;
            })
        .when(executor)
        .execute(any());
    var execution = mock(ChatExecutionService.class);
    when(execution.execute(any(), anyString(), any()))
        .thenReturn(ChatExecutionResult.failed("fixture failure"));
    var narrator = mock(ChatResponseNarrator.class);
    var router =
        new AgentRunConfiguration()
            .conversationInputRouter(
                executor,
                execution,
                narrator,
                new AgentEventFactory(Clock.systemUTC()),
                event -> {});
    // A child of a Shell Run can inherit SHELL without being submitted from the Shell entry point.
    var context = new AgentRunContext("other-run", "session", Path.of("."), "project", source);
    router.submit(context, "fixture");

    jobs.removeFirst().run();

    verify(execution).execute(org.mockito.ArgumentMatchers.eq(context), anyString(), any());
    assertThat(jobs).isEmpty();
    verifyNoInteractions(narrator);
  }

  /** 会話の実行で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void completedRunIsRemovedBeforeQueuedNarration() {
    var tasks = new ArrayList<Runnable>();
    var executor = mock(ExecutorService.class);
    doAnswer(
            call -> {
              tasks.add(call.getArgument(0));
              return null;
            })
        .when(executor)
        .execute(any());
    var execution = mock(ChatExecutionService.class);
    when(execution.execute(any(), anyString(), any()))
        .thenReturn(ChatExecutionResult.success("answer", false));
    var narrator = mock(ChatResponseNarrator.class);
    var router =
        new AgentRunConfiguration()
            .conversationInputRouter(
                executor,
                execution,
                narrator,
                new AgentEventFactory(Clock.systemUTC()),
                event -> {});
    router.submit(Path.of("a"), "chat:main", "work");
    var context = router.activeRuns().getFirst();
    doAnswer(
            call -> {
              assertThat(AgentRunScope.current()).isNotNull();
              assertThat(AgentRunScope.current().runId()).isEqualTo(context.runId());
              return null;
            })
        .when(narrator)
        .narrateCompletedRun("answer");
    tasks.getFirst().run();
    assertThat(router.activeRuns()).isEmpty();
    verify(narrator, never()).narrateCompletedRun(anyString());
    assertThat(tasks).hasSize(2);
    tasks.get(1).run();
    verify(narrator).narrateCompletedRun("answer");
  }
}
