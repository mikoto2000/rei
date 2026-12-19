package dev.mikoto2000.rei.context;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Plain log interpretation shared by automatic history and pre-bean startup reconciliation. */
public final class ContextLogHistory {
  private static final org.slf4j.Logger LOG =
      org.slf4j.LoggerFactory.getLogger(ContextLogHistory.class);

  public static final String BEHAVIOR_NOTIFICATION = "BEHAVIOR_NOTIFICATION";
  public static final String PROTOCOL_SPEAKER = "protocol";
  public static final String PROTOCOL_VERSION = "rei.modelMessage.historyVersion";
  public static final String PROTOCOL_FIRST = "rei.modelMessage.historyFirst";
  public static final String PROTOCOL_LAST = "rei.modelMessage.historyLast";
  public static final String PROTOCOL_COUNT = "rei.modelMessage.historyCount";

  public record Row(
      String conversationId,
      String scope,
      String speaker,
      OffsetDateTime timestamp,
      String content,
      long sequence,
      String source,
      String sourceId,
      Map<String, String> metadata) {
    public Row {
      metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
  }

  private ContextLogHistory() {}

  public static Row parse(ObjectMapper mapper, String line) throws IOException {
    var row = mapper.readValue(line, Row.class);
    if (row == null) throw new IOException("Missing conversation log record");
    return row;
  }

  public static Comparator<OffsetDateTime> timestampOrder() {
    return Comparator.nullsFirst(Comparator.naturalOrder());
  }

  public static List<Row> normalize(List<Row> input, String conversation) {
    var entries =
        input.stream()
            .filter(e -> conversation.equals(e.conversationId()))
            .sorted(Comparator.comparing(Row::timestamp, timestampOrder()))
            .toList();
    var result = new ArrayList<Row>();
    long legacy = 0;
    for (var entry : entries) {
      if (entry.sequence() == 0)
        result.add(
            new Row(
                entry.conversationId(),
                entry.scope(),
                entry.speaker(),
                entry.timestamp(),
                entry.content(),
                ++legacy,
                null,
                null,
                Map.of()));
    }
    entries.stream().filter(e -> e.sequence() > 0).forEach(result::add);
    result.sort(Comparator.comparingLong(Row::sequence));
    return List.copyOf(result);
  }

  /** Same skip policy as the cached ordinary reader, without constructing a storage-owning bean. */
  public static List<Row> read(Path directory, String conversation, ObjectMapper mapper)
      throws IOException {
    var result = new ArrayList<Row>();
    if (!Files.isDirectory(directory)) return List.of();
    try (var files = Files.list(directory)) {
      for (var file : files.filter(p -> p.toString().endsWith(".jsonl")).sorted().toList()) {
        // A startup inventory must not follow external links while constructing source proofs.
        if (Files.isSymbolicLink(file)) throw new IOException("Unsafe conversation log source");
        try (var reader = Files.newBufferedReader(file)) {
          String line;
          while ((line = reader.readLine()) != null) {
            if (line.isBlank()) continue;
            try {
              result.add(parse(mapper, line));
            } catch (IOException malformed) {
              LOG.warn("Skipping malformed conversation log line in {}", file);
            }
          }
        } catch (IOException unreadable) {
          LOG.warn("Failed to read conversation log file: {}", file, unreadable);
        }
      }
    }
    return normalize(result, conversation);
  }
}
