package dev.mikoto2000.rei.ui.shell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.application.input.ConversationInput;
import dev.mikoto2000.rei.application.input.InputSource;
import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunService;
import dev.mikoto2000.rei.application.run.RunStatus;
import dev.mikoto2000.rei.application.session.SessionLifecycle;
import dev.mikoto2000.rei.application.session.ShellConversationService;
import dev.mikoto2000.rei.chatmemory.ConversationMemory;
import dev.mikoto2000.rei.conversation.FileSessionRepository;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.core.completion.ApprovalActionMenu;
import dev.mikoto2000.rei.core.project.ProjectClient;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.project.ProjectRunStateStore;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.core.service.CommandCancellationService;
import dev.mikoto2000.rei.core.working.WorkingSet;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.AttentionRequiredPayload;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.event.ProjectAgentEventStore;
import dev.mikoto2000.rei.voice.VoiceAdvancedOptions;
import dev.mikoto2000.rei.voice.VoiceDeliveryService;
import dev.mikoto2000.rei.voice.VoiceEventPublisher;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.jline.reader.LineReader;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("integration")
class ProjectClientEventBoundaryTest {
  @TempDir Path root;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void shellAndApprovalDeliveryCompleteWhileVoiceStopOrGuidanceOwnsClient(boolean voiceStop)
      throws Exception {
    var clock = Clock.systemUTC();
    var events = new AgentEventFactory(clock);
    var projects = new ProjectService(root, new ProjectRegistry(root.resolve("projects.json")));
    var client = projects.newClient();
    var controlAtBus = new CountDownLatch(1);
    var bus = new ClientBus(client, controlAtBus);
    var registry = new RunRegistry(clock);
    var live = new CopyOnWriteArrayList<AgentEvent>();
    bus.subscribe(live::add);
    var entered = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    var tasks = new ArrayList<Runnable>();
    try (var runs =
        new RunService(registry, bus, events, new CommandCancellationService(), id -> false)) {
      var router =
          new ConversationInputRouter(
              tasks::add,
              (owner, text, queue) ->
                  runs.execute(
                      owner,
                      () -> {
                        entered.countDown();
                        await(finish);
                        if (!voiceStop)
                          bus.publish(events.runCompleted(owner.runId(), 0).withOwnership(owner));
                      }),
              (owner, entry) -> {
                assertThat(Thread.holdsLock(client)).isTrue();
                controlAtBus.countDown();
                bus.publish(
                    events
                        .intervention(owner.runId(), entry.id(), entry.text(), false)
                        .withOwnership(owner));
              });
      var shell =
          new ShellConversationService(
              projects,
              new SessionLifecycle(new FileSessionRepository(root.resolve("sessions.json")), clock),
              (owner, text) -> {
                registry.register(owner);
                router.submit(owner, text);
              },
              true,
              router,
              clock);
      shell.onActiveCancellation(owner -> runs.cancel(owner.runId()).accepted());
      var voice =
          new VoiceDeliveryService(
              shell,
              clock,
              new VoiceEventPublisher(),
              () ->
                  new VoiceAdvancedOptions(
                      false, "れい", true, false, VoiceAdvancedOptions.defaults().ttsVoice(), 800));
      var requested = UUID.randomUUID().toString();
      var eventAtBus = new CountDownLatch(1);
      bus.subscribe(event -> {
        if (event.id().equals(requested)) {
          eventAtBus.countDown();
          await(controlAtBus);
        }
      });
      var reader = mock(LineReader.class);
      when(reader.getWidgets()).thenReturn(new HashMap<>());
      when(reader.getKeyMaps()).thenReturn(Map.of());
      try (var menu =
          new ApprovalActionMenu(
              reader,
              () -> {
                try (var selection = client.open()) {
                  return new ApprovalActionMenu.Owner(
                      selection.selectionProject().id(),
                      selection.selectionSessionId(),
                      selection.selectionEpoch());
                }
              })) {
        var output = mock(ShellEventOutput.class);
        doAnswer(
                call -> {
                  menu.offer(call.getArgument(0), call.getArgument(1), call.getArgument(2));
                  return null;
                })
            .when(output)
            .approvalActions(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
        var activity =
            new ProjectShellActivity(
                projects,
                new ProjectAgentEventStore(root),
                mock(ProjectRunStateStore.class),
                mock(WorkingSet.class),
                mock(ConversationMemory.class));
        final dev.mikoto2000.rei.application.input.ConversationTarget target;
        final dev.mikoto2000.rei.core.chat.AgentRunContext owner;
        try (var scope = client.open()) {
          target = shell.captureTarget();
          voice.bind(client, target);
          activity.attach(output);
          owner = shell.submit("synthetic request");
        }
        var stop =
            new ConversationInput(
                UUID.randomUUID(), InputSource.VOICE, target, "実行を停止", clock.instant());
        try (var subscription = new ShellEventSession(bus, activity)) {
          var worker = run(tasks.removeFirst());
          try {
            await(entered);
            var dispatch =
                run(() ->
                    bus.publish(
                        new AgentEvent(
                            requested,
                            0,
                            clock.instant(),
                            AgentEventType.ATTENTION_REQUIRED,
                            1,
                            owner.conversationId(),
                            null,
                            owner.runId(),
                            requested,
                            null,
                            new AttentionRequiredPayload(
                                requested,
                                "APPROVAL_REQUIRED",
                                "/approval approve " + requested + " --continue"),
                            owner.projectId())));
            await(eventAtBus);
            var control =
                run(() -> {
                  if (voiceStop) voice.accept(stop);
                  else {
                    try (var scope = client.open()) {
                      assertThat(shell.intervene(owner.runId(), "synthetic guidance")).isTrue();
                    }
                  }
                });
            dispatch.get(10, TimeUnit.SECONDS);
            control.get(10, TimeUnit.SECONDS);
            assertThat(menu.pendingCount()).isEqualTo(1);
            assertThat(
                    live.stream()
                        .filter(e -> e.type() == AgentEventType.USER_INTERVENTION_RECEIVED))
                .hasSize(voiceStop ? 0 : 1);
          } finally {
            finish.countDown();
          }
          worker.get(10, TimeUnit.SECONDS);
          var expected =
              voiceStop ? AgentEventType.AGENT_RUN_CANCELLED : AgentEventType.AGENT_RUN_COMPLETED;
          assertThat(runs.get(owner.runId()).status())
              .isEqualTo(voiceStop ? RunStatus.CANCELLED : RunStatus.COMPLETED);
          assertThat(live.stream().filter(e -> e.type() == expected)).hasSize(1);
          assertThat(router.activeRuns()).isEmpty();
          try (var scope = client.open()) {
            shell.newConversation();
          }
          assertThat(menu.pendingCount()).isZero();
          assertThatThrownBy(() -> voice.accept(stop)).isInstanceOf(IllegalStateException.class);
        }
      }
    }
  }

  private static FutureTask<Void> run(Runnable task) {
    var future = new FutureTask<Void>(task, null);
    Thread.ofPlatform().daemon(true).start(future);
    return future;
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new AssertionError(interrupted);
    }
  }

  private static final class ClientBus extends InMemoryAgentEventBus {
    private final ProjectClient client;
    private final CountDownLatch controlAtBus;

    ClientBus(ProjectClient client, CountDownLatch controlAtBus) {
      this.client = client;
      this.controlAtBus = controlAtBus;
    }

    @Override
    public <T> T withReplaySnapshot(Supplier<T> action) {
      if (Thread.holdsLock(client)) controlAtBus.countDown();
      return super.withReplaySnapshot(action);
    }
  }
}
