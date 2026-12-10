package dev.mikoto2000.rei.subagent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration;
import dev.mikoto2000.rei.subagent.delegation.DelegationConfiguration;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

class DelegationCommandsTest {
  private final DelegationAdministration administration = mock(DelegationAdministration.class);
  private final StringWriter output = new StringWriter();

  @Test
  void backendModelsAndJsonUseTheLocalShellAdapter() {
    when(administration.models(null, "rei", "local", false, true))
        .thenReturn(
            new DelegationAdministration.Catalog(
                "AVAILABLE", "CACHE", "local", Instant.EPOCH, false, List.of("pinned-model")));
    int exit =
        command()
            .execute(
                "backend",
                "models",
                "--type",
                "rei",
                "--connection",
                "local",
                "--offline",
                "--format",
                "json");
    assertThat(exit).isZero();
    var json = tools.jackson.databind.json.JsonMapper.builder().build().readTree(output.toString());
    assertThat(json.path("models").get(0).asString()).isEqualTo("pinned-model");
    assertThat(json.path("source").asString()).isEqualTo("CACHE");
    verify(administration).models(null, "rei", "local", false, true);
  }

  @Test
  void failedReloadReturnsSafeDiagnosticAndEffectiveRevision() {
    when(administration.reload())
        .thenReturn(
            new DelegationConfiguration.Report(
                false,
                null,
                "old-revision",
                new DelegationConfiguration.Problem(
                    "INVALID_YAML", "config.yaml", 2, 1, "yaml", "Fix YAML")));
    assertThat(command().execute("config", "reload", "--format", "json")).isEqualTo(2);
    var json = tools.jackson.databind.json.JsonMapper.builder().build().readTree(output.toString());
    assertThat(json.path("effectiveRevision").asString()).isEqualTo("old-revision");
    assertThat(json.path("problem").path("code").asString()).isEqualTo("INVALID_YAML");
  }

  @Test
  void configTemplateUsesStandardOutput() {
    when(administration.template("profile", "local", null))
        .thenReturn("api-version: rei.delegation/v1");
    assertThat(command().execute("config", "init", "profile", "local", "--type", "rei")).isZero();
    assertThat(output.toString()).contains("api-version: rei.delegation/v1");
    verify(administration).template("profile", "local", null);
  }

  private CommandLine command() {
    var command = new SubAgentCommand();
    command.configureDelegation(administration);
    return new CommandLine(command).setOut(new PrintWriter(output, true));
  }
}
