package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.launcher.StartupDiagnostic;
import java.io.IOException;

/** A startup failure while preparing Rei's storage. */
final class StorageInitializationException extends IOException implements StartupDiagnostic.Source {
  @java.io.Serial private static final long serialVersionUID = 1L;

  StorageInitializationException(Throwable cause) {
    super("Storage initialization failed", cause);
  }

  @Override
  public StartupDiagnostic diagnostic() {
    return new StartupDiagnostic(
        StartupDiagnostic.Stage.APPLICATION, StartupDiagnostic.Reason.STORAGE_INITIALIZATION);
  }
}
