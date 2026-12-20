package dev.mikoto2000.rei.llm;

import java.util.function.Consumer;
import java.util.function.Function;
import org.springframework.ai.chat.model.ChatModel;

/** Bounded native models sharing a host-owned transport, with no ambient connection lookup. */
final class PinnedChatModels implements AutoCloseable {
  private final Function<RunLlmConnection, String> credential;
  private final Consumer<RunLlmConnection> verify;
  private final dev.mikoto2000.rei.llm.capture.CaptureStore captures;
  private final java.util.function.BiFunction<RunLlmConnection, ChatModel, ChatModel> decorate;
  private final org.springframework.util.ConcurrentLruCache<RunLlmConnection, ChatModel> cache;
  private final java.util.concurrent.atomic.AtomicBoolean closed =
      new java.util.concurrent.atomic.AtomicBoolean();
  private final okhttp3.OkHttpClient transport;

  private record ScoringKey(RunLlmConnection accepted, RunLlmConnection route) {}

  private final org.springframework.util.ConcurrentLruCache<ScoringKey, ChatModel> scoringCache =
      new org.springframework.util.ConcurrentLruCache<>(
          64, key -> create(key.route(), key.accepted()));

  ChatModel scoringModel(RunLlmConnection accepted, RunLlmConnection route) {
    verify(accepted);
    return scoringCache.get(new ScoringKey(accepted, route));
  }

  private static okhttp3.OkHttpClient transport(okhttp3.Dns dns) {
    return new okhttp3.OkHttpClient.Builder()
        .dns(dns)
        .proxy(java.net.Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build();
  }

  PinnedChatModels(
      Function<RunLlmConnection, String> credential,
      Consumer<RunLlmConnection> verify,
      dev.mikoto2000.rei.llm.capture.CaptureStore captures,
      int capacity) {
    this(credential, verify, captures, capacity, Function.identity());
  }

  PinnedChatModels(
      Function<RunLlmConnection, String> credential,
      Consumer<RunLlmConnection> verify,
      dev.mikoto2000.rei.llm.capture.CaptureStore captures,
      int capacity,
      Function<ChatModel, ChatModel> decorate) {
    this(credential, verify, captures, capacity, (connection, model) -> decorate.apply(model));
    java.util.Objects.requireNonNull(decorate);
  }

  ChatModel model(RunLlmConnection connection) {
    verify(connection);
    return cache.get(connection);
  }

  PinnedChatModels(
      Function<RunLlmConnection, String> credential,
      Consumer<RunLlmConnection> verify,
      dev.mikoto2000.rei.llm.capture.CaptureStore captures,
      int capacity,
      java.util.function.BiFunction<RunLlmConnection, ChatModel, ChatModel> decorate) {
    this(credential, verify, captures, capacity, decorate, okhttp3.Dns.SYSTEM);
  }

  PinnedChatModels(
      Function<RunLlmConnection, String> credential,
      Consumer<RunLlmConnection> verify,
      dev.mikoto2000.rei.llm.capture.CaptureStore captures,
      int capacity,
      java.util.function.BiFunction<RunLlmConnection, ChatModel, ChatModel> decorate,
      okhttp3.Dns dns) {
    this.transport = transport(dns);
    if (capacity < 1) throw new IllegalArgumentException("Model cache capacity must be positive");
    this.credential = java.util.Objects.requireNonNull(credential);
    this.verify = java.util.Objects.requireNonNull(verify);
    this.captures = captures;
    this.decorate = java.util.Objects.requireNonNull(decorate);
    this.cache = new org.springframework.util.ConcurrentLruCache<>(capacity, this::create);
  }

  java.util.List<String> models(RunLlmConnection connection) {
    verify(connection);
    var client =
        PinnedOpenAiClients.openModels(
            connection,
            () -> {
              verify(connection);
              return credential.apply(connection);
            },
            transport,
            java.util.List.of(),
            () -> verify(connection));
    try {
      return client.models().list().data().stream()
          .map(com.openai.models.models.Model::id)
          .filter(id ->
              !id.isBlank()
                  && id.length() <= 1024
                  && id.codePoints().noneMatch(Character::isISOControl))
          .distinct()
          .sorted()
          .toList();
    } catch (RuntimeException failure) {
      var denial = dev.mikoto2000.rei.toolcontract.DelegationProblem.find(failure);
      if (denial != null)
        throw new dev.mikoto2000.rei.toolcontract.DelegationProblem(denial.code());
      var status =
          failure instanceof com.openai.errors.OpenAIServiceException response
              ? ": HTTP " + response.statusCode()
              : "";
      // SDK exception bodies are untrusted and can echo credentials. Expose only a status.
      throw new IllegalStateException("Selected chat endpoint model catalog unavailable" + status);
    } finally {
      client.close();
    }
  }

  private ChatModel create(RunLlmConnection connection) {
    return create(connection, connection);
  }

  private ChatModel create(RunLlmConnection connection, RunLlmConnection authority) {
    verify(authority);
    if (connection.endpoint().apiType() == LlmApiType.RESPONSES && connection.named())
      ResponsesProfilePolicy.requireConnection(connection);
    var client = client(connection, java.util.List.of(), authority);
    try {
      if (connection.endpoint().apiType() == LlmApiType.RESPONSES && connection.named())
        return decorate.apply(
            connection,
            ResponsesAdapter.createForRun(
                connection,
                (org.springframework.ai.openai.responses.OpenAiResponsesChatOptions)
                    RunNativeOptions.options(connection),
                client));
      if (connection.endpoint().apiType() == LlmApiType.RESPONSES)
        return decorate.apply(
            connection,
            ResponsesAdapter.createWithClient(
                connection.endpoint(),
                (org.springframework.ai.openai.responses.OpenAiResponsesChatOptions)
                    RunNativeOptions.options(connection),
                client,
                true));
      var model =
          org.springframework.ai.openai.OpenAiChatModel.builder()
              .options(
                  (org.springframework.ai.openai.OpenAiChatOptions)
                      RunNativeOptions.options(connection))
              .openAiClient(client)
              .openAiClientAsync(client.async())
              .build();
      ChatModel captured =
          captures == null
              ? model
              : new CapturingChatModel(
                  model,
                  captures,
                  interceptor -> client(connection, java.util.List.of(interceptor)));
      return decorate.apply(
          connection,
          connection.named() ? new NamedChatMessages(captured, connection.endpoint()) : captured);
    } catch (RuntimeException | Error failed) {
      client.close();
      throw failed;
    }
  }

  private com.openai.client.OpenAIClient client(
      RunLlmConnection connection, java.util.List<okhttp3.Interceptor> extra) {
    return client(connection, extra, connection);
  }

  private com.openai.client.OpenAIClient client(
      RunLlmConnection connection,
      java.util.List<okhttp3.Interceptor> extra,
      RunLlmConnection authority) {
    var interceptors = new java.util.ArrayList<okhttp3.Interceptor>();
    interceptors.add(
        new ChatStreamTimeoutInterceptor(connection.endpoint().readTimeout(), connection.named()));
    interceptors.add(new ShowUiSdkRequestInterceptor());
    interceptors.addAll(extra);
    return PinnedOpenAiClients.open(
        connection,
        () -> {
          verify(authority);
          return credential.apply(authority);
        },
        transport,
        interceptors,
        () -> verify(authority));
  }

  private void verify(RunLlmConnection connection) {
    if (closed.get()) throw new IllegalStateException("Run model transport is closed");
    verify.accept(connection);
  }

  @Override
  public void close() {
    if (!closed.compareAndSet(false, true)) return;
    cache.clear();
    scoringCache.clear();
    transport.dispatcher().cancelAll();
    transport.connectionPool().evictAll();
    transport.dispatcher().executorService().shutdown();
  }
}
