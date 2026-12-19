package dev.mikoto2000.rei.ui.shell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.ChatExecutionService;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.ui.shell.sound.ChatResponseNarrator;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** チャットコマンド非同期の結果と状態の契約を検証するテスト。 */
class ChatCommandAsyncTest {
  /** 検証に使う検証専用の一時。 */
  @org.junit.jupiter.api.io.TempDir Path temp;

  /** ターミナルでの対話で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void shellSeparatesNormalAndExplicitRunGuidanceFromIndependentModes() throws Exception {
    var tasks = new ArrayList<Runnable>();
    var contexts = new ArrayList<AgentRunContext>();
    var inputs = new java.util.LinkedHashMap<String, java.util.List<String>>();
    var started = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var projects =
        new dev.mikoto2000.rei.core.project.ProjectService(
            temp,
            new dev.mikoto2000.rei.core.project.ProjectRegistry(temp.resolve("projects.json")));
    var repository =
        new dev.mikoto2000.rei.conversation.FileSessionRepository(temp.resolve("sessions.json"));
    var router =
        new ConversationInputRouter(
            tasks::add,
            (owner, prompt, queue) -> {
              contexts.add(owner);
              if (prompt.equals("long task")) {
                started.countDown();
                try {
                  assertThat(release.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException stopped) {
                  Thread.currentThread().interrupt();
                  throw new AssertionError(stopped);
                }
              }
              inputs.put(owner.runId(), queue.drain());
            });
    var shell =
        new dev.mikoto2000.rei.application.session.ShellConversationService(
            projects,
            new dev.mikoto2000.rei.application.session.SessionLifecycle(
                repository, java.time.Clock.systemUTC()),
            router::submit,
            true,
            router);
    var command =
        new ChatCommand(mock(ChatExecutionService.class), mock(ChatResponseNarrator.class));
    command.setShellConversations(shell);
    var output = new java.io.StringWriter();
    command.setShellOutput(new java.io.PrintWriter(output));
    var cli = new picocli.CommandLine(command);
    var scope = projects.newClient().open();
    try (scope) {
      var task = shell.submit("long task");
      var execution = java.util.concurrent.CompletableFuture.runAsync(tasks.removeFirst());
      try {
        assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(cli.execute("guidance")).isZero();
        assertThat(cli.execute("--run", task.runId(), "explicit guidance")).isZero();
        assertThat(output.toString().lines())
            .containsExactly(
                "Guidance accepted by Run " + task.runId(),
                "Guidance accepted by Run " + task.runId());
        assertThat(tasks).isEmpty();
        assertThat(cli.execute("--mode", "CONVERSATION", "question")).isZero();
        assertThat(cli.execute("--mode", "EXCLUSIVE", "another task")).isZero();
        assertThat(tasks).hasSize(1);
      } finally {
        release.countDown();
        execution.get(5, java.util.concurrent.TimeUnit.SECONDS);
      }
      while (!tasks.isEmpty()) tasks.removeFirst().run();
      assertThat(contexts)
          .extracting(AgentRunContext::mode)
          .containsExactly(
              AgentRunContext.Mode.EXCLUSIVE,
              AgentRunContext.Mode.CONVERSATION,
              AgentRunContext.Mode.EXCLUSIVE);
      assertThat(contexts)
          .extracting(AgentRunContext::conversationId)
          .containsOnly(task.conversationId());
      assertThat(inputs.get(task.runId())).containsExactly("guidance", "explicit guidance");
    }
  }

  /** ターミナルでの対話で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void shellSeparatesIndependentConsultationFromExplicitRunGuidance() {
    var tasks = new ArrayList<Runnable>();
    var contexts = new ArrayList<AgentRunContext>();
    var inputs = new java.util.LinkedHashMap<String, java.util.List<String>>();
    var projects =
        new dev.mikoto2000.rei.core.project.ProjectService(
            temp,
            new dev.mikoto2000.rei.core.project.ProjectRegistry(temp.resolve("projects.json")));
    var repository =
        new dev.mikoto2000.rei.conversation.FileSessionRepository(temp.resolve("sessions.json"));
    var router =
        new ConversationInputRouter(
            tasks::add,
            (owner, prompt, queue) -> {
              contexts.add(owner);
              inputs.put(owner.runId(), queue.drain());
            });
    var shell =
        new dev.mikoto2000.rei.application.session.ShellConversationService(
            projects,
            new dev.mikoto2000.rei.application.session.SessionLifecycle(
                repository, java.time.Clock.systemUTC()),
            router::submit,
            true,
            router);
    var command =
        new ChatCommand(mock(ChatExecutionService.class), mock(ChatResponseNarrator.class));
    command.setShellConversations(shell);
    var cli = new picocli.CommandLine(command);
    var scope = projects.newClient().open();
    try (scope) {
      var task = shell.submit("long task");
      assertThat(cli.execute("--mode", "CONVERSATION", "question")).isZero();
      assertThat(cli.execute("--run", task.runId(), "guidance")).isZero();
      assertThat(tasks).hasSize(2);
      tasks.forEach(Runnable::run);
      assertThat(contexts)
          .extracting(AgentRunContext::mode)
          .containsExactly(AgentRunContext.Mode.EXCLUSIVE, AgentRunContext.Mode.CONVERSATION);
      assertThat(contexts)
          .extracting(AgentRunContext::conversationId)
          .containsOnly(task.conversationId());
      assertThat(inputs.get(task.runId())).containsExactly("guidance");
    }
  }

  /** シェルコマンド返す変更前エージェントおよびについて、案内を受け付けられることを確認する。 */
  @Test
  void shellCommandReturnsBeforeAgentAndAcceptsGuidance() {
    var tasks = new ArrayList<Runnable>();
    var service = mock(ChatExecutionService.class);
    var command = new ChatCommand(service, mock(ChatResponseNarrator.class));
    var projects =
        new dev.mikoto2000.rei.core.project.ProjectService(
            temp,
            new dev.mikoto2000.rei.core.project.ProjectRegistry(temp.resolve("projects.json")));
    var repository =
        new dev.mikoto2000.rei.conversation.FileSessionRepository(temp.resolve("sessions.json"));
    var router =
        new ConversationInputRouter(
            tasks::add, (context, prompt, queue) -> service.execute(context, prompt, queue));
    command.setShellConversations(
        new dev.mikoto2000.rei.application.session.ShellConversationService(
            projects,
            new dev.mikoto2000.rei.application.session.SessionLifecycle(
                repository, java.time.Clock.systemUTC()),
            router::submit));
    var cli = new picocli.CommandLine(command);
    var scope = projects.newClient().open();
    try (scope) {
      assertThat(cli.execute("start")).isZero();
      assertThat(cli.execute("guidance")).isZero();
      // 追加の処理を依頼していないことも確認し、想定外の副作用を防ぐ。
      verifyNoInteractions(service);
      assertThat(tasks).hasSize(1);
      tasks.removeFirst().run();
      assertThat(tasks).hasSize(1);
      tasks.removeFirst().run();
      var contexts = org.mockito.ArgumentCaptor.forClass(AgentRunContext.class);
      verify(service, times(2)).execute(contexts.capture(), anyString(), any());
      assertThat(contexts.getAllValues().get(0).conversationId())
          .isEqualTo(contexts.getAllValues().get(1).conversationId());
      assertThat(contexts.getAllValues().get(0).runId())
          .isNotEqualTo(contexts.getAllValues().get(1).runId());
      assertThat(repository.findPage(null, null, 100)).hasSize(1);
    }
  }
}
