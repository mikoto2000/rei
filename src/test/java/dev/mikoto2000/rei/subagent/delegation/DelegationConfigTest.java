package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DelegationConfigTest {
  @TempDir Path root;

  private static final String DEFINITION =
      """
      api-version: rei.delegation/v1
      roles:
        - id: review
          name: Review
          system-prompt: Inspect the document.
          tools: [readMultiFile]
      profiles:
        - id: local
          type: rei
          settings: {connection-ref: loopback}
          model: {mode: backend-default}
      policies:
        - id: reads
          access: {data-mode: local-only, tool-allow: [readMultiFile]}
      agents:
        - id: review
          role: review
          policy: reads
          backend: {default: local}
      """;

  @Test
  void checkIsPassiveAndFailedReloadRetainsTheLastKnownGoodSnapshot() throws Exception {
    var file = root.resolve("agent.yaml");
    Files.writeString(file, DEFINITION);
    var config = config();
    assertThat(config.reload().valid()).isTrue();
    var previous = config.snapshot();
    assertThat(previous.agents()).containsKey("review");
    assertThat(previous.roles().get("review").textResult()).isFalse();
    Files.writeString(file, DEFINITION.replace("role: review", "role: absent"));
    var report = config.validate();
    assertThat(report.valid()).isFalse();
    assertThat(config.snapshot()).isSameAs(previous);
    assertThat(config.reload().effectiveRevision()).isEqualTo(previous.revision());
    assertThat(config.snapshot()).isSameAs(previous);
  }

  @Test
  void rejectsDuplicatesAliasesUnknownFieldsAndExternalLocalPolicies() throws Exception {
    var file = root.resolve("agent.yaml");
    for (var invalid :
        Set.of(
            DEFINITION.replace("name: Review", "name: Review\n    name: Other"),
            DEFINITION.replace("name: Review", "name: &label Review"),
            DEFINITION.replace("name: Review", "unknown: Review"),
            DEFINITION.replace("local-only", "fixed-snapshot"),
            DEFINITION.replace("[readMultiFile]}", "[webSearchAndRead]}"),
            DEFINITION + "\n---\napi-version: rei.delegation/v1\n")) {
      Files.writeString(file, invalid);
      assertThat(config().validate().valid()).as(invalid).isFalse();
    }
  }

  @Test
  void profileRevocationSurvivesReloadAndNewManager() throws Exception {
    Files.writeString(root.resolve("agent.yaml"), DEFINITION);
    var config = config();
    assertThat(config.reload().valid()).isTrue();
    config.setDenied("local", true);
    assertThatThrownBy(() -> config.requireAllowed("review", "local"))
        .hasMessageContaining("PROFILE_REVOKED");
    assertThat(config.reload().valid()).isTrue();
    var reopened = config();
    assertThat(reopened.reload().valid()).isTrue();
    assertThatThrownBy(() -> reopened.requireAllowed("review", "local"))
        .hasMessageContaining("PROFILE_REVOKED");
    reopened.setDenied("local", false);
    reopened.requireAllowed("review", "local");
  }

  @Test
  void shippedExamplePreservesTheExistingBundledRoleDefinitions() throws Exception {
    var tools =
        new SubAgentToolPolicy(
            Set.of(
                "webSearchAndRead",
                "searchKnowledge",
                "readMultiFile",
                "grepMultiQuery",
                "searchAndRead",
                "readPdfFile"));
    var loader = new dev.mikoto2000.rei.subagent.SubAgentDefinitionLoader(tools, ignored -> false);
    Files.copy(Path.of("config/delegation/local-review.yaml"), root.resolve("roles.yaml"));
    var config =
        new DelegationConfiguration(new DelegationConfigLoader(root, tools, "local"::equals));
    assertThat(config.reload().valid()).isTrue();
    for (String id : List.of("researcher", "reviewer", "document-editor")) {
      var existing = loader.load(Path.of("config/subagents", id + ".yaml"));
      var migrated = config.snapshot().roles().get(id).definition();
      assertThat(migrated.systemPrompt()).isEqualTo(existing.systemPrompt());
      assertThat(migrated.requestedTools()).isEqualTo(existing.requestedTools());
      assertThat(migrated.resultSchema().json()).isEqualTo(existing.resultSchema().json());
      assertThat(migrated.maxSteps()).isEqualTo(existing.maxSteps());
      assertThat(migrated.timeout()).isEqualTo(existing.timeout());
      assertThat(migrated.maxRepairs()).isEqualTo(existing.maxRepairs());
      assertThat(migrated.evidenceTools()).isEqualTo(existing.evidenceTools());
      assertThat(migrated.requiredToolCalls()).isEqualTo(existing.requiredToolCalls());
      assertThat(migrated.semanticValidation()).isEqualTo(existing.semanticValidation());
      assertThat(migrated.inheritApprovals()).isEqualTo(existing.inheritApprovals());
    }
  }

  @Test
  void refusesPathTraversalInSchemaReferences() throws Exception {
    var contents =
        DEFINITION.replace(
            "tools: [readMultiFile]",
            "tools: [readMultiFile]\n    result: {schema-ref: '../outside.json'}");
    Files.writeString(root.resolve("role.yaml"), contents);
    assertThat(config().validate().problem().code()).isEqualTo("UNSAFE_SCHEMA_REF");
  }

  @Test
  void aDelayedToolCallUsesTheIntersectionAndReadIsNotARuntimeCapability() throws Exception {
    var path = root.resolve("agent.yaml");
    Files.writeString(path, DEFINITION);
    var config = config();
    assertThat(config.reload().valid()).isTrue();
    var initial = config.snapshot();
    var plan =
        new DelegationService.Summary(
            initial.revision(),
            "review",
            "local",
            "rei",
            null,
            "model",
            List.of("readMultiFile"),
            "none");
    var elapsed = java.time.Duration.ZERO;
    var ready = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
      var delayed =
          executor.submit(() -> {
            ready.countDown();
            if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS))
              throw new AssertionError();
            config.requireOperation(initial, plan, List.of("readMultiFile"), 0, elapsed);
            return null;
          });
      try {
        assertThat(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        Files.writeString(
            path, DEFINITION.replace("tool-allow: [readMultiFile]", "tool-allow: []"));
        assertThat(config.reload().valid()).isTrue();
      } finally {
        release.countDown();
      }
      assertThatThrownBy(() -> delayed.get(5, java.util.concurrent.TimeUnit.SECONDS))
          .hasRootCauseMessage("LOCAL_TOOL_DENIED");
    }
    config.requireOperation(initial, plan, List.of(), 1, elapsed);
    assertThatThrownBy(
            () -> config.requireOperation(initial, plan, List.of("webSearchAndRead"), 0, elapsed))
        .hasMessage("LOCAL_TOOL_DENIED");
    Files.writeString(
        path, DEFINITION.replace("[readMultiFile]", "[readMultiFile, grepMultiQuery]"));
    assertThat(config.reload().valid()).isTrue();
    assertThat(config.snapshot().policies().get("reads").tools()).contains("grepMultiQuery");
    assertThatThrownBy(
            () -> config.requireOperation(initial, plan, List.of("grepMultiQuery"), 0, elapsed))
        .hasMessage("LOCAL_TOOL_DENIED");
    Files.writeString(
        path,
        DEFINITION.replace("data-mode: local-only,", "filesystem: read, data-mode: local-only,"));
    assertThat(config.reload().valid()).isTrue();
    assertThat(config.snapshot().policies().get("reads").filesystem())
        .isEqualTo(DelegationDefinitions.DirectFilesystem.READ);
    assertThatThrownBy(() -> config.requireOperation(initial, plan, List.of(), 1, elapsed))
        .hasMessage("EXECUTION_DISABLED");
  }

  @Test
  void operationsUseCurrentBudgetAndRejectChangedProfileAfterReload() throws Exception {
    var file = root.resolve("agent.yaml");
    Files.writeString(file, DEFINITION);
    var config = config();
    assertThat(config.reload().valid()).isTrue();
    var initial = config.snapshot();
    var plan =
        new DelegationService.Summary(
            initial.revision(),
            "review",
            "local",
            "rei",
            null,
            "model",
            List.of("readMultiFile"),
            "none");
    var zero = java.time.Duration.ZERO;
    config.requireOperation(initial, plan, List.of(), 2, zero);
    Files.writeString(
        file,
        DEFINITION.replace("    access:", "    limits: {max-steps: 1, timeout: 1s}\n    access:"));
    assertThat(config.reload().valid()).isTrue();
    assertThatThrownBy(() -> config.requireOperation(initial, plan, List.of(), 2, zero))
        .hasMessage("PROFILE_DENIED");
    assertThatThrownBy(() ->
            config.requireOperation(initial, plan, List.of(), 1, java.time.Duration.ofSeconds(1)))
        .hasMessage("TIMEOUT");
    Files.writeString(
        file, DEFINITION.replace("{mode: backend-default}", "{mode: explicit, id: replacement}"));
    assertThat(config.reload().valid()).isTrue();
    assertThatThrownBy(() -> config.requireOperation(initial, plan, List.of(), 1, zero))
        .hasMessage("EXECUTION_DISABLED");
    Files.writeString(file, DEFINITION.replace("role: review", "role: absent"));
    assertThat(config.reload().valid()).isFalse();
    config.setDenied("local", true);
    assertThatThrownBy(() -> config.requireOperation(initial, plan, List.of(), 1, zero))
        .hasMessage("PROFILE_REVOKED");
  }

  @Test
  void remembersAnAssignedAgentAfterRemovalAndRestartAndRejectsMissingRecord() throws Exception {
    var path = root.resolve("agent.yaml");
    Files.writeString(path, DEFINITION);
    var config = config();
    assertThat(config.reload().valid()).isTrue();
    assertThat(config.migratedIds()).containsExactly("review");
    Files.writeString(
        path,
        "api-version: rei.delegation/v1\nroles: [{id: role, name: Role, system-prompt: Read}]\n");
    assertThat(config.reload().valid()).isTrue();
    var restarted = config();
    assertThat(restarted.reload().valid()).isTrue();
    assertThat(restarted.snapshot().agents()).isEmpty();
    assertThat(restarted.migratedIds()).containsExactly("review");
    assertThat(restarted.migratedIds()).doesNotContain("legacy");
    Files.delete(root.resolve(".local-owners"));
    assertThatThrownBy(restarted::migratedIds).hasMessage("OWNERSHIP_UNAVAILABLE");
    Files.delete(root.resolve(".local-owners.lock"));
    assertThatThrownBy(restarted::migratedIds).hasMessage("OWNERSHIP_UNAVAILABLE");
  }

  @Test
  void validatesPlanRegistrationWithoutResolvingALocalConnection() throws Exception {
    String yaml =
        """
        api-version: rei.delegation/v1
        profiles:
          - id: reviewer-plan
            type: plan-http
            auth: {method: plan-registration, ref: personal}
            billing-route: personal-plan
            model: {mode: explicit, id: example}
        """;
    var file = root.resolve("plan.yaml");
    Files.writeString(file, yaml);
    var config =
        new DelegationConfiguration(
            new DelegationConfigLoader(
                root,
                new SubAgentToolPolicy(Set.of()),
                ignored -> {
                  throw new AssertionError();
                }));
    assertThat(config.reload().valid()).isTrue();
    var profile = config.snapshot().profiles().get("reviewer-plan");
    assertThat(profile.type()).isEqualTo("plan-http");
    assertThat(profile.connection()).isNull();
    for (String invalid :
        List.of(
            yaml.replace("plan-registration", "api-key"),
            yaml.replace("explicit, id: example", "backend-default"),
            yaml.replace("personal-plan", "../route"),
            yaml.replace("auth:", "settings: {connection-ref: loopback}\n    auth:"))) {
      Files.writeString(file, invalid);
      assertThat(config.validate().valid()).isFalse();
    }
  }

  private DelegationConfiguration config() {
    return new DelegationConfiguration(
        new DelegationConfigLoader(
            root,
            new SubAgentToolPolicy(Set.of("readMultiFile", "webSearchAndRead", "grepMultiQuery")),
            "loopback"::equals));
  }

  @Test
  void evaluationRequiresOneExplicitKnownRuleWhenPresent() throws Exception {
    var file = root.resolve("agent.yaml");
    var config = config();
    Files.writeString(file, DEFINITION);
    assertThat(config.reload().valid()).isTrue();
    assertThat(config.snapshot().policies().get("reads").diversity()).isEqualTo("preferred");
    for (var rule : List.of("allowed", "preferred", "required")) {
      Files.writeString(
          file,
          DEFINITION.replace(
              "access:", "evaluation: {model-diversity: " + rule + "}\n    access:"));
      assertThat(config.reload().valid()).as(rule).isTrue();
      assertThat(config.snapshot().policies().get("reads").diversity()).isEqualTo(rule);
    }
    for (var rule :
        List.of(
            "null",
            "{}",
            "{unknown: preferred}",
            "{model-diversity: null}",
            "{model-diversity: other}",
            "{model-diversity: required, model-diversity: allowed}")) {
      Files.writeString(
          file, DEFINITION.replace("access:", "evaluation: " + rule + "\n    access:"));
      assertThat(config.reload().valid()).as(rule).isFalse();
    }
  }
}
