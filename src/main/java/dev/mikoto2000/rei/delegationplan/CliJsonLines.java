package dev.mikoto2000.rei.delegationplan;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Limits apply to raw bytes before UTF-8 decoding or JSON allocation. */
final class CliJsonLines {
  private CliJsonLines() {}

  private static final JsonMapper JSON =
      JsonMapper.builder(
              com.fasterxml.jackson.core.JsonFactory.builder()
                  .streamReadConstraints(
                      StreamReadConstraints.builder().maxNestingDepth(32).build())
                  .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                  .build())
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  static void read(InputStream pipe, int limit, java.util.function.Consumer<JsonNode> receive)
      throws IOException {
    read(pipe, limit, receive, JSON.reader());
  }

  static void readExactDecimals(
      InputStream pipe, int limit, java.util.function.Consumer<JsonNode> receive)
      throws IOException {
    read(
        pipe,
        limit,
        receive,
        JSON.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS));
  }

  private static void read(
      InputStream pipe,
      int limit,
      java.util.function.Consumer<JsonNode> receive,
      ObjectReader reader)
      throws IOException {
    try (var input = new BufferedInputStream(pipe)) {
      var line = new ByteArrayOutputStream();
      int total = 0;
      int count = 0;
      int ch;
      while ((ch = input.read()) != -1) {
        if (++total > limit) throw new IOException("CLI stdout limit");
        if (ch != '\n') {
          if (line.size() >= Math.min(limit, 256 * 1024)) throw new IOException("CLI event limit");
          line.write(ch);
          continue;
        }
        if (++count > 4096) throw new IOException("CLI event count");
        String decoded =
            StandardCharsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(line.toByteArray()))
                .toString();
        line.reset();
        JsonNode event = reader.readTree(decoded);
        if (event == null || !event.isObject()) throw new IOException("Invalid CLI event");
        receive.accept(event);
      }
      if (line.size() != 0) throw new IOException("Incomplete CLI event");
    }
  }
}
