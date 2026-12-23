package dev.mikoto2000.rei.subagent;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** 補助エージェントコマンドの結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("integration")
class SubAgentCommandTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path directory;

  /** 補助エージェントへの委譲で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void listShowReloadValidateAndInit() throws Exception {
    Files.writeString(
        directory.resolve("reviewer.yaml"), SubAgentConfigurationTest.yaml("reviewer"));
    var policy = new SubAgentToolPolicy(Set.of("readMultiFile"));
    var loader = new SubAgentDefinitionLoader(policy, m -> true);
    var registry = new SubAgentRegistry(directory, loader);
    registry.reload();
    var command = new CommandLine(new SubAgentCommand(registry, loader, policy));
    var output = new StringWriter();
    command.setOut(new PrintWriter(output));
    assertThat(command.execute()).isZero();
    assertThat(output.toString()).contains("reviewer", "Reviewer", "Independent review");
    output.getBuffer().setLength(0);
    assertThat(command.execute("list")).isZero();
    assertThat(output.toString()).contains("reviewer");
    output.getBuffer().setLength(0);
    assertThat(command.execute("show", "reviewer")).isZero();
    assertThat(output.toString())
        .contains(
            "requested tools", "effective tools", "model", "maxSteps", "timeout", "reviewer.yaml")
        .doesNotContain("Review independently.");
    assertThat(command.execute("validate", directory.resolve("reviewer.yaml").toString())).isZero();
    assertThat(command.execute("init", "java-expert")).isNotZero();
    assertThat(directory.resolve("java-expert.yaml")).doesNotExist();
    Files.writeString(
        directory.resolve("java-expert.yaml"), SubAgentConfigurationTest.yaml("java-expert"));
    assertThat(command.execute("init", "java-expert")).isNotZero();
    assertThat(command.execute("init", "../outside")).isNotZero();
    assertThat(command.execute("reload")).isZero();
    assertThat(registry.list()).hasSize(2);
    Files.writeString(directory.resolve("bad.yaml"), "id: [bad]");
    assertThat(command.execute("reload")).isNotZero();
    assertThat(registry.list()).hasSize(2);
    assertThat(command.execute("validate", directory.resolve("bad.yaml").toString())).isNotZero();
    assertThat(command.execute("show", "missing")).isNotZero();
  }

  /** 補助エージェントへの委譲で、時刻や期限に応じて、待機・実行・保存の扱いを切り替えることを確認する。 */
  @Test
  void retiredInitializerLeavesExistingReviewerAndDeadlineUntouched() throws Exception {
    var policy = new SubAgentToolPolicy(Set.of());
    var loader = new SubAgentDefinitionLoader(policy, m -> true);
    var registry = new SubAgentRegistry(directory, loader);
    var command = new CommandLine(new SubAgentCommand(registry, loader, policy));
    command.setOut(new PrintWriter(new StringWriter()));

    Files.writeString(
        directory.resolve("reviewer.yaml"),
        "id: reviewer\nname: Review\ndescription: Check\nsystemPrompt: Review\ntools: []\nmaxSteps: 10\ntimeout: 30m\n");
    assertThat(command.execute("init", "reviewer")).isNotZero();
    assertThat(loader.load(directory.resolve("reviewer.yaml")).timeout())
        .isEqualTo(java.time.Duration.ofMinutes(30));
  }
}
