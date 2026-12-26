package dev.mikoto2000.rei.fixedreview;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.mikoto2000.rei.checkpoint.CheckpointProperties;
import dev.mikoto2000.rei.checkpoint.PersistentCheckpointRepository;
import dev.mikoto2000.rei.core.TextChangeSetRepository;
import dev.mikoto2000.rei.core.TextChangeSetService;
import dev.mikoto2000.rei.core.policy.ApprovalCommand;
import dev.mikoto2000.rei.delegationplan.PlanShellExecution;
import dev.mikoto2000.rei.perf709.Trace709;
import dev.mikoto2000.rei.storage.ParentBoot;
import dev.mikoto2000.rei.storage.StorageDatabase;
import dev.mikoto2000.rei.subagent.SubAgentRunner;
import dev.mikoto2000.rei.testsupport.AdjustableClock;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Synthetic Plan HTTP fixture. Every target job uses the selected review commands. */
public final class FixedReview709 extends ReviewFixture {
  public static final Set<String> CONTROLS = Set.of(
      "approval-withdrawn", "claim", "disconnect", "epoch", "expiry", "wrong-owner", "late-stop", "stop",
      "lost-proof", "missing-result", "restore-backup", "rewind-c", "rewind-s", "rewind-successor",
      "lifecycle", "multi-evidence", "race", "concurrent", "receipt", "audit-c", "audit-s",
      "audit-target", "proposal-audit", "audit-stop-child", "proposal-audit-stop", "bad-fix");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final String scenario;
  private final int revisions;
  private final int warmups;
  private final int samples;
  private final int operations;
  private final String scopeMode;
  private final boolean traced = Boolean.getBoolean("rei.perf709.trace");
  private final Map<String, Integer> issued = new LinkedHashMap<>();
  private volatile Reply reply = new Reply(1, 1, null, null, "REVIEW");
  private volatile int replyBytes;
  private volatile long fakeResponseNs;
  private ReadingRun owner;
  private StorageDatabase storage;
  private JdbcTemplate business;
  private ApprovalCommand approvals;
  private ReviewService service;
  private List<String> wire;
  private int approved;
  private final Map<View, JsonNode> stoppedViews = new LinkedHashMap<>();
  private View headView;

  private record Reply(int first, int size, String digest, String finding, String purpose) {}
  private record View(String id, int revision) {}

  private record Answer(int exit, JsonNode data, long elapsed, int bytes, List<Trace709.Event> spans) {}

  public FixedReview709(String scenario, int revisions, int warmups, int samples, int operations, String scopeMode) {
    super("perf709");
    this.scenario = scenario;
    this.revisions = revisions;
    this.warmups = warmups;
    this.samples = samples;
    this.operations = operations;
    this.scopeMode = scopeMode;
  }

  public static synchronized void emit(String type, Map<String, ?> data) {
    var row = new LinkedHashMap<String, Object>();
    row.put("type", type);
    row.putAll(data);
    System.out.println("PERF709 " + JSON.writeValueAsString(row));
  }

  @Override
  public Map<String, Object> response(JsonNode input, Map<String, Object> normal) {
    long start = System.nanoTime();
    var result = new HashMap<>(normal);
    var sources = input.path("sources");
    var refs = new ArrayList<Map<String, String>>();
    var paths = new ArrayList<String>();
    for (var file : sources) {
      var path = file.path("path").asString();
      paths.add(path);
      refs.add(Map.of("path", path, "referenceId", file.path("referenceId").asString(),
          "sha256", file.path("sha256").asString(), "quote", "original"));
    }
    result.put("references", refs);
    result.put("scope", paths);
    Reply answer = reply;
    switch (answer.purpose()) {
      case "EVALUATE" -> {
        var subagent = new HashMap<Object, Object>((Map<?, ?>) normal.get("subagent"));
        subagent.put("summary", "PASS " + answer.digest());
        result.put("subagent", subagent);
        result.put("conclusion", "PASS " + answer.digest());
      }
      case "PROPOSE" -> result.put("proposals", List.of(Map.of("path", paths.getFirst(),
          "finding", answer.finding(), "replacement", "updated synthetic material",
          "sha256", refs.getFirst().get("sha256"))));
      case "REVIEW" -> {
        var findings = new ArrayList<Map<String, String>>();
        for (int i = answer.first(); i < answer.first() + answer.size(); i++) {
          int file = (i - 1) % paths.size();
          int line = 2 + (i - 1) / paths.size();
          findings.add(Map.of("referenceId", refs.get(file).get("referenceId"),
              "location", paths.get(file) + ":" + line, "quote", quote(i),
              "criterion", "accuracy", "severity", "low", "message", "m"));
        }
        result.put("findings", findings);
      }
      default -> throw new AssertionError("Unknown fake reply");
    }
    replyBytes = JSON.writeValueAsString(result).getBytes(UTF_8).length;
    fakeResponseNs = System.nanoTime() - start;
    return result;
  }

  private static String quote(int index) {
    return "q" + index + "z";
  }

  private Answer invoke(ReadingRun selected, boolean measure, String... args) {
    var out = new StringWriter();
    var cli = new CommandLine(CommandLine.Model.CommandSpec.create().name("rei"));
    ReviewCommand.install(cli, service, () -> selected, null);
    cli.setOut(new PrintWriter(out, true));
    var invocation = new ArrayList<>(List.of("review"));
    invocation.addAll(List.of(args));
    String[] input = invocation.toArray(String[]::new);
    long start;
    long elapsed;
    int exit;
    List<Trace709.Event> events = List.of();
    if (traced && measure) {
      try (var recording = Trace709.record()) {
        start = System.nanoTime();
        exit = cli.execute(input);
        elapsed = System.nanoTime() - start;
        events = recording.events();
      }
    } else {
      start = System.nanoTime();
      exit = cli.execute(input);
      elapsed = System.nanoTime() - start;
    }
    String payload = out.toString();
    var envelope = JSON.readTree(payload);
    return new Answer(exit, envelope.path("data"), elapsed, payload.getBytes(UTF_8).length, events);
  }

  private static void require(boolean test, String problem) {
    if (!test) throw new AssertionError(problem);
  }

  private JsonNode command(int code, String... args) {
    return checked(invoke(owner, false, args), code, Arrays.toString(args));
  }

  private static JsonNode checked(Answer actual, int code, String description) {
    require(actual.exit() == code, description + " exit expected " + code + " got " + actual.exit()
        + " state " + actual.data().path("state").asString());
    return actual.data();
  }

  private static String field(JsonNode node, String key) {
    String value = node.path(key).asString();
    require(!value.isBlank(), "Missing " + key);
    return value;
  }

  private static List<String> declaration(int files, boolean audit) {
    return declaration(files, audit, "v1");
  }

  private static List<String> declaration(int files, boolean audit, String target) {
    var args = new ArrayList<>(List.of("--target", target, "--criterion", "accuracy"));
    for (int index = 0; index < files; index++) {
      args.add("--source");
      args.add(path(index));
    }
    if (audit) args.add("--evaluate");
    return args;
  }

  private static String path(int index) {
    return "docs/" + (char) ('a' + index) + ".md";
  }

  private static String[] args(List<String> declaration, String... prefix) {
    var combined = new ArrayList<>(List.of(prefix));
    combined.addAll(declaration);
    return combined.toArray(String[]::new);
  }

  private void material(int files, int lines) throws Exception {
    var manifest = new LinkedHashMap<String, String>();
    long bytes = 0;
    for (int file = 0; file < files; file++) {
      var text = new StringBuilder("original\n");
      for (int i = file + 1; i <= lines; i += files) text.append(quote(i)).append('\n');
      String content = text.toString();
      Files.writeString(owner.projectRoot().resolve(path(file)), content);
      manifest.put(path(file), Review.hash(content));
      bytes += content.getBytes(UTF_8).length;
    }
    emit("material", Map.of("bytes", bytes, "sha256", manifest));
  }

  private String plan(String id, int rev) {
    String revision = Integer.toString(rev);
    var ticket = command(0, "plan", id, "--rev", revision, "--profile", "personal").path("plan");
    String plan = field(ticket, "plan");
    int before = wire.size();
    command(3, "run", id, "--rev", revision, "--plan", plan);
    require(wire.size() == before, "Unapproved request reached fake");
    require(new CommandLine(approvals).execute("approve", field(ticket, "approval")) == 0,
        "Approval failed");
    approved++;
    return plan;
  }

  private Answer run(String id, int rev, String plan, Reply selected) {
    reply = selected;
    int before = wire.size();
    var result = invoke(owner, true, "run", id, "--rev", Integer.toString(rev), "--plan", plan);
    require(wire.size() == before + 1, "Expected one synthetic dispatch");
    issued.merge(selected.purpose(), 1, Integer::sum);
    emit("run", Map.of("revision", rev, "purpose", selected.purpose(), "findings", selected.size(),
        "fakeJsonBytes", replyBytes, "requestJsonBytes", wire.getLast().getBytes(UTF_8).length,
        "exit", result.exit(), "outputBytes", result.bytes(), "ns", result.elapsed(), "spans", result.spans(),
        "fakeResponseNs", fakeResponseNs));
    return result;
  }

  private void sample(String cell, String id, int revision, int head, String state, boolean active) {
    String[] call = {"status", id, "--rev", Integer.toString(revision)};
    for (int round = -warmups - 1; round < samples; round++) {
      boolean cold = round == -warmups - 1;
      var measured = invoke(owner, cold || round >= 0, call);
      var data = checked(measured, 0, cell);
      require(data.path("proof").asString().equals("MATCHED") && data.has("report")
          && state.equals(data.path("state").asString()) && data.path("active").asBoolean() == active,
          "Unexpected product status for " + cell + " at " + revision);
      if (cold || round >= 0)
        emit("sample", Map.of("cell", cell, "head", head, "revision", revision, "index", round,
            "phase", cold ? "first" : "warm", "exit", measured.exit(), "ns", measured.elapsed(),
            "outputBytes", measured.bytes(), "spans", measured.spans()));
    }
  }

  private JsonNode review(String id, int revision, int first, int findings, int expectedExit) {
    var answer = run(id, revision, plan(id, revision), new Reply(first, findings, null, null, "REVIEW"));
    return checked(answer, expectedExit, "Review " + revision + " with " + findings + " incoming findings");
  }

  private void rerun(String id, int revision, List<String> declaration) {
    var result = command(0, args(declaration, "rerun", id, "--rev", Integer.toString(revision),
        "--key", "revision-" + (revision + 1)));
    require(result.path("rev").asInt() == revision + 1, "Missing successor");
  }

  private String audit(String id, int rev, String digest) {
    String version = Integer.toString(rev);
    command(3, "accept", id, "--rev", version, "--digest", digest);
    String evaluation = field(command(0, "evaluate", id, "--rev", version, "--digest", digest), "id");
    var evaluated = checked(run(evaluation, 1, plan(evaluation, 1),
        new Reply(0, 0, digest, null, "EVALUATE")), 0, "Independent evaluation");
    require(field(evaluated, "state").equals("EVALUATED"), "Invalid evaluation state");
    return evaluation;
  }

  private String propose(String id, int rev, String digest, String finding) {
    String proposal = field(command(0, "propose-fix", id, "--rev", Integer.toString(rev),
        "--digest", digest, "--finding", finding), "id");
    var result = checked(run(proposal, 1, plan(proposal, 1),
        new Reply(0, 0, digest, finding, "PROPOSE")), 0, "Proposal");
    require(field(result, "state").equals("PROPOSED") && result.has("change"), "Missing Change Set");
    return proposal;
  }

  @Override
  public void exercise(Path root, StorageDatabase db, PlanShellExecution plans, AdjustableClock clock,
      ReadingRun selected, DriverManagerDataSource source, ApprovalCommand approval, List<String> requests,
      AtomicReference<Runnable> onReceipt, CommandLine shell) throws Exception {
    owner = selected;
    storage = db;
    wire = requests;
    business = new JdbcTemplate(source);
    approvals = approval;
    var origin = new PersistentCheckpointRepository(source, new CheckpointProperties()).parentOrigin();
    var independent = Files.createDirectory(root.resolve("independent"));
    var changes = new TextChangeSetService(new TextChangeSetRepository(source));
    var selection = (java.util.function.Function<ReadingRun, ReviewService.Selection>) run ->
        new ReviewService.Selection(run.projectId(), run.conversationId(), run.projectRoot().toString(),
            "local-shell", 1, Long.MAX_VALUE, "inspect", "personal", "audit");
    try (var boot = new ParentBoot(db, origin, independent)) {
      service = new ReviewService(source, boot, plans, clock, selection, changes::reviewProposal);
      emit("sqlite", Map.of("business", sqliteBusiness(), "storage", sqliteStorage()));
      if (scenario.startsWith("boundary-")) {
        boundary();
      } else if (scenario.equals("retention")) {
        retention(changes, source);
      } else {
        history(root, onReceipt);
      }
    }
    if (headView != null) {
      Recovery709.restore(root);
      try (var boot = new ParentBoot(db, origin, independent)) {
        service = new ReviewService(source, boot, plans, clock, selection, changes::reviewProposal);
        verifyRestored(root);
      }
    }
  }

  private void history(Path root, AtomicReference<Runnable> onReceipt) throws Exception {
    boolean audit = scenario.equals("audit") || scenario.equals("concurrency");
    material(1, 4);
    var spec = declaration(1, audit);
    String id = field(command(0, args(spec, "request", "synthetic-709")), "id");
    for (int rev = 1; rev <= revisions; rev++) {
      if (rev > 1) rerun(id, rev - 1, spec);
      var result = review(id, rev, 1, 1, 0);
      var finding = result.path("findings").get(0);
      require(finding != null, "Missing finding");
      if (rev > 1) require("CONTINUING".equals(field(finding, "state")), "Lost finding continuity");
      if (rev != revisions) continue;
      String digest = field(result, "digest");
      if (operations > 0) seedHistory(operations);
      sample("result", id, rev, rev, "REVIEWABLE", true);
      String evaluation = audit ? audit(id, rev, digest) : null;
      var accept = new String[] {"accept", id, "--rev", Integer.toString(rev), "--digest", digest};
      if (scenario.equals("concurrency")) concurrent(accept, id, spec, rev);
      String receipt = field(command(0, accept), "receipt");
      require(field(command(0, accept), "receipt").equals(receipt), "Receipt replay differs");
      require(cCount("review_events WHERE state='ACCEPTED'") == 1, "Duplicate acceptance");
      sample(audit ? "accepted-audit" : "accepted", id, rev, rev, "ACCEPTED", true);
      var historical = new java.util.LinkedHashSet<>(List.of(1, (rev + 1) / 2));
      for (int old : historical) if (old < rev) sample("old", id, old, rev, "REVIEWABLE", false);
      String proposal = null;
      if (evaluation != null) {
        sample("evaluation", evaluation, 1, rev, "EVALUATED", true);
        proposal = propose(id, rev, digest, field(finding, "id"));
        sample("proposal", proposal, 1, rev, "PROPOSED", true);
        if (scenario.equals("concurrency")) {
          String savedProposal = proposal;
          int current = rev;
          for (int width : List.of(2, 4, 8)) {
            var results = wave("status-dependent", width, index -> index % 2 == 0
                ? invoke(owner, true, "status", savedProposal, "--rev", "1")
                : invoke(owner, true, "status", id, "--rev", Integer.toString(current)));
            for (var answer : results) {
              var state = checked(answer, 0, "parallel dependent status");
              require("MATCHED".equals(field(state, "proof")), "Concurrent proof differs");
            }
          }
        }
        stop(proposal, 1);
        stop(evaluation, 1);
      }
      if (rev == 16) {
        command(2, args(spec, "rerun", id, "--rev", "16", "--key", "revision-17"));
        require(business.queryForObject("SELECT max(rev) FROM review_jobs", Integer.class) == 16,
            "Revision limit crossed");
      }
      var before = ledger("before-stop");
      stop(id, rev);
      var after = ledger("after-stop");
      for (String key : List.of("attempts", "operations", "unknown", "usage", "wire", "approvals", "grants"))
        require(before.get(key).equals(after.get(key)), "Stopping changed " + key);
      var stopped = command(0, "status", id, "--rev", Integer.toString(rev));
      require(field(stopped, "proof").equals("MATCHED") && !stopped.path("active").asBoolean(true)
          && receipt.equals(field(stopped, "receipt")), "Stopped receipt or evidence differs");
      command(6, "propose-fix", id, "--rev", Integer.toString(rev), "--digest", digest,
          "--finding", field(finding, "id"));
      require(before.get("wire").equals((long) wire.size()), "Stopped review issued again");
      headView = new View(id, rev);
      stoppedViews.put(headView, stopped);
      if (rev > 1) pin(new View(id, 1));
      if (evaluation != null) {
        pin(new View(evaluation, 1));
        pin(new View(proposal, 1));
      }
    }
    if (scenario.equals("stop-waiting")) stopWaiting(spec, onReceipt);
    Recovery709.inventoryAndBackup(root, business, storage);
  }

  private void boundary() throws Exception {
    String[] parts = scenario.split("-");
    int value = Integer.parseInt(parts[2]);
    int files = parts[1].equals("files") ? value : 1;
    int max = parts[1].equals("carry") ? value + 128 : 129;
    material(files, max);
    var spec = declaration(files, false);
    String id = field(command(0, args(spec, "request", "synthetic-709-boundary")), "id");
    if (parts[1].equals("new")) {
      var data = review(id, 1, 1, value, value <= 128 ? 0 : 5);
      if (value <= 128) verifyFindings(data, value, value);
    } else if (parts[1].equals("carry")) {
      int rev = 1;
      int initial = Math.min(value, 128);
      var previous = review(id, rev, 1, initial, 0);
      verifyFindings(previous, initial, initial);
      if (value > 128) {
        rerun(id, rev++, declaration(1, false, "v2"));
        var next = review(id, rev, 129, 1, 0);
        verifyFindings(next, value, 1);
        verifyCarriedEvidence(previous, next);
        previous = next;
      }
      // An actual target change places the old findings outside the new declared series.
      // The product still carries them while the Plan prompt only includes in-series findings.
      rerun(id, rev++, declaration(1, false, "v3"));
      var data = review(id, rev, value + 1, 128, value <= 128 ? 0 : 5);
      if (value <= 128) {
        verifyFindings(data, value + 128, 128);
        verifyCarriedEvidence(previous, data);
        emit("carry-verified", Map.of("revision", rev, "retained", value, "reported", value + 128));
      }
    } else if (parts[1].equals("sameScope")) {
      verifyFindings(review(id, 1, 1, value, 0), value, value);
      rerun(id, 1, spec);
      var before = ledger("before-same-series-plan");
      var attempt = invoke(owner, true, "plan", id, "--rev", "2", "--profile", "personal");
      checked(attempt, 6, "Same-series Plan disclosure limit");
      var after = ledger("after-same-series-plan");
      for (String key : List.of("attempts", "operations", "usage", "wire", "approvals", "grants"))
        require(before.get(key).equals(after.get(key)), "Refused Plan changed " + key);
      long taskBytes = attempt.spans().stream().filter(e -> e.phase().equals("plan.task"))
          .mapToLong(Trace709.Event::bytes).findFirst().orElse(0);
      require(!traced || taskBytes > 16_384, "Expected Plan task to exceed the disclosure limit");
      emit("boundary", Map.of("stage", "plan", "priorFindings", value,
          "targetChanged", false, "taskBytes", taskBytes, "exit", attempt.exit(), "spans", attempt.spans()));
    } else if (parts[1].equals("files")) {
      var result = review(id, 1, 1, Math.max(2, files), 0);
      require(result.path("manifest").size() == files, "Unexpected source count");
      verifyFindings(result, Math.max(2, files), Math.max(2, files));
    } else throw new IllegalArgumentException("Unknown boundary");
    ledger("boundary");
  }

  public static void identityControls() {
    var identity = new ReviewIdentityTest();
    identity.perFindingEvidenceAndPositionsRemainDistinct();
    identity.sameMessageIsNotProofAndSameLocationIsNotProof();
    identity.noCrossSeriesInheritance();
    identity.rejectsUnknownPriorAndMissingOrAmbiguousEvidence();
    identity.modelCannotConfirmResolutionOnBehalfOfTheOwner();
    identity.explicitRewordingAndSplitsAreCandidatesOnly();
    identity.omissionsAndScopeChangesDoNotEraseAConfirmedResolution();
    identity.unknownImpactBlocksConfirmationExceptForIndependentLiteralChecks();
    var report = new ReviewReportTest();
    report.missingEvidenceAndWrongLocationNeverBecomeFacts();
    report.omissionIsNotResolutionAndNumbersAreNotIdentity();
    report.aResolutionRequiresChangedEvidenceAndReappearanceKeepsTheId();
    report.refusesNonFixedRepositoryAndOversizedOrAmbiguousManifests();
    emit("control", Map.of("mode", "identity-and-report", "assertionGroups", 12, "outcome", "PASS"));
  }

  private void retention(TextChangeSetService changes, DriverManagerDataSource source) throws Exception {
    material(1, 4);
    var spec = declaration(1, false);
    var tx = new org.springframework.transaction.support.TransactionTemplate(
        new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
    String path = path(0);
    String text = Files.readString(owner.projectRoot().resolve(path));
    long start = System.nanoTime();
    tx.executeWithoutResult(ignored -> {
      for (int number = 1; number <= 127; number++) {
        try {
          changes.reviewProposal(source, owner.projectId(), owner.projectRoot().toString(), path, text,
              "synthetic retained change " + number);
        } catch (java.io.IOException error) {
          throw new java.io.UncheckedIOException(error);
        }
      }
    });
    require(cCount("text_change_sets") == 127, "Change Set prefill differs");
    emit("retention-prepare", Map.of("changeSets", 127, "ns", System.nanoTime() - start));
    String saved = null;
    for (int attempt = 1; attempt < 3; attempt++) {
      String id = field(command(0, args(spec, "request", "retention-" + attempt)), "id");
      var result = review(id, 1, 1, 1, 0);
      String digest = field(result, "digest");
      command(0, "accept", id, "--rev", "1", "--digest", digest);
      String finding = field(result.path("findings").get(0), "id");
      String proposal = field(command(0, "propose-fix", id, "--rev", "1", "--digest", digest,
          "--finding", finding), "id");
      var run = run(proposal, 1, plan(proposal, 1), new Reply(0, 0, digest, finding, "PROPOSE"));
      checked(run, attempt == 1 ? 0 : 6, "Change Set capacity");
      require(cCount("text_change_sets") == 128, "Change Set capacity or existing rows changed");
      if (attempt == 1) saved = proposal;
      else {
        int afterDispatch = wire.size();
        command(6, "reconcile", proposal, "--rev", "1");
        require(wire.size() == afterDispatch, "Retry dispatched another response");
        require(cCount("review_events WHERE state='PROPOSED'") == 1, "Duplicate Change Set projection");
        var intact = command(0, "status", saved);
        require(intact.has("change") && "MATCHED".equals(field(intact, "proof")), "Retained proposal changed");
      }
    }
    require(Files.readString(owner.projectRoot().resolve(path)).equals(text), "Proposal applied implicitly");
    ledger("retention");
  }

  private JsonNode view(View view) {
    return command(0, "status", view.id(), "--rev", Integer.toString(view.revision()));
  }

  private void pin(View key) {
    var data = view(key);
    require("MATCHED".equals(field(data, "proof")) && data.has("report"), "Before-restore proof unavailable");
    stoppedViews.put(key, data);
  }

  private void verifyRestored(Path root) throws Exception {
    long start = System.nanoTime();
    var before = ledger("before-restored-status");
    for (var item : stoppedViews.entrySet()) {
      require(item.getValue().equals(view(item.getKey())), "Restored product status differs");
    }
    require(before.equals(ledger("after-restored-status")), "Restored status modified the ledger");
    emit("restore-verify", Map.of("views", stoppedViews.size(), "outcome", "MATCHED", "ns", System.nanoTime() - start));
    String proof = "review-" + ReviewHistory.slotFor(headView.id(), headView.revision()) + ".1000000";
    var original = root.resolve("independent").resolve(proof);
    var quarantine = root.resolve("synthetic-witness-loss");
    Files.move(original, quarantine);
    try {
      var held = view(headView);
      require("HELD".equals(field(held, "state")) && "UNKNOWN".equals(field(held, "exposure"))
          && !held.has("report"), "Witness loss exposed result");
      require(!Files.exists(original) && before.equals(ledger("witness-missing")),
          "Witness loss recreated proof or modified the ledger");
    } finally {
      Files.move(quarantine, original);
    }
    require(stoppedViews.get(headView).equals(view(headView)), "Restored witness did not recover status");
    emit("restore-negative", Map.of("variant", "missing-independent-proof", "outcome", "HELD"));
  }

  private static void verifyFindings(JsonNode result, int expected, int incoming) {
    var findings = result.path("report").path("findings");
    require(findings.size() == expected, "Wrong finding total: " + findings.size());
    var ids = new java.util.HashSet<String>();
    int fresh = 0;
    for (var finding : findings) {
      require(ids.add(field(finding, "id")), "Duplicate finding ID");
      require(!field(finding.path("evidence"), "quote").isBlank(), "Missing individual evidence");
      if ("NEW".equals(field(finding, "state"))) fresh++;
    }
    require(fresh == incoming, "Wrong incoming count: " + fresh);
  }

  private static void verifyCarriedEvidence(JsonNode before, JsonNode after) {
    var original = new HashMap<String, JsonNode>();
    for (var finding : before.path("report").path("findings"))
      original.put(field(finding, "id"), finding.path("evidence"));
    for (var finding : after.path("report").path("findings")) {
      if (!"OUT_OF_SCOPE".equals(field(finding, "state"))) continue;
      require(finding.path("evidence").equals(original.remove(field(finding, "id"))),
          "Carried finding ID or individual evidence differs");
    }
    require(original.isEmpty(), "Some out-of-scope evidence was dropped");
  }

  private void concurrent(String[] accept, String id, List<String> spec, int rev) throws Exception {
    var peer = SubAgentRunner.shellDelegationOwner("review-command", "peer-session", owner.projectRoot(), owner.projectId());
    var request = args(spec, "request", "delivery-race");
    var same = wave("request-same", 2, index -> invoke(owner, true, request));
    require(same.stream().map(a -> field(checked(a, 0, "request race"), "id")).distinct().count() == 1,
        "Duplicated delivery");
    var separate = wave("request-distinct-session", 2, index -> invoke(index == 0 ? owner : peer, true, request));
    String other = field(checked(separate.get(1), 0, "peer delivery"), "id");
    require(!other.equals(field(checked(separate.getFirst(), 0, "owner delivery"), "id")),
        "Delivery crossed session");
    checked(invoke(peer, false, "status", id), 3, "peer cannot read owner review");
    var acceptances = wave("accept-same", 2, index -> invoke(owner, true, accept));
    require(acceptances.stream().map(a -> field(checked(a, 0, "accept race"), "receipt")).distinct().count() == 1,
        "Receipt diverged");
    for (int width : List.of(1, 2, 4, 8)) {
      var statuses = wave("status", width, index -> index % 2 == 0
          ? invoke(owner, true, "status", id, "--rev", Integer.toString(rev))
          : invoke(peer, true, "status", other, "--rev", "1"));
      statuses.forEach(a -> checked(a, 0, "parallel status"));
    }
    var draft = field(command(0, args(spec, "request", "rerun-race")), "id");
    var retry = args(spec, "rerun", draft, "--rev", "1", "--key", "same");
    var identical = wave("rerun-same", 2, index -> invoke(owner, true, retry));
    require(identical.stream().anyMatch(a -> a.exit() == 0)
        && identical.stream().allMatch(a -> a.exit() == 0 || a.exit() == 6), "Same-key rerun race outcome");
    require(command(0, retry).path("rev").asInt() == 2, "Same-key rerun did not replay the successor");
    var distinct = wave("rerun-distinct", 2, index -> invoke(owner, true,
        args(spec, "rerun", draft, "--rev", "2", "--key", "competing-" + index)));
    require(distinct.stream().map(Answer::exit).sorted().toList().equals(List.of(0, 6)), "Rerun race outcome");
  }

  private interface Work { Answer run(int index); }

  private List<Answer> wave(String name, int width, Work action) throws Exception {
    var barrier = new CyclicBarrier(width);
    var results = new ArrayList<Answer>();
    try (var pool = Executors.newFixedThreadPool(width)) {
      var tasks = new ArrayList<java.util.concurrent.Future<Answer>>();
      long start = System.nanoTime();
      for (int slot = 0; slot < width; slot++) {
        int index = slot;
        tasks.add(pool.submit(() -> {
          barrier.await(20, TimeUnit.SECONDS);
          return action.run(index);
        }));
      }
      for (var task : tasks) results.add(task.get(60, TimeUnit.SECONDS));
      emit("wave", Map.of("cell", name, "width", width, "ns", System.nanoTime() - start,
          "exit", results.stream().map(Answer::exit).toList()));
      for (int slot = 0; slot < width; slot++) {
        var result = results.get(slot);
        emit("worker", Map.of("cell", name, "width", width, "slot", slot, "exit", result.exit(),
            "ns", result.elapsed(), "spans", result.spans()));
      }
    }
    return results;
  }

  private void stop(String id, int revision) {
    var answer = invoke(owner, true, "stop", id, "--rev", Integer.toString(revision));
    checked(answer, 0, "Stop");
    emit("stop", Map.of("revision", revision, "ns", answer.elapsed(), "spans", answer.spans()));
  }

  private void stopWaiting(List<String> spec, AtomicReference<Runnable> onReceipt) throws Exception {
    String id = field(command(0, args(spec, "request", "stop-waiting")), "id");
    String plan = plan(id, 1);
    reply = new Reply(1, 1, null, null, "REVIEW");
    var received = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    onReceipt.set(() -> {
      received.countDown();
      try {
        require(release.await(30, TimeUnit.SECONDS), "Late Fake release timed out");
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(error);
      }
    });
    int before = wire.size();
    try (var pool = Executors.newSingleThreadExecutor()) {
      var request = pool.submit((Callable<Answer>) () -> invoke(owner, true, "run", id, "--rev", "1", "--plan", plan));
      try {
        require(received.await(20, TimeUnit.SECONDS), "Fake did not receive request");
        stop(id, 1);
      } finally {
        release.countDown();
        onReceipt.set(() -> {});
      }
      checked(request.get(30, TimeUnit.SECONDS), 6, "Stop denied result projection");
    }
    command(6, "run", id, "--rev", "1", "--plan", plan);
    require(wire.size() == before + 1, "Stop allowed a second dispatch");
    require(!command(0, "status", id).has("report"), "Late response became visible");
    require(sLong("SELECT count(*) FROM delegation_operations") == before + 1L,
        "Late operation absent from the ledger");
    emit("stop-control", Map.of("outcome", "PASS", "fakeResponseCompletion", "UNVERIFIED"));
    ledger("stop-waiting");
  }

  private long cCount(String query) {
    return business.queryForObject("SELECT count(*) FROM " + query, Long.class);
  }

  private long sLong(String query) {
    return storage.read(c -> {
      try (var sql = c.createStatement(); var rows = sql.executeQuery(query)) {
        if (!rows.next()) throw new IllegalStateException("No result");
        return rows.getLong(1);
      }
    });
  }

  private Map<String, Long> ledger(String phase) {
    var result = new LinkedHashMap<String, Long>();
    result.put("reviews", cCount("review_jobs"));
    result.put("events", cCount("review_events"));
    result.put("receipt", cCount("review_events WHERE state='ACCEPTED'"));
    result.put("changes", cCount("text_change_sets"));
    result.put("grants", sLong("SELECT count(*) FROM delegation_grants"));
    result.put("attempts", sLong("SELECT count(*) FROM delegation_attempts"));
    result.put("approvals", sLong("SELECT count(*) FROM delegation_attempts WHERE approval_consumed=1"));
    result.put("operations", sLong("SELECT count(*) FROM delegation_operations"));
    result.put("terminal", sLong("SELECT count(*) FROM delegation_operations WHERE state='TERMINAL'"));
    result.put("possible", sLong("SELECT count(*) FROM delegation_operations WHERE state='POSSIBLE'"));
    result.put("unknown", sLong("SELECT count(*) FROM delegation_attempts WHERE state='UNKNOWN'"));
    result.put("usage", sLong("SELECT coalesce(sum(observed_tokens),0) FROM delegation_operations"));
    result.put("closed", sLong("SELECT count(*) FROM delegation_parent_roots WHERE state='CLOSED'"));
    result.put("adopted", sLong("SELECT count(*) FROM delegation_parent_admissions WHERE adopted=1"));
    result.put("wire", (long) wire.size());
    emit("ledger", Map.of("phase", phase, "counts", result, "approvedByFixture", approved, "issued", issued));
    return result;
  }

  private void seedHistory(int n) {
    long start = System.nanoTime();
    emit("seed", Map.of("operations", n, "scopeMode", scopeMode,
        "counts", Load709.seed(storage, n, scopeMode), "ns", System.nanoTime() - start));
  }

  private Map<String, Object> sqliteBusiness() {
    return Map.of("version", business.queryForObject("SELECT sqlite_version()", String.class),
        "journalMode", business.queryForObject("PRAGMA journal_mode", String.class),
        "busyTimeoutMs", business.queryForObject("PRAGMA busy_timeout", Integer.class));
  }

  private Map<String, Object> sqliteStorage() {
    return storage.read(c -> {
      try (var sql = c.createStatement()) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("jdbc", c.getMetaData().getDriverVersion());
        try (var rows = sql.executeQuery("PRAGMA journal_mode")) {
          if (rows.next()) result.put("journalMode", rows.getString(1));
        }
        try (var rows = sql.executeQuery("PRAGMA busy_timeout")) {
          if (rows.next()) result.put("busyTimeoutMs", rows.getLong(1));
        }
        return result;
      }
    });
  }
}
