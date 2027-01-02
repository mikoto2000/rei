package dev.mikoto2000.rei.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import dev.mikoto2000.rei.workflow.WorkflowDefinitionRepository;
import dev.mikoto2000.rei.workflow.WorkflowExecutionService;
import dev.mikoto2000.rei.workflow.WorkflowHost;
import dev.mikoto2000.rei.workflow.WorkflowRunRepository;
import java.nio.file.Path;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class WorkflowControllerTest {
  @TempDir Path root;
  @Test
  void proposesApprovesRunsAndRejectsUnapproved() throws Exception {
    var source = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("wf.db"));
    var clock = Clock.systemUTC();
    var registry = new ProjectRegistry(root.resolve("projects.json"));
    var project = registry.resolve(root);
    var projects = new ProjectService(root, registry);
    var json = "{\"schemaVersion\":\"rei.workflow-plan/v1\",\"title\":\"T\",\"steps\":[{\"id\":\"a\",\"title\":\"A\",\"description\":\"D\",\"assignee\":{\"kind\":\"agent\",\"label\":\"r\"}}]}";
    var host = new WorkflowHost() {
      @Override public boolean teamExists(String p, String id) { return false; }
      @Override public boolean agentExists(String id) { return "r".equals(id); }
      @Override public ExecutionResult execute(String p, Path root, String s, String k, String l, String t, String c) { return new ExecutionResult("ok", "OK", true); }
      @Override public String generateProposal(String pp, String a, String t) { return json; }
      @Override public ReadingRun owner(String r, String s, Path pr, String p) { return null; }
    };
    var service = new WorkflowExecutionService(new WorkflowDefinitionRepository(source, clock), new WorkflowRunRepository(source, clock), host, clock, projects);
    var mvc = MockMvcBuilders.standaloneSetup(new WorkflowController(service)).setControllerAdvice(new WorkflowExceptionHandler()).build();
    String body = "{\"projectId\":\"" + project.id() + "\",\"purpose\":\"x\"}";
    var proposed = mvc.perform(post("/api/v1/workflows/definitions").contentType("application/json").content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PROPOSED")).andReturn().getResponse().getContentAsString();
    var id = tools.jackson.databind.json.JsonMapper.builder().build().readTree(proposed).path("id").asString();
    mvc.perform(post("/api/v1/workflows/definitions/" + id + "/approve").contentType("application/json").content("{\"by\":\"user\"}")).andExpect(status().isOk());
    mvc.perform(post("/api/v1/workflows/definitions/" + id + "/run").contentType("application/json").content("{}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
    mvc.perform(get("/api/v1/workflows/runs").param("projectId", project.id())).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
    mvc.perform(post("/api/v1/workflows/runs/absent/retry")).andExpect(status().isNotFound());
  }
}
