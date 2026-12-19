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
    when(administration.models(null, "rei", "local", null, false, true))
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
    assertThat(json.path("data").path("models").get(0).asString()).isEqualTo("pinned-model");
    assertThat(json.path("data").path("source").asString()).isEqualTo("CACHE");
    verify(administration).models(null, "rei", "local", null, false, true);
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
    assertThat(json.path("data").path("effectiveRevision").asString()).isEqualTo("old-revision");
    assertThat(json.path("diagnostics").get(0).path("code").asString()).isEqualTo("INVALID_YAML");
  }

  @Test
  void configTemplateUsesStandardOutput() {
    when(administration.template("profile", "local", null))
        .thenReturn("api-version: rei.delegation/v1");
    assertThat(command().execute("config", "init", "profile", "local", "--type", "rei")).isZero();
    assertThat(output.toString()).contains("api-version: rei.delegation/v1");
    verify(administration).template("profile", "local", null);
  }

  @Test
  void returnsTypedExitCodesWithoutEchoingExceptions() {
    var cases =
        java.util.Map.of(
            dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.INVALID_TASK, 2,
            dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.PROFILE_REVOKED, 3,
            dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.CAPABILITY_UNVERIFIED, 4,
            dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.UNAVAILABLE, 5,
            dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.POLICY_BUSY, 6);
    for (var test : cases.entrySet()) {
      org.mockito.Mockito.doThrow(
              new dev.mikoto2000.rei.toolcontract.DelegationProblem(test.getKey()))
          .when(administration)
          .types();
      output.getBuffer().setLength(0);
      assertThat(command().execute("backends", "--format", "json")).isEqualTo(test.getValue());
      var json =
          tools.jackson.databind.json.JsonMapper.builder().build().readTree(output.toString());
      assertThat(json.path("code").asString()).isEqualTo(test.getKey().name());
      assertThat(json.path("correlationId").asString()).isNotBlank();
    }
    org.mockito.Mockito.doThrow(new IllegalStateException("SECRET_DEBUG_BODY"))
        .when(administration)
        .types();
    output.getBuffer().setLength(0);
    assertThat(command().execute("backends", "--format", "json")).isEqualTo(1);
    assertThat(output.toString()).contains("INTERNAL_ERROR").doesNotContain("SECRET_DEBUG_BODY");
  }

  @Test
  void parseErrorsUseSafeEnvelopeOnlyForNewCommands() {
    var error = new StringWriter();
    var cli = command().setErr(new PrintWriter(error, true));
    assertThat(cli.execute("plan", "reviewer", "--format=json")).isEqualTo(2);
    var json = tools.jackson.databind.json.JsonMapper.builder().build().readTree(output.toString());
    assertThat(json.path("code").asString()).isEqualTo("INVALID_ARGUMENTS");
    assertThat(error.toString()).isEmpty();

    output.getBuffer().setLength(0);
    assertThat(cli.execute("show", "--format=json")).isEqualTo(2);
    assertThat(output.toString()).isEmpty();
    assertThat(error.toString()).contains("Missing required parameter");
  }

  private CommandLine command() {
    var command = new SubAgentCommand();
    command.configureDelegation(administration);
    var line = new CommandLine(command).setOut(new PrintWriter(output, true));
    SubAgentCommand.installInputDiagnostics(line);
    return line;
  }
}
