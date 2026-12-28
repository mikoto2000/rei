package dev.mikoto2000.rei.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.List;

/** Safe startup diagnostics shared by the application and the lightweight launcher. */
public record StartupDiagnostic(Stage stage, Reason reason, String endpoint) {
  public static final String ATTEMPT_PROPERTY = "rei.startup.attempt";

  public enum Stage {
    CONFIGURATION("loading or validating configuration"),
    APPLICATION("initializing the application, storage or web server"),
    PROJECT("opening the initial project"),
    TERMINAL("initializing the interactive terminal"),
    SHELL("running or closing the shell"),
    DISCOVERY("checking Backend discovery and storage ownership"),
    BACKEND_START("starting Backend"),
    BACKEND_READY("waiting for Backend readiness"),
    CLIENT("running or closing the lightweight CLI"),
    SERVER_CONTROL("requesting Backend shutdown");

    private final String description;

    Stage(String description) {
      this.description = description;
    }
  }

  public enum Reason {
    UNKNOWN("Review the startup diagnostic log and retry."),
    MISSING_DEFAULT_CHAT_KEY(
        "Chat endpoint 'default' has an unset or blank API key in rei.llm.features.chat.api-key. Set the API key in that setting or in the environment variable it references, then restart."),
    MISSING_CHAT_KEY(
        "Set the API key in that setting or in the environment variable it references, then restart."),
    REI_KEY("Set REI_API_KEY to the existing Rei client authentication key, then restart."),
    CONFIGURATION(
        "Check application.yaml and configuration overrides for invalid syntax, values or types, then restart."),
    STORAGE_INITIALIZATION(
        "Storage initialization failed. Check access to the Rei data directory, the migration journal and backups, and storage schema compatibility."),
    WEB_PORT(
        "The web server port is already in use. Free the port or change server.port and restart."),
    STORAGE_IN_USE(
        "Storage is owned by another application. Close the other Rei instance gracefully or use the verified running Backend."),
    PROJECT("Choose an existing, accessible directory with --project and retry."),
    TERMINAL("Check the terminal settings and access, then retry from a supported terminal."),
    NO_BACKEND("Backend is not running. Start it first or use --mode auto."),
    BACKEND_JAR(
        "Backend JAR is missing or unreadable. Install or build Rei, or specify a readable JAR with --backend-jar."),
    SHELL_START(
        "Could not start the legacy Shell. Check the Java installation and process permissions, then retry."),
    DETACH(
        "Could not start the detached Backend. Check Java, process permissions and detachment support, or start the Backend separately."),
    EARLY_EXIT(
        "Backend exited before becoming ready. Check the Java version and Backend installation."),
    TIMEOUT(
        "Backend did not become ready in time. Check the Backend and close any legacy Shell using this data directory."),
    AUTHENTICATION(
        "Backend rejected authentication. Set REI_API_KEY to the same key used by Backend and retry."),
    IDENTITY(
        "Backend discovery or identity could not be verified. Check that the launcher and Backend use the same Rei data directory."),
    INCOMPATIBLE(
        "Backend uses an incompatible protocol. Start Backend and the launcher from the same Rei release."),
    STOP_UNAVAILABLE(
        "No verified Backend is available to stop. Check its status and authentication."),
    STOP_TIMEOUT(
        "Backend accepted the stop request but has not released storage ownership. Check its status and log.");

    private final String guidance;

    Reason(String guidance) {
      this.guidance = guidance;
    }
  }

  public StartupDiagnostic {
    if (reason == Reason.MISSING_CHAT_KEY ? !isEndpointName(endpoint) : endpoint != null) {
      throw new IllegalArgumentException("Invalid startup diagnostic detail");
    }
  }

  public StartupDiagnostic(Stage stage, Reason reason) {
    this(stage, reason, null);
  }

  public static boolean isEndpointName(String endpoint) {
    return endpoint != null && endpoint.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}");
  }

  public String message() {
    String issue =
        reason == Reason.MISSING_CHAT_KEY
            ? "Chat endpoint '"
                + endpoint
                + "' has an unset or blank API key in "
                + "rei.llm.features.chat.endpoints."
                + endpoint
                + ".api-key. "
            : "";
    return "Rei failed while " + stage.description + ". " + issue + reason.guidance;
  }

  /** Carries a structured diagnosis through an initialization boundary. */
  public static final class Failure extends IOException {
    @java.io.Serial private static final long serialVersionUID = 1L;
    private final StartupDiagnostic diagnostic;

    public Failure(StartupDiagnostic diagnostic, Throwable cause) {
      super(diagnostic.message(), cause);
      this.diagnostic = diagnostic;
    }

    public StartupDiagnostic diagnostic() {
      return diagnostic;
    }
  }

  public Report save(Path root, Throwable cause) {
    try {
      Path directory =
          root == null ? Path.of(System.getProperty("java.io.tmpdir")) : root.resolve("logs");
      Files.createDirectories(directory);
      Path log =
          Files.createTempFile(directory, "startup-", ".log", privateAccess(directory, false));
      var output = new StringBuilder(message()).append('\n');
      // Exception messages, arguments and input excerpts can contain credentials.
      var seen =
          java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
      for (Throwable error = cause;
          error != null && seen.size() < 12 && seen.add(error);
          error = error.getCause()) {
        output.append(error.getClass().getName()).append('\n');
        for (var frame : error.getStackTrace())
          output
              .append("  at ")
              .append(frame.getClassName())
              .append('.')
              .append(frame.getMethodName())
              .append(':')
              .append(frame.getLineNumber())
              .append('\n');
      }
      Files.writeString(log, output);
      return new Report(this, log.getFileName().toString());
    } catch (IOException | RuntimeException unavailable) {
      return new Report(this, null);
    }
  }

  public record Report(StartupDiagnostic diagnostic, String logName) {
    public Report {
      if (logName != null && !logName.matches("startup-[0-9]+\\.log"))
        throw new IllegalArgumentException("Invalid startup log name");
    }

    public void print(Path root) {
      Path log = null;
      if (logName != null) {
        Path directory =
            root == null ? Path.of(System.getProperty("java.io.tmpdir")) : root.resolve("logs");
        Path candidate = directory.resolve(logName);
        if (Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)
            && Files.isReadable(candidate)) log = candidate;
      }
      String logLocation =
          log == null
              ? "Could not write or read the startup diagnostic log. Check write access to the Rei logs directory."
              : "Startup diagnostic log: " + log.toAbsolutePath();
      System.err.println(diagnostic.message() + System.lineSeparator() + logLocation);
    }

    public boolean publish(Path attempt) {
      if (attempt == null) return false;
      Path pending = attempt.resolve("pending");
      try {
        Files.createFile(pending, privateAccess(attempt, false));
        Files.writeString(
            pending,
            String.join(
                "\n",
                diagnostic.stage.name(),
                diagnostic.reason.name(),
                diagnostic.endpoint == null ? "-" : diagnostic.endpoint,
                logName == null ? "-" : logName));
        Files.move(pending, attempt.resolve("failure"), StandardCopyOption.ATOMIC_MOVE);
        return true;
      } catch (IOException | RuntimeException unavailable) {
        return false;
      }
    }
  }

  /** One private mailbox per detached process launch. Closing it never stops the process. */
  public record Attempt(Path directory) implements AutoCloseable {
    public static Attempt create() throws IOException {
      return create(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath());
    }

    static Attempt create(Path directory) throws IOException {
      return new Attempt(
          Files.createTempDirectory(directory, "rei-startup-", privateAccess(directory, true)));
    }

    public Report read() throws IOException {
      Path result = directory.resolve("failure");
      try (var input = Files.newInputStream(result, LinkOption.NOFOLLOW_LINKS)) {
        var bytes = input.readNBytes(257);
        String[] fields = new String(bytes, StandardCharsets.US_ASCII).split("\n", -1);
        if (bytes.length > 256 || fields.length != 4)
          throw new IOException("Invalid startup report");
        return new Report(
            new StartupDiagnostic(
                Stage.valueOf(fields[0]), Reason.valueOf(fields[1]), dash(fields[2])),
            dash(fields[3]));
      } catch (java.nio.file.NoSuchFileException pending) {
        return null;
      } catch (IllegalArgumentException invalid) {
        throw new IOException("Invalid startup report");
      }
    }

    private static String dash(String value) {
      return value.equals("-") ? null : value;
    }

    @Override
    public void close() {
      try {
        Files.deleteIfExists(directory.resolve("failure"));
        Files.deleteIfExists(directory.resolve("pending"));
        Files.deleteIfExists(directory);
      } catch (IOException | RuntimeException unavailable) {
        // Cleanup can race with a Backend still starting after the launcher timed out.
      }
    }
  }

  private static FileAttribute<?>[] privateAccess(Path parent, boolean directory)
      throws IOException {
    FileStore store = Files.getFileStore(parent);
    if (store.supportsFileAttributeView("posix"))
      return new FileAttribute<?>[] {
        PosixFilePermissions.asFileAttribute(
            PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"))
      };
    if (store.supportsFileAttributeView("acl")) {
      var owner =
          FileSystems.getDefault()
              .getUserPrincipalLookupService()
              .lookupPrincipalByName(System.getProperty("user.name"));
      var entry =
          AclEntry.newBuilder()
              .setType(AclEntryType.ALLOW)
              .setPrincipal(owner)
              .setPermissions(EnumSet.allOf(AclEntryPermission.class))
              .build();
      // Child files inherit the restriction on Windows, even in a shared temp directory.
      if (directory)
        entry =
            AclEntry.newBuilder(entry)
                .setFlags(
                    java.nio.file.attribute.AclEntryFlag.FILE_INHERIT,
                    java.nio.file.attribute.AclEntryFlag.DIRECTORY_INHERIT)
                .build();
      var acl = List.of(entry);
      return new FileAttribute<?>[] {
        new FileAttribute<List<AclEntry>>() {
          @Override
          public String name() {
            return "acl:acl";
          }

          @Override
          public List<AclEntry> value() {
            return acl;
          }
        }
      };
    }
    throw new IOException("Owner-only startup diagnostic storage is unavailable");
  }
}
