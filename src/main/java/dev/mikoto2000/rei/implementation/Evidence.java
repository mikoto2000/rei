package dev.mikoto2000.rei.implementation;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import dev.mikoto2000.rei.externalagent.ImplementationProposal;
import java.nio.charset.StandardCharsets;
import java.util.List;

final class Evidence {
  private Evidence() {}

  static final class Failure extends RuntimeException {
    final int code;

    Failure(int code) {
      super("Implementation request held");
      this.code = code;
    }
  }

  static void check(boolean condition, int code) {
    if (!condition) throw new Failure(code);
  }

  static void same(boolean condition) {
    check(condition, 6);
  }

  static void allowed(boolean condition) {
    check(condition, 3);
  }

  static void capable(boolean condition) {
    check(condition, 4);
  }

  static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(com.fasterxml.jackson.databind.MapperFeature.ALLOW_COERCION_OF_SCALARS)
          .build();

  static String json(Object v) {
    try {
      return JSON.writeValueAsString(v);
    } catch (java.io.IOException ex) {
      throw new Failure(6);
    }
  }

  static <T> T parse(String value, Class<T> type) {
    try {
      return JSON.readValue(value, type);
    } catch (java.io.IOException ex) {
      throw new Failure(2);
    }
  }

  static String sha(String text) {
    return ImplementationProposal.sha256(text.getBytes(StandardCharsets.UTF_8));
  }

  static String hash(Object... values) {
    return sha(json(List.of(values)));
  }

  static boolean valid(String id) {
    return id != null && id.matches("[A-Za-z0-9_-]{1,100}");
  }
}
