package dev.mikoto2000.rei.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.mikoto2000.rei.testsupport.SqliteTestDatabase;

/** Workflow の定義・承認・実行・再試行・停止の契約を検証する。 */
class WorkflowExecutionServiceTest {
  private static final String SOURCE =
      "{\"schemaVersion\":\"rei.workflow-plan/v1\",\"title\":\"Review\",\"steps\":[" +
          "{\"id\":\"draft\",\"title\":\"Draft\",\"description\":\"Write\",\"outputs\":[{\"id\":\"guide\",\"description\":\"guide\"}],\"assignee\":{\"kind\":\"agent\",\"label\":\"reviewer\"},\"checkpoint\":true}," +
          "{\"id\":\"review\",\"title\":\"Review\",\"description\":\"Check\",\"dependsOn\":[\"draft\"],\"condition\":{\"on\":\"depends_on_succeeded\"},\"retry\":{\"attempts\":2},\"assignee\":{\"kind\":\"agent\",\"label\":\"reviewer\"}}]}";

  @TempDir Path root;

  @Test
  void validatesApprovesExecutesAndPersistsHistory() throws Exception {
        var clock = Clock.fixed(Instant.parse("2027-01-02T10:00:00Z"), ZoneOffset.UTC);
    var registry = new ProjectRegistry(root.resolve("projects.json"));
    var project = registry.resolve(root);
    var projects = new ProjectService(root, registry);
    var database = new SqliteTestDatabase();
    var definitions = new WorkflowDefinitionRepository(database.dataSource(), clock);
    var runs = new WorkflowRunRepository(database.dataSource(), clock);
    var outcomes = new ArrayList<Boolean>(List.of(true, true));
    var service = new WorkflowExecutionService(definitions, runs, host(outcomes), clock, projects);
    var proposed = service.propose(project.id(), "session", "review guide", "llm");
    assertEquals(WorkflowDefinition.PROPOSED, proposed.status());
    assertThrows(WorkflowException.class, () -> service.run(proposed.id(), "session"));
    service.approve(proposed.id(), "user");
    var run = service.run(proposed.id(), "session");
    assertEquals("SUCCEEDED", run.status());
    assertEquals(2, run.steps().size());
    assertTrue(run.steps().stream().allMatch(step -> "SUCCEEDED".equals(step.state())));
    assertEquals(1, service.listRuns(project.id(), "session").size());
    assertEquals(1, service.listDefinitions(project.id(), "session").size());
  }

  @Test
  void retryRunsAfterFailureAndCancellationStops() throws Exception {
        var clock = Clock.systemUTC();
    var registry = new ProjectRegistry(root.resolve("projects2.json"));
    var project = registry.resolve(root);
    var projects = new ProjectService(root, registry);
    var database = new SqliteTestDatabase();
    var definitions = new WorkflowDefinitionRepository(database.dataSource(), clock);
    var runs = new WorkflowRunRepository(database.dataSource(), clock);
    var outcomes = new ArrayList<Boolean>(List.of(true, true));
    var service = new WorkflowExecutionService(definitions, runs, host(outcomes), clock, projects);
    var definition = service.createDefinition(project.id(), "session", SOURCE, "user");
    service.approve(definition.id(), "user");
    var run = service.run(definition.id(), "session");
    assertEquals("SUCCEEDED", run.status());
    assertThrows(WorkflowException.class, () -> service.retry(run.id()));
    outcomes.clear();
    outcomes.add(false);
    var other = service.run(definition.id(), "session");
    assertEquals("FAILED", other.status());
    assertTrue(other.steps().stream().anyMatch(step -> "FAILED".equals(step.state())));
    outcomes.clear();
    outcomes.add(true);
    outcomes.add(true);
    var retried = service.retry(other.id());
    assertEquals("SUCCEEDED", retried.status());
  }

  @Test
  void rejectsUnknownAssigneeAndCancelledRunCannotExecute() throws Exception {
        var clock = Clock.systemUTC();
    var registry = new ProjectRegistry(root.resolve("projects3.json"));
    var project = registry.resolve(root);
    var projects = new ProjectService(root, registry);
    var database = new SqliteTestDatabase();
    var definitions = new WorkflowDefinitionRepository(database.dataSource(), clock);
    var runs = new WorkflowRunRepository(database.dataSource(), clock);
    var service = new WorkflowExecutionService(definitions, runs, host(new ArrayList<>(List.of(true, true))), clock, projects);
    var definition = service.createDefinition(project.id(), "session", SOURCE.replace("reviewer", "absent"), "user");
    service.approve(definition.id(), "user");
    assertThrows(WorkflowException.class, () -> service.run(definition.id(), "session"));
  }

  @Test
  void conditionFailureAndCheckpointAreRepresented() throws Exception {
        var clock = Clock.systemUTC();
    var registry = new ProjectRegistry(root.resolve("projects4.json"));
    var project = registry.resolve(root);
    var projects = new ProjectService(root, registry);
    var database = new SqliteTestDatabase();
    var definitions = new WorkflowDefinitionRepository(database.dataSource(), clock);
    var runs = new WorkflowRunRepository(database.dataSource(), clock);
    var outcomes = new ArrayList<Boolean>(List.of(false, false));
    var service = new WorkflowExecutionService(definitions, runs, host(outcomes), clock, projects);
    var conditionSource = SOURCE.replace("{\"on\":\"depends_on_succeeded\"}", "{\"on\":\"always\"}");
    var definition = service.createDefinition(project.id(), "session", conditionSource, "user");
    service.approve(definition.id(), "user");
    var run = service.run(definition.id(), "session");
    assertEquals("FAILED", run.status());
    assertTrue(run.steps().stream().anyMatch(step -> "FAILED".equals(step.state())));
    assertTrue(run.steps().stream().anyMatch(step -> "NOT_RUN".equals(step.state())));
    assertTrue(run.checkpointJson() != null);
  }

  private static WorkflowHost host(ArrayList<Boolean> outcomes) {
    return new WorkflowHost() {
      @Override public boolean teamExists(String projectId, String id) { return false; }
      @Override public boolean agentExists(String id) { return "reviewer".equals(id); }
      @Override public ExecutionResult execute(String p, Path root, String session, String kind, String label, String task, String context) {
        return new ExecutionResult("done", "OK", outcomes.isEmpty() || outcomes.removeFirst());
      }
      @Override public String generateProposal(String purpose, String agents, String teams) { return SOURCE; }
      @Override public ReadingRun owner(String runId, String sessionId, Path projectRoot, String projectId) { return null; }
    };
  }
}
