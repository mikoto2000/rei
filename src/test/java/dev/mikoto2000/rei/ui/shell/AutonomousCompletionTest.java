package dev.mikoto2000.rei.ui.shell;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.autonomous.AutonomousCommand;
import dev.mikoto2000.rei.core.command.ReiLineReaderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jline.reader.Candidate;
import org.jline.reader.Parser;
import org.jline.terminal.Size;
import org.jline.terminal.impl.DumbTerminal;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

class AutonomousCompletionTest {
  private CommandLine shell() {
    return new CommandLine(CommandLine.Model.CommandSpec.create())
        .addSubcommand("autonomous", new AutonomousCommand());
  }

  private dev.mikoto2000.rei.application.cli.CliCatalog.Command exported() {
    return new dev.mikoto2000.rei.web.CliCatalogController()
        .catalog().commands().stream()
            .filter(command -> command.name().equals("autonomous"))
            .findFirst()
            .orElseThrow();
  }

  private List<String> choices(CommandLine commands, String line) {
    var result = new ArrayList<Candidate>();
    new JLineCompletionAdapter(
            commands, ReiLineReaderFactory.completionEngine(), () -> Path.of("."))
        .complete(
            null,
            ReiLineReaderFactory.parser().parse(line, line.length(), Parser.ParseContext.COMPLETE),
            result);
    return result.stream().map(Candidate::value).toList();
  }

  private String tab(CommandLine commands, String line) throws Exception {
    try (var terminal =
        new DumbTerminal(
            "fixture",
            "xterm",
            new ByteArrayInputStream(new byte[0]),
            new ByteArrayOutputStream(),
            java.nio.charset.StandardCharsets.UTF_8)) {
      terminal.setSize(Size.of(100, 24));
      var reader =
          ReiLineReaderFactory.create(
              terminal,
              new JLineCompletionAdapter(
                  commands, ReiLineReaderFactory.completionEngine(), () -> Path.of(".")));
      reader.runMacro(line + "\t\n");
      return reader.readLine("");
    }
  }

  @Test
  void shellTabCompletesActionsAndKeepsIdsAndOptionValuesSeparate() throws Exception {
    var commands = shell();
    assertThat(choices(commands, "/autonomous "))
        .contains("generate", "drafts", "publish", "reconcile");
    assertThat(tab(commands, "/autonomous gen")).isEqualTo("/autonomous generate ");
    assertThat(tab(commands, "/autonomous --limit 10 regen"))
        .isEqualTo("/autonomous --limit 10 regenerate ");
    assertThat(choices(commands, "/autonomous draft ")).isEmpty();
    assertThat(choices(commands, "/autonomous add-source --text ")).isEmpty();
  }

  @Test
  void lightweightCliCatalogExportsTheSameFixedFirstArgumentChoices() {
    var parameter = exported().parameters().getFirst();
    assertThat(parameter.index()).isEqualTo("0");
    assertThat(parameter.choices()).containsExactlyElementsOf(choices(shell(), "/autonomous "));
    assertThat(parameter.choices())
        .contains("generate", "drafts", "publish", "published", "reconcile", "add-source");
    assertThat(exported().parameters().get(1).choices()).isEmpty();
  }
}
