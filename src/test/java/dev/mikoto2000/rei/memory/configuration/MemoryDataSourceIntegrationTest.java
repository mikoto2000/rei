package dev.mikoto2000.rei.memory.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/** 記憶データ取得元外部連携の結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("integration")
class MemoryDataSourceIntegrationTest {

  /** 作成したデータベースを後続の接続が WAL モードで開くことを確認する。 */
  @Test
  void dataSourceCreatesDatabaseFileInWalMode() throws Exception {
    DataSource dataSource = new MemoryDataSourceConfiguration().memoryConsolidationDataSource();
    try (var connection = dataSource.getConnection();
        var statement = connection.createStatement();
        var mode = statement.executeQuery("PRAGMA journal_mode")) {
      assertTrue(mode.next());
      assertEquals("wal", mode.getString(1));
    }
    // global path を使う設計なので existence のみ確認
    assertTrue(
        Files.exists(dev.mikoto2000.rei.core.datasource.ReiPaths.memoryConsolidationDbPath()));
  }
}
