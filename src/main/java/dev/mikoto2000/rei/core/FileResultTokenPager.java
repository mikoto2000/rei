package dev.mikoto2000.rei.core;

import dev.mikoto2000.rei.core.contextbudget.TokenEstimator;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException;
import dev.mikoto2000.rei.toolcontract.ToolReadRejectedException;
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
      BiFunction<Tools.ReadFileResult, Integer, Tools.ReadFileResult> prefix) {
    static Entry fixed(Tools.ReadFileResult result) {
      return new Entry(result, 0, null);
    }

    Tools.ReadFileResult at(int quota) {
      return quota >= units ? result : prefix.apply(result, quota);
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
    var page = find(entries, tokens, symbols);
    if (page != null) return page;

    // Candidates are optional. Drop only tails, preserving their order and exact selectors.
    int candidates =
        entries.stream().mapToInt(entry -> entry.result().candidates().size()).max().orElse(0);
    var required = entries;
    for (int limit = candidates - 1; limit >= 0; limit--) {
      int keep = limit;
      required = entries.stream().map(entry -> entry.withCandidateLimit(keep)).toList();
      page = find(required, tokens, symbols);
      if (page != null) return page;
    }
    if (find(required, Integer.MAX_VALUE, symbols) == null)
      throw new FileResultBudgetExceededException();
    throw new ToolReadRejectedException(
        "CONTEXT_BUDGET_INSUFFICIENT",
        "Result metadata and a prefix of every file exceed the token budget; narrow the file"
            + " batch or metadata. The host reserves context headroom for the next read.");
  }

  private List<Tools.ReadFileResult> find(List<Entry> entries, int tokens, boolean symbols)
      throws IOException {
    var full = entries.stream().map(Entry::result).toList();
    if (fits(full, tokens, symbols)) return full;

    // Equal prefix quotas, redistributing unused quotas from short files.
    int readable = (int) entries.stream().filter(entry -> entry.units() > 0).count();
    int low = readable - 1;
    int high = entries.stream().mapToInt(Entry::units).sum();
    List<Tools.ReadFileResult> best = null;
    while (low < high) {
      int middle = low + (high - low + 1) / 2;
      var attempt = prefix(entries, middle);
      if (fits(attempt, tokens, symbols)) {
        low = middle;
        best = attempt;
      } else high = middle - 1;
    }
    // Completing a source can remove its nextRead, so also probe the completion boundaries.
    for (var entry : entries) {
      int boundary = unitsAtShare(entries, entry.units());
      if (boundary <= low) continue;
      var attempt = prefix(entries, boundary);
      if (fits(attempt, tokens, symbols)) {
        low = boundary;
        best = attempt;
      }
    }
    return best;
  }

  private boolean fits(List<Tools.ReadFileResult> results, int tokens, boolean symbols)
      throws IOException {
    if (symbols
        && results.stream().mapToInt(Tools.ReadFileResult::returnedBytes).sum()
            > TextReadBudget.MAX_BYTES) return false;
    String json = CONVERTER.convert(results, List.class);
    int byteLimit = symbols ? MAX_SYMBOL_JSON_BYTES : MAX_JSON_BYTES;
    if (json.getBytes(StandardCharsets.UTF_8).length > byteLimit
        || symbols && CONSERVATIVE.text(json) > MAX_SYMBOL_TOKENS) return false;
    // The legacy UTF-8 encoder can escape additional characters. Keep that guard as well.
    if (!FileResultBudget.fits(results, byteLimit, symbols ? MAX_SYMBOL_TOKENS : Integer.MAX_VALUE))
      return false;
    return tokens == Integer.MAX_VALUE || estimator.text(json) <= tokens;
  }

  private List<Tools.ReadFileResult> prefix(List<Entry> entries, int units) {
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
      output.add(entry.at(quota));
    }
    return List.copyOf(output);
  }

  private static int unitsAtShare(List<Entry> entries, int share) {
    return entries.stream().mapToInt(entry -> Math.min(entry.units(), share)).sum();
  }

  static Entry lines(Tools.ReadFileResult result, Tools.ReadFileRequest request) {
    if (result.error() != null || result.content().isEmpty()) return Entry.fixed(result);
    int units =
        result.content().stream().mapToInt(line -> line.codePointCount(0, line.length()) + 1).sum();
    return new Entry(result, units, (original, quota) -> linePrefix(original, request, quota));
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
        "RESULT_TOKEN_BUDGET",
        result.delivery(),
        result.selection());
  }
}
