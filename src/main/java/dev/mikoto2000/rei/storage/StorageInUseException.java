package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.launcher.StartupDiagnostic;
import java.io.IOException;
import java.nio.file.Path;

/** The storage lease could not be obtained because another instance owns it. */
public final class StorageInUseException extends IOException implements StartupDiagnostic.Source {
  @java.io.Serial private static final long serialVersionUID = 1L;

  StorageInUseException(Path root, Throwable cause) {
    super("Storage is owned by another application: " + root, cause);
  }

  @Override
  public StartupDiagnostic diagnostic() {
    return new StartupDiagnostic(
        StartupDiagnostic.Stage.APPLICATION, StartupDiagnostic.Reason.STORAGE_IN_USE);
  }
}
