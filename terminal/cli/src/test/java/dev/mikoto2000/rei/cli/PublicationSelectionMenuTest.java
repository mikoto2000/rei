package dev.mikoto2000.rei.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.core.completion.PublicationSelectionMenu;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jline.reader.LineReaderBuilder;
import org.jline.terminal.Size;
import org.jline.terminal.impl.DumbTerminal;
import org.junit.jupiter.api.Test;

class PublicationSelectionMenuTest {
  private List<PublicationSelectionMenu.Candidate> candidates() {
    return List.of(
        new PublicationSelectionMenu.Candidate(
            "one", "first.example / did:plc:first", 2, "最初の全文\n改行も表示"),
        new PublicationSelectionMenu.Candidate(
            "two", "second.example / did:plc:second", 5, "二番目の全文\n選択した版だけを公開"));
  }

  @Test
  void commandLineEndingCannotSelectADraftBeforeMenuInput() throws Exception {
    for (var ending : List.of("\r\n", "\r", "\n")) {
      for (var action : List.of("\033[B\r", "\033", "\r")) {
        try (var terminal =
            new DumbTerminal(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())) {
          terminal.setSize(Size.of(100, 24));
          var reader = LineReaderBuilder.builder().terminal(terminal).build();
          reader.runMacro("/autonomous publish" + ending + action);
          assertEquals("/autonomous publish", reader.readLine("> "));
          var selection = PublicationSelectionMenu.choose(reader, candidates());
          if (action.equals("\033")) assertTrue(selection.isEmpty());
          else assertEquals(action.equals("\r") ? "one" : "two", selection.orElseThrow().id());
        }
      }
    }
  }

  @Test
  void downAndEnterChooseTheDisplayedTextTargetAndRevision() throws Exception {
    var output = new ByteArrayOutputStream();
    try (var terminal = new DumbTerminal(new ByteArrayInputStream(new byte[0]), output)) {
      terminal.setSize(Size.of(100, 24));
      var original = terminal.getAttributes().toString();
      var reader = LineReaderBuilder.builder().terminal(terminal).build();
      reader.runMacro("\033[B\r");
      assertEquals(
          candidates().get(1), PublicationSelectionMenu.choose(reader, candidates()).orElseThrow());
      var rendered = output.toString(StandardCharsets.UTF_8);
      assertTrue(rendered.contains("二番目の全文"));
      assertTrue(rendered.contains("選択した版だけを公開"));
      assertTrue(rendered.contains("did:plc:second"));
      assertTrue(rendered.contains("Enter 公開"));
      assertEquals(original, terminal.getAttributes().toString());
    }
  }

  @Test
  void escapeControlCAndEofNeverChooseTheHighlightedDraft() throws Exception {
    for (var cancel : List.of("\033", "\003", "\004")) {
      try (var terminal =
          new DumbTerminal(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())) {
        terminal.setSize(Size.of(100, 24));
        var reader = LineReaderBuilder.builder().terminal(terminal).build();
        reader.runMacro("\033[B" + cancel);
        assertTrue(PublicationSelectionMenu.choose(reader, candidates()).isEmpty());
      }
    }
  }

  @Test
  void upWrapsAndAnEmptyListNeverProvidesADefault() throws Exception {
    try (var terminal =
        new DumbTerminal(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())) {
      terminal.setSize(Size.of(100, 24));
      var reader = LineReaderBuilder.builder().terminal(terminal).build();
      reader.runMacro("\033[A\r");
      assertEquals("two", PublicationSelectionMenu.choose(reader, candidates()).orElseThrow().id());
      assertTrue(PublicationSelectionMenu.choose(reader, List.of()).isEmpty());
    }
  }

  @Test
  void modelTextCannotEmitTerminalControlSequences() throws Exception {
    var output = new ByteArrayOutputStream();
    try (var terminal = new DumbTerminal(new ByteArrayInputStream(new byte[0]), output)) {
      terminal.setSize(Size.of(100, 24));
      var reader = LineReaderBuilder.builder().terminal(terminal).build();
      reader.runMacro("\r");
      var candidate =
          new PublicationSelectionMenu.Candidate("one", "safe", 1, "本文\033]52;c;PRIVATE\007");
      assertEquals(
          candidate, PublicationSelectionMenu.choose(reader, List.of(candidate)).orElseThrow());
      assertFalse(output.toString(StandardCharsets.UTF_8).contains("\033]52"));
    }
  }
}
