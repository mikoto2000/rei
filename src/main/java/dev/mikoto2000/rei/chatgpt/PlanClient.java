package dev.mikoto2000.rei.chatgpt;

import static dev.mikoto2000.rei.chatgpt.ChatGptException.Code.AUTH_REQUIRED;
import static dev.mikoto2000.rei.chatgpt.ChatGptException.Code.CANCELLED;
import static dev.mikoto2000.rei.chatgpt.ChatGptException.Code.MODEL_UNAVAILABLE;
import static dev.mikoto2000.rei.chatgpt.ChatGptException.Code.PROTOCOL;
import static dev.mikoto2000.rei.chatgpt.ChatGptException.Code.RECEIVE_LIMIT;
import static dev.mikoto2000.rei.chatgpt.ChatGptException.Code.SEND_LIMIT;
import static dev.mikoto2000.rei.chatgpt.ChatGptException.Code.TIMEOUT;
import static dev.mikoto2000.rei.chatgpt.ChatGptException.Code.TRANSPORT;
import static dev.mikoto2000.rei.chatgpt.ChatGptException.Code.values;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * 計画を外部の接続先へ依頼する窓口。
 *
 * <p>Dedicated OAuth inference adapter: explicit request whitelist, no Tools, repair or retries.
 */
public final class PlanClient
    implements PlanInference,
        dev.mikoto2000.rei.modeloptions.ChatPlanAccounts,
        dev.mikoto2000.rei.modeloptions.PlanDelegationCatalog {
  /** モデル利用可能な項目上限バイト数。 */
  static final int MODEL_CATALOG_LIMIT_BYTES = 2 * 1024 * 1024;

  /** HTTP通信エラー上限バイト数。 */
  static final int HTTP_ERROR_LIMIT_BYTES = 65536;

  /**
   * ChatGPTとの連携で受け渡すモデルを表す。
   *
   * @param id 識別子
   * @param name 名前
   */
  public record Model(String id, String name) {}

  /**
   * ChatGPTとの連携で受け渡す入力を表す。
   *
   * @param role 役割
   * @param content 内容
   */
  public record Input(String role, String content) {
    /** 受け取った情報からInputを作成する。 */
    public Input {
      if (role == null || !Set.of("user", "assistant").contains(role) || content == null)
        throw new IllegalArgumentException("Explicit user/assistant text required");
    }

    /** ChatGPTとの連携の情報を、表示や診断で確認できる文字列表現にする。 */
    @Override
    public String toString() {
      return "Input[" + role + ", protected text]";
    }
  }

  /** 受け渡し先の形式に合わせて、要求を変換する。 */
  private static byte[] encodeRequest(String model, String instructions, List<Input> input) {
    return encodeRequest(model, instructions, input, false);
  }

  private static byte[] encodeRequest(
      String model, String instructions, List<Input> input, boolean fixed) {
    try {
      return new ObjectMapper()
          .configure(
              com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, fixed)
          .writeValueAsBytes(
              Map.of(
                  "model",
                  model,
                  "instructions",
                  instructions,
                  "input",
                  input,
                  "store",
                  false,
                  "stream",
                  true));
    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
      throw ChatGptException.of(PROTOCOL);
    }
  }

  /** ChatGPTとの連携で用いるencoded要求バイト数を返す。 */
  public static int encodedRequestBytes(String model, String instructions, List<Input> input) {
    return encodeRequest(model, instructions, input).length;
  }

  /**
   * ChatGPTとの連携で受け渡す利用可能な項目を表す。
   *
   * @param clientId クライアントの識別子
   * @param subject 対象
   * @param registrationId 登録識別子
   * @param expires 有効期限
   * @param models モデル一覧
   */
  private record Catalog(
      String clientId,
      String subject,
      String registrationId,
      Instant expires,
      List<Model> models) {}

  /** OAuth認証。 */
  private final PlanOAuth oauth;

  private final PlanRequestSlots requestSlots;
  private final Map<String, String> usagePauses = new ConcurrentHashMap<>();

  /** 通信経路。 */
  private final PlanTransport transport;

  /** 期限や記録日時の判定に使う時刻の取得元。 */
  private final Clock clock;

  private final dev.mikoto2000.rei.toolcontract.PlanDispatchOwnership delegationOwnership;

  /** 対象ごとの世代番号。 */
  private final Map<String, java.util.concurrent.atomic.AtomicInteger> generations =
      new ConcurrentHashMap<>();

  /** 保存や受け渡しに用いるデータ形式の変換。 */
  private final ObjectMapper json =
      new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  /** 利用可能な項目。 */
  private final Map<String, Catalog> catalog = new ConcurrentHashMap<>();

  /** 指定された値や利用先を使って、PlanClientを初期化する。 */
  public PlanClient(PlanOAuth oauth, PlanTransport transport, Clock clock) {
    this(oauth, transport, clock, 1);
  }

  /** Creates shared request admission with the operator's per-registration capacity. */
  public PlanClient(PlanOAuth oauth, PlanTransport transport, Clock clock, int maxConcurrent) {
    this(oauth, transport, clock, maxConcurrent, null);
  }

  @org.springframework.beans.factory.annotation.Autowired
  PlanClient(
      PlanOAuth oauth,
      PlanTransport transport,
      Clock clock,
      PlanProperties properties,
      java.util.Optional<dev.mikoto2000.rei.toolcontract.PlanDispatchOwnership> ownership) {
    this(oauth, transport, clock, properties.maxConcurrent(), ownership.orElse(null));
  }

  PlanClient(
      PlanOAuth oauth,
      PlanTransport transport,
      Clock clock,
      int maxConcurrent,
      dev.mikoto2000.rei.toolcontract.PlanDispatchOwnership ownership) {
    this.delegationOwnership = ownership;
    this.requestSlots = new PlanRequestSlots(maxConcurrent);
    this.oauth = oauth;
    this.transport = transport;
    this.clock = clock;
    oauth.onRegistrationInvalidated((account, registration, reason) -> {
      if (registration == null) stop(account, reason);
      else requestSlots.invalidate(account, registration, reason);
    });
  }

  public boolean enforcesDelegationOwnership() {
    return delegationOwnership != null;
  }

  public record AccountBinding(String registration, String billingScope) {}

  /** Reads the existing provider binding without refreshing credentials or requesting models. */
  public AccountBinding delegationBinding(String account) {
    return oauth.delegationBinding(account);
  }

  /** Verify the pinned model against the current registration's saved catalog without I/O. */
  public void requireVisibleDelegationModel(String account, String registration, String modelId) {
    var saved = catalog.get(account);
    if (saved == null
        || !registration.equals(saved.registrationId())
        || !clock.instant().isBefore(saved.expires())
        || saved.models().stream().noneMatch(model -> model.id().equals(modelId)))
      throw ChatGptException.of(MODEL_UNAVAILABLE);
  }

  public Lease managedAppLease(
      String account, String registration, String model, String billingScope) {
    requireVisibleDelegationModel(account, registration, model);
    var binding = delegationBinding(account);
    if (!new AccountBinding(registration, billingScope).equals(binding))
      throw ChatGptException.of(AUTH_REQUIRED);
    var token = oauth.access(account, registration);
    if (!registration.equals(token.registrationId())
        || !billingScope.equals(PlanOAuth.delegationScope(token)))
      throw ChatGptException.of(AUTH_REQUIRED);
    var lease =
        new Lease(
            token,
            () ->
                clock.instant().getEpochSecond() < token.expiresAt()
                    && registrationMatches(account, registration));
    requireAppOwner(lease, true);
    return lease;
  }

  void requireAppOwner(Lease lease, boolean managed) {
    if (!lease.valid().getAsBoolean()) throw ChatGptException.of(AUTH_REQUIRED);
    if (delegationOwnership == null) {
      if (managed) throw ChatGptException.of(ChatGptException.Code.PERMISSION_DENIED);
      return;
    }
    String scope = PlanOAuth.delegationScope(lease.tokens());
    if (managed) delegationOwnership.requireManaged(scope);
    else delegationOwnership.requireLegacy(scope);
  }

  private enum Dispatch {
    CHAT,
    LEGACY,
    FIXED,
    MANAGED
  }

  /** Observes local authorization without reading tokens into the common connection layer. */
  @Override
  public String registration(String account) {
    return oauth.registration(account);
  }

  private static void requireRegistration(String expected) {
    if (expected == null
        || expected.isBlank()
        || expected.length() > 128
        || expected.codePoints().anyMatch(Character::isISOControl))
      throw ChatGptException.of(AUTH_REQUIRED);
  }

  /** Admits one inference without acquiring a credential or retaining a whole Run. */
  @Override
  public dev.mikoto2000.rei.modeloptions.ChatPlanAccounts.Request begin(
      String account, String registration, String model) {
    requireRegistration(registration);
    var generation =
        generations.computeIfAbsent(
            account, value -> new java.util.concurrent.atomic.AtomicInteger());
    int initial = generation.get();
    if (model == null || model.isBlank() || model.codePoints().anyMatch(Character::isISOControl))
      throw ChatGptException.of(MODEL_UNAVAILABLE);
    var admitted =
        new java.util.concurrent.atomic.AtomicReference<
            dev.mikoto2000.rei.modeloptions.ChatPlanAccounts.Request>();
    // Pause publication and admission share one local linearization point, with no HTTP.
    usagePauses.compute(
        account,
        (ignored, paused) -> {
          if (!registration.equals(oauth.registration(account)))
            throw ChatGptException.of(AUTH_REQUIRED);
          if (registration.equals(paused))
            throw ChatGptException.of(ChatGptException.Code.USAGE_LIMIT);
          admitted.set(requestSlots.begin(account, registration));
          return paused;
        });
    var request = java.util.Objects.requireNonNull(admitted.get());
    try {
      if (generation.get() != initial || !registration.equals(oauth.registration(account)))
        throw ChatGptException.of(CANCELLED);
      return request;
    } catch (RuntimeException | Error failure) {
      request.close();
      throw failure;
    }
  }

  @Override
  public void pauseRequests(String account, String registration) {
    changeRequestPause(account, registration, true);
  }

  @Override
  public boolean requestsPaused(String account, String registration) {
    return account != null && registration != null && registration.equals(usagePauses.get(account));
  }

  @Override
  public void resumeRequests(String account, String registration) {
    changeRequestPause(account, registration, false);
  }

  private void changeRequestPause(String account, String registration, boolean paused) {
    requireRegistration(registration);
    usagePauses.compute(
        account,
        (ignored, previous) -> {
          if (!registration.equals(oauth.registration(account)))
            throw ChatGptException.of(AUTH_REQUIRED);
          return paused ? registration : null;
        });
  }

  /** Reuses the protected refresh and visible model catalog for an accepted account. */
  @Override
  public String credential(String account, String registration, String model) {
    requireRegistration(registration);
    if (!models(account, registration).contains(model))
      throw ChatGptException.of(MODEL_UNAVAILABLE);
    return oauth.access(account, registration).accessToken();
  }

  /** Keeps server order and verifies the account before refresh and after discovery. */
  @Override
  public List<String> models(String account, String registration) {
    requireRegistration(registration);
    oauth.access(account, registration);
    var values = models(account, false);
    oauth.access(account, registration);
    return values.stream().map(Model::id).toList();
  }

  /** ChatGPTとの連携で用いるモデル一覧を返す。 */
  public List<Model> models(String account, boolean refresh) {
    return models(account, refresh, null);
  }

  private List<Model> models(String account, boolean refresh, String registration) {
    var tokens = registration == null ? oauth.access(account) : oauth.access(account, registration);
    var saved = catalog.get(account);
    if (!refresh
        && saved != null
        && saved.clientId().equals(tokens.clientId())
        && saved.subject().equals(tokens.subject())
        && saved.registrationId().equals(tokens.registrationId())
        && clock.instant().isBefore(saved.expires())) return saved.models();
    try (var response =
        transport.send(
            URI.create(PlanOAuth.RESOURCE + "/models"),
            "GET",
            Map.of(
                "Authorization",
                "Bearer " + tokens.accessToken(),
                "Accept",
                "application/json",
                "Accept-Encoding",
                "identity"),
            null,
            Duration.ofSeconds(20),
            () -> false)) {
      var duration = Duration.ofSeconds(20);
      if (response.status() != 200) throw httpError(response, "models", duration, () -> false);
      String mediaType = mediaType(response);
      if (!mediaType.equals("application/json") || !identityEncoding(response))
        throw failure(PROTOCOL, response, "models", -1, MODEL_CATALOG_LIMIT_BYTES);
      byte[] bytes =
          PlanIO.read(
              response.body(),
              duration,
              () -> false,
              () -> PlanIO.prefix(response.body(), MODEL_CATALOG_LIMIT_BYTES));
      if (bytes.length > MODEL_CATALOG_LIMIT_BYTES)
        throw failure(RECEIVE_LIMIT, response, "models", bytes.length, MODEL_CATALOG_LIMIT_BYTES);
      JsonNode node;
      try {
        node = json.readTree(bytes);
        if (node == null || !node.path("models").isArray()) throw new IllegalArgumentException();
      } catch (IOException | RuntimeException invalid) {
        throw failure(PROTOCOL, response, "models", bytes.length, MODEL_CATALOG_LIMIT_BYTES);
      }
      var values = new ArrayList<Model>();
      var ids = new HashSet<String>();
      for (var model : node.path("models")) {
        if (!model.path("visibility").asText().equals("list")) continue;
        String id = PlanOAuth.required(model, "slug");
        if (!id.matches("[A-Za-z0-9_.-]{1,128}") || !ids.add(id))
          throw ChatGptException.of(PROTOCOL);
        values.add(new Model(id, PlanOAuth.required(model, "display_name")));
      }
      var result = List.copyOf(values);
      if (!tokens.registrationId().equals(oauth.registration(account)))
        throw ChatGptException.of(AUTH_REQUIRED);
      catalog.put(
          account,
          new Catalog(
              tokens.clientId(),
              tokens.subject(),
              tokens.registrationId(),
              clock.instant().plusSeconds(60),
              result));
      return result;
    } catch (ChatGptException e) {
      throw e;
    } catch (RuntimeException e) {
      throw ChatGptException.of(PROTOCOL);
    }
  }

  @Override
  public dev.mikoto2000.rei.modeloptions.PlanDelegationCatalog.View discover(
      String account, boolean refresh, boolean offline) {
    if (refresh && offline) throw new IllegalArgumentException("Conflicting discovery flags");
    String registration = registration(account);
    if (registration == null) throw ChatGptException.of(AUTH_REQUIRED);
    var saved = catalog.get(account);
    if (saved != null && !registration.equals(saved.registrationId())) saved = null;
    boolean fresh = saved != null && clock.instant().isBefore(saved.expires());
    boolean fetch = !offline && (refresh || !fresh);
    if (fetch) {
      models(account, true, registration);
      saved = catalog.get(account);
    }
    if (!registration.equals(registration(account))) throw ChatGptException.of(AUTH_REQUIRED);
    if (saved == null || !registration.equals(saved.registrationId()))
      return new dev.mikoto2000.rei.modeloptions.PlanDelegationCatalog.View(
          "UNVERIFIED", "NONE", null, false, List.of());
    return new dev.mikoto2000.rei.modeloptions.PlanDelegationCatalog.View(
        saved.models().isEmpty() ? "EMPTY" : "AVAILABLE",
        fetch ? "RUNTIME_METADATA" : "CACHE",
        saved.expires().minusSeconds(60),
        !clock.instant().isBefore(saved.expires()),
        saved.models().stream().map(Model::id).toList());
  }

  /** ChatGPTとの連携に関するキャッシュの無効化を処理する。 */
  public void invalidate() {
    catalog.clear();
  }

  /** 実行中の処理を停止する。 */
  public void stop(String account) {
    stop(account, dev.mikoto2000.rei.modeloptions.ChatPlanAccounts.Invalidation.STOPPED);
  }

  private void stop(
      String account, dev.mikoto2000.rei.modeloptions.ChatPlanAccounts.Invalidation reason) {
    generations
        .computeIfAbsent(account, a -> new java.util.concurrent.atomic.AtomicInteger())
        .incrementAndGet();
    requestSlots.invalidate(account, reason);
  }

  /**
   * ChatGPTとの連携で受け渡す利用権を表す。
   *
   * <p>Own SIWC credentials only; a logout/stop invalidates an in-flight external process.
   *
   * @param tokens トークン数
   * @param valid 有効
   */
  public record Lease(TokenSet tokens, BooleanSupplier valid) {
    /** ChatGPTとの連携の情報を、表示や診断で確認できる文字列表現にする。 */
    @Override
    public String toString() {
      return "Lease[protected]";
    }
  }

  /** ChatGPTとの連携で用いる利用権を返す。 */
  public Lease lease(String account, String model) {
    var generation =
        generations.computeIfAbsent(account, a -> new java.util.concurrent.atomic.AtomicInteger());
    int initial = generation.get();
    String registration = oauth.registration(account);
    if (registration == null) throw ChatGptException.of(AUTH_REQUIRED);
    if (models(account, false).stream().noneMatch(m -> m.id().equals(model)))
      throw ChatGptException.of(MODEL_UNAVAILABLE);
    var tokens = oauth.access(account);
    if (!registration.equals(tokens.registrationId())) throw ChatGptException.of(AUTH_REQUIRED);
    BooleanSupplier valid =
        () ->
            generation.get() == initial
                && clock.instant().getEpochSecond() < tokens.expiresAt()
                && registrationMatches(account, registration);
    if (!valid.getAsBoolean()) throw ChatGptException.of(AUTH_REQUIRED);
    return new Lease(tokens, valid);
  }

  private boolean registrationMatches(String account, String expected) {
    try {
      return expected.equals(oauth.registration(account));
    } catch (ChatGptException unavailable) {
      return false;
    }
  }

  /** ChatGPTとの連携で用いる推定を返す。 */
  public PlanSseAssembler.Result infer(
      String account,
      String model,
      String instructions,
      String task,
      Duration timeout,
      int sendLimit,
      int receiveLimit,
      BooleanSupplier cancelled) {
    return infer(
        account, model, instructions, task, timeout, sendLimit, receiveLimit, cancelled, () -> {});
  }

  /** ChatGPTとの連携で用いる推定を返す。 */
  public PlanSseAssembler.Result infer(
      String account,
      String model,
      String instructions,
      String task,
      Duration timeout,
      int sendLimit,
      int receiveLimit,
      BooleanSupplier cancelled,
      Runnable onDispatch) {
    return inferHistory(
        account,
        model,
        instructions,
        List.of(new Input("user", task)),
        timeout,
        sendLimit,
        receiveLimit,
        cancelled,
        onDispatch);
  }

  /** ChatGPTとの連携で用いる推定履歴を返す。 */
  public PlanSseAssembler.Result inferHistory(
      String account,
      String model,
      String instructions,
      List<Input> input,
      Duration timeout,
      int sendLimit,
      int receiveLimit,
      BooleanSupplier cancelled,
      Runnable onDispatch) {
    return inferHistory(
        account,
        model,
        instructions,
        input,
        timeout,
        sendLimit,
        receiveLimit,
        cancelled,
        onDispatch,
        Dispatch.CHAT);
  }

  public PlanSseAssembler.Result inferLegacyDelegation(
      String account,
      String model,
      String instructions,
      List<Input> input,
      Duration timeout,
      int sendLimit,
      int receiveLimit,
      BooleanSupplier cancelled,
      Runnable onDispatch) {
    return inferHistory(
        account,
        model,
        instructions,
        input,
        timeout,
        sendLimit,
        receiveLimit,
        cancelled,
        onDispatch,
        Dispatch.LEGACY);
  }

  private PlanSseAssembler.Result inferHistory(
      String account,
      String model,
      String instructions,
      List<Input> input,
      Duration timeout,
      int sendLimit,
      int receiveLimit,
      BooleanSupplier cancelled,
      Runnable onDispatch,
      Dispatch lane) {
    input = List.copyOf(input);
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (input.isEmpty() || input.size() > 16) throw ChatGptException.of(SEND_LIMIT);
    long deadline = System.nanoTime() + timeout.toNanos();
    var generation =
        generations.computeIfAbsent(account, a -> new java.util.concurrent.atomic.AtomicInteger());
    int initialGeneration = generation.get();
    BooleanSupplier stop = () -> cancelled.getAsBoolean() || generation.get() != initialGeneration;
    if (stop.getAsBoolean()) throw ChatGptException.of(CANCELLED);
    var registration = oauth.access(account).registrationId();
    if (!models(account, registration).contains(model))
      throw ChatGptException.of(MODEL_UNAVAILABLE);
    byte[] body = encodeRequest(model, instructions, input, true);
    if (body.length > sendLimit) throw ChatGptException.of(SEND_LIMIT);
    return inferEncoded(
        account, registration, model, body, deadline, receiveLimit, stop, onDispatch, null, lane);
  }

  /** Immutable request bytes from the existing Plan encoder, with a fixed auth registration. */
  public static final class FixedRequest {
    private final String account;
    private final String registration;
    private final String model;
    private final byte[] body;

    private FixedRequest(String account, String registration, String model, byte[] body) {
      this.account = account;
      this.registration = registration;
      this.model = model;
      this.body = body;
    }

    public String registration() {
      return registration;
    }

    public String selectedModel() {
      return model;
    }

    public int sizeBytes() {
      return body.length;
    }

    public String payloadDigest() {
      try {
        return java.util.HexFormat.of()
            .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(body));
      } catch (java.security.NoSuchAlgorithmException error) {
        throw new IllegalStateException("SHA-256 unavailable", error);
      }
    }
  }

  /**
   * Freezes the actual bytes to be approved. This operation does not use credentials or network.
   */
  public static FixedRequest fixRequest(
      String account,
      String registration,
      String model,
      String instructions,
      List<Input> input,
      int sendLimit) {
    requireRegistration(registration);
    input = List.copyOf(input);
    if (input.isEmpty() || input.size() > 16) throw ChatGptException.of(SEND_LIMIT);
    byte[] body = encodeRequest(model, instructions, input, true);
    if (body.length > sendLimit) throw ChatGptException.of(SEND_LIMIT);
    return new FixedRequest(account, registration, model, body);
  }

  /**
   * Sends a fixed request only when the existing registration and cached visible model still match.
   * The caller provides a host-owned fence around actual asynchronous dispatch.
   */
  public PlanSseAssembler.Result inferFixed(
      FixedRequest fixed,
      Duration timeout,
      int receiveLimit,
      BooleanSupplier cancelled,
      java.util.function.Consumer<Runnable> handoff) {
    return inferFixed(fixed, timeout, receiveLimit, cancelled, handoff, Dispatch.FIXED);
  }

  public PlanSseAssembler.Result inferManagedDelegation(
      FixedRequest fixed,
      Duration timeout,
      int receiveLimit,
      BooleanSupplier cancelled,
      java.util.function.Consumer<Runnable> handoff) {
    return inferFixed(fixed, timeout, receiveLimit, cancelled, handoff, Dispatch.MANAGED);
  }

  private PlanSseAssembler.Result inferFixed(
      FixedRequest fixed,
      Duration timeout,
      int receiveLimit,
      BooleanSupplier cancelled,
      java.util.function.Consumer<Runnable> handoff,
      Dispatch lane) {
    if (!(transport instanceof PlanTransport.Guarded))
      throw ChatGptException.of(ChatGptException.Code.PERMISSION_DENIED);
    java.util.Objects.requireNonNull(handoff);
    long deadline = System.nanoTime() + timeout.toNanos();
    if (!fixed.registration.equals(oauth.registration(fixed.account)))
      throw ChatGptException.of(AUTH_REQUIRED);
    requireVisibleDelegationModel(fixed.account, fixed.registration, fixed.model);
    return inferEncoded(
        fixed.account,
        fixed.registration,
        fixed.model,
        fixed.body,
        deadline,
        receiveLimit,
        cancelled,
        () -> {},
        handoff,
        lane);
  }

  private PlanSseAssembler.Result inferEncoded(
      String account,
      String registration,
      String model,
      byte[] body,
      long deadline,
      int receiveLimit,
      BooleanSupplier stop,
      Runnable onDispatch,
      java.util.function.Consumer<Runnable> handoff,
      Dispatch lane) {
    try (var request = begin(account, registration, model)) {
      var invalidated = request.invalidated().toCompletableFuture();
      BooleanSupplier requestStop = () -> stop.getAsBoolean() || invalidated.isDone();
      var token = oauth.access(account, registration);
      if (requestStop.getAsBoolean()) throw ChatGptException.of(CANCELLED);
      if (System.nanoTime() >= deadline) throw ChatGptException.of(TIMEOUT);
      if (lane == Dispatch.LEGACY && delegationOwnership != null)
        delegationOwnership.requireLegacy(PlanOAuth.delegationScope(token));
      if (lane == Dispatch.MANAGED) {
        if (delegationOwnership == null)
          throw ChatGptException.of(ChatGptException.Code.PERMISSION_DENIED);
        delegationOwnership.requireManaged(PlanOAuth.delegationScope(token));
      }
      onDispatch.run();
      var uri = URI.create(PlanOAuth.RESOURCE + "/responses");
      var headers =
          Map.of(
              "Authorization", "Bearer " + token.accessToken(),
              "Content-Type", "application/json",
              "Accept", "text/event-stream",
              "Accept-Encoding", "identity");
      var sendTimeout = Duration.ofNanos(deadline - System.nanoTime());
      try (var response =
          handoff == null
              ? transport.send(uri, "POST", headers, body, sendTimeout, requestStop)
              : ((PlanTransport.Guarded) transport)
                  .sendGuarded(
                      uri,
                      "POST",
                      headers,
                      body.clone(),
                      sendTimeout,
                      requestStop,
                      start ->
                          handoff.accept(() -> {
                            if (requestStop.getAsBoolean()) throw ChatGptException.of(CANCELLED);
                            if (!registration.equals(oauth.registration(account)))
                              throw ChatGptException.of(AUTH_REQUIRED);
                            if (System.nanoTime() >= deadline) throw ChatGptException.of(TIMEOUT);
                            start.run();
                          }))) {
        var remaining = Duration.ofNanos(Math.max(1, deadline - System.nanoTime()));
        if (response.status() != 200) {
          var failure = httpError(response, "responses", remaining, requestStop);
          if (failure.confirmedAppUsageLimit()) pauseRequests(account, registration);
          throw failure;
        }
        String type = mediaType(response);
        if ((!type.isEmpty() && !type.equals("text/event-stream")) || !identityEncoding(response))
          throw failure(PROTOCOL, response, "responses", -1, receiveLimit);
        var assembler = new PlanSseAssembler();
        var result =
            PlanIO.read(
                response.body(),
                remaining,
                requestStop,
                () -> {
                  try {
                    return assembler.read(response.body(), receiveLimit, type.isEmpty());
                  } catch (ChatGptException e) {
                    throw failure(
                        e.code(), response, "responses", assembler.receivedBytes(), receiveLimit);
                  }
                });
        if (assembler.confirmedAppUsageLimit()) pauseRequests(account, registration);
        return result;
      }
    }
  }

  /** ChatGPTとの連携で用いるメディア種別を返す。 */
  private static String mediaType(PlanTransport.Response response) {
    return response.contentType() == null
        ? ""
        : response.contentType().split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
  }

  /** ChatGPTとの連携において、識別情報文字コードに該当するか判定する。 */
  private static boolean identityEncoding(PlanTransport.Response response) {
    return response.contentEncoding() == null
        || response.contentEncoding().isBlank()
        || response.contentEncoding().equalsIgnoreCase("identity");
  }

  /** 処理を継続できなかった理由を、失敗情報として表す。 */
  private static ChatGptException failure(
      ChatGptException.Code code,
      PlanTransport.Response response,
      String operation,
      int received,
      int limit) {
    return ChatGptException.response(
        code, operation, response.status(), mediaType(response), received, limit, "");
  }

  /** ChatGPTとの連携で用いるHTTP通信エラーを返す。 */
  private ChatGptException httpError(
      PlanTransport.Response response, String operation, Duration timeout, BooleanSupplier stop) {
    byte[] bytes =
        PlanIO.read(
            response.body(),
            timeout,
            stop,
            () -> PlanIO.prefix(response.body(), HTTP_ERROR_LIMIT_BYTES));
    String code = "";
    // A truncated or encoded body cannot establish an API code. Preserve the observed status.
    if (bytes.length <= HTTP_ERROR_LIMIT_BYTES
        && identityEncoding(response)
        && mediaType(response).equals("application/json")) {
      try {
        var node = json.readTree(bytes);
        if (node != null) code = node.path("error").path("code").asText();
      } catch (Exception failure) {
        org.slf4j.LoggerFactory.getLogger(PlanClient.class)
            .debug("Could not decode HTTP error code ({})", failure.getClass().getSimpleName());
      }
    }
    var classified = PlanSseAssembler.classify(code, response.status());
    if (classified == PROTOCOL && response.status() >= 500 && response.status() != 503)
      classified = TRANSPORT;
    return ChatGptException.response(
        classified,
        operation,
        response.status(),
        mediaType(response),
        bytes.length,
        HTTP_ERROR_LIMIT_BYTES,
        code);
  }
}
