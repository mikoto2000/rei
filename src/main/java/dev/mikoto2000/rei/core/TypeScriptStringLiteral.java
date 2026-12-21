package dev.mikoto2000.rei.core;

import dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.Budget;
import java.util.HexFormat;

/** Decodes ECMAScript string escapes without evaluating the source. */
final class TypeScriptStringLiteral {
  private TypeScriptStringLiteral() {}

  /** Returns null for a malformed escape or a legacy decimal escape invalid in module syntax. */
  static String decode(String text, Budget budget) {
    int slash = text.indexOf('\\');
    if (slash < 0) return text;
    var decoded = new StringBuilder(text.length());
    int start = 0;
    while (slash >= 0) {
      budget.visit();
      decoded.append(text, start, slash);
      start = slash + 1;
      if (start == text.length()) return null;
      char escape = text.charAt(start++);
      switch (escape) {
        case '\r' -> {
          if (start < text.length() && text.charAt(start) == '\n') start++;
        }
        case '\n', (char) 0x2028, (char) 0x2029 -> {}
        case 'b' -> decoded.append('\b');
        case 'f' -> decoded.append('\f');
        case 'n' -> decoded.append('\n');
        case 'r' -> decoded.append('\r');
        case 't' -> decoded.append('\t');
        case 'v' -> decoded.append((char) 0x0b);
        case '0' -> {
          if (start < text.length() && text.charAt(start) >= '0' && text.charAt(start) <= '9') {
            return null;
          }
          decoded.append('\0');
        }
        case '1', '2', '3', '4', '5', '6', '7', '8', '9' -> {
          return null;
        }
        case 'x', 'u' -> {
          boolean braced = escape == 'u' && start < text.length() && text.charAt(start) == '{';
          if (braced) start++;
          int end = braced ? text.indexOf('}', start) : start + (escape == 'x' ? 2 : 4);
          if (end <= start || end > text.length()) return null;
          int value = 0;
          for (int i = start; i < end; i++) {
            budget.visit();
            char digit = text.charAt(i);
            if (!HexFormat.isHexDigit(digit)) return null;
            value = value * 16 + HexFormat.fromHexDigit(digit);
            if (value > Character.MAX_CODE_POINT) return null;
          }
          decoded.appendCodePoint(value);
          start = braced ? end + 1 : end;
        }
        default -> decoded.append(escape);
      }
      slash = text.indexOf('\\', start);
    }
    return decoded.append(text, start, text.length()).toString();
  }
}
