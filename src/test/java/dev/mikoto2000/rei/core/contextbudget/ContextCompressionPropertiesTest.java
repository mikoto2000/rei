package dev.mikoto2000.rei.core.contextbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/** 文脈圧縮設定の結果と状態の契約を検証するテスト。 */
class ContextCompressionPropertiesTest {
  @TestConfiguration(proxyBeanMethods = false)
  @EnableConfigurationProperties(ContextCompressionProperties.class)
  static class BudgetConfiguration {}

  @Test
  void packagedConfigurationUsesJavaBudgetDefaults() {
    var properties = configuredBudget(Map.of());
    assertThat(properties.isEnabled()).isTrue();
    assertThat(properties.getModelContextLimit()).isEqualTo(1_000_000);
    assertThat(properties.getThreshold()).isEqualTo(900_000);
    assertThat(properties.getHardLimit()).isEqualTo(950_000);
    properties.validate();
  }

  @Test
  void legacyAliasesPreserveSpringOverridePrecedence(@TempDir Path dir) throws IOException {
    var aliases =
        Map.<String, Object>of(
            "REI_CONTEXT_MODEL_LIMIT", "850000",
            "REI_CONTEXT_COMPRESSION_THRESHOLD", "120000",
            "REI_CONTEXT_HARD_LIMIT", "160000");
    var properties = configuredBudget(aliases);
    assertThat(properties.getModelContextLimit()).isEqualTo(850_000);
    assertThat(properties.getThreshold()).isEqualTo(120_000);
    assertThat(properties.getHardLimit()).isEqualTo(160_000);
    properties.validate();

    var external =
        Files.writeString(
            dir.resolve("application.yaml"),
            """
            rei:
              context-compression:
                model-context-limit: 800000
                threshold: 110000
                hard-limit: 150000
                model-context-limits:
                  small: 32768
            """);
    properties =
        configuredBudget(aliases, "--spring.config.additional-location=" + external.toUri());
    assertThat(properties.contextLimit("other")).isEqualTo(800_000);
    assertThat(properties.contextLimit("small")).isEqualTo(32_768);
    // Spring already binds this legacy name directly at system environment priority.
    assertThat(properties.getThreshold()).isEqualTo(120_000);
    assertThat(properties.getHardLimit()).isEqualTo(150_000);
    properties.validate();

    properties =
        configuredBudget(
            aliases,
            "--spring.config.additional-location=" + external.toUri(),
            "--rei.context-compression.threshold=100000");
    assertThat(properties.getThreshold()).isEqualTo(100_000);
    properties.validate();
  }

  private ContextCompressionProperties configuredBudget(
      Map<String, Object> variables, String... args) {
    var environment = new StandardEnvironment();
    var sourceName = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
    environment
        .getPropertySources()
        .replace(sourceName, new SystemEnvironmentPropertySource(sourceName, variables));
    try (var context =
        new SpringApplicationBuilder(BudgetConfiguration.class)
            .environment(environment)
            .web(WebApplicationType.NONE)
            .properties("spring.config.location=classpath:/application.yaml")
            .logStartupInfo(false)
            .run(args)) {
      return context.getBean(ContextCompressionProperties.class);
    }
  }

  @Test
  void absentThinkingOverridePreservesProviderDefault() {
    assertThat(new ContextCompressionProperties().getSummaryEnableThinking()).isNull();
    var properties =
        new Binder(
                new MapConfigurationPropertySource(
                    java.util.Map.of("rei.context-compression.summary-input-tokens", "24000")))
            .bind("rei.context-compression", Bindable.of(ContextCompressionProperties.class))
            .orElseThrow(() -> new IllegalStateException("Missing compression properties"));
    assertThat(properties.getSummaryEnableThinking()).isNull();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void bindsExplicitSummaryThinkingOverride(boolean thinking) {
    var properties =
        new Binder(
                new MapConfigurationPropertySource(
                    java.util.Map.of(
                        "rei.context-compression.summary-enable-thinking",
                        Boolean.toString(thinking))))
            .bind("rei.context-compression", Bindable.of(ContextCompressionProperties.class))
            .orElseThrow(() -> new IllegalStateException("Missing compression properties"));
    assertThat(properties.getSummaryEnableThinking()).isEqualTo(thinking);
    properties.validate();
  }

  @Test
  void validatesGenerationReserveWithoutIntegerOverflow() {
    var properties = new ContextCompressionProperties();
    assertThat(properties.getSummaryGenerationReserve()).isEqualTo(8192);
    properties.setSummaryGenerationReserve(0);
    properties.validate();
    properties.setSummaryGenerationReserve(-1);
    assertThatThrownBy(properties::validate).isInstanceOf(IllegalArgumentException.class);
    properties.setSummaryGenerationReserve(Integer.MAX_VALUE);
    assertThatThrownBy(properties::validate).isInstanceOf(IllegalArgumentException.class);
  }

  /** 既定値終点二つ分数およびについて、境界条件を受け付けられることを確認する。 */
  @Test
  void defaultsToTwoMinutesAndAcceptsBoundaries() {
    var properties = new ContextCompressionProperties();
    assertThat(properties.getRetryCooldownSeconds()).isEqualTo(120);
    properties.validate();
    properties.setRetryCooldownSeconds(1);
    properties.validate();
    properties.setRetryCooldownSeconds(3600);
    properties.validate();
  }

  /** 上限のないを受け付けないことを確認する。 */
  @Test
  void rejectsUnboundedOrDisabledRetryCooldowns() {
    var properties = new ContextCompressionProperties();
    for (int seconds : new int[] {-1, 0, 3601}) {
      properties.setRetryCooldownSeconds(seconds);
      assertThatThrownBy(properties::validate)
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("rei.context-compression.retry-cooldown-seconds", "1", "3600");
    }
  }
}
