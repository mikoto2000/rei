package dev.mikoto2000.rei.core.autonomous;

import dev.mikoto2000.rei.autonomous.AutonomousCommand;
import dev.mikoto2000.rei.core.completion.PublicationSelectionMenu;
import org.jline.reader.LineReader;
import org.springframework.stereotype.Component;
import picocli.CommandLine;

/** Connects the terminal presenter to the autonomous command through the Shell's menu port. */
@Component
public final class AutonomousPublicationMenu
    implements java.util.function.BiConsumer<CommandLine, LineReader> {
  @Override
  public void accept(CommandLine commands, LineReader reader) {
    var autonomous = commands.getSubcommands().get("autonomous");
    if (autonomous != null && autonomous.getCommand() instanceof AutonomousCommand command)
      command.setDraftMenu(drafts ->
          PublicationSelectionMenu.choose(
                  reader,
                  drafts.stream()
                      .map(draft ->
                          new PublicationSelectionMenu.Candidate(
                              draft.id(),
                              draft.target().handle() + " / " + draft.target().did(),
                              draft.content().revision(),
                              draft.content().text()))
                      .toList())
              .map(PublicationSelectionMenu.Candidate::id));
  }
}
