package dev.mikoto2000.rei.copilot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Fingerprints the complete administrator-provisioned runtime directory, including dependencies.
 */
public record CopilotInstallation(
    Path directory, String treeSha256, String classifier, String version) {
  public static final String SDK_VERSION = "2.0.12";
  public static final String RUNTIME_VERSION = "1.0.125";

  public Path verify() {
    if (directory == null
        || !directory.isAbsolute()
        || !platform().equals(classifier)
        || !RUNTIME_VERSION.equals(version)
        || directory.getParent() == null
        || treeSha256 == null
        || !treeSha256.matches("[0-9a-f]{64}")) {
      throw unavailable();
    }
    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw unavailable();
    var executable = directory.resolve(wrapper());
    if (!Files.isRegularFile(executable, LinkOption.NOFOLLOW_LINKS)
        || !Files.isExecutable(executable)
        || !treeSha256.equals(treeDigest(directory))) throw unavailable();
    return executable;
  }

  public static String platform() {
    String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
    String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
    String cpu =
        switch (arch) {
          case "amd64", "x86_64" -> "x64";
          case "aarch64", "arm64" -> "arm64";
          default -> throw unavailable();
        };
    if (os.startsWith("windows")) return "win32-" + cpu;
    if (os.equals("linux")) return "linux-" + cpu;
    throw unavailable();
  }

  static String wrapper() {
    return platform().startsWith("win32-") ? "copilot-runtime.exe" : "copilot-runtime";
  }

  public static String treeDigest(Path directory) {
    try {
      if (!directory.isAbsolute() || !directory.equals(directory.toRealPath())) throw unavailable();
      MessageDigest digest = sha256();
      try (var paths = Files.walk(directory)) {
        var ordered =
            paths
                .filter(path -> !directory.equals(path))
                .limit(8193)
                .sorted(Comparator.comparing(path -> relative(directory, path)))
                .toList();
        if (ordered.size() > 8192) throw unavailable();
        for (Path path : ordered) {
          var attr =
              Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
          if (!path.equals(path.toRealPath()) || attr.isOther() || attr.isSymbolicLink())
            throw unavailable();
          if (attr.isDirectory()) continue;
          if (!attr.isRegularFile()) throw unavailable();
          digest.update(relative(directory, path).getBytes(StandardCharsets.UTF_8));
          digest.update((byte) 0);
          var contents = sha256();
          try (InputStream input =
              new DigestInputStream(
                  Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS), contents)) {
            input.transferTo(java.io.OutputStream.nullOutputStream());
          }
          digest.update(contents.digest());
        }
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (IOException | java.io.UncheckedIOException failure) {
      throw unavailable();
    }
  }

  private static String relative(Path root, Path path) {
    return root.relativize(path).toString().replace(java.io.File.separatorChar, '/');
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  private static IllegalStateException unavailable() {
    return new IllegalStateException("Copilot runtime identity unavailable");
  }
}
