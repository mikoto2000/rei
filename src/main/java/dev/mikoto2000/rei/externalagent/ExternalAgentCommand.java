package dev.mikoto2000.rei.externalagent;

import org.springframework.stereotype.Component;
import picocli.CommandLine;

/** Keep the old name reserved, including when a chat is active. */
@Component
@CommandLine.Command(name = "agent", description = "旧外部委譲は提供終了。/subagent を参照してください。")
public class ExternalAgentCommand implements java.util.concurrent.Callable<Integer> {
  @CommandLine.Parameters(arity = "0..*", description = "旧形式の引数は実行されません。")
  private String[] arguments;

  @CommandLine.Spec private CommandLine.Model.CommandSpec spec;

  @Override
  public Integer call() {
    spec.commandLine().getErr().println("REMOVED: /agent は提供終了。/subagent を参照してください。");
    return 4;
  }
}
