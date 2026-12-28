package dev.mikoto2000.rei;

import dev.mikoto2000.rei.launcher.StartupDiagnostic;
import dev.mikoto2000.rei.launcher.StartupDiagnostic.Reason;
import dev.mikoto2000.rei.launcher.StartupDiagnostic.Stage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import org.springframework.boot.context.config.ConfigDataException;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.web.server.PortInUseException;
import org.yaml.snakeyaml.error.YAMLException;

/** Maps startup failures to diagnostics independently of Spring's application wiring. */
final class ApplicationStartup {
  private Path root;
  private Path attempt;
  private Stage stage = Stage.CONFIGURATION;

  void prepare(Path directory) {
    root = directory;
    String mailbox = System.getProperty(StartupDiagnostic.ATTEMPT_PROPERTY);
    if (mailbox != null) attempt = Path.of(mailbox);
  }

  void initializing() {
    stage = Stage.APPLICATION;
  }

  void enteringConsole(boolean backend) {
    stage = backend ? Stage.TERMINAL : Stage.SHELL;
  }

  void missingReiKey() {
    report(new StartupDiagnostic(Stage.CONFIGURATION, Reason.REI_KEY), null);
  }

  static IOException projectFailure(Throwable cause) {
    return new StartupDiagnostic.Failure(
        new StartupDiagnostic(Stage.PROJECT, Reason.PROJECT), cause);
  }

  static IOException terminalFailure(Throwable cause) {
    return new StartupDiagnostic.Failure(
        new StartupDiagnostic(Stage.TERMINAL, Reason.TERMINAL), cause);
  }

  void report(Throwable failure) {
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
      if (cause instanceof StartupDiagnostic.Source diagnosed) {
        report(diagnosed.diagnostic(), failure);
        return;
      }
      if (cause instanceof PortInUseException) {
        report(new StartupDiagnostic(Stage.APPLICATION, Reason.WEB_PORT), failure);
        return;
      }
      if (cause instanceof BindException
          || cause instanceof ConfigDataException
          || cause instanceof YAMLException) {
        report(new StartupDiagnostic(Stage.CONFIGURATION, Reason.CONFIGURATION), failure);
        return;
      }
    }
    report(
        new StartupDiagnostic(
            stage, stage == Stage.CONFIGURATION ? Reason.CONFIGURATION : Reason.UNKNOWN),
        failure);
  }

  private void report(StartupDiagnostic diagnostic, Throwable cause) {
    var report = diagnostic.save(root, cause);
    if (!report.publish(attempt)) report.print(root);
  }
}
