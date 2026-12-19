package dev.mikoto2000.rei.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.calls;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.mikoto2000.rei.core.Tools;
import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.core.chat.AgentRunScope;
import dev.mikoto2000.rei.core.contextbudget.ContextAssembler;
import dev.mikoto2000.rei.core.contextbudget.ContextCompressionProperties;
import dev.mikoto2000.rei.core.contextbudget.ConversationSummaryRepository;
import dev.mikoto2000.rei.core.contextbudget.DeliveryToolRegistration;
import dev.mikoto2000.rei.core.contextbudget.RawToolResultStore;
import dev.mikoto2000.rei.core.contextbudget.TokenEstimator;
import dev.mikoto2000.rei.core.contextbudget.ToolResultCompressor;
import dev.mikoto2000.rei.core.stagnation.ProgressEvaluator;
import dev.mikoto2000.rei.core.stagnation.RunExecutionContext;
import dev.mikoto2000.rei.core.stagnation.StagnationChatModel;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.llm.OutputLimitRunBudget;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;

/** レビューモデル境界条件の結果と状態の契約を検証するテスト。 */
@org.junit.jupiter.api.Tag("integration")
class ReviewModelBoundaryTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path dir;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "page",
        "legacy",
        "restart",
        "batch-limit",
        "batch-empty",
        "batch-duplicate",
        "batch-assessment",
        "batch-findings",
        "work-item",
        "next-work-item",
        "next-work-items",
        "read-count-low",
        "read-count-high",
        "read-budget-low",
        "read-budget-high"
      })
  void actualMethodAndEventWrappersReturnARejectedOperationForCorrection(String operation)
      throws Exception {
    Files.writeString(dir.resolve("lesson.md"), "本文🙂\n確認する内容\n");
    try (var migration = new StorageMigrationCoordinator(dir.resolve("data"))) {
      migration.prepare();
    }
    var ledger = new ReviewCoverageLedger(new StorageDatabase(dir.resolve("data")));
    var raw = new RawToolResultStore(dir.resolve("data"));
    var estimator = TokenEstimator.conservative();
    var reviews = new ReviewTools(ledger, raw, new Tools(), estimator);
    var owner = new AgentRunContext("run", "chat", dir, "project");
    ReviewCoverageLedger.Job job;
    ReviewTools.Page page;
    dev.mikoto2000.rei.durable.WorkItemStore.Claim claim;
    {
      var scope = AgentRunScope.open(owner);
      try (scope) {
        if (operation.equals("work-item") || operation.startsWith("next-work-item")) {
          var task = reviews.beginRepositoryReview("WORKTREE", List.of("data/**"), 100, 1048576L);
          reviews.scanReviewSnapshot(task.id(), 100);
          claim = reviews.claimReviewWorkItem(task.id(), 1024);
          job = null;
          page = null;
        } else {
          job = reviews.beginReview(List.of("lesson.md"), "correctness", "v1");
          page =
              reviews.readReviewFile(
                  job.id(), "lesson.md", job.targets().getFirst().version(), 0, 512);
          claim = null;
        }
      }
    }
    var assembler =
        new ContextAssembler(
            new ContextCompressionProperties(),
            estimator,
            new ConversationSummaryRepository(dir.resolve("data")),
            new ToolResultCompressor(raw, estimator, 8000, 2000),
            (old, messages, budget, prompt) -> "stored review state",
            null,
            null);
    assembler.setReviewTools(reviews);
    var events = new AgentEventFactory(Clock.systemUTC());
    var execution =
        new RunExecutionContext(
            "run",
            new OutputLimitRunBudget(2, 10),
            new ProgressEvaluator(dir),
            events,
            event -> {});
    execution.setRunContext(owner);
    execution.beginContextRestoration();
    var callbacks =
        java.util.Arrays.stream(DeliveryToolRegistration.provider(reviews).getToolCallbacks())
            .<org.springframework.ai.tool.ToolCallback>map(t ->
                new dev.mikoto2000.rei.event.ToolEventCallbackDecorator(t, events, event -> {}))
            .toList();
    var options =
        OpenAiChatOptions.builder()
            .toolCallbacks(callbacks)
            .toolContext(Map.of(RunExecutionContext.KEY, execution))
            .build();
    var model = mock(ChatModel.class);
    var invocations = new AtomicInteger();
    when(model.stream(any(Prompt.class)))
        .thenAnswer(invocation -> {
          int n = invocations.incrementAndGet();
          String name;
          Map<String, Object> args;
          if (operation.startsWith("read-") && n <= 2) {
            if (n == 2) {
              var prompt = (Prompt) invocation.getArgument(0);
              var message =
                  prompt.getInstructions().stream()
                      .filter(ToolResponseMessage.class::isInstance)
                      .map(ToolResponseMessage.class::cast)
                      .toList()
                      .getLast();
              var correction =
                  tools.jackson.databind.json.JsonMapper.builder()
                      .build()
                      .readTree(message.getResponses().getLast().responseData());
              assertThat(correction.path("error").asString())
                  .isEqualTo("INVALID_REVIEW_READ_ARGUMENTS");
              assertThat(correction.path("accepted").asBoolean(true)).isFalse();
              assertThat(correction.path("guidance").asString()).contains("1..4", "512..2048");
              assertThat(message.getMetadata()).doesNotContainKey("rei.reviewReceipts");
              assertThat(
                      ((Map<?, ?>) message.getMetadata().get("rei.deliveryPolicies")).get("call-1"))
                  .isEqualTo(dev.mikoto2000.rei.core.contextbudget.ResultDelivery.Kind.GENERAL);
              assertThat(ledger.get(job.id(), ReviewTools.scope(owner)).ranges())
                  .noneMatch(e -> e.delivered() || e.reviewed());
            }
            name = "readReviewPages";
            args =
                Map.of(
                    "reviewJobId",
                    job.id(),
                    "path",
                    "lesson.md",
                    "expectedVersion",
                    page.range().version(),
                    "offset",
                    0,
                    "maxPages",
                    n == 1
                        ? (operation.equals("read-count-low")
                            ? 0
                            : operation.equals("read-count-high") ? 5 : 1)
                        : 1,
                    "totalTokenBudget",
                    n == 1
                        ? (operation.equals("read-budget-low")
                            ? 511
                            : operation.equals("read-budget-high") ? 2049 : 1024)
                        : 1024);
          } else if ((operation.equals("work-item") || operation.startsWith("next-work-item"))
              && n <= 3) {
            if (n == 1) {
              name =
                  operation.startsWith("next-work-item")
                      ? operation.equals("next-work-items")
                          ? "readNextReviewWorkItems"
                          : "readNextReviewWorkItem"
                      : "readReviewWorkItem";
              args =
                  operation.startsWith("next-work-item")
                      ? Map.of("taskId", claim.item().task())
                      : Map.of("workItemId", claim.item().id(), "attempt", claim.attempt());
            } else {
              if (n == 3)
                assertThat(((Prompt) invocation.getArgument(0)).getInstructions().toString())
                    .contains("REVIEW_RESULT_INVALID", "accepted", "workItemId");
              name = "submitReviewWorkItem";
              args =
                  Map.of(
                      "workItemId",
                      claim.item().id(),
                      "attempt",
                      claim.attempt(),
                      "assessment",
                      n == 2 ? "" : "checked",
                      "findings",
                      List.of());
            }
          } else if (n == 1) {
            name = "readReviewFile";
            args =
                Map.of(
                    "reviewJobId",
                    job.id(),
                    "path",
                    "lesson.md",
                    "expectedVersion",
                    page.range().version(),
                    "offset",
                    0,
                    "tokenBudget",
                    512);
          } else if (n == 2 && operation.startsWith("batch-")) {
            name = "submitReviewPages";
            var input =
                new ReviewTools.PageAssessment(
                    "lesson.md",
                    0,
                    page.nextOffset(),
                    operation.equals("batch-assessment") ? "" : "checked",
                    operation.equals("batch-findings")
                        ? List.of(new ReviewTools.PageFinding("finding", "P2", "", "issue"))
                        : List.of());
            List<ReviewTools.PageAssessment> pages =
                switch (operation) {
                  case "batch-limit" -> java.util.Collections.nCopies(5, input);
                  case "batch-empty" -> List.of();
                  case "batch-duplicate" -> List.of(input, input);
                  default -> List.of(input);
                };
            args = Map.of("reviewJobId", job.id(), "pages", pages);
          } else if (n == 2 && operation.equals("restart")) {
            name = "restartReview";
            args = Map.of("reviewJobId", job.id());
          } else if (n == 2 && operation.equals("legacy")) {
            name = "submitReviewResult";
            var wrong =
                new ReviewCoverageLedger.Range(
                    page.range().path(),
                    page.range().version(),
                    page.range().span(),
                    "0".repeat(64));
            args =
                Map.of(
                    "reviewJobId",
                    job.id(),
                    "range",
                    wrong,
                    "assessment",
                    "checked",
                    "findings",
                    List.of());
          } else if (n <= 3) {
            if (n == 3 && !operation.startsWith("read-")) {
              assertThat(((Prompt) invocation.getArgument(0)).getInstructions().toString())
                  .contains("REVIEW_RESULT_INVALID", "accepted");
              if (operation.equals("restart"))
                assertThat(((Prompt) invocation.getArgument(0)).getInstructions().toString())
                    .contains("No restart was performed", "reviewPending", "submitReviewPage");
              if (operation.equals("batch-limit"))
                assertThat(((Prompt) invocation.getArgument(0)).getInstructions().toString())
                    .contains("1..4", "Split larger batches");
              assertThat(ledger.get(job.id(), ReviewTools.scope(owner)).ranges())
                  .noneMatch(e -> e.reviewed());
            }
            name = "submitReviewPage";
            args =
                Map.of(
                    "reviewJobId",
                    job.id(),
                    "path",
                    "lesson.md",
                    "offset",
                    0,
                    "nextOffset",
                    page.nextOffset() + (n == 2 ? 1 : 0),
                    "assessment",
                    "checked",
                    "findings",
                    List.of());
            if (operation.startsWith("batch-")) {
              name = "submitReviewPages";
              args =
                  Map.of(
                      "reviewJobId",
                      job.id(),
                      "pages",
                      List.of(
                          new ReviewTools.PageAssessment(
                              "lesson.md", 0, page.nextOffset(), "checked", List.of())));
            }
          } else
            return Flux.just(
                new ChatResponse(
                    List.of(new Generation(new AssistantMessage("Review complete.")))));
          return Flux.just(
              new ChatResponse(
                  List.of(
                      new Generation(
                          AssistantMessage.builder()
                              .toolCalls(
                                  List.of(
                                      new AssistantMessage.ToolCall(
                                          "call-" + n,
                                          "function",
                                          name,
                                          StorageDatabase.JSON.writeValueAsString(args))))
                              .build()))));
        });
    new StagnationChatModel(model, assembler)
        .stream(new Prompt(new UserMessage("review"), options)).blockLast();
    assertThat(invocations).hasValue(4);
    if (operation.equals("work-item") || operation.startsWith("next-work-item")) {
      var scope =
          new dev.mikoto2000.rei.durable.DurableTaskStore.Scope("project", "chat", dir.toString());
      assertThat(ledger.durableTasks().status(scope, claim.item().task()).state())
          .isEqualTo("COMPLETE");
    } else
      assertThat(ledger.get(job.id(), ReviewTools.scope(owner)).status()).isEqualTo("COMPLETE");
    assertThat(execution.progressSnapshot().budget().argumentCorrections()).isEqualTo(1);
  }

  @ParameterizedTest
  @CsvSource({
    "false,false,false",
    "false,false,true",
    "false,true,false",
    "false,true,true",
    "true,false,false",
    "true,false,true",
    "true,true,false",
    "true,true,true"
  })
  void unfinishedReviewContinuesThroughScanReadAndAssessment(
      boolean resumed, boolean durable, boolean emptyReply) throws Exception {
    var repository = Files.createDirectory(dir.resolve("repository"));
    Files.writeString(repository.resolve("lesson.md"), "review this source");
    if (durable) Files.writeString(repository.resolve("next.md"), "review this source");
    try (var migration = new StorageMigrationCoordinator(dir.resolve("data"))) {
      migration.prepare();
    }
    var ledger = new ReviewCoverageLedger(new StorageDatabase(dir.resolve("data")));
    var raw = new RawToolResultStore(dir.resolve("data"));
    var estimator = TokenEstimator.conservative();
    var reviews = new ReviewTools(ledger, raw, new Tools(), estimator);
    var owner = new AgentRunContext("run", "chat", repository, "project");
    String id;
    try (var active = AgentRunScope.open(owner)) {
      id =
          durable
              ? reviews.beginRepositoryReview("WORKTREE", List.of(), 100, 1048576L).id()
              : reviews.beginReview(List.of("lesson.md"), "correctness", "v1").id();
    }
    var assembler =
        new ContextAssembler(
            new ContextCompressionProperties(),
            estimator,
            new ConversationSummaryRepository(dir.resolve("data")),
            new ToolResultCompressor(raw, estimator, 8000, 2000),
            (old, messages, budget, prompt) -> "stored review state",
            null,
            null);
    assembler.setReviewTools(reviews);
    var execution =
        new RunExecutionContext(
            "run",
            new OutputLimitRunBudget(2, 10),
            new ProgressEvaluator(repository),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    execution.setRunContext(owner);
    if (resumed) execution.beginContextRestoration();
    var callbacks =
        new java.util.ArrayList<>(
            java.util.Arrays.stream(DeliveryToolRegistration.provider(reviews).getToolCallbacks())
                .filter(t ->
                    !durable
                        || List.of(
                                "scanReviewSnapshot",
                                "reviewTaskStatus",
                                "readNextReviewWorkItem",
                                "submitReviewWorkItem")
                            .contains(t.getToolDefinition().name()))
                .toList());
    callbacks.add(unrelatedCallback("getShellEnvironment"));
    callbacks.add(unrelatedCallback("writeMultiFile"));
    var options =
        OpenAiChatOptions.builder()
            .toolCallbacks(callbacks)
            .toolContext(Map.of(RunExecutionContext.KEY, execution))
            .build();
    var model = mock(ChatModel.class);
    var calls = new AtomicInteger();
    when(model.stream(any(Prompt.class)))
        .thenAnswer(invocation -> {
          int n = calls.incrementAndGet();
          if (n == 1)
            return emptyReply ? Flux.empty() : reply("Provisional report; review unfinished.");
          Prompt prompt = invocation.getArgument(0);
          var outbound = (OpenAiChatOptions) prompt.getOptions();
          var names =
              outbound.getToolCallbacks().stream().map(t -> t.getToolDefinition().name()).toList();
          int finalCall = durable ? 7 : 4;
          if (n < finalCall) {
            assertThat(outbound.getToolChoice()).isEqualTo("required");
            assertThat(names)
                .doesNotContain("setReviewToolProfile", "getShellEnvironment", "writeMultiFile");
          } else {
            assertThat(outbound.getToolChoice()).isNull();
            assertThat(names).contains("getShellEnvironment", "writeMultiFile");
          }
          if (n == 2) {
            assertThat(prompt.getInstructions().toString())
                .contains("The host selected the next phase from saved state", id);
            if (durable) {
              assertThat(names).containsExactly("scanReviewSnapshot");
              return toolReply(n, "scanReviewSnapshot", Map.of("taskId", id));
            }
          }
          int readCall = durable ? 3 : 2;
          if (n == readCall || durable && n == 5) {
            if (durable) assertThat(names).containsExactly("readNextReviewWorkItem");
            return toolReply(
                n, "readNextReviewWorkItem", Map.of("taskId", durable ? id : "legacy:" + id));
          }
          if (n == readCall + 1 || durable && n == 6) {
            if (durable) assertThat(names).containsExactly("submitReviewWorkItem");
            var response =
                prompt.getInstructions().stream()
                    .filter(ToolResponseMessage.class::isInstance)
                    .map(ToolResponseMessage.class::cast)
                    .toList()
                    .getLast()
                    .getResponses()
                    .getLast();
            var page = StorageDatabase.JSON.readTree(response.responseData());
            assertThat(page.path("content").asText()).isEqualTo("review this source");
            return toolReply(
                n,
                "submitReviewWorkItem",
                Map.of(
                    "workItemId",
                    page.path("workItemId").asText(),
                    "attempt",
                    page.path("attempt").asText(),
                    "assessment",
                    "Source assessed",
                    "findings",
                    List.of()));
          }
          return reply("All remaining review work completed.");
        });
    java.util.function.Consumer<ChatModel> run =
        delegate ->
            new StagnationChatModel(delegate, assembler)
                .stream(new Prompt(new UserMessage("review"), options)).blockLast();
    if (durable && !resumed && !emptyReply) throughHttp(model, run);
    else run.accept(model);
    assertThat(calls).hasValue(durable ? 7 : 4);
    try (var active = AgentRunScope.open(owner)) {
      reviews.requireComplete(owner);
      if (durable) assertThat(reviews.reviewTaskStatus(id).state()).isEqualTo("COMPLETE");
      else assertThat(reviews.reviewStatus(id).status()).isEqualTo("COMPLETE");
    }
  }

  private static org.springframework.ai.tool.ToolCallback unrelatedCallback(String name) {
    return new org.springframework.ai.tool.ToolCallback() {
      @Override
      public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
        return org.springframework.ai.tool.definition.ToolDefinition.builder()
            .name(name)
            .description("Unrelated operation")
            .inputSchema("{\"type\":\"object\"}")
            .build();
      }

      @Override
      public String call(String input) {
        throw new AssertionError("Unrelated operation must not execute during ledger recovery");
      }
    };
  }

  /** Check the serialized request too: a mock that volunteers the next action is insufficient. */
  private static void throughHttp(ChatModel scripted, java.util.function.Consumer<ChatModel> run)
      throws Exception {
    var sent = new java.util.concurrent.atomic.AtomicReference<Prompt>();
    var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
    var server =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/chat/completions",
        exchange -> {
          try {
            var request = StorageDatabase.JSON.readTree(exchange.getRequestBody().readAllBytes());
            var prompt = sent.get();
            var options = (OpenAiChatOptions) prompt.getOptions();
            assertThat(request.path("tool_choice").asText("auto"))
                .isEqualTo(options.getToolChoice() == null ? "auto" : options.getToolChoice());
            var names = new java.util.ArrayList<String>();
            for (var tool : request.path("tools"))
              names.add(tool.path("function").path("name").asText());
            assertThat(names)
                .containsExactlyInAnyOrderElementsOf(
                    options.getToolCallbacks().stream()
                        .map(t -> t.getToolDefinition().name())
                        .toList());
            var response = scripted.stream(prompt).blockLast();
            var output = response.getResult().getOutput();
            var delta = new java.util.HashMap<String, Object>();
            delta.put("role", "assistant");
            if (output.getToolCalls().isEmpty()) delta.put("content", output.getText());
            else {
              var calls = new java.util.ArrayList<Map<String, Object>>();
              for (var call : output.getToolCalls())
                calls.add(
                    Map.of(
                        "index",
                        calls.size(),
                        "id",
                        call.id(),
                        "type",
                        "function",
                        "function",
                        Map.of("name", call.name(), "arguments", call.arguments())));
              delta.put("tool_calls", calls);
            }
            var chunk =
                Map.of(
                    "id",
                    "wire",
                    "object",
                    "chat.completion.chunk",
                    "created",
                    0,
                    "model",
                    "probe",
                    "choices",
                    List.of(
                        Map.of(
                            "index",
                            0,
                            "delta",
                            delta,
                            "finish_reason",
                            output.getToolCalls().isEmpty() ? "stop" : "tool_calls")));
            byte[] bytes =
                ("data: " + StorageDatabase.JSON.writeValueAsString(chunk) + "\n\ndata: [DONE]\n\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
          } catch (Throwable error) {
            failure.compareAndSet(null, error);
            exchange.sendResponseHeaders(500, -1);
          } finally {
            exchange.close();
          }
        });
    server.start();
    try {
      var actual =
          org.springframework.ai.openai.OpenAiChatModel.builder()
              .options(
                  OpenAiChatOptions.builder()
                      .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
                      .apiKey("test-key")
                      .model("probe")
                      .maxRetries(0)
                      .build())
              .build();
      var proxy = mock(ChatModel.class);
      when(proxy.stream(any(Prompt.class)))
          .thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            // Validate host instructions before HTTP, as named inference export does. This
            // fixture uses the raw SDK: named assistant canonicalization is tested separately.
            // Exercise that production boundary as well as the HTTP serialization below.
            var codec = new dev.mikoto2000.rei.modelmessage.ModelMessageCodec();
            for (var message : prompt.getInstructions()) {
              if (!(message instanceof org.springframework.ai.chat.messages.SystemMessage))
                continue;
              org.springframework.ai.chat.messages.Message restored;
              try {
                restored = codec.decode(codec.encode(message));
              } catch (IllegalArgumentException invalid) {
                throw new AssertionError(
                    "Cannot freeze "
                        + message.getMessageType()
                        + " metadata keys "
                        + message.getMetadata().keySet(),
                    invalid);
              }
              assertThat(restored.getMessageType()).isEqualTo(message.getMessageType());
              if (message.getMetadata().containsKey("rei.reviewRecoveryGuidance"))
                assertThat(restored.getMetadata())
                    .containsEntry("rei.reviewRecoveryGuidance", true);
            }
            sent.set(prompt);
            return actual.stream(prompt);
          });
      run.accept(proxy);
    } finally {
      server.stop(0);
      if (failure.get() != null)
        throw new AssertionError("HTTP recovery request failed", failure.get());
    }
  }

  private static Flux<ChatResponse> reply(String text) {
    return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage(text)))));
  }

  private static Flux<ChatResponse> toolReply(int n, String name, Map<String, Object> args)
      throws java.io.IOException {
    return Flux.just(
        new ChatResponse(
            List.of(
                new Generation(
                    AssistantMessage.builder()
                        .toolCalls(
                            List.of(
                                new AssistantMessage.ToolCall(
                                    "call-" + n,
                                    "function",
                                    name,
                                    StorageDatabase.JSON.writeValueAsString(args))))
                        .build()))));
  }

  /** Transport errors and exhausted budgets never certify an unassessed review. */
  @ParameterizedTest
  @CsvSource({"true,false", "false,false", "true,true", "false,true"})
  void failedTransportNeverConfirmsDeliveryAndNaturalCompletionCannotBypassBudgets(
      boolean transportFailure, boolean durable) throws Exception {
    var repository = Files.createDirectory(dir.resolve("repository"));
    Files.writeString(repository.resolve("lesson.md"), "本文🙂");
    try (var migration = new StorageMigrationCoordinator(dir.resolve("data"))) {
      migration.prepare();
    }
    var ledger = new ReviewCoverageLedger(new StorageDatabase(dir.resolve("data")));
    var raw = new RawToolResultStore(dir.resolve("data"));
    var estimator = TokenEstimator.conservative();
    var reviews = new ReviewTools(ledger, raw, new Tools(), estimator);
    var owner = new AgentRunContext("run", "chat", repository, "project");
    ReviewCoverageLedger.Job job = null;
    dev.mikoto2000.rei.durable.WorkItemStore.Claim claim = null;
    {
      var scope = AgentRunScope.open(owner);
      try (scope) {
        if (durable) {
          var task = reviews.beginRepositoryReview("WORKTREE", List.of(), 100, 1048576L);
          reviews.scanReviewSnapshot(task.id(), 100);
          claim = reviews.claimReviewWorkItem(task.id(), 1024);
        } else job = reviews.beginReview(List.of("lesson.md"), "correctness", "v1");
      }
    }
    var assembler =
        new ContextAssembler(
            new ContextCompressionProperties(),
            estimator,
            new ConversationSummaryRepository(dir.resolve("data")),
            new ToolResultCompressor(raw, estimator, 8000, 2000),
            (old, messages, budget, prompt) -> "stored review state",
            null,
            null);
    assembler.setReviewTools(reviews);
    var execution =
        new RunExecutionContext(
            "run",
            new OutputLimitRunBudget(2, 2),
            new ProgressEvaluator(repository),
            new AgentEventFactory(Clock.systemUTC()),
            event -> {});
    execution.setRunContext(owner);
    var callbacks = DeliveryToolRegistration.provider(reviews).getToolCallbacks();
    var options =
        OpenAiChatOptions.builder()
            .toolCallbacks(callbacks)
            .toolContext(Map.of(RunExecutionContext.KEY, execution))
            .build();
    var model = mock(ChatModel.class);
    var calls = new AtomicInteger();
    String args =
        StorageDatabase.JSON.writeValueAsString(
            durable
                ? Map.of("workItemId", claim.item().id(), "attempt", claim.attempt())
                : Map.of(
                    "reviewJobId",
                    job.id(),
                    "path",
                    "lesson.md",
                    "expectedVersion",
                    job.targets().getFirst().version(),
                    "offset",
                    0,
                    "tokenBudget",
                    256));
    when(model.stream(any(Prompt.class)))
        .thenAnswer(invocation -> {
          if (calls.incrementAndGet() == 1)
            return Flux.just(
                new ChatResponse(
                    List.of(
                        new Generation(
                            AssistantMessage.builder()
                                .toolCalls(
                                    List.of(
                                        new AssistantMessage.ToolCall(
                                            "read",
                                            "function",
                                            durable ? "readReviewWorkItem" : "readReviewFile",
                                            args)))
                                .build()))));
          return transportFailure
              ? Flux.error(new IllegalStateException("transport"))
              : Flux.just(
                  new ChatResponse(List.of(new Generation(new AssistantMessage("レビュー完了")))));
        });
    assertThatThrownBy(() ->
            new StagnationChatModel(model, assembler)
                .stream(new Prompt(new UserMessage("review"), options)).blockLast())
        .hasMessageContaining(transportFailure ? "transport" : "LLM_CALL_BUDGET_EXCEEDED");
    if (durable) {
      var scope =
          new dev.mikoto2000.rei.durable.DurableTaskStore.Scope(
              "project", "chat", repository.toString());
      var work = new dev.mikoto2000.rei.durable.WorkItemStore(ledger.durableTasks());
      assertThat(work.deliveredHash(scope, claim).isEmpty()).isEqualTo(transportFailure);
      assertThat(ledger.durableTasks().status(scope, claim.item().task()).state())
          .isEqualTo("ACTIVE");
    } else {
      var saved = ledger.get(job.id(), ReviewTools.scope(owner));
      assertThat(saved.ranges().getFirst().delivered()).isEqualTo(!transportFailure);
      assertThat(saved.ranges().getFirst().reviewed()).isFalse();
      assertThat(saved.status()).isNotEqualTo("COMPLETE");
    }
  }
}
