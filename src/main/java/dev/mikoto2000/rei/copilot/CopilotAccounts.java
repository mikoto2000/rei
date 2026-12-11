package dev.mikoto2000.rei.copilot;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

final class CopilotAccounts {
  private CopilotAccounts() {}

  static String token(CopilotSettings.Account account) {
    byte[] bytes = null;
    try {
      Path file = account.credentialFile();
      if (file == null
          || !file.isAbsolute()
          || !file.equals(file.toRealPath())
          || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
          || !privateAccess(file)) throw revoked();
      try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        bytes = stream.readNBytes(8193);
      }
      if (bytes.length == 0
          || bytes.length > 8192
          || !digest(bytes).equals(account.credentialSha256())) throw revoked();
      var value = new String(bytes, StandardCharsets.US_ASCII).strip();
      if (!value.matches("[A-Za-z0-9_.-]{8,4096}")) throw revoked();
      return value;
    } catch (IOException | SecurityException invalid) {
      throw revoked();
    } finally {
      if (bytes != null) Arrays.fill(bytes, (byte) 0);
    }
  }

  private static boolean privateAccess(Path path) throws IOException {
    var posix =
        Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
    if (posix != null)
      return posix.readAttributes().permissions().stream()
          .allMatch(p -> p.name().startsWith("OWNER_"));
    var acl =
        Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
    if (acl == null) return false;
    var owner = acl.getOwner();
    return acl.getAcl().stream()
        .filter(e -> e.type() == AclEntryType.ALLOW)
        .allMatch(e -> {
          var name = e.principal().getName().toUpperCase(Locale.ROOT);
          return e.principal().equals(owner)
              || List.of("NT AUTHORITY\\SYSTEM", "BUILTIN\\ADMINISTRATORS").contains(name);
        });
  }

  static String digest(byte[] input) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  static String key(String... fields) {
    for (var field : fields) if (field == null || field.indexOf(0) >= 0) throw revoked();
    return digest(String.join(String.valueOf((char) 0), fields).getBytes(StandardCharsets.UTF_8));
  }

  static DelegationProblem revoked() {
    return new DelegationProblem(Code.PROFILE_REVOKED);
  }
}
