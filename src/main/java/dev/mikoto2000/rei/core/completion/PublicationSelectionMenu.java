package dev.mikoto2000.rei.core.completion;

import java.util.List;
import java.util.Optional;
import org.jline.reader.LineReader;

/** Explicit user selection of an immutable draft revision, never a model-facing operation. */
public final class PublicationSelectionMenu {
  private PublicationSelectionMenu() {}

  public record Candidate(String id, String target, int revision, String text) {}

  public static Optional<Candidate> choose(LineReader reader, List<Candidate> candidates) {
    if (!(reader instanceof org.jline.reader.impl.LineReaderImpl input) || candidates.isEmpty())
      return Optional.empty();
    var terminal = reader.getTerminal();
    var keys = new org.jline.keymap.KeyMap<org.jline.reader.Binding>();
    keys.setNomatch(new org.jline.reader.Reference("ignore"));
    keys.setUnicode(new org.jline.reader.Reference("ignore"));
    keys.setAmbiguousTimeout(
        org.jline.reader.impl.ReaderUtils.getLong(reader, LineReader.AMBIGUOUS_BINDING, 1000));
    keys.bind(new org.jline.reader.Reference("up"), "\033[A", "\033OA");
    keys.bind(new org.jline.reader.Reference("down"), "\033[B", "\033OB");
    var up = org.jline.keymap.KeyMap.key(terminal, org.jline.utils.InfoCmp.Capability.key_up);
    var down = org.jline.keymap.KeyMap.key(terminal, org.jline.utils.InfoCmp.Capability.key_down);
    if (up != null) keys.bind(new org.jline.reader.Reference("up"), up);
    if (down != null) keys.bind(new org.jline.reader.Reference("down"), down);
    keys.bind(new org.jline.reader.Reference("next"), "\033[6~");
    keys.bind(new org.jline.reader.Reference("previous"), "\033[5~");
    keys.bind(new org.jline.reader.Reference("publish"), "\r", "\n");
    keys.bind(new org.jline.reader.Reference("cancel"), "\033", "\003", "\004");
    var display = new org.jline.utils.Display(terminal, false);
    // readLine consumes CR while a CRLF command can leave LF queued for this menu.
    boolean commandCarriageReturn = "\r".equals(input.getLastBinding());
    var original = terminal.enterRawMode();
    int cursor = 0, offset = 0;
    try {
      terminal.puts(org.jline.utils.InfoCmp.Capability.keypad_xmit);
      while (true) {
        int width = Math.max(1, terminal.getColumns() - 1), rows = Math.max(6, terminal.getRows());
        int count = Math.min(candidates.size(), Math.min(4, Math.max(1, rows / 4)));
        int first = Math.max(0, Math.min(cursor, candidates.size() - count));
        var lines = new java.util.ArrayList<org.jline.utils.AttributedString>();
        lines.add(
            new org.jline.utils.AttributedString("↑↓ 選択 / Enter 公開 / Esc キャンセル / PgUp・PgDn 全文スクロール")
                .columnSubSequence(0, width));
        for (int index = first; index < first + count; index++) {
          var item = candidates.get(index);
          lines.add(
              new org.jline.utils.AttributedString(
                      (index == cursor ? "> " : "  ")
                          + safe(item.text()).replace('\n', ' ')
                          + " [改訂 "
                          + item.revision()
                          + "]")
                  .columnSubSequence(0, width));
        }
        var selected = candidates.get(cursor);
        var preview =
            wrap(
                "投稿先: "
                    + selected.target()
                    + "\n改訂: "
                    + selected.revision()
                    + "\n公開する全文:\n"
                    + selected.text(),
                width);
        int height = Math.max(1, rows - lines.size() - 1);
        offset = Math.min(offset, Math.max(0, preview.size() - height));
        lines.addAll(preview.subList(offset, Math.min(preview.size(), offset + height)));
        display.resize(org.jline.terminal.Size.of(width + 1, rows));
        display.update(lines, 0);
        terminal.flush();
        var binding = input.readBinding(keys);
        if (commandCarriageReturn) {
          commandCarriageReturn = false;
          if ("\n".equals(input.getLastBinding())) continue;
        }
        if (!(binding instanceof org.jline.reader.Reference action)) return Optional.empty();
        switch (action.name()) {
          case "up" -> {
            cursor = Math.floorMod(cursor - 1, candidates.size());
            offset = 0;
          }
          case "down" -> {
            cursor = (cursor + 1) % candidates.size();
            offset = 0;
          }
          case "next" -> offset = Math.min(Math.max(0, preview.size() - height), offset + height);
          case "previous" -> offset = Math.max(0, offset - height);
          case "publish" -> {
            return Optional.of(candidates.get(cursor));
          }
          case "cancel" -> {
            return Optional.empty();
          }
          default -> {}
        }
      }
    } catch (org.jline.reader.EndOfFileException
        | org.jline.reader.UserInterruptException cancelled) {
      return Optional.empty();
    } finally {
      try {
        display.update(List.of(), 0);
        terminal.puts(org.jline.utils.InfoCmp.Capability.keypad_local);
        terminal.flush();
      } finally {
        terminal.setAttributes(original);
      }
    }
  }

  private static String safe(String text) {
    return text.replace("\r\n", "\n")
        .replace('\r', '\n')
        .replaceAll("[\\p{Cntrl}&&[^\\n]]|\\p{Cf}", " ");
  }

  private static List<org.jline.utils.AttributedString> wrap(String text, int width) {
    var result = new java.util.ArrayList<org.jline.utils.AttributedString>();
    for (String line : safe(text).split("\n", -1)) {
      var value = new org.jline.utils.AttributedString(line);
      if (value.columnLength() == 0) result.add(value);
      for (int start = 0; start < value.columnLength(); start += width)
        result.add(value.columnSubSequence(start, Math.min(value.columnLength(), start + width)));
    }
    return result;
  }
}
