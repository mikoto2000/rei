package dev.mikoto2000.rei.implementation;

import static dev.mikoto2000.rei.implementation.Evidence.Failure;
import static dev.mikoto2000.rei.implementation.Evidence.capable;
import static dev.mikoto2000.rei.implementation.Evidence.check;
import static dev.mikoto2000.rei.implementation.Evidence.json;

import dev.mikoto2000.rei.subagent.DelegationCliResult;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import picocli.CommandLine;

/** Install only on the explicitly selected manual test shell. */
@CommandLine.Command(name = "implementation")
public final class ImplementationCommand implements Callable<Integer> {
  private final ImplementationService service;
  private final Supplier<ReadingRun> selected;

  public ImplementationCommand(ImplementationService service, Supplier<ReadingRun> selected) {
    this.service = service;
    this.selected = selected;
  }

  public static void install(
      CommandLine shell, ImplementationService service, Supplier<ReadingRun> selected) {
    shell.addSubcommand("implementation", new ImplementationCommand(service, selected));
  }

  @CommandLine.Spec private CommandLine.Model.CommandSpec command;

  @CommandLine.Parameters(arity = "0..7")
  private List<String> arguments = List.of();

  @CommandLine.Option(names = "--rev")
  private int rev;

  @CommandLine.Option(names = "--format", defaultValue = "json")
  private String format;

  @Override
  public Integer call() {
    DelegationCliResult result;
    try {
      capable(service != null && selected != null);
      check(format.equals("json") && arguments.size() >= 2, 2);
      result =
          DelegationCliResult.completed(
              service.execute(
                  selected.get(),
                  arguments.get(0),
                  arguments.get(1),
                  rev,
                  List.copyOf(arguments.subList(2, arguments.size()))));
    } catch (Failure failure) {
      result =
          DelegationCliResult.failed(
              new DelegationProblem(
                  switch (failure.code) {
                    case 1 -> Code.LOCAL_EXECUTION_FAILED;
                    case 2 -> Code.INVALID_INPUT;
                    case 3 -> Code.PROFILE_DENIED;
                    case 4 -> Code.CAPABILITY_UNVERIFIED;
                    case 5 -> Code.CANCEL_REQUESTED;
                    default -> Code.CONFLICT;
                  }));
    } catch (RuntimeException failure) {
      result =
          DelegationCliResult.failed(
              failure instanceof DelegationProblem
                  ? failure
                  : new DelegationProblem(Code.CONFLICT));
    }
    command.commandLine().getOut().println(json(result.envelope()));
    return result.exitCode();
  }
}
