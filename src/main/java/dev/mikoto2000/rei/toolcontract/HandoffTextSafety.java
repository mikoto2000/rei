package dev.mikoto2000.rei.toolcontract;

import java.util.regex.Pattern;

/** Reject credentials or text that cannot be safely presented for a handoff review. */
public final class HandoffTextSafety {
  private static final int MAX_TEXT = 1_048_576;
  private static final Pattern URL_CREDENTIAL =
      Pattern.compile("(?i)\\b[a-z][a-z0-9+.-]*://[^/\\s?#]+@");

  public static void requireSafe(String text) {
    if (text == null
        || text.length() > MAX_TEXT
        || text.codePoints().anyMatch(HandoffTextSafety::hiddenControl)
        || URL_CREDENTIAL.matcher(text).find()
        || ExternalSourceRedactor.hasUnmaskedCredentials(text)
        || !CredentialMask.redact(text).equals(text))
      throw new IllegalArgumentException("引き継ぎの入力に機密情報または確認できない内容があります。送信を停止しました。");
  }

  private static boolean hiddenControl(int value) {
    return value != '\n'
        && value != '\r'
        && value != '\t'
        && (Character.isISOControl(value) || Character.getType(value) == Character.FORMAT);
  }

  private HandoffTextSafety() {}
}
