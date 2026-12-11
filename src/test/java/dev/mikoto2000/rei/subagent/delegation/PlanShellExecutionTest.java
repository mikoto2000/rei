package dev.mikoto2000.rei.subagent.delegation;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import dev.mikoto2000.rei.chatgpt.ManagedPlanClientFixture;
import dev.mikoto2000.rei.core.policy.*;
import dev.mikoto2000.rei.core.project.ProjectRegistry;
import dev.mikoto2000.rei.core.project.ProjectService;
import dev.mikoto2000.rei.delegationplan.*;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.storage.*;
import dev.mikoto2000.rei.subagent.SubAgentCommand;
import dev.mikoto2000.rei.subagent.SubAgentToolPolicy;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import picocli.CommandLine;
import tools.jackson.databind.json.JsonMapper;

@Tag("integration")
class PlanShellExecutionTest {
  @TempDir Path root;
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String YAML = """
      api-version: rei.delegation/v1
      roles: [{id: inspect, name: Inspect, system-prompt: Review sources}]
      profiles:
        - id: personal
          type: plan-http
          auth: {method: plan-registration, ref: default}
          billing-route: fixture-plan
          model: {mode: explicit, id: allowed}
      policies:
        - id: docs
          access: {data-mode: fixed-snapshot, paths: [docs/**]}
          approval: {external: per-run}
      agents: [{id: inspect, role: inspect, policy: docs, backend: {default: personal}}]
      """;

  @ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({"false,false","true,false","false,true","true,true"})
  void approvedShellPlanUsesClaimedTransportAndNeverReissues(boolean disconnect, boolean grouped) throws Exception {
    var wire = new CopyOnWriteArrayList<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/v1/models", exchange -> {
      byte[] bytes = "{\"models\":[{\"slug\":\"allowed\",\"display_name\":\"Allowed\",\"visibility\":\"list\"}]}"
          .getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, bytes.length);
      try (var stream = exchange.getResponseBody()) { stream.write(bytes); }
    });
    server.createContext("/v1/responses", exchange -> {
      try (exchange) {
        var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        wire.add(body);
        if (disconnect && (!grouped || wire.size() > 1)) return;
        var input = JSON.readTree(JSON.readTree(body).path("input").get(0).path("content").asString());
        var source = input.path("sources").get(0);
        var result = Map.of("conclusion","checked","subagent",Map.of("status","SUCCESS","summary","checked","result",Map.of(),"warnings",List.of()),
            "findings",List.of(),"proposals",List.of(),"unverified",List.of(),"scope",List.of(source.path("path").asString()),
            "references",List.of(Map.of("referenceId",source.path("referenceId").asString(),"path",source.path("path").asString(),
                "quote","original","sha256",source.path("sha256").asString())));
        byte[] bytes = ManagedPlanClientFixture.stream(grouped && !disconnect && wire.size()==1 ? "{}" : JSON.writeValueAsString(result)).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type","text/event-stream");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
      }
    });
    server.start();
    try (var gate = new StorageMigrationCoordinator(root.resolve("data"))) {
      gate.prepare();
      var db = new StorageDatabase(root.resolve("data"));
      var ledger = new SqliteDelegationLedger(db);
      var clock = Clock.systemUTC();
      var ownership = new SqlitePlanDispatchOwnership(db);
      var client = ManagedPlanClientFixture.loopback(root.resolve("credentials"), clock, ownership, server.getAddress().getPort());
      var account = client.delegationBinding("default");
      var configDir = Files.createDirectory(root.resolve("config"));
      Files.writeString(configDir.resolve("plan.yaml"), grouped ? YAML.replace("system-prompt: Review sources", "system-prompt: Review sources, limits: {max-repairs: 1}") : YAML);
      var policy = new SubAgentToolPolicy(Set.of());
      var config = new DelegationConfiguration(new DelegationConfigLoader(configDir, policy, ignored -> false));
      var backends = new BackendRegistry(List.of(new PlanHttpDelegationBackend()));
      var service = new DelegationService(backends,(p,m) -> {throw new AssertionError();},policy);
      var administration = new DelegationAdministration(config,service,backends,(c,m) -> {throw new AssertionError();},clock,client);
      var approvals = new ToolApprovalRepository(new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("approvals.db")),clock);
      var permissions = new ToolPermissionGuard(new ToolPermissionPolicy(new ToolPermissionProperties(true,Set.of(ActionCapability.READ),Set.of(),Map.of())),
          new AgentEventFactory(clock), event -> {});
      var project = Files.createDirectory(root.resolve("project"));
      Files.createDirectory(project.resolve("docs"));
      var source = Files.writeString(project.resolve("docs/a.md"), grouped ? "original" + "a ".repeat(17000) : "original");
      if (grouped) Files.writeString(project.resolve("docs/b.md"), "original" + "b ".repeat(17000));
      var projects = new ProjectService(project,new ProjectRegistry(root.resolve("projects.yaml")));
      try (var selected = projects.newClient().open()) {
        projects.selectSession("test-shell");
        var command = new SubAgentCommand();
        command.configureExecution(null,projects);
        command.configureDelegation(administration);
        command.configureAttempts(new PlanAttemptAdministration(ledger,clock));
        command.configureFixedPlans(new PlanShellExecution(administration,client,ledger,
            new StorageObjectRegistry(root.resolve("data")),approvals,permissions,clock,new dev.mikoto2000.rei.subagent.SubAgentProperties(),
            new dev.mikoto2000.rei.chatgpt.PlanProperties(true, root.resolve("credentials"),Set.of("inspect")),
            new VerifiedPlanRoutes(List.of(new VerifiedPlanRoutes.Route("default",account.registration(),
                account.billingScope(),"fixture-plan","a".repeat(64))))));
        var output = new StringWriter();
        var shell = new CommandLine(command).setOut(new PrintWriter(output,true));
        assertThat(shell.execute("config","reload")).isZero();
        assertThat(shell.execute("backend","models","--type","plan-http","--account","default","--refresh")).isZero();
        String[] plan = {"plan","inspect","--task","review","--source","docs/a.md","--format","json"};
        if (grouped) plan = new String[]{"plan","inspect","--task","review","--source","docs/a.md","--source","docs/b.md","--format","json"};
        assertThat(shell.execute(plan)).isEqualTo(4);
        assertThat(shell.execute("backend","route","activate","personal")).as(output.toString()).isZero();
        output.getBuffer().setLength(0);
        assertThat(shell.execute(plan)).as(output.toString()).isZero();
        var data = JSON.readTree(output.toString()).path("data");
        var id = data.path("plan").asString();
        String[] run = {"run","--plan",id,"--format","json"};
        assertThat(shell.execute(run)).isEqualTo(3);
        assertThat(wire).isEmpty();
        var approval = new ApprovalCommand(approvals,projects);
        approval.setShellOutput(new PrintWriter(new StringWriter()));
        assertThat(new CommandLine(approval).execute("approve",data.path("approval").asString())).isZero();
        Files.writeString(source,"replacement");
        assertThat(shell.execute(run)).as(output.toString()).isEqualTo(disconnect ? 6 : 0);
        int sent = grouped ? (disconnect ? 2 : 3) : 1;
        assertThat(wire).hasSize(sent).allSatisfy(body -> assertThat(body).contains("original").doesNotContain("replacement"));
        output.getBuffer().setLength(0);
        assertThat(shell.execute("attempt","reconcile",id,"--format","json")).isZero();
        var report = JSON.readTree(output.toString()).path("data");
        assertThat(report.path("state").asString()).isEqualTo(disconnect ? "UNKNOWN" : "COMPLETE");
        var op = report.path("operations").get(sent-1);
        if (disconnect) assertThat(op.path("observedTokens").isNull()).isTrue();
        else assertThat(op.path("observedTokens").asInt()).isEqualTo(34);
        assertThat(op.path("adopted").asBoolean()).isEqualTo(!disconnect);
        assertThat(shell.execute(run)).isEqualTo(6);
        assertThat(wire).hasSize(sent);
        var notices = new CopyOnWriteArrayList<String>();
        var storage = new StorageObjectRegistry(root.resolve("data"));
        var firstDelivery = new dev.mikoto2000.rei.event.PlanDelegationNotices(storage,event -> {
          notices.add(event.id());
          throw new IllegalStateException("simulated delivery interruption");
        },clock);
        org.assertj.core.api.Assertions.assertThatThrownBy(firstDelivery::deliver)
            .hasMessage("simulated delivery interruption");
        var recovered = new dev.mikoto2000.rei.event.PlanDelegationNotices(storage,event -> notices.add(event.id()),clock);
        recovered.deliver();
        recovered.deliver();
        assertThat(notices).hasSize(2);
        assertThat(notices.get(1)).isEqualTo(notices.get(0));
        if (!grouped && !disconnect) {
          var projectId=projects.currentContext().id();
          String standing=YAML.replace("external: per-run", "external: standing")
              .replace("agents: [{id: inspect", """
                    standing-grants:
                      - id: docs-review
                        scope:
                          subjects: [local-shell]
                          projects: [%s]
                          roles: [inspect]
                          agents: [inspect]
                          profiles: [personal]
                          auth-refs: [default]
                          model-modes: [explicit]
                          billing-routes: [fixture-plan]
                          purposes: [review]
                        paths: [docs/**]
                        operations: [dispatch, snapshot-send]
                        expires-at: "%s"
                        limits: {per-activation-attempts: 1, lifetime-attempts: 1}
                agents: [{id: inspect""".formatted(projectId,clock.instant().plusSeconds(600)));
          Files.writeString(configDir.resolve("plan.yaml"), standing);
          assertThat(shell.execute("config","reload")).as(output.toString()).isZero();
          assertThat(shell.execute(plan)).isEqualTo(3);
          output.getBuffer().setLength(0);
          assertThat(shell.execute("grant","apply","docs-review","--format","json")).as(output.toString()).isZero();
          String grantApproval=JSON.readTree(output.toString()).path("data").path("approval").asString();
          assertThat(new CommandLine(approval).execute("approve",grantApproval)).isZero();
          assertThat(shell.execute("grant","apply","docs-review")).isZero();
          Files.writeString(source,"original");
          output.getBuffer().setLength(0);
          assertThat(shell.execute(plan)).as(output.toString()).isZero();
          String grantedId=JSON.readTree(output.toString()).path("data").path("plan").asString();
          assertThat(shell.execute("run","--plan",grantedId)).as(output.toString()).isZero();
          assertThat(wire).hasSize(2);
          output.getBuffer().setLength(0);
          assertThat(shell.execute(plan)).isZero();
          String exhaustedId=JSON.readTree(output.toString()).path("data").path("plan").asString();
          assertThat(shell.execute("run","--plan",exhaustedId)).isNotZero();
          assertThat(wire).hasSize(2);
          assertThat(shell.execute("grant","revoke","docs-review")).isZero();
          assertThat(shell.execute(plan)).isEqualTo(3);
        }
        if (disconnect) {
          output.getBuffer().setLength(0);
          assertThat(shell.execute("attempt","run-again",id,"--format","json")).as(output.toString()).isZero();
          var retry = JSON.readTree(output.toString()).path("data");
          var newId = retry.path("plan").asString();
          assertThat(newId).isNotEqualTo(id);
          assertThat(shell.execute("run","--plan",newId)).isEqualTo(3);
          assertThat(wire).hasSize(sent);
          assertThat(new CommandLine(approval).execute("approve",retry.path("approval").asString())).isZero();
          assertThat(shell.execute("run","--plan",newId)).as(output.toString()).isEqualTo(6);
          assertThat(wire).hasSize(sent+1);
          assertThat(wire.get(sent)).isEqualTo(wire.get(sent-1));
          if (grouped) assertThat(wire.get(sent)).doesNotContain("docs/a.md");
          assertThat(shell.execute("run","--plan",id)).isEqualTo(6);
          assertThat(shell.execute("run","--plan",newId)).isEqualTo(6);
          assertThat(wire).hasSize(sent+1);
          assertThat(shell.execute("backend","route","rollback","personal")).isEqualTo(6);
          assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> ownership.requireLegacy(account.billingScope()))).isNotNull();
        } else if (grouped) {
          assertThat(shell.execute("backend","route","suspend","personal")).isZero();
          assertThat(shell.execute(plan)).isNotZero();
          assertThat(shell.execute("backend","route","rollback","personal")).isZero();
          ownership.requireLegacy(account.billingScope());
          assertThat(shell.execute("backend","route","activate","personal")).isNotZero();
        }
      }
    } finally { server.stop(0); }
  }
}
