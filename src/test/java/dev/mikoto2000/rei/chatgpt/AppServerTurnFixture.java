package dev.mikoto2000.rei.chatgpt;

import static dev.mikoto2000.rei.chatgpt.PlanAppServerRpcTest.*;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.function.Function;

public final class AppServerTurnFixture {
  private AppServerTurnFixture() {}

  public static PlanAppServerClient.Launcher launcher(
      String mode, Function<String, String> review, Runnable onReceipt) {
    return (auth, timeout, stop) ->
        new PlanAppServerClient.Started(
            new PlanAppServerRpc.Session() {
              final ArrayDeque<String> replies = new ArrayDeque<>();
              boolean turnAccepted;

              public void send(String frame) {
                try {
                  var rpc = JSON.readTree(frame);
                  switch (rpc.path("method").asText()) {
                    case "initialize" -> replies.add(INIT);
                    case "initialized" -> {}
                    case "permissionProfile/list" -> replies.add(PROFILE);
                    case "thread/start" -> {
                      if (!rpc.path("params").path("dynamicTools").isEmpty())
                        throw new AssertionError("Unexpected tool advertisement");
                      replies.add(THREAD.replace("\"model\":\"model\"", "\"model\":\"allowed\""));
                    }
                    case "turn/start" -> {
                      var answer = review.apply(frame);
                      replies.add(TURN);
                      if ("tool".equals(mode)) {
                        replies.add(
                            "{\"id\":92,\"method\":\"item/tool/call\",\"params\":{\"threadId\":\"thread-1\",\"turnId\":\"turn-1\",\"tool\":\"rei_read_source\",\"arguments\":{\"path\":\"docs/a.md\"}}}");
                      } else if (!"disconnect".equals(mode)) {
                        replies.add(USAGE.replace("17", "34"));
                        replies.add(USAGE.replace("17", "34"));
                        replies.add(
                            done("completed")
                                .replace("\"answer\"", JSON.writeValueAsString(answer)));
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
                }
                String reply = replies.poll();
                if (TURN.equals(reply)) turnAccepted = true;
                return reply;
              }

              public void close() {}
            },
            "/isolated/workspace");
  }
}
