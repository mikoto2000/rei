package dev.mikoto2000.rei.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

/** 外部設定ファイルサービスの結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("integration")
class ExternalConfigFileServiceTest {

  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path tempDir;

  /** 設定ファイルパスについて、外部アプリケーションYAML形式の内容場所を利用することを確認する。 */
  @Test
  void configFilePathUsesExternalApplicationYamlLocation() {
    ExternalConfigFileService service = new ExternalConfigFileService(tempDir);

    assertEquals(tempDir.resolve("application.yaml"), service.configFilePath());
  }

  /** 追加システムへの指示ファイルパスについて、外部アプリケーションYAML形式の内容ディレクトリを利用することを確認する。 */
  @Test
  void additionalSystemPromptFilePathUsesExternalApplicationYamlDirectory() {
    ExternalConfigFileService service = new ExternalConfigFileService(tempDir);

    assertEquals(
        tempDir.resolve("additional-system-prompt.md"), service.additionalSystemPromptFilePath());
  }

  /** 初期化について、雛形を作成することを確認する。 */
  @Test
  void initializeCreatesTemplateWhenFileDoesNotExist() throws Exception {
    ExternalConfigFileService service = new ExternalConfigFileService(tempDir);

    Path created = service.initializeConfigFile(false);

    assertEquals(service.configFilePath(), created);
    assertTrue(Files.exists(created));
    assertTrue(Files.exists(service.additionalSystemPromptFilePath()));
    String content = Files.readString(created);
    assertTrue(content.contains("page-target-tokens: ${REI_RESULT_PAGE_TARGET:8000}"));
    assertTrue(content.contains("page-max-tokens: ${REI_RESULT_PAGE_MAX:16000}"));
    assertTrue(content.contains("bulk-max-tokens: ${REI_RESULT_BULK_MAX:64000}"));
    assertTrue(content.contains("enabled: ${REI_ATTENTION_DELIVERY_ENABLED:false}"));
    assertTrue(
        content.contains("retry-cooldown-seconds: ${REI_CONTEXT_RETRY_COOLDOWN_SECONDS:120}"));
    assertTrue(content.contains("timeout: ${REI_CHATGPT_PLAN_EXECUTION_TIMEOUT:10m}"));
    assertTrue(content.contains("automatic: ${REI_ATTENTION_DELIVERY_AUTOMATIC:false}"));
    assertTrue(
        content.contains(
            "max-transient-model-retries: ${REI_SUBAGENTS_MAX_TRANSIENT_MODEL_RETRIES:0}"));
    assertTrue(
        content.contains("typescript-parser: ${REI_REPOSITORY_MAP_TYPESCRIPT_PARSER:legacy}"));
    assertTrue(content.contains("spring:"));
    assertTrue(content.contains("rei:"));
    assertTrue(content.contains("max-llm-calls: ${REI_MEMORY_SLEEP_MAX_LLM_CALLS:0}"));
    assertTrue(content.contains("max-llm-calls: ${REI_MEMORY_CONSOLIDATION_MAX_LLM_CALLS:0}"));
    assertTrue(
        content.contains("max-total-tokens: ${REI_MEMORY_CONSOLIDATION_MAX_TOTAL_TOKENS:0}"));
    assertTrue(content.contains("max-total-tokens: ${REI_MEMORY_SLEEP_MAX_TOTAL_TOKENS:0}"));
    assertTrue(
        content.contains(
            "max-llm-calls-per-project: ${REI_MEMORY_SLEEP_MAX_LLM_CALLS_PER_PROJECT:0}"));
    assertTrue(
        content.contains(
            "max-total-tokens-per-project: ${REI_MEMORY_SLEEP_MAX_TOTAL_TOKENS_PER_PROJECT:0}"));
    assertTrue(content.contains("skills:"));
    assertTrue(content.contains("on-session-end: ${REI_MEMORY_AUTO_SLEEP_ON_SESSION_END:false}"));
    assertTrue(content.contains("on-shutdown: ${REI_MEMORY_AUTO_SLEEP_ON_SHUTDOWN:false}"));
    assertTrue(
        content.contains("standalone-max-llm-calls: ${REI_SUBAGENTS_STANDALONE_MAX_LLM_CALLS:0}"));
    assertTrue(
        content.contains(
            "standalone-max-total-tokens: ${REI_SUBAGENTS_STANDALONE_MAX_TOTAL_TOKENS:0}"));
    assertTrue(content.contains("${rei.data-dir}/skills"));
    assertTrue(
        content.contains("inherit-run-model-budget: ${REI_RERANK_INHERIT_RUN_MODEL_BUDGET:false}"));
    assertTrue(
        content.contains(
            "inherit-run-model-budget: ${REI_EMBEDDING_INHERIT_RUN_MODEL_BUDGET:false}"));
    assertTrue(
        content.contains("inherit-run-model-budget: ${REI_CODEX_INHERIT_RUN_MODEL_BUDGET:false}"));
    assertTrue(
        content.contains("parallel-review-enabled: ${REI_CODEX_PARALLEL_REVIEW_ENABLED:false}"));
    assertTrue(
        content.contains("parallel-review-timeout: ${REI_CODEX_PARALLEL_REVIEW_TIMEOUT:120s}"));
    assertTrue(content.contains("enabled: ${REI_CLAUDE_ENABLED:false}"));
    assertTrue(content.contains("command: ${REI_CLAUDE_COMMAND:claude}"));
    assertTrue(
        content.contains(
            "standalone-summary-max-llm-calls: ${REI_CONTEXT_STANDALONE_SUMMARY_MAX_LLM_CALLS:0}"));
    assertTrue(
        content.contains(
            "standalone-summary-max-total-tokens: ${REI_CONTEXT_STANDALONE_SUMMARY_MAX_TOTAL_TOKENS:0}"));
    assertTrue(content.contains("max-selected: 3"));
    assertTrue(
        content.contains(
            "persistent-index-enabled: ${REI_SKILLS_SEMANTIC_PERSISTENT_INDEX_ENABLED:false}"));
    assertTrue(content.contains("index-namespace: ${REI_SKILLS_SEMANTIC_INDEX_NAMESPACE:}"));
    assertTrue(content.contains("REI_OPENAI_BASE_URL"));
    assertTrue(content.contains("base-url: ${REI_OPENAI_EMBEDDING_BASE_URL:}"));
    assertTrue(content.contains("api-key: ${REI_OPENAI_EMBEDDING_API_KEY:}"));
    assertTrue(content.contains("embeddings-path: ${REI_OPENAI_EMBEDDING_PATH:/v1/embeddings}"));
    assertTrue(content.contains("enabled: ${REI_RERANK_ENABLED:true}"));
    assertTrue(content.contains("base-url: ${REI_RERANK_BASE_URL:}"));
    assertTrue(content.contains("api-key: ${REI_RERANK_API_KEY:}"));
    assertTrue(content.contains("model: ${REI_RERANK_MODEL:}"));
    assertTrue(content.contains("path: ${REI_RERANK_PATH:/v1/rerank}"));
    assertTrue(content.contains("llm:"));
    assertTrue(content.contains("REI_LLM_MAX_OUTPUT_TOKENS"));
    assertTrue(content.contains("max-output-tokens: ${REI_LLM_MAX_OUTPUT_TOKENS:8192}"));
    assertTrue(content.contains("REI_LLM_OUTPUT_LIMIT_MAX_REPLANS_PER_GOAL"));
    assertTrue(
        content.contains(
            "max-total-tokens-per-goal: ${REI_LLM_OUTPUT_LIMIT_MAX_TOTAL_TOKENS_PER_GOAL:0}"));
    assertTrue(content.contains("REI_LLM_OUTPUT_LIMIT_MAX_SUBGOALS_PER_REPLAN"));
    assertTrue(content.contains("REI_LLM_OUTPUT_LIMIT_MAX_LLM_CALLS_PER_RUN"));
    assertTrue(
        content.contains(
            "max-tool-argument-corrections-per-run: ${REI_LLM_OUTPUT_LIMIT_MAX_TOOL_ARGUMENT_CORRECTIONS_PER_RUN:10}"));
    assertTrue(content.contains("REI_LLM_OUTPUT_LIMIT_MAX_TOTAL_TOKENS_PER_RUN:0"));
    assertTrue(content.contains("REI_LLM_CHAT_BASE_URL"));
    assertTrue(content.contains("REI_LLM_SEARCH_BASE_URL"));
    assertTrue(content.contains("REI_LLM_BLUESKY_REPLY_BASE_URL"));
    assertTrue(content.contains("REI_LLM_AGENT_SKILLS_BASE_URL"));
    assertTrue(content.contains("REI_LLM_OUTPUT_LIMIT_PLANNER_BASE_URL"));
    assertTrue(content.contains("REI_LLM_IMAGE_GENERATION_BASE_URL"));
    assertTrue(content.contains("REI_LLM_IMAGE_PROMPT_BASE_URL"));
    assertTrue(content.contains("image:"));
    assertTrue(content.contains("REI_IMAGE_OUTPUT_DIRECTORY"));
    assertTrue(content.contains("REI_IMAGE_SIZE"));
    assertTrue(content.contains("REI_IMAGE_RESPONSE_FORMAT"));
    assertTrue(content.contains("REI_IMAGE_TIMEOUT_SECONDS"));
    assertTrue(content.contains("REI_IMAGE_PROMPT_ENHANCEMENT_ENABLED"));
    assertTrue(content.contains("feed:"));
    assertTrue(content.contains("REI_FEED_CRON"));
    assertTrue(content.contains("0 0 4 * * *"));
    assertTrue(content.contains("notification-enabled: false"));
    assertTrue(content.contains("REI_INTEREST_NOTIFICATION_CRON"));
    assertTrue(content.contains("0 0 12 * * *"));
    assertTrue(content.contains("bluesky:"));
    assertTrue(content.contains("REI_BLUESKY_TIMEOUT_SECONDS"));
    assertTrue(content.contains("reply:"));
    assertTrue(content.contains("REI_BLUESKY_REPLY_CHECK_INTERVAL_SECONDS"));
    assertTrue(content.contains("REI_BLUESKY_REPLY_GENERATION_TIMEOUT_SECONDS"));
    assertTrue(content.contains("alice.bsky.social"));
    String additionalSystemPrompt = Files.readString(service.additionalSystemPromptFilePath());
    assertTrue(additionalSystemPrompt.contains("Markdown で直接記述"));
  }

  /** 設定の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void templateIncludesAllEnabledSettingsExceptWeb() {
    ExternalConfigFileService service = new ExternalConfigFileService(tempDir);
    Properties template = loadYaml(new FileSystemResource(service.initializeConfigFile(false)));
    Properties defaults = loadYaml(new ClassPathResource("application.yaml"));
    Set<String> expected = enabledKeys(defaults);
    // These settings are declared in Java rather than the bundled application.yaml.
    Set<String> javaSettings =
        Set.of(
            "rei.computer-use.enabled",
            "rei.computer-use.diagnostics.enabled",
            "rei.sound-notification.enabled",
            "rei.activity.enabled",
            "rei.activity.behavior.enabled");
    expected.addAll(javaSettings);
    var detectionSettings =
        Map.of(
            "rei.activity.detection.evidence-enabled",
            true,
            "rei.activity.detection.vision-enabled",
            true,
            "rei.activity.detection.fallback-enabled",
            true,
            "rei.activity.detection.background-full-screen-enabled",
            false);
    expected.addAll(detectionSettings.keySet());
    detectionSettings.forEach((key, value) -> assertEquals(value, template.get(key), key));
    var coachingSettings =
        Map.of(
            "rei.activity.coaching.automatic-enabled",
            false,
            "rei.activity.coaching.weekly-enabled",
            true,
            "rei.activity.coaching.monthly-enabled",
            true);
    expected.addAll(coachingSettings.keySet());
    coachingSettings.forEach((key, value) -> assertEquals(value, template.get(key), key));
    assertEquals(3600, template.get("rei.activity.coaching.check-interval-seconds"));
    for (String feature :
        List.of("unknown-registry", "entertainment-registry", "rule-suggestion", "diagnostics")) {
      String key = "rei.activity.classification." + feature + ".enabled";
      expected.add(key);
      assertEquals(true, template.get(key), key);
    }
    for (String key : List.of("rei.tool-permission.enabled", "rei.mcp-server.token")) {
      assertEquals(defaults.get(key), template.get(key), key);
    }
    expected.remove("rei.web.enabled");

    assertEquals(expected, enabledKeys(template));
    assertFalse(template.containsKey("rei.web.enabled"));
    for (String key : javaSettings) {
      assertEquals(false, template.get(key), key);
    }
  }

  /** 検証用に、保存された情報を利用できるよう、YAML形式の内容を読み込む。 */
  private Properties loadYaml(Resource resource) {
    var factory = new YamlPropertiesFactoryBean();
    factory.setResources(resource);
    return factory.getObject();
  }

  /** {@code enabledKeys} の条件を再現するための補助情報を返す。 */
  private Set<String> enabledKeys(Properties properties) {
    var keys = new TreeSet<String>();
    for (Object name : properties.keySet()) {
      String key = name.toString();
      if (key.endsWith(".enabled") || key.endsWith("-enabled")) keys.add(key);
    }
    return keys;
  }

  /** 設定の管理で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void initializeDoesNotOverwriteExistingFilesWithoutForce() throws Exception {
    ExternalConfigFileService service = new ExternalConfigFileService(tempDir);
    Path configFile = service.configFilePath();
    Path additionalSystemPromptFile = service.additionalSystemPromptFilePath();
    Files.createDirectories(configFile.getParent());
    Files.writeString(configFile, "custom: true\n");
    Files.writeString(additionalSystemPromptFile, "custom\n");

    Path created = service.initializeConfigFile(false);

    assertEquals(configFile, created);
    assertEquals("custom: true\n", Files.readString(configFile));
    assertEquals("custom\n", Files.readString(additionalSystemPromptFile));
  }

  /** 初期化について、追加システムへの指示ファイルを作成することを確認する。 */
  @Test
  void initializeCreatesAdditionalSystemPromptFileEvenWhenApplicationYamlExists() throws Exception {
    ExternalConfigFileService service = new ExternalConfigFileService(tempDir);
    Path configFile = service.configFilePath();
    Files.createDirectories(configFile.getParent());
    Files.writeString(configFile, "custom: true\n");

    service.initializeConfigFile(false);

    assertEquals("custom: true\n", Files.readString(configFile));
    assertTrue(Files.exists(service.additionalSystemPromptFilePath()));
  }

  /** 設定の管理で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void initializeOverwritesExistingFilesWhenForceIsTrue() throws Exception {
    ExternalConfigFileService service = new ExternalConfigFileService(tempDir);
    Path configFile = service.configFilePath();
    Path additionalSystemPromptFile = service.additionalSystemPromptFilePath();
    Files.createDirectories(configFile.getParent());
    Files.writeString(configFile, "custom: true\n");
    Files.writeString(additionalSystemPromptFile, "custom\n");

    service.initializeConfigFile(true);

    String content = Files.readString(configFile);
    assertTrue(content.contains("spring:"));
    assertTrue(content.contains("rei:"));
    String additionalSystemPrompt = Files.readString(additionalSystemPromptFile);
    assertTrue(additionalSystemPrompt.contains("Markdown で直接記述"));
    assertTrue(!additionalSystemPrompt.contains("custom"));
  }
}
