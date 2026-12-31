package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import dev.mikoto2000.rei.chatgpt.ManagedPlanClientFixture;
import dev.mikoto2000.rei.core.policy.ActionCapability;
import dev.mikoto2000.rei.core.policy.ApprovalCommand;
import dev.mikoto2000.rei.core.policy.ToolApprovalRepository;
import dev.mikoto2000.rei.core.policy.ToolPermissionGuard;
import dev.mikoto2000.rei.core.policy.ToolPermissionPolicy;
import dev.mikoto2000.rei.core.policy.ToolPermissionProperties;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.delegationplan.PlanHttpDelegationBackend;
import dev.mikoto2000.rei.delegationplan.PlanShellExecution;
import dev.mikoto2000.rei.delegationplan.VerifiedPlanRoutes;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.storage.SqliteDelegationLedger;
import dev.mikoto2000.rei.storage.SqlitePlanDispatchOwnership;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import dev.mikoto2000.rei.storage.StorageObjectRegistry;
import dev.mikoto2000.rei.subagent.SubAgentCommand;
import dev.mikoto2000.rei.subagent.SubAgentProperties;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import dev.mikoto2000.rei.subagent.TeamCommand;
import dev.mikoto2000.rei.testsupport.AdjustableClock;
import dev.mikoto2000.rei.ui.shell.RootCommand;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import picocli.CommandLine;
import tools.jackson.databind.json.JsonMapper;

@Tag("integration")
@Timeout(30)
class TeamFixedPlanIntegrationTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PROJECT = "00000000-0000-4000-8000-000000000712";
  private static final String SESSION = "fixture-session";
  private static final String TASK = "/team run fixture --task \"Review the synthetic fixture\"";
  private static final String TEAM =
      """
      api-version: rei.team/v1
      id: fixture
      name: Fixture Team
      description: Review a synthetic change
      leader: reviewer
      members:
        - id: tester
          agent: tests
        - id: reviewer
          agent: review
      """;
  private static final String AGENTS =
      """
      api-version: rei.delegation/v1
      roles:
        - id: tester
          name: Test engineer
          system-prompt: Inspect the fixture tests.
        - id: reviewer
          name: Reviewer
          system-prompt: Inspect the fixture logic.
      profiles:
        - id: tests-local
          type: plan-http
          auth: {method: plan-registration, ref: default}
          billing-route: fixture-plan
          model: {mode: explicit, id: allowed}
        - id: review-local
          type: plan-http
          auth: {method: plan-registration, ref: default}
          billing-route: fixture-plan
          model: {mode: explicit, id: allowed}
      policies:
        - id: fixed
          access: {data-mode: fixed-snapshot, paths: [docs/**]}
          approval: {external: per-run}
      agents:
        - id: tests
          role: tester
          policy: fixed
          backend: {default: tests-local}
        - id: review
          role: reviewer
          policy: fixed
          backend: {default: review-local}
      """;

  @TempDir Path root;

  @Test
  void runsExternalTeamMembersThroughExistingFixedPlanApprovalAndAggregatesResults()
      throws Exception {
    var wire = new CopyOnWriteArrayList<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/models",
        exchange -> {
          byte[] bytes =
              "{\"models\":[{\"slug\":\"allowed\",\"display_name\":\"Allowed\",\"visibility\":\"list\"}]}"
                  .getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, bytes.length);
          try (var stream = exchange.getResponseBody()) {
            stream.write(bytes);
          }
        });
    server.createContext(
        "/v1/responses",
        exchange -> {
          try (exchange) {
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            wire.add(body);
            var input =
                JSON.readTree(JSON.readTree(body).path("input").get(0).path("content").asString());
            var source = input.path("sources").get(0);
            var payload =
                Map.of(
                    "conclusion",
                    "checked",
                    "subagent",
                    Map.of(
                        "status",
                        "SUCCESS",
                        "summary",
                        "checked",
                        "result",
                        Map.of("checked", true),
                        "warnings",
                        List.of()),
                    "findings",
                    List.of(),
                    "proposals",
                    List.of(),
                    "unverified",
                    List.of(),
                    "scope",
                    List.of(source.path("path").asString()),
                    "references",
                    List.of(
                        Map.of(
                            "referenceId", source.path("referenceId").asString(),
                            "path", source.path("path").asString(),
                            "quote", "original",
                            "sha256", source.path("sha256").asString())));
            byte[] bytes =
                ManagedPlanClientFixture.stream(JSON.writeValueAsString(payload))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
          }
        });
    server.start();
    try (var gate = new StorageMigrationCoordinator(root.resolve("data"))) {
      gate.prepare();
      var db = new StorageDatabase(root.resolve("data"));
      var clock = new AdjustableClock(Instant.ofEpochMilli(System.currentTimeMillis()));
      var ownership = new SqlitePlanDispatchOwnership(db);
      var client =
          ManagedPlanClientFixture.loopback(
              root.resolve("credentials"), clock, ownership, server.getAddress().getPort());
      var account = client.delegationBinding("default");
      var config = Files.createDirectory(root.resolve("config"));
      var agents = Files.createDirectory(config.resolve("delegation")).resolve("agents.yaml");
      var teams = config.resolve("teams");
      Files.createDirectories(teams);
      Files.writeString(agents, AGENTS);
      Files.writeString(teams.resolve("fixture.yaml"), TEAM);
      var projectDir = Files.createDirectory(root.resolve("project"));
      Files.createDirectories(projectDir.resolve("docs"));
      Files.writeString(projectDir.resolve("docs/a.md"), "original");
      var policy = new SubAgentToolPolicy(Set.of("readMultiFile"));
      var backends = new BackendRegistry(List.of(new PlanHttpDelegationBackend()));
      var configs =
          new DelegationConfiguration(
              new DelegationConfigLoader(config.resolve("delegation"), policy, ignored -> false));
      var service =
          new DelegationService(
              backends,
              (p, m) -> {
                throw new AssertionError();
              },
              policy);
      var administration =
          new DelegationAdministration(
              configs,
              service,
              backends,
              (c, m) -> {
                throw new AssertionError();
              },
              clock,
              client);
      var approvals =
          new ToolApprovalRepository(
              new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("approvals.db")), clock);
      var permissions =
          new ToolPermissionGuard(
              new ToolPermissionPolicy(
                  new ToolPermissionProperties(
                      true, Set.of(ActionCapability.READ), Set.of(), Map.of())),
              new AgentEventFactory(clock),
              ignored -> {});
      var projects =
          new ProjectService(projectDir, new ProjectRegistry(root.resolve("projects.yaml")));
      try (var selected = projects.newClient().open()) {
        projects.selectSession("test-shell");
        var fixedPlans =
            new PlanShellExecution(
                administration,
                client,
                java.util.Optional.empty(),
                new SqliteDelegationLedger(db),
                new StorageObjectRegistry(root.resolve("data")),
                approvals,
                permissions,
                clock,
                new SubAgentProperties(),
                new dev.mikoto2000.rei.chatgpt.PlanProperties(
                    true, root.resolve("credentials"), Set.of("tester", "reviewer")),
                new VerifiedPlanRoutes(
                    List.of(
                        new VerifiedPlanRoutes.Route(
                            "default",
                            account.registration(),
                            account.billingScope(),
                            "fixture-plan",
                            "a".repeat(64)))),
                new dev.mikoto2000.rei.chatgpt.PlanExecutionProperties(
                    true, 4, 1, 1, null, null, null, true),
                new dev.mikoto2000.rei.chatgpt.PlanDelegationProperties(
                    true, Set.of("default"), Set.of("allowed")));
        var command = new SubAgentCommand();
        command.configureExecution(null, projects);
        command.configureDelegation(administration);
        command.configureFixedPlans(fixedPlans);
        var local = mock(dev.mikoto2000.rei.subagent.LocalAgentBackend.class);
        var properties = new SubAgentProperties();
        var team =
            new TeamAdministration(
                teams, configs, administration, local, properties, Duration.ofSeconds(5));
        when(local.prepareShellCancellation(any()))
            .thenReturn(
                new dev.mikoto2000.rei.subagent.SubAgentRunner.ShellCancellation(
                    () -> false,
                    ignored -> false,
                    action -> {
                      action.run();
                      return new reactor.core.Disposable() {
                        @Override
                        public void dispose() {}

                        @Override
                        public boolean isDisposed() {
                          return true;
                        }
                      };
                    },
                    () -> {}));
        team.configureFixedPlans(fixedPlans);
        var teamCommand = new TeamCommand();
        teamCommand.configure(team, command);
        var root = new RootCommand();
        var shell =
            new CommandLine(
                root,
                new CommandLine.IFactory() {
                  @Override
                  public <K> K create(Class<K> type) throws Exception {
                    return type.equals(TeamCommand.class)
                        ? type.cast(teamCommand)
                        : CommandLine.defaultFactory().create(type);
                  }
                });
        root.configureCommands(shell);
        var out = new StringWriter();
        var err = new StringWriter();
        command.setShellOutput(new PrintWriter(out, true));
        shell.setOut(new PrintWriter(out, true)).setErr(new PrintWriter(err, true));
        assertThat(configs.reload().valid())
            .withFailMessage(() -> String.valueOf(configs.reload().problem()))
            .isTrue();
        var loaded = configs.snapshot();
        var loadedAgent = loaded.agents().get("tests");
        var loadedProfile = loaded.profiles().get(loadedAgent.defaultProfile());
        assertThat(loadedProfile.fixedExternal()).isTrue();
        assertThat(administration.external("tests", null).profile().id()).isEqualTo("tests-local");
        var teamReload = team.reload();
        assertThat(teamReload.valid())
            .withFailMessage(() -> String.valueOf(teamReload.problem()))
            .isTrue();
        assertThat(shell.execute("team", "list")).isZero();
        var selectedOwner =
            dev.mikoto2000.rei.subagent.SubAgentRunner.shellDelegationOwner(
                "team-run", "test-shell", projectDir, projects.currentContext().id());
        var activation = fixedPlans.route(selectedOwner, "activate", "tests-local");
        var prepared =
            fixedPlans.prepare(
                selectedOwner,
                "tests",
                "Review the synthetic fixture",
                "tests-local",
                List.of("docs/a.md"),
                null);
        assertThat(prepared.approval()).isNotBlank();
        var approvalCommand = new ApprovalCommand(approvals, projects);
        var approvalOutput = new StringWriter();
        approvalCommand.setShellOutput(new PrintWriter(approvalOutput, true));
        assertThat(new CommandLine(approvalCommand).execute("approve", prepared.approval()))
            .withFailMessage(approvalOutput::toString)
            .isZero();
        var result =
            team.run(
                "fixture",
                "Review the synthetic fixture",
                selectedOwner,
                new java.util.concurrent.CompletableFuture<Boolean>(),
                ignored -> {});
        assertThat(result.code())
            .withFailMessage(() -> result.toString())
            .isEqualTo(dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.APPROVAL_REQUIRED);
        assertThat(result.members().getFirst().state()).isEqualTo("FAILED");
        assertThat(result.members().getLast().state()).isEqualTo("NOT_RUN");
        assertThat(wire).isEmpty();
        for (var member : result.members()) {
          if ("FAILED".equals(member.state()))
            assertThat(member.detail()).isEqualTo("APPROVAL_REQUIRED");
        }
      }
    } finally {
      server.stop(0);
    }
  }
}
