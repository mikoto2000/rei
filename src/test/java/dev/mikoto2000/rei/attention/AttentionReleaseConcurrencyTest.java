package dev.mikoto2000.rei.attention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.ApplicationShutdownNotifier;
import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.CheckpointReconciler;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpoint;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointService;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventPublisher;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.AttentionRequiredPayload;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.event.ProfileEventLogStore;
import dev.mikoto2000.rei.event.ProjectAgentEventSubscriber;
import dev.mikoto2000.rei.event.SqliteProjectAgentEventStore;
import dev.mikoto2000.rei.event.StreamingEventPersistence;
import dev.mikoto2000.rei.event.ToolEventCallbackDecorator;
import dev.mikoto2000.rei.life.LifePolicy;
import dev.mikoto2000.rei.storage.ManagedActivityLog;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import dev.mikoto2000.rei.ui.shell.ShellEventSession;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Exercises the production event boundaries with separate, synthetic SQLite databases. */
@Tag("integration")
class AttentionReleaseConcurrencyTest {
  @TempDir Path root;
  private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
  private final AgentEventFactory events = new AgentEventFactory(clock);
  private final String project = UUID.randomUUID().toString();
  private final LifePolicy policy = mock(LifePolicy.class);
  private AgentRunContext owner;
  private SqliteProjectAgentEventStore store;

  @BeforeEach
  void prepare() throws Exception {
    try (var migration = new StorageMigrationCoordinator(root)) {
      migration.prepare();
    }
    store = new SqliteProjectAgentEventStore(root);
    owner = new AgentRunContext("run", "session", root, project);
    when(policy.notificationAllowed(eq("NORMAL"), anyString())).thenReturn(true);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void scheduledReleaseAndToolBoundaryCompleteInOrder(boolean cancel) throws Exception {
    var db = inbox();
    seedHeld(db);
    var bus = new ReleaseGateBus();
    var live = new CopyOnWriteArrayList<AgentEvent>();
    var checkpointProperties = new CheckpointProperties();
    var checkpoints =
        new PersistentCheckpointRepository(source("checkpoint.db"), checkpointProperties);
    var beans = new StaticListableBeanFactory();
    var checkpoint =
        new PersistentCheckpointService(
            checkpoints,
            new CheckpointReconciler(null),
            checkpointProperties,
            bus,
            beans.getBeanProvider(dev.mikoto2000.rei.core.chat.ConversationInputRouter.class),
            beans.getBeanProvider(dev.mikoto2000.rei.application.run.RunRegistry.class),
            beans.getBeanProvider(dev.mikoto2000.rei.application.run.RunService.class),
            beans.getBeanProvider(dev.mikoto2000.rei.core.actionplan.ActionPlan.class),
            beans.getBeanProvider(dev.mikoto2000.rei.core.working.WorkingSet.class),
            beans.getBeanProvider(dev.mikoto2000.rei.core.taskstate.TaskState.class),
            beans.getBeanProvider(dev.mikoto2000.rei.core.checkpoint.CheckpointStore.class));
    var attention = attention(db, bus, bus);
    try (var archive = new ProjectAgentEventSubscriber(bus, store);
        var shell = new ShellEventSession(bus, live::add)) {
      checkpoint.start(owner, "Synthetic request");
      attention.start();
      var atToolBoundary = new CountDownLatch(1);
      var atReleaseGate = new CountDownLatch(1);
      var letToolContinue = new CountDownLatch(1);
      var letReleaseContinue = new CountDownLatch(1);
      bus.subscribeBoundary(event -> {
        if (event.type() == AgentEventType.TOOL_STARTED) {
          atToolBoundary.countDown();
          await(atReleaseGate);
          await(letToolContinue);
          if (cancel) Thread.currentThread().interrupt();
        }
      });
      bus.nextReleaseGate.set(() -> {
        atReleaseGate.countDown();
        await(letReleaseContinue);
      });
      var toolCalls = new AtomicInteger();
      var tool = tool(bus, toolCalls);
      var execution = run(() -> invoke(tool, cancel));
      await(atToolBoundary);
      var release = run(attention::releaseHeld);
      try {
        await(atReleaseGate);
        letReleaseContinue.countDown();
        letToolContinue.countDown();
        execution.get(10, TimeUnit.SECONDS);
        release.get(10, TimeUnit.SECONDS);
      } finally {
        letReleaseContinue.countDown();
        letToolContinue.countDown();
      }
      checkpoint.finish(owner, cancel ? "INTERRUPTED" : "COMPLETED");
      var shutdown = new ApplicationShutdownNotifier(bus, events, null);
      shutdown.begin("shell_exit");
      shutdown.begin("context_closed");

      // An interrupted boundary can retain only STARTED. Checkpoint cleanup marks the read
      // retryable.
      var toolEvents =
          cancel
              ? List.of(AgentEventType.TOOL_STARTED)
              : List.of(AgentEventType.TOOL_STARTED, AgentEventType.TOOL_COMPLETED);
      assertThat(toolCalls).hasValue(cancel ? 0 : 1);
      assertThat(live.stream().filter(AttentionReleaseConcurrencyTest::toolBoundary))
          .extracting(AgentEvent::type)
          .containsExactlyElementsOf(toolEvents);
      var digest = digest(db);
      assertThat(live.stream().filter(e -> e.id().equals(digest.id()))).hasSize(1);
      assertThat(live.stream().filter(e -> e.type() == AgentEventType.APPLICATION_SHUTDOWN_STARTED))
          .hasSize(1);
      assertThat(live.getLast().type()).isEqualTo(AgentEventType.APPLICATION_SHUTDOWN_STARTED);
      var restartedStore = new SqliteProjectAgentEventStore(root);
      var history = restartedStore.readAfter(project, 0, 100);
      assertThat(history).extracting(AgentEvent::id).doesNotHaveDuplicates();
      assertThat(history).extracting(AgentEvent::sequence).isSorted();
      assertThat(history.stream().filter(AttentionReleaseConcurrencyTest::toolBoundary))
          .extracting(AgentEvent::type)
          .containsExactlyElementsOf(toolEvents);
      var stored = restartedStore.findEvent(project, digest.id()).orElseThrow();
      assertThat(stored.projectId()).isEqualTo(project);
      assertThat(stored.sessionId()).isNull();
      assertThat(stored.runId()).isNull();
      assertThat(stored.correlationId()).isEqualTo(digest.id());
      var saved =
          new PersistentCheckpointRepository(source("checkpoint.db"), checkpointProperties)
              .list(project)
              .getFirst();
      assertThat(saved.revision()).isGreaterThan(1L);
      assertThat(saved.status()).isEqualTo(cancel ? "INTERRUPTED" : "COMPLETED");
      assertThat(saved.operations()).hasSize(1);
      assertThat(saved.operations().getFirst().status())
          .isEqualTo(
              cancel
                  ? PersistentCheckpoint.OperationStatus.RETRYABLE
                  : PersistentCheckpoint.OperationStatus.SUCCEEDED);
    } finally {
      run(attention::close).get(10, TimeUnit.SECONDS);
      checkpoint.close();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void shutdownOrCloseBeforeAdmissionLeavesDigestForNewService(boolean closeOnly) throws Exception {
    var db = inbox();
    seedHeld(db);
    var bus = new ReleaseGateBus();
    var live = new CopyOnWriteArrayList<AgentEvent>();
    var attention = attention(db, bus, bus);
    var atReleaseGate = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    bus.nextReleaseGate.set(() -> {
      atReleaseGate.countDown();
      await(resume);
    });
    String digestId;
    try (var archive = new ProjectAgentEventSubscriber(bus, store);
        var shell = new ShellEventSession(bus, live::add)) {
      attention.start();
      var release = run(attention::releaseHeld);
      try {
        await(atReleaseGate);
        digestId = digest(db).id();
        run(attention::releaseHeld).get(10, TimeUnit.SECONDS);
        if (closeOnly) run(attention::close).get(10, TimeUnit.SECONDS);
        else {
          var atToolBoundary = new CountDownLatch(1);
          var finishToolBoundary = new CountDownLatch(1);
          bus.subscribeBoundary(event -> {
            if (event.type() == AgentEventType.TOOL_STARTED) {
              atToolBoundary.countDown();
              await(finishToolBoundary);
            }
          });
          var calls = new AtomicInteger();
          var execution = run(() -> invoke(tool(bus, calls), false));
          FutureTask<Void> shutdown;
          try {
            await(atToolBoundary);
            var notifier = new ApplicationShutdownNotifier(bus, events, null);
            shutdown = run(() -> notifier.begin("shell_exit"));
            await(bus.atShutdownPublish);
          } finally {
            finishToolBoundary.countDown();
          }
          shutdown.get(10, TimeUnit.SECONDS);
          execution.get(10, TimeUnit.SECONDS);
          assertThat(calls).hasValue(1);
          assertThat(live.stream().filter(AttentionReleaseConcurrencyTest::toolBoundary))
              .extracting(AgentEvent::type)
              .containsExactly(AgentEventType.TOOL_STARTED, AgentEventType.TOOL_COMPLETED);
          assertThat(
                  live.stream()
                      .filter(e -> e.type() == AgentEventType.APPLICATION_SHUTDOWN_STARTED))
              .hasSize(1);
        }
      } finally {
        resume.countDown();
      }
      release.get(10, TimeUnit.SECONDS);
      attention.releaseHeld();
      assertThat(live.stream().filter(AttentionReleaseConcurrencyTest::isDigest)).isEmpty();
      assertThat(store.findEvent(project, digestId)).isEmpty();
    } finally {
      attention.close();
    }

    var restartedBus = new InMemoryAgentEventBus();
    var restarted = attention(inbox(), restartedBus, restartedBus);
    restartedBus.subscribe(live::add);
    try (var archive = new ProjectAgentEventSubscriber(restartedBus, store)) {
      restarted.releaseHeld();
      restarted.releaseHeld();
    } finally {
      restarted.close();
    }
    assertThat(live.stream().filter(AttentionReleaseConcurrencyTest::isDigest))
        .extracting(AgentEvent::id)
        .containsExactly(digestId);
    assertThat(store.findEvent(project, digestId)).isPresent();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void failureRetriesOnlyUntilLiveDeliveryCompletes(boolean delivered) {
    var db = inbox();
    seedHeld(db);
    var bus = new InMemoryAgentEventBus();
    var live = new CopyOnWriteArrayList<AgentEvent>();
    AgentEventPublisher fail =
        new AgentEventPublisher() {
          @Override
          public void publish(AgentEvent event) {
            bus.publish(event);
          }

          @Override
          public void publishBoundary(AgentEvent event, Runnable onDelivered) {
            if (delivered) bus.publishBoundary(event, onDelivered);
            throw new IllegalStateException("Synthetic failure");
          }
        };
    var attention = attention(db, bus, fail);
    bus.subscribe(live::add);
    String digestId;
    try (var archive = new ProjectAgentEventSubscriber(bus, store)) {
      assertThatThrownBy(attention::releaseHeld).hasMessage("Synthetic failure");
      digestId = digest(db).id();
      assertThat(store.findEvent(project, digestId).isPresent()).isEqualTo(delivered);
    } finally {
      attention.close();
    }
    var restartedBus = new InMemoryAgentEventBus();
    var restarted = attention(inbox(), restartedBus, restartedBus);
    restartedBus.subscribe(live::add);
    try (var archive = new ProjectAgentEventSubscriber(restartedBus, store)) {
      restarted.releaseHeld();
      restarted.releaseHeld();
      assertThat(live.stream().filter(AttentionReleaseConcurrencyTest::isDigest))
          .extracting(AgentEvent::id)
          .containsExactly(digestId);
      assertThat(store.readAfter(project, 0, 100))
          .extracting(AgentEvent::id)
          .containsExactly(digestId);
    } finally {
      restarted.close();
    }
  }

  @Test
  void recoversLegacyOpenDigestButDoesNotRepeatRecordedDigest() throws Exception {
    var db = inbox();
    String issued = UUID.randomUUID().toString();
    String missing = UUID.randomUUID().toString();
    insertLegacyDigest(issued, 1);
    insertLegacyDigest(missing, 2);
    store.append(digestEvent(issued));

    var bus = new InMemoryAgentEventBus();
    var live = new CopyOnWriteArrayList<AgentEvent>();
    var service = attention(db, bus, bus);
    try (var archive = new ProjectAgentEventSubscriber(bus, store);
        var shell = new ShellEventSession(bus, live::add)) {
      service.releaseHeld();
      service.releaseHeld();
    } finally {
      service.close();
    }
    assertThat(live).extracting(AgentEvent::id).containsExactly(missing);
    assertThat(store.readAfter(project, 0, 100))
        .extracting(AgentEvent::id)
        .containsExactly(issued, missing);
    assertThat(inbox().heldProjects()).isEmpty();
    assertThat(db.get(project, issued).status()).isEqualTo("OPEN");
    assertThat(db.get(project, missing).status()).isEqualTo("OPEN");
  }

  @Test
  void doesNotQueueLegacyDigestAcknowledgedDuringLookup() throws Exception {
    var db = inbox();
    String id = UUID.randomUUID().toString();
    insertLegacyDigest(id, 1);

    var bus = new InMemoryAgentEventBus();
    var live = new CopyOnWriteArrayList<AgentEvent>();
    var service =
        new AttentionService(
            db,
            bus,
            bus,
            clock,
            System::nanoTime,
            (projectId, digestId) -> {
              db.acknowledge(projectId, digestId);
              return java.util.Optional.empty();
            });
    service.setLifeContext(policy);
    try (var shell = new ShellEventSession(bus, live::add)) {
      service.releaseHeld();
    } finally {
      service.close();
    }
    assertThat(db.get(project, id).status()).isEqualTo("ACKNOWLEDGED");
    assertThat(live).isEmpty();
    try (var connection = source("attention.db").getConnection();
        var statement = connection.createStatement();
        var result = statement.executeQuery("SELECT id FROM attention_digest_pending")) {
      assertThat(result.next()).isFalse();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void retriesAfterDurableBoundaryFailureWithNoDuplicateArchive(boolean restart) throws Exception {
    var db = inbox();
    seedHeld(db);
    var bus = new InMemoryAgentEventBus();
    var live = new CopyOnWriteArrayList<AgentEvent>();
    var activity = new ManagedActivityLog(new StorageObjectRegistry(root));
    var profile = new ProfileEventLogStore();
    profile.setManagedActivityLog(activity);
    AgentEvent saved;
    AgentEvent intervening =
        events.toolStarted("intervening", "grepMultiQuery", "{}").withOwnership(owner);
    var service = attention(db, bus, bus);
    try (var streaming = new StreamingEventPersistence(bus, store, profile);
        var archive = new ProjectAgentEventSubscriber(bus, store);
        var shell = new ShellEventSession(bus, live::add)) {
      archive.setStreamingPersistence(streaming);
      var fault =
          bus.subscribeBoundary(event -> {
            if (isDigest(event)) throw new IllegalStateException("Late boundary failure");
          });
      try {
        assertThatThrownBy(service::releaseHeld).hasMessage("Late boundary failure");
        saved = store.findEvent(project, digest(db).id()).orElseThrow();
        assertThat(live).isEmpty();
        assertThat(inbox().heldProjects()).containsExactly(project);
        assertThat(activity.read(project)).hasSize(1);
      } finally {
        fault.unsubscribe();
      }
      bus.publishBoundary(intervening);
      if (!restart) {
        service.releaseHeld();
        service.releaseHeld();
      }
    } finally {
      service.close();
    }

    if (restart) {
      var restarted = new InMemoryAgentEventBus();
      var restartedService = attention(inbox(), restarted, restarted);
      try (var streaming = new StreamingEventPersistence(restarted, store, profile);
          var archive = new ProjectAgentEventSubscriber(restarted, store);
          var shell = new ShellEventSession(restarted, live::add)) {
        archive.setStreamingPersistence(streaming);
        restartedService.releaseHeld();
        restartedService.releaseHeld();
      } finally {
        restartedService.close();
      }
    }
    assertThat(live).extracting(AgentEvent::id).containsExactly(intervening.id(), saved.id());
    assertThat(live.getLast().timestamp()).isEqualTo(saved.timestamp());
    assertThat(live.getLast().payload()).isEqualTo(saved.payload());
    if (!restart) assertThat(live.getLast().sequence()).isGreaterThan(live.getFirst().sequence());
    assertThat(store.readAfter(project, 0, 100))
        .extracting(AgentEvent::id)
        .containsExactly(saved.id(), intervening.id());
    assertThat(activity.read(project)).hasSize(2);
    assertThat(inbox().heldProjects()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void settlesFailedReceiptWriteBeforeRestart(boolean nextTick) throws Exception {
    var db = spy(inbox());
    seedHeld(db);
    try (var connection = source("attention.db").getConnection();
        var statement = connection.createStatement()) {
      statement.executeUpdate(
          """
          CREATE TRIGGER transient_receipt_failure BEFORE INSERT ON attention_digest_delivered
          BEGIN SELECT RAISE(ABORT,'receipt write failed'); END
          """);
    }

    var bus = new InMemoryAgentEventBus();
    var live = new CopyOnWriteArrayList<AgentEvent>();
    var service = attention(db, bus, bus);
    doAnswer(
            invocation -> {
              assertThat(Thread.holdsLock(service)).isFalse();
              run(() -> bus.withReplaySnapshot(() -> null)).get(10, TimeUnit.SECONDS);
              return invocation.callRealMethod();
            })
        .when(db)
        .markDigestDelivered(anyString());
    String digestId;
    try (var archive = new ProjectAgentEventSubscriber(bus, store)) {
      try (var shell = new ShellEventSession(bus, live::add)) {
        service.start();
        assertThatThrownBy(service::releaseHeld).hasStackTraceContaining("receipt write failed");
        digestId = digest(db).id();
        assertThat(live).extracting(AgentEvent::id).containsExactly(digestId);
        assertThat(inbox().heldProjects()).containsExactly(project);
        try (var connection = source("attention.db").getConnection();
            var statement = connection.createStatement()) {
          statement.executeUpdate("DROP TRIGGER transient_receipt_failure");
        }
        if (nextTick) service.releaseHeld();
        new ApplicationShutdownNotifier(bus, events, null).begin("shell_exit");
      } finally {
        service.close();
      }
    }

    assertThat(inbox().heldProjects()).isEmpty();
    assertThat(live)
        .extracting(AgentEvent::type)
        .containsExactly(
            AgentEventType.ATTENTION_REQUIRED, AgentEventType.APPLICATION_SHUTDOWN_STARTED);
    var restarted = new InMemoryAgentEventBus();
    var restartedStore = new SqliteProjectAgentEventStore(root);
    var restartedService = attention(inbox(), restarted, restarted);
    try (var archive = new ProjectAgentEventSubscriber(restarted, restartedStore);
        var shell = new ShellEventSession(restarted, live::add)) {
      restartedService.releaseHeld();
    } finally {
      restartedService.close();
    }
    assertThat(live.stream().filter(AttentionReleaseConcurrencyTest::isDigest))
        .extracting(AgentEvent::id)
        .containsExactly(digestId);
    assertThat(restartedStore.readAfter(project, 0, 100))
        .extracting(AgentEvent::id)
        .containsExactly(digestId);
  }

  private void insertLegacyDigest(String id, long created) throws Exception {
    try (var connection = source("attention.db").getConnection();
        var statement =
            connection.prepareStatement(
                "INSERT INTO agent_attention VALUES(?,?,'','','LIFE_DIGEST',?,?,'OPEN',?)")) {
      statement.setString(1, id);
      statement.setString(2, project);
      statement.setString(3, id);
      statement.setString(4, "Legacy digest");
      statement.setLong(5, created);
      statement.executeUpdate();
    }
  }

  private AgentEvent digestEvent(String id) {
    return new AgentEvent(
        id,
        0,
        clock.instant(),
        AgentEventType.ATTENTION_REQUIRED,
        1,
        "",
        null,
        "",
        id,
        null,
        new AttentionRequiredPayload(id, "LIFE_DIGEST", "Legacy digest"),
        project);
  }

  @Test
  void policyChangeHoldsTheSameDigestUntilAllowed() {
    var db = inbox();
    seedHeld(db);
    var bus = new InMemoryAgentEventBus();
    var live = new CopyOnWriteArrayList<AgentEvent>();
    bus.subscribe(live::add);
    when(policy.notificationAllowed(eq("NORMAL"), anyString()))
        .thenAnswer(call -> "".equals(call.getArgument(1)));
    var attention = attention(db, bus, bus);
    try (var archive = new ProjectAgentEventSubscriber(bus, store)) {
      attention.releaseHeld();
      var suppressed = digest(db);
      assertThat(suppressed.status()).isEqualTo("HELD");
      assertThat(live).isEmpty();
      when(policy.notificationAllowed(eq("NORMAL"), anyString())).thenReturn(true);
      attention.releaseHeld();
      attention.releaseHeld();
      assertThat(live).extracting(AgentEvent::id).containsExactly(suppressed.id());
      assertThat(digest(db).status()).isEqualTo("OPEN");
    } finally {
      attention.close();
    }
  }

  private AttentionRepository inbox() {
    return new AttentionRepository(source("attention.db"), clock);
  }

  private DriverManagerDataSource source(String file) {
    return new DriverManagerDataSource("jdbc:sqlite:" + root.resolve(file));
  }

  private void seedHeld(AttentionRepository db) {
    var source = events.runCompleted(owner.runId(), 0).withOwnership(owner);
    var item = db.create(source, "RUN_COMPLETED", "terminal", "Synthetic held fact").orElseThrow();
    db.hold(project, item.id());
  }

  private AttentionService attention(
      AttentionRepository db, InMemoryAgentEventBus bus, AgentEventPublisher publisher) {
    var attention =
        new AttentionService(db, bus, publisher, clock, System::nanoTime, store::findEvent);
    attention.setLifeContext(policy);
    return attention;
  }

  private AttentionRepository.Item digest(AttentionRepository db) {
    return db.list(project).stream()
        .filter(i -> "LIFE_DIGEST".equals(i.kind()))
        .findFirst()
        .orElseThrow();
  }

  private static boolean toolBoundary(AgentEvent event) {
    return switch (event.type()) {
      case TOOL_STARTED, TOOL_COMPLETED, TOOL_FAILED -> true;
      default -> false;
    };
  }

  private static boolean isDigest(AgentEvent event) {
    return event.payload() instanceof AttentionRequiredPayload payload
        && "LIFE_DIGEST".equals(payload.kind());
  }

  private ToolEventCallbackDecorator tool(AgentEventPublisher publisher, AtomicInteger calls) {
    return new ToolEventCallbackDecorator(
        new ToolCallback() {
          @Override
          public ToolDefinition getToolDefinition() {
            return ToolDefinition.builder()
                .name("grepMultiQuery")
                .description("Synthetic tool")
                .inputSchema("{}")
                .build();
          }

          @Override
          public String call(String input) {
            calls.incrementAndGet();
            return "synthetic result";
          }
        },
        events,
        publisher);
  }

  private void invoke(ToolEventCallbackDecorator tool, boolean cancel) {
    try (var scope = AgentRunScope.open(owner)) {
      if (cancel)
        assertThatThrownBy(() -> tool.call("{}")).isInstanceOf(CancellationException.class);
      else assertThat(tool.call("{}")).isEqualTo("synthetic result");
    } finally {
      Thread.interrupted();
    }
  }

  private static FutureTask<Void> run(Runnable action) {
    var future = new FutureTask<Void>(action, null);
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

  private static final class ReleaseGateBus extends InMemoryAgentEventBus {
    private final AtomicReference<Runnable> nextReleaseGate = new AtomicReference<>();
    private final CountDownLatch atShutdownPublish = new CountDownLatch(1);

    @Override
    public <T> T withReplaySnapshot(Supplier<T> action) {
      openGate();
      return super.withReplaySnapshot(action);
    }

    @Override
    public void publish(AgentEvent event) {
      if (isDigest(event)) openGate();
      if (event.type() == AgentEventType.APPLICATION_SHUTDOWN_STARTED)
        atShutdownPublish.countDown();
      super.publish(event);
    }

    private void openGate() {
      var gate = nextReleaseGate.getAndSet(null);
      if (gate != null) gate.run();
    }
  }
}
