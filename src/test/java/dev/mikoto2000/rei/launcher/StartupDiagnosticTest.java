package dev.mikoto2000.rei.launcher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StartupDiagnosticTest {
  @TempDir Path directory;

  @Test
  void aMailboxReadsOnlyTheReportForItsOwnLaunch() throws Exception {
    try (var first = StartupDiagnostic.Attempt.create(directory);
        var second = StartupDiagnostic.Attempt.create(directory)) {
      var pending = first.directory().resolve("pending");
      Files.writeString(pending, "incomplete");
      assertThat(first.read()).isNull();
      Files.delete(pending);

      var firstReport = missing("primary");
      var secondReport = missing("secondary");
      assertThat(firstReport.publish(first.directory())).isTrue();
      assertThat(first.read()).isEqualTo(firstReport);
      assertThat(second.read()).isNull();
      assertThat(secondReport.publish(second.directory())).isTrue();
      assertThat(second.read()).isEqualTo(secondReport);
      assertThat(first.read()).isEqualTo(firstReport);

      assertPrivateAccess(first.directory(), true);
      assertPrivateAccess(first.directory().resolve("failure"), false);
    }
    try (var next = StartupDiagnostic.Attempt.create(directory)) {
      assertThat(next.read()).isNull();
    }
  }

  @Test
  void missingLogOrInvalidMailboxCannotPassThroughArbitraryText() throws Exception {
    var diagnosis =
        new StartupDiagnostic(
            StartupDiagnostic.Stage.CONFIGURATION,
            StartupDiagnostic.Reason.MISSING_CHAT_KEY,
            "fixture");
    assertThatThrownBy(() -> new StartupDiagnostic.Report(diagnosis, "../another.log"))
        .isInstanceOf(IllegalArgumentException.class);
    try (var attempt = StartupDiagnostic.Attempt.create(directory)) {
      Files.writeString(
          attempt.directory().resolve("failure"),
          "CONFIGURATION\nMISSING_CHAT_KEY\nnot a valid endpoint\n-");
      assertThatThrownBy(attempt::read).isInstanceOf(java.io.IOException.class);
    }
  }

  @Test
  void logsSafeExceptionLocationsWithoutMessagesOrCausesContainingInput() throws Exception {
    var marker = UUID.randomUUID().toString();
    var diagnosis =
        new StartupDiagnostic(
            StartupDiagnostic.Stage.APPLICATION, StartupDiagnostic.Reason.UNKNOWN);
    var cause = new IllegalStateException(marker, new IllegalArgumentException(marker));
    var report = diagnosis.save(directory, cause);
    var log = report.readableLog(directory, null);
    String text = Files.readString(log);
    assertThat(text)
        .contains(
            "initializing the application",
            "IllegalStateException",
            "IllegalArgumentException",
            "StartupDiagnosticTest");
    assertThat(text.contains(marker)).isFalse();
    assertPrivateAccess(log, false);
  }

  @Test
  void fallbackIsPrivateReadableAndSurvivesClosingTheMailbox() throws Exception {
    var root = Files.createDirectory(directory.resolve("data"));
    var temp = Files.createDirectory(directory.resolve("temp"));
    Files.createFile(root.resolve("logs"));
    var marker = UUID.randomUUID().toString();
    var diagnostic =
        new StartupDiagnostic(StartupDiagnostic.Stage.DISCOVERY, StartupDiagnostic.Reason.UNKNOWN);
    var report = diagnostic.save(root, new IllegalArgumentException(marker), temp);

    Path log = report.readableLog(root, temp);
    assertThat(log).isNotNull().startsWith(temp);
    assertPrivateAccess(log.getParent(), true);
    assertPrivateAccess(log, false);
    assertThat(Files.readString(log).contains(marker)).isFalse();
    try (var attempt = StartupDiagnostic.Attempt.create(temp)) {
      assertThat(report.publish(attempt.directory())).isTrue();
      assertThat(attempt.read()).isEqualTo(report);
    }
    assertThat(log).isRegularFile();
    assertThat(diagnostic.save(root, null, root.resolve("logs")).readableLog(root, temp)).isNull();
  }

  private static void assertPrivateAccess(Path path, boolean directory) throws Exception {
    var acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
    if (acl != null) {
      // Elevated Windows processes may create files with the Administrators group as owner.
      var launchUser =
          FileSystems.getDefault()
              .getUserPrincipalLookupService()
              .lookupPrincipalByName(System.getProperty("user.name"));
      assertThat(acl.getAcl())
          .isNotEmpty()
          .allMatch(
              entry -> entry.type() == AclEntryType.ALLOW && entry.principal().equals(launchUser));
    } else {
      assertThat(Files.getPosixFilePermissions(path))
          .isEqualTo(PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
    }
  }

  private static StartupDiagnostic.Report missing(String name) {
    return new StartupDiagnostic.Report(
        new StartupDiagnostic(
            StartupDiagnostic.Stage.CONFIGURATION, StartupDiagnostic.Reason.MISSING_CHAT_KEY, name),
        null);
  }
}
