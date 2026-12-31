package dev.mikoto2000.rei.cli;

import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * バックエンドを外部の接続先へ依頼する窓口。
 *
 * <p>HTTP/SSE only; no backend data files or provider credentials are accessed.
 */
public final class BackendClient implements AutoCloseable {
  private static final Duration DEFAULT_EVENT_IDLE = Duration.ofSeconds(60);
  private static final Duration DEFAULT_EVENT_HEADERS = Duration.ofSeconds(15);

  /** 保存や受け渡しに用いるデータ形式の変換。 */
  public static final ObjectMapper JSON = new ObjectMapper();

  /** HTTP通信。 */
  private final HttpClient http;

  /** 接続先。 */
  private final URI endpoint;

  /** 照合キー。 */
  private final String key;

  /** クライアントの識別子。 */
  private final String clientId = UUID.randomUUID().toString();

  /** 逐次データ一覧。 */
  private final Set<InputStream> streams = new HashSet<>();

  private final ScheduledThreadPoolExecutor deadlines =
      new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().factory());
  private final Duration eventHeaders;
  private final Duration eventIdle;

  /** 購読生成。 */
  private long subscriptionGeneration;

  /** 軽量CLIでの対話を継続できないAPIの状況を伝える例外。 */
  public static final class ApiException extends IOException {
    @java.io.Serial private static final long serialVersionUID = -259821403145068960L;

    /** 状態。 */
    private final int status;

    private final boolean checkpointReconciliationRequired;

    /** 軽量CLIでの対話を利用するため、指定を補って共通の初期化へ引き渡す。 */
    ApiException(int status) {
      this(status, "Backend rejected request (HTTP " + status + ")");
    }

    /** 指定された値や利用先を使って、ApiExceptionを初期化する。 */
    ApiException(int status, String message) {
      this(status, message, false);
    }

    private ApiException(int status, String message, boolean checkpointReconciliationRequired) {
      super(message);
      this.status = status;
      this.checkpointReconciliationRequired = checkpointReconciliationRequired;
    }

    /** 対象の現在の状態を、照会用の情報として返す。 */
    public int status() {
      return status;
    }

    boolean requiresCheckpointReconciliation() {
      return checkpointReconciliationRequired;
    }
  }

  /** 軽量CLIでの対話を継続できない不確実な受け入れ条件の状況を伝える例外。 */
  public static final class UncertainAcceptanceException extends IOException {
    @java.io.Serial private static final long serialVersionUID = 9070497465153886926L;

    /** 受付記録キー。 */
    public final String receiptKey;

    /** 指定された値や利用先を使って、UncertainAcceptanceExceptionを初期化する。 */
    UncertainAcceptanceException(String receiptKey) {
      super(
          "Acceptance could not be confirmed. Inspect receipt "
              + receiptKey
              + "; do not resubmit automatically.");
      this.receiptKey = receiptKey;
    }
  }

  /** 指定された値や利用先を使って、BackendClientを初期化する。 */
  public BackendClient(URI endpoint, String key) {
    this(endpoint, key, DEFAULT_EVENT_HEADERS, DEFAULT_EVENT_IDLE);
  }

  BackendClient(URI endpoint, String key, Duration eventHeaders, Duration eventIdle) {
    new dev.mikoto2000.rei.launcher.BackendEndpoint(
        1,
        UUID.randomUUID().toString(),
        UUID.randomUUID().toString(),
        1,
        endpoint.toString(),
        1,
        "READY");
    if (key == null || key.isBlank() || key.indexOf('\r') >= 0 || key.indexOf('\n') >= 0)
      throw new IllegalArgumentException("REI_API_KEY is required");
    this.endpoint = endpoint;
    this.key = key;
    this.eventHeaders = eventHeaders;
    this.eventIdle = eventIdle;
    deadlines.setRemoveOnCancelPolicy(true);
    http =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(3))
            .proxy(
                new ProxySelector() {
                  /** 指定された条件に応じて、利用する対象を選ぶ。 */
                  public List<Proxy> select(URI uri) {
                    return List.of(Proxy.NO_PROXY);
                  }

                  /** 軽量CLIでの対話に関する接続失敗を処理する。 */
                  public void connectFailed(URI uri, SocketAddress address, IOException error) {}
                })
            .build();
  }

  /** 軽量CLIでの対話で用いる要求を返す。 */
  private HttpRequest.Builder request(String path) {
    if (!path.startsWith("/api/v1/") || path.contains("#"))
      throw new IllegalArgumentException("Invalid API path");
    return HttpRequest.newBuilder(endpoint.resolve(path))
        .header("Authorization", "Bearer " + key)
        .header("Accept", "application/json")
        .header("X-Rei-Shell-Output", "true")
        .header("X-Rei-Client-Id", clientId);
  }

  /** 軽量CLIでの対話で用いる応答を返す。 */
  JsonNode response(HttpRequest request) throws IOException, InterruptedException {
    return response(request, false);
  }

  private record ResponseBody(byte[] bytes, InputStream ignored) {}

  static HttpResponse.BodySubscriber<ResponseBody> responseBodySubscriber(int status, int limit) {
    if (status == 409 || (status >= 200 && status < 300))
      return HttpResponse.BodySubscribers.mapping(
          HttpResponse.BodySubscribers.limiting(
              HttpResponse.BodySubscribers.ofByteArray(), status == 409 ? 16385 : limit),
          body -> new ResponseBody(body, null));

    // Publish the response before closing an unread error body. Closing from
    // the body mapper can cancel the JDK subscription before sendAsync completes.
    return HttpResponse.BodySubscribers.mapping(
        HttpResponse.BodySubscribers.ofInputStream(), body -> new ResponseBody(null, body));
  }

  private JsonNode response(HttpRequest request, boolean guidance)
      throws IOException, InterruptedException {
    int limit =
        request.uri().getPath().startsWith("/api/v1/llm/capture/attempts/") ? 8 * 1048576 : 1048576;
    var rejectedStatus = new AtomicInteger();
    var pending =
        http.sendAsync(
            request,
            info -> {
              var status = info.statusCode();
              if (status < 200 || status >= 300) rejectedStatus.set(status);
              return responseBodySubscriber(status, limit);
            });
    HttpResponse<ResponseBody> response;
    try {
      response = pending.get(request.timeout().orElseThrow().toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException timeout) {
      pending.cancel(true);
      int status = rejectedStatus.get();
      if (status != 0) throw new ApiException(status);
      throw new HttpTimeoutException("Backend response deadline exceeded");
    } catch (InterruptedException interrupted) {
      pending.cancel(true);
      throw interrupted;
    } catch (ExecutionException failure) {
      int status = rejectedStatus.get();
      if (status != 0) throw new ApiException(status);
      if (failure.getCause() instanceof IOException io) throw io;
      throw new IOException("Backend response failed", failure.getCause());
    }
    ResponseBody body = response.body();
    if (body.ignored() != null) closeStream(body.ignored());
    byte[] bytes = body.bytes();
    if (response.statusCode() == 409) throw decodeConflict(bytes);
    if (response.statusCode() < 200 || response.statusCode() >= 300)
      throw new ApiException(response.statusCode());
    if (guidance) {
      if (response.statusCode() != 202)
        throw new IOException("Unexpected guidance acknowledgement");
      return JSON.nullNode();
    }
    return bytes.length == 0 ? JSON.nullNode() : JSON.readTree(bytes);
  }

  static ApiException decodeConflict(byte[] bytes) throws IOException {
    if (bytes.length > 0 && bytes.length <= 16384)
      try {
        var conflict = JSON.readTree(bytes);
        if ("Checkpoint: RECONCILIATION_REQUIRED".equals(conflict.path("message").textValue()))
          return new ApiException(
              409, "Backend requires checkpoint reconciliation (HTTP 409)", true);
        if ("RESUME_CONNECTION_CONFIRMATION_REQUIRED".equals(conflict.path("code").asText()))
          return new ApiException(409, switch (conflict.path("reason").asText()) {
            case "OPERATION_REVIEW_REQUIRED" ->
                "保存済み操作の結果を確認してください。/resume show で照合内容を表示できます。保存時の接続で復元できる場合は、その接続で /resume すると続行できます。";
            case "DESTINATION_UNVERIFIED" -> "再開先のアカウントと課金経路を確認できません。確認可能な接続を選んでください。";
            default -> "再開先の接続、モデル、ログイン状態を確認してください。";
          });
        String project = conflict.path("projectId").asText(),
            session = conflict.path("sessionId").asText(),
            run = conflict.path("runId").asText();
        if (safeIdentity(project) && safeIdentity(session) && safeIdentity(run))
          return new ApiException(
              409,
              "Session busy (HTTP 409): Project "
                  + project
                  + ", Session "
                  + session
                  + ", Run "
                  + run
                  + ". Select another Session or explicitly send /chat --run "
                  + run
                  + " MESSAGE.");
      } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
        /* Never expose arbitrary error bodies. */
      }
    return new ApiException(409);
  }

  /** 軽量CLIでの対話において、安全性識別情報に該当するか判定する。 */
  private static boolean safeIdentity(String value) {
    return value.matches("[A-Za-z0-9:_-]{1,256}");
  }

  /** 指定された対象の情報を、呼び出し元が参照できる形で返す。 */
  public JsonNode get(String path) throws IOException, InterruptedException {
    return response(request(path).timeout(Duration.ofSeconds(10)).GET().build());
  }

  /** 軽量CLIでの対話で用いる投稿を返す。 */
  public JsonNode post(String path, Object body) throws IOException, InterruptedException {
    return mutation("POST", path, body);
  }

  /** 軽量CLIでの対話で用いるmutationを返す。 */
  public JsonNode mutation(String method, String path, Object body)
      throws IOException, InterruptedException {
    return mutation(method, path, body, Duration.ofSeconds(30));
  }

  /** 変更操作の応答本文を、指定した待機上限までに受け取る。 */
  public JsonNode mutation(String method, String path, Object body, Duration timeout)
      throws IOException, InterruptedException {
    if (timeout == null
        || timeout.isZero()
        || timeout.isNegative()
        || timeout.compareTo(Duration.ofSeconds(180)) > 0)
      throw new IllegalArgumentException("Invalid mutation timeout");
    if (!Set.of("POST", "PUT", "PATCH", "DELETE").contains(method))
      throw new IllegalArgumentException("Invalid API mutation");
    return response(
        request(path)
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
            .build());
  }

  /** Require the Run input API's explicit acknowledgement. */
  void sendGuidance(
      String target, String project, String session, String message, boolean automatic)
      throws IOException, InterruptedException {
    response(
        request("/api/v1/runs/" + segment(target) + "/input" + (automatic ? "?automatic=true" : ""))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofByteArray(
                    JSON.writeValueAsBytes(
                        Map.of("projectId", project, "sessionId", session, "message", message))))
            .build(),
        true);
  }

  /** 依頼を受け付け、実行を担当する処理へ引き渡す。 */
  public JsonNode submit(String project, String session, String message, String receiptKey)
      throws IOException, InterruptedException {
    return submit(project, session, message, receiptKey, "EXCLUSIVE");
  }

  /** 依頼を受け付け、実行を担当する処理へ引き渡す。 */
  public JsonNode submit(
      String project, String session, String message, String receiptKey, String mode)
      throws IOException, InterruptedException {
    if (!receiptKey.matches("[A-Za-z0-9._:-]{1,128}"))
      throw new IllegalArgumentException("Invalid receipt key");
    if (!Set.of("EXCLUSIVE", "READ_ONLY", "CONVERSATION").contains(mode))
      throw new IllegalArgumentException("Invalid conversation mode");
    var body = new LinkedHashMap<String, Object>();
    body.put("projectId", project);
    body.put("sessionId", session);
    body.put("message", message);
    body.put("mode", mode);
    return submitAdmitted("/api/v1/chat", body, receiptKey);
  }

  /** 依頼を実行経路へ渡すため、診断を受け付ける。 */
  public JsonNode submitDiagnostic(Object body, String receiptKey)
      throws IOException, InterruptedException {
    return submitAdmitted("/api/v1/diagnostics", body, receiptKey);
  }

  /** 依頼を実行経路へ渡すため、文書復旧を受け付ける。 */
  public JsonNode submitDocumentRecovery(Object body, String receiptKey)
      throws IOException, InterruptedException {
    return submitAdmitted("/api/v1/document/recovery", body, receiptKey);
  }

  /** 依頼を実行経路へ渡すため、修復復旧を受け付ける。 */
  public JsonNode submitRepairRecovery(Object body, String receiptKey)
      throws IOException, InterruptedException {
    return submitAdmitted("/api/v1/repair/recovery", body, receiptKey);
  }

  /** 依頼を実行経路へ渡すため、論文を受け付ける。 */
  public JsonNode submitPaper(Object body, String receiptKey)
      throws IOException, InterruptedException {
    return submitAdmitted("/api/v1/paper/operations", body, receiptKey);
  }

  /** 依頼を実行経路へ渡すため、教材レビューを受け付ける。 */
  public JsonNode submitMaterialReview(Object body, String receiptKey)
      throws IOException, InterruptedException {
    return submitAdmitted("/api/v1/material-reviews", body, receiptKey);
  }

  /** 依頼を実行経路へ渡すため、記憶待機を受け付ける。 */
  public JsonNode submitMemorySleep(String project, Object body, String receiptKey)
      throws IOException, InterruptedException {
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (project == null || project.isBlank() || project.length() > 128)
      throw new IllegalArgumentException("Project identity required");
    return submitAdmitted(
        "/api/v1/projects/" + segment(project) + "/memory/sleep", body, receiptKey);
  }

  /** 依頼を実行経路へ渡すため、記憶要約を受け付ける。 */
  public JsonNode submitMemorySummary(String project, Object body, String receiptKey)
      throws IOException, InterruptedException {
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (project == null || project.isBlank() || project.length() > 128)
      throw new IllegalArgumentException("Project identity required");
    return submitAdmitted(
        "/api/v1/projects/" + segment(project) + "/memory/summarize", body, receiptKey);
  }

  /** 依頼を実行経路へ渡すため、記憶統合を受け付ける。 */
  public JsonNode submitMemoryConsolidation(String project, Object body, String receiptKey)
      throws IOException, InterruptedException {
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (project == null || project.isBlank() || project.length() > 128)
      throw new IllegalArgumentException("Project identity required");
    return submitAdmitted(
        "/api/v1/projects/" + segment(project) + "/memory/consolidate", body, receiptKey);
  }

  /** 軽量CLIでの対話で用いる権限の確認Google予定表を返す。 */
  public JsonNode authorizeGoogleCalendar(Object body, String receiptKey)
      throws IOException, InterruptedException {
    return submitAdmitted("/api/v1/google-calendar/authorize", body, receiptKey);
  }

  /** 軽量CLIでの対話で用いる再確認Google予定表を返す。 */
  public JsonNode refreshGoogleCalendar(Object body, String receiptKey)
      throws IOException, InterruptedException {
    return submitAdmitted("/api/v1/google-calendar/refresh-token", body, receiptKey);
  }

  /** 軽量CLIでの対話で用いる権限の確認Googleタスク一覧を返す。 */
  public JsonNode authorizeGoogleTasks(Object body, String receiptKey)
      throws IOException, InterruptedException {
    return submitAdmitted("/api/v1/google-tasks/authorize", body, receiptKey);
  }

  /** 依頼を実行経路へ渡すため、Admittedを受け付ける。 */
  private JsonNode submitAdmitted(String path, Object body, String receiptKey)
      throws IOException, InterruptedException {
    if (receiptKey == null || !receiptKey.matches("[A-Za-z0-9._:-]{1,128}"))
      throw new IllegalArgumentException("Invalid receipt key");
    try {
      return response(
          request(path)
              .timeout(Duration.ofSeconds(30))
              .header("Idempotency-Key", receiptKey)
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
              .build());
    } catch (ApiException rejected) {
      if (rejected.status() < 500 && rejected.status() != 408) throw rejected;
      return recoverReceipt(receiptKey);
    } catch (IOException lost) {
      return recoverReceipt(receiptKey);
    }
  }

  /** 処理を継続できる状態に戻すため、受付記録を復旧する。 */
  private JsonNode recoverReceipt(String receiptKey) throws IOException, InterruptedException {
    try {
      return get("/api/v1/chat/receipts/" + receiptKey);
    } catch (IOException unresolved) {
      throw new UncertainAcceptanceException(receiptKey);
    }
  }

  /** 軽量CLIでの対話で用いるイベント一覧を返す。 */
  public long events(String run, long after, Consumer<SseDecoder.Event> consumer)
      throws IOException, InterruptedException {
    long generation;
    synchronized (streams) {
      generation = subscriptionGeneration;
    }
    var request =
        request("/api/v1/runs/" + segment(run) + "/events")
            .timeout(eventHeaders)
            .setHeader("Accept", "text/event-stream")
            .header("Last-Event-ID", Long.toString(after))
            .GET()
            .build();
    var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    try (var body = response.body()) {
      synchronized (streams) {
        if (generation != subscriptionGeneration) return after;
        streams.add(body);
      }
      if (response.statusCode() != 200) throw new ApiException(response.statusCode());
      var decoder = new SseDecoder(after);
      decoder.read(new InputStreamReader(withIdleTimeout(body), StandardCharsets.UTF_8), consumer);
      return decoder.sequence();
    } finally {
      synchronized (streams) {
        streams.remove(response.body());
      }
    }
  }

  private InputStream withIdleTimeout(InputStream body) {
    return new FilterInputStream(body) {
      @Override
      public int read() throws IOException {
        var single = new byte[1];
        return read(single, 0, 1) == -1 ? -1 : Byte.toUnsignedInt(single[0]);
      }

      @Override
      public int read(byte[] bytes, int offset, int length) throws IOException {
        var pending = new AtomicBoolean(true);
        var timeout =
            deadlines.schedule(
                () -> {
                  if (pending.getAndSet(false)) closeStream(body);
                },
                eventIdle.toNanos(),
                TimeUnit.NANOSECONDS);
        try {
          return body.read(bytes, offset, length);
        } finally {
          timeout.cancel(false);
          if (!pending.getAndSet(false))
            throw new HttpTimeoutException("Backend SSE stream stopped sending data");
        }
      }
    };
  }

  private static void closeStream(InputStream stream) {
    try {
      stream.close();
    } catch (IOException ignored) {
      // Closing a failed or detached response is best effort.
    }
  }

  /**
   * 軽量CLIでの対話に関する関連付けの解除を処理する。
   *
   * <p>Stops this client's subscription; never sends cancellation.
   */
  public void detach() {
    List<InputStream> current;
    synchronized (streams) {
      subscriptionGeneration++;
      current = List.copyOf(streams);
      streams.clear();
    }
    current.forEach(BackendClient::closeStream);
  }

  /** 軽量CLIでの対話で用いるredactを返す。 */
  public String redact(String text) {
    return text.replace(key, "[redacted]");
  }

  /** 軽量CLIでの対話で用いる区間を返す。 */
  public static String segment(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  /** 軽量CLIでの対話で利用した資源や登録を解放し、利用を終了する。 */
  @Override
  public void close() {
    detach();
    http.close();
    deadlines.shutdownNow();
  }
}
