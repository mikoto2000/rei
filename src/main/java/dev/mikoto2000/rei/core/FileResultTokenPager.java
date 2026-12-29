package dev.mikoto2000.rei.core;

import dev.mikoto2000.rei.core.contextbudget.TokenEstimator;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Axis;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Limit;
import dev.mikoto2000.rei.toolcontract.ToolReadRejectedException;
import dev.mikoto2000.rei.tooldelivery.FileReadContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.stream.IntStream;
import org.springframework.ai.tool.execution.DefaultToolCallResultConverter;

/** Selects contiguous, version-bound prefixes against the budget for the complete tool result. */
final class FileResultTokenPager {
  static final int MAX_JSON_BYTES = 1024 * 1024;
  private static final int MAX_SYMBOL_JSON_BYTES = 64 * 1024;
  private static final int MAX_SYMBOL_TOKENS = 8000;
  private static final String RESULT_TOKENS = "RESULT_TOKEN_BUDGET";
  private static final TokenEstimator CONSERVATIVE = TokenEstimator.conservative();
  private static final DefaultToolCallResultConverter CONVERTER =
      new DefaultToolCallResultConverter();

  private final TokenEstimator estimator;

  FileResultTokenPager(TokenEstimator estimator) {
    this.estimator = estimator;
  }

  /** The prefix function receives the original result, including its delivery notice. */
  record Entry(
      Tools.ReadFileResult result,
      int units,
      BiFunction<Tools.ReadFileResult, Integer, Tools.ReadFileResult> prefix,
      int resumedLineEnd) {
    Entry(
        Tools.ReadFileResult result,
        int units,
        BiFunction<Tools.ReadFileResult, Integer, Tools.ReadFileResult> prefix) {
      this(result, units, prefix, 0);
    }

    Entry withResult(Tools.ReadFileResult value) {
      return new Entry(value, units, prefix, resumedLineEnd);
    }

    static Entry fixed(Tools.ReadFileResult result) {
      return new Entry(result, 0, null);
    }

    Tools.ReadFileResult at(int quota) {
      return quota >= units ? result : prefix.apply(result, quota);
    }

    Tools.ReadFileResult at(int quota, String reason) {
      return quota >= units ? result : withReason(at(quota), reason);
    }

    Entry withCandidateLimit(int limit) {
      if (result.candidates().size() <= limit) return this;
      return fixed(
          new Tools.ReadFileResult(
              result.path(),
              result.startLine(),
              result.endLine(),
              result.content(),
              true,
              result.error(),
              result.version(),
              result.nextRead(),
              result.returnedBytes(),
              result.symbol(),
              result.candidates().subList(0, limit),
              result.ownerOverview(),
              result.truncationReason(),
              result.delivery(),
              result.selection()));
    }
  }

  List<Tools.ReadFileResult> page(
      List<Tools.ReadFileResult> results, List<Tools.ReadFileRequest> requests, int tokens)
      throws IOException {
    if (results.size() != requests.size()) throw new IOException("Invalid file result association");
    var entries =
        IntStream.range(0, results.size())
            .mapToObj(index -> lines(results.get(index), requests.get(index)))
            .toList();
    return page(entries, tokens, false);
  }

  List<Tools.ReadFileResult> page(List<Entry> entries, int tokens, boolean symbols)
      throws IOException {
    var budget = new Budget(tokens, symbols, estimator);
    var page = find(entries, budget);
    if (page.rows() != null) return selected(page);

    // Candidates are optional. Drop only tails, preserving their order and exact selectors.
    int candidates =
        entries.stream().mapToInt(entry -> entry.result().candidates().size()).max().orElse(0);
    var required = entries;
    for (int limit = candidates - 1; limit >= 0; limit--) {
      int keep = limit;
      required = entries.stream().map(entry -> entry.withCandidateLimit(keep)).toList();
      page = find(required, budget);
      if (page.rows() != null) return selected(page);
    }
    var hard = find(required, new Budget(Integer.MAX_VALUE, symbols, estimator));
    if (hard.rows() == null) {
      FileReadContext.constrainedBy(hard.limit());
      throw new FileResultBudgetExceededException(hard.limit());
    }
    FileReadContext.constrainedBy(page.limit());
    throw new ToolReadRejectedException(
        "CONTEXT_BUDGET_INSUFFICIENT",
        "Result metadata and a prefix of every file exceed the token budget; narrow the file"
            + " batch or metadata. The host reserves context headroom for the next read.");
  }

  private static List<Tools.ReadFileResult> selected(Page page) {
    FileReadContext.constrainedBy(page.limit());
    return page.rows();
  }

  private record Page(List<Tools.ReadFileResult> rows, Limit limit) {}

  private Page find(List<Entry> entries, Budget budget) throws IOException {
    var page = find(entries, budget, RESULT_TOKENS);
    if (page.limit() == null) return page;
    String reason =
        switch (page.limit().axis()) {
          case SOURCE_BYTES -> "SOURCE_BYTE_BUDGET";
          case JSON_BYTES -> "RESULT_BYTE_BUDGET";
          case CONSERVATIVE_TOKENS, DELIVERY_TOKENS -> RESULT_TOKENS;
        };
    if (reason.equals(RESULT_TOKENS)) return page;
    if (page.rows() != null) {
      var labeled = page.rows().stream().map(row -> withReason(row, reason)).toList();
      if (budget.exceeded(labeled) == null) return new Page(labeled, page.limit());
    }
    // The diagnostic label is part of the JSON and must fit the same limits as the source.
    var labeled = find(entries, budget, reason);
    return labeled.rows() == null ? labeled : new Page(labeled.rows(), page.limit());
  }

  private Page find(List<Entry> entries, Budget budget, String reason) throws IOException {
    var full = entries.stream().map(Entry::result).toList();
    var fullLimit = budget.exceeded(full);
    if (fullLimit == null) return new Page(full, null);

    int readable = (int) entries.stream().filter(entry -> entry.units() > 0).count();
    if (readable == 0) return new Page(null, fullLimit);

    int low = readable - 1;
    for (int index = 0; index < entries.size(); index++) {
      var entry = entries.get(index);
      // Both completing a result and resetting a resumed line's offset can shrink its envelope.
      low = fittingBoundary(entries, budget, reason, index, entry.resumedLineEnd(), low);
      low = fittingBoundary(entries, budget, reason, index, entry.units(), low);
    }
    int high = entries.stream().mapToInt(Entry::units).sum() - 1;
    while (low < high) {
      int middle = low + (high - low + 1) / 2;
      if (budget.exceeded(prefix(entries, middle, reason)) == null) low = middle;
      else high = middle - 1;
    }
    var blocked = budget.exceeded(prefix(entries, low + 1, reason));
    if (low >= readable) return new Page(prefix(entries, low, reason), blocked);

    // With a tight budget, finishing a short declaration can be cheaper than a symbol cursor,
    // even when another file must stop immediately after completing a resumed line.
    var minimal = new ArrayList<Tools.ReadFileResult>(entries.size());
    for (var entry : entries) minimal.add(minimalPrefix(entry, budget, blocked.axis(), reason));
    var minimalLimit = budget.exceeded(minimal);
    return minimalLimit == null
        ? new Page(List.copyOf(minimal), blocked)
        : new Page(null, minimalLimit);
  }

  private int fittingBoundary(
      List<Entry> entries, Budget budget, String reason, int index, int quota, int low)
      throws IOException {
    if (quota == 0) return low;
    int boundary = unitsAtShare(entries, quota - 1);
    // Find the first allocation that gives this entry the required quota in its round.
    for (int earlier = 0; earlier <= index; earlier++)
      if (entries.get(earlier).units() >= quota) boundary++;
    if (boundary > low && budget.exceeded(prefix(entries, boundary, reason)) == null)
      return boundary;
    return low;
  }

  private Tools.ReadFileResult minimalPrefix(Entry entry, Budget budget, Axis axis, String reason)
      throws IOException {
    if (entry.units() <= 1) return entry.result();
    var shortest = entry.at(1, reason);
    var shortestCost = budget.cost(shortest, axis);
    if (entry.resumedLineEnd() > 1) {
      var completeLine = entry.at(entry.resumedLineEnd(), reason);
      var lineCost = budget.cost(completeLine, axis);
      if (lineCost.lessThan(shortestCost)) {
        shortest = completeLine;
        shortestCost = lineCost;
      }
    }
    return budget.cost(entry.result(), axis).lessThan(shortestCost) ? entry.result() : shortest;
  }

  private record Budget(int tokens, boolean symbols, TokenEstimator estimator) {
    Limit exceeded(List<Tools.ReadFileResult> results) throws IOException {
      if (symbols) {
        int bytes = results.stream().mapToInt(Tools.ReadFileResult::returnedBytes).sum();
        if (bytes > TextReadBudget.MAX_BYTES)
          return new Limit(Axis.SOURCE_BYTES, TextReadBudget.MAX_BYTES, bytes);
      }
      String json = CONVERTER.convert(results, List.class);
      int byteLimit = symbols ? MAX_SYMBOL_JSON_BYTES : MAX_JSON_BYTES;
      int bytes = json.getBytes(StandardCharsets.UTF_8).length;
      if (bytes > byteLimit) return new Limit(Axis.JSON_BYTES, byteLimit, bytes);
      if (symbols) {
        int conservative = CONSERVATIVE.text(json);
        if (conservative > MAX_SYMBOL_TOKENS)
          return new Limit(Axis.CONSERVATIVE_TOKENS, MAX_SYMBOL_TOKENS, conservative);
      }
      // The legacy UTF-8 encoder can escape additional characters. Keep that guard as well.
      var legacy =
          FileResultBudget.exceeded(
              results, byteLimit, symbols ? MAX_SYMBOL_TOKENS : Integer.MAX_VALUE);
      if (legacy != null) return legacy;
      if (tokens == Integer.MAX_VALUE) return null;
      int estimated = estimator.text(json);
      return estimated > tokens ? new Limit(Axis.DELIVERY_TOKENS, tokens, estimated) : null;
    }

    Cost cost(Tools.ReadFileResult result, Axis axis) throws IOException {
      var singleton = List.of(result);
      String json = CONVERTER.convert(singleton, List.class);
      int wireBytes = json.getBytes(StandardCharsets.UTF_8).length;
      return switch (axis) {
        case SOURCE_BYTES -> new Cost(result.returnedBytes(), 0, wireBytes);
        case JSON_BYTES ->
            new Cost(Math.max(wireBytes, FileResultBudget.encoded(singleton).length), 0, wireBytes);
        case CONSERVATIVE_TOKENS ->
            new Cost(
                Math.max(
                    TokenEstimator.conservativeUnits(json),
                    TokenEstimator.conservativeUnits(
                        new String(FileResultBudget.encoded(singleton), StandardCharsets.UTF_8))),
                0,
                wireBytes);
        case DELIVERY_TOKENS ->
            new Cost(estimator.text(json), TokenEstimator.conservativeUnits(json), wireBytes);
      };
    }
  }

  private record Cost(long measured, long conservativeUnits, int wireBytes) {
    boolean lessThan(Cost other) {
      if (measured != other.measured) return measured < other.measured;
      // Singleton estimates round separately. Equal estimates and fewer UTF-8 bytes can still
      // contribute more tokens to a batch, particularly when completing a line adds Unicode.
      if (conservativeUnits != other.conservativeUnits)
        return conservativeUnits < other.conservativeUnits;
      return wireBytes < other.wireBytes;
    }
  }

  private List<Tools.ReadFileResult> prefix(List<Entry> entries, int units, String reason) {
    int low = 0;
    int high = entries.stream().mapToInt(Entry::units).max().orElse(0);
    while (low < high) {
      int middle = low + (high - low + 1) / 2;
      if (unitsAtShare(entries, middle) <= units) low = middle;
      else high = middle - 1;
    }
    int remainder = units - unitsAtShare(entries, low);
    var output = new ArrayList<Tools.ReadFileResult>(entries.size());
    for (var entry : entries) {
      int quota = Math.min(entry.units(), low);
      if (remainder > 0 && quota < entry.units()) {
        quota++;
        remainder--;
      }
      output.add(entry.at(quota, reason));
    }
    return List.copyOf(output);
  }

  private static Tools.ReadFileResult withReason(Tools.ReadFileResult row, String reason) {
    if (!RESULT_TOKENS.equals(row.truncationReason()) || RESULT_TOKENS.equals(reason)) return row;
    return new Tools.ReadFileResult(
        row.path(),
        row.startLine(),
        row.endLine(),
        row.content(),
        row.truncated(),
        row.error(),
        row.version(),
        row.nextRead(),
        row.returnedBytes(),
        row.symbol(),
        row.candidates(),
        row.ownerOverview(),
        reason,
        row.delivery(),
        row.selection());
  }

  private static int unitsAtShare(List<Entry> entries, int share) {
    return entries.stream().mapToInt(entry -> Math.min(entry.units(), share)).sum();
  }

  static Entry lines(Tools.ReadFileResult result, Tools.ReadFileRequest request) {
    if (result.error() != null || result.content().isEmpty()) return Entry.fixed(result);
    int units =
        result.content().stream().mapToInt(line -> line.codePointCount(0, line.length()) + 1).sum();
    String first = result.content().getFirst();
    int resumedLineEnd =
        request.offset() != null && request.offset() > 0 && result.content().size() > 1
            ? Math.max(1, first.codePointCount(0, first.length()))
            : 0;
    return new Entry(
        result, units, (original, quota) -> linePrefix(original, request, quota), resumedLineEnd);
  }

  private static Tools.ReadFileResult linePrefix(
      Tools.ReadFileResult result, Tools.ReadFileRequest request, int quota) {
    var content = new ArrayList<String>();
    int partialOffset = -1;
    for (var line : result.content()) {
      if (quota <= 0) break;
      int count = line.codePointCount(0, line.length());
      if (quota >= count + 1) {
        content.add(line);
        quota -= count + 1;
      } else {
        int end = line.offsetByCodePoints(0, quota);
        content.add(line.substring(0, end));
        if (end < line.length()) partialOffset = end;
        break;
      }
    }
    if (content.size() == result.content().size() && partialOffset < 0) return result;
    int initialOffset = request.offset() == null ? 0 : request.offset();
    int nextLine = result.startLine() + content.size();
    int nextOffset = content.isEmpty() ? initialOffset : 0;
    if (partialOffset >= 0) {
      nextLine--;
      nextOffset = partialOffset + (content.size() == 1 ? initialOffset : 0);
    }
    var next =
        new Tools.ReadFileRequest(
            result.path(),
            nextLine,
            request.endLine(),
            result.version(),
            nextOffset,
            request.charset());
    if (MarkdownSectionReads.selected(request))
      next =
          MarkdownSectionReads.continueRequest(request, next, result.selection().selected().id());
    int bytes =
        content.stream().mapToInt(line -> line.getBytes(StandardCharsets.UTF_8).length + 1).sum();
    return new Tools.ReadFileResult(
        result.path(),
        result.startLine(),
        content.isEmpty() ? null : result.startLine() + content.size() - 1,
        content,
        true,
        null,
        result.version(),
        next.withPurpose(request.purpose()),
        bytes,
        result.symbol(),
        result.candidates(),
        result.ownerOverview(),
        RESULT_TOKENS,
        result.delivery(),
        result.selection());
  }
}
