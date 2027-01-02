package dev.mikoto2000.rei.ui.shell;

import dev.mikoto2000.rei.bluesky.command.BskyCommand;
import dev.mikoto2000.rei.briefing.command.BriefingCommand;
import dev.mikoto2000.rei.core.command.ConfigCommand;
import dev.mikoto2000.rei.core.command.EmbedCommand;
import dev.mikoto2000.rei.core.command.ModelCommand;
import dev.mikoto2000.rei.core.command.ModelsCommand;
import dev.mikoto2000.rei.core.command.ProfileCommand;
import dev.mikoto2000.rei.core.command.ProjectCommand;
import dev.mikoto2000.rei.core.command.SearchCommand;
import dev.mikoto2000.rei.core.command.ShCommand;
import dev.mikoto2000.rei.feed.command.FeedCommand;
import dev.mikoto2000.rei.googlecalendar.command.ScheduleCommand;
import dev.mikoto2000.rei.image.command.ImageCommand;
import dev.mikoto2000.rei.interest.command.InterestCommand;
import dev.mikoto2000.rei.memory.command.MemoryCommand;
import dev.mikoto2000.rei.reminder.command.ReminderCommand;
import dev.mikoto2000.rei.skills.command.SkillCommand;
import dev.mikoto2000.rei.summarize.command.SummarizeCommand;
import dev.mikoto2000.rei.task.command.TaskCommand;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import picocli.CommandLine.Command;

/**
 * AI シェルを行うための利用者コマンド。
 *
 * <p>RootCommand
 */
@Component
@Command(
    versionProvider = dev.mikoto2000.rei.ReiVersionProvider.class,
    name = "",
    description = "AI シェル",
    subcommands = {
      dev.mikoto2000.rei.secretary.SecretaryCommand.class,
      dev.mikoto2000.rei.dot.DotCommand.class,
      dev.mikoto2000.rei.chatgpt.ChatGptCommand.class,
      dev.mikoto2000.rei.timing.TimingCommand.class,
      dev.mikoto2000.rei.doctor.DoctorCommand.class,
      dev.mikoto2000.rei.core.command.StorageCommand.class,
      dev.mikoto2000.rei.llm.capture.LlmCaptureCommand.class,
      dev.mikoto2000.rei.core.command.DocumentCommand.class,
      dev.mikoto2000.rei.core.command.RepairCommand.class,
      dev.mikoto2000.rei.reflection.ReflectionCommand.class,
      dev.mikoto2000.rei.goal.GoalCommand.class,
      dev.mikoto2000.rei.attention.AttentionCommand.class,
      dev.mikoto2000.rei.autonomous.AutonomousCommand.class,
      dev.mikoto2000.rei.temporal.TimerCommand.class,
      dev.mikoto2000.rei.core.dependency.DependencyCommand.class,
      dev.mikoto2000.rei.core.policy.ApprovalCommand.class,
      dev.mikoto2000.rei.checkpoint.CheckpointCommand.class,
      dev.mikoto2000.rei.checkpoint.ResumeCommand.class,
      dev.mikoto2000.rei.workcontext.WorkCommand.class,
      dev.mikoto2000.rei.paper.PaperCommand.class,
      dev.mikoto2000.rei.activity.ActivityCommand.class,
      dev.mikoto2000.rei.externalagent.ExternalAgentCommand.class,
      dev.mikoto2000.rei.externalagent.BeginnerReviewCommand.class,
      dev.mikoto2000.rei.subagent.SubAgentCommand.class,
      dev.mikoto2000.rei.workflow.WorkflowCommand.class,
      dev.mikoto2000.rei.voice.VoiceCommand.class,
      ChatCommand.class,
      SessionCommand.class,
      ConversationModeCommand.class,
      CancelCommand.class,
      RunsCommand.class,
      HistoryCommand.class,
      SearchCommand.class,
      ModelsCommand.class,
      ModelCommand.class,
      ShCommand.class,
      ProjectCommand.class,
      ConfigCommand.class,
      ScheduleCommand.class,
      EmbedCommand.class,
      TaskCommand.class,
      FeedCommand.class,
      BriefingCommand.class,
      ReminderCommand.class,
      BskyCommand.class,
      InterestCommand.class,
      MemoryCommand.class,
      dev.mikoto2000.rei.memory.command.SleepCommand.class,
      SkillCommand.class,
      ImageCommand.class,
      SummarizeCommand.class,
      ProfileCommand.class
    },
    mixinStandardHelpOptions = true)
@RequiredArgsConstructor
public class RootCommand {
  @org.springframework.beans.factory.annotation.Autowired
  @org.springframework.beans.factory.annotation.Qualifier("autonomousPublicationMenu")
  private org.springframework.beans.factory.ObjectProvider<
          java.util.function.BiConsumer<picocli.CommandLine, org.jline.reader.LineReader>>
      publicationMenu;

  /** Attach interactive command presenters supplied by the composition layer. */
  public void configureInteractiveMenus(
      picocli.CommandLine command, org.jline.reader.LineReader reader) {
    var menu = publicationMenu == null ? null : publicationMenu.getIfAvailable();
    if (menu != null) menu.accept(command, reader);
  }

  /** 埋め込み表現有効状態。 */
  @org.springframework.beans.factory.annotation.Value("${rei.embedding.enabled:true}")
  private boolean embeddingEnabled = true;

  /** 初学者レビュー有効状態。 */
  @org.springframework.beans.factory.annotation.Value(
      "${rei.material-review.beginner.enabled:true}")
  private boolean beginnerReviewEnabled = true;

  /** 環境診断有効状態。 */
  @org.springframework.beans.factory.annotation.Value("${rei.doctor.enabled:true}")
  private boolean doctorEnabled = true;

  /** 時間計測有効状態。 */
  @org.springframework.beans.factory.annotation.Value("${rei.timing.enabled:true}")
  private boolean timingEnabled = true;

  /** ターミナルでの対話に関する設定コマンド一覧を処理する。 */
  public void configureCommands(picocli.CommandLine command) {
    if (!timingEnabled) command.getCommandSpec().removeSubcommand("timing");
    if (!doctorEnabled) command.getCommandSpec().removeSubcommand("doctor");
    if (!beginnerReviewEnabled) command.getCommandSpec().removeSubcommand("material-review");
    if (!embeddingEnabled) {
      command.getCommandSpec().removeSubcommand("embed");
    }
    var builtins =
        java.util.Map.of(
            "exit", "れいを終了します。実行中の処理の扱いは終了時の案内に従ってください。",
            "quit", "れいを終了します。/exit の別名です。",
            "help", "利用可能なコマンドの役割と使い方を表示します。",
            "version", "れいのバージョンを表示します。",
            "paste", "複数行のメッセージを入力します。単独の . の行で入力を終了します。");
    builtins.forEach((name, description) -> {
      if (!command.getSubcommands().containsKey(name)) {
        var builtin = picocli.CommandLine.Model.CommandSpec.create().name(name);
        builtin.usageMessage().description(description);
        command.addSubcommand(name, builtin);
      }
    });
    dev.mikoto2000.rei.subagent.SubAgentCommand.installTeamCommand(command);
    dev.mikoto2000.rei.application.cli.CommandHelp.install(command);
    dev.mikoto2000.rei.subagent.SubAgentCommand.installInputDiagnostics(command);
  }
}
