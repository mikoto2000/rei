package dev.mikoto2000.rei.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import dev.mikoto2000.rei.application.run.RunRegistry;
import dev.mikoto2000.rei.application.run.RunService;
import dev.mikoto2000.rei.application.run.RunStatus;
import dev.mikoto2000.rei.application.session.SessionMetadata;
import dev.mikoto2000.rei.conversation.ConversationAdmissionStore;
import dev.mikoto2000.rei.core.actionplan.ActionPlan;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.ConversationInputRouter;
import dev.mikoto2000.rei.core.checkpoint.CheckpointStore;
import dev.mikoto2000.rei.core.taskstate.TaskState;
import dev.mikoto2000.rei.core.working.WorkingSet;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.web.ApiExceptionHandler;
import dev.mikoto2000.rei.web.CheckpointController;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.sqlite.SQLiteDataSource;

@Tag("integration")
class CheckpointSubmissionRecoveryTest {
  @TempDir Path root;
  private final CheckpointProperties settings = new CheckpointProperties();

  @Test
  void webResumePinsTheConfirmedRevisionAcrossALostResponse() throws Exception {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("state.db"));
    var repo = new PersistentCheckpointRepository(source, settings);
    var entries = new AtomicInteger();
    var notifications = new AtomicInteger();
    var bus = new InMemoryAgentEventBus();
    bus.subscribe(event -> {
      if (event.type() == dev.mikoto2000.rei.event.AgentEventType.CHECKPOINT_RESUMED)
        notifications.incrementAndGet();
    });
    try (var registry = new RunRegistry(Clock.systemUTC(), source)) {
      var router =
          new ConversationInputRouter(
              Runnable::run,
              (context, prompt, input) -> {
                entries.incrementAndGet();
                assertTrue(registry.transition(context.runId(), RunStatus.RUNNING, null));
                assertTrue(registry.transition(context.runId(), RunStatus.COMPLETED, null));
              });
      var beans = beans(registry, router);
      var connection =
          CheckpointResumeRouteTest.connection(
              "fixture", "fixture-account", 25, java.util.Map.of());
      var selection =
          org.mockito.Mockito.mock(dev.mikoto2000.rei.modeloptions.CurrentChatSelection.class);
      org.mockito.Mockito.when(selection.captureCurrentChat()).thenReturn(connection);
      org.mockito.Mockito.when(selection.captureSavedChat(connection)).thenReturn(connection);
      beans.addBean("selection", selection);
      try (var service = service(repo, beans, bus)) {
        service.setChatConnections(
            beans.getBeanProvider(dev.mikoto2000.rei.modeloptions.CurrentChatSelection.class));
        service.start(owner(), "request");
        service.preserveResults(
            owner(),
            List.of(),
            new dev.mikoto2000.rei.core.stagnation.RunExecutionContext.ProgressState(
                null, null, 0, 0, 0, null, null, connection));
        service.finish(owner(), "CANCELLED");
        var original = repo.list("project").getFirst();
        var http =
            MockMvcBuilders.standaloneSetup(new CheckpointController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
        String uri = "/api/v1/projects/project/checkpoints/" + original.taskId() + "/resume";
        for (String invalid :
            List.of(
                "{}",
                "{\"current\":true}",
                "{\"expectedRevision\":null}",
                "{\"expectedRevision\":-1}",
                "{\"expectedRevision\":2.5}",
                "{\"expectedRevision\":\"2\"}",
                "{\"expectedRevision\":9223372036854775808}")) {
          assertEquals(
              400,
              http.perform(post(uri).contentType("application/json").content(invalid))
                  .andReturn()
                  .getResponse()
                  .getStatus());
        }
        assertEquals(400, http.perform(post(uri)).andReturn().getResponse().getStatus());
        assertEquals(0, entries.get());
        String sameRequest = "{\"expectedRevision\":" + original.revision() + "}";
        assertEquals(
            202,
            http.perform(post(uri).contentType("application/json").content(sameRequest))
                .andReturn()
                .getResponse()
                .getStatus());
        var completed = repo.get("project", original.taskId());
        assertEquals(RunStatus.COMPLETED, registry.get(completed.runId()).status());
        assertEquals(
            409,
            http.perform(post(uri).contentType("application/json").content(sameRequest))
                .andReturn()
                .getResponse()
                .getStatus());
        assertEquals(
            409,
            http.perform(
                    post(uri)
                        .contentType("application/json")
                        .content(
                            "{\"expectedRevision\":" + original.revision() + ",\"current\":true}"))
                .andReturn()
                .getResponse()
                .getStatus());
        assertEquals(completed, repo.get("project", original.taskId()));
        var db = JdbcClient.create(source);
        assertEquals(
            1, db.sql("SELECT count(*) FROM rei_run_registry").query(Integer.class).single());
        assertEquals(
            1,
            db.sql("SELECT count(*) FROM checkpoint_event_keys WHERE event LIKE 'resume:%'")
                .query(Integer.class)
                .single());
        assertEquals(1, notifications.get());
        assertEquals(1, entries.get());
        assertEquals(
            202,
            http.perform(
                    post(uri)
                        .contentType("application/json")
                        .content("{\"expectedRevision\":" + completed.revision() + "}"))
                .andReturn()
                .getResponse()
                .getStatus());
        assertEquals(2, notifications.get());
        assertEquals(2, entries.get());
        assertEquals(
            2, db.sql("SELECT count(*) FROM rei_run_registry").query(Integer.class).single());
        assertEquals(
            2,
            db.sql("SELECT count(*) FROM checkpoint_event_keys WHERE event LIKE 'resume:%'")
                .query(Integer.class)
                .single());
        assertFalse(completed.runId().equals(repo.get("project", original.taskId()).runId()));
      }
    }
  }

  @Test
  void uncertainInitialSaveReusesTheSameTaskAfterServiceRestart() throws SQLException {
    var source = new CloseFaultSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("state.db"));
    var repo = new PersistentCheckpointRepository(source, settings);
    var owner = owner();
    var beans = new StaticListableBeanFactory();
    try (var service = service(repo, beans)) {
      source.armed = true;
      try {
        var error = assertThrows(CheckpointException.class, () -> service.start(owner, "request"));
        assertEquals(CheckpointException.Code.RECONCILIATION_REQUIRED, error.code());
      } finally {
        if (source.unclosed != null) source.unclosed.close();
      }
    }
    var original = repo.list("project").getFirst();
    try (var restarted = service(new PersistentCheckpointRepository(source, settings), beans)) {
      assertThrows(CheckpointException.class, () -> restarted.start(owner, "changed request"));
      restarted.start(owner, "request");
      assertEquals(original.taskId(), restarted.activeParentTask(owner));
      assertEquals(List.of(original), repo.list("project"));
      assertEquals(
          1,
          JdbcClient.create(source)
              .sql("SELECT count(*) FROM checkpoint_event_keys WHERE event='start:original'")
              .query(Integer.class)
              .single());
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void lostSubmitResponsePreservesTheDurableRunAndDoesNotSubmitAgain(boolean immediate) {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("state.db"));
    var repo = new PersistentCheckpointRepository(source, settings);
    var queued = new ArrayList<Runnable>();
    var submitted = new AtomicInteger();
    var entered = new AtomicInteger();
    var newRun = new AtomicReference<String>();
    try (var registry = new RunRegistry(Clock.systemUTC(), source)) {
      var router =
          spy(
              new ConversationInputRouter(
                  immediate ? Runnable::run : queued::add,
                  (owner, prompt, input) -> {
                    entered.incrementAndGet();
                    assertTrue(registry.transition(owner.runId(), RunStatus.RUNNING, null));
                    assertTrue(registry.transition(owner.runId(), RunStatus.COMPLETED, null));
                  }));
      doAnswer(
              call -> {
                submitted.incrementAndGet();
                newRun.set(call.<AgentRunContext>getArgument(0).runId());
                call.callRealMethod();
                throw new IllegalStateException("Injected lost submit response");
              })
          .when(router)
          .submit(any(AgentRunContext.class), anyString(), any());
      var beans = new StaticListableBeanFactory();
      beans.addBean("registry", registry);
      beans.addBean("router", router);
      try (var service = service(repo, beans)) {
        service.start(owner(), "request");
        service.finish(owner(), "CANCELLED");
        var original = repo.list("project").getFirst();
        assertThrows(
            IllegalStateException.class,
            () ->
                service.resume(
                    "project",
                    original.taskId(),
                    AgentRunContext.RequestSource.SHELL,
                    original.revision()));
        String run = newRun.get();
        assertEquals(
            immediate ? RunStatus.COMPLETED : RunStatus.QUEUED, registry.get(run).status());
        assertEquals(
            1,
            JdbcClient.create(source)
                .sql("SELECT count(*) FROM rei_run_registry WHERE run_id=?")
                .param(run)
                .query(Integer.class)
                .single());
        assertThrows(
            RuntimeException.class,
            () ->
                service.resume(
                    "project",
                    original.taskId(),
                    AgentRunContext.RequestSource.SHELL,
                    original.revision()));
        assertEquals(1, submitted.get());
        if (!immediate) queued.getFirst().run();
        assertEquals(1, entered.get());
        assertEquals(RunStatus.COMPLETED, registry.get(run).status());
        assertEquals(run, repo.get("project", original.taskId()).runId());
        assertFalse(repo.leased("project", original.taskId()));
      }
    }
  }

  @Test
  void enteredWorkerKeepsItsLeaseAfterTheQueueEntryDisappears() throws Exception {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("state.db"));
    var repo = new PersistentCheckpointRepository(source, settings);
    var entered = new java.util.concurrent.CountDownLatch(1);
    var finish = new java.util.concurrent.CountDownLatch(1);
    var worker = new AtomicReference<java.util.concurrent.Future<?>>();
    var run = new AtomicReference<String>();
    try (var registry = new RunRegistry(Clock.systemUTC(), source);
        var thread = java.util.concurrent.Executors.newSingleThreadExecutor()) {
      var router =
          spy(
              new ConversationInputRouter(
                  queued -> worker.set(thread.submit(queued)),
                  (owner, prompt, input) -> {
                    assertTrue(registry.transition(owner.runId(), RunStatus.RUNNING, null));
                    run.set(owner.runId());
                    entered.countDown();
                    try {
                      assertTrue(finish.await(5, java.util.concurrent.TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                      Thread.currentThread().interrupt();
                      throw new AssertionError(interrupted);
                    }
                    assertTrue(registry.transition(owner.runId(), RunStatus.COMPLETED, null));
                  }));
      org.mockito.Mockito.doReturn(false).when(router).containsRun(anyString(), anyString());
      doAnswer(
              call -> {
                call.callRealMethod();
                assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
                throw new IllegalStateException("Injected loss after worker entry");
              })
          .when(router)
          .submit(any(AgentRunContext.class), anyString(), any());
      try (var service = service(repo, beans(registry, router))) {
        service.start(owner(), "request");
        service.finish(owner(), "CANCELLED");
        var original = repo.list("project").getFirst();
        try {
          var loss =
              assertThrows(
                  IllegalStateException.class,
                  () ->
                      service.resume(
                          "project", original.taskId(), AgentRunContext.RequestSource.SHELL));
          assertEquals("Injected loss after worker entry", loss.getMessage());
          assertTrue(repo.holds("project", original.taskId(), original.revision() + 1, run.get()));
        } finally {
          finish.countDown();
        }
        worker.get().get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(RunStatus.COMPLETED, registry.get(run.get()).status());
        assertFalse(repo.leased("project", original.taskId()));
      }
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void uncertainSubmitStaysHeldAfterOneStoreIsRestored(boolean restoreCheckpoint) {
    var checkpoints = new SQLiteDataSource();
    checkpoints.setUrl("jdbc:sqlite:" + root.resolve("checkpoint.db"));
    var runs = new SQLiteDataSource();
    runs.setUrl("jdbc:sqlite:" + root.resolve("runs.db"));
    var repo = new PersistentCheckpointRepository(checkpoints, settings);
    var entries = new AtomicInteger();
    var submitted = new AtomicInteger();
    var run = new AtomicReference<String>();
    var router =
        spy(
            new ConversationInputRouter(
                Runnable::run, (owner, prompt, input) -> entries.incrementAndGet()));
    doAnswer(
            call -> {
              submitted.incrementAndGet();
              run.set(call.<AgentRunContext>getArgument(0).runId());
              throw new IllegalStateException("Injected unknown dispatch outcome");
            })
        .when(router)
        .submit(any(AgentRunContext.class), anyString(), any());

    PersistentCheckpoint original;
    try (var registry = new RunRegistry(Clock.systemUTC(), runs);
        var service = service(repo, beans(registry, router))) {
      service.start(owner(), "request");
      service.finish(owner(), "CANCELLED");
      original = repo.list("project").getFirst();
      assertHeld(service, original.taskId());
      assertEquals(RunStatus.QUEUED, registry.get(run.get()).status());
    }
    if (restoreCheckpoint) {
      restoreCheckpoint(checkpoints, original, run.get());
    } else {
      JdbcClient.create(runs)
          .sql("DELETE FROM rei_run_registry WHERE run_id=?")
          .param(run.get())
          .update();
    }
    try (var registry = new RunRegistry(Clock.systemUTC(), runs);
        var restarted =
            service(
                new PersistentCheckpointRepository(checkpoints, settings),
                beans(registry, router))) {
      assertHeld(restarted, original.taskId());
      assertEquals(1, submitted.get());
      assertEquals(0, entries.get());
      assertEquals(
          original.revision() + (restoreCheckpoint ? 0 : 1),
          repo.get("project", original.taskId()).revision());
      assertFalse(repo.leased("project", original.taskId()));
    }
  }

  @Test
  void durableAdmissionAlonePreventsAnotherSubmitAfterCheckpointRestore() throws Exception {
    var source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + root.resolve("checkpoint.db"));
    var repo = new PersistentCheckpointRepository(source, settings);
    Path storage = root.resolve("storage");
    try (var gate = new StorageMigrationCoordinator(storage)) {
      gate.prepare();
    }
    var clock = Clock.systemUTC();
    try (var admissions = new ConversationAdmissionStore(storage, clock)) {
      var owner = owner();
      admissions.accept(
          new SessionMetadata("session", "project", "session", clock.instant(), clock.instant()),
          owner,
          null,
          null);
      admissions.transition(owner.runId(), RunStatus.RUNNING);
      admissions.transition(owner.runId(), RunStatus.COMPLETED);
      admissions.release(owner.runId());
      var submissions = new AtomicInteger();
      var run = new AtomicReference<String>();
      var router =
          spy(
              new ConversationInputRouter(
                  Runnable::run,
                  (context, prompt, input) -> {
                    throw new AssertionError("A lost queue response cannot run this worker");
                  }));
      router.setAdmissions(admissions);
      doAnswer(
              call -> {
                var context = call.<AgentRunContext>getArgument(0);
                submissions.incrementAndGet();
                run.set(context.runId());
                admissions.reserveKnownSession(context);
                throw new IllegalStateException("Injected failure after durable admission");
              })
          .when(router)
          .submit(any(AgentRunContext.class), anyString(), any());
      var beans = new StaticListableBeanFactory();
      beans.addBean("router", router);
      PersistentCheckpoint original;
      try (var service = service(repo, beans)) {
        service.start(owner, "request");
        service.finish(owner, "CANCELLED");
        original = repo.list("project").getFirst();
        assertHeld(service, original.taskId());
      }
      assertEquals(RunStatus.QUEUED, admissions.get(run.get()).orElseThrow().status());
      restoreCheckpoint(source, original, run.get());
      try (var restarted = service(repo, beans)) {
        assertHeld(restarted, original.taskId());
        assertEquals(1, submissions.get());
        assertEquals(original, repo.get("project", original.taskId()));
      }
    }
  }

  private static void restoreCheckpoint(
      SQLiteDataSource source, PersistentCheckpoint original, String resumeRun) {
    var db = JdbcClient.create(source);
    db.sql("DELETE FROM checkpoint_revisions WHERE revision>?").param(original.revision()).update();
    db.sql("DELETE FROM checkpoint_event_keys WHERE event=?").param("resume:" + resumeRun).update();
    db.sql("UPDATE checkpoint_heads SET revision=? WHERE task=?")
        .params(original.revision(), original.taskId())
        .update();
  }

  private static void assertHeld(PersistentCheckpointService service, String task) {
    var error =
        assertThrows(
            CheckpointException.class,
            () -> service.resume("project", task, AgentRunContext.RequestSource.SHELL));
    assertEquals(CheckpointException.Code.RECONCILIATION_REQUIRED, error.code());
  }

  private static StaticListableBeanFactory beans(
      RunRegistry registry, ConversationInputRouter router) {
    var beans = new StaticListableBeanFactory();
    beans.addBean("registry", registry);
    beans.addBean("router", router);
    return beans;
  }

  private AgentRunContext owner() {
    return new AgentRunContext("original", "session", root, "project");
  }

  private PersistentCheckpointService service(
      PersistentCheckpointRepository repo, StaticListableBeanFactory beans) {
    return service(repo, beans, new InMemoryAgentEventBus());
  }

  private PersistentCheckpointService service(
      PersistentCheckpointRepository repo,
      StaticListableBeanFactory beans,
      InMemoryAgentEventBus bus) {
    return new PersistentCheckpointService(
        repo,
        new CheckpointReconciler(null),
        settings,
        bus,
        beans.getBeanProvider(ConversationInputRouter.class),
        beans.getBeanProvider(RunRegistry.class),
        beans.getBeanProvider(RunService.class),
        beans.getBeanProvider(ActionPlan.class),
        beans.getBeanProvider(WorkingSet.class),
        beans.getBeanProvider(TaskState.class),
        beans.getBeanProvider(CheckpointStore.class));
  }

  private static final class CloseFaultSource extends SQLiteDataSource {
    boolean armed;
    Connection unclosed;

    @Override
    public Connection getConnection() throws SQLException {
      var actual = super.getConnection();
      if (!armed) return actual;
      var writer = new java.util.concurrent.atomic.AtomicBoolean();
      return (Connection)
          Proxy.newProxyInstance(
              Connection.class.getClassLoader(),
              new Class<?>[] {Connection.class},
              (proxy, method, args) -> {
                if (method.getName().equals("setAutoCommit") && Boolean.FALSE.equals(args[0]))
                  writer.set(true);
                if (method.getName().equals("close") && writer.get()) {
                  armed = false;
                  unclosed = actual;
                  throw new SQLException("Injected close failure before physical close");
                }
                try {
                  return method.invoke(actual, args);
                } catch (InvocationTargetException failure) {
                  throw failure.getCause();
                }
              });
    }
  }
}
