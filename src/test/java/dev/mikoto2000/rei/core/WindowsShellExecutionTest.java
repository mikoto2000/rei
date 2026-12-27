package dev.mikoto2000.rei.core;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.core.process.BackgroundProcessManager;
import dev.mikoto2000.rei.core.process.BackgroundProcessStatus;
import dev.mikoto2000.rei.core.process.RunCommandRequest;
import dev.mikoto2000.rei.core.process.RunCommandResult;
import dev.mikoto2000.rei.core.service.SystemShellService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@Tag("integration")
@EnabledOnOs(OS.WINDOWS)
class WindowsShellExecutionTest {
  @TempDir Path directory;

  private SystemShellService selected(String shell) {
    return new SystemShellService() {
      @Override
      public String resolveShell(Map<String, String> environment, String os) {
        return shell;
      }
    };
  }

  @Test
  void actualWindowsPowershellAndPwshUseSameContractInAllModes() throws Exception {
    var powershell = requiredShell("powershell");
    var pwsh = requiredShell("pwsh");
    var powershellDirectory = Files.createDirectory(directory.resolve("作業 空白 powershell"));
    var pwshDirectory = Files.createDirectory(directory.resolve("作業 空白 pwsh"));
    var powershellManager = new BackgroundProcessManager(powershell);
    var pwshManager = new BackgroundProcessManager(pwsh);
    try (AutoCloseable stopPowershell = powershellManager::shutdown;
        AutoCloseable stopPwsh = pwshManager::shutdown) {
      var powershellTools = new Tools(null, powershell, powershellManager);
      var pwshTools = new Tools(null, pwsh, pwshManager);
      runNormalMatrices(
          () -> assertNormalOperations(powershellTools, powershellManager, powershellDirectory),
          () -> assertNormalOperations(pwshTools, pwshManager, pwshDirectory));
      // Keep truncation and timeout checks serial after both workers exit.
      assertLimitsAndNativeCommand(powershellTools, powershellManager, powershellDirectory);
      assertLimitsAndNativeCommand(pwshTools, pwshManager, pwshDirectory);
    }
  }

  private SystemShellService requiredShell(String shell) {
    var service = selected(shell);
    assertEquals(
        "available",
        service.automation().environment().current().probeStatus(),
        "Required Windows shell: " + shell);
    assertTrue(Path.of(service.automation().environment().current().executable()).isAbsolute());
    assertNotEquals("unknown", service.automation().environment().current().version());
    return service;
  }

  private static void runNormalMatrices(Callable<Void> first, Callable<Void> second)
      throws InterruptedException {
    try (var workers = Executors.newFixedThreadPool(2)) {
      var results = workers.invokeAll(List.of(first, second));
      assertAll(
          "Windows shell normal operations",
          () -> results.getFirst().get(),
          () -> results.getLast().get());
    }
  }

  private static Void assertNormalOperations(
      Tools tools, BackgroundProcessManager manager, Path workingDirectory) throws Exception {
    for (String mode : List.of("foreground", "auto", "background")) {
      var location =
          finish(tools, manager, workingDirectory, "[Console]::WriteLine((Get-Location).Path)", mode);
      assertTrue(location.stdout().contains(workingDirectory.toString()), location.toString());
      var output =
          finish(
              tools,
              manager,
              workingDirectory,
              "[Console]::WriteLine('日本語; quoted value'); [Console]::Error.WriteLine('標準エラー'); exit 7",
              mode);
      assertEquals(7, output.exitCode());
      assertTrue(output.stdout().contains("日本語; quoted value"), output.toString());
      assertTrue(output.stderr().contains("標準エラー"), output.toString());
      assertEquals("started", output.execution().launchStatus());
      assertNull(output.execution().outputReadError());
      var failed =
          finish(
              tools,
              manager,
              workingDirectory,
              "Write-Error 'expected failure'; [Console]::WriteLine('must-not-run')",
              mode);
      assertNotEquals(0, failed.exitCode());
      assertFalse(failed.stdout().contains("must-not-run"));
      var missing = finish(tools, manager, workingDirectory, "rei_missing_command_abc123", mode);
      assertEquals("COMMAND_NOT_FOUND", missing.diagnosis().category(), missing.toString());
      var syntax = finish(tools, manager, workingDirectory, "if (", mode);
      assertEquals("SHELL_PARSE_ERROR", syntax.diagnosis().category(), syntax.toString());
      var input =
          finish(
              tools,
              manager,
              workingDirectory,
              "Read-Host 'input'; [Console]::WriteLine('must-not-run')",
              mode);
      assertNotEquals(0, input.exitCode());
      var nativeExit = finish(tools, manager, workingDirectory, "cmd.exe /d /c exit 9", mode);
      assertEquals(9, nativeExit.exitCode());
      var invalidOutput =
          finish(
              tools,
              manager,
              workingDirectory,
              "[Console]::OpenStandardOutput().WriteByte(255); exit 0",
              mode);
      assertEquals("OUTPUT_READ_FAILURE", invalidOutput.diagnosis().category());
      assertEquals("UNKNOWN", invalidOutput.diagnosis().outcome());
    }
    return null;
  }

  private static void assertLimitsAndNativeCommand(
      Tools tools, BackgroundProcessManager manager, Path workingDirectory) throws Exception {
    var large =
        finish(
            tools, manager, workingDirectory, "[Console]::WriteLine(('x' * 300000)); exit 0",
            "foreground");
    assertTrue(large.execution().outputTruncated());
    assertTrue(large.diagnosis().partial());
    assertTrue(large.stdout().length() < 60000);
    var managedLarge =
        finish(
            tools, manager, workingDirectory, "[Console]::WriteLine(('x' * 300000)); exit 0",
            "background");
    assertTrue(managedLarge.execution().outputTruncated());
    assertTrue(managedLarge.diagnosis().partial());
    var timeout =
        tools.runCommand(
            new RunCommandRequest("Start-Sleep 10", "foreground", 1),
            workingDirectory,
            Duration.ofMillis(1));
    assertTrue(timeout.timedOut());
    assertEquals("TIMED_OUT", timeout.diagnosis().outcome());
    assertFalse(
        tools
            .getShellEnvironment(List.of("cmd.exe"))
            .executables()
            .get("cmd.exe")
            .equals("not-found"));
  }

  private static RunCommandResult finish(
      Tools tools,
      BackgroundProcessManager manager,
      Path workingDirectory,
      String command,
      String mode)
      throws Exception {
    var result =
        tools.runCommand(
            new RunCommandRequest(command, mode, 15), workingDirectory, Duration.ofMillis(1));
    if (!result.status().equals("running")) return result;
    var completed = manager.await(result.processId(), Duration.ofSeconds(15));
    assertNotEquals(BackgroundProcessStatus.RUNNING, completed.status());
    return new RunCommandResult(
        completed.exitCode() == 0 ? "completed" : "failed",
        mode,
        "background",
        completed.exitCode(),
        String.join("\n", completed.stdout()),
        String.join("\n", completed.stderr()),
        completed.processId(),
        completed.pid(),
        false,
        completed.message(),
        completed.execution());
  }

  @Test
  void invalidWorkingDirectoryIsAnObservedStartFailureInEveryMode() throws Exception {
    var service = selected("powershell");
    var manager = new BackgroundProcessManager(service);
    var tools = new Tools(null, service, manager);
    try {
      for (String mode : List.of("foreground", "auto", "background")) {
        var failure =
            tools.runCommand(
                new RunCommandRequest("exit 0", mode, 5),
                directory.resolve("missing"),
                Duration.ofMillis(1));
        assertEquals("failed", failure.status());
        assertEquals("PROCESS_START_FAILURE", failure.diagnosis().category());
        assertTrue(
            failure.diagnosis().evidence().stream().anyMatch(e -> e.source().equals("execution")));
      }
    } finally {
      manager.shutdown();
    }
  }

  @Test
  void managedTerminalSamplesAreNotCountedAgainByRepeatedObservation() throws Exception {
    var registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    io.micrometer.core.instrument.Metrics.addRegistry(registry);
    var service = selected("powershell");
    var manager = new BackgroundProcessManager(service);
    var tools = new Tools(null, service, manager);
    try {
      for (String mode : List.of("foreground", "auto", "background")) {
        var result = finish(tools, manager, directory, "exit 0", mode);
        assertEquals(0, result.exitCode());
        if (result.processId() != null) {
          manager.status(result.processId(), 1);
          manager.await(result.processId(), Duration.ofSeconds(1));
        }
        assertEquals(
            1.0,
            registry
                .get("rei.shell.executions")
                .tag("mode", mode)
                .tag("shell", "powershell")
                .tag("outcome", "SUCCEEDED")
                .counter()
                .count());
      }
      assertTrue(
          registry.getMeters().stream()
              .flatMap(m -> m.getId().getTags().stream())
              .noneMatch(t ->
                  t.getValue().contains(directory.toString()) || t.getValue().contains("exit 0")));
    } finally {
      manager.shutdown();
      io.micrometer.core.instrument.Metrics.removeRegistry(registry);
      registry.close();
    }
  }
}
