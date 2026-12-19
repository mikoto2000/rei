package dev.mikoto2000.rei.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.jline.terminal.impl.DumbTerminal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AutonomousPublicationMenuTest {
  @TempDir Path root;

  @Test
  void publishesTheSelectedRevisionOnceAndNeverPostsOnCancelOrStaleContent() throws Exception {
    for (String mode : new String[] {"publish", "cancel", "stale"}) {
      var posts = new AtomicInteger();
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/api/v1/autonomous/drafts",
          exchange -> {
            try (exchange) {
              String row =
                  "{\"id\":\"draft-one\",\"state\":\"PENDING_REVIEW\",\"target\":{\"handle\":\"rei.example\",\"did\":\"did:plc:example\"},\"content\":{\"revision\":7,\"text\":\"確認する全文\",\"bodyHash\":\"hash\"}}";
              String path = exchange.getRequestURI().getPath();
              String response = row;
              if (path.endsWith("/publish")) {
                posts.incrementAndGet();
                assertEquals("POST", exchange.getRequestMethod());
                var input = BackendClient.JSON.readTree(exchange.getRequestBody());
                assertEquals(7, input.path("expectedRevision").asInt());
                assertEquals(1, input.size());
              } else if (path.endsWith("/draft-one")) {
                if (mode.equals("stale"))
                  response = row.replace("\"revision\":7", "\"revision\":8");
              } else response = "[" + row + "]";
              var bytes = response.getBytes(StandardCharsets.UTF_8);
              exchange.sendResponseHeaders(200, bytes.length);
              exchange.getResponseBody().write(bytes);
            }
          });
      server.start();
      try (var backend =
              new BackendClient(
                  URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "fixture");
          var client =
              new TerminalClient(
                  backend,
                  root.resolve(mode),
                  true,
                  new DumbTerminal(
                      new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream()))) {
        client.publishDraftMenu(items -> {
          assertEquals("確認する全文", items.getFirst().text());
          assertTrue(items.getFirst().target().contains("did:plc:example"));
          return mode.equals("cancel") ? Optional.empty() : Optional.of(items.getFirst());
        });
        assertEquals(mode.equals("publish") ? 1 : 0, posts.get());
      } finally {
        server.stop(0);
      }
    }
  }
}
