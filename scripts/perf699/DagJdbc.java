package dev.mikoto2000.rei.perf699;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import org.sqlite.SQLiteException;

/** JDBC delegation for the three synthetic paths. Records driver calls and observed BUSY/LOCKED. */
public final class DagJdbc {
  private DagJdbc() {}

  public static Connection open(String url) throws SQLException {
    String medium = medium(url);
    boolean trace = DagTrace.detailed();
    long start = trace ? DagTrace.start() : 0;
    var connection = DriverManager.getConnection(url);
    if (!trace) return connection;
    DagTrace.mark(medium + ".jdbc.connect", null, start, DagTrace.start(), 1, "ok");
    return wrap(Connection.class, connection, medium, null);
  }

  public static Connection fixture(Connection connection, String medium) {
    // Spring can retain the connection for a whole transaction. Wrap at acquisition.
    return DagTrace.detailed() ? wrap(Connection.class, connection, medium, null) : connection;
  }

  private static String medium(String url) {
    if (url.matches("jdbc:sqlite:file:.*[/]storage\\.db\\?mode=r[ow]")) return "S";
    throw new IllegalArgumentException("Unexpected synthetic storage URL");
  }

  private static <T> T wrap(Class<T> type, T delegate, String medium, String sql) {
    return type.cast(Proxy.newProxyInstance(DagJdbc.class.getClassLoader(), new Class<?>[]{type},
        (proxy, method, args) -> invoke(type, delegate, method, args, medium, sql)));
  }

  private static Object invoke(Class<?> type, Object delegate, Method method, Object[] args,
                               String medium, String sql) throws Throwable {
    String name = method.getName();
    boolean trace = DagTrace.detailed();
    String phase = trace ? phase(type, name, args, sql) : null;
    long start = phase == null ? 0 : DagTrace.start();
    Object value;
    try {
      value = method.invoke(delegate, args);
    } catch (InvocationTargetException wrapped) {
      var cause = wrapped.getCause();
      if (phase != null) {
        String outcome = "error";
        if (cause instanceof SQLiteException sqlite) {
          int code = sqlite.getResultCode().code & 255;
          if (code == 5) outcome = "busy";
          if (code == 6) outcome = "locked";
        }
        DagTrace.mark(medium + ".jdbc." + phase, null, start, DagTrace.start(), 0, outcome);
      }
      throw cause;
    }
    if (phase != null && (!name.equals("next") || Boolean.TRUE.equals(value)))
      DagTrace.mark(medium + ".jdbc." + phase, null, start, DagTrace.start(), 1, "ok");
    // Preserve unwrapping and JDBC resources outside the four standard interfaces we observe.
    if (value != null && name.equals("unwrap")) return value;
    if (value == null) return null;
    var returned = method.getReturnType();
    if (returned == CallableStatement.class)
      return wrap(CallableStatement.class, (CallableStatement) value, medium, argument(args, sql));
    if (returned == PreparedStatement.class)
      return wrap(PreparedStatement.class, (PreparedStatement) value, medium, argument(args, sql));
    if (returned == Statement.class) return wrap(Statement.class, (Statement) value, medium, sql);
    if (returned == ResultSet.class) return wrap(ResultSet.class, (ResultSet) value, medium, sql);
    return value;
  }

  private static String argument(Object[] args, String fallback) {
    return args != null && args.length > 0 && args[0] instanceof String text ? text : fallback;
  }

  private static String phase(Class<?> type, String name, Object[] args, String sql) {
    if (type == Connection.class) {
      if (name.equals("setAutoCommit"))
        return Boolean.FALSE.equals(args[0]) ? "begin" : "endAutoCommit";
      return switch (name) {
        case "commit", "rollback", "close" -> name;
        default -> null;
      };
    }
    if (type == ResultSet.class) return name.equals("next") ? "row" : null;
    if (name.equals("executeBatch") || name.equals("executeLargeBatch")) return "batch";
    if (!name.startsWith("execute")) return null;
    String text = argument(args, sql);
    if (text == null) return "other";
    String verb = text.stripLeading().split("\\s+", 2)[0].toUpperCase(Locale.ROOT);
    return switch (verb) {
      case "SELECT", "EXPLAIN" -> "select";
      case "INSERT", "DELETE", "UPDATE", "REPLACE", "CREATE", "DROP", "ALTER" -> "mutation";
      case "PRAGMA" -> "pragma";
      case "BEGIN" -> "begin";
      case "COMMIT", "END" -> "commit";
      case "ROLLBACK" -> "rollback";
      default -> name.equals("executeQuery") ? "select" : "other";
    };
  }
}
