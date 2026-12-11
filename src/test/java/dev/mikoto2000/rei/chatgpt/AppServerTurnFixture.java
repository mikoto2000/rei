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
    return (auth, timeout, stop) -> {
      if ("launch-failure".equals(mode))
        throw ChatGptException.of(ChatGptException.Code.ROUTE_UNAVAILABLE);
      if ("version".equals(mode)) throw ChatGptException.of(ChatGptException.Code.PROTOCOL);
      return new PlanAppServerClient.Started(
          new PlanAppServerRpc.Session() {
            final ArrayDeque<String> replies = new ArrayDeque<>();
            boolean turnAccepted;

            public void send(String frame) {
              try {
                var rpc = JSON.readTree(frame);
                switch (rpc.path("method").asText()) {
                  case "initialize" -> replies.add("handshake".equals(mode) ? "{}" : INIT);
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
                    if (!rpc.path("params").path("dynamicTools").isEmpty())
                      throw new AssertionError("Unexpected tool advertisement");
                    replies.add(THREAD.replace("\"model\":\"model\"", "\"model\":\"allowed\""));
                  }
                  case "turn/start" -> {
                    var answer = review.apply(frame);
                    if ("lost-turn-receipt".equals(mode)) return;
                    replies.add(TURN);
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
                  case "turn/interrupt" -> {}
                  default -> throw new AssertionError("Unexpected successful tool reply or RPC");
                }
              } catch (java.io.IOException error) {
                throw new AssertionError(error);
              }
            }

            public String poll(Duration wait) {
              if (turnAccepted) {
                turnAccepted = false;
                onReceipt.run();
                if ("elapsed".equals(mode)) return "";
              }
              String reply = replies.poll();
              if (TURN.equals(reply)) turnAccepted = true;
              return reply;
            }

            public void close() {}
          },
          "/isolated/workspace");
    };
  }
}
