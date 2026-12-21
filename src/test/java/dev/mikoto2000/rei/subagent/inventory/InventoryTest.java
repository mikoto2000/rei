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
  private static final int CURRENT = StorageMigrationCoordinator.SCHEMA_VERSION;
  @TempDir Path temp;

  private Path storage(String... seed) throws Exception {
    return storage(temp, seed);
  }

  private static Path storage(Path temp, String... seed) throws Exception {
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
        assertThat(row.getInt(2)).isEqualTo(CURRENT);
      }
    }
    assertThat(Files.readAllBytes(file)).isEqualTo(image);
    assertThat(file.getParent()).isDirectoryContaining("glob:**storage.db");
  }

  static void restrict(Path file) throws Exception {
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

  static void seal(Path copy, int version) throws Exception {
    Files.writeString(copy.resolve("inventory.scope"), "rei-offline-v1:S" + version + "\n");
    try (var walk = Files.walk(copy)) {
      for (var file : walk.sorted(java.util.Comparator.reverseOrder()).toList()) restrict(file);
    }
  }

  static com.fasterxml.jackson.databind.JsonNode report(Path copy, int version) {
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
    assertThat(
            InventoryCommand.inspect("--delegation-inventory", ".", String.valueOf(CURRENT))
                .exitCode())
        .isEqualTo(2);
    assertThat(
            InventoryCommand.inspect(
                    "--delegation-inventory", temp.toString(), String.valueOf(CURRENT))
                .exitCode())
        .isEqualTo(3);
    assertThat(temp).isEmptyDirectory();
    seal(temp, CURRENT);
    assertThat(
            InventoryCommand.inspect(
                    "--delegation-inventory", temp.toString(), String.valueOf(CURRENT))
                .exitCode())
        .isEqualTo(5);
    assertThat(temp.resolve("storage.db")).doesNotExist();
  }

  @Test
  void requiresMatchingSealedGenerationAndQuiescentImage() throws Exception {
    var copy = storage();
    seal(copy, CURRENT);
    assertThat(InventoryCommand.inspect("--delegation-inventory", copy.toString(), "39").exitCode())
        .isEqualTo(3);
    seal(copy, 39);
    assertThat(InventoryCommand.inspect("--delegation-inventory", copy.toString(), "39").exitCode())
        .isEqualTo(5);
    seal(copy, CURRENT);
    Files.createFile(copy.resolve("storage.db-wal"));
    assertThat(
            InventoryCommand.inspect(
                    "--delegation-inventory", copy.toString(), String.valueOf(CURRENT))
                .exitCode())
        .isEqualTo(5);
  }

  static final String PAYER = "plan-" + "a".repeat(64);
  static final String CLAIM = "11111111-1111-1111-1111-111111111111";
  static final String SECOND_CLAIM = "33333333-3333-3333-3333-333333333333";

  private Path unresolved() throws Exception {
    return unresolved(temp);
  }

  static Path unresolved(Path temp) throws Exception {
    return storage(
        temp,
        "UPDATE delegation_rollout_origin SET pristine=0",
        "INSERT INTO"
            + " delegation_grant_authorities(lineage,purpose,scope,project,session,principal,state)"
            + " VALUES('x','p','*','','','','LEGACY_UNRESOLVED'),('line','q','"
            + PAYER
            + "','secret-project','session','actor','LEGACY_UNRESOLVED')",
        "INSERT INTO delegation_grant_aliases"
            + " VALUES('secret-project','session','actor','alias','line'),('secret-project','session','actor','another','line')",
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
            + "','id',1,1,'x',1,'POSSIBLE',NULL,NULL,NULL),('"
            + SECOND_CLAIM
            + "','id',2,1,'x',1,'TERMINAL','raw-secret',17,NULL)");
  }

  @Test
  void unresolvedLineagesKeepDebtAndExposureAcrossAliases() throws Exception {
    var copy = unresolved();
    seal(copy, CURRENT);
    var result = report(copy, CURRENT);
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
    assertThat(report(copy, CURRENT)).isEqualTo(result);
  }

  @Test
  void correlatesDetachedWitnessesByScopeAndOperationNotCount() throws Exception {
    var copy = unresolved();
    var dir = Files.createDirectories(copy.resolve("delegation-witnesses").resolve(PAYER));
    Files.writeString(dir.resolve("legacy"), "legacy");
    var op = Files.writeString(dir.resolve("op-" + CLAIM), "issued");
    seal(copy, CURRENT);
    var first = report(copy, CURRENT);
    assertThat(first.at("/metrics/matchedIssues").asInt(-1)).isOne();
    assertThat(first.at("/metrics/missingIssues").asInt(-1)).isOne();
    Files.move(op, dir.resolve("op-22222222-2222-2222-2222-222222222222"));
    var second = report(copy, CURRENT);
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
    seal(copy, CURRENT);
    var before = report(copy, CURRENT);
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
    var after = report(copy, CURRENT);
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
    seal(copy, CURRENT);
    var result = report(copy, CURRENT);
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
    assertThat(result.at("/comparison/changeBinding/migration").asText()).isEqualTo("HOLD");
    assertThat(result.path("missing").toString()).contains("M", "W");
    var s = copy.resolve("storage.db");
    // Synthetic fault injection only. The separate generation probe uses the actual S40 writer.
    sql(
        s,
        "ALTER TABLE storage_migrations RENAME TO current_history",
        "CREATE TABLE storage_migrations AS SELECT * FROM current_history WHERE version<=40",
        "PRAGMA user_version=40");
    seal(copy, 40);
    assertThat(report(copy, 40).at("/comparison/changeBinding/rehearsal").asText())
        .isEqualTo("CANDIDATE");
    sql(s, "UPDATE storage_migrations SET version=41 WHERE version=39");
    var mixed = report(copy, 40);
    assertThat(mixed.at("/comparison/changeBinding/rehearsal").asText()).isEqualTo("HOLD");
    assertThat(mixed.at("/metrics/migrationHistory").asInt(-1)).isEqualTo(39);
    assertThat(mixed.at("/metrics/migrationAnomalies").asInt(-1)).isOne();
    sql(
        s,
        "ALTER TABLE storage_migrations RENAME TO mixed_history",
        "ALTER TABLE current_history RENAME TO storage_migrations",
        "PRAGMA user_version=43");
    seal(copy, CURRENT);
    sql(s, "UPDATE storage_migrations SET version=44 WHERE version=43");
    var incomplete = report(copy, CURRENT);
    assertThat(incomplete.at("/comparison/changeBinding/equivalence").asText())
        .isEqualTo("EQUIVALENT");
    assertThat(incomplete.at("/comparison/changeBinding/rehearsal").asText()).isEqualTo("HOLD");
    sql(
        s,
        "UPDATE storage_migrations SET version=43 WHERE version=44",
        "ALTER TABLE delegation_cli_processes RENAME TO unavailable_cli");
    assertThat(report(copy, CURRENT).at("/comparison/changeBinding/rehearsal").asText())
        .isEqualTo("HOLD");
    sql(s, "ALTER TABLE unavailable_cli RENAME TO delegation_cli_processes");
    assertThat(report(copy, CURRENT).at("/comparison/changeBinding/rehearsal").asText())
        .isEqualTo("CANDIDATE");
    sql(
        s,
        "ALTER TABLE delegation_grant_aliases RENAME TO original_aliases",
        "CREATE TABLE delegation_grant_aliases AS SELECT * FROM original_aliases",
        "INSERT INTO delegation_grant_aliases VALUES('p','s','actor','alias','orphan')");
    assertThat(report(copy, CURRENT).at("/comparison/changeBinding/rehearsal").asText())
        .isEqualTo("HOLD");
    sql(copy.resolve("storage.db"), "PRAGMA user_version=36");
    seal(copy, 36);
    assertThat(report(copy, 36).at("/comparison/changeBinding/rehearsal").asText())
        .isEqualTo("HOLD");
    sql(copy.resolve("storage.db"), "PRAGMA user_version=43");
    seal(copy, CURRENT);
    sql(c, "UPDATE text_change_sets SET proposed='drift'");
    var changed = report(copy, CURRENT);
    assertThat(changed.at("/comparison/changeBinding/rehearsal").asText()).isEqualTo("HOLD");
    assertThat(changed.path("holds").toString()).contains("CHANGE_BINDING");
    assertThat(Files.readString(root.resolve("sample.md"))).isEqualTo("old-secret");
  }

  @Test
  void missingRecordsCannotQualifyAnUnrelatedContract() throws Exception {
    var copy = storage();
    seal(copy, CURRENT);
    var data = report(copy, CURRENT);
    assertThat(data.path("comparison").toString()).doesNotContain("CANDIDATE");
    assertThat(data.at("/metrics/observedSubtotal").isMissingNode()).isTrue();
    assertThat(data.at("/metrics/unknownUsage").asInt(-1)).isZero();
    assertThat(data.at("/metrics/grantDebits").asInt(-1)).isZero();
    assertThat(data.at("/metrics/legacyAllPlan").asInt(-1)).isZero();
  }

  static java.util.Map<String, String> fingerprint(Path root) throws Exception {
    var hashes = new java.util.TreeMap<String, String>();
    try (var walk = Files.walk(root)) {
      for (var path : walk.toList()) {
        var a = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class);
        hashes.put(
            root.relativize(path).toString(),
            a.lastModifiedTime()
                + "/"
                + a.fileKey()
                + "/"
                + (a.isDirectory() ? "dir" : OfflineCopy.hash(Files.readAllBytes(path))));
      }
    }
    return hashes;
  }

  private String launch(Path copy, int expected, String flag) throws Exception {
    String cp =
        System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    var paths =
        java.util.Arrays.stream(cp.split(java.io.File.pathSeparator))
            .map(p -> Path.of(p).toAbsolutePath().toString().replace('\\', '/'))
            .toList();
    Path file =
        Files.writeString(
            temp.resolve("java.args"),
            "-cp \"" + String.join(java.io.File.pathSeparator, paths) + "\"");
    Path output = temp.resolve("result");
    Path errors = temp.resolve("stderr");
    var pb =
        new ProcessBuilder(
                Path.of(
                        System.getProperty("java.home"),
                        "bin",
                        java.io.File.separatorChar == '\\' ? "java.exe" : "java")
                    .toString(),
                "--enable-native-access=ALL-UNNAMED",
                "-Xlog:jfr+startup=off",
                "-XX:StartFlightRecording:filename=inventory.jfr,dumponexit=true,jdk.ProcessStart#enabled=true,jdk.ProcessStart#stackTrace=true,jdk.SocketRead#enabled=true,jdk.SocketRead#threshold=0ms,jdk.SocketWrite#enabled=true,jdk.SocketWrite#threshold=0ms",
                "-Xlog:class+init=info:file=init.log",
                "@" + file,
                "-Duser.home=" + temp,
                "dev.mikoto2000.rei.ReiApplication",
                flag,
                copy.toString(),
                String.valueOf(CURRENT),
                "--json")
            .directory(temp.toFile())
            .redirectOutput(output.toFile())
            .redirectError(errors.toFile());
    pb.environment()
        .keySet()
        .removeIf(name ->
            !java.util.Set.of("SYSTEMROOT", "WINDIR", "TEMP", "TMP", "PATH", "LANG")
                .contains(name.toUpperCase(java.util.Locale.ROOT)));
    pb.environment().put("REI_DATA_DIR", temp.resolve("never-start").toString());
    var child = pb.start();
    child.getOutputStream().close();
    try {
      assertThat(child.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      assertThat(child.exitValue()).as(Files.readString(errors)).isEqualTo(expected);
    } finally {
      if (child.isAlive()) child.destroyForcibly();
    }
    assertThat(temp.resolve("never-start")).doesNotExist();
    assertThat(Files.readString(temp.resolve("init.log")))
        .contains("InventoryCommand")
        .doesNotContain(
            "org/springframework/boot/SpringApplication",
            "StorageMigrationCoordinator",
            "PlanShellExecution",
            "ExternalAgentDelegationService",
            "java/net/http/HttpClient",
            "java/net/Socket'");
    // sqlite-jdbc 3.54.1.0 probes the OS with uname. Observe actual process launches and I/O.
    var events = jdk.jfr.consumer.RecordingFile.readAllEvents(temp.resolve("inventory.jfr"));
    assertThat(events).isNotEmpty();
    for (var event : events) {
      String name = event.getEventType().getName();
      assertThat(name).isNotIn("jdk.SocketRead", "jdk.SocketWrite");
      if (name.equals("jdk.ProcessStart")) {
        assertThat(java.io.File.separatorChar).isEqualTo('/');
        assertThat(event.getString("command")).isIn("uname -o", "uname -m");
        assertThat(event.getStackTrace().getFrames())
            .anyMatch(frame ->
                frame.getMethod().getType().getName().equals("org.sqlite.util.ProcessRunner"));
      }
    }

    assertThat(Files.readString(errors)).doesNotContain("secret", copy.toString());
    return Files.readString(output);
  }

  @Test
  void applicationMainNeverBootstrapsAndAllMediaStayUnchanged() throws Exception {
    var copy = history();
    var work = Files.createDirectories(copy.resolve("work/.git/refs/heads"));
    Files.writeString(work.resolve("topic"), "a".repeat(40) + "\n");
    Files.writeString(copy.resolve("work/unmerged"), "private-patch");
    Files.writeString(copy.resolve("protected"), "unreceived-secret");
    Files.writeString(copy.resolve("owner"), "original-owner");
    var w = Files.createDirectories(copy.resolve("delegation-witnesses").resolve(PAYER));
    Files.writeString(w.resolve("legacy"), "legacy");
    seal(copy, CURRENT);
    var before = fingerprint(copy);
    String text = launch(copy, 0, "--delegation-inventory");
    assertThat(text)
        .doesNotContain("secret", "private-patch", "original-owner", copy.toString(), PAYER);
    var data = new com.fasterxml.jackson.databind.ObjectMapper().readTree(text).path("data");
    assertThat(data.at("/metrics/openGitClaims").asInt()).isOne();
    assertThat(data.at("/metrics/unusedApprovals").asInt()).isOne();
    assertThat(data.at("/media/W").asText()).hasSize(64);
    assertThat(data.at("/migration").asText()).isEqualTo("HOLD");
    assertThat(launch(copy, 2, "--delegation-inventory=bad")).contains("INVALID_INPUT");
    assertThat(fingerprint(copy)).isEqualTo(before);
  }

  @Test
  void wideReadPermissionsRefuseTheWholeInstallationEvenForOneFile() throws Exception {
    var copy = history();
    seal(copy, CURRENT);
    var file = copy.resolve("memory.db");
    var acl = Files.getFileAttributeView(file, java.nio.file.attribute.AclFileAttributeView.class);
    if (acl == null) {
      Files.setPosixFilePermissions(
          file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r-----"));
    } else {
      var entries = new java.util.ArrayList<>(acl.getAcl());
      var group =
          file.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("Everyone");
      entries.add(
          java.nio.file.attribute.AclEntry.newBuilder()
              .setType(java.nio.file.attribute.AclEntryType.ALLOW)
              .setPrincipal(group)
              .setPermissions(java.nio.file.attribute.AclEntryPermission.READ_DATA)
              .build());
      acl.setAcl(entries);
    }
    var result =
        InventoryCommand.inspect(
            "--delegation-inventory", copy.toString(), String.valueOf(CURRENT), "--json");
    assertThat(result.exitCode()).isEqualTo(3);
    assertThat(result.envelope().toString()).doesNotContain("secret", copy.toString(), "metrics");
  }

  @Test
  void refusesViewsInPlaceOfLedgersAndDoesNotAlterTheImage() throws Exception {
    Path copy = Files.createDirectory(temp.resolve("fake"));
    sql(
        copy.resolve("storage.db"),
        "PRAGMA user_version=37",
        "CREATE VIEW delegation_operations AS SELECT 1 AS id");
    seal(copy, 37);
    var before = fingerprint(copy);
    assertThat(InventoryCommand.inspect("--delegation-inventory", copy.toString(), "37").exitCode())
        .isEqualTo(5);
    assertThat(fingerprint(copy)).isEqualTo(before);
  }

  @Test
  void snapshotContentsMustMatchTheStoredDigest() throws Exception {
    var copy =
        storage(
            "INSERT INTO delegation_snapshots VALUES('id','p','s','owner','"
                + "0".repeat(64)
                + "',2,x'1234')");
    seal(copy, CURRENT);
    var result = report(copy, CURRENT);
    assertThat(result.at("/metrics/corruptSnapshots").asInt(-1)).isOne();
    assertThat(result.path("holds").toString()).contains("SNAPSHOT");
  }

  @Test
  void launchOptionIsNeverTakenFromChatOrAfterAnArgumentSeparator() {
    assertThat(InventoryCommand.requested(new String[] {"--", "--delegation-inventory"})).isFalse();
    assertThat(InventoryCommand.requested(new String[] {"--message", "--delegation-inventory"}))
        .isFalse();
    assertThat(InventoryCommand.requested(new String[] {"--delegation-inventory"})).isTrue();
    assertThat(
            InventoryCommand.inspect(
                    "--delegation-inventory", "/\\offline", String.valueOf(CURRENT))
                .exitCode())
        .isEqualTo(2);
  }

  @Test
  void schema36CannotResolveLegacyGrantsEvenWithNoVisibleAttempts() throws Exception {
    Path copy = Files.createDirectory(temp.resolve("older"));
    sql(
        copy.resolve("storage.db"),
        "PRAGMA user_version=36",
        "CREATE TABLE delegation_grants(lineage,revoked)",
        "INSERT INTO delegation_grants VALUES('secret-lineage',1)");
    seal(copy, 36);
    var before = fingerprint(copy);
    var result = report(copy, 36);
    assertThat(result.at("/metrics/revoked").asInt()).isOne();
    assertThat(result.path("holds").toString()).contains("ALL_PLAN");
    assertThat(result.path("missing").toString()).contains("legacyAllPlan");
    assertThat(fingerprint(copy)).isEqualTo(before);
  }

  @Test
  void eachCliJournalContributesOneSubtotalAndNoFinalBill() throws Exception {
    var copy =
        storage(
            "INSERT INTO delegation_exposure VALUES('scope',1,0)",
            """
            INSERT INTO delegation_attempts(id,project,session,principal,admission,digest,plan_ref,snapshot_ref,snapshot_digest,
            profile_revision,registration,model,exposure_scope,deadline,payload_digests,binding_digest,state,epoch)
            SELECT name,'project','session','actor',name,'digest',name||'-v1:abc','missing','bad',
            'revision',name||'-secret','model','scope',100,'[]','bind','UNKNOWN',1
            FROM (SELECT 'cli' AS name UNION ALL SELECT 'claude')
            """,
            "INSERT INTO delegation_operations VALUES('first','cli',1,1,'x',1,'POSSIBLE',NULL,NULL,NULL),('second','claude',1,1,'x',1,'TERMINAL','raw-secret',13,NULL)",
            "INSERT INTO delegation_cli_processes(operation,instance,subtotal) VALUES('first','one',11)",
            "INSERT INTO delegation_claude_processes(operation,instance,subtotal) VALUES('second','two',13)");
    seal(copy, CURRENT);
    var result = report(copy, CURRENT);
    assertThat(result.at("/metrics/multiRegistrationScopes").asInt(-1)).isOne();
    assertThat(result.path("holds").toString()).contains("REGISTRATION_REVIEW");
    assertThat(result.at("/metrics/observedSubtotal").asInt(-1)).isEqualTo(24);
    assertThat(result.at("/metrics/unknownUsage").asInt(-1)).isEqualTo(2);
    assertThat(result.at("/metrics/unconfirmedExternal").asInt(-1)).isOne();
  }

  @Test
  void generation37KeepsNamedAndGlobalHoldsWithoutModernJournals() throws Exception {
    var copy = Files.createDirectory(temp.resolve("grant"));
    sql(
        copy.resolve("storage.db"),
        "PRAGMA user_version=37",
        "CREATE TABLE delegation_grant_authorities(lineage,purpose,scope,project,session,principal,revision,state)",
        "INSERT INTO delegation_grant_authorities VALUES('old','one','*','','','',0,'LEGACY_UNRESOLVED'),('known','two','"
            + PAYER
            + "','p','s','actor',0,'LEGACY_UNRESOLVED')");
    seal(copy, 37);
    var before = fingerprint(copy);
    var data = report(copy, 37);
    assertThat(data.at("/metrics/legacyAttributed").asInt()).isOne();
    assertThat(data.at("/metrics/legacyAllPlan").asInt()).isOne();
    assertThat(data.path("holds").toString()).contains("ALL_PLAN", "BILLING_SCOPE", "OWNER");
    assertThat(data.path("comparison").toString()).doesNotContain("CANDIDATE");
    assertThat(fingerprint(copy)).isEqualTo(before);
  }

  @Test
  void changedPayerWitnessIsNotAnIdenticalRestorePoint() throws Exception {
    var copy = storage();
    Path marker =
        Files.createDirectory(copy.resolve("delegation-witnesses"))
            .resolve("verified-copilot-payer");
    Files.writeString(marker, "copilot-" + "a".repeat(64));
    seal(copy, CURRENT);
    var result = report(copy, CURRENT);
    Files.writeString(marker, "copilot-" + "b".repeat(64));
    var changed = report(copy, CURRENT);
    assertThat(result.at("/media/W").asText()).hasSize(64);
    assertThat(changed.at("/media/W")).isNotEqualTo(result.at("/media/W"));
    assertThat(changed.at("/migration").asText()).isEqualTo("HOLD");
  }

  @Test
  void unrecognizedImagesAndLiveWalHeadersStayUntouched() throws Exception {
    var copy = storage();
    var file = copy.resolve("storage.db");
    var image = Files.readAllBytes(file);
    image[18] = 2;
    Files.write(file, image);
    seal(copy, CURRENT);
    var before = fingerprint(copy);
    assertThat(
            InventoryCommand.inspect(
                    "--delegation-inventory", copy.toString(), String.valueOf(CURRENT))
                .exitCode())
        .isEqualTo(5);
    assertThat(fingerprint(copy)).isEqualTo(before);
    Files.writeString(file, "not-a-database");
    assertThat(
            InventoryCommand.inspect(
                    "--delegation-inventory", copy.toString(), String.valueOf(CURRENT))
                .exitCode())
        .isEqualTo(5);
    assertThat(Files.readString(file)).isEqualTo("not-a-database");
  }

  private Path usage() throws Exception {
    return storage(
        "INSERT INTO delegation_exposure VALUES('scope',1,0)",
        """
        INSERT INTO delegation_attempts(id,project,session,principal,admission,digest,plan_ref,snapshot_ref,snapshot_digest,
        profile_revision,registration,model,exposure_scope,deadline,payload_digests,binding_digest,state,epoch)
        SELECT name,'project','session','actor',name,'digest',name,'missing','bad',
        'revision','reg','model','scope',100,'[]','bind','UNKNOWN',1
        FROM (SELECT 'cli-v1:a' AS name UNION ALL SELECT 'app-v1:b' UNION ALL SELECT 'copilot-v1:c'
        UNION ALL SELECT 'app-v1:source:d' UNION ALL SELECT 'review-v1:e' UNION ALL SELECT 'claude-v1:f')
        """,
        """
        INSERT INTO delegation_operations VALUES
        ('a','cli-v1:a',1,1,'x',1,'POSSIBLE',NULL,NULL,NULL),
        ('b','app-v1:b',1,1,'x',1,'TERMINAL','raw',7,NULL),
        ('c','copilot-v1:c',1,1,'x',1,'TERMINAL','raw',9,NULL),
        ('d','app-v1:source:d',1,1,'x',1,'TERMINAL','raw',NULL,NULL),
        ('child','app-v1:source:d',2,1,'x',1,'TERMINAL','raw',5,NULL),
        ('e','review-v1:e',1,1,'x',1,'TERMINAL','raw',3,NULL),
        ('f','claude-v1:f',1,1,'x',1,'TERMINAL','raw',NULL,NULL)
        """,
        "INSERT INTO delegation_app_sessions(operation,instance,stage,observed_tokens) VALUES('d','one','LAUNCH',70)",
        "INSERT INTO delegation_copilot_sessions(operation,instance,session,client_turn,stage,observed_tokens,usage_samples) VALUES('c','two','s','t','LAUNCH',9,'{\"afterClose\":{}}')",
        "INSERT INTO delegation_claude_processes(operation,instance) VALUES('f','three')");
  }

  @Test
  void distinguishesAbsentJournalAbsentSampleAndUnconfirmedExposure() throws Exception {
    Path copy = usage();
    seal(copy, CURRENT);
    var before = fingerprint(copy);
    var data = report(copy, CURRENT);
    var m = data.path("metrics");
    assertThat(m.path("observedSubtotal").asLong(-1)).isEqualTo(89);
    assertThat(m.path("missingJournals").asLong(-1)).isEqualTo(2);
    assertThat(m.path("usageUnreported").asLong(-1)).isOne();
    assertThat(m.path("unconfirmedExternal").asLong(-1)).isEqualTo(4);
    assertThat(data.at("/accounting/HOST/unconfirmedExternal").asInt(-1)).isEqualTo(2);
    assertThat(m.path("unknownUsage").asLong(-1)).isEqualTo(5);
    assertThat(data.at("/accounting/APP/observedSubtotal").asLong(-1)).isEqualTo(7);
    assertThat(data.at("/accounting/HOST/observedSubtotal").asLong(-1)).isEqualTo(70);
    assertThat(data.at("/accounting/HOST/unknownUsage").asLong(-1)).isOne();
    assertThat(data.at("/accounting/HOST/exposure").asText()).isEqualTo("UNVERIFIED");
    assertThat(data.at("/accounting/CLAUDE/observedSubtotal").isNumber()).isFalse();
    assertThat(data.at("/accounting/COPILOT/unknownUsage").asLong(-1)).isOne();
    assertThat(data.at("/accounting/HTTP/observedSubtotal").asLong(-1)).isEqualTo(3);
    assertThat(data.path("holds").toString()).contains("JOURNAL", "HOST_INDEPENDENT_EVIDENCE");
    assertThat(fingerprint(copy)).isEqualTo(before);
  }

  @Test
  void absentTableDoesNotEraseOtherBackendsOrMeanZero() throws Exception {
    var copy = usage();
    sql(copy.resolve("storage.db"), "DROP TABLE delegation_claude_processes");
    seal(copy, CURRENT);
    var data = report(copy, CURRENT);
    assertThat(data.at("/metrics/observedSubtotal").asInt(-1)).isEqualTo(89);
    assertThat(data.path("missing").toString()).contains("CLAUDE");
    assertThat(data.at("/accounting/CLAUDE/missingJournals").isNumber()).isFalse();
    assertThat(data.at("/accounting/CLAUDE/usageUnreported").isNumber()).isFalse();
    assertThat(data.at("/metrics/usageUnreported").isMissingNode()).isTrue();
  }

  @Test
  void foreignAndOrphanJournalsCannotAuthenticateAnObservation() throws Exception {
    var copy = usage();
    sql(
        copy.resolve("storage.db"),
        "INSERT INTO delegation_cli_processes(operation,instance,subtotal) VALUES('e','bad',777),('lost','orphan',999)");
    seal(copy, CURRENT);
    var data = report(copy, CURRENT);
    assertThat(data.at("/metrics/unattributedJournals").asInt(-1)).isEqualTo(2);
    assertThat(data.at("/metrics/observedSubtotal").asInt(-1)).isEqualTo(86);
    assertThat(data.at("/metrics/operationSubtotal").asInt(-1)).isEqualTo(24);
    assertThat(data.path("holds").toString()).contains("JOURNAL");
  }

  @Test
  void oldReceiptsAndUncertainDocumentEditsRemainUnverified() throws Exception {
    var copy = storage();
    var file = copy.resolve("memory-consolidation.db");
    var source =
        new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:sqlite:" + file);
    new dev.mikoto2000.rei.externalagent.ExternalReviewRepository(
        source, java.time.Clock.systemUTC());
    new dev.mikoto2000.rei.externalagent.ImplementationRequestRepository(
        source, java.time.Clock.systemUTC());
    new dev.mikoto2000.rei.core.TextChangeSetRepository(source);
    sql(
        file,
        """
        INSERT INTO external_reviews(id,project,root,session,run,status,created,result)
        VALUES('a','p','root','s','a','STARTED',1,NULL),('b','p','root','s','b','SUCCESS',1,'protected'),
         ('c','p','root','','c','retired',1,NULL)
        """,
        """
        INSERT INTO implementation_requests(id,version,hash,project,root,session,origin_run,origin_message,
         source,provider,base,spec,envelope,policy,status,created,updated,receipt,claim_owner)
         SELECT s,1,s,'p','root','s',s,'m','src','p','base','spec','env','policy',s,1,2,s,'worker'
         FROM (SELECT 'RESULT_AVAILABLE' s UNION ALL SELECT 'EXECUTING' UNION ALL SELECT 'UNKNOWN' UNION ALL SELECT 'unmapped')
        """,
        """
        INSERT INTO text_document_change_sets(id,project,root,session,payload,sha,status)
         VALUES('a','p','root','s','protected','sha','PROPOSED'),('b','p','root','s','protected','sha','UNKNOWN')
        """);
    seal(copy, CURRENT);
    var before = fingerprint(copy);
    var result = report(copy, CURRENT);
    var m = result.path("metrics");
    for (String key :
        java.util.List.of(
            "legacyReviewsStarted",
            "legacyReviewResults",
            "legacyReviewAmbiguous",
            "legacyResultsAvailable",
            "legacyImplementationAmbiguous",
            "pendingDocuments",
            "uncertainDocuments")) assertThat(m.path(key).asLong(-1)).as(key).isOne();
    assertThat(m.path("legacyExecutionUncertain").asInt(-1)).isEqualTo(2);
    assertThat(result.path("legacyAcceptance").asText()).isEqualTo("UNVERIFIED");
    assertThat(result.path("holds").toString()).contains("LEGACY_RESULT", "RESULT");
    assertThat(result.toString()).doesNotContain("protected", "unmapped");
    assertThat(fingerprint(copy)).isEqualTo(before);
  }

  @Test
  void unfinishedStagesSurviveStopAndAreCountedPerRevision() throws Exception {
    Path copy = history();
    sql(
        copy.resolve("memory-consolidation.db"),
        """
        INSERT INTO implementation_events(id,seq,rev,project,session,principal,state)
        VALUES('x',1,1,'p','s','u','ALLOCATING'),('x',2,1,'p','s','u','STOPPED'),
         ('x',3,2,'p','s','u','ALLOCATING'),('x',4,2,'p','s','u','ALLOCATED'),
         ('x',5,2,'p','s','u','TESTED'),('x',6,2,'p','s','u','EVALUATING'),
         ('y',1,1,'p','s','u','TESTED'),('y',2,1,'p','s','u','EVALUATED'),
         ('z',1,1,'p','s','u','EVALUATED'),('z',2,1,'p','s','u','ACCEPTED'),
         ('z',3,1,'p','s','u','COMMITTED'),('z',4,1,'p','s','u','MERGE_CLAIMED'),
         ('w',1,1,'p','s','u','EVALUATED'),('w',2,1,'p','s','u','REJECTED')
        """);
    seal(copy, CURRENT);
    var before = fingerprint(copy);
    var m = report(copy, CURRENT).path("metrics");
    for (String key :
        java.util.List.of(
            "allocatingRevisions",
            "awaitingEvaluation",
            "awaitingAcceptance",
            "acceptedUnmerged",
            "openCommitClaims",
            "openMergeClaims",
            "pendingReviews")) assertThat(m.path(key).asLong(-1)).as(key).isOne();
    assertThat(m.path("unmergedRevisions").asInt()).isEqualTo(6);
    assertThat(fingerprint(copy)).isEqualTo(before);
  }

  @Test
  void currentRepositoriesAndReviewViewsCanBeInspectedTogether() throws Exception {
    Path copy = storage();
    prepareCompanions(temp, copy);
    seal(copy, CURRENT);
    var before = fingerprint(copy);
    var data = report(copy, CURRENT);
    assertThat(data.path("storageOrigin").asText()).isEqualTo("FRESH_AT_31");
    assertThat(data.at("/metrics/migrationHistory").asInt(-1)).isEqualTo(CURRENT);
    for (String key :
        java.util.List.of(
            "childCheckpoints",
            "reviewRevisions",
            "pendingReviews",
            "legacyReviews",
            "implementationRevisions",
            "legacyImplementations",
            "pendingDocuments",
            "unknownUsage",
            "hostCalls")) {
      assertThat(data.path("metrics").path(key).asInt(-1)).as(key).isZero();
    }
    assertThat(fingerprint(copy)).isEqualTo(before);
  }

  static void prepareCompanions(Path temp, Path copy) throws Exception {
    Path c = copy.resolve("memory-consolidation.db");
    var source =
        new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:sqlite:" + c);
    var clock = java.time.Clock.systemUTC();
    var history =
        new dev.mikoto2000.rei.externalagent.ImplementationRequestRepository(source, clock);
    new dev.mikoto2000.rei.externalagent.ExternalReviewRepository(source, clock);
    new dev.mikoto2000.rei.core.TextChangeSetRepository(source);
    new dev.mikoto2000.rei.episode.EpisodeRepository(source);
    new dev.mikoto2000.rei.subagent.DurableSubAgentRepository(
        new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:sqlite:" + copy.resolve("memory.db")),
        clock);
    var checkpoints =
        new dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository(
            source, new dev.mikoto2000.rei.checkpoint.CheckpointProperties());
    try (var gate = new StorageMigrationCoordinator(temp.resolve("source"))) {
      gate.prepare();
      try (var boot =
          new dev.mikoto2000.rei.storage.ParentBoot(
              new dev.mikoto2000.rei.storage.StorageDatabase(temp.resolve("source")),
              checkpoints.parentOrigin(),
              Files.createDirectory(temp.resolve("independent")))) {
        history.implementationEvents(boot::uses);
        dev.mikoto2000.rei.fixedreview.ReviewFixture.prepareReviewSchema(source, boot);
      }
    }
    try (var db = DriverManager.getConnection("jdbc:sqlite:" + c);
        var sql = db.createStatement();
        var rows =
            sql.executeQuery(
                "SELECT count(*) FROM sqlite_schema WHERE type='view' AND name like 'review_%'")) {
      assertThat(rows.next()).isTrue();
      assertThat(rows.getInt(1)).isEqualTo(3);
    }
  }

  @Test
  void hostBoundSurvivesMissingOperationsAndLostPlanPrefix() throws Exception {
    var copy =
        storage(
            "INSERT INTO delegation_exposure VALUES('scope',1,0)",
            "INSERT INTO delegation_host_limits VALUES('scope',1)",
            """
            INSERT INTO delegation_attempts(id,project,session,principal,admission,digest,plan_ref,snapshot_ref,snapshot_digest,
            profile_revision,registration,model,exposure_scope,deadline,payload_digests,binding_digest,state,epoch)
            VALUES ('id','project','session','actor','adm','digest','app-v1:x','missing','bad',
            'revision','reg','model','scope',100,'[]','bind','UNKNOWN',1)
            """);
    seal(copy, CURRENT);
    var data = report(copy, CURRENT);
    assertThat(data.at("/accounting/HOST/operations").asInt(-1)).isZero();
    assertThat(data.at("/metrics/unknownUsage").asInt(-1)).isOne();
    assertThat(data.at("/metrics/unconfirmedExternal").asInt(-1)).isEqualTo(2);
    assertThat(data.at("/metrics/observedSubtotal").isMissingNode()).isTrue();
  }

  @Test
  void oldLocalUsageIsUnverifiedAndNeverMixedIntoExternalTotals() throws Exception {
    var copy =
        storage(
            "INSERT INTO delegation_parent_roots(root,project,session,principal,parent,authority,owner,boot,state) VALUES('root','p','s','a','parent','x','u','b','OPEN')",
            """
            INSERT INTO delegation_parent_admissions(receipt,root,path,slot,input,agent,profile,plan,child,local_calls,local_tokens,local_unknown)
            VALUES ('a','root','goal','a','i','a','p','old','a',1,11,0),
              ('b','root','goal','b','i','a','p','usage-v2/b','b',1,7,0),
              ('c','root','goal','c','i','a','p','usage-v2/c','c',1,NULL,1)
            """);
    seal(copy, CURRENT);
    var data = report(copy, CURRENT);
    assertThat(data.at("/metrics/localUnknown").asInt(-1)).isEqualTo(2);
    assertThat(data.at("/accounting/LOCAL/observedSubtotal").asInt(-1)).isEqualTo(18);
    assertThat(data.at("/accounting/LOCAL/usageUnreported").asInt(-1)).isOne();
    assertThat(data.at("/metrics/observedSubtotal").isMissingNode()).isTrue();
  }

  @Test
  void contextSelectionHistoryIsNeverOpenedOrMigrated() throws Exception {
    assertThat(CURRENT).isEqualTo(43);
    Path copy =
        storage(
            "INSERT INTO context_selection_legacy VALUES('sensitive-location','secret-digest',5,NULL,'unresolved')",
            "INSERT INTO context_selections VALUES('scope',1,5,'secret-context')");
    seal(copy, CURRENT);
    var before = fingerprint(copy);
    var result = report(copy, CURRENT);
    assertThat(result.at("/metrics/contextSelections").asLong(-1)).isOne();
    assertThat(result.at("/metrics/legacySelections").asLong(-1)).isOne();
    assertThat(result.at("/metrics/selectionRebuilds").asLong(-1)).isZero();
    assertThat(result.toString())
        .doesNotContain("sensitive-location", "secret-digest", "secret-context");
    assertThat(InventoryCommand.inspect("--delegation-inventory", copy.toString(), "44").exitCode())
        .isEqualTo(2);
    assertThat(fingerprint(copy)).isEqualTo(before);
  }

  @Test
  void outOfRangeMarkerNeverCertifiesAnOtherwiseCompleteHistory() throws Exception {
    var copy = storage("INSERT INTO storage_migrations VALUES(44,'COMPLETE',NULL,'future')");
    seal(copy, CURRENT);
    var data = report(copy, CURRENT);
    assertThat(data.at("/metrics/migrationHistory").asInt(-1)).isEqualTo(CURRENT);
    assertThat(data.at("/metrics/migrationAnomalies").asInt(-1)).isOne();
    assertThat(data.path("holds").toString()).contains("ORIGIN");
  }
}
