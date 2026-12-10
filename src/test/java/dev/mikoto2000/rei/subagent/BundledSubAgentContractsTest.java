package dev.mikoto2000.rei.subagent;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 委譲設定へ移行する同梱 Role の現行契約を固定する。 */
class BundledSubAgentContractsTest {
  private final SubAgentDefinitionLoader loader =
      new SubAgentDefinitionLoader(
          new SubAgentToolPolicy(
              Set.of(
                  "webSearchAndRead",
                  "searchKnowledge",
                  "readMultiFile",
                  "grepMultiQuery",
                  "searchAndRead",
                  "readPdfFile")),
          ignored -> false);

  @Test
  void preservesResearcherResultAndToolRequirements() {
    check(
        "researcher",
        "researcher-result",
        List.of("webSearchAndRead", "searchKnowledge", "readMultiFile"),
        12,
        Duration.ofMinutes(2),
        0);
  }

  @Test
  void preservesReviewerResultAndToolRequirements() {
    check(
        "reviewer",
        "reviewer-result",
        List.of("readMultiFile", "grepMultiQuery", "searchAndRead"),
        10,
        Duration.ofMinutes(30),
        0);
  }

  @Test
  void preservesDocumentEditorResultAndRepairRequirements() {
    check(
        "document-editor",
        "document-draft-result",
        List.of("readMultiFile", "grepMultiQuery", "searchAndRead", "readPdfFile"),
        8,
        Duration.ofMinutes(2),
        1);
  }

  private void check(
      String id, String schema, List<String> tools, int steps, Duration timeout, int repairs) {
    var file = Path.of("config/subagents", id + ".yaml");
    var role = loader.load(file);
    assertThat(role.id()).isEqualTo(id);
    assertThat(role.systemPrompt()).isNotBlank();
    assertThat(role.requestedTools()).containsExactlyElementsOf(tools);
    assertThat(role.maxSteps()).isEqualTo(steps);
    assertThat(role.timeout()).isEqualTo(timeout);
    assertThat(role.maxRepairs()).isEqualTo(repairs);
    assertThat(role.resultSchema().json())
        .isEqualTo(
            SubAgentResultSchema.load(
                    file, "classpath:/subagents/schemas/" + schema + ".schema.json")
                .json());
    assertThat(role.evidenceTools()).isEmpty();
    assertThat(role.requiredToolCalls()).isEmpty();
    assertThat(role.semanticValidation()).isFalse();
    assertThat(role.inheritApprovals()).isFalse();
  }
}
