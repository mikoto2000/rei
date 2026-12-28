package dev.mikoto2000.rei.llm.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.context.RunCancellationStatus;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.diagnostic.FailureDiagnostics;
import dev.mikoto2000.rei.durable.DurableTaskStore;
import dev.mikoto2000.rei.review.ReviewCoverageLedger;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.support.TransactionTemplate;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteDataSource;
import org.sqlite.SQLiteException;

@Tag("integration")
class ToolDiscoverySaveIntegrationTest {
  @TempDir Path dir;

  @Test
  void retriesIdenticalUpsertAfterBusyAndRestoresConnection() throws Exception {
    try (var fixture = new Fixture(75)) {
      var diagnostics = new ObjectMapper().createObjectNode().put("version", 1);
      var saved = saved("new", diagnostics);
      sql(fixture.lock, "BEGIN IMMEDIATE");
      fixture.onBusy = () -> sql(fixture.lock, "ROLLBACK");

      fixture.store.save(fixture.owner, saved);

      assertThat(fixture.writes).hasSize(2);
      assertThat(fixture.writes.get(1)).isEqualTo(fixture.writes.getFirst());
      assertThat(fixture.writes.getFirst().values().getLast()).isEqualTo(fixture.metadata());
      assertThat(fixture.count()).isOne();
      assertThat(fixture.store.load(fixture.owner)).contains(saved);
      assertThat(fixture.busyTimeout()).isEqualTo(75);
    }
  }

  @Test
  void commitContentionAlsoRetriesTheSingleStatement() throws Exception {
    try (var fixture = new Fixture(75)) {
      sql(fixture.lock, "BEGIN");
      try (var statement = fixture.lock.createStatement();
          var snapshot = statement.executeQuery("SELECT count(*) FROM tool_discovery_runs")) {
        assertThat(snapshot.getInt(1)).isZero();
      }
      fixture.onBusy = () -> sql(fixture.lock, "ROLLBACK");

      var saved = saved("commit", null);
      fixture.store.save(fixture.owner, saved);

      assertThat(fixture.writes).hasSize(2);
      assertThat(fixture.writes.get(1)).isEqualTo(fixture.writes.getFirst());
      assertThat(fixture.store.load(fixture.owner)).contains(saved);
      assertThat(fixture.count()).isOne();
    }
  }

  @Test
  void persistentLockUsesOneSixSecondBudgetAndPreservesTheBusyCauseAndRow() throws Exception {
    try (var fixture = new Fixture(5000)) {
      var original = saved("original", null);
      fixture.store.save(fixture.owner, original);
      fixture.writes.clear();
      sql(fixture.lock, "BEGIN IMMEDIATE");

      long start = System.nanoTime();
      var failure = catchThrowable(() -> fixture.store.save(fixture.owner, saved("changed", null)));
      var elapsed = Duration.ofNanos(System.nanoTime() - start);

      assertThat(failure)
          .isInstanceOf(DataAccessException.class)
          .hasRootCauseInstanceOf(SQLiteException.class);
      assertThat(FailureDiagnostics.classify(failure).code()).isEqualTo("database_busy");
      assertThat(elapsed).isBetween(Duration.ofMillis(5500), Duration.ofMillis(7500));
      assertThat(fixture.writes).hasSize(3).containsOnly(fixture.writes.getFirst());
      assertThat(fixture.busyTimeout()).isEqualTo(5000);
      sql(fixture.lock, "ROLLBACK");
      assertThat(fixture.store.load(fixture.owner)).contains(original);
      assertThat(fixture.count()).isOne();
    }
  }

  @Test
  void threeAttemptsAreTheLimitEvenWhenBusyReturnsImmediately() throws Exception {
    try (var fixture = new Fixture(0)) {
      sql(fixture.lock, "BEGIN IMMEDIATE");
      long start = System.nanoTime();

      var failure = catchThrowable(() -> fixture.store.save(fixture.owner, saved("new", null)));

      assertThat(FailureDiagnostics.classify(failure).code()).isEqualTo("database_busy");
      assertThat(fixture.writes).hasSize(3);
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
      assertThat(fixture.count()).isZero();
    }
  }

  @Test
  void cancellationAcceptedAfterBusyPreventsTheNextAttempt() throws Exception {
    var cancelled = new AtomicBoolean();
    try (var fixture = new Fixture(0, run -> cancelled.get() && run.equals("run"))) {
      sql(fixture.lock, "BEGIN IMMEDIATE");
      fixture.onBusy = () -> cancelled.set(true);

      assertThatThrownBy(() -> fixture.store.save(fixture.owner, saved("new", null)))
          .isInstanceOf(CancellationException.class);
      assertThat(fixture.writes).hasSize(1);
      assertThat(fixture.count()).isZero();
    }
  }

  @Test
  void ownershipIsCheckedAgainIfAnotherOwnerInsertsWhileSaveIsBusy() throws Exception {
    try (var fixture = new Fixture(75)) {
      sql(fixture.lock, "BEGIN IMMEDIATE");
      sql(
          fixture.lock,
          "INSERT INTO tool_discovery_runs VALUES('run','other-project','root','other-session','other')");
      fixture.onBusy = () -> sql(fixture.lock, "COMMIT");

      assertThatThrownBy(() -> fixture.store.save(fixture.owner, saved("new", null)))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Tool availability owner mismatch");

      assertThat(fixture.writes).hasSize(2);
      assertThat(fixture.count()).isOne();
      assertThat(fixture.metadata()).isEqualTo("other");
    }
  }

  @Test
  void nonBusyFailureAndEachOwnerMismatchDoNotRetry() throws Exception {
    try (var fixture = new Fixture(75)) {
      var original = saved("original", null);
      fixture.store.save(fixture.owner, original);
      var foreignOwners =
          List.of(
              new AgentRunContext("run", "session", dir, "other"),
              new AgentRunContext("run", "session", dir.resolve("other"), "project"),
              new AgentRunContext("run", "other", dir, "project"));
      for (var foreign : foreignOwners) {
        fixture.writes.clear();
        assertThatThrownBy(() -> fixture.store.save(foreign, saved("new", null)))
            .hasMessage("Tool availability owner mismatch");
        assertThat(fixture.writes).hasSize(1);
      }
      sql(
          fixture.lock,
          "CREATE TRIGGER fail_update BEFORE UPDATE ON tool_discovery_runs"
              + " BEGIN SELECT RAISE(ABORT, 'database is locked'); END");
      fixture.writes.clear();
      var failure = catchThrowable(() -> fixture.store.save(fixture.owner, saved("new", null)));
      assertThat(failure)
          .isInstanceOf(DataAccessException.class)
          .hasRootCauseInstanceOf(SQLiteException.class);
      assertThat(ToolDiscoverySave.isTransientBusy(failure)).isFalse();
      assertThat(fixture.writes).hasSize(1);
      assertThat(fixture.store.load(fixture.owner)).contains(original);
      assertThat(fixture.busyTimeout()).isEqualTo(75);
    }
  }

  @Test
  void checksCancellationAndEncodedSizeBeforeWriting() throws Exception {
    try (var fixture = new Fixture(75, "run"::equals)) {
      assertThatThrownBy(() -> fixture.store.save(fixture.owner, saved("new", null)))
          .isInstanceOf(CancellationException.class);
      assertThat(fixture.writes).isEmpty();
    }
    try (var fixture = new Fixture(75, "other-run"::equals)) {
      assertThatThrownBy(() -> fixture.store.save(fixture.owner, saved("x".repeat(262145), null)))
          .hasMessage("Tool discovery metadata exceeds limit");
      assertThat(fixture.writes).isEmpty();

      var largeDiagnostics =
          new ObjectMapper().createObjectNode().put("modelDigest", "x".repeat(262145));
      fixture.store.save(fixture.owner, saved("new", largeDiagnostics));
      assertThat(fixture.writes).hasSize(1);
      assertThat(fixture.metadata()).doesNotContain("endpointDiagnostics");
      assertThat(fixture.store.load(fixture.owner)).contains(saved("new", null));
    }
  }

  @Test
  void observesRunCancellationInsideTheBusyHandlerWithoutInterrupting() throws Exception {
    verifyCancellationWhileBusy(false);
  }

  @Test
  void observesInterruptionInsideTheBusyHandlerAndPreservesTheFlag() throws Exception {
    verifyCancellationWhileBusy(true);
  }

  private void verifyCancellationWhileBusy(boolean interrupt) throws Exception {
    var requested = new AtomicBoolean();
    var waiting = new CountDownLatch(1);
    var runningStatement = new AtomicBoolean();
    try (var fixture =
        new Fixture(
            5000,
            run -> {
              if (runningStatement.get()) waiting.countDown();
              return requested.get() && run.equals("run");
            })) {
      sql(fixture.lock, "BEGIN IMMEDIATE");
      fixture.beforeExecute = () -> runningStatement.set(true);
      var outcome = new CompletableFuture<Throwable>();
      var interrupted = new AtomicBoolean();
      var worker =
          Thread.ofPlatform()
              .daemon()
              .start(() -> {
                var failure =
                    catchThrowable(() -> fixture.store.save(fixture.owner, saved("new", null)));
                interrupted.set(Thread.currentThread().isInterrupted());
                outcome.complete(failure);
              });
      try {
        assertThat(waiting.await(2, TimeUnit.SECONDS)).isTrue();
        if (interrupt) worker.interrupt();
        else requested.set(true);
        assertThat(outcome.get(2, TimeUnit.SECONDS)).isInstanceOf(CancellationException.class);
        assertThat(interrupted.get()).isEqualTo(interrupt);
        assertThat(fixture.writes).hasSize(1);
        assertThat(fixture.busyTimeout()).isEqualTo(5000);
        assertThat(fixture.count()).isZero();
      } finally {
        worker.interrupt();
        worker.join(Duration.ofSeconds(7));
      }
    }
  }

  @Test
  void boundTransactionUsesAndRestoresTheEffectiveTimeoutOnFailureAndSuccess() throws Exception {
    try (var fixture = new Fixture(5000)) {
      var tx = new TransactionTemplate(new DataSourceTransactionManager(fixture.source));
      fixture.setEffectiveBusyTimeout(47);
      assertThat(fixture.busyTimeout()).isEqualTo(47);
      assertThat(fixture.driverBusyTimeout()).isEqualTo(5000);
      sql(fixture.lock, "BEGIN IMMEDIATE");
      long start = System.nanoTime();

      var failure =
          catchThrowable(() ->
              tx.executeWithoutResult(
                  status -> fixture.store.save(fixture.owner, saved("locked", null))));

      assertThat(FailureDiagnostics.classify(failure).code()).isEqualTo("database_busy");
      assertThat(Duration.ofNanos(System.nanoTime() - start))
          .isBetween(Duration.ofMillis(35), Duration.ofMillis(750));
      assertThat(fixture.writes).hasSize(1);
      assertThat(fixture.busyTimeout()).isEqualTo(47);
      assertThat(fixture.driverBusyTimeout()).isEqualTo(5000);
      sql(fixture.lock, "ROLLBACK");

      tx.executeWithoutResult(status -> {
        var marker = saved("rolled back", null);
        fixture.store.save(fixture.owner, marker);
        assertThat(fixture.store.load(fixture.owner)).contains(marker);
        assertThat(fixture.busyTimeout()).isEqualTo(47);
        status.setRollbackOnly();
      });
      assertThat(fixture.count()).isZero();
      assertThat(fixture.busyTimeout()).isEqualTo(47);
      assertThat(fixture.driverBusyTimeout()).isEqualTo(5000);
    }
  }

  @Test
  void restoresTheOuterConnectionsEffectiveTimeoutWhenInterrupted() throws Exception {
    try (var fixture = new Fixture(5000)) {
      var tx = new TransactionTemplate(new DataSourceTransactionManager(fixture.source));
      fixture.setEffectiveBusyTimeout(47);
      sql(fixture.lock, "BEGIN IMMEDIATE");
      fixture.beforeExecute = () -> Thread.currentThread().interrupt();

      try {
        assertThatThrownBy(() ->
                tx.executeWithoutResult(
                    status -> fixture.store.save(fixture.owner, saved("interrupted", null))))
            .isInstanceOf(CancellationException.class);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
      } finally {
        Thread.interrupted();
      }

      assertThat(fixture.writes).hasSize(1);
      assertThat(fixture.busyTimeout()).isEqualTo(47);
      assertThat(fixture.driverBusyTimeout()).isEqualTo(5000);
      assertThat(fixture.count()).isZero();
    }
  }

  @Test
  void anAlreadyExpiredOuterTransactionSkipsTheUpsertAndIsMarkedForRollback() throws Exception {
    try (var fixture = new Fixture(5000)) {
      var tx = new TransactionTemplate(new DataSourceTransactionManager(fixture.source));
      tx.setTimeout(1);
      var rollbackOnly = new AtomicBoolean();

      assertThatThrownBy(() ->
              tx.executeWithoutResult(status -> {
                fixture.store.save(fixture.owner, saved("before deadline", null));
                try {
                  Thread.sleep(Duration.ofMillis(1200));
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  throw new AssertionError(interrupted);
                }
                try {
                  fixture.store.save(fixture.owner, saved("after deadline", null));
                } catch (TransactionTimedOutException expired) {
                  rollbackOnly.set(status.isRollbackOnly());
                  throw expired;
                }
              }))
          .isInstanceOf(TransactionTimedOutException.class);

      assertThat(rollbackOnly).isTrue();
      assertThat(fixture.writes).hasSize(1);
      assertThat(fixture.count()).isZero();
      assertThat(fixture.busyTimeout()).isEqualTo(5000);
    }
  }

  @Test
  void theOuterTransactionDeadlineAlsoBoundsTheDriverWait() throws Exception {
    try (var fixture = new Fixture(5000)) {
      var tx = new TransactionTemplate(new DataSourceTransactionManager(fixture.source));
      tx.setTimeout(1);
      sql(fixture.lock, "BEGIN IMMEDIATE");
      long start = System.nanoTime();

      var failure =
          catchThrowable(() ->
              tx.executeWithoutResult(
                  status -> fixture.store.save(fixture.owner, saved("locked", null))));

      assertThat(failure).isInstanceOf(TransactionTimedOutException.class);
      assertThat(Duration.ofNanos(System.nanoTime() - start))
          .isBetween(Duration.ofMillis(850), Duration.ofSeconds(3));
      assertThat(fixture.writes).hasSize(1);
      assertThat(fixture.busyTimeout()).isEqualTo(5000);
      assertThat(fixture.count()).isZero();
    }
  }

  private static ToolDiscoveryStore.Saved saved(
      String value, com.fasterxml.jackson.databind.JsonNode diagnostics) {
    return new ToolDiscoveryStore.Saved(
        new RunToolAvailability.Saved(Map.of("calendar", 1L), 1, 1),
        Map.of("now", value),
        "endpoint",
        Map.of(),
        Set.of(),
        Map.of(),
        diagnostics);
  }

  private static void sql(Connection connection, String sql) throws SQLException {
    try (var statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  @FunctionalInterface
  private interface SqlAction {
    void run() throws SQLException;
  }

  private record Write(String sql, List<String> values) {}

  private final class Fixture implements AutoCloseable {
    final AgentRunContext owner = new AgentRunContext("run", "session", dir, "project");
    final Connection lock;
    final SingleConnectionDataSource source;
    final ToolDiscoveryStore store;
    final List<Write> writes = new ArrayList<>();
    SqlAction onBusy = () -> {};
    Runnable beforeExecute = () -> {};

    Fixture(int busyTimeout) throws SQLException {
      this(busyTimeout, run -> false);
    }

    Fixture(int busyTimeout, RunCancellationStatus cancellation) throws SQLException {
      var config = new SQLiteConfig();
      config.setBusyTimeout(busyTimeout);
      var sqlite = new SQLiteDataSource(config);
      sqlite.setUrl("jdbc:sqlite:" + dir.resolve("test.db"));
      var connection = sqlite.getConnection();
      lock = sqlite.getConnection();
      var observed =
          proxy(
              Connection.class,
              (self, method, args) -> {
                var result = invoke(connection, method, args);
                if (method.getName().equals("prepareStatement")
                    && args[0] instanceof String query
                    && query.startsWith("INSERT INTO tool_discovery_runs")) {
                  return observedStatement(query, (PreparedStatement) result);
                }
                return result;
              });
      source = new SingleConnectionDataSource(observed, true);
      var beans = new DefaultListableBeanFactory();
      store =
          new ToolDiscoveryStore(
              source,
              beans.getBeanProvider(ReviewCoverageLedger.class),
              beans.getBeanProvider(DurableTaskStore.class),
              cancellation);
    }

    private PreparedStatement observedStatement(String query, PreparedStatement statement) {
      var values = new String[5];
      return proxy(
          PreparedStatement.class,
          (self, method, args) -> {
            if ("setString".equals(method.getName())) values[(int) args[0] - 1] = (String) args[1];
            if (!"executeUpdate".equals(method.getName())) return invoke(statement, method, args);
            writes.add(new Write(query, new ArrayList<>(Arrays.asList(values))));
            beforeExecute.run();
            try {
              return invoke(statement, method, args);
            } catch (SQLiteException busy) {
              if (ToolDiscoverySave.isTransientBusy(busy)) onBusy.run();
              throw busy;
            }
          });
    }

    int count() {
      return JdbcClient.create(source)
          .sql("SELECT count(*) FROM tool_discovery_runs")
          .query(Integer.class)
          .single();
    }

    String metadata() {
      return JdbcClient.create(source)
          .sql("SELECT metadata FROM tool_discovery_runs")
          .query(String.class)
          .single();
    }

    void setEffectiveBusyTimeout(int milliseconds) throws SQLException {
      try (var connection = source.getConnection()) {
        sql(connection, "PRAGMA busy_timeout=" + milliseconds);
      }
    }

    int driverBusyTimeout() throws SQLException {
      try (var connection = source.getConnection()) {
        return connection.unwrap(SQLiteConnection.class).getBusyTimeout();
      }
    }

    int busyTimeout() {
      return JdbcClient.create(source).sql("PRAGMA busy_timeout").query(Integer.class).single();
    }

    @Override
    public void close() throws SQLException {
      try {
        lock.close();
      } finally {
        source.destroy();
      }
    }
  }

  private static <T> T proxy(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
  }

  private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
    try {
      return method.invoke(target, args);
    } catch (InvocationTargetException wrapped) {
      throw wrapped.getCause();
    }
  }
}
