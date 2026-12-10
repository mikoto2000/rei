package dev.mikoto2000.rei.subagent.delegation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

/** Rejects linked or redirected configuration paths and bounds reads before parsing. */
final class DelegationConfigFiles {
  static final int MAX_BYTES = 256 * 1024;
  private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;

  private DelegationConfigFiles() {}

  static void directory(Path path) throws IOException {
    var cursor = path.getRoot();
    if (cursor == null) throw new IOException("UNSAFE_CONFIG_PATH");
    for (Path part : path) {
      cursor = cursor.resolve(part);
      var attributes = Files.readAttributes(cursor, BasicFileAttributes.class, NOFOLLOW);
      if (!attributes.isDirectory()
          || attributes.isSymbolicLink()
          || attributes.isOther()
          || !cursor.equals(cursor.toRealPath())) throw new IOException("UNSAFE_CONFIG_PATH");
    }
  }

  static byte[] read(Path path) throws IOException {
    var parent = path.getParent();
    if (parent == null) throw new IOException("UNSAFE_CONFIG_PATH");
    directory(parent);
    var before = attributes(path);
    byte[] bytes;
    try (var input = Files.newInputStream(path, NOFOLLOW)) {
      bytes = input.readNBytes(MAX_BYTES + 1);
    }
    directory(parent);
    var after = attributes(path);
    if (bytes.length > MAX_BYTES
        || bytes.length != before.size()
        || before.size() != after.size()
        || !Objects.equals(before.fileKey(), after.fileKey())
        || !before.lastModifiedTime().equals(after.lastModifiedTime()))
      throw new IOException("CONFIG_CHANGED_DURING_READ");
    return bytes;
  }

  private static BasicFileAttributes attributes(Path path) throws IOException {
    var value = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW);
    if (!value.isRegularFile()
        || value.isSymbolicLink()
        || value.isOther()
        || value.size() > MAX_BYTES
        || !path.equals(path.toRealPath())) throw new IOException("UNSAFE_CONFIG_FILE");
    return value;
  }
}
