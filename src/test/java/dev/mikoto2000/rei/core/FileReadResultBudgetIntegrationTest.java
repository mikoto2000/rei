package dev.mikoto2000.rei.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.chat.ToolLoopSupport;
import dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration;
import dev.mikoto2000.rei.core.contextbudget.TokenEstimator;
import dev.mikoto2000.rei.core.contextbudget.ToolResultDeliveryProperties;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException;
import dev.mikoto2000.rei.toolcontract.FileResultBudgetExceededException.Axis;
import dev.mikoto2000.rei.tooldelivery.FileReadContext;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.execution.DefaultToolCallResultConverter;

class FileReadResultBudgetIntegrationTest {
  private static final String LINE =
      """
      {"path":"a.txt","startLine":1,"endLine":1}
      """;
  private static final String METHOD =
      """
      {"path":"C.java","symbol":"C#work()","purpose":"FULL"}
      """;

  @TempDir Path root;
  private final ObjectMapper json = new ObjectMapper();
  private final TokenEstimator conservative = TokenEstimator.conservative();
  private final ToolResultDeliveryProperties properties = new ToolResultDeliveryProperties();

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void sharedCapsApplyToTheWireJsonForReadsInEitherOrder(boolean tokenizerAware) throws Exception {
    var delegate = tokenizerAware ? TokenEstimator.tokenizerAware() : conservative;
    var measurements = new HashSet<String>();
    TokenEstimator estimator =
        value -> {
          if (value.startsWith("[{")) measurements.add(value);
          return delegate.text(value);
        };
    Files.writeString(root.resolve("a.txt"), "日".repeat(6000));
    Files.writeString(root.resolve("b.txt"), "small");
    Files.writeString(
        root.resolve("C.java"),
        "class C {\n void work() {}\n void large() { /*" + "語".repeat(6000) + "*/ }\n}");
    String shortLine = LINE.replace("a.txt", "b.txt");
    String largeMethod = METHOD.replace("work()", "large()");
    var ordinary = read(estimator, 60000, LINE);
    assertThat(estimator.text(wire(ordinary, 0))).isBetween(8001, 16000);

    for (var order : List.of(List.of(LINE, METHOD), List.of(METHOD, LINE))) {
      measurements.clear();
      var mixed = read(estimator, 60000, String.join(",", order));
      String wire = wire(mixed, 0);
      assertThat(measurements).contains(wire);
      var files = json.readTree(wire);
      int method = order.getFirst().equals(METHOD) ? 0 : 1;
      assertThat(files.get(method).path("truncated").asBoolean()).isFalse();
      assertThat(files.get(method).path("symbol").path("symbolId").asText()).isEqualTo("C#work()");
      assertThat(files.get(1 - method).path("nextRead").path("offset").asInt()).isPositive();
      assertThat(conservative.text(wire)).isLessThanOrEqualTo(8000);
      assertThat(wire.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(65536);
      assertThat(mixed.getMetadata()).doesNotContainKey("rei.fileReadBudgets");
    }

    properties.setPageMaxTokens(2000);
    properties.setPageTargetTokens(1200);
    for (String request :
        List.of(
            LINE,
            LINE + "," + shortLine,
            largeMethod,
            largeMethod + "," + METHOD,
            LINE + "," + largeMethod)) {
      var response = read(estimator, 60000, request);
      String wire = wire(response, 0);
      assertThat(estimator.text(wire)).isBetween(1700, 2000);
      for (var file : json.readTree(wire)) {
        assertThat(file.path("content")).isNotEmpty();
        if (file.path("truncated").asBoolean())
          assertThat(file.path("nextRead").path("expectedVersion").asText()).hasSize(64);
      }
      assertThat(response.getMetadata()).doesNotContainKey("rei.fileReadBudgets");
    }
    String overview = LINE.replace("\"endLine\":1", "\"endLine\":1,\"purpose\":\"OVERVIEW\"");
    assertThat(estimator.text(wire(read(estimator, 60000, overview + "," + METHOD), 0)))
        .isBetween(1000, 1200);
  }

  @Test
  void projectedContextAndSiblingCallsLimitOrdinaryAndSymbolPages() throws Exception {
    Files.writeString(root.resolve("a.txt"), "日".repeat(4000));
    Files.writeString(
        root.resolve("C.java"), "class C { void work() { /*" + "語".repeat(2000) + "*/ } }");
    for (int remaining : List.of(0, 255, 256, 950)) {
      var response = read(conservative, remaining, LINE, METHOD);
      for (int index = 0; index < 2; index++) {
        String wire = wire(response, index);
        var result = json.readTree(wire);
        if (remaining < 256) {
          assertThat(result.path("error").asText())
              .as("remaining=%s call=%s", remaining, index)
              .isEqualTo("CONTEXT_BUDGET_INSUFFICIENT");
        } else {
          assertThat(conservative.text(wire)).isLessThanOrEqualTo(remaining);
          assertThat(result.get(0).path("nextRead").path("expectedVersion").asText()).hasSize(64);
        }
      }
    }
    var metadata = read(conservative, 400, LINE + "," + METHOD + "," + METHOD + "," + METHOD);
    assertThat(json.readTree(wire(metadata, 0)).path("error").asText())
        .isEqualTo("CONTEXT_BUDGET_INSUFFICIENT");
    Files.writeString(root.resolve("a.txt"), "");
    String empty = wire(read(conservative, 256, LINE), 0);
    assertThat(json.readTree(empty).get(0).path("truncated").asBoolean()).isFalse();
  }

  @Test
  void generatedSymbolCursorFollowsUtf16AndCrLfAcrossPagesAndRejectsChangedVersion()
      throws Exception {
    String method = "void work() {\r\n /*" + "教材🙂\\\"\t\r\n".repeat(350) + "*/\r\n }";
    String source = "class C {\r\n " + method + "\r\n}\r\n";
    var path = Files.writeString(root.resolve("C.java"), source);
    var timestamp = Files.getLastModifiedTime(path);
    String request = METHOD;
    JsonNode firstCursor = null;
    int offset = 0;
    int pages = 0;
    String version = null;
    do {
      var wire = wire(read(conservative, 950, request), 0);
      var result = json.readTree(wire).get(0);
      var cursor = result.path("nextRead");
      int stop = cursor.isObject() ? cursor.path("symbolOffset").asInt() : method.length();
      assertThat(stop).isGreaterThan(offset).isLessThanOrEqualTo(method.length());
      if (stop < method.length()) {
        assertThat(Character.isLowSurrogate(method.charAt(stop))).isFalse();
        assertThat(method.charAt(stop) == '\n' && method.charAt(stop - 1) == '\r').isFalse();
      }
      String expected = method.substring(offset, stop);
      assertThat(result.path("content")).isEqualTo(json.valueToTree(expected.lines().toList()));
      assertThat(result.path("returnedBytes").asInt())
          .isEqualTo(expected.getBytes(StandardCharsets.UTF_8).length);
      if (version == null) version = result.path("version").asText();
      assertThat(result.path("version").asText()).isEqualTo(version);
      if (cursor.isObject()) {
        assertThat(cursor.path("purpose").asText()).isEqualTo("FULL");
        assertThat(cursor.path("expectedVersion").asText()).isEqualTo(version);
        assertThat(result.path("continuationInstruction").asText()).contains("nextRead unchanged");
        if (firstCursor == null) firstCursor = cursor;
      }
      assertThat(++pages).isLessThan(25);
      offset = stop;
      request = cursor.isObject() ? cursor.toString() : null;
    } while (request != null);
    assertThat(firstCursor).isNotNull();
    Files.writeString(path, source.replace("教材", "材料"));
    Files.setLastModifiedTime(path, timestamp);
    var stale = json.readTree(wire(read(conservative, 950, firstCursor.toString()), 0)).get(0);
    assertThat(stale.path("error").asText()).contains("version");
    assertThat(stale.path("nextRead").isNull()).isTrue();
  }

  @Test
  void ambiguityKeepsWholeCandidatesAndHardMetadataOverflowRetainsItsException() throws Exception {
    Files.writeString(
        root.resolve("C.java"),
        "class C {\n"
            + IntStream.range(0, 25)
                .mapToObj(i -> "void work(T" + i + " value) {}\n")
                .reduce("", String::concat)
            + "}");
    var ambiguous =
        json.readTree(wire(read(conservative, 600, METHOD.replace("work()", "work")), 0)).get(0);
    assertThat(ambiguous.path("error").asText()).contains("Ambiguous");
    assertThat(ambiguous.path("truncated").asBoolean()).isTrue();
    assertThat(ambiguous.path("nextRead").isNull()).isTrue();
    assertThat(ambiguous.path("candidates").size()).isBetween(1, 19);
    for (var candidate : ambiguous.path("candidates")) {
      assertThat(candidate.path("path").asText()).isEqualTo("C.java");
      assertThat(candidate.path("version").asText()).hasSize(64);
      assertThat(candidate.path("symbol").path("symbolId").asText()).startsWith("C#work(T");
    }

    var invalid =
        json.readTree(
                wire(
                    read(
                        conservative,
                        2000,
                        METHOD.replace("\"path\":", "\"startLine\":1,\"path\":")),
                    0))
            .get(0);
    assertThat(invalid.path("error").asText()).contains("cannot be mixed");
    assertThat(invalid.path("problem").isObject()).isTrue();

    for (var axis : List.of(Axis.CONSERVATIVE_TOKENS, Axis.JSON_BYTES)) {
      // A fixed validation error leaves only the requested path as variable metadata.
      boolean byteLimit = axis == Axis.JSON_BYTES;
      String path = "長".repeat(byteLimit ? 950 : 190) + ".java";
      int limit = byteLimit ? 65536 : 8000;
      var invalidSelector =
          new Tools.ReadFileRequest(
              path, 1, null, null, null, null, "C#work()", null, null, null, null, null);
      var requests = Collections.nCopies(30, invalidSelector);
      assertThatThrownBy(() -> new Tools().readMultiFile(requests, root))
          .isInstanceOfSatisfying(
              FileResultBudgetExceededException.class,
              failure -> {
                assertThat(failure.exceeded().axis()).isEqualTo(axis);
                assertThat(failure.exceeded().limit()).isEqualTo(limit);
                assertThat(failure.exceeded().measured()).isGreaterThan(limit);
              });
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {2, 5, 10, 29, 30})
  void resumedLineCanFinishAtItsExactBudgetWithOrWithoutAShortSymbol(int copies) throws Exception {
    int offset = 999998;
    Files.writeString(root.resolve("a.txt"), "x".repeat(offset) + "abcd\n" + "x".repeat(2200));
    Files.writeString(root.resolve("C.java"), "class C { void work() {} }");
    String version =
        json.readTree(wire(read(conservative, 16000, LINE), 0)).get(0).path("version").asText();
    var request =
        new Tools.ReadFileRequest("a.txt", 1, 2, version, offset, "UTF-8")
            .withPurpose(Tools.ReadPurpose.TARGETED);
    var cursor =
        new Tools.ReadFileRequest("a.txt", 2, 2, version, 0, "UTF-8")
            .withPurpose(Tools.ReadPurpose.TARGETED);
    var row =
        new Tools.ReadFileResult(
            "a.txt",
            1,
            1,
            List.of("abcd"),
            true,
            null,
            version,
            cursor,
            5,
            null,
            List.of(),
            List.of(),
            "RESULT_TOKEN_BUDGET");
    var symbol =
        json.treeToValue(
            json.readTree(wire(read(conservative, 16000, METHOD), 0)).get(0),
            Tools.ReadFileResult.class);
    for (boolean mixed : copies == 30 ? List.of(false) : List.of(false, true)) {
      var expected = new ArrayList<>(Collections.nCopies(copies, row));
      var requests = new ArrayList<>(Collections.nCopies(copies, json.writeValueAsString(request)));
      if (mixed) {
        expected.add(symbol);
        requests.add(METHOD);
      }
      String exact = new DefaultToolCallResultConverter().convert(expected, List.class);
      int limit = conservative.text(exact);
      String response = wire(read(conservative, limit, String.join(",", requests)), 0);
      assertThat(conservative.text(response)).isLessThanOrEqualTo(limit);
      var pages = json.readTree(response);
      assertThat(pages.isArray()).as("mixed=%s copies=%s limit=%s", mixed, copies, limit).isTrue();
      for (int index = 0; index < copies; index++) {
        assertThat(pages.get(index).path("content").get(0).asText()).isEqualTo("abcd");
        assertThat(pages.get(index).path("nextRead")).isEqualTo(json.valueToTree(cursor));
      }
      if (mixed)
        assertThat(pages.get(copies).path("symbol").path("symbolId").asText())
            .isEqualTo("C#work()");
    }
    var resumed =
        json.readTree(wire(read(conservative, 16000, json.writeValueAsString(cursor)), 0)).get(0);
    assertThat(resumed.path("content").get(0).asText()).isEqualTo("x".repeat(2200));
    assertThat(resumed.path("version").asText()).isEqualTo(version);
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 4})
  void mixedContinuationFitsWhenUnicodeLineEndAndInLinePrefixRoundToTheSameTokens(int copies)
      throws Exception {
    int offset = 999998;
    Files.writeString(root.resolve("a.txt"), "x".repeat(offset) + "a語\n" + "x".repeat(2200));
    Files.writeString(root.resolve("C.java"), "class C { void work() {} }");
    String version =
        json.readTree(wire(read(conservative, 16000, LINE), 0)).get(0).path("version").asText();
    var request = new Tools.ReadFileRequest("a.txt", 1, 2, version, offset, null);
    var cursor = new Tools.ReadFileRequest("a.txt", 1, 2, version, offset + 1, null);
    var lineEnd = new Tools.ReadFileRequest("a.txt", 2, 2, version, 0, null);
    var prefix =
        new Tools.ReadFileResult(
            "a.txt",
            1,
            1,
            List.of("a"),
            true,
            null,
            version,
            cursor,
            2,
            null,
            List.of(),
            List.of(),
            "RESULT_TOKEN_BUDGET");
    var complete =
        new Tools.ReadFileResult(
            "a.txt",
            1,
            1,
            List.of("a語"),
            true,
            null,
            version,
            lineEnd,
            5,
            null,
            List.of(),
            List.of(),
            "RESULT_TOKEN_BUDGET");
    var symbol =
        json.treeToValue(
            json.readTree(wire(read(conservative, 16000, METHOD), 0)).get(0),
            Tools.ReadFileResult.class);
    var converter = new DefaultToolCallResultConverter();
    String prefixJson = converter.convert(List.of(prefix), List.class);
    String completeJson = converter.convert(List.of(complete), List.class);
    assertThat(conservative.text(prefixJson)).isEqualTo(conservative.text(completeJson));
    assertThat(prefixJson.getBytes(StandardCharsets.UTF_8).length)
        .isGreaterThan(completeJson.getBytes(StandardCharsets.UTF_8).length);

    for (boolean symbolFirst : List.of(false, true)) {
      int symbolIndex = symbolFirst ? 0 : copies;
      var expected = new ArrayList<>(Collections.nCopies(copies, prefix));
      var longer = new ArrayList<>(Collections.nCopies(copies, complete));
      var requests = new ArrayList<>(Collections.nCopies(copies, json.writeValueAsString(request)));
      expected.add(symbolIndex, symbol);
      longer.add(symbolIndex, symbol);
      requests.add(symbolIndex, METHOD);
      String exact = converter.convert(expected, List.class);
      int limit = conservative.text(exact);
      assertThat(conservative.text(converter.convert(longer, List.class))).isGreaterThan(limit);
      String arguments = String.join(",", requests);
      assertThat(wire(read(conservative, limit, arguments), 0)).isEqualTo(exact);
      var insufficient = json.readTree(wire(read(conservative, limit - 1, arguments), 0));
      assertThat(insufficient.path("error").asText()).isEqualTo("CONTEXT_BUDGET_INSUFFICIENT");
    }

    var continued =
        json.readTree(wire(read(conservative, 16000, json.writeValueAsString(cursor)), 0)).get(0);
    assertThat(continued.path("content").get(0).asText()).isEqualTo("語");
    assertThat(continued.path("version").asText()).isEqualTo(version);
  }

  @Test
  void bulkGrantBelongsToItsOwnResponseEvenWhenASiblingReturnsIdenticalJson() throws Exception {
    Files.writeString(root.resolve("a.txt"), "small");
    String whole = "{\"path\":\"a.txt\"}";
    for (int bulkIndex = 0; bulkIndex < 2; bulkIndex++) {
      var response =
          bulkIndex == 0
              ? read(conservative, 25000, whole, LINE)
              : read(conservative, 25000, LINE, whole);
      assertThat(wire(response, 0)).isEqualTo(wire(response, 1));
      assertThat(response.getMetadata().get("rei.fileReadBudgets"))
          .isEqualTo(Map.of("call-" + bulkIndex, new FileReadContext.Grant(25000)));
    }
  }

  @Test
  void bulkResultStopsAtTheJsonByteLimitEvenWhenTheSourceAndTokensFit() throws Exception {
    String source = "x\u0001".repeat(100_000) + "\u0001".repeat(65_000);
    Files.writeString(root.resolve("a.txt"), source);
    properties.setBulkMaxTokens(400_000);
    String wire = wire(read(conservative, 400_000, "{\"path\":\"a.txt\"}"), 0);
    assertThat(wire.getBytes(StandardCharsets.UTF_8).length).isBetween(1_048_560, 1_048_576);
    assertThat(conservative.text(wire)).isLessThan(400_000);
    var first = json.readTree(wire).get(0);
    assertThat(first.path("truncationReason").asText()).isEqualTo("RESULT_BYTE_BUDGET");
    var next = first.path("nextRead");
    assertThat(next.path("expectedVersion").asText()).hasSize(64);
    int offset = next.path("offset").asInt();
    assertThat(offset).isPositive().isLessThan(source.length());
    assertThat(first.path("returnedBytes").asInt()).isLessThan(512 * 1024);
    var second = json.readTree(wire(read(conservative, 400_000, next.toString()), 0)).get(0);
    assertThat(second.path("truncated").asBoolean()).isFalse();
    assertThat(first.path("content").get(0).asText().concat(second.path("content").get(0).asText()))
        .isEqualTo(source);
  }

  private String wire(ToolResponseMessage message, int index) {
    return message.getResponses().get(index).responseData();
  }

  private ToolResponseMessage read(TokenEstimator estimator, int remaining, String... requests) {
    var tools = new Tools();
    tools.configureDelivery(estimator, properties);
    var callback =
        Arrays.stream(DeliveryToolRegistration.provider(tools).getToolCallbacks())
            .filter(c -> c.getToolDefinition().name().equals("readMultiFile"))
            .findFirst()
            .orElseThrow();
    var assistant =
        AssistantMessage.builder()
            .content("")
            .toolCalls(
                IntStream.range(0, requests.length)
                    .mapToObj(i ->
                        new AssistantMessage.ToolCall(
                            "call-" + i,
                            "function",
                            "readMultiFile",
                            "{\"files\":[" + requests[i] + "]}"))
                    .toList())
            .build();
    var options = OpenAiChatOptions.builder().toolCallbacks(callback).toolContext(Map.of()).build();
    var projected = new Prompt("Inspect the synthetic files", options);
    var original = new Prompt("Old context ".repeat(12000), options);
    int available =
        estimator.message(projected.getUserMessage())
            + estimator.text(assistant.toString())
            + (remaining + 512) * requests.length;
    tools.configureReadContext(prompt -> available);
    try (var scope = AgentRunScope.open(new AgentRunContext("run", "session", root, "project"))) {
      var result =
          new ToolLoopSupport()
              .execute(
                  FileReadContext.withProjection(original, projected),
                  new ChatResponse(List.of(new Generation(assistant))));
      return (ToolResponseMessage) result.conversationHistory().getLast();
    }
  }
}
