package dev.mikoto2000.rei.externalagent;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("integration")
class OwnedAgentProcessTest {
  @Test
  void reapsTheRootChildAndGrandchildAfterTheReadySignal() throws Exception {
    Process root = Peer.command(2).start();
    try (var tree = new ExternalAgentProcessRunner.OwnedTree(root)) {
      var signal =
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  return new BufferedReader(
                          new InputStreamReader(
                              root.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))
                      .readLine();
                } catch (java.io.IOException e) {
                  throw new java.io.UncheckedIOException(e);
                }
              },
              Thread::startVirtualThread);
      assertThat(signal.get(10, TimeUnit.SECONDS)).isEqualTo("ready");
      var descendants = root.descendants().toList();
      assertThat(descendants).hasSize(2);
      assertThat(tree.hasDescendants()).isTrue();
      tree.close();
      assertThat(root.isAlive()).isFalse();
      assertThat(descendants).noneMatch(ProcessHandle::isAlive);
    } finally {
      if (root.isAlive()) root.destroyForcibly();
    }
  }

  public static final class Peer {
    static ProcessBuilder command(int depth) throws Exception {
      var java =
          Path.of(
              System.getProperty("java.home"),
              "bin",
              System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
      var classes = Path.of(Peer.class.getProtectionDomain().getCodeSource().getLocation().toURI());
      return new ProcessBuilder(
          java.toString(),
          "-cp",
          classes.toString(),
          Peer.class.getName(),
          Integer.toString(depth));
    }

    public static void main(String[] args) throws Exception {
      int depth = Integer.parseInt(args[0]);
      if (depth == 0) {
        System.out.println("ready");
        new CountDownLatch(1).await(Duration.ofSeconds(20).toMillis(), TimeUnit.MILLISECONDS);
      } else {
        Process child = command(depth - 1).inheritIO().start();
        try {
          child.waitFor(20, TimeUnit.SECONDS);
        } finally {
          if (child.isAlive()) child.destroyForcibly();
        }
      }
    }
  }
}
