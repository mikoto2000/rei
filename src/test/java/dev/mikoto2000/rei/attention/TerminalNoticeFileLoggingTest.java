package dev.mikoto2000.rei.attention;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.core.chat.AgentRunContext;
import dev.mikoto2000.rei.event.AgentEvent;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.event.AgentEventType;
import dev.mikoto2000.rei.event.ErrorInformation;
import dev.mikoto2000.rei.event.InMemoryAgentEventBus;
import dev.mikoto2000.rei.testsupport.JavaFixtureCommand;
import dev.mikoto2000.rei.topic.DefaultSpeakDecisionPolicy;
import dev.mikoto2000.rei.topic.DeterministicTopicRanker;
import dev.mikoto2000.rei.topic.InMemoryCuriosityQueue;
import dev.mikoto2000.rei.topic.TemplateTopicMessageGenerator;
import dev.mikoto2000.rei.topic.TopicGenerationContext;
import dev.mikoto2000.rei.topic.TopicGeneratorProperties;
import dev.mikoto2000.rei.topic.TopicGeneratorService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Verifies the backend's production Logback configuration in an isolated JVM. */
@Tag("integration")
class TerminalNoticeFileLoggingTest {
  @TempDir Path directory;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void routineNoticesGoToTheConfiguredFileOnly(boolean override) throws Exception {
    Path defaultFile = directory.resolve("logs/rei.log");
    Path file = override ? directory.resolve("override/backend.log") : defaultFile;
    Path console = directory.resolve("console.txt");
    var builder =
        new ProcessBuilder(
                JavaFixtureCommand.command(directory, Fixture.class, directory.toString()))
            .directory(directory.toFile())
            .redirectErrorStream(true)
            .redirectOutput(console.toFile());
    builder.environment().remove("LOGGING_FILE_NAME");
    builder.environment().remove("LOGGING_CONFIG");
    builder.environment().remove("REI_LOG_FILE");
    if (override) builder.environment().put("REI_LOG_FILE", file.toString());
    var process = builder.start();
    try {
      assertTrue(process.waitFor(35, TimeUnit.SECONDS), "Logging fixture timed out");
      assertEquals(0, process.exitValue(), Files.readString(console));
    } finally {
      if (process.isAlive()) process.destroyForcibly();
    }
    String consoleText = Files.readString(console);
    assertFalse(consoleText.contains("Attention recorded:"), consoleText);
    assertFalse(consoleText.contains("NO_CANDIDATE"), consoleText);
    if (override) assertFalse(Files.exists(defaultFile));
    assertTrue(Files.isRegularFile(file), consoleText);

    var repository =
        new AttentionRepository(
            new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("attention.db")),
            Fixture.CLOCK);
    var expected =
        repository.list("project").stream()
            .filter(item -> item.kind().equals("RUN_COMPLETED"))
            .map(item ->
                "Attention recorded: kind=RUN_COMPLETED runId="
                    + item.runId()
                    + " attentionId="
                    + item.id())
            .sorted()
            .toList();
    assertEquals(2, expected.size());
    var lines = Files.readAllLines(file);
    var completionLines =
        lines.stream().filter(line -> line.contains("Attention recorded:")).toList();
    assertTrue(
        completionLines.stream().allMatch(line -> line.contains(" INFO ")),
        completionLines::toString);
    assertEquals(
        expected,
        completionLines.stream()
            .map(line -> line.substring(line.indexOf("Attention recorded:")))
            .sorted()
            .toList());
    assertEquals(
        1,
        lines.stream()
            .filter(line ->
                line.contains(" INFO ")
                    && line.contains("Topic generation skipped:")
                    && line.contains("reason=NO_CANDIDATE"))
            .count());
  }

  @Configuration(proxyBeanMethods = false)
  static class Fixture {
    private static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    public static void main(String[] args) {
      System.setProperty("spring.devtools.restart.enabled", "false");
      var application = new SpringApplication(Fixture.class);
      application.setWebApplicationType(WebApplicationType.NONE);
      Path directory = Path.of(args[0]);
      try (var context =
          application.run(
              "--spring.config.location=classpath:/application.yaml",
              "--spring.profiles.active=issue-775-fixture",
              "--logging.config=classpath:logback-spring.xml",
              "--rei.data-dir=" + directory)) {
        var bus = new InMemoryAgentEventBus();
        var factory = new AgentEventFactory(CLOCK);
        var repository =
            new AttentionRepository(
                new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("attention.db")),
                CLOCK);
        var attention = new AttentionService(repository, bus, bus, CLOCK, () -> 0);
        attention.start();
        try {
          var first = new AgentRunContext("first", "session", directory, "project");
          var second = new AgentRunContext("second", "session", directory, "project");
          bus.publish(factory.runCompleted("first", 1).withOwnership(first));
          // Restart the listener so the duplicate reaches the persisted Inbox deduplication.
          attention.close();
          attention.start();
          var seen = new ArrayList<AgentEvent>();
          bus.subscribe(seen::add);
          bus.subscribe(seen::add);
          bus.publish(factory.runCompleted("first", 1).withOwnership(first));
          bus.publish(factory.runCompleted("second", 1).withOwnership(second));
          bus.publish(factory.runCompleted("unowned", 1));
          var mismatched = factory.runCompleted("mismatched", 1);
          bus.publish(
              new AgentEvent(
                  mismatched.id(),
                  0,
                  CLOCK.instant(),
                  AgentEventType.AGENT_RUN_COMPLETED,
                  1,
                  "session",
                  null,
                  "different-run",
                  null,
                  null,
                  mismatched.payload(),
                  "project"));
          var failure = new ErrorInformation("FixtureFailure", "private fixture text", null);
          var cancelled = new AgentRunContext("cancelled", "session", directory, "project");
          bus.publish(factory.runCancelled("cancelled", failure).withOwnership(cancelled));
          var failureOwner = new AgentRunContext("actual-failure", "session", directory, "project");
          bus.publish(factory.runFailed("actual-failure", failure).withOwnership(failureOwner));
          assertEquals(
              2,
              seen.stream()
                  .filter(event ->
                      event.type() == AgentEventType.ATTENTION_REQUIRED
                          && "second".equals(event.runId()))
                  .count());
        } finally {
          attention.close();
        }
        var topicProperties = new TopicGeneratorProperties();
        topicProperties.setEnabled(true);
        var topic =
            new TopicGeneratorService(
                List.of(),
                new DeterministicTopicRanker(),
                new DefaultSpeakDecisionPolicy(topicProperties),
                new TemplateTopicMessageGenerator(),
                new InMemoryCuriosityQueue(),
                topicProperties,
                factory,
                new InMemoryAgentEventBus(),
                CLOCK);
        var generation =
            new TopicGenerationContext(List.of(), List.of(), CLOCK.instant(), List.of());
        assertEquals("NO_CANDIDATE", topic.run("topic", generation, false, false).reason());
      }
    }
  }
}
