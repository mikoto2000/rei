package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.chatgpt.*;
import dev.mikoto2000.rei.core.policy.*;
import dev.mikoto2000.rei.delegationplan.*;
import dev.mikoto2000.rei.event.AgentEventFactory;
import dev.mikoto2000.rei.storage.*;
import dev.mikoto2000.rei.subagent.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Dedicated synthetic owner. Only the initial fixture may use loopback. */
public final class ProposalPeer {
  public static void main(String[] args) throws Exception {
    var root = StoragePeer.installation(args[0]);
    var site = root.resolve("site");
    var source = new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("memory-consolidation.db"));
    var clock = Clock.systemUTC();
    if (args[1].equals("seed")) {
      var fixture = new PlanShellExecutionTest();
      fixture.root = root;
      fixture.fixedReview("proposal");
      new DurableSubAgentRepository(
          new DriverManagerDataSource("jdbc:sqlite:" + root.resolve("memory.db")), clock);
      dev.mikoto2000.rei.externalagent.LegacyProposal.make(root.resolve("project"), source);
    } else if (args[1].equals("limits")) {
      dev.mikoto2000.rei.core.ProposalLimits.exercise(root);
    } else {
      try (var gate = new StorageMigrationCoordinator(site)) {
        if (gate.prepare().schemaVersion() != 43) throw new IllegalStateException("version");
        var db = new StorageDatabase(site);
        var policy = new SubAgentToolPolicy(Set.of("readMultiFile"));
        var backends = new BackendRegistry(List.of(new PlanHttpDelegationBackend()));
        var admin = new DelegationAdministration(
            new DelegationConfiguration(new DelegationConfigLoader(root.resolve("config"), policy, name -> false)),
            new DelegationService(backends, (p,m) -> { throw new AssertionError(); }, policy),
            backends, (p,m) -> { throw new AssertionError(); }, clock);
        var guard = new ToolPermissionGuard(
            new ToolPermissionPolicy(new ToolPermissionProperties(true, Set.of(ActionCapability.READ), Set.of(), Map.of())),
            new AgentEventFactory(clock), e -> {});
        var plans = new PlanShellExecution(admin, null, Optional.empty(), new SqliteDelegationLedger(db),
            new StorageObjectRegistry(site), new ToolApprovalRepository(source, clock), guard, clock,
            new SubAgentProperties(), new PlanProperties(false, root.resolve("credentials"), Set.of()),
            new VerifiedPlanRoutes(List.of()), new PlanExecutionProperties(false,4,1,1,null,null,null,true),
            new PlanDelegationProperties(false, Set.of(), Set.of()));
        dev.mikoto2000.rei.fixedreview.ProposalHistory.check(root, source, db, plans, args[1]);
      }
    }
    System.out.println("PASS " + args[1]);
  }
}
