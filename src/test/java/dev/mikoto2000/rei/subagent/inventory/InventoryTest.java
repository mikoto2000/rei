package dev.mikoto2000.rei.subagent.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mikoto2000.rei.storage.StorageMigrationCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteConnection;

class InventoryTest {
  @TempDir Path temp;

  private Path storage(String... seed) throws Exception {
    Path source = temp.resolve("source");
    try (var coordinator = new StorageMigrationCoordinator(source)) {
      coordinator.prepare();
      if (seed.length > 0)
        new dev.mikoto2000.rei.storage.StorageDatabase(source)
            .transaction(db -> {
              try (var st = db.createStatement()) {
                for (String statement : seed) st.execute(statement);
              }
              return null;
            });
    }
    Path copy = Files.createDirectory(temp.resolve("offline"));
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + source.resolve("storage.db"));
        var export = db.prepareStatement("VACUUM INTO ?")) {
      export.setString(1, copy.resolve("storage.db").toString());
      export.execute();
    }
    return copy;
  }

  @Test
  void currentStorageImageExposesGenerationAndRolloutWithoutOpeningTheFileInSqlite()
      throws Exception {
    Path file = storage().resolve("storage.db");
    byte[] image = Files.readAllBytes(file);
    try (var db =
            DriverManager.getConnection("jdbc:sqlite::memory:").unwrap(SQLiteConnection.class);
        var sql = db.createStatement()) {
      sql.execute("ATTACH ':memory:' AS s");
      db.deserialize("s", image);
      sql.execute("PRAGMA query_only=ON");
      try (var row =
          sql.executeQuery(
              """
              SELECT pristine,version FROM s.delegation_rollout_origin,s.storage_migrations
              WHERE singleton=1 AND status='COMPLETE' ORDER BY version DESC LIMIT 1
              """)) {
        assertThat(row.next()).isTrue();
        assertThat(row.getInt(1)).isOne();
        assertThat(row.getInt(2)).isEqualTo(40);
      }
    }
    assertThat(Files.readAllBytes(file)).isEqualTo(image);
    assertThat(file.getParent()).isDirectoryContaining("glob:**storage.db");
  }

  private static void restrict(Path file) throws Exception {
    var acl = Files.getFileAttributeView(file, java.nio.file.attribute.AclFileAttributeView.class);
    if (acl == null) {
      Files.setPosixFilePermissions(
          file,
          java.nio.file.attribute.PosixFilePermissions.fromString(
              Files.isDirectory(file) ? "rwx------" : "rw-------"));
    } else {
      acl.setAcl(
          java.util.List.of(
              java.nio.file.attribute.AclEntry.newBuilder()
                  .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                  .setPrincipal(acl.getOwner())
                  .setPermissions(
                      java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class))
                  .build()));
    }
  }

  private static void sql(Path file, String... statements) throws Exception {
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + file);
        var query = db.createStatement()) {
      for (var command : statements) query.execute(command);
    }
  }

  private static void seal(Path copy, int version) throws Exception {
    Files.writeString(copy.resolve("inventory.scope"), "rei-offline-v1:S" + version + "\n");
    try (var walk = Files.walk(copy)) {
      for (var file : walk.sorted(java.util.Comparator.reverseOrder()).toList()) restrict(file);
    }
  }

  private static com.fasterxml.jackson.databind.JsonNode report(Path copy, int version) {
    var result =
        InventoryCommand.inspect(
            "--delegation-inventory", copy.toString(), String.valueOf(version), "--json");
    assertThat(result.exitCode()).isZero();
    return new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(result.envelope().data());
  }

  @Test
  void pre31IsRecognizedEvenWhenHistoryIsIncomplete() throws Exception {
    var copy = Files.createDirectory(temp.resolve("old"));
    sql(
        copy.resolve("storage.db"),
        "PRAGMA user_version=30",
        "CREATE TABLE storage_migrations(version INTEGER,status TEXT)",
        "INSERT INTO storage_migrations VALUES(30,'COMPLETE')");
    seal(copy, 30);
    var result = report(copy, 30);
    assertThat(result.at("/storageOrigin").asText()).isEqualTo("PRE_31");
    assertThat(result.at("/migration").asText()).isEqualTo("HOLD");
    assertThat(result.at("/metrics/operations").isMissingNode()).isTrue();
    assertThat(result.at("/missing").toString()).contains("C", "M", "operations");
    assertThat(report(copy, 30)).isEqualTo(result);
  }

  @Test
  void refusesImplicitTargetsAndDoesNotBootstrapMissingDatabases() throws Exception {
    assertThat(InventoryCommand.inspect("--delegation-inventory").exitCode()).isEqualTo(2);
    assertThat(InventoryCommand.inspect("--delegation-inventory", ".", "40").exitCode())
        .isEqualTo(2);
    assertThat(InventoryCommand.inspect("--delegation-inventory", temp.toString(), "40").exitCode())
        .isEqualTo(3);
    assertThat(temp).isEmptyDirectory();
    seal(temp, 40);
    assertThat(InventoryCommand.inspect("--delegation-inventory", temp.toString(), "40").exitCode())
        .isEqualTo(5);
    assertThat(temp.resolve("storage.db")).doesNotExist();
  }

  @Test
  void requiresMatchingSealedGenerationAndQuiescentImage() throws Exception {
    var copy = storage();
    seal(copy, 40);
    assertThat(InventoryCommand.inspect("--delegation-inventory", copy.toString(), "39").exitCode())
        .isEqualTo(3);
    seal(copy, 39);
    assertThat(InventoryCommand.inspect("--delegation-inventory", copy.toString(), "39").exitCode())
        .isEqualTo(5);
    seal(copy, 40);
    Files.createFile(copy.resolve("storage.db-wal"));
    assertThat(InventoryCommand.inspect("--delegation-inventory", copy.toString(), "40").exitCode())
        .isEqualTo(5);
  }

  private static final String PAYER = "plan-" + "a".repeat(64);
  private static final String CLAIM = "11111111-1111-1111-1111-111111111111";

  private Path unresolved() throws Exception {
    return storage(
        "UPDATE delegation_rollout_origin SET pristine=0",
        "INSERT INTO delegation_grant_authorities(lineage,purpose,scope,project,session,principal,state) VALUES('x','p','*','','','','LEGACY_UNRESOLVED'),('line','q','"
            + PAYER
            + "','secret-project','session','actor','LEGACY_UNRESOLVED')",
        "INSERT INTO delegation_grant_aliases VALUES('secret-project','session','actor','alias','line'),('secret-project','session','actor','another','line')",
        "INSERT INTO delegation_dispatch_routes VALUES('" + PAYER + "','LEGACY')",
        "INSERT INTO delegation_exposure VALUES('" + PAYER + "',1,0)",
        "INSERT INTO delegation_decisions VALUES('d','line','GRANT')",
        "INSERT INTO delegation_grants VALUES('line','bind','d',1,1,1000,1)",
        """
        INSERT INTO delegation_attempts(id,project,session,principal,admission,digest,plan_ref,snapshot_ref,snapshot_digest,
        profile_revision,registration,model,exposure_scope,deadline,payload_digests,binding_digest,grant_lineage,
        activation,approval_consumed,state,epoch)
        SELECT 'id','secret-project','session','actor','admission','digest','plan','missing','bad',
        'revision','token-secret','model',scope,100,'[]','bind','line','activation',1,'UNKNOWN',1
        FROM delegation_exposure
        """,
        "INSERT INTO delegation_grant_debits VALUES('id','line','activation')",
        "INSERT INTO delegation_operations VALUES('"
            + CLAIM
            + "','id',1,1,'x',1,'POSSIBLE',NULL,NULL,NULL),('two','id',2,1,'x',1,'TERMINAL','raw-secret',17,NULL)");
  }

  @Test
  void unresolvedLineagesKeepDebtAndExposureAcrossAliases() throws Exception {
    var copy = unresolved();
    seal(copy, 40);
    var result = report(copy, 40);
    assertThat(result.at("/storageOrigin").asText()).isEqualTo("PRE_EXISTING");
    var m = result.path("metrics");
    for (String key :
        java.util.List.of(
            "legacyScopes",
            "legacyAllPlan",
            "legacyAttributed",
            "grantOwnersMissing",
            "legacyDebits",
            "legacyUnknownAttempts",
            "legacyUnconfirmed",
            "unknownUsage",
            "unconfirmedExternal",
            "unvalidatedResults",
            "consumed",
            "missingSnapshots",
            "aliasesBeyondFirst")) {
      assertThat(m.path(key).asInt(-1)).as(key).isOne();
    }
    assertThat(m.path("observedSubtotal").asLong()).isEqualTo(17);
    assertThat(result.path("holds").toString())
        .contains("ALL_PLAN", "BILLING_SCOPE", "OWNER", "UNCONFIRMED", "SNAPSHOT");
    assertThat(result.toString())
        .doesNotContain("secret-project", "token-secret", "raw-secret", CLAIM, PAYER);
    assertThat(report(copy, 40)).isEqualTo(result);
  }

  @Test
  void correlatesDetachedWitnessesByScopeAndOperationNotCount() throws Exception {
    var copy = unresolved();
    var dir = Files.createDirectories(copy.resolve("delegation-witnesses").resolve(PAYER));
    Files.writeString(dir.resolve("legacy"), "legacy");
    var op = Files.writeString(dir.resolve("op-" + CLAIM), "issued");
    seal(copy, 40);
    var first = report(copy, 40);
    assertThat(first.at("/metrics/matchedIssues").asInt(-1)).isOne();
    assertThat(first.at("/metrics/missingIssues").asInt(-1)).isOne();
    Files.move(op, dir.resolve("op-22222222-2222-2222-2222-222222222222"));
    var second = report(copy, 40);
    assertThat(second.at("/metrics/orphanIssues").asInt(-1)).isOne();
    assertThat(second.at("/metrics/matchedIssues").asInt(-1)).isZero();
    assertThat(second.at("/media/W")).isNotEqualTo(first.at("/media/W"));
    assertThat(second.at("/media/S")).isEqualTo(first.at("/media/S"));
    assertThat(second.path("migration").asText()).isEqualTo("HOLD");
  }

  private Path history() throws Exception {
    var copy = storage();
    sql(
        copy.resolve("memory-consolidation.db"),
        "CREATE TABLE implementation_events(id,seq,rev,project,session,principal,state,slot,parent,authority,root,evidence,previous,created)",
        """
        INSERT INTO implementation_events(id,seq,rev,project,session,principal,state,evidence) VALUES
        ('same',1,1,'project','session','user','COMMIT_CLAIMED','worktree-secret'),
        ('same',2,1,'project','session','user','COMMITTED','oid-secret'),
        ('same',3,1,'project','session','user','MERGE_CLAIMED','ref-secret'),
        ('same',4,1,'project','session','user','MERGED','published-secret'),
        ('same',5,2,'project','session','user','COMMIT_CLAIMED','worktree-secret')
        """,
        "CREATE TABLE review_jobs(id,rev,owner,project,session,principal,slot,parent,authority,root,job)",
        "CREATE TABLE review_events(id,rev,seq,state,event)",
        "INSERT INTO review_jobs(id,rev,project,session,principal) VALUES('same',1,'other','other-session','someone')",
        "INSERT INTO review_events VALUES('same',1,1,'REVIEWABLE','secret-body')",
        "CREATE TABLE tool_approvals(id,project,session,run,tool,digest,preview,status,expires)",
        "INSERT INTO tool_approvals VALUES('approval','other','s','r','tool','d','Cookie-secret','APPROVED',1)",
        "CREATE TABLE checkpoint_parent_origins(root,project,session,principal,parent,authority)",
        "INSERT INTO checkpoint_parent_origins VALUES('orphan','other','s','p','pa','a')");
    sql(
        copy.resolve("memory.db"),
        "CREATE TABLE subagent_checkpoints(id,revision,snapshot)",
        "INSERT INTO subagent_checkpoints VALUES('same',4,'{\"graphId\":\"protected-graph\"}')");
    return copy;
  }

  @Test
  void retainsRevisionClaimsPendingReceiptsAndCrossStoreGaps() throws Exception {
    var copy = history();
    seal(copy, 40);
    var before = report(copy, 40);
    assertThat(before.toString())
        .doesNotContain("secret", "someone", "protected-graph", "other-session");
    for (String key :
        java.util.List.of(
            "unmergedRevisions",
            "openGitClaims",
            "published",
            "pendingReviews",
            "unusedApprovals",
            "checkpointRootGaps",
            "graphs")) {
      assertThat(before.path("metrics").path(key).asInt(-1)).as(key).isOne();
    }
    assertThat(before.at("/metrics/gitClaims").asInt(-1)).isEqualTo(3);
    assertThat(before.path("holds").toString()).contains("CROSS_STORE", "GIT");
    sql(
        copy.resolve("memory-consolidation.db"),
        "UPDATE review_events SET event='different-secret'");
    var after = report(copy, 40);
    assertThat(after.path("metrics")).isEqualTo(before.path("metrics"));
    assertThat(after.at("/media/C")).isNotEqualTo(before.at("/media/C"));
  }

  @Test
  void oldAndFixedProposalsShareOnlyTheStoredProposalContract() throws Exception {
    var copy = storage();
    var c = copy.resolve("memory-consolidation.db");
    var db = new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:sqlite:" + c);
    var service =
        new dev.mikoto2000.rei.core.TextChangeSetService(
            new dev.mikoto2000.rei.core.TextChangeSetRepository(db));
    var root = Files.createDirectory(temp.resolve("synthetic")).toRealPath();
    Files.writeString(root.resolve("sample.md"), "old-secret");
    var project = new dev.mikoto2000.rei.core.project.ProjectContext(CLAIM, "private", root);
    var legacy =
        service.propose(
            project,
            new dev.mikoto2000.rei.core.TextChangeSetService.Request(
                "sample.md", "old-secret", "new-secret"));
    var tx =
        new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(db));
    var fixed =
        tx.execute(status -> {
          try {
            return service.reviewProposal(
                db, project.id(), root.toString(), "sample.md", "old-secret", "new-secret");
          } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
          }
        });
    assertThat(fixed).isNotEqualTo(legacy.id());
    assertThat(service.inspect(project, fixed).proposalSha256()).isEqualTo(legacy.proposalSha256());
    seal(copy, 40);
    var result = report(copy, 40);
    assertThat(result.at("/metrics/migrations").asInt(-1)).isOne();
    assertThat(result.at("/metrics/verifiedChangeBindings").asInt(-1)).isEqualTo(2);
    assertThat(result.at("/comparison/changeBinding/equivalence").asText()).isEqualTo("EQUIVALENT");
    assertThat(result.at("/comparison/changeBinding/rehearsal").asText()).isEqualTo("CANDIDATE");
    assertThat(result.at("/comparison/directImplementation/rehearsal").asText())
        .isEqualTo("UNREPLACED");
    assertThat(result.at("/comparison/liveRuntime/rehearsal").asText()).isEqualTo("HOLD");
    assertThat(result.at("/migration").asText()).isEqualTo("HOLD");
    assertThat(result.toString())
        .doesNotContain("secret", "sample.md", legacy.proposalSha256(), fixed);
    sql(c, "UPDATE text_change_sets SET proposed='drift'");
    var changed = report(copy, 40);
    assertThat(changed.at("/comparison/changeBinding/rehearsal").asText()).isEqualTo("HOLD");
    assertThat(changed.path("holds").toString()).contains("CHANGE_BINDING");
    assertThat(Files.readString(root.resolve("sample.md"))).isEqualTo("old-secret");
  }

  @Test
  void missingRecordsCannotQualifyAnUnrelatedContract() throws Exception {
    var copy = storage();
    seal(copy, 40);
    var data = report(copy, 40);
    assertThat(data.path("comparison").toString()).doesNotContain("CANDIDATE");
    assertThat(data.at("/metrics/observedSubtotal").isMissingNode()).isTrue();
    assertThat(data.at("/metrics/unknownUsage").asInt(-1)).isZero();
    assertThat(data.at("/metrics/grantDebits").asInt(-1)).isZero();
    assertThat(data.at("/metrics/legacyAllPlan").asInt(-1)).isZero();
  }
}
