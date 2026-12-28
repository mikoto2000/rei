package dev.mikoto2000.rei.llm.discovery;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.sqlite.SQLiteException;

/** Injects a real competing writer immediately before the next discovery UPSERT. */
final class ToolDiscoveryShellSaveCollision implements BeanPostProcessor, AutoCloseable {
  private final AtomicReference<Lock> selected = new AtomicReference<>();
  private DataSource realSource;

  @Override
  public Object postProcessAfterInitialization(Object bean, String name) {
    if (!name.equals("memoryConsolidationDataSource")) return bean;
    realSource = (DataSource) bean;
    return new DelegatingDataSource(realSource) {
      @Override
      public Connection getConnection() throws SQLException {
        var connection = super.getConnection();
        var target = selected.get();
        if (target == null) return connection;
        return proxy(
            Connection.class,
            (self, method, args) -> {
              var result = invoke(connection, method, args);
              if ("prepareStatement".equals(method.getName())
                  && args[0] instanceof String query
                  && query.startsWith("INSERT INTO tool_discovery_runs")) {
                return target.intercept((PreparedStatement) result);
              }
              return result;
            });
      }
    };
  }

  Lock newLock(int busyFailures) {
    return new Lock(busyFailures);
  }

  final class Lock {
    private final int releaseAfter;
    private Connection writer;
    private int failures;

    private Lock(int releaseAfter) {
      this.releaseAfter = releaseAfter;
    }

    void arm() {
      if (!selected.compareAndSet(null, this))
        throw new IllegalStateException("Lock already armed");
    }

    synchronized int failures() {
      return failures;
    }

    private synchronized void acquire() throws SQLException {
      if (writer != null) return;
      writer = realSource.getConnection();
      try (var statement = writer.createStatement()) {
        statement.execute("BEGIN IMMEDIATE");
      }
    }

    private synchronized void failed() throws SQLException {
      if (++failures == releaseAfter) release();
    }

    private synchronized void release() throws SQLException {
      if (writer != null) {
        writer.close();
        writer = null;
      }
      selected.compareAndSet(this, null);
    }

    private PreparedStatement intercept(PreparedStatement statement) {
      return proxy(
          PreparedStatement.class,
          (self, method, args) -> {
            if (!"executeUpdate".equals(method.getName())) return invoke(statement, method, args);
            acquire();
            try {
              return invoke(statement, method, args);
            } catch (SQLiteException failure) {
              if (ToolDiscoverySave.isTransientBusy(failure)) failed();
              throw failure;
            }
          });
    }
  }

  @Override
  public void close() throws SQLException {
    var lock = selected.get();
    if (lock != null) lock.release();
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
