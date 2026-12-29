package dev.mikoto2000.rei.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.core.contextbudget.TokenEstimator;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Diagnostic;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Stage;
import dev.mikoto2000.rei.toolcontract.FileResultFailure;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FileResultBudgetDiagnosticsTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final TokenEstimator TOKENS = TokenEstimator.conservative();
  @TempDir Path root;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void identifiesBothAxesIndependentlyAtTheSerializedBoundary(boolean withBody) throws Exception {
    var result =
        new Tools.ReadFileResult(
            "PRIVATE_" + "合成".repeat(100),
            1,
            1,
            withBody ? List.of("本文 with \"quotes\" and \\backslash") : List.of(),
            false,
            null);
    byte[] encoded = JSON.writeValueAsBytes(List.of(result));
    int bytes = encoded.length;
    int tokens = TOKENS.text(new String(encoded, StandardCharsets.UTF_8));
    assertThat(FileResultBudget.fits(List.of(result), bytes, tokens)).isTrue();
    FileResultBudget.require(List.of(result), bytes, tokens, Stage.READ_SYMBOL_BATCH, 1);
    for (var expected : List.of("bytes", "tokens", "bytes_and_tokens")) {
      int byteLimit = expected.equals("tokens") ? bytes : bytes - 1;
      int tokenLimit = expected.equals("bytes") ? tokens : tokens - 1;
      var error =
          assertThrows(
              FileResultBudgetExceededException.class,
              () ->
                  FileResultBudget.require(
                      List.of(result), byteLimit, tokenLimit, Stage.READ_SYMBOL_BATCH, 1));
      assertThat(error.diagnostic())
          .isEqualTo(
              new Diagnostic(Stage.READ_SYMBOL_BATCH, byteLimit, bytes, tokenLimit, tokens, 1));
      assertThat(error.diagnostic().limit()).isEqualTo(expected);
      assertThat(error.toString()).doesNotContain("PRIVATE", "本文", "quotes");
    }
  }

  @Test
  void finalEnvelopeChecksEscapedJsonAtExactlyOneMebibyte() throws Exception {
    int limit = 1024 * 1024;
    var exact = List.of("\u0001".repeat((limit - 4) / 6));
    assertThat(JSON.writeValueAsBytes(exact)).hasSize(limit);
    assertThat(Tools.boundedFileResult(exact)).isEqualTo(exact);
    var error =
        assertThrows(
            FileResultBudgetExceededException.class,
            () -> Tools.boundedFileResult(List.of(exact.getFirst() + "a")));
    assertThat(error.diagnostic())
        .isEqualTo(new Diagnostic(Stage.FINAL_JSON, limit, limit + 1, null, null, 1));
    assertThat(error.diagnostic().limit()).isEqualTo("bytes");
    assertThrows(
        com.fasterxml.jackson.databind.JsonMappingException.class,
        () -> Tools.boundedFileResult(List.of(new Object())));
  }

  @Test
  void searchRejectionsRecordTheScopeAndTheLastReducedCandidate() throws Exception {
    var source =
        new Tools.SearchAndReadResult(
            "PRIVATE_" + "x".repeat(2048),
            List.of(),
            List.of(new Tools.ReadSection(1, 1, List.of("PRIVATE_BODY"), false)),
            null,
            false,
            false,
            "version",
            null);
    var file =
        assertThrows(
                FileResultBudgetExceededException.class,
                () -> SearchResultBudget.fit(source, 256, 8000, "UTF-8"))
            .diagnostic();
    var batch =
        assertThrows(
                FileResultBudgetExceededException.class,
                () ->
                    SearchResultBudget.fitAll(
                        List.of(source), 65536, 256, Map.of(source.path(), "UTF-8")))
            .diagnostic();
    assertThat(file.stage()).isEqualTo(Stage.SEARCH_FILE);
    assertThat(file.limit()).isEqualTo("bytes");
    assertThat(batch.stage()).isEqualTo(Stage.SEARCH_BATCH);
    assertThat(batch.limit()).isEqualTo("tokens");
    assertThat(batch.bytes()).isEqualTo(file.bytes() + 2);
    assertThat(batch.resultCount()).isEqualTo(1);
  }

  @Test
  void allEnvelopesAreShortAndContainOnlyTheRequiredFields() throws Exception {
    for (var tool : FileResultFailure.values()) {
      for (var diagnostic :
          List.of(
              new Diagnostic(Stage.FINAL_JSON, 1, 2, null, null, 1),
              new Diagnostic(Stage.SEARCH_BATCH, 2, 2, 1, 2, 1),
              new Diagnostic(Stage.SEARCH_BATCH, 1, 2, 1, 2, 1))) {
        String result = tool.result(diagnostic);
        byte[] encoded = result.getBytes(StandardCharsets.UTF_8);
        assertThat(encoded.length).isLessThanOrEqualTo(256);
        assertThat(TOKENS.text(result)).isLessThanOrEqualTo(128);
        var json = JSON.readTree(encoded);
        assertThat(json.size()).isEqualTo(6);
        assertThat(json.path("success").asBoolean()).isFalse();
        assertThat(json.path("error").asText()).isEqualTo(FileResultBudgetExceededException.CODE);
        assertThat(json.path("limit").asText()).isEqualTo(diagnostic.limit());
        assertThat(json.path("guidance").asText()).isNotBlank();
      }
    }
  }

  @Test
  void aRealSymbolBatchCanExceedBothLimitsWithBodyOrMetadataAlone() throws Exception {
    Files.writeString(root.resolve("C.java"), "class C { int value; }");
    Files.writeString(root.resolve("escaped.txt"), "\"".repeat(50000));
    var symbol =
        new Tools.ReadFileRequest(
            "C.java", null, null, null, null, null, "C#value", true, false, 0, false, null);
    var tools = new Tools();

    var withBody =
        assertThrows(
                FileResultBudgetExceededException.class,
                () ->
                    tools.readMultiFile(
                        List.of(symbol, new Tools.ReadFileRequest("escaped.txt", 1, 1)), root))
            .diagnostic();
    assertThat(withBody.stage()).isEqualTo(Stage.READ_SYMBOL_BATCH);
    assertThat(withBody.limit()).isEqualTo("bytes_and_tokens");
    assertThat(withBody.resultCount()).isEqualTo(2);

    var missing = new Tools.ReadFileRequest(("合成".repeat(65) + "/").repeat(6) + "absent.txt", 1, 1);
    var requests = new ArrayList<Tools.ReadFileRequest>();
    requests.add(symbol);
    for (int i = 1; i < 29; i++) requests.add(missing);
    var metadata =
        assertThrows(
                FileResultBudgetExceededException.class, () -> tools.readMultiFile(requests, root))
            .diagnostic();
    assertThat(metadata.stage()).isEqualTo(Stage.READ_SYMBOL_BATCH);
    assertThat(metadata.limit()).isEqualTo("bytes_and_tokens");
    assertThat(metadata.resultCount()).isEqualTo(29);
    assertThat(tools.readMultiFile(List.of(symbol), root).getFirst().error()).isNull();
  }

  @Test
  void mixedReadKeepsSuccessfulSiblingsAndClassifiesAnOversizedSymbolResult() throws Exception {
    String name = "symbol" + "a".repeat(900);
    Files.writeString(root.resolve("C.java"), "class C { int " + name + "; }");
    Files.writeString(root.resolve("small.txt"), "hello");
    var requests = new ArrayList<Tools.ReadFileRequest>();
    requests.add(
        new Tools.ReadFileRequest(
            "C.java", null, null, null, null, null, "C#" + name, true, false, 0, false, null));
    for (int i = 0; i < 20; i++) requests.add(new Tools.ReadFileRequest("small.txt", 1, 1));
    var result = new Tools().readMultiFile(requests, root);
    var failed = result.getFirst();
    assertThat(failed.error())
        .contains("file_result_budget_exceeded", "推定トークン", "行範囲")
        .doesNotContain(name);
    assertThat(failed.content()).isEmpty();
    assertThat(failed.nextRead()).isNull();
    assertThat(result.subList(1, result.size()))
        .allSatisfy(item -> {
          assertThat(item.content()).containsExactly("hello");
          assertThat(item.error()).isNull();
        });
  }
}
