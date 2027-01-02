package dev.mikoto2000.rei.workflow;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 手順書の厳格な JSON 読み取り。ブラウザ側の strictJson.ts と同じ規則を適用する。 */
final class WorkflowJson {
  private static final int MAX_BYTES = 64 * 1024;
  private static final int MAX_DEPTH = 8;

  /** 位置情報を保持した JSON ノード。 */
  record Node(Value value, int offset, int end) {}

  /** JSON の値。オブジェクトは挿入順を保つ Map で表す。 */
  sealed interface Value permits Text, NumberValue, Bool, Null, ArrayValue, ObjectValue {}

  record Text(String value) implements Value {}

  record NumberValue(double value) implements Value {}

  record Bool(boolean value) implements Value {}

  record Null() implements Value {}

  record ArrayValue(List<Node> items) implements Value {}

  record ObjectValue(Map<String, Node> fields) implements Value {}

  /** 読み取りまたは構造の誤りを通知する例外。 */
  static final class Failure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient WorkflowDiagnostic diagnostic;

    Failure(WorkflowDiagnostic diagnostic) {
      super(diagnostic.message());
      this.diagnostic = diagnostic;
    }

    WorkflowDiagnostic diagnostic() {
      return diagnostic;
    }
  }

  /** 外部から直接インスタンス化させないためのコンストラクター。 */
  private WorkflowJson() {}

  static Node read(String source) {
    if (source == null) throw new Failure(new WorkflowDiagnostic("$", "JSON 文書が必要です。"));
    if (source.startsWith("\uFEFF"))
      throw new Failure(new WorkflowDiagnostic("$", "JSON 文字列の先頭に BOM は置けません。（1 行 1 列）"));
    if (source.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
      throw new Failure(new WorkflowDiagnostic("$", "JSON は UTF-8 で 64 KiB までです。"));
    var reader = new JsonReader(source);
    var root = reader.readValue("$", 1);
    reader.skipWhitespace();
    if (reader.offset != source.length())
      reader.fail("$", "JSON 文書の後に余分な文字があります。", reader.offset);
    return root;
  }

  static String fieldPath(String path, String key) {
    return key.matches("[a-zA-Z_$][a-zA-Z0-9_$]*") ? path + "." + key : path + "[" + key + "]";
  }

  private static final class JsonReader {
    private final String source;
    private int offset;

    JsonReader(String source) {
      this.source = source;
    }

    Node readValue(String path, int depth) {
      skipWhitespace();
      int start = offset;
      if (offset >= source.length()) fail(path, "JSON の値が必要です。", offset);
      char c = source.charAt(offset);
      Value value;
      if (c == '{') {
        checkDepth(path, depth, start);
        value = readObject(path, depth);
      } else if (c == '[') {
        checkDepth(path, depth, start);
        value = readArray(path, depth);
      } else if (c == '"') {
        value = new Text(readString(path));
      } else {
        value = readPrimitive(path);
      }
      return new Node(value, start, offset);
    }

    private Value readObject(String path, int depth) {
      Map<String, Node> fields = new LinkedHashMap<>();
      offset++;
      skipWhitespace();
      if (consume('}')) return new ObjectValue(fields);
      do {
        skipWhitespace();
        int keyStart = offset;
        String key = readString(path);
        String memberPath = fieldPath(path, key);
        if (fields.containsKey(key)) fail(memberPath, "キーが重複しています。", keyStart);
        skipWhitespace();
        if (!consume(':')) fail(memberPath, "「:」が必要です。", offset);
        fields.put(key, readValue(memberPath, depth + 1));
        skipWhitespace();
        if (consume('}')) return new ObjectValue(fields);
      } while (consume(','));
      fail(path, "「,」または「}」が必要です。", offset);
      throw new IllegalStateException();
    }

    private Value readArray(String path, int depth) {
      List<Node> items = new ArrayList<>();
      offset++;
      skipWhitespace();
      if (consume(']')) return new ArrayValue(items);
      do {
        items.add(readValue(path + "[" + items.size() + "]", depth + 1));
        skipWhitespace();
        if (consume(']')) return new ArrayValue(items);
      } while (consume(','));
      fail(path, "「,」または「]」が必要です。", offset);
      throw new IllegalStateException();
    }

    private String readString(String path) {
      int start = offset;
      if (offset >= source.length() || source.charAt(offset) != '"')
        fail(path, "有効な JSON 文字列が必要です。", offset);
      offset++;
      StringBuilder out = new StringBuilder();
      while (offset < source.length()) {
        char c = source.charAt(offset);
        if (c == '"') {
          offset++;
          String result = out.toString();
          if (containsLoneSurrogate(result))
            fail(path, "不正な Unicode サロゲートが含まれています。", start);
          return result;
        }
        if (c == '\\') {
          offset++;
          if (offset >= source.length()) fail(path, "有効な JSON 文字列が必要です。", start);
          char esc = source.charAt(offset++);
          switch (esc) {
            case '"', '\\', '/' -> out.append(esc);
            case 'b' -> out.append('\b');
            case 'f' -> out.append('\f');
            case 'n' -> out.append('\n');
            case 'r' -> out.append('\r');
            case 't' -> out.append('\t');
            case 'u' -> {
              if (offset + 4 > source.length())
                fail(path, "有効な JSON 文字列が必要です。", start);
              int code = 0;
              for (int i = 0; i < 4; i++) {
                int digit = Character.digit(source.charAt(offset + i), 16);
                if (digit < 0) fail(path, "有効な JSON 文字列が必要です。", start);
                code = (code << 4) | digit;
              }
              offset += 4;
              out.append((char) code);
            }
            default -> fail(path, "有効な JSON 文字列が必要です。", start);
          }
        } else if (c < 0x20) {
          fail(path, "有効な JSON 文字列が必要です。", start);
        } else {
          out.append(c);
          offset++;
        }
      }
      fail(path, "有効な JSON 文字列が必要です。", start);
      throw new IllegalStateException();
    }

    private Value readPrimitive(String path) {
      int start = offset;
      int end = primitiveEnd(offset);
      if (end == offset) fail(path, "JSON の値が必要です。", start);
      String token = source.substring(start, end);
      offset = end;
      return switch (token) {
        case "true" -> new Bool(true);
        case "false" -> new Bool(false);
        case "null" -> new Null();
        default -> {
          try {
            yield new NumberValue(Double.parseDouble(token));
          } catch (NumberFormatException error) {
            fail(path, "JSON の値が必要です。", start);
            throw new IllegalStateException();
          }
        }
      };
    }

    private int primitiveEnd(int start) {
      int i = start;
      if (i >= source.length()) return start;
      if (source.startsWith("true", i)) return i + 4;
      if (source.startsWith("false", i)) return i + 5;
      if (source.startsWith("null", i)) return i + 4;
      if (source.charAt(i) == '-') i++;
      if (i >= source.length()) return start;
      if (source.charAt(i) == '0') i++;
      else if (source.charAt(i) >= '1' && source.charAt(i) <= '9') {
        while (i < source.length() && isDigit(source.charAt(i))) i++;
      } else return start;
      if (i < source.length() && source.charAt(i) == '.') {
        i++;
        int fractionStart = i;
        while (i < source.length() && isDigit(source.charAt(i))) i++;
        if (i == fractionStart) return start;
      }
      if (i < source.length() && (source.charAt(i) == 'e' || source.charAt(i) == 'E')) {
        i++;
        if (i < source.length() && (source.charAt(i) == '+' || source.charAt(i) == '-')) i++;
        int exponentStart = i;
        while (i < source.length() && isDigit(source.charAt(i))) i++;
        if (i == exponentStart) return start;
      }
      return i;
    }

    private static boolean isDigit(char c) {
      return c >= '0' && c <= '9';
    }

    private void checkDepth(String path, int depth, int at) {
      if (depth > MAX_DEPTH) fail(path, "オブジェクトと配列の入れ子は 8 階層までです。", at);
    }

    private void skipWhitespace() {
      while (offset < source.length()) {
        char c = source.charAt(offset);
        if (c == ' ' || c == '\t' || c == '\r' || c == '\n') offset++;
        else break;
      }
    }

    private boolean consume(char c) {
      if (offset >= source.length() || source.charAt(offset) != c) return false;
      offset++;
      return true;
    }

    private void fail(String path, String message, int at) {
      int line = 1;
      int column = 1;
      for (int i = 0; i < at; i++) {
        char c = source.charAt(i);
        if (c == '\n' || c == '\r') {
          line++;
          column = 1;
          if (c == '\r' && i + 1 < at && source.charAt(i + 1) == '\n') i++;
        } else column++;
      }
      String withPosition = message + "（" + line + " 行 " + column + " 列）";
      throw new Failure(new WorkflowDiagnostic(path, withPosition));
    }
  }

  private static boolean containsLoneSurrogate(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (Character.isHighSurrogate(c)) {
        if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) return true;
        i++;
      } else if (Character.isLowSurrogate(c)) return true;
    }
    return false;
  }
}
