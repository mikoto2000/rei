package dev.mikoto2000.rei.copilot;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

final class CopilotAccounts {
  private CopilotAccounts() {}

  static String token(CopilotSettings.Account account) {
    return dev.mikoto2000.rei.toolcontract.RegisteredCredentialFile.read(
        account.credentialFile(), account.credentialSha256());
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
