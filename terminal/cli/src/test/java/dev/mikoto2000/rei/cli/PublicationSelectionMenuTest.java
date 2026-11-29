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
  @Test
  void splitRepeatedArrowsAfterReadLineNeverCancelOrPublishBeforeEnter() throws Exception {
    for (String suffix : List.of("[A", "OA", "[B", "OB")) {
      var rendered = new java.util.concurrent.CountDownLatch(1);
      var output =
          new ByteArrayOutputStream() {
            @Override
            public synchronized void write(byte[] bytes, int offset, int length) {
              super.write(bytes, offset, length);
              if (toString(StandardCharsets.UTF_8).contains("Enter 公開")) rendered.countDown();
            }
          };
      var input = new java.io.PipedInputStream();
      var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
      try (var writer = new java.io.PipedOutputStream(input);
          var terminal = new DumbTerminal(input, output)) {
        terminal.setSize(Size.of(100, 24));
        var reader = LineReaderBuilder.builder().terminal(terminal).build();
        String original = terminal.getAttributes().toString();
        var keymap = reader.getKeyMaps().get("main");
        var choice =
            executor.submit(() -> {
              assertEquals("/autonomous publish", reader.readLine("> "));
              return PublicationSelectionMenu.choose(reader, candidates());
            });
        writer.write("/autonomous publish\r".getBytes(StandardCharsets.UTF_8));
        writer.flush();
        assertTrue(rendered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        for (int index = 0; index < 3; index++) {
          writer.write(27);
          writer.flush();
          Thread.sleep(250);
          assertFalse(choice.isDone(), "Fragmented arrow cancelled the menu: " + suffix);
          writer.write(suffix.getBytes(StandardCharsets.UTF_8));
          writer.flush();
        }
        assertFalse(choice.isDone(), "Arrows selected a draft without Enter");
        writer.write('\r');
        writer.flush();
        assertEquals(
            "two", choice.get(5, java.util.concurrent.TimeUnit.SECONDS).orElseThrow().id());
        assertEquals(original, terminal.getAttributes().toString());
        org.junit.jupiter.api.Assertions.assertSame(keymap, reader.getKeyMaps().get("main"));
        var followUp = executor.submit(() -> reader.readLine("> "));
        writer.write("follow-up\r".getBytes(StandardCharsets.UTF_8));
        writer.flush();
        assertEquals("follow-up", followUp.get(5, java.util.concurrent.TimeUnit.SECONDS));
      } finally {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS));
      }
    }
  }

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
