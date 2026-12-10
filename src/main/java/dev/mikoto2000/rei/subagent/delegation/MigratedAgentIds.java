package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Set;

/** Shell migration fence. Retire after the legacy admission lane is removed in Phase 9. */
final class MigratedAgentIds {
  private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;
  private final Path directory;
  private Set<String> observed = Set.of();

  MigratedAgentIds(Path directory) {
    this.directory = directory;
  }

  Set<String> read() {
    var file = directory.resolve(".local-owners");
    if (Files.notExists(file, NOFOLLOW)) {
      if (!observed.isEmpty()
          || !Files.notExists(directory.resolve(".local-owners.lock"), NOFOLLOW))
        throw unavailable();
      return Set.of();
    }
    try {
      var text =
          StandardCharsets.UTF_8
              .newDecoder()
              .decode(ByteBuffer.wrap(DelegationConfigFiles.read(file)))
              .toString();
      var rows = text.split("\\R", -1);
      if (rows.length < 4
          || !rows[0].equals("rei.local-owners/v1")
          || !rows[rows.length - 1].isEmpty()) throw unavailable();
      String payload = String.join("\n", java.util.Arrays.copyOfRange(rows, 2, rows.length - 1));
      if (!rows[1].equals(checksum(payload))) throw unavailable();
      Set<String> ids = new HashSet<>();
      for (int i = 2; i < rows.length - 1; i++) {
        if (!ids.add(DelegationConfigLoader.id(rows[i], "owned-agent"))) throw unavailable();
      }
      if (!ids.containsAll(observed)) throw unavailable();
      observed = Set.copyOf(ids);
      return observed;
    } catch (IOException | IllegalArgumentException error) {
      throw unavailable();
    }
  }

  void include(Set<String> requested) {
    var known = read();
    if (known.containsAll(requested)) return;
    var marker = directory.resolve(".local-owners.lock");
    Path temporary = null;
    try {
      DelegationConfigFiles.directory(directory);
      try (var channel =
              FileChannel.open(
                  marker, StandardOpenOption.CREATE, StandardOpenOption.WRITE, NOFOLLOW);
          var lock = channel.lock()) {
        if (!lock.isValid()) throw unavailable();
        var file = directory.resolve(".local-owners");
        Set<String> union = new HashSet<>(Files.notExists(file, NOFOLLOW) ? known : read());
        if (!union.addAll(requested)) return;
        var payload = String.join("\n", union.stream().sorted().toList());
        var encoded = "rei.local-owners/v1\n" + checksum(payload) + "\n" + payload + "\n";
        temporary = Files.createTempFile(directory, ".local-owners-", ".tmp");
        try (var output = FileChannel.open(temporary, StandardOpenOption.WRITE, NOFOLLOW)) {
          var buffer = StandardCharsets.UTF_8.encode(encoded);
          if (buffer.remaining() > DelegationConfigFiles.MAX_BYTES) throw unavailable();
          while (buffer.hasRemaining()) output.write(buffer);
          output.force(true);
        }
        DelegationConfigFiles.directory(directory);
        Files.move(
            temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        observed = Set.copyOf(union);
      }
    } catch (IOException | java.nio.channels.OverlappingFileLockException failure) {
      throw unavailable();
    } finally {
      if (temporary != null) {
        try {
          Files.deleteIfExists(temporary);
        } catch (IOException ignored) {
          /* The unpublished temporary file is harmless. */
        }
      }
    }
  }

  private static String checksum(String text) {
    try {
      return java.util.HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static DelegationProblem unavailable() {
    return new DelegationProblem(Code.OWNERSHIP_UNAVAILABLE);
  }
}
