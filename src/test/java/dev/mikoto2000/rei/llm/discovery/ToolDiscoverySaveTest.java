package dev.mikoto2000.rei.llm.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteErrorCode;
import org.sqlite.SQLiteException;

class ToolDiscoverySaveTest {
  @Test
  void classifiesOnlyTransientBusyFromTheWrappedSqliteResultCode() {
    assertThat(SQLiteErrorCode.values())
        .filteredOn(code -> ToolDiscoverySave.isTransientBusy(wrapped(code)))
        .containsExactlyInAnyOrder(
            SQLiteErrorCode.SQLITE_BUSY,
            SQLiteErrorCode.SQLITE_BUSY_RECOVERY,
            SQLiteErrorCode.SQLITE_BUSY_TIMEOUT);
    var constraint = wrapped(SQLiteErrorCode.SQLITE_CONSTRAINT);
    constraint.addSuppressed(wrapped(SQLiteErrorCode.SQLITE_BUSY));
    assertThat(ToolDiscoverySave.isTransientBusy(constraint)).isFalse();
  }

  @Test
  void anExpiredBudgetPreventsEvenTheFirstAttempt() {
    var source = mock(DataSource.class);
    var writer = new ToolDiscoverySave(source, new JdbcTemplate(source));
    assertThatThrownBy(() -> writer.write(List.of(), System.nanoTime(), () -> {}, () -> false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Tool discovery save deadline exceeded before UPSERT");
    verifyNoInteractions(source);
  }

  private static UncategorizedSQLException wrapped(SQLiteErrorCode code) {
    return new UncategorizedSQLException(
        "Tool discovery save", "UPSERT", new SQLiteException("database is locked", code));
  }
}
