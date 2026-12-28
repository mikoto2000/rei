package dev.mikoto2000.rei.launcher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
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

      assertOwnerOnly(first.directory(), true);
      assertOwnerOnly(first.directory().resolve("failure"), false);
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
    var log = directory.resolve("logs").resolve(report.logName());
    String text = Files.readString(log);
    assertThat(text)
        .contains(
            "initializing the application",
            "IllegalStateException",
            "IllegalArgumentException",
            "StartupDiagnosticTest");
    assertThat(text.contains(marker)).isFalse();
    assertOwnerOnly(log, false);
  }

  private static void assertOwnerOnly(Path path, boolean directory) throws Exception {
    var acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
    if (acl != null) {
      var owner = acl.getOwner();
      assertThat(acl.getAcl()).isNotEmpty().allMatch(entry -> entry.principal().equals(owner));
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
