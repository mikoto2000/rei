package dev.mikoto2000.rei.memory.configuration;

import dev.mikoto2000.rei.core.datasource.ReiPaths;
import java.io.IOException;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.sqlite.SQLiteDataSource;

/** 記憶データ取得元の構成要素を接続し、設定に従って利用できるようにする。 */
@Configuration
@EnableConfigurationProperties(MemoryProperties.class)
public class MemoryDataSourceConfiguration {

  /** 長期記憶の準備で用いる記憶統合データ取得元を返す。 */
  @Bean
  @Qualifier("memoryConsolidationDataSource")
  public DataSource memoryConsolidationDataSource() throws IOException {
    var path = ReiPaths.memoryConsolidationDbPath();
    ReiPaths.ensureParentDirectoryExists(path);
    var config = new org.sqlite.SQLiteConfig();
    config.setBusyTimeout(5000);
    SQLiteDataSource dataSource = new SQLiteDataSource(config);
    dataSource.setUrl("jdbc:sqlite:" + path);
    // WAL persists in the database. Set it before other beans open their connections.
    try (var connection = dataSource.getConnection();
        var statement = connection.createStatement();
        var mode = statement.executeQuery("PRAGMA journal_mode=WAL")) {
      if (!mode.next() || !"wal".equalsIgnoreCase(mode.getString(1))) {
        throw new IOException("Cannot enable WAL for " + path);
      }
    } catch (SQLException failure) {
      throw new IOException("Cannot enable WAL for " + path, failure);
    }
    return dataSource;
  }
}
