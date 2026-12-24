package dev.mikoto2000.rei.copilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CopilotRuntimeTest {
  @TempDir Path root;

  @Test
  @org.junit.jupiter.api.parallel.ResourceLock(
      org.junit.jupiter.api.parallel.Resources.SYSTEM_PROPERTIES)
  void nativeImageRejectsCopilotBeforeInstallationOrSpawn() {
    String key = "org.graalvm.nativeimage.imagecode";
    String previous = System.setProperty(key, "runtime");
    try {
      assertThatThrownBy(
              () -> CopilotRuntime.owned(null, null, java.time.Duration.ZERO, () -> false))
          .isInstanceOfSatisfying(
              dev.mikoto2000.rei.toolcontract.DelegationProblem.class,
              problem ->
                  assertThat(problem.code())
                      .isEqualTo(
                          dev.mikoto2000.rei.toolcontract.DelegationProblem.Code
                              .CAPABILITY_UNVERIFIED));
    } finally {
      if (previous == null) System.clearProperty(key);
      else System.setProperty(key, previous);
    }
  }

  @Test
  void missingRuntimeCannotFallBackToPathOrStartDefaultRuntime() {
    var installation =
        new CopilotInstallation(root.resolve("missing"), "0".repeat(64), "win32-x64", "1.0.125");
    assertThatThrownBy(installation::verify).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void identityIncludesDependenciesAndDetectsAddedFiles() throws Exception {
    var wrapper = Files.writeString(root.resolve(CopilotInstallation.wrapper()), "fixture");
    assertThat(wrapper.toFile().setExecutable(true, true)).isTrue();
    var library = Files.writeString(root.resolve("runtime.node"), "native");
    var digest = CopilotInstallation.treeDigest(root);
    var installation =
        new CopilotInstallation(root, digest, CopilotInstallation.platform(), "1.0.125");
    assertThat(installation.verify()).isEqualTo(wrapper);
    Files.writeString(library, "changed");
    assertThatThrownBy(installation::verify).isInstanceOf(IllegalStateException.class);
    Files.writeString(library, "native");
    Files.writeString(root.resolve("extra"), "shadow");
    assertThatThrownBy(installation::verify).isInstanceOf(IllegalStateException.class);
  }

  static CopilotRuntime peer(String mode, java.util.function.BooleanSupplier stopped) {
    return peer(mode, stopped, null);
  }

  static CopilotRuntime peer(
      String mode, java.util.function.BooleanSupplier stopped, String token) {
    return peer(mode, stopped, token, "-");
  }

  static CopilotRuntime peer(
      String mode, java.util.function.BooleanSupplier stopped, String token, String archive) {
    boolean windows = System.getProperty("os.name").startsWith("Windows");
    var executable = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
    String cp =
        java.util.stream.Stream.of(
                CopilotRuntimePeer.class,
                com.fasterxml.jackson.databind.ObjectMapper.class,
                com.fasterxml.jackson.core.JsonFactory.class,
                com.fasterxml.jackson.annotation.JsonProperty.class)
            .map(type -> {
              try {
                return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString();
              } catch (java.net.URISyntaxException invalid) {
                throw new AssertionError(invalid);
              }
            })
            .distinct()
            .collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
    return new CopilotRuntime(
        executable,
        java.util.List.of("-cp", cp, CopilotRuntimePeer.class.getName(), mode, archive),
        "1.0.125",
        token,
        java.time.Duration.ofSeconds(15),
        stopped);
  }

  @Test
  void sdkHandshakesAndClearsTheOwnedHome() {
    Path isolated;
    try (var runtime = peer("success", () -> false)) {
      isolated = runtime.home();
      runtime.start();
      assertThat(runtime.await(runtime.client().listModels()).getFirst().id())
          .isEqualTo("fixture-model");
      assertThat(runtime.await(runtime.client().getAuthStatus()).getLogin()).isEqualTo("fixture");
    }
    assertThat(isolated).doesNotExist();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"version", "protocol"})
  void mismatchClosesTheRuntime(String mode) {
    try (var runtime = peer(mode, () -> false)) {
      assertThatThrownBy(runtime::start)
          .isInstanceOfAny(
              IllegalStateException.class, dev.mikoto2000.rei.toolcontract.DelegationProblem.class);
    }
  }
}
