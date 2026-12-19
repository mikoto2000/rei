package dev.mikoto2000.rei.core.contextbudget;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Immutable copies of source fields. Model output is never a source field. */
public record ContextBlock(
    String id, String scope, long firstSequence, long throughSequence, long order,
    List<OriginalMessage> messages, String sha256) {
  public record Call(String id, String type, String name, String arguments) {}
  public record Result(String id, String name, String text) {}
  public record OriginalMessage(String role, String text, List<Call> calls, List<Result> results) {
    public OriginalMessage {
      calls = List.copyOf(calls);
      results = List.copyOf(results);
    }
  }

  public ContextBlock {
    messages = List.copyOf(messages);
    if (scope == null || scope.isBlank() || firstSequence < 1 || throughSequence < firstSequence
        || messages.isEmpty()) throw new IllegalArgumentException("Invalid source block");
    String body = encode(messages);
    String expected = digest(body);
    if (!expected.equals(sha256)
        || !identity(scope, firstSequence, throughSequence, expected).equals(id))
      throw new IllegalArgumentException("Source block identity mismatch");
  }

  static ContextBlock create(String scope, long first, long through, List<OriginalMessage> messages) {
    String hash = digest(encode(messages));
    return new ContextBlock(identity(scope, first, through, hash), scope, first, through, first, messages, hash);
  }

  ContextBlock at(long position) {
    return new ContextBlock(id, scope, firstSequence, throughSequence, position, messages, sha256);
  }

  public String render() {
    return "[source " + id + " scope=" + scope + " sequence=" + firstSequence + ".."
        + throughSequence + " sha256=" + sha256 + "]\n" + encode(messages) + "\n";
  }

  private static String identity(String scope, long first, long through, String hash) {
    return digest("rei-original-v1\0" + scope + "\0" + first + "\0" + through + "\0" + hash);
  }

  static String encode(Object value) {
    try {
      return dev.mikoto2000.rei.storage.StorageDatabase.JSON.writeValueAsString(value);
    } catch (java.io.IOException error) {
      throw new IllegalStateException("Cannot encode source fields", error);
    }
  }

  static String digest(String text) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
