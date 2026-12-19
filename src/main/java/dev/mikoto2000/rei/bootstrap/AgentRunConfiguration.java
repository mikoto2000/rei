package dev.mikoto2000.rei.bootstrap;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.chat.ChatExecutionResult;
import dev.mikoto2000.rei.core.chat.ChatExecutionService;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.ui.shell.sound.ChatResponseNarrator;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** エージェント実行の構成要素を接続し、設定に従って利用できるようにする。 */
@Configuration
public class AgentRunConfiguration {
  /** 音声再生。 */
  private org.springframework.beans.factory.ObjectProvider<
          dev.mikoto2000.rei.voice.VoicePlaybackService>
      voicePlayback;

  private java.util.function.Supplier<dev.mikoto2000.rei.application.run.RunRegistry> runRegistry =
      () -> null;

  /** Supply the registry when a Run lifecycle is configured. */
  @org.springframework.beans.factory.annotation.Autowired
  public void setRunRegistry(
      org.springframework.beans.factory.ObjectProvider<
              dev.mikoto2000.rei.application.run.RunRegistry>
          registry) {
    this.runRegistry = registry::getIfAvailable;
  }

  /** 会話の実行で使用する音声再生を設定する。 */
  @org.springframework.beans.factory.annotation.Autowired
  public void setVoicePlayback(
      org.springframework.beans.factory.ObjectProvider<
              dev.mikoto2000.rei.voice.VoicePlaybackService>
          playback) {
    voicePlayback = playback;
  }

  /** 会話の実行で用いるシェル会話一覧を返す。 */
  @Bean
  public dev.mikoto2000.rei.application.session.ShellConversationService shellConversations(
      dev.mikoto2000.rei.core.project.ProjectService projects,
      dev.mikoto2000.rei.application.session.SessionLifecycle lifecycle,
      ConversationInputRouter router,
      @org.springframework.beans.factory.annotation.Value(
              "${rei.conversation.concurrent-enabled:false}")
          boolean enabled,
      @org.springframework.beans.factory.annotation.Value("${rei.task-manager.enabled:false}")
          boolean tasksEnabled,
      @org.springframework.beans.factory.annotation.Value("${rei.today.enabled:false}")
          boolean todayEnabled,
      org.springframework.beans.factory.ObjectProvider<
              dev.mikoto2000.rei.application.run.RunRegistry>
          registry,
      org.springframework.beans.factory.ObjectProvider<
              dev.mikoto2000.rei.application.run.RunService>
          service,
      ExecutorService agentRunExecutor,
      ChatResponseNarrator narrator) {
    router.setShellFailureAnnouncement(context -> {
      var playback =
          voicePlayback == null || !context.voiceInput() ? null : voicePlayback.getIfAvailable();
      return playback == null || !playback.enabledFor(context);
    });
    var shell =
        new dev.mikoto2000.rei.application.session.ShellConversationService(
            projects,
            lifecycle,
            (context, prompt) -> {
              var runs = registry.getIfAvailable();
              var runner = service.getIfAvailable();
              var command = ChatResponseNarrator.currentCommandOutcome();
              boolean announceFailure = router.allowsShellFailureAnnouncement(context);
              boolean observeFailure = command != null || announceFailure;
              CompletionStage<Optional<Boolean>> failure;
              if (!(enabled || tasksEnabled || todayEnabled) || runs == null || runner == null) {
                if (!observeFailure) {
                  router.submit(context, prompt);
                  return;
                }
                var untracked = new CompletableFuture<Boolean>();
                router.submitWithFailureOutcome(
                    context, prompt, Runnable::run, untracked::complete);
                failure = untracked.thenApply(Optional::of);
              } else {
                runs.register(context);
                try {
                  announceFailure =
                      announceFailure && runner.claimShellFailureAnnouncement(context.runId());
                  failure =
                      observeFailure ? runner.shellCommandFailureOutcome(context.runId()) : null;
                  router.submit(context, prompt, work -> runner.execute(context, work));
                } catch (RuntimeException | Error error) {
                  runner.forgetTerminalOutcome(context.runId());
                  runs.forget(context.runId());
                  throw error;
                }
              }
              if (command != null) command.accept(failure, announceFailure);
              else if (announceFailure)
                failure.thenAccept(failed -> {
                  if (failed.orElse(false)) enqueueFailureNotification(agentRunExecutor, narrator);
                });
            },
            enabled,
            router);
    shell.onPendingCancellation(context -> {
      var runner = service.getIfAvailable();
      var runs = registry.getIfAvailable();
      if ((enabled || tasksEnabled || todayEnabled) && runner != null && runs != null)
        return runner.cancelQueuedOnly(context.runId()).accepted();
      return router.cancelQueued(context.runId());
    });
    return shell;
  }

  private void enqueueFailureNotification(ExecutorService executor, ChatResponseNarrator narrator) {
    try {
      executor.execute(narrator::narrateFailedRun);
    } catch (RejectedExecutionException closing) {
      org.slf4j.LoggerFactory.getLogger(AgentRunConfiguration.class)
          .debug("Failure announcement skipped during shutdown");
    }
  }

  /** 会話の実行で用いるエージェント実行実行先を返す。 */
  @Bean(destroyMethod = "shutdownNow")
  public ExecutorService agentRunExecutor() {
    return Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("rei-agent-", 0).factory());
  }

  /** 会話の実行で用いる会話入力入力の振り分けを返す。 */
  @Bean
  public ConversationInputRouter conversationInputRouter(
      ExecutorService agentRunExecutor,
      ChatExecutionService execution,
      ChatResponseNarrator narrator,
      dev.mikoto2000.rei.event.AgentEventFactory events,
      dev.mikoto2000.rei.event.AgentEventPublisher publisher) {
    var router =
        new ConversationInputRouter(
            agentRunExecutor,
            (context, entry) ->
                publisher.publish(
                    events
                        .intervention(context.runId(), entry.id(), entry.text(), false)
                        .withOwnership(context)),
            (context, prompt, queue) -> {
              ChatExecutionResult result;
              try {
                result = execution.execute(context, prompt, queue);
              } catch (RuntimeException error) {
                org.slf4j.LoggerFactory.getLogger(AgentRunConfiguration.class)
                    .error("Agent run failed: {}", context.runId(), error);
                publisher.publish(
                    events
                        .runFailed(
                            context.runId(), dev.mikoto2000.rei.event.ErrorInformation.from(error))
                        .withOwnership(context));
                return ChatExecutionResult.failed("Agent run failed");
              }
              if (result.success()
                  && context.requestSource() == AgentRunContext.RequestSource.SHELL) {
                try {
                  var playback = voicePlayback == null ? null : voicePlayback.getIfAvailable();
                  if (playback != null && playback.enabledFor(context)) {
                    playback.offer(context, result.text());
                    return result;
                  }
                  // Audio can block for minutes; it is not an active AgentRun and must not hold its
                  // mailbox open.
                  agentRunExecutor.execute(() -> {
                    var scope = AgentRunScope.open(context);
                    try (scope) {
                      narrator.narrateCompletedRun(result.text());
                    }
                  });
                } catch (RuntimeException unavailable) {
                  org.slf4j.LoggerFactory.getLogger(AgentRunConfiguration.class)
                      .debug("Completed Run narration unavailable", unavailable);
                }
              }
              return result;
            });
    router.setRunningGuidanceCheck(runId -> {
      var registry = runRegistry.get();
      return registry == null || registry.isRunning(runId);
    });
    router.setGuidancePromptCheck(execution::acceptsGuidance);
    return router;
  }
}
