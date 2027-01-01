package dev.mikoto2000.rei;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.core.command.UserInputParser;
import dev.mikoto2000.rei.core.command.UserInputService;
import dev.mikoto2000.rei.subagent.DelegationWizard;
import dev.mikoto2000.rei.subagent.SubAgentCommand;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.function.Function;
import picocli.CommandLine;

/** Sends the slash command through the Shell adapter with a scripted terminal reader. */
public final class DelegationWizardShellFixture {
  private DelegationWizardShellFixture() {}

  public static void open(
      SubAgentCommand subagent,
      PrintWriter output,
      Function<String, String> input,
      DelegationWizard.Dispatch dispatch)
      throws IOException {
    var root = new CommandLine(new Root()).setOut(output).addSubcommand("subagent", subagent);
    var args =
        new UserInputService(new UserInputParser()).interpret("/subagent wizard").arguments();
    assertThat(ReiApplication.isDelegationWizard(args)).isTrue();
    ReiApplication.openDelegationWizard(root, input, dispatch);
  }

  @CommandLine.Command
  private static final class Root {}
}
