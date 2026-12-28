package dev.mikoto2000.rei;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.bootstrap.AgentRunConfiguration;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.ChatExecutionResult;
import dev.mikoto2000.rei.core.chat.ChatExecutionService;
import dev.mikoto2000.rei.core.chat.UserInterventionQueue;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.service.CommandCompletionNotificationPolicy;
import dev.mikoto2000.rei.core.service.CommandUserInputDisplayPolicy;
import dev.mikoto2000.rei.core.service.ModelHolderService;
import dev.mikoto2000.rei.ui.shell.RootCommand;
import dev.mikoto2000.rei.ui.shell.sound.ChatResponseNarrator;
import dev.mikoto2000.rei.ui.shell.sound.SoundNotificationService;
import dev.mikoto2000.rei.vectordocument.AsyncVectorDocumentService;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.DumbTerminal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import picocli.CommandLine;

/**
 * れいアプリケーションコマンド通知の結果と状態の契約を検証するテスト。
 *
 * <p>Tests that executeInterruptibly() calls soundNotificationService.notify() in its finally block
 * after command execution.
 */
class ReiApplicationCommandNotificationTest {

  /** 検証に使う音通知通知サービス。 */
  private SoundNotificationService soundNotificationService;

  /** 検証に使うescキャンセル排他制御。 */
  private EscCancellationMonitor escCancellationMonitor;

  /** 検証に使うチャット応答読み上げの案内。 */
  private ChatResponseNarrator chatResponseNarrator;

  /** 検証に使う終端。 */
  private Terminal terminal;

  /** 検証に使うコマンド実行先。 */
  private ExecutorService commandExecutor;

  /** 各検証を独立した状態で始められるよう、依存先と検証データを準備する。 */
  @BeforeEach
  void setUp() throws IOException {
    soundNotificationService = mock(SoundNotificationService.class);
    // EscCancellationMonitor: immediately return the future result without blocking
    escCancellationMonitor = mock(EscCancellationMonitor.class);
    chatResponseNarrator = mock(ChatResponseNarrator.class);
    terminal =
        new DumbTerminal(
            java.io.InputStream.nullInputStream(), java.io.OutputStream.nullOutputStream());
    commandExecutor = Executors.newSingleThreadExecutor();
  }

  /** 次の検証へ状態を持ち越さないよう、利用した資源と保存先を片付ける。 */
  @AfterEach
  void tearDown() throws IOException {
    commandExecutor.shutdownNow();
    terminal.close();
  }

  /** 指定された条件を再現するための検証対象や入力情報を作成する。 */
  private ReiApplication newApp() {
    AsyncVectorDocumentService asyncVectorDocumentService =
        Mockito.mock(AsyncVectorDocumentService.class);
    when(asyncVectorDocumentService.hasActiveEmbeddings()).thenReturn(false);
    return new ReiApplication(
        Mockito.mock(RootCommand.class),
        CommandLine.defaultFactory(),
        Mockito.mock(ModelHolderService.class),
        escCancellationMonitor,
        Mockito.mock(CommandCancellationService.class),
        new CommandCompletionNotificationPolicy(),
        new CommandUserInputDisplayPolicy(),
        asyncVectorDocumentService,
        soundNotificationService,
        chatResponseNarrator,
        Mockito.mock(dev.mikoto2000.rei.event.AgentEventBus.class));
  }

  @Test
  void escapeStopsATeamQueuedBeforeTheShellWorkerStarts() throws IOException {
    var start = new CountDownLatch(1);
    commandExecutor.submit(() -> start.await(5, TimeUnit.SECONDS));
    var output = new java.io.StringWriter();
    var command =
        new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"))
            .addSubcommand("team", new dev.mikoto2000.rei.subagent.TeamCommand())
            .setOut(new java.io.PrintWriter(output));
    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(invocation -> {
          invocation.<Runnable>getArgument(2).run();
          start.countDown();
          int status =
              invocation
                  .<java.util.concurrent.Future<Integer>>getArgument(0)
                  .get(5, TimeUnit.SECONDS);
          org.junit.jupiter.api.Assertions.assertEquals(
              dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CANCEL_REQUESTED.exitCode(),
              status);
          return status;
        });

    try {
      newApp()
          .executeInterruptibly(
              command,
              terminal,
              commandExecutor,
              "team",
              "run",
              "fixture",
              "--task",
              "Review Fixture.java");
    } finally {
      start.countDown();
    }
    org.junit.jupiter.api.Assertions.assertTrue(output.toString().contains("CANCEL_REQUESTED"));
  }

  @Test
  void failedChatSelectsOnlyTheFailureNotificationForItsCommand() throws IOException {
    var execution = mock(dev.mikoto2000.rei.core.chat.ChatExecutionService.class);
    when(execution.execute("fixture"))
        .thenReturn(dev.mikoto2000.rei.core.chat.ChatExecutionResult.failed("private detail"));
    enableSilentNotifications();
    var cmd =
        new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"))
            .addSubcommand(
                new dev.mikoto2000.rei.ui.shell.ChatCommand(execution, chatResponseNarrator));
    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(invocation -> {
          var future = invocation.<java.util.concurrent.Future<Integer>>getArgument(0);
          return future.get();
        });
    var app = newApp();
    app.executeInterruptibly(cmd, terminal, commandExecutor, "chat", "fixture");

    verify(soundNotificationService).notify("タスクが失敗しました。詳細を確認してください");
    verify(soundNotificationService, never()).notify("コマンド実行が完了しました");
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(
      value = ChatExecutionResult.Status.class,
      names = {"FAILED", "CANCELLED", "WAITING"})
  void guidancePreservesTheOriginalShellRunOutcome(
      ChatExecutionResult.Status status, @org.junit.jupiter.api.io.TempDir Path directory)
      throws Exception {
    enableSilentNotifications();
    var execution = mock(ChatExecutionService.class);
    var started = new CompletableFuture<AgentRunContext>();
    var guidance = new CompletableFuture<List<String>>();
    var release = new CountDownLatch(1);
    when(execution.acceptsGuidance(Mockito.anyString())).thenReturn(true);
    when(execution.execute(Mockito.any(), Mockito.anyString(), Mockito.any()))
        .thenAnswer(invocation -> {
          started.complete(invocation.getArgument(0));
          org.junit.jupiter.api.Assertions.assertTrue(release.await(5, TimeUnit.SECONDS));
          var mailbox = invocation.<UserInterventionQueue>getArgument(2);
          guidance.complete(mailbox.drain());
          return new ChatExecutionResult(status, "", false, null);
        });

    var projects =
        new dev.mikoto2000.rei.core.project.ProjectService(
            directory,
            new dev.mikoto2000.rei.core.project.ProjectRegistry(
                directory.resolve("projects.json")));
    var lifecycle =
        new dev.mikoto2000.rei.application.session.SessionLifecycle(
            new dev.mikoto2000.rei.conversation.FileSessionRepository(
                directory.resolve("sessions.json")),
            Clock.systemUTC());
    var empty = new org.springframework.beans.factory.support.StaticListableBeanFactory();
    try (var workers = Executors.newSingleThreadExecutor();
        var scope = projects.newClient().open()) {
      var config = new AgentRunConfiguration();
      var router =
          config.conversationInputRouter(
              workers,
              execution,
              chatResponseNarrator,
              new dev.mikoto2000.rei.event.AgentEventFactory(Clock.systemUTC()),
              event -> {});
      var shell =
          config.shellConversations(
              projects,
              lifecycle,
              router,
              true,
              false,
              false,
              empty.getBeanProvider(dev.mikoto2000.rei.application.run.RunRegistry.class),
              empty.getBeanProvider(dev.mikoto2000.rei.application.run.RunService.class),
              workers,
              chatResponseNarrator);
      var chat = new dev.mikoto2000.rei.ui.shell.ChatCommand(execution, chatResponseNarrator);
      chat.setShellConversations(shell);
      var output = new java.io.StringWriter();
      chat.setShellOutput(new java.io.PrintWriter(output));
      var command =
          new CommandLine(CommandLine.Model.CommandSpec.create().name("rei")).addSubcommand(chat);
      var app = newApp();
      try {
        app.executeInterruptibly(command, terminal, commandExecutor, "chat", "--", "start");
        var owner = started.get(5, TimeUnit.SECONDS);
        app.executeInterruptibly(command, terminal, commandExecutor, "chat", "--", "--literal");
        app.executeInterruptibly(
            command,
            terminal,
            commandExecutor,
            "chat",
            "--run",
            owner.runId(),
            "--",
            "explicit guidance");
        org.assertj.core.api.Assertions.assertThat(output.toString().lines())
            .containsExactly(
                "Guidance accepted by Run " + owner.runId(),
                "Guidance accepted by Run " + owner.runId());
      } finally {
        release.countDown();
      }
      org.assertj.core.api.Assertions.assertThat(guidance.get(5, TimeUnit.SECONDS))
          .containsExactly("--literal", "explicit guidance");
      // This executor also owns the worker cleanup and any success narration.
      workers.submit(() -> {}).get(5, TimeUnit.SECONDS);
      org.assertj.core.api.Assertions.assertThat(router.activeRuns()).isEmpty();
      verify(execution).execute(Mockito.any(), Mockito.anyString(), Mockito.any());
    }

    var failure = "タスクが失敗しました。詳細を確認してください";
    if (status == ChatExecutionResult.Status.FAILED) {
      verify(soundNotificationService, Mockito.timeout(3000)).notify(failure);
      verify(soundNotificationService, Mockito.after(200).times(1)).notify(failure);
    } else {
      verify(soundNotificationService, Mockito.after(200).never()).notify(failure);
    }
    verify(soundNotificationService, never()).notify("コマンド実行が完了しました");
  }

  @Test
  void deferredRunOutcomeDoesNotSuppressAnUnrelatedCommand() throws IOException {
    enableSilentNotifications();
    var failure = new java.util.concurrent.CompletableFuture<Optional<Boolean>>();
    @CommandLine.Command(name = "resume")
    class ResumeFixture implements Runnable {
      @CommandLine.Parameters String task;

      @Override
      public void run() {
        ChatResponseNarrator.currentCommandOutcome().accept(failure, true);
      }
    }
    @CommandLine.Command(name = "fixture")
    class UnrelatedFixture implements Runnable {
      @Override
      public void run() {}
    }
    var cmd =
        new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"))
            .addSubcommand(new ResumeFixture())
            .addSubcommand(new UnrelatedFixture());
    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(invocation -> {
          var future = invocation.<java.util.concurrent.Future<Integer>>getArgument(0);
          return future.get();
        });
    var app = newApp();
    app.executeInterruptibly(cmd, terminal, commandExecutor, "resume", "task");
    verify(soundNotificationService, never()).notify(Mockito.anyString());

    app.executeInterruptibly(cmd, terminal, commandExecutor, "fixture");
    failure.complete(Optional.of(true));
    verify(soundNotificationService, Mockito.timeout(3000)).notify("タスクが失敗しました。詳細を確認してください");
    verify(soundNotificationService).notify("コマンド実行が完了しました");
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  void materialReviewUsesItsQueuedRunOutcome(
      boolean tracked, @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
      throws IOException {
    enableSilentNotifications();
    var jobs = new java.util.ArrayDeque<Runnable>();
    var audio = mock(ExecutorService.class);
    Mockito.doAnswer(
            call -> {
              call.<Runnable>getArgument(0).run();
              return null;
            })
        .when(audio)
        .execute(Mockito.any());
    var clock = java.time.Clock.systemUTC();
    var events = new dev.mikoto2000.rei.event.AgentEventFactory(clock);
    var bus = new dev.mikoto2000.rei.event.InMemoryAgentEventBus();
    var router =
        new dev.mikoto2000.rei.core.chat.ConversationInputRouter(
            jobs::add,
            (context, entry) -> {},
            (context, prompt, queue) -> {
              bus.publish(events.runFailed(context.runId(), null).withOwnership(context));
              return dev.mikoto2000.rei.core.chat.ChatExecutionResult.failed("fixture failure");
            });
    var registry = new dev.mikoto2000.rei.application.run.RunRegistry(clock);
    var projects =
        new dev.mikoto2000.rei.core.project.ProjectService(
            directory,
            new dev.mikoto2000.rei.core.project.ProjectRegistry(
                directory.resolve("projects.json")));
    var beans = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
    try (var runs =
        new dev.mikoto2000.rei.application.run.RunService(
            registry, bus, events, new CommandCancellationService(), router::cancelQueued)) {
      beans.registerSingleton("registry", registry);
      beans.registerSingleton("runs", runs);
      var shell =
          new dev.mikoto2000.rei.bootstrap.AgentRunConfiguration()
              .shellConversations(
                  projects,
                  new dev.mikoto2000.rei.application.session.SessionLifecycle(
                      new dev.mikoto2000.rei.conversation.FileSessionRepository(
                          directory.resolve("sessions.json")),
                      clock),
                  router,
                  false,
                  tracked,
                  false,
                  beans.getBeanProvider(dev.mikoto2000.rei.application.run.RunRegistry.class),
                  beans.getBeanProvider(dev.mikoto2000.rei.application.run.RunService.class),
                  audio,
                  chatResponseNarrator);
      @CommandLine.Command(name = "fixture")
      class UnrelatedFixture implements Runnable {
        @Override
        public void run() {}
      }
      var command =
          new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"))
              .addSubcommand(new dev.mikoto2000.rei.externalagent.BeginnerReviewCommand(shell))
              .addSubcommand(new UnrelatedFixture());
      var client = projects.newClient();
      command.setExecutionStrategy(parsed -> {
        try (var scope = client.open()) {
          return new CommandLine.RunLast().execute(parsed);
        }
      });
      when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
          .thenAnswer(invocation -> {
            var future = invocation.<java.util.concurrent.Future<Integer>>getArgument(0);
            return future.get();
          });
      var app = newApp();
      app.executeInterruptibly(
          command,
          terminal,
          commandExecutor,
          "material-review",
          "beginner",
          "--root",
          ".",
          "--entry",
          "index.html");
      org.assertj.core.api.Assertions.assertThat(jobs).hasSize(1);
      verify(soundNotificationService, never()).notify(Mockito.anyString());

      app.executeInterruptibly(command, terminal, commandExecutor, "fixture");
      jobs.removeFirst().run();
      verify(soundNotificationService, Mockito.timeout(3000)).notify("タスクが失敗しました。詳細を確認してください");
      verify(soundNotificationService).notify("コマンド実行が完了しました");
    }
  }

  private void enableSilentNotifications() {
    var properties = new dev.mikoto2000.rei.ui.shell.sound.SoundNotificationProperties();
    properties.setEnabled(true);
    soundNotificationService = Mockito.spy(new SoundNotificationService(properties));
    Mockito.doNothing().when(soundNotificationService).notify(Mockito.anyString());
    chatResponseNarrator = new ChatResponseNarrator(soundNotificationService);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  void unknownOrDeclinedFailureDoesNotUseTheCommandCompletionSound(boolean unknown)
      throws IOException {
    enableSilentNotifications();
    var failed = new java.util.concurrent.CompletableFuture<Optional<Boolean>>();
    @CommandLine.Command(name = "resume")
    class VoiceResumeFixture implements Runnable {
      @CommandLine.Parameters String task;

      @Override
      public void run() {
        ChatResponseNarrator.currentCommandOutcome().accept(failed, unknown);
      }
    }
    var command =
        new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"))
            .addSubcommand(new VoiceResumeFixture());
    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(
            invocation -> invocation.<java.util.concurrent.Future<Integer>>getArgument(0).get());
    newApp().executeInterruptibly(command, terminal, commandExecutor, "resume", "voice-task");
    failed.complete(unknown ? Optional.empty() : Optional.of(true));
    verify(soundNotificationService, Mockito.after(200).never()).notify(Mockito.anyString());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {0, 1})
  void notificationProcessExitDoesNotReplaceTheFailedCommandExit(int notificationExit)
      throws Exception {
    var properties = new dev.mikoto2000.rei.ui.shell.sound.SoundNotificationProperties();
    properties.setEnabled(true);
    properties.setCommand(java.util.List.of("fixture", "{{MESSAGE}}"));
    var process = mock(Process.class);
    when(process.waitFor(Mockito.anyLong(), Mockito.any())).thenReturn(true);
    when(process.exitValue()).thenReturn(notificationExit);
    var builder = mock(ProcessBuilder.class);
    when(builder.start()).thenReturn(process);
    soundNotificationService =
        Mockito.spy(
            new SoundNotificationService(properties) {
              @Override
              protected ProcessBuilder createProcessBuilder(java.util.List<String> command) {
                return builder;
              }
            });
    chatResponseNarrator = new ChatResponseNarrator(soundNotificationService);
    @CommandLine.Command(name = "failed-command")
    class FailedCommand implements java.util.concurrent.Callable<Integer> {
      @Override
      public Integer call() {
        chatResponseNarrator.recordFailedCommand();
        return 2;
      }
    }
    var command =
        new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"))
            .addSubcommand(new FailedCommand());
    var exit = new java.util.concurrent.atomic.AtomicInteger(-1);
    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(invocation -> {
          exit.set(invocation.<java.util.concurrent.Future<Integer>>getArgument(0).get());
          return exit.get();
        });
    newApp().executeInterruptibly(command, terminal, commandExecutor, "failed-command");
    org.junit.jupiter.api.Assertions.assertEquals(2, exit.get());
    verify(soundNotificationService).notify("タスクが失敗しました。詳細を確認してください");
    verify(builder).start();
    verify(soundNotificationService, never()).notify("コマンド実行が完了しました");
  }

  @Test
  void meetingOwnsInputWithoutCompetingWithEscapeCancellationMonitor() throws IOException {
    var invoked = new java.util.concurrent.atomic.AtomicReference<Thread>();
    @CommandLine.Command(name = "secretary")
    class MeetingCommand implements Runnable {
      @CommandLine.Parameters String action;

      @Override
      public void run() {
        invoked.set(Thread.currentThread());
      }
    }
    var cmd =
        new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"))
            .addSubcommand(new MeetingCommand());
    var app = newApp();
    for (String action : java.util.List.of("briefing", "review")) {
      app.executeInterruptibly(cmd, terminal, commandExecutor, "secretary", action);
      org.junit.jupiter.api.Assertions.assertSame(Thread.currentThread(), invoked.get());
    }
    @CommandLine.Command(name = "resume")
    class ResumeMenu implements Runnable {
      @Override
      public void run() {
        invoked.set(Thread.currentThread());
      }
    }
    cmd.addSubcommand(new ResumeMenu());
    invoked.set(null);
    app.executeInterruptibly(cmd, terminal, commandExecutor, "resume");
    org.junit.jupiter.api.Assertions.assertSame(Thread.currentThread(), invoked.get());
    Mockito.verifyNoInteractions(escCancellationMonitor);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "autonomous publish",
        "autonomous publish --limit 5",
        "autonomous --limit 5 publish"
      })
  void publicationMenuOwnsInputWithoutCompetingWithEscapeCancellationMonitor(String arguments)
      throws IOException {
    terminal.setSize(org.jline.terminal.Size.of(100, 24));
    var reader =
        dev.mikoto2000.rei.core.command.ReiLineReaderFactory.create(
            terminal, (org.jline.reader.Completer) (r, line, candidates) -> {});
    var invoked = new java.util.concurrent.atomic.AtomicReference<Thread>();
    var selected = new java.util.concurrent.atomic.AtomicReference<String>();
    @CommandLine.Command(name = "autonomous")
    class PublicationCommand implements Runnable {
      @CommandLine.Parameters String action;

      @CommandLine.Option(names = "--limit")
      int limit;

      @Override
      public void run() {
        invoked.set(Thread.currentThread());
        selected.set(
            dev.mikoto2000.rei.core.completion.PublicationSelectionMenu.choose(
                    reader,
                    java.util.List.of(
                        new dev.mikoto2000.rei.core.completion.PublicationSelectionMenu.Candidate(
                            "one", "fixture", 1, "first"),
                        new dev.mikoto2000.rei.core.completion.PublicationSelectionMenu.Candidate(
                            "two", "fixture", 2, "second")))
                .map(dev.mikoto2000.rei.core.completion.PublicationSelectionMenu.Candidate::id)
                .orElse("cancelled"));
      }
    }
    var command =
        new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"))
            .addSubcommand(new PublicationCommand());
    var app = newApp();
    for (var keys : java.util.List.of("\033[B\033[A\033OB\r", "\033OA\033")) {
      invoked.set(null);
      selected.set(null);
      reader.runMacro(keys);
      app.executeInterruptibly(command, terminal, commandExecutor, arguments.split(" "));
      org.junit.jupiter.api.Assertions.assertSame(Thread.currentThread(), invoked.get());
      org.junit.jupiter.api.Assertions.assertEquals(
          keys.endsWith("\r") ? "two" : "cancelled", selected.get());
    }
    Mockito.verifyNoInteractions(escCancellationMonitor);
  }

  /** れいの起動で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void notifiesOnNormalCompletion() throws IOException {
    // Arrange: a stub picocli command that returns exit code 0
    /** 検証条件を再現するための検証用の応答コマンド。 */
    @CommandLine.Command(name = "stub")
    class StubCommand implements Runnable {
      /** 検証用に、れいの起動の操作を実行する。 */
      @Override
      public void run() {
        // normal completion, exit code 0
      }
    }

    CommandLine cmd = new CommandLine(new StubCommand());

    // EscCancellationMonitor.await() should just return the future result
    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(invocation -> {
          var future = invocation.<java.util.concurrent.Future<Integer>>getArgument(0);
          return future.get();
        });

    ReiApplication app = newApp();

    // Act
    app.executeInterruptibly(cmd, terminal, commandExecutor, "stub");

    // Assert: notify must have been called with the completion message
    verify(soundNotificationService).notify("コマンド実行が完了しました");
  }

  /**
   * れいの起動で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。
   *
   * <p>Requirement 1.2: Even when a RuntimeException is thrown during command execution, the
   * finally block must still call soundNotificationService.notify().
   */
  @Test
  void notifiesEvenWhenRuntimeExceptionIsThrown() throws IOException {
    // Arrange: a stub picocli command (content doesn't matter since await() will throw)
    /** 検証条件を再現するための検証用の応答コマンド。 */
    @CommandLine.Command(name = "stub")
    class StubCommand implements Runnable {
      /** 検証用に、れいの起動の操作を実行する。 */
      @Override
      public void run() {
        // normal stub
      }
    }

    CommandLine cmd = new CommandLine(new StubCommand());

    // Simulate an unexpected RuntimeException thrown from escCancellationMonitor.await()
    // (e.g. the command itself threw a RuntimeException that propagated through ExecutionException)
    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenThrow(new RuntimeException("コマンド実行中に予期しない例外が発生しました"));

    ReiApplication app = newApp();

    // Act: executeInterruptibly should propagate the RuntimeException
    org.junit.jupiter.api.Assertions.assertThrows(
        RuntimeException.class,
        () -> app.executeInterruptibly(cmd, terminal, commandExecutor, "stub"));

    // Assert: notify must still have been called with the completion message
    // (because it is in the finally block)
    verify(soundNotificationService).notify("コマンド実行が完了しました");
  }

  /**
   * れいの起動で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。
   *
   * <p>Requirement 2.1: When wasNarrated() returns true, the command completion notification must
   * be skipped.
   */
  @Test
  void skipsCommandCompletionNotificationWhenNarrated() throws IOException {
    // Arrange: a stub picocli command
    /** 検証条件を再現するための検証用の応答コマンド。 */
    @CommandLine.Command(name = "stub")
    class StubCommand implements Runnable {
      /** 検証用に、れいの起動の操作を実行する。 */
      @Override
      public void run() {
        // normal completion
      }
    }

    CommandLine cmd = new CommandLine(new StubCommand());

    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(invocation -> {
          var future = invocation.<java.util.concurrent.Future<Integer>>getArgument(0);
          return future.get();
        });

    // wasNarrated() returns true → notification should be skipped
    when(chatResponseNarrator.wasNarrated()).thenReturn(true);

    ReiApplication app = newApp();

    // Act
    app.executeInterruptibly(cmd, terminal, commandExecutor, "stub");

    // Assert: notify must NOT have been called with the completion message
    verify(soundNotificationService, never()).notify("コマンド実行が完了しました");
  }

  /**
   * れいの起動で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。
   *
   * <p>Requirement 2.2: When wasNarrated() returns false, the command completion notification must
   * be executed as usual.
   */
  @Test
  void executesCommandCompletionNotificationWhenNotNarrated() throws IOException {
    // Arrange: a stub picocli command
    /** 検証条件を再現するための検証用の応答コマンド。 */
    @CommandLine.Command(name = "stub")
    class StubCommand implements Runnable {
      /** 検証用に、れいの起動の操作を実行する。 */
      @Override
      public void run() {
        // normal completion
      }
    }

    CommandLine cmd = new CommandLine(new StubCommand());

    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(invocation -> {
          var future = invocation.<java.util.concurrent.Future<Integer>>getArgument(0);
          return future.get();
        });

    // wasNarrated() returns false → notification should be executed
    when(chatResponseNarrator.wasNarrated()).thenReturn(false);

    ReiApplication app = newApp();

    // Act
    app.executeInterruptibly(cmd, terminal, commandExecutor, "stub");

    // Assert: notify must have been called with the completion message
    verify(soundNotificationService).notify("コマンド実行が完了しました");
  }

  /** れいの起動で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void skipsCommandCompletionNotificationForModelCommand() throws IOException {
    /** 検証条件を再現するための検証用の応答コマンド。 */
    @CommandLine.Command(name = "stub")
    class StubCommand implements Runnable {
      /** 検証用に、れいの起動の操作を実行する。 */
      @Override
      public void run() {}
    }

    CommandLine cmd = new CommandLine(new StubCommand());
    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(invocation -> {
          var future = invocation.<java.util.concurrent.Future<Integer>>getArgument(0);
          return future.get();
        });
    when(chatResponseNarrator.wasNarrated()).thenReturn(false);
    ReiApplication app = newApp();

    app.executeInterruptibly(cmd, terminal, commandExecutor, "model");

    verify(soundNotificationService, never()).notify("コマンド実行が完了しました");
  }

  /** れいの起動で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void skipsCommandCompletionNotificationForModelsCommand() throws IOException {
    /** 検証条件を再現するための検証用の応答コマンド。 */
    @CommandLine.Command(name = "stub")
    class StubCommand implements Runnable {
      /** 検証用に、れいの起動の操作を実行する。 */
      @Override
      public void run() {}
    }

    CommandLine cmd = new CommandLine(new StubCommand());
    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(invocation -> {
          var future = invocation.<java.util.concurrent.Future<Integer>>getArgument(0);
          return future.get();
        });
    when(chatResponseNarrator.wasNarrated()).thenReturn(false);
    ReiApplication app = newApp();

    app.executeInterruptibly(cmd, terminal, commandExecutor, "models");

    verify(soundNotificationService, never()).notify("コマンド実行が完了しました");
  }

  /** れいの起動で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void skipsCommandCompletionNotificationForProjectCommand() throws IOException {
    /** 検証条件を再現するための検証用の応答コマンド。 */
    @CommandLine.Command(name = "stub")
    class StubCommand implements Runnable {
      /** 検証用に、れいの起動の操作を実行する。 */
      @Override
      public void run() {}
    }

    CommandLine cmd = new CommandLine(new StubCommand());
    when(escCancellationMonitor.await(Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(invocation -> {
          var future = invocation.<java.util.concurrent.Future<Integer>>getArgument(0);
          return future.get();
        });
    when(chatResponseNarrator.wasNarrated()).thenReturn(false);
    ReiApplication app = newApp();

    app.executeInterruptibly(cmd, terminal, commandExecutor, "project", "list");

    verify(soundNotificationService, never()).notify("コマンド実行が完了しました");
  }
}
