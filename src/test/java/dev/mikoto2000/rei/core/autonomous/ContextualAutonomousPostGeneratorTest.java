package dev.mikoto2000.rei.core.autonomous;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.autonomous.AutonomousPublicSources;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.ChatExecutionResult;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ContextualAutonomousPostGeneratorTest {
  @Test
  void startupUsesTheLatestPersistedConversationInTheSelectedProject() {
    var project =
        new dev.mikoto2000.rei.core.project.ProjectContext(
            "c6200bc1-ea96-4981-a54a-80d128865187", "rei", Path.of("."));
    var projects = org.mockito.Mockito.mock(dev.mikoto2000.rei.core.project.ProjectService.class);
    var sessions =
        org.mockito.Mockito.mock(dev.mikoto2000.rei.application.session.SessionRepository.class);
    org.mockito.Mockito.when(projects.notificationSelection())
        .thenReturn(
            new dev.mikoto2000.rei.core.project.ProjectService.NotificationSelection(
                project, null));
    var at = java.time.Instant.parse("2026-11-29T00:00:00Z");
    org.mockito.Mockito.when(sessions.findPage(project.id(), null, 1))
        .thenReturn(
            List.of(
                new dev.mikoto2000.rei.application.session.SessionMetadata(
                    "latest", project.id(), "会話", at, at)));
    var context = ContextualAutonomousPostGenerator.selection(projects, sessions);
    assertThat(context.conversationId()).isEqualTo("latest");
    assertThat(context.projectId()).isEqualTo(project.id());
    assertThat(context.mode()).isEqualTo(AgentRunContext.Mode.READ_ONLY);
  }

  @Test
  void anotherProjectsSelectedSessionIsRejectedBeforeReadingConversationHistory() {
    var project =
        new dev.mikoto2000.rei.core.project.ProjectContext(
            "c6200bc1-ea96-4981-a54a-80d128865187", "rei", Path.of("."));
    var projects = org.mockito.Mockito.mock(dev.mikoto2000.rei.core.project.ProjectService.class);
    var sessions =
        org.mockito.Mockito.mock(dev.mikoto2000.rei.application.session.SessionRepository.class);
    org.mockito.Mockito.when(projects.notificationSelection())
        .thenReturn(
            new dev.mikoto2000.rei.core.project.ProjectService.NotificationSelection(
                project, "foreign"));
    var at = java.time.Instant.parse("2026-11-29T00:00:00Z");
    org.mockito.Mockito.when(sessions.findById("foreign"))
        .thenReturn(
            java.util.Optional.of(
                new dev.mikoto2000.rei.application.session.SessionMetadata(
                    "foreign", "different", "会話", at, at)));
    assertThatThrownBy(() -> ContextualAutonomousPostGenerator.selection(projects, sessions))
        .isInstanceOf(IllegalStateException.class);
  }

  private static final String ANSWER = "{\"decision\":\"SKIP\",\"reason\":\"今は話題なし\"}";

  private AgentRunContext owner() {
    return new AgentRunContext("run", "selected-session", Path.of("."), "project");
  }

  @Test
  void ordinaryReiReceivesTheSelectedConversationPersonaAndResearchDirections() {
    var calls = new AtomicInteger();
    var generator =
        new ContextualAutonomousPostGenerator(
            this::owner,
            () -> "れいの普段の設定",
            (context, prompt, budget) -> {
              calls.incrementAndGet();
              assertThat(context.conversationId()).isEqualTo("selected-session");
              assertThat(context.projectId()).isEqualTo("project");
              assertThat(context.mode()).isEqualTo(AgentRunContext.Mode.READ_ONLY);
              assertThat(prompt).contains("れいの普段の設定", "IT ニュース", "会話", "活動", "検索", "公開しない", "個人情報");
              for (int index = 0; index < 8; index++) assertThat(budget.tryReserve()).isTrue();
              assertThat(budget.tryReserve()).isFalse();
              assertThat(budget.remaining()).isZero();
              return ChatExecutionResult.success(ANSWER, false);
            },
            Duration.ofSeconds(2));
    assertThat(
            generator.generate(
                List.of(
                    new AutonomousPublicSources.PublicSource("topic:1:1", "IT ニュースを調べて感想を考えてほしい"))))
        .isEqualTo(ANSWER);
    assertThat(calls.get()).isOne();
  }

  @Test
  void ordinaryConversationContextWorksWithoutRegisteredDocuments() {
    var calls = new AtomicInteger();
    var generator =
        new ContextualAutonomousPostGenerator(
            this::owner,
            () -> "れい",
            (context, prompt, budget) -> {
              calls.incrementAndGet();
              assertThat(prompt).contains("sourceIds", "[]");
              return ChatExecutionResult.success(ANSWER, false);
            },
            Duration.ofSeconds(2));
    assertThat(generator.generate(List.of())).isEqualTo(ANSWER);
    assertThat(calls.get()).isOne();
  }

  @Test
  void aFailedRunDoesNotLeakProviderDiagnosticsOrCreateAPublication() {
    var generator =
        new ContextualAutonomousPostGenerator(
            this::owner,
            () -> "れい",
            (context, prompt, budget) -> ChatExecutionResult.failed("PRIVATE_PROVIDER_FRAGMENT"),
            Duration.ofSeconds(2));
    assertThatThrownBy(() -> generator.generate(List.of()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("PRIVATE_PROVIDER_FRAGMENT");
  }

  @Test
  void aStuckResearchRunIsInterruptedAtTheWholeRunDeadline() throws Exception {
    var interrupted = new CountDownLatch(1);
    var generator =
        new ContextualAutonomousPostGenerator(
            this::owner,
            () -> "れい",
            (context, prompt, budget) -> {
              try {
                new CountDownLatch(1).await();
              } catch (InterruptedException cancelled) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
              }
              return ChatExecutionResult.cancelled();
            },
            Duration.ofMillis(200));
    assertThatThrownBy(() -> generator.generate(List.of()))
        .isInstanceOf(IllegalStateException.class);
    assertThat(interrupted.await(3, TimeUnit.SECONDS)).isTrue();
  }
}
