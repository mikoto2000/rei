package dev.mikoto2000.rei.chatgpt;

import static dev.mikoto2000.rei.chatgpt.PlanAppServerRpcTest.INIT;
import static dev.mikoto2000.rei.chatgpt.PlanAppServerRpcTest.JSON;
import static dev.mikoto2000.rei.chatgpt.PlanAppServerRpcTest.PROFILE;
import static dev.mikoto2000.rei.chatgpt.PlanAppServerRpcTest.THREAD;
import static dev.mikoto2000.rei.chatgpt.PlanAppServerRpcTest.TURN;
import static dev.mikoto2000.rei.chatgpt.PlanAppServerRpcTest.USAGE;
import static dev.mikoto2000.rei.chatgpt.PlanAppServerRpcTest.done;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.function.Function;

public final class AppServerTurnFixture {
  private AppServerTurnFixture() {}

  public static PlanAppServerClient.Launcher launcher(
      String mode, Function<String, String> review, Runnable onReceipt) {
    var base = plain(mode, review, onReceipt);
    if (!mode.startsWith("source-")) return base;
    return new PlanAppServerClient.Launcher() {
      public String version() {
        return "0.162.1";
      }

      public String platform() {
        return "windows";
      }

      public String authority() {
        return "fixture-source";
      }

      public PlanAppServerClient.Started start(
          TokenSet auth, Duration timeout, java.util.function.BooleanSupplier stop) {
        return base.start(auth, timeout, stop);
      }
    };
  }

  private static PlanAppServerClient.Launcher plain(
      String mode, Function<String, String> review, Runnable onReceipt) {
    boolean source = mode.startsWith("source-");
    return (auth, timeout, stop) -> {
      if ("launch-failure".equals(mode))
        throw ChatGptException.of(ChatGptException.Code.ROUTE_UNAVAILABLE);
      if ("version".equals(mode)) throw ChatGptException.of(ChatGptException.Code.PROTOCOL);
      return new PlanAppServerClient.Started(
          new HostToolRequest.Channel() {
            String saved;
            boolean sent;
            boolean interrupted;
            boolean eof;
            boolean waiting;
            final String parameters = "\"threadId\":\"thread-1\",\"turnId\":\"turn-1\",";
            final String tool =
                "\"namespace\":null,\"tool\":\"rei_read_source\",\"arguments\":{\"sourceId\":\"source-1\"}";
            final String item =
                parameters + "\"item\":{\"id\":\"call_1\",\"type\":\"dynamicToolCall\"," + tool;

            private long generation;
            private Long delivered;
            private boolean submitted;
            private boolean authorized;

            public HostToolRequest.Reply bind(HostToolRequest request) {
              final long originalGeneration = java.util.Objects.requireNonNull(delivered);
              delivered = null;
              return new HostToolRequest.Reply() {
                public synchronized HostToolRequest.Effects effects() {
                  HostToolRequest.check(
                      originalGeneration == generation && submitted && sent && !eof);
                  return new HostToolRequest.Effects(
                      covers(request.thread(), request.turn(), request.call(), "parent"),
                      covers(request.thread(), request.turn(), request.call(), "response"),
                      includedTokens());
                }

                public synchronized boolean disconnected() {
                  return eof;
                }

                public synchronized boolean current() {
                  return originalGeneration == generation
                      && !submitted
                      && !eof
                      && !interrupted
                      && outstanding(request);
                }

                public synchronized boolean submit(String frame, Runnable fence) {
                  // Inject the last possible change after the outer liveness check.
                  if (mode.equals("source-rpc-recycle")) generation++;
                  if (mode.equals("source-rpc-vanish")) eof = true;
                  if (!current()) return false;
                  fence.run();
                  if (!current()) return false;
                  submitted = true;
                  if (mode.equals("source-rpc-throw"))
                    throw new IllegalStateException("write failed");
                  if (mode.equals("source-rpc-cut")) {
                    eof = true;
                    throw new IllegalStateException("partial write");
                  }
                  authorized = true;
                  send(frame);
                  return true;
                }
              };
            }

            private boolean outstanding(HostToolRequest request) {
              return source
                  && !sent
                  && !(waiting && mode.equals("source-rpc-gone"))
                  && !mode.equals("source-channel")
                  && request.equals(new HostToolRequest("thread-1", "turn-1", "call_1", "0"));
            }

            private Integer includedTokens() {
              return mode.equals("source-no-tokens")
                  ? null
                  : mode.equals("source-bad-subtotal") ? 99 : 30;
            }

            private boolean covers(String thread, String turn, String call, String effect) {
              HostToolRequest.check(thread.equals("thread-1"));
              if (mode.equals("source-only-p")) return effect.equals("parent");
              if (mode.equals("source-only-d")) return effect.equals("response");
              return !mode.equals("source-forge")
                  && !mode.equals("source-neither")
                  && sent
                  && "turn-1".equals(turn)
                  && "call_1".equals(call);
            }

            final ArrayDeque<String> replies = new ArrayDeque<>();
            boolean turnAccepted;

            public void send(String frame) {
              if (eof) throw new AssertionError("write after EOF");
              try {
                var rpc = JSON.readTree(frame);
                switch (rpc.path("method").asText()) {
                  case "initialize" ->
                      replies.add(
                          "handshake".equals(mode)
                              ? "{}"
                              : source
                                  ? INIT.replace("0.154.0", "0.162.1").replace("linux", "windows")
                                  : INIT);
                  case "initialized" -> {}
                  case "permissionProfile/list" -> replies.add(PROFILE);
                  case "account/read" ->
                      replies.add(
                          "{\"id\":6,\"result\":{\"requiresOpenaiAuth\":false,\"account\":null}}"
                              .replace("null", "foreign-account".equals(mode) ? "{}" : "null"));
                  case "model/list" ->
                      replies.add(
                          "{\"id\":10,\"result\":{\"data\":[{\"model\":\"allowed\",\"hidden\":false}],\"nextCursor\":null}}"
                              .replace("false", Boolean.toString("hidden-model".equals(mode))));
                  case "thread/start" -> {
                    if (mode.startsWith("source-p-")) onReceipt.run();
                    if (source
                        ? !rpc.at("/params/dynamicTools")
                            .equals(JSON.valueToTree(HostToolRequest.declaration()))
                        : !rpc.path("params").path("dynamicTools").isEmpty())
                      throw new AssertionError("Unexpected tool advertisement");
                    replies.add(THREAD.replace("\"model\":\"model\"", "\"model\":\"allowed\""));
                  }
                  case "turn/start" -> {
                    var answer = review.apply(frame);
                    if ("lost-turn-receipt".equals(mode)) return;
                    replies.add(TURN);
                    if (source) {
                      saved = answer;
                      replies.add(
                          "{\"method\":\"item/started\",\"params\":{"
                              + item
                              + ",\"status\":\"inProgress\"}}}");
                      String request =
                          "{\"id\":0,\"method\":\"item/tool/call\",\"params\":{"
                              + parameters
                              + "\"callId\":\"call_1\","
                              + tool
                              + "}}";
                      replies.add(
                          mode.equals("source-invalid")
                              ? request.replace("source-1", "source-2")
                              : request);
                      if (mode.equals("source-duplicate-key"))
                        replies.add(request.replace("\"id\":0", "\"id\":0,\"id\":0"));
                      if (mode.equals("source-new-model"))
                        replies.add(
                            "{\"method\":\"model/rerouted\",\"params\":{\"threadId\":\"thread-1\",\"turnId\":\"turn-1\"}}");
                      if (mode.equals("source-repeat")) replies.add(request);
                      if (mode.equals("source-rpc-thread"))
                        replies.add(request.replace("thread-1", "thread-2"));
                      if (mode.equals("source-rpc-call"))
                        replies.add(request.replace("call_1", "call_2"));
                      if (mode.equals("source-swapped"))
                        replies.add(request.replace("\"id\":0", "\"id\":\"0\""));
                      if (mode.equals("source-same-id"))
                        replies.add(request.replace("call_1", "call_2"));
                      if (mode.equals("source-foreign-turn"))
                        replies.add(request.replace("turn-1", "turn-2"));
                      if (mode.equals("source-turn-end")) replies.add(done("completed"));
                      return;
                    }
                    if ("denied".equals(mode)) {
                      replies.add(
                          done("completed").replace("\"answer\"", JSON.writeValueAsString(answer)));
                      replies.add(USAGE.replace("17", "34"));
                      return;
                    }
                    if ("disconnect".equals(mode)) replies.add(USAGE);
                    if ("tool".equals(mode)) {
                      replies.add(
                          "{\"id\":92,\"method\":\"item/tool/call\",\"params\":{\"threadId\":\"thread-1\",\"turnId\":\"turn-1\",\"tool\":\"rei_read_source\",\"arguments\":{\"path\":\"docs/a.md\"}}}");
                    } else if (!"disconnect".equals(mode)) {
                      replies.add(USAGE.replace("17", "34"));
                      replies.add(USAGE.replace("17", "34"));
                      replies.add(
                          done("completed").replace("\"answer\"", JSON.writeValueAsString(answer)));
                    }
                  }
                  case "turn/interrupt" -> {
                    if (source) {
                      if (interrupted) throw new AssertionError("Repeated interrupt");
                      interrupted = true;
                      replies.add(done("interrupted"));
                      replies.add(USAGE);
                      replies.add(USAGE);
                    }
                  }
                  case "" -> {
                    if (!source
                        || !authorized
                        || sent
                        || !rpc.path("id").isIntegralNumber()
                        || rpc.path("id").asLong() != 0
                        || !rpc.at("/result/success").asBoolean()
                        || !frame.contains("original")
                        || frame.contains("replacement"))
                      throw new AssertionError("Invalid delivery");
                    sent = true;
                    if (mode.equals("source-written-lost"))
                      throw new IllegalStateException("lost write acknowledgment");
                    if (mode.equals("source-disconnect")) return;
                    if (mode.equals("source-receive-again"))
                      replies.add(
                          "{\"id\":0,\"method\":\"item/tool/call\",\"params\":{"
                              + parameters
                              + "\"callId\":\"call_1\","
                              + tool
                              + "}}");
                    if (mode.equals("source-tool-after"))
                      replies.add(
                          "{\"method\":\"item/started\",\"params\":{"
                              + item.replace("call_1", "call_2")
                              + ",\"status\":\"inProgress\"}}}");
                    replies.add(
                        "{\"method\":\"item/completed\",\"params\":{"
                            + item
                            + ",\"status\":\"completed\",\"success\":true,\"contentItems\":"
                            + rpc.at("/result/contentItems")
                            + "}}}");
                    if (!mode.equals("source-no-tokens"))
                      for (String tokens : java.util.List.of("40", "70", "70", "40"))
                        replies.add(USAGE.replace("17", tokens));
                    replies.add(
                        done("completed").replace("\"answer\"", JSON.writeValueAsString(saved)));
                  }
                  default -> throw new AssertionError("Unexpected successful tool reply or RPC");
                }
              } catch (java.io.IOException error) {
                throw new AssertionError(error);
              }
            }

            public String poll(Duration wait) {
              if (eof) throw new AssertionError("poll after EOF");
              if (turnAccepted) {
                turnAccepted = false;
                onReceipt.run();
                if ("elapsed".equals(mode)) return "";
              }
              String reply = replies.poll();
              if (reply != null && reply.contains("\"item/tool/call\"")) {
                delivered = generation;
                if (mode.equals("source-rpc-bind")) generation++;
              }
              if (reply != null
                  && reply.contains("\"turn/completed\"")
                  && mode.equals("source-rpc-proof")) generation++;
              if (TURN.equals(reply)) turnAccepted = true;
              if (reply == null && source && !sent && !interrupted) {
                waiting = true;
                eof = mode.equals("source-lost");
                return eof ? null : "";
              }
              eof = source && reply == null;
              return reply;
            }

            public void close() {}
          },
          "/isolated/workspace");
    };
  }
}
