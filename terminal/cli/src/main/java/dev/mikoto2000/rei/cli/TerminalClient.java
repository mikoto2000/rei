package dev.mikoto2000.rei.cli;

import com.fasterxml.jackson.databind.JsonNode;
import dev.mikoto2000.rei.core.completion.*;
import dev.mikoto2000.rei.runmanagement.RunCheckpointMenu;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.jline.keymap.KeyMap;
import org.jline.reader.*;
import org.jline.reader.impl.history.DefaultHistory;
import org.jline.terminal.*;

/**
 * 終端を外部の接続先へ依頼する窓口。
 *
 * <p>Client-local selection, JLine input and ordinary terminal output.
 */
public final class TerminalClient implements AutoCloseable {
  /** 再開確認済み。 */
  private final dev.mikoto2000.rei.checkpoint.ResumeOverview.DisplayHistory resumeSeen =
      new dev.mikoto2000.rei.checkpoint.ResumeOverview.DisplayHistory(true);

  /** 再開起動時読み取り／再開自動有効状態。 */
  private boolean resumeStartupRead, resumeAutoEnabled = true;

  /** 再開タイムゾーン。 */
  private java.time.ZoneId resumeZone = java.time.ZoneId.systemDefault();

  /** バックエンド。 */
  private final BackendClient backend;

  /** 終端。 */
  private final Terminal terminal;

  /** 読み取り元。 */
  private final LineReader reader;

  /** 履歴。 */
  private ClientHistory history;

  /** プロジェクト別の入力履歴の保存先。 */
  private final Path historyDirectory;

  /** 逐次データ一覧。 */
  private final ExecutorService streams = Executors.newVirtualThreadPerTaskExecutor();

  /** 通知の監視を担当する処理。 */
  private Future<?> watching;

  /** 接続済みかどうか。 */
  private volatile boolean attached;

  /** 購読生成。 */
  private final AtomicLong subscriptionGeneration = new AtomicLong();

  /** 動作モード。 */
  private String mode = "EXCLUSIVE";

  private boolean explicitRunMode;

  /** プロジェクト／会話。 */
  private volatile String project, session;

  /** プロジェクト名前／実行。 */
  private volatile String projectName = "none";

  private String run;

  /** Backend 全体の実行数。未取得・切断時は不明とする。 */
  private volatile String runningCount = "?";

  private volatile List<String> taskProgress = List.of();

  private final ScheduledExecutorService statusUpdates =
      Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());

  private volatile boolean normalPrompt;

  private static final String REFRESH_PROMPT = "rei-client-status";

  /** 現在モデル。 */
  private String currentModel = "unknown";

  /** プロジェクトディレクトリ。 */
  private Path projectDirectory;

  /** プロジェクト識別子一覧／会話識別子一覧。 */
  private volatile List<String> projectIds = List.of(), sessionIds = List.of();

  /** モデル識別子一覧。 */
  private volatile List<String> modelIds = List.of();

  private volatile List<String> endpointIds = List.of();

  /** プロジェクトパス一覧。 */
  private volatile List<String> projectPaths = List.of();

  /** 全対象会話識別子一覧。 */
  private volatile List<String> allSessionIds = List.of();

  /** 利用可能な項目。 */
  private volatile CachedCatalog catalog =
      new CachedCatalog(new dev.mikoto2000.rei.application.cli.CliCatalog(List.of()));

  /** 利用可能な項目読み込み済みの内容。 */
  private boolean catalogLoaded;

  /** 記録履歴。 */
  private boolean recordHistory;

  /** 承認別名一覧。 */
  private final ApprovalAliases approvalAliases = new ApprovalAliases();
  private InferenceInspection inferenceInspection;

  private record InferenceInspection(String project, String id, String fingerprint) {}

  /** 承認操作の選択肢。 */
  private final ApprovalActionMenu approvalMenu;

  /** コマンド一覧。 */
  private static final List<String> COMMANDS =
      java.util.stream.Stream.concat(
              java.util.stream.Stream.of(
                  "/help",
                  "/exit",
                  "/project",
                  "/session",
                  "/chat",
                  "/run-mode",
                  "/cancel",
                  "/runs",
                  "/watch",
                  "/receipt",
                  "/input-history",
                  "/paste",
                  "/sh"),
              RemoteCommands.NAMES.stream())
          .sorted()
          .toList();

  /** Backend の Shell 定義には含まれない、クライアント固有の操作名。 */
  private static final Map<String, List<String>> LOCAL_ACTIONS =
      Map.of(
          "/project", List.of("select", "register"),
          "/session", List.of("select"),
          "/runs", List.of("manage", "history"),
          "/history", List.of("off", "on"),
          "/input-history", List.of("off", "on"),
          "/run-mode", List.of("auto", "exclusive", "read-only", "conversation"));

  /** 軽量CLIでの対話を利用するため、指定を補って共通の初期化へ引き渡す。 */
  public TerminalClient(BackendClient backend, Path historyDirectory, boolean noHistory)
      throws IOException {
    this(backend, historyDirectory, noHistory, TerminalBuilder.builder().system(true).build());
  }

  /** 指定された値や利用先を使って、TerminalClientを初期化する。 */
  TerminalClient(BackendClient backend, Path historyDirectory, boolean noHistory, Terminal terminal)
      throws IOException {
    this.backend = backend;
    this.historyDirectory = historyDirectory;
    history = new ClientHistory(historyDirectory);
    recordHistory = !noHistory;
    history.enabled(recordHistory);
    this.terminal = terminal;
    var memory = inputHistory();
    var menuReader = new ApprovalMenuLineReader(terminal);
    menuReader.setParser(commandParser());
    menuReader.setHistory(memory);
    menuReader.setCompleter(this::complete);
    // 候補生成と同じ prefix で JLine も照合する。置換範囲は元の単語全体を維持する。
    menuReader.setCompletionMatcher(
        new org.jline.reader.impl.CompletionMatcherImpl() {
          @Override
          public void compile(
              Map<LineReader.Option, Boolean> options,
              boolean prefix,
              CompletingParsedLine line,
              boolean caseInsensitive,
              int errors,
              String originalGroupName) {
            super.compile(options, true, line, caseInsensitive, errors, originalGroupName);
          }
        });
    reader = menuReader;
    configureMultilineKeyBinding();
    reader
        .getWidgets()
        .put(
            REFRESH_PROMPT,
            () -> {
              if (normalPrompt && reader instanceof org.jline.reader.impl.LineReaderImpl impl) {
                impl.setPrompt(buildPrompt(java.time.LocalTime.now()));
                impl.redisplay();
              }
              return true;
            });
    var priorInit = reader.getWidgets().get(LineReader.CALLBACK_INIT);
    reader
        .getWidgets()
        .put(
            LineReader.CALLBACK_INIT,
            () -> {
              if (priorInit != null) priorInit.apply();
              if (normalPrompt && reader instanceof org.jline.reader.impl.LineReaderImpl impl)
                impl.setPrompt(buildPrompt(java.time.LocalTime.now()));
              return true;
            });
    reader.setVariable(LineReader.HISTORY_SIZE, 1000);
    reader.setVariable(LineReader.HISTORY_FILE_SIZE, 1000);
    reader.setOpt(LineReader.Option.BRACKETED_PASTE);
    approvalMenu =
        new ApprovalActionMenu(reader, () -> new ApprovalActionMenu.Owner(project, session));
    approvalMenu.follow(this::pendingApprovals);
    if (java.io.File.separatorChar == '\\') reader.setOpt(LineReader.Option.CASE_INSENSITIVE);
    if (recordHistory)
      for (String line : history.entries()) memory.add(java.time.Instant.now(), line);
    terminal.handle(
        Terminal.Signal.INT,
        signal -> {
          backend.detach();
          attached = false;
        });
  }

  /** 通常端末では Ctrl+J で改行し、パイプ入力では LF による行確定を維持する。 */
  private void configureMultilineKeyBinding() {
    if (Terminal.TYPE_DUMB.equals(terminal.getType())
        || Terminal.TYPE_DUMB_COLOR.equals(terminal.getType())) return;
    reader
        .getWidgets()
        .put(
            "insert-newline",
            () -> {
              reader.getBuffer().write('\n');
              return true;
            });
    var insertNewline = new Reference("insert-newline");
    for (String name : List.of(LineReader.MAIN, LineReader.EMACS, LineReader.VIINS)) {
      var keys = reader.getKeyMaps().get(name);
      if (keys != null) keys.bind(insertNewline, KeyMap.ctrl('J'));
    }
  }

  /** Shell と同じ JLine の履歴操作を使い、保存対象の制限も適用する。 */
  private DefaultHistory inputHistory() {
    return new DefaultHistory() {
      @Override
      public void add(java.time.Instant time, String line) {
        if (recordHistory && history.accepts(line)) super.add(time, line);
      }
    };
  }

  /** プロジェクトの切替時に、保存先と ↑/↓ で参照する履歴を一緒に切り替える。 */
  private void switchInputHistory(String id) throws IOException {
    if (id.equals(project)) return;
    // Backend の ID をファイルパスとして解釈しない。
    String key =
        java.util.HexFormat.of().formatHex(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    var next = new ClientHistory(historyDirectory.resolve("projects").resolve(key));
    next.enabled(recordHistory);
    try {
      history.close();
    } catch (IOException error) {
      next.close();
      throw error;
    }
    history = next;
    var memory = inputHistory();
    memory.attach(reader);
    if (recordHistory)
      for (String line : history.entries()) memory.add(java.time.Instant.now(), line);
    ((org.jline.reader.impl.LineReaderImpl) reader).setHistory(memory);
  }

  /** 軽量CLIでの対話で用いる待機中承認一覧を返す。 */
  List<String> pendingApprovals(ApprovalActionMenu.Owner owner)
      throws IOException, InterruptedException {
    if (owner.project() == null || owner.session() == null) return List.of();
    var rows =
        backend.get("/api/v1/projects/" + BackendClient.segment(owner.project()) + "/approvals");
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (!rows.isArray() || rows.size() > 256) throw new IOException("Invalid approval list");
    var ids = new ArrayList<String>();
    var activeRuns = new HashMap<String, Boolean>();
    for (var row : rows) {
      if (!owner.project().equals(row.path("projectId").asText()))
        throw new IOException("Invalid approval ownership");
      if (owner.session().equals(row.path("sessionId").asText())
          && ApprovalDisplayState.pending(
              row.path("status").asText(),
              java.time.Instant.parse(row.path("expiresAt").asText()),
              row.path("continuationState").asText("UNAVAILABLE"),
              java.time.Instant.now())) {
        // Legacy requests can have no continuation record; still remove terminal/cancelled Runs.
        if (row.path("continuationState").asText("UNAVAILABLE").equals("UNAVAILABLE")) {
          String runId = row.path("runId").asText();
          if (runId.isBlank()) throw new IOException("Invalid approval Run");
          if (!activeRuns.containsKey(runId)) {
            var status =
                backend.get("/api/v1/runs/" + BackendClient.segment(runId)).path("status").asText();
            activeRuns.put(
                runId, Set.of("QUEUED", "RUNNING", "WAITING", "WAITING_APPROVAL").contains(status));
          }
          if (!activeRuns.get(runId)) continue;
        }
        ids.add(row.path("id").asText());
      }
    }
    return ids;
  }

  /** 条件に合う対象を利用するため、初期プロジェクトを選択する。 */
  public void selectInitialProject(Path path) throws IOException, InterruptedException {
    Path selected = (path == null ? Path.of("") : path).toAbsolutePath().normalize();
    var value = backend.post("/api/v1/projects/register", Map.of("path", selected.toString()));
    selectProject(value.path("id").asText());
  }

  /** パス一覧。 */
  private final CompletionEngine paths =
      new CompletionEngine().register(new FilePathCompletionProvider());

  /** 処理の完了を記録し、後続の処理へ結果を引き渡す。 */
  private void complete(LineReader input, ParsedLine line, List<Candidate> candidates) {
    String prefix = line.word().substring(0, Math.min(line.wordCursor(), line.word().length()));
    List<String> values = completionValues(line.words(), line.wordIndex(), prefix);
    for (String value : values)
      if (value.startsWith(prefix)) {
        var candidate = catalog.presentation(line.words(), line.wordIndex(), value);
        candidates.add(
            new Candidate(
                candidate.value(),
                candidate.display(),
                candidate.kind(),
                candidate.description(),
                null,
                null,
                candidate.appendSpace()));
      }
    Set<String> types = catalog.pathTypes(line.words(), line.wordIndex(), prefix);
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (line.wordIndex() == 2
        && line.words().size() > 1
        && line.words().getFirst().equals("/project")
        && Set.of("register", "add", "cd").contains(line.words().get(1)))
      types = Set.of("directory");
    if (!types.isEmpty()) {
      var context =
          new CompletionContext(
              line.line(),
              line.cursor(),
              line.words(),
              line.wordIndex(),
              line.wordIndex() - 1,
              prefix,
              List.of(),
              types,
              List.of(),
              projectDirectory == null ? Path.of("").toAbsolutePath() : projectDirectory);
      for (var value : paths.complete(context))
        candidates.add(
            new Candidate(
                value.value(),
                value.display(),
                value.kind(),
                value.description(),
                null,
                null,
                value.appendSpace()));
    }
  }

  /** 軽量CLIでの対話で用いる入力補完値一覧を返す。 */
  List<String> completionValues(List<String> words, int wordIndex, String prefix) {
    var values = new LinkedHashSet<>(catalog.complete(words, wordIndex, prefix));
    if (wordIndex == 0) values.addAll(COMMANDS);
    if (wordIndex == 1 && !words.isEmpty())
      values.addAll(LOCAL_ACTIONS.getOrDefault(words.getFirst(), List.of()));
    if (wordIndex == 1 && !words.isEmpty() && words.getFirst().equals("/model"))
      values.addAll(modelIds);
    if (!words.isEmpty() && words.getFirst().equals("/llm")) {
      if (wordIndex == 1) values.addAll(List.of("capture", "chat"));
      if (words.size() > 1 && words.get(1).equals("chat")) {
        if (wordIndex == 2) values.addAll(List.of("list", "show", "use"));
        if (wordIndex == 3 && words.size() > 2 && words.get(2).equals("use"))
          values.addAll(endpointIds);
      }
    }
    String type = catalog.candidateType(words, wordIndex);
    if (type.endsWith("$RegisteredProjectCandidates")
        || type.endsWith("$ProjectDirectoryCandidates")) values.addAll(projectPaths);
    if (type.endsWith("SessionCompletionCandidates$CurrentProject")) values.addAll(sessionIds);
    else if (type.endsWith("SessionCompletionCandidates")) values.addAll(allSessionIds);
    if (wordIndex == 2 && words.size() > 1) {
      if (words.getFirst().equals("/project") && words.get(1).equals("select"))
        values.addAll(projectIds);
      if (words.getFirst().equals("/session")
          && Set.of("select", "switch", "resume").contains(words.get(1))) values.addAll(sessionIds);
    }
    return values.stream().filter(value -> value.startsWith(prefix)).toList();
  }

  /** 軽量CLIでの対話に関する再確認利用可能な項目を処理する。 */
  void refreshCatalog() throws IOException, InterruptedException {
    if (catalogLoaded) return;
    try {
      catalog =
          new CachedCatalog(
              BackendClient.JSON.treeToValue(
                  backend.get("/api/v1/cli/catalog"),
                  dev.mikoto2000.rei.application.cli.CliCatalog.class));
    } catch (BackendClient.ApiException missing) {
      if (missing.status() != 404) throw missing;
    }
    catalogLoaded = true;
  }

  /** 軽量CLIでの対話の操作を実行する。 */
  public void run() throws IOException {
    try {
      refresh();
    } catch (Exception error) {
      out("Completion metadata unavailable; /project list can retry.");
    }
    out("Connected. /help lists commands. Ctrl+C detaches output; /cancel RUN_ID cancels a Run.");
    statusUpdates.scheduleWithFixedDelay(this::refreshRunStatus, 0, 1, TimeUnit.SECONDS);
    while (true) {
      String line;
      try {
        approvalMenu.enabled(true);
        normalPrompt = true;
        try {
          line = reader.readLine(buildPrompt(java.time.LocalTime.now()));
        } finally {
          normalPrompt = false;
          approvalMenu.enabled(false);
        }
      } catch (UserInterruptException interrupt) {
        backend.detach();
        attached = false;
        out("入力または表示を Ctrl-C で中断しました。Backend の実行は継続します。");
        continue;
      } catch (EndOfFileException eof) {
        return;
      }
      if (line.isBlank()) continue;
      if (line.equals("/exit") || line.equals("/quit")) return;
      try {
        if (line.equals("/paste")) {
          var paste = new StringBuilder();
          for (; ; ) {
            String part = reader.readLine("paste> ");
            if (part.equals(".")) break;
            // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
            if (paste.length() + part.length() > 16384)
              throw new IllegalArgumentException("Input capacity exceeded");
            paste.append(part).append('\n');
          }
          printUserInput(paste.toString(), false);
          send(paste.toString());
          continue;
        }
        var message = new StringBuilder(line);
        while (!line.stripLeading().startsWith("/") && message.toString().endsWith("\\")) {
          message.setLength(message.length() - 1);
          message.append('\n').append(reader.readLine("...> "));
          if (message.length() > 16384)
            throw new IllegalArgumentException("Input capacity exceeded");
        }
        history.record(message.toString());
        printUserInput(message.toString());
        if (message.toString().stripLeading().startsWith("/")) command(message.toString().strip());
        else send(message.toString());
      } catch (BackendClient.UncertainAcceptanceException uncertain) {
        out(uncertain.getMessage());
      } catch (BackendClient.ApiException rejected) {
        out(rejected.getMessage());
      } catch (InterruptedException interrupted) {
        out(
            "コマンドが割り込みにより中断されました。 原因: "
                + dev.mikoto2000.rei.event.FailureMessages.describe(interrupted));
        // 中断の事実を呼び出し元にも伝え、終了やキャンセルの判断を引き継ぐ。
        Thread.currentThread().interrupt();
        return;
      } catch (UserInterruptException interrupted) {
        out("Ctrl-C により入力を中止しました。依頼は送信していません。");
      } catch (EndOfFileException eof) {
        return;
      } catch (IllegalArgumentException invalid) {
        out(invalid.getMessage());
      } catch (IOException failure) {
        out(
            "Command I/O failed. Inspect the Run or receipt before submitting again. 原因: "
                + dev.mikoto2000.rei.event.FailureMessages.describe(failure));
      }
    }
  }

  /** 軽量CLIでの対話に関する再確認を処理する。 */
  private void refresh() throws IOException, InterruptedException {
    refreshCatalog();
    try {
      currentModel = backend.get("/api/v1/models/current").path("model").asText("unknown");
    } catch (BackendClient.ApiException unavailable) {
      if (unavailable.status() != 404) throw unavailable;
    }
    var projects = backend.get("/api/v1/projects");
    var ids = new ArrayList<String>();
    var registeredPaths = new ArrayList<String>();
    for (var value : projects) {
      ids.add(value.path("id").asText());
      if (value.hasNonNull("path")) registeredPaths.add(value.path("path").asText());
    }
    projectIds = List.copyOf(ids);
    projectPaths = List.copyOf(registeredPaths);
    try {
      allSessionIds = sessionCompletion(null);
    } catch (BackendClient.ApiException unavailable) {
      if (unavailable.status() != 400 && unavailable.status() != 404) throw unavailable;
    }
    if (project != null) sessionIds = sessionCompletion(project);
  }

  /** 軽量CLIでの対話で用いる会話入力補完を返す。 */
  private List<String> sessionCompletion(String project) throws IOException, InterruptedException {
    var ids = new ArrayList<String>();
    var cursors = new HashSet<String>();
    String cursor = null;
    do {
      String path =
          "/api/v1/sessions?limit=100"
              + (project == null ? "" : "&projectId=" + BackendClient.segment(project))
              + (cursor == null ? "" : "&cursor=" + BackendClient.segment(cursor));
      var page = backend.get(path);
      for (var value : page.path("items")) ids.add(value.path("sessionId").asText());
      cursor = page.path("nextCursor").isTextual() ? page.path("nextCursor").asText() : null;
      // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
      if (cursor != null && (!cursors.add(cursor) || cursors.size() > 128))
        throw new IOException("Session completion pagination capacity exceeded");
    } while (cursor != null);
    return List.copyOf(ids);
  }

  /** 条件に合う対象を利用するため、プロジェクトを選択する。 */
  private void selectProject(String id) throws IOException, InterruptedException {
    JsonNode match = null;
    for (var value : backend.get("/api/v1/projects"))
      if (id.equals(value.path("id").asText())) match = value;
    if (match == null) throw new IllegalArgumentException("Unknown registered Project ID");
    switchInputHistory(id);
    project = id;
    projectName = match.path("name").asText();
    projectDirectory =
        match.path("path").asText().isBlank() ? null : Path.of(match.path("path").asText());
    session = null;
    refresh();
    presentResume(false);
  }

  /** 軽量CLIでの対話に関する存在する再開を処理する。 */
  private void presentResume(boolean force) throws InterruptedException {
    try {
      if (!resumeStartupRead) {
        var startup = backend.get("/api/v1/resume-overview");
        resumeAutoEnabled = startup.path("enabled").asBoolean(true);
        String zone = startup.path("preferredZone").asText("");
        if (!zone.isBlank()) resumeZone = java.time.ZoneId.of(zone);
        if (resumeAutoEnabled) {
          var counts = new ArrayList<dev.mikoto2000.rei.checkpoint.ResumeOverview.ProjectCount>();
          for (var row : startup.path("projects"))
            counts.add(
                BackendClient.JSON.treeToValue(
                    row, dev.mikoto2000.rei.checkpoint.ResumeOverview.ProjectCount.class));
          String summary = dev.mikoto2000.rei.checkpoint.ResumeOverview.summary(counts);
          if (!summary.isBlank()) out(summary);
        }
        resumeStartupRead = true;
      }
      if (project == null || (!force && !resumeAutoEnabled)) return;
      var value =
          backend.get("/api/v1/projects/" + BackendClient.segment(project) + "/resume-overview");
      var overview =
          BackendClient.JSON.treeToValue(value, dev.mikoto2000.rei.checkpoint.ResumeOverview.class);
      if (!project.equals(overview.projectId()))
        throw new IOException("Invalid overview ownership");
      String text = resumeSeen.present(overview, resumeZone, force);
      if (!text.isBlank()) out(text);
    } catch (IOException | RuntimeException unavailable) {
      if (force) out("再開候補の取得に失敗しました。/resume list で確認してください。");
    }
  }

  /** 軽量CLIでの対話に関する送信を処理する。 */
  private void send(String message) throws IOException, InterruptedException {
    send(message, mode, explicitRunMode);
  }

  /** 軽量CLIでの対話に関する送信を処理する。 */
  private void send(String message, String access, boolean explicit)
      throws IOException, InterruptedException {
    requireProject();
    if (message.isBlank()) throw new IllegalArgumentException("Message is empty");
    if (message.length() > 16384) throw new IllegalArgumentException("Input capacity exceeded");
    if (!explicit && session != null) {
      var targets = guidanceTargets();
      if (targets.size() > 1)
        throw new IllegalArgumentException(
            "Choose a guidance target with /chat --run <Run ID>: " + String.join(", ", targets));
      if (targets.size() == 1) {
        sendGuidance(targets.getFirst(), message, true);
        return;
      }
    }
    String key = UUID.randomUUID().toString();
    out("Receipt: " + key);
    var accepted = backend.submit(project, session, message, key, access);
    session = accepted.path("sessionId").asText();
    run = accepted.path("runId").asText();
    out("Run: " + run);
    watch(run);
    refresh();
  }

  private List<String> guidanceTargets() throws IOException, InterruptedException {
    try {
      var targets =
          backend.get(
              "/api/v1/runs/input-targets?projectId="
                  + BackendClient.segment(project)
                  + "&sessionId="
                  + BackendClient.segment(session));
      if (!targets.isArray()) throw new IOException("Invalid guidance target response");
      var ids = new java.util.ArrayList<String>();
      for (var target : targets) {
        if (!target.isTextual() || !target.asText().matches("[A-Za-z0-9-]{1,256}"))
          throw new IOException("Invalid guidance target");
        ids.add(target.asText());
      }
      return ids;
    } catch (BackendClient.ApiException rejected) {
      if (rejected.status() == 404) return List.of(); // Backend predates guidance lookup.
      throw rejected;
    }
  }

  private void sendGuidance(String target, String message, boolean automatic)
      throws IOException, InterruptedException {
    requireProject();
    requireSession();
    try {
      backend.sendGuidance(target, project, session, message, automatic);
    } catch (BackendClient.ApiException rejected) {
      String reason =
          switch (rejected.status()) {
            case 404, 409 -> "has ended or is unavailable for guidance";
            case 408, 500, 502, 503, 504 ->
                "guidance acceptance could not be confirmed. Check the Run before retrying.";
            case 429 -> "guidance mailbox is full";
            default -> "rejected guidance (HTTP " + rejected.status() + ")";
          };
      throw new IllegalArgumentException("Run " + target + " " + reason, rejected);
    } catch (IOException failure) {
      throw new IllegalArgumentException(
          "Guidance acceptance by Run "
              + target
              + " could not be confirmed. Check the Run before retrying.",
          failure);
    } catch (InterruptedException interrupted) {
      var unknown =
          new InterruptedException(
              "Guidance acceptance by Run " + target + " could not be confirmed.");
      unknown.initCause(interrupted);
      throw unknown;
    }
    out("Guidance accepted by Run " + target);
  }

  /** 軽量CLIでの対話で用いる所属プロジェクトの識別子を返す。 */
  String projectId() {
    return project;
  }

  /** 軽量CLIでの対話で用いる会話の識別子を返す。 */
  String sessionId() {
    return session;
  }

  /** 軽量CLIでの対話で用いるコマンド入力の解釈を返す。 */
  private static Parser commandParser() {
    return new dev.mikoto2000.rei.ui.shell.ShellCompletionParser(
        Path.of(System.getProperty("user.home")));
  }

  /** 軽量CLIでの対話で用いるコマンド語句一覧を返す。 */
  static List<String> commandWords(String line) {
    return java.util.Arrays.asList(
        new dev.mikoto2000.rei.core.command.UserInputParser().split(line));
  }

  /** 軽量CLIでの対話に関するコマンドを処理する。 */
  private void manageRuns() throws IOException, InterruptedException {
    if (reader == null) throw new IllegalArgumentException("An interactive terminal is required");
    RunCheckpointMenu.open(
        new RunCheckpointMenu.Access() {
          @Override
          public List<RunCheckpointMenu.Run> runs() throws IOException, InterruptedException {
            return List.of(
                BackendClient.JSON.treeToValue(
                    backend.get("/api/v1/run-management"), RunCheckpointMenu.Run[].class));
          }

          private String path(RunCheckpointMenu.Run run) {
            return "/api/v1/run-management/"
                + BackendClient.segment(run.projectId())
                + "/"
                + BackendClient.segment(run.runId())
                + "/checkpoints";
          }

          @Override
          public List<RunCheckpointMenu.Checkpoint> checkpoints(RunCheckpointMenu.Run run)
              throws IOException, InterruptedException {
            if (run.projectId() == null) return List.of();
            return List.of(
                BackendClient.JSON.treeToValue(
                    backend.get(path(run)), RunCheckpointMenu.Checkpoint[].class));
          }

          @Override
          public void discard(RunCheckpointMenu.Run run, RunCheckpointMenu.Checkpoint checkpoint)
              throws IOException, InterruptedException {
            backend.post(
                path(run) + "/" + BackendClient.segment(checkpoint.taskId()) + "/discard",
                Map.of("revision", checkpoint.revision()));
          }
        },
        prompt -> {
          try {
            return reader.readLine(prompt);
          } catch (org.jline.reader.EndOfFileException
              | org.jline.reader.UserInterruptException exit) {
            return null;
          }
        },
        this::out);
  }

  private void resumeCandidates(List<String> words) throws IOException, InterruptedException {
    boolean filtered = words.size() > 1;
    String path;
    if (filtered) path = RemoteCommands.route(words, project, session).path();
    else {
      requireProject();
      path = "/api/v1/projects/" + BackendClient.segment(project) + "/checkpoints";
    }
    var rows = backend.get(path);
    if (rows.isEmpty()) {
      out("再開候補はありません。");
      return;
    }
    var candidates = new ArrayList<MeetingSelectionMenu.Candidate>();
    var owners = new LinkedHashMap<String, JsonNode>();
    for (var row : rows) {
      String task = row.path("taskId").asText();
      if (task.isBlank()) throw new IOException("Candidate has no task ID");
      String owner = row.path("projectId").asText(project);
      if (owner == null || owner.isBlank()) throw new IOException("Candidate has no project ID");
      String key = owner + ":" + task;
      if (owners.putIfAbsent(key, row) != null) throw new IOException("Duplicate candidate");
      String label =
          (filtered ? row.path("projectName").asText(owner) + " / " : "")
              + "["
              + row.path("status").asText()
              + "] "
              + row.path("request").asText()
              + " ("
              + task
              + " / rev "
              + row.path("revision").asText()
              + ")";
      candidates.add(new MeetingSelectionMenu.Candidate(key, safeOutput(label)));
      if (!ApprovalDisplayState.interactive(terminal))
        out(label + " / " + row.path("savedAt").asText());
    }
    if (!ApprovalDisplayState.interactive(terminal)) return;
    var selected = MeetingSelectionMenu.chooseOne(reader, candidates);
    if (selected.isEmpty()) {
      out("再開せずに閉じました。");
      return;
    }
    var row = owners.get(selected.get());
    if (row == null) throw new IOException("Unknown candidate");
    String owner = row.path("projectId").asText(project);
    String task = row.path("taskId").asText();
    var revision = row.path("revision");
    if (!revision.isIntegralNumber() || !revision.canConvertToLong() || revision.asLong() < 0)
      throw new IOException("Checkpoint revision unavailable");
    resumeCheckpoint(RemoteCommands.resumeCheckpoint(owner, task, revision.asLong()), owner, task);
  }

  private void resumeCheckpoint(RemoteCommands.Request request, String owner, String task)
      throws IOException, InterruptedException {
    var body = (RemoteCommands.CheckpointResumeBody) request.body();
    JsonNode response;
    try {
      response =
          backend.mutation(request.method(), request.path(), body, request.mutationTimeout());
      if (response == null
          || !response.path("sessionId").isTextual()
          || response.path("sessionId").asText().isBlank()
          || !response.path("runId").isTextual()
          || response.path("runId").asText().isBlank())
        throw new IOException("Invalid resume response");
    } catch (IOException | InterruptedException error) {
      boolean reconciliation =
          error instanceof BackendClient.ApiException api && api.requiresCheckpointReconciliation();
      if (error instanceof BackendClient.ApiException api
          && !reconciliation
          && api.status() != 408
          && api.status() < 500) throw error;
      out(
          (reconciliation ? "サーバーが再開状態の照合を要求しました。" : "再開の受付結果を確認できません。")
              + "Project "
              + owner
              + " で /resume show "
              + task
              + " を実行し、保存版と Run ID を確認してください。\n"
              + "同じ操作を再提示する場合は /resume "
              + task
              + " --revision "
              + body.expectedRevision()
              + " を使用してください。別の再開を行う場合は、照合後に使う版を確認してください。");
      throw error;
    }
    String resumedSession = response.path("sessionId").asText();
    if (owner.equals(project)) {
      session = resumedSession;
      out("Current session: " + session);
    } else out("Resumed project: " + owner + " / session: " + resumedSession);
    run = response.path("runId").asText();
    out("Run: " + run);
    String route = switch (response.path("recoveryRoute").asText()) {
      case "RESTORED", "RESTORE_ACCEPTED" -> "保存済みの接続と状態から再開する要求を受け付けました。";
      case "HANDOFF" -> "保存済みの作業を新しい入力で引き継ぎ";
      case "HANDOFF_APPROVAL_REQUIRED" -> "引き継ぎ入力の送信確認が必要です。/approval list で確認してください。";
      default -> null;
    };
    if (route != null) out(route);
    watch(run);
  }

  private void chatEndpointCommand(List<String> words) throws IOException, InterruptedException {
    var request = RemoteCommands.route(words, project, session);
    var response =
        request.method().equals("GET")
            ? backend.get(request.path())
            : backend.mutation(request.method(), request.path(), request.body());
    String operation = words.get(2);
    if (response.isArray()) {
      var ids = new ArrayList<String>();
      var candidates = new ArrayList<MeetingSelectionMenu.Candidate>();
      for (var entry : response) {
        String id = entry.path("profile").path("id").asText();
        ids.add(id);
        candidates.add(new MeetingSelectionMenu.Candidate(id, ChatEndpointOutput.label(entry)));
      }
      endpointIds = List.copyOf(ids);
      if (operation.equals("list")) {
        response.forEach(entry -> out(ChatEndpointOutput.label(entry)));
        return;
      }
      if (!ApprovalDisplayState.interactive(terminal)) {
        out("Noninteractive selection: /llm chat use <endpoint-name>");
        return;
      }
      var choice = MeetingSelectionMenu.chooseOne(reader, candidates);
      if (choice.isEmpty()) {
        out("Selection cancelled.");
        return;
      }
      var selected =
          RemoteCommands.route(List.of("/llm", "chat", "use", choice.get()), project, session);
      response = backend.mutation(selected.method(), selected.path(), selected.body());
    }
    if (operation.equals("show")) out(ChatEndpointOutput.detail(response));
    else {
      out("Selected: " + ChatEndpointOutput.label(response));
      out(response.path("selectionScope").asText());
      currentModel = response.path("profile").path("model").asText("unknown");
      modelIds = List.of();
    }
  }

  void command(String line) throws IOException, InterruptedException {
    var rawWords = commandWords(line);
    if (rawWords.size() >= 2
        && rawWords.getFirst().equals("/llm")
        && rawWords.get(1).equals("chat")
        && (rawWords.size() == 2 || Set.of("--help", "-h").contains(rawWords.getLast()))) {
      out("/llm chat list|show|use [endpoint-name]");
      return;
    }
    String requestedHelp = catalog.requestedHelp(rawWords);
    if (requestedHelp != null) {
      if (!requestedHelp.isEmpty()) out(requestedHelp);
      return;
    }
    var words = catalog.normalize(rawWords);
    String name = words.getFirst();
    String action = words.size() > 1 ? words.get(1) : "list";
    if (name.equals("/runs") && action.equals("history")) {
      var request = RemoteCommands.route(words, project, session);
      var rows = backend.get(request.path());
      out("PROJECT  RUN_ID  STATUS  STARTED  COMPLETED  REQUEST  FAILURE");
      if (rows.isEmpty()) out("No matching runs.");
      for (var row : rows)
        out(
            row.path("projectName").asText()
                + "  "
                + row.path("runId").asText()
                + "  "
                + row.path("status").asText()
                + "  "
                + row.path("startedAt").asText()
                + "  "
                + row.path("completedAt").asText()
                + "  "
                + row.path("request").asText()
                + "  "
                + row.path("failure").asText());
      return;
    }
    if (name.equals("/resume")
        && (words.size() > 1 && words.get(1).startsWith("--")
            || words.size() == 1 && ApprovalDisplayState.interactive(terminal))) {
      resumeCandidates(words.equals(List.of("/resume", "--current")) ? List.of("/resume") : words);
      return;
    }
    if (name.equals("/resume") && action.equals("overview") && words.size() == 2) {
      requireProject();
      presentResume(true);
      return;
    }
    if (name.equals("/llm") && action.equals("chat")) {
      chatEndpointCommand(words);
      return;
    }
    if (name.equals("/autonomous") && action.equals("publish") && words.size() == 2) {
      if (!ApprovalDisplayState.interactive(terminal)) {
        out("対話端末で /autonomous publish を実行するか、ID と --revision を指定してください。");
        return;
      }
      publishDraftMenu(items ->
          dev.mikoto2000.rei.core.completion.PublicationSelectionMenu.choose(reader, items));
      return;
    }
    if (catalog.requiresSubcommand(words)) {
      out(catalog.help(words));
      return;
    }
    // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
    if (words.size() > 1
        && !words.contains("--")
        && Set.of("--help", "-h").contains(words.getLast())) {
      String help = catalog.help(words.subList(0, words.size() - 1));
      if (!help.isEmpty()) {
        out(help);
        return;
      }
    }
    if (name.equals("/mode") && session == null) {
      requireProject();
      if (action.equals("list") || action.equals("status")) {
        if (words.size() > 2) throw new IllegalArgumentException("Unexpected mode argument");
        out("Response mode: auto (text: normal, voice: conversation); no active Session");
        return;
      }
      // Validate before creating an empty Session. Run access is unchanged.
      RemoteCommands.route(words, project, "validation");
      createSession(null);
    }
    if (name.equals("/llm") && words.size() == 2 && words.get(1).equals("capture")) {
      out(
          "/llm capture next|status|off|list [run-id]|show <attempt-id>|raw <attempt-id>|export <attempt-id> <path>|delete <run-id>|clear");
      return;
    }
    if (name.equals("/llm")
        && words.size() == 3
        && words.get(1).equals("capture")
        && words.get(2).equals("next")
        && session == null) {
      requireProject();
      createSession(null);
    }
    if (name.equals("/approval")) {
      approvalCommand(words);
      return;
    }
    if (RemoteCommands.NAMES.contains(name)
        && !(name.equals("/history") && Set.of("off", "on").contains(action))) {
      var request =
          RemoteCommands.route(
              words,
              project,
              session,
              projectDirectory == null ? Path.of("").toAbsolutePath() : projectDirectory);
      if (request.body() instanceof RemoteCommands.CheckpointResumeBody) {
        resumeCheckpoint(request, project, action);
        return;
      }
      if (Set.of(
              "/api/v1/activity/commands/coaching/settings",
              "/api/v1/activity/commands/coaching/enabled")
          .contains(request.path())) {
        var state = backend.get("/api/v1/activity/coaching");
        if (!state.path("revision").canConvertToLong())
          throw new java.io.IOException("Coaching revision unavailable");
        var body = new LinkedHashMap<String, Object>();
        ((Map<?, ?>) request.body()).forEach((key, value) -> body.put((String) key, value));
        body.put("expectedRevision", state.path("revision").asLong());
        request = new RemoteCommands.Request(request.method(), request.path(), body);
      }
      if (Set.of(
              "/api/v1/google-calendar/authorize",
              "/api/v1/google-calendar/refresh-token",
              "/api/v1/google-tasks/authorize")
          .contains(request.path())) {
        String key = UUID.randomUUID().toString();
        out("Receipt: " + key);
        var accepted =
            switch (request.path()) {
              case "/api/v1/google-calendar/authorize" ->
                  backend.authorizeGoogleCalendar(request.body(), key);
              case "/api/v1/google-calendar/refresh-token" ->
                  backend.refreshGoogleCalendar(request.body(), key);
              default -> backend.authorizeGoogleTasks(request.body(), key);
            };
        session = accepted.path("sessionId").asText();
        run = accepted.path("runId").asText();
        out("Run: " + run);
        watch(run);
        refresh();
        return;
      }
      if (name.equals("/memory") && Set.of("summarize", "consolidate").contains(action)) {
        String key = UUID.randomUUID().toString();
        out("Receipt: " + key);
        var accepted =
            action.equals("summarize")
                ? backend.submitMemorySummary(project, request.body(), key)
                : backend.submitMemoryConsolidation(project, request.body(), key);
        session = accepted.path("sessionId").asText();
        run = accepted.path("runId").asText();
        out("Run: " + run);
        watch(run);
        refresh();
        return;
      }
      if (name.equals("/sleep")
          && request.method().equals("POST")
          && request.path().endsWith("/memory/sleep")) {
        String key = UUID.randomUUID().toString();
        out("Receipt: " + key);
        var accepted = backend.submitMemorySleep(project, request.body(), key);
        session = accepted.path("sessionId").asText();
        run = accepted.path("runId").asText();
        out("Run: " + run);
        watch(run);
        refresh();
        return;
      }
      if (Set.of(
              "/api/v1/diagnostics",
              "/api/v1/document/recovery",
              "/api/v1/repair/recovery",
              "/api/v1/paper/operations",
              "/api/v1/material-reviews")
          .contains(request.path())) {
        String key = UUID.randomUUID().toString();
        out("Receipt: " + key);
        var accepted =
            switch (request.path()) {
              case "/api/v1/document/recovery" ->
                  backend.submitDocumentRecovery(request.body(), key);
              case "/api/v1/repair/recovery" -> backend.submitRepairRecovery(request.body(), key);
              case "/api/v1/paper/operations" -> backend.submitPaper(request.body(), key);
              case "/api/v1/material-reviews" -> backend.submitMaterialReview(request.body(), key);
              default -> backend.submitDiagnostic(request.body(), key);
            };
        session = accepted.path("sessionId").asText();
        run = accepted.path("runId").asText();
        out("Run: " + run);
        watch(run);
        refresh();
        return;
      }
      if (name.equals("/llm")
          && (request.path().endsWith("/raw") || request.path().endsWith("/export"))) {
        var attempt = backend.get(request.path().substring(0, request.path().lastIndexOf('/')));
        if (!attempt.path("captureState").asText().equals("COMPLETE"))
          throw new IllegalArgumentException("Complete original unavailable");
        String confirmation =
            reader.readLine("秘密情報を含む未加工本文を表示・保存します。端末履歴・保存後のコピーは削除対象外です。続行しますか? [y/N] ");
        if (!confirmation.equalsIgnoreCase("y") && !confirmation.equalsIgnoreCase("yes")) return;
        Map<Object, Object> body = new LinkedHashMap<>((Map<?, ?>) request.body());
        body.put("approved", true);
        var response = backend.post(request.path(), body);
        // Raw is already control-escaped by CaptureDisplay and was explicitly approved. Do not mask
        // its contents again.
        if (request.path().endsWith("/raw")) reader.printAbove(response.path("text").asText());
        else out(response.path("text").asText());
        return;
      }
      var response =
          request.method().equals("GET")
              ? backend.get(request.path())
              : backend.mutation(
                  request.method(), request.path(), request.body(), request.mutationTimeout());
      if (name.equals("/secretary") && !words.contains("--json")) {
        var meetingText = SecretaryMeetingOutput.text(response);
        if (meetingText != null) {
          out(meetingText);
          if (Set.of("briefing", "review").contains(action)
              && ApprovalDisplayState.interactive(terminal)) {
            var candidates = MeetingSelectionMenu.candidates(response);
            if (!candidates.isEmpty()) {
              var choice = MeetingSelectionMenu.choose(reader, candidates);
              if (choice.isPresent()) {
                var body =
                    SecretaryMeetingOutput.confirmation(
                        response, request.path(), UUID.randomUUID().toString(), choice.get());
                var receipt = backend.post("/api/v1/secretary/meetings/confirm", body);
                out(SecretaryMeetingOutput.text(receipt));
              } else out("保存せずにミーティングを閉じました。");
            }
          }
          return;
        }
      }
      if (Set.of(
                  "/search",
                  "/image",
                  "/summarize",
                  "/briefing",
                  "/work",
                  "/embed",
                  "/schedule",
                  "/task")
              .contains(name)
          && response.has("runId")) {
        if (name.equals("/embed"))
          out(
              "追加処理を開始: "
                  + String.join(", ", words.subList(action.equals("add") ? 2 : 1, words.size())));
        if (response.path("text").isTextual()) out(response.path("text").asText());
        run = response.path("runId").asText();
        out("Run: " + run);
        watch(run);
        return;
      }
      if (name.equals("/activity") && request.path().endsWith("/suggest-rules")
          || name.equals("/bsky") && request.path().endsWith("/replies")
          || name.equals("/interest") && request.path().endsWith("/discover")
          || name.equals("/feed")
              && Set.of("update", "summary", "item").contains(action)
              && response.has("runId")) {
        run = response.path("runId").asText();
        out("Run: " + run);
        watch(run);
        return;
      }
      if (name.equals("/mode")) {
        String style = response.path("style").asText("AUTO").toLowerCase(Locale.ROOT);
        out(
            "Response mode: "
                + style
                + (style.equals("auto")
                    ? " (text: normal, voice: conversation)"
                    : response.path("voiceOnly").asBoolean()
                        ? " (voice only)"
                        : " (text and voice)"));
        return;
      }
      if (name.equals("/models")) {
        var names = new ArrayList<String>();
        String current = response.path("currentModel").asText();
        currentModel = current;
        for (var model : response.path("models")) {
          String value = model.asText();
          names.add(value);
          out((value.equals(current) ? "* " : "") + value);
        }
        modelIds = List.copyOf(names);
        return;
      }
      if (name.equals("/model")) {
        currentModel = response.path("model").asText();
        out((request.method().equals("GET") ? "" : "current model: ") + currentModel);
        return;
      }
      if (response.isObject() && response.path("text").isTextual())
        out(response.path("text").asText());
      else show(response);
      return;
    }
    switch (name) {
      case "/sh" -> {
        if (words.size() != 1) throw new IllegalArgumentException("Usage: /sh");
        requireProject();
        if (projectDirectory == null)
          throw new IllegalArgumentException("Project directory is unavailable");
        backend.detach();
        attached = false;
        int exit = InteractiveShell.run(terminal, projectDirectory);
        if (exit != 0) out("shell exited with code " + exit);
      }
      case "/help" -> {
        String help = catalog.help(words.subList(1, words.size()));
        out(
            help.isEmpty()
                ? String.join(" ", COMMANDS)
                    + "\n/project list|select ID|register LOCAL_PATH; /session list|select ID|new|end; /watch RUN_ID; /history off|on. Unsupported commands are never sent to the model."
                : help);
      }
      case "/project" -> {
        switch (action) {
          case "list" -> {
            if (words.size() != 2 && words.size() != 1)
              throw new IllegalArgumentException("Usage: /project list");
            for (var value : backend.get("/api/v1/projects"))
              out(
                  (value.path("id").asText().equals(project) ? "* " : "  ")
                      + value.path("path").asText());
            refresh();
          }
          case "select" -> {
            if (words.size() != 3) throw new IllegalArgumentException("Usage: /project select ID");
            selectProject(argument(words, 2));
          }
          case "remove" -> {
            if (words.size() != 3) throw new IllegalArgumentException("Usage: /project remove DIR");
            var target = localProjectPath(words.get(2)).toRealPath();
            for (var value : backend.get("/api/v1/projects")) {
              if (target.toString().equals(value.path("path").asText())) {
                String removed = value.path("id").asText();
                backend.mutation(
                    "DELETE", "/api/v1/projects/" + BackendClient.segment(removed), null);
                if (removed.equals(project)) {
                  var fallback =
                      backend.post(
                          "/api/v1/projects/register",
                          Map.of("path", Path.of("").toAbsolutePath().normalize().toString()));
                  selectProject(fallback.path("id").asText());
                }
                break;
              }
            }
            out("project removed: " + target);
            out(
                "current project: "
                    + (projectDirectory == null ? Path.of("").toAbsolutePath() : projectDirectory));
            refresh();
          }
          case "register", "add", "cd" -> {
            if (words.size() != 3)
              throw new IllegalArgumentException("Usage: /project " + action + " DIR");
            var value =
                backend.post(
                    "/api/v1/projects/register",
                    Map.of("path", localProjectPath(argument(words, 2)).toString()));
            if (!action.equals("add")) {
              boolean changed = !value.path("id").asText().equals(project);
              if (changed || !action.equals("cd")) selectProject(value.path("id").asText());
              else presentResume(false);
              if (action.equals("cd") && changed) {
                var latest =
                    backend
                        .get(
                            "/api/v1/sessions?projectId="
                                + BackendClient.segment(project)
                                + "&limit=1")
                        .path("items");
                if (!latest.isEmpty()) session = latest.get(0).path("sessionId").asText();
              }
            }
            out(
                (action.equals("add") ? "project added: " : "current project: ")
                    + value.path("path").asText());
            refresh();
          }
          default ->
              throw new IllegalArgumentException(
                  "Usage: /project list|add DIR|cd DIR|select ID|register LOCAL_PATH");
        }
      }

      case "/session" -> {
        requireProject();
        String selectedAction = words.size() == 1 ? "show" : action;
        switch (selectedAction) {
          case "list" -> {
            if (words.size() != 2) throw new IllegalArgumentException("Usage: /session list");
            var format = new dev.mikoto2000.rei.conversation.HistoryFormatter();
            String cursor = null;
            boolean any = false;
            var listedIds = new ArrayList<String>();
            do {
              var page =
                  backend.get(
                      "/api/v1/sessions?projectId="
                          + BackendClient.segment(project)
                          + "&limit=100"
                          + (cursor == null ? "" : "&cursor=" + BackendClient.segment(cursor)));
              for (var row : page.path("items")) {
                listedIds.add(row.path("sessionId").asText());
                if (!any) {
                  out("Sessions:");
                  any = true;
                }
                out(
                    (row.path("sessionId").asText().equals(session) ? "* " : "  ")
                        + format.label(row.path("sessionId").asText())
                        + "  "
                        + format.label(row.path("title").asText()));
              }
              String next =
                  page.path("nextCursor").isTextual() ? page.path("nextCursor").asText() : null;
              if (next != null && next.equals(cursor))
                throw new IOException("Session cursor did not advance");
              cursor = next;
            } while (cursor != null);
            if (!any) out("No sessions.");
            sessionIds = List.copyOf(listedIds);
          }
          case "show" -> {
            if (words.size() > 2) throw new IllegalArgumentException("Usage: /session show");
            if (session == null) out("No active session.");
            else {
              var row = backend.get("/api/v1/sessions/" + BackendClient.segment(session));
              var format = new dev.mikoto2000.rei.conversation.HistoryFormatter();
              out("Session:");
              out("  id: " + format.label(row.path("sessionId").asText()));
              out("  title: " + format.label(row.path("title").asText()));
              out("  projectId: " + format.label(row.path("projectId").asText()));
              out("  createdAt: " + row.path("createdAt").asText());
              out("  updatedAt: " + row.path("updatedAt").asText());
            }
          }
          case "select", "switch", "resume" -> {
            if (words.size() != 3)
              throw new IllegalArgumentException("Usage: /session switch SESSION_ID");
            String id = argument(words, 2);
            var value = backend.get("/api/v1/sessions/" + BackendClient.segment(id));
            if (!project.equals(value.path("projectId").asText()))
              throw new IllegalArgumentException(
                  "Session belongs to another project. Select that project first.");
            session = id;
            out(
                "Current session: "
                    + new dev.mikoto2000.rei.conversation.HistoryFormatter().label(id));
          }
          case "new" -> {
            if (words.size() > 3) throw new IllegalArgumentException("Usage: /session new [TITLE]");
            createSession(words.size() == 3 ? words.get(2) : null);
          }
          case "end" -> {
            if (words.size() != 2) throw new IllegalArgumentException("Usage: /session end");
            if (session == null) out("No active session.");
            else {
              backend.post(
                  "/api/v1/sessions/" + BackendClient.segment(session) + "/end",
                  Map.of("projectId", project));
              out(
                  "Session ended: "
                      + new dev.mikoto2000.rei.conversation.HistoryFormatter().label(session));
              session = null;
            }
          }
          default ->
              throw new IllegalArgumentException(
                  "Usage: /session list|show|switch ID|new [TITLE]|end");
        }
        if (!Set.of("list", "show").contains(selectedAction)) refresh();
      }
      case "/chat" -> {
        var input = ChatInput.parse(words, mode);
        if (input.runId() == null)
          send(input.message(), input.mode(), explicitRunMode || input.explicitMode());
        else sendGuidance(input.runId(), input.message(), false);
      }
      case "/run-mode" -> {
        String selected = argument(words, 1).toUpperCase(Locale.ROOT).replace('-', '_');
        if (!Set.of("AUTO", "EXCLUSIVE", "READ_ONLY", "CONVERSATION").contains(selected))
          throw new IllegalArgumentException(
              "Usage: /run-mode auto|exclusive|read-only|conversation");
        explicitRunMode = !selected.equals("AUTO");
        mode = explicitRunMode ? selected : "EXCLUSIVE";
        out("Run access: " + selected);
      }
      case "/cancel" -> {
        if (words.size() > 2) throw new IllegalArgumentException("Usage: /cancel [RUN_ID]");
        if (words.size() == 1) {
          requireProject();
          show(
              backend.post(
                  "/api/v1/projects/" + BackendClient.segment(project) + "/runs/cancel", Map.of()));
        } else
          show(
              backend.post(
                  "/api/v1/runs/" + BackendClient.segment(argument(words, 1)) + "/cancel",
                  Map.of()));
      }
      case "/watch" -> {
        run = argument(words, 1);
        watch(run);
      }
      case "/runs" -> {
        if (words.size() > 2) throw new IllegalArgumentException("Usage: /runs [RUN_ID | manage]");
        if (words.size() == 2 && words.get(1).equals("manage")) manageRuns();
        else if (words.size() == 2)
          show(backend.get("/api/v1/runs/" + BackendClient.segment(words.get(1))));
        else out(backend.get("/api/v1/runs/active").path("text").asText());
      }
      case "/receipt" -> {
        String key = argument(words, 1);
        if (!key.matches("[A-Za-z0-9._:-]{1,128}"))
          throw new IllegalArgumentException("Invalid receipt key");
        show(backend.get("/api/v1/chat/receipts/" + key));
      }
      case "/history", "/input-history" -> {
        if (!Set.of("off", "on").contains(action))
          throw new IllegalArgumentException("Usage: /input-history off|on");
        recordHistory = action.equals("on");
        history.enabled(recordHistory);
        out("Input history " + action);
      }
      default ->
          throw new IllegalArgumentException(
              "Unsupported CLI command: "
                  + name
                  + ". Use legacy-shell; this input was not sent to the model.");
    }
  }

  /** 軽量CLIでの対話に関する承認コマンドを処理する。 */
  private void approvalCommand(List<String> words) throws IOException, InterruptedException {
    requireProject();
    String action = words.size() == 1 ? "list" : words.get(1);
    String base = "/api/v1/projects/" + BackendClient.segment(project) + "/approvals";
    if (action.equals("list")) {
      // 扱える量を超える要求を検出し、上限に応じた扱いを選ぶ。
      if (words.size() > 2) throw new IllegalArgumentException("Usage: /approval list");
      var rows = backend.get(base);
      if (!rows.isArray() || rows.size() > 256) throw new IOException("Invalid approval list");
      if (rows.isEmpty()) out("有効な承認要求はありません。");
      for (var row : rows) {
        checkApproval(row);
        String number = approvalAliases.bind(project, session, row.path("id").asText());
        printApproval(row, number);
      }
      return;
    }
    boolean continued = words.size() == 4 && words.get(3).equals("--continue");
    if (words.size() != 3 && !continued || continued && !action.equals("approve"))
      throw new IllegalArgumentException("Usage: /approval show|approve|deny ID [--continue]");
    String id = approvalAliases.resolve(project, session, words.get(2));
    String path = base + "/" + BackendClient.segment(id);
    JsonNode row;
    if (action.equals("show")) {
      inferenceInspection = null;
      row = backend.get(path);
    } else if (Set.of("approve", "deny", "reject").contains(action)) {
      var body = new LinkedHashMap<String, Object>();
      body.put("approved", action.equals("approve"));
      if (continued) body.put("continueRun", true);
      if (action.equals("approve") && inferenceInspection != null
          && inferenceInspection.project().equals(project) && inferenceInspection.id().equals(id))
        body.put("reviewedContentFingerprint", inferenceInspection.fingerprint());
      row = backend.post(path + "/decision", body);
    } else throw new IllegalArgumentException("Usage: /approval list|show|approve|deny");
    checkApproval(row);
    if (!row.path("id").asText().equals(id))
      throw new IOException("Approval response identity mismatch");
    printApproval(row, id);
    if (action.equals("show") && "inferenceExport".equals(row.path("tool").asText()))
      inspectInference(path, id);
    if (continued) {
      run = row.path("runId").asText();
      session = row.path("sessionId").asText();
      out("続行を受け付けました。保存した呼び出しから再開します。");
      watch(run);
    }
  }

  private void inspectInference(String path, String id) throws IOException, InterruptedException {
    var view = backend.get(path + "/inference");
    var destination = view.path("destination");
    var messages = view.path("messages");
    var tools = view.path("tools");
    String fingerprint = view.path("contentFingerprint").asText();
    if (!view.path("inspectionVerified").isBoolean() || !view.path("inspectionVerified").asBoolean()
        || !id.equals(view.path("approvalId").asText()) || !destination.isObject()
        || java.util.stream.Stream.of("endpoint", "provider", "api", "authentication", "base_url", "model")
            .anyMatch(key -> !destination.path(key).isTextual() || destination.path(key).asText().isBlank())
        || !messages.isArray() || messages.isEmpty() || !tools.isArray()
        || !fingerprint.matches("[0-9a-f]{64}"))
      throw new IOException("送信先と入力を確認できないため、承認できません。");
    String rendered = "送信先\n" + destination.toPrettyString()
        + "\n送信する入力\n" + messages.toPrettyString()
        + "\nツール定義\n" + tools.toPrettyString();
    if (rendered.length() > 128 * 1024 || !rendered.equals(safeOutput(rendered)))
      throw new IOException("送信先と入力を確認できないため、承認できません。");
    out(rendered);
    inferenceInspection = new InferenceInspection(project, id, fingerprint);
    out("内容確認後: /approval approve " + id + " --continue");
  }

  /** 後続の操作を進められるか判断するため、承認を確認する。 */
  private void checkApproval(JsonNode row) throws IOException {
    if (!row.isObject()
        || !row.path("projectId").asText().equals(project)
        || row.path("id").asText().isBlank()
        || row.path("runId").asText().isBlank()
        || row.path("sessionId").asText().isBlank())
      throw new IOException("Invalid approval ownership");
  }

  /** 利用者に結果を伝えるため、承認を出力する。 */
  private void printApproval(JsonNode row, String reference) {
    out(
        "承認 "
            + reference
            + ": "
            + row.path("tool").asText()
            + " ["
            + row.path("status").asText()
            + "]");
    boolean inference = "inferenceExport".equals(row.path("tool").asText());
    if (!inference) out(row.path("argumentsPreview").asText());
    out(
        "有効期限: "
            + row.path("expiresAt").asText()
            + " / 続行状態: "
            + row.path("continuationState").asText("UNAVAILABLE"));
    out("承認ID: " + row.path("id").asText());
    out("詳細: /approval show " + reference + "　拒否: /approval deny " + reference);
    if (!inference && row.path("continuationState").asText().equals("WAITING_APPROVAL"))
      out("承認して続行: /approval approve " + reference + " --continue");
  }

  /** 新たな対象を利用できるよう、会話を作成する。 */
  private void createSession(String title) throws IOException, InterruptedException {
    var body = new LinkedHashMap<String, Object>();
    body.put("projectId", project);
    body.put("title", title);
    var value = backend.post("/api/v1/sessions", body);
    session = value.path("sessionId").asText();
    out("Current session: " + session);
  }

  /** 軽量CLIでの対話に関する監視を処理する。 */
  private void watch(String id) {
    long generation = subscriptionGeneration.incrementAndGet();
    backend.detach();
    if (watching != null) watching.cancel(true);
    attached = true;
    watching =
        streams.submit(() -> {
          var sequence = new AtomicLong();
          var eventOutput = new RunEventOutput(this::out, this::approvalNotice);
          int reconnects = 0;
          try {
            while (attached
                && generation == subscriptionGeneration.get()
                && !Thread.currentThread().isInterrupted()) {
              try {
                backend.events(
                    id,
                    sequence.get(),
                    event -> {
                      if (!attached || generation != subscriptionGeneration.get()) return;
                      try {
                        var value = BackendClient.JSON.readTree(event.data());
                        boolean shutdown =
                            event.type().equals("application.shutdown.started")
                                && value.path("runId").isNull();
                        if (!id.equals(value.path("runId").asText()) && !shutdown)
                          throw new IllegalArgumentException("Event Run identity mismatch");
                        sequence.set(event.sequence());
                        eventOutput.acceptEvent(event.type(), value);
                        if (event.type().equals("attention.required")
                            && value
                                .path("payload")
                                .path("kind")
                                .asText()
                                .equals("APPROVAL_REQUIRED")) {
                          var match =
                              java.util.regex.Pattern.compile(
                                      "(?m)^/approval approve ([0-9a-fA-F-]{36}) --continue$")
                                  .matcher(value.path("payload").path("message").asText());
                          if (match.find())
                            approvalMenu.offer(
                                value.path("projectId").asText(),
                                value.path("sessionId").asText(),
                                match.group(1));
                        }
                        if (Set.of("agent.run.completed", "agent.run.failed", "agent.run.cancelled")
                                .contains(event.type())
                            || shutdown) attached = false;
                      } catch (IOException invalid) {
                        throw new IllegalArgumentException("Malformed Run event");
                      }
                    });
                if (!attached) return;
              } catch (BackendClient.ApiException error) {
                if (error.status() == 409) {
                  out(
                      "Event history has a gap; output is incomplete. Fetching Run status and saved Session turns.");
                  poll(id, generation);
                  return;
                }
                if (error.status() == 401 || error.status() == 403) {
                  out(
                      "Backend authentication failed: "
                          + dev.mikoto2000.rei.event.FailureMessages.describe(error));
                  return;
                }
                out(
                    "Run event stream rejected: "
                        + dev.mikoto2000.rei.event.FailureMessages.describe(error));
              } catch (InterruptedException interrupt) {
                // 中断の事実を呼び出し元にも伝え、終了やキャンセルの判断を引き継ぐ。
                Thread.currentThread().interrupt();
                return;
              } catch (IOException | IllegalArgumentException error) {
                if (!attached) return;
                out(
                    "Run event stream interrupted: "
                        + dev.mikoto2000.rei.event.FailureMessages.describe(error));
              }
              if (++reconnects > 3) {
                out(
                    "Stream disconnected. /watch "
                        + id
                        + " reconnects; the Run continues on Backend.");
                return;
              }
              try {
                Thread.sleep(250L * reconnects);
              } catch (InterruptedException interrupt) {
                Thread.currentThread().interrupt();
                return;
              }
            }
          } finally {
            if (generation == subscriptionGeneration.get()) eventOutput.flush();
          }
        });
  }

  /** 軽量CLIでの対話に関する状態確認を処理する。 */
  private void poll(String id, long generation) {
    for (int attempt = 0;
        attempt < 60 && attached && generation == subscriptionGeneration.get();
        attempt++) {
      try {
        var status = backend.get("/api/v1/runs/" + BackendClient.segment(id));
        String state = status.path("status").asText();
        if (Set.of("COMPLETED", "FAILED", "CANCELLED", "UNKNOWN").contains(state)) {
          out("Run status: " + state + " (stream output incomplete)");
          String savedSession = status.path("sessionId").asText();
          if (!savedSession.isEmpty())
            show(backend.get("/api/v1/sessions/" + BackendClient.segment(savedSession) + "/turns"));
          return;
        }
        Thread.sleep(1000);
      } catch (InterruptedException interrupted) {
        // 中断の事実を呼び出し元にも伝え、終了やキャンセルの判断を引き継ぐ。
        Thread.currentThread().interrupt();
        return;
      } catch (IOException connection) {
        out(
            "Status polling failed; inspect /runs "
                + id
                + " 原因: "
                + dev.mikoto2000.rei.event.FailureMessages.describe(connection));
        return;
      }
    }
    out("Status polling ended; inspect /runs " + id + ". Backend execution was not cancelled.");
  }

  /** 条件を満たさない操作を拒否するため、プロジェクトの前提条件を確認する。 */
  private void requireProject() {
    if (project == null)
      throw new IllegalArgumentException(
          "Select a Project with /project select ID or /project register LOCAL_PATH");
  }

  /** 条件を満たさない操作を拒否するため、会話の前提条件を確認する。 */
  private void requireSession() {
    if (session == null) throw new IllegalArgumentException("No Session selected");
  }

  /** 軽量CLIでの対話で用いるローカルプロジェクトパスを返す。 */
  private Path localProjectPath(String value) {
    var path = Path.of(value);
    return (path.isAbsolute()
            ? path
            : (projectDirectory == null ? Path.of("").toAbsolutePath() : projectDirectory)
                .resolve(path))
        .toAbsolutePath()
        .normalize();
  }

  /** 軽量CLIでの対話で用いる引数を返す。 */
  private static String argument(List<String> words, int index) {
    if (index >= words.size()) throw new IllegalArgumentException("Missing command argument");
    return words.get(index);
  }

  /** 利用者が対象の情報を確認できるように表示する。 */
  private void show(JsonNode value) throws IOException {
    out(BackendClient.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value));
  }

  /** 利用先に渡せるよう、プロンプトを組み立てる。 */
  String buildPrompt(java.time.LocalTime time) {
    return buildPrompt(time, System.getenv("REI_DEBUG") != null);
  }

  String buildPrompt(java.time.LocalTime time, boolean debugEnabled) {
    String name = safeOutput(projectName).replaceAll("[\\p{Cntrl}\\s]+", " ").strip();
    if (name.codePointCount(0, name.length()) > 80)
      name = name.substring(0, name.offsetByCodePoints(0, 77)) + "...";
    var progress = debugEnabled ? taskProgress : List.<String>of();
    return (progress.isEmpty() ? "" : String.join("\n", progress).replace("%", "%%") + "\n")
        + "["
        + name
        + "] ["
        + runningCount
        + " running]\n"
        + time.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        + " "
        + safeOutput(currentModel)
        + "> ";
  }

  /** 通常入力・コマンド・貼り付けで Shell と同じ入力枠を使う。 */
  void printUserInput(String input) {
    printUserInput(input, true);
  }

  void publishDraftMenu(
      java.util.function.Function<
              List<dev.mikoto2000.rei.core.completion.PublicationSelectionMenu.Candidate>,
              java.util.Optional<
                  dev.mikoto2000.rei.core.completion.PublicationSelectionMenu.Candidate>>
          menu)
      throws IOException, InterruptedException {
    var rows = backend.get("/api/v1/autonomous/drafts?limit=20");
    if (!rows.isArray() || rows.size() > 20) throw new IOException("Invalid draft list");
    var candidates =
        new ArrayList<dev.mikoto2000.rei.core.completion.PublicationSelectionMenu.Candidate>();
    var shown = new java.util.HashMap<String, com.fasterxml.jackson.databind.JsonNode>();
    for (var row : rows) {
      if (!row.path("state").asText().equals("PENDING_REVIEW")) continue;
      String id = row.path("id").asText();
      int revision = row.path("content").path("revision").asInt();
      if (id.isBlank() || id.length() > 128 || revision < 1 || shown.putIfAbsent(id, row) != null)
        throw new IOException("Invalid draft identity");
      candidates.add(
          new dev.mikoto2000.rei.core.completion.PublicationSelectionMenu.Candidate(
              id,
              row.path("target").path("handle").asText()
                  + " / "
                  + row.path("target").path("did").asText(),
              revision,
              row.path("content").path("text").asText()));
    }
    if (candidates.isEmpty()) {
      out("公開を選択できるドラフトはありません。");
      return;
    }
    var choice = menu.apply(List.copyOf(candidates));
    if (choice.isEmpty()) {
      out("公開せずにキャンセルしました。");
      return;
    }
    var selected = choice.get();
    if (!candidates.contains(selected)) throw new IOException("Unknown draft selection");
    String path = "/api/v1/autonomous/drafts/" + BackendClient.segment(selected.id());
    var current = backend.get(path);
    var displayed = shown.get(selected.id());
    if (!current.path("state").asText().equals("PENDING_REVIEW")
        || !current.path("content").equals(displayed.path("content"))
        || !current.path("target").equals(displayed.path("target"))) {
      out("投稿案が変更されています。一覧を開き直して全文を確認してください。");
      return;
    }
    show(
        backend.mutation(
            "POST",
            path + "/publish",
            Map.of("expectedRevision", selected.revision()),
            java.time.Duration.ofSeconds(180)));
  }

  private void printUserInput(String input, boolean commandInput) {
    String root = input.stripLeading().split("\\s+", 2)[0];
    if (commandInput && Set.of("/project", "/sh").contains(root)) return;
    var frame =
        dev.mikoto2000.rei.ui.shell.UserInputFrame.format(
            safeOutput(input), java.time.LocalTime.now());
    reader.printAbove(frame);
  }

  /** HTTP は JLine の入力ロック外で行い、表示だけを widget 内で更新する。 */
  void refreshRunStatus() {
    String count = "?";
    List<String> progress = List.of();
    try {
      var response = backend.get("/api/v1/runs/active");
      var value = response.path("count");
      if (value.isIntegralNumber() && value.canConvertToInt() && value.asInt() >= 0)
        count = value.asText();
      if (response.path("progress").isArray()) {
        var lines = new ArrayList<String>();
        for (var line : response.path("progress")) {
          if (line.isTextual())
            lines.add(safeOutput(line.asText()).replaceAll("[\\p{Cntrl}\\s]+", " "));
        }
        progress = List.copyOf(lines);
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return;
    } catch (IOException | RuntimeException unavailable) {
      // 接続断や旧 Backend では古い件数を表示し続けない。
    }
    boolean changed = !runningCount.equals(count) || !taskProgress.equals(progress);
    runningCount = count;
    taskProgress = progress;
    if (changed && normalPrompt && reader.isReading()) {
      try {
        reader.callWidget(REFRESH_PROMPT);
      } catch (IllegalStateException endedRead) {
        // 入力完了と更新が競合した場合は次のプロンプトで反映する。
      }
    }
  }

  /** 軽量CLIでの対話で用いる安全性出力を返す。 */
  private String safeOutput(String value) {
    return backend.redact(value).replaceAll("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]", "");
  }

  /** 軽量CLIでの対話に関する出力先を処理する。 */
  private void out(String value) {
    reader.printAbove(safeOutput(value));
  }

  /** 軽量CLIでの対話に関する承認通知を処理する。 */
  private void approvalNotice(String message) {
    String safe = safeOutput(message);
    if (ApprovalDisplayState.interactive(terminal)) reader.printAbove(ApprovalNotice.format(safe));
    else {
      terminal.writer().println(ApprovalNotice.text(safe));
      terminal.writer().flush();
    }
  }

  /** 軽量CLIでの対話で利用した資源や登録を解放し、利用を終了する。 */
  @Override
  public void close() throws IOException {
    statusUpdates.shutdownNow();
    approvalMenu.close();
    attached = false;
    backend.detach();
    streams.shutdownNow();
    history.close();
    terminal.close();
  }
}
