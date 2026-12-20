package dev.mikoto2000.rei;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mikoto2000.rei.core.TypeScriptParserMode;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

/** 外部設定Loadingの結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("integration")
class ExternalConfigLoadingTest {

  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path tempDir;

  /** れいの起動で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  @DisabledIfSystemProperty(named = "os.arch", matches = "(?i)aarch64|arm64")
  void externalApplicationYamlOverridesClasspathDefaults() throws Exception {
    Path configFile = tempDir.resolve("application.yaml");
    Files.createDirectories(configFile.getParent());
    Files.writeString(
        configFile,
        """
        rei:
          web-search:
            enabled: false
          repository-map:
            typescript-parser: tree-sitter-ng
        """);

    SpringApplication application = new SpringApplication(TestConfiguration.class);
    application.setDefaultProperties(ExternalConfigSupport.defaultProperties(tempDir));

    try (ConfigurableApplicationContext context =
        application.run(
            "--spring.main.web-application-type=none",
            "--rei.data-dir=" + tempDir,
            "--logging.file.name=target/test-external-config.log")) {
      assertEquals("false", context.getEnvironment().getProperty("rei.web-search.enabled"));
      assertEquals(
          TypeScriptParserMode.TREE_SITTER_NG, context.getBean(TypeScriptParserMode.class));
    }
  }

  @Test
  @DisabledIfSystemProperty(named = "os.arch", matches = "(?i)aarch64|arm64")
  void omittedSettingUsesLegacyBeforeAndAfterOptIn() throws Exception {
    Path configFile = tempDir.resolve("application.yaml");
    assertEquals(TypeScriptParserMode.LEGACY, startAndReadParserMode());

    Files.writeString(
        configFile,
        """
        rei:
          repository-map:
            typescript-parser: tree-sitter-ng
        """);
    assertEquals(TypeScriptParserMode.TREE_SITTER_NG, startAndReadParserMode());

    Files.writeString(configFile, "{}\n");
    assertEquals(TypeScriptParserMode.LEGACY, startAndReadParserMode());
  }

  @ParameterizedTest
  @ValueSource(strings = {"aarch64", "arm64"})
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void arm64StartupRejectsOnlyExplicitTreeSitter(String architecture) throws Exception {
    var originalArchitecture = System.getProperty("os.arch");
    try {
      System.setProperty("os.arch", architecture);
      Path configFile = tempDir.resolve("application.yaml");
      assertEquals(TypeScriptParserMode.LEGACY, startAndReadParserMode());

      Files.writeString(configFile, "rei:\n  repository-map:\n    typescript-parser: legacy\n");
      assertEquals(TypeScriptParserMode.LEGACY, startAndReadParserMode());

      Files.writeString(
          configFile, "rei:\n  repository-map:\n    typescript-parser: tree-sitter-ng\n");
      assertThatThrownBy(this::startAndReadParserMode)
          .hasRootCauseInstanceOf(IllegalArgumentException.class)
          .hasRootCauseMessage(
              "tree-sitter-ng is outside the V1 support scope on ARM64. "
                  + "Remove rei.repository-map.typescript-parser or set it to legacy, "
                  + "clear any REI_REPOSITORY_MAP_TYPESCRIPT_PARSER override, and restart the Backend.");

      Files.writeString(configFile, "{}\n");
      assertEquals(TypeScriptParserMode.LEGACY, startAndReadParserMode());
    } finally {
      if (originalArchitecture == null) System.clearProperty("os.arch");
      else System.setProperty("os.arch", originalArchitecture);
    }
  }

  private TypeScriptParserMode startAndReadParserMode() {
    SpringApplication application = new SpringApplication(TestConfiguration.class);
    application.setDefaultProperties(ExternalConfigSupport.defaultProperties(tempDir));
    try (var context =
        application.run(
            "--spring.main.web-application-type=none",
            "--rei.data-dir=" + tempDir,
            "--logging.file.name=target/test-external-config.log")) {
      return context.getBean(TypeScriptParserMode.class);
    }
  }

  @Test
  void badTypeScriptParserPreventsBackendContextStartup() throws Exception {
    Files.writeString(
        tempDir.resolve("application.yaml"),
        """
        rei:
          repository-map:
            typescript-parser: unsupported
        """);
    SpringApplication application = new SpringApplication(TestConfiguration.class);
    application.setDefaultProperties(ExternalConfigSupport.defaultProperties(tempDir));
    assertThatThrownBy(() ->
            application
                .run(
                    "--spring.main.web-application-type=none",
                    "--logging.file.name=target/test-invalid-typescript-parser.log")
                .close())
        .hasRootCauseMessage(
            "rei.repository-map.typescript-parser must be tree-sitter-ng or legacy");
  }

  /** 検証対象に必要な依存先と設定を組み立てるテスト用構成。 */
  @Configuration
  @org.springframework.context.annotation.Import(dev.mikoto2000.rei.core.RepositoryMapService.class)
  static class TestConfiguration {}
}
