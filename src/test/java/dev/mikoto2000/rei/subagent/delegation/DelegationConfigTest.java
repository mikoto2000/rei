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

  private DelegationConfiguration config() {
    return new DelegationConfiguration(
        new DelegationConfigLoader(
            root,
            new SubAgentToolPolicy(Set.of("readMultiFile", "webSearchAndRead")),
            "loopback"::equals));
  }
}
