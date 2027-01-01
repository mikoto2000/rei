package dev.mikoto2000.rei.subagent;

import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration.Result;
import dev.mikoto2000.rei.subagent.delegation.DelegationAdministration.WizardAgent;
import dev.mikoto2000.rei.subagent.delegation.DelegationDefinitions.Profile;
import dev.mikoto2000.rei.toolcontract.CredentialMask;
import dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Action;
import dev.mikoto2000.rei.toolcontract.DelegationAttemptControl.Report;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.toolcontract.FixedPlanShell.Review;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/** Manual Shell input and the association between a displayed proposal and its owned records. */
public final class DelegationWizard {
  @FunctionalInterface
  public interface Dispatch {
    void await(Runnable work, BooleanSupplier stop) throws IOException;
  }

  private record Choice<T>(T value, String label, String unavailable) {}

  private record Model(String override, String display) {}

  private record Target(Profile profile, List<Choice<Model>> models) {}

  private static final class Draft {
    String task = "";
    final List<String> sources = new ArrayList<>();
    String expected;
  }

  private final SubAgentCommand command;
  private final Function<String, String> input;
  private final PrintWriter output;
  private final Dispatch dispatch;

  DelegationWizard(
      SubAgentCommand command,
      Function<String, String> input,
      PrintWriter output,
      Dispatch dispatch) {
    this.command = command;
    this.input = input;
    this.output = output;
    this.dispatch = dispatch;
  }

  void open() throws IOException {
    try {
      var selection = command.wizardOwner();
      var owner = selection.owner();
      print("手動委譲 / Project " + owner.projectId() + " / Session " + owner.conversationId());
      print("番号で選択します。b: 戻る / c: 取り消す");
      while (true) {
        selection.requireCurrent();
        var agents =
            command.administration().wizardAgents().stream()
                .map(agent ->
                    new Choice<>(
                        agent,
                        agent.name() + " / Agent " + agent.id() + " / Role " + agent.role(),
                        agent.problem() == null ? null : agent.problem().name()))
                .toList();
        var agent = choose("Agent / Role", agents);
        if (agent == null) break;
        if (profiles(selection, agent)) return;
      }
      print("ウィザードを終了しました。");
    } catch (Cancelled cancelled) {
      print("ウィザードを取り消しました。");
    } catch (org.jline.reader.UserInterruptException
        | org.jline.reader.EndOfFileException stopped) {
      print("ウィザードへの入力を中断しました。");
      throw stopped;
    } catch (RuntimeException failure) {
      printFailure(failure);
    }
  }

  private boolean profiles(SubAgentCommand.WizardOwner selection, WizardAgent agent)
      throws IOException {
    var administration = command.administration();
    while (true) {
      selection.requireCurrent();
      var profiles =
          administration.wizardProfiles(agent).stream()
              .map(profile -> profileChoice(selection.owner(), agent, profile))
              .toList();
      var target = choose("Profile", profiles);
      if (target == null) return false;
      var draft = new Draft();
      while (true) {
        var model = choose("モデル", target.models());
        if (model == null) break;
        if (edit(selection, agent, target.profile(), model, draft)) return true;
      }
    }
  }

  private Choice<Target> profileChoice(ReadingRun owner, WizardAgent agent, Profile profile) {
    var administration = command.administration();
    String label = profile.id() + " / " + profile.type();
    try {
      administration.checkWizardProfile(agent, profile.id());
      if (profile.fixedExternal()) {
        command.fixedPlans().checkWizardTarget(owner, agent.id(), profile.id(), agent.revision());
        command.wizardApprovals();
        var model = new Model(null, profile.model());
        return new Choice<>(
            new Target(profile, List.of(new Choice<>(model, profile.model() + "（固定）", null))),
            label,
            null);
      }
      var models = new ArrayList<Choice<Model>>();
      var defaultModel = localModel(agent, profile, null);
      models.add(defaultModel);
      administration.wizardOverrides(agent, profile).stream()
          .filter(model ->
              defaultModel.value() == null || !model.equals(defaultModel.value().display()))
          .map(model -> localModel(agent, profile, model))
          .forEach(models::add);
      String unavailable =
          models.stream().allMatch(model -> model.unavailable() != null)
              ? models.getFirst().unavailable()
              : null;
      return new Choice<>(new Target(profile, List.copyOf(models)), label, unavailable);
    } catch (RuntimeException failure) {
      return new Choice<>(null, label, reason(failure));
    }
  }

  private Choice<Model> localModel(WizardAgent agent, Profile profile, String override) {
    try {
      var preview =
          command.administration().previewWizardLocal(agent, "Preview", profile.id(), override);
      String model = preview.summary().model();
      return new Choice<>(
          new Model(override, model), override == null ? model + "（既定）" : model, null);
    } catch (RuntimeException failure) {
      return new Choice<>(null, override == null ? "既定モデル" : override, reason(failure));
    }
  }

  private boolean edit(
      SubAgentCommand.WizardOwner selection,
      WizardAgent agent,
      Profile profile,
      Model model,
      Draft draft)
      throws IOException {
    boolean fixed = profile.fixedExternal();
    while (true) {
      selection.requireCurrent();
      print("依頼 / " + agent.id() + " / " + profile.id() + " / " + model.display());
      print(draft.task.isEmpty() ? "タスク未入力" : draft.task);
      if (fixed) {
        print("固定資料 " + draft.sources);
        print("結果条件 " + (draft.expected == null ? "なし" : draft.expected));
      } else {
        print("Local 直接実行では固定資料と結果条件を指定できません。");
      }
      String action =
          ask(
              fixed
                  ? "t: タスク / a: 資料追加 / d: 資料削除 / e: 結果条件 / p: プレビュー / b: 戻る / c: 取り消す > "
                  : "t: タスク / p: プレビュー / b: 戻る / c: 取り消す > ");
      switch (action) {
        case "t" -> {
          String task = block("タスク（複数行可）", fixed ? 16_384 : 32_768);
          if (task == null) continue;
          if (task.isBlank()) print("タスクを入力してください。");
          else draft.task = task;
        }
        case "a" -> {
          if (fixed) addSource(draft);
          else invalid();
        }
        case "d" -> {
          if (fixed) removeSource(draft);
          else invalid();
        }
        case "e" -> {
          if (fixed) expected(draft);
          else invalid();
        }
        case "b" -> {
          return false;
        }
        case "p" -> {
          if (draft.task.isBlank() || fixed && draft.sources.isEmpty()) {
            print(fixed ? "タスクと固定資料を入力してください。" : "タスクを入力してください。");
            continue;
          }
          if (preview(selection, agent, profile, model, draft)) return true;
        }
        default -> invalid();
      }
    }
  }

  private boolean preview(
      SubAgentCommand.WizardOwner selection,
      WizardAgent agent,
      Profile profile,
      Model model,
      Draft draft)
      throws IOException {
    selection.requireCurrent();
    var owner =
        SubAgentRunner.shellDelegationOwner(selection.owner(), UUID.randomUUID().toString());
    if (!profile.fixedExternal()) {
      return localPreview(selection, owner, agent, profile, model, draft);
    }
    Review review;
    try {
      review =
          command
              .fixedPlans()
              .prepareWizard(
                  owner,
                  agent.id(),
                  draft.task,
                  profile.id(),
                  draft.sources,
                  draft.expected,
                  agent.revision());
    } catch (IllegalArgumentException invalid) {
      if (invalid instanceof DelegationProblem failure) printFailure(failure);
      else print("固定計画を作成できません。タスク、資料のパスと許可範囲、結果条件を確認してください。");
      return false;
    }
    return fixedPreview(selection, owner, agent, profile, review, draft);
  }

  private boolean localPreview(
      SubAgentCommand.WizardOwner selection,
      ReadingRun owner,
      WizardAgent agent,
      Profile profile,
      Model model,
      Draft draft)
      throws IOException {
    var reviewed =
        command
            .administration()
            .previewWizardLocal(agent, draft.task, profile.id(), model.override());
    if (!model.display().equals(reviewed.summary().model()))
      throw new DelegationProblem(Code.PROFILE_REVOKED);
    print(
        "計画プレビュー / Local / Agent "
            + agent.id()
            + " / Role "
            + agent.role()
            + " / Profile "
            + profile.id()
            + " / 接続 "
            + reviewed.connection());
    print("モデル " + reviewed.summary().model() + " / 課金経路 Local 接続先（費用未確認）");
    print(
        "呼び出し枠 最大 "
            + reviewed.callLimit()
            + " / 実行時間枠 "
            + reviewed.timeout()
            + " / 使用量・費用 未確認 / ツール "
            + reviewed.summary().tools());
    print("依頼\n" + draft.task);
    while (true) {
      selection.requireCurrent();
      switch (ask("r: 実行する / b: 戻る / c: 取り消す > ")) {
        case "b" -> {
          return false;
        }
        case "r" -> {
          var stopped = new AtomicBoolean();
          var worker = new AtomicReference<Thread>();
          dispatchResult(
              () -> {
                worker.set(Thread.currentThread());
                try {
                  if (stopped.get()) throw new DelegationProblem(Code.CANCEL_REQUESTED);
                  selection.requireCurrent();
                  return command.administration().runWizardLocal(reviewed, owner);
                } finally {
                  worker.set(null);
                }
              },
              () -> {
                if (!stopped.compareAndSet(false, true)) return false;
                var running = worker.get();
                if (running != null) running.interrupt();
                return true;
              });
          return true;
        }
        default -> invalid();
      }
    }
  }

  private boolean fixedPreview(
      SubAgentCommand.WizardOwner selection,
      ReadingRun owner,
      WizardAgent agent,
      Profile profile,
      Review review,
      Draft draft)
      throws IOException {
    boolean submitted = false;
    boolean edit = false;
    boolean closed = false;
    try {
      var limits = command.fixedPlans().wizardLimits(owner, review.plan());
      var approval = command.wizardApprovals().wizardApproval(owner, review.approval());
      print(
          "計画プレビュー / "
              + profile.type()
              + " / Agent "
              + agent.id()
              + " / Role "
              + agent.role()
              + " / Profile "
              + profile.id());
      print(
          "実行先 "
              + profile.account()
              + (profile.environment() == null ? "" : " / " + profile.environment()));
      print("モデル " + review.model() + " / 課金経路 " + review.billingRoute());
      print(
          "計画期限 "
              + limits.deadline()
              + " / 承認期限 "
              + approval.expiresAt()
              + " / 操作枠 "
              + limits.operationSlots()
              + " / 使用量・費用 未確認");
      print("依頼\n" + draft.task);
      print("結果条件 " + (draft.expected == null ? "なし" : draft.expected));
      print("開示予定の固定資料");
      review.sources().forEach(this::print);
      print("依頼、Role の指示、固定資料、結果条件が開示範囲です。d で確認できます。");
      boolean approvedHere = false;
      decision:
      while (true) {
        selection.requireCurrent();
        approval = command.wizardApprovals().wizardApproval(owner, review.approval());
        String status = approval.status();
        print("承認状態 " + status);
        if ("EXPIRED".equals(status)) print("承認期限が切れました。b で戻り、新しいプレビューを作成できます。");
        if ("APPROVED".equals(status) && !approvedHere)
          print("別の操作で承認された計画です。b で戻り、新しいプレビューを作成できます。");
        String available =
            switch (status) {
              case "PENDING" -> "a: 承認する / n: 拒否する / ";
              case "APPROVED" -> approvedHere ? "r: 実行する / n: 拒否する / " : "n: 拒否する / ";
              default -> "";
            };
        switch (ask(available + "d: 詳細 / b: 戻る / c: 取り消す > ")) {
          case "a" -> {
            if (!"PENDING".equals(status)) {
              invalid();
              continue;
            }
            selection.requireCurrent();
            try {
              approvedHere =
                  "APPROVED"
                      .equals(
                          command
                              .wizardApprovals()
                              .decideShellDelegation(
                                  owner.projectId(),
                                  owner.conversationId(),
                                  review.approval(),
                                  true)
                              .status());
            } catch (IllegalStateException conflict) {
              print("承認を保存できませんでした。現在の承認状態を確認してください。");
            }
          }
          case "n" -> {
            if ("PENDING".equals(status) || "APPROVED".equals(status)) break decision;
            invalid();
          }
          case "d" -> {
            selection.requireCurrent();
            printDetails(owner, review);
          }
          case "b" -> {
            edit = true;
            break decision;
          }
          case "r" -> {
            if (!approvedHere || !"APPROVED".equals(status)) {
              invalid();
              continue;
            }
            selection.requireCurrent();
            if (!"APPROVED"
                .equals(
                    command.wizardApprovals().wizardApproval(owner, review.approval()).status()))
              continue;
            submitted = true;
            dispatchResult(
                () -> {
                  selection.requireCurrent();
                  return command.fixedPlans().execute(owner, review.plan());
                },
                () -> stop(owner, review));
            try {
              fixedResult(selection, owner, review);
            } catch (Cancelled
                | org.jline.reader.EndOfFileException
                | org.jline.reader.UserInterruptException cancelled) {
              discard(owner, review);
              throw cancelled;
            }
            return true;
          }
          default -> invalid();
        }
      }
    } finally {
      if (!submitted) closed = discard(owner, review);
    }
    return !edit || !closed;
  }

  private boolean discard(ReadingRun owner, Review review) {
    try {
      var report = command.attempt(owner, review.plan(), Action.SHOW);
      if (canDiscard(report)) report = command.attempt(owner, review.plan(), Action.STOP);
      print("Attempt 状態 " + report.state());
      if ("STOPPED".equals(report.state()) && report.operations().isEmpty()) {
        denyFixed(owner, review);
        return true;
      }
    } catch (RuntimeException failure) {
      printFailure(failure);
    }
    print("状態照会 /subagent attempt show " + review.plan());
    return false;
  }

  private static boolean canDiscard(Report report) {
    return report.operations().isEmpty() && Set.of("PREPARED", "READY").contains(report.state());
  }

  private void denyFixed(ReadingRun owner, Review review) {
    var repository = command.wizardApprovals();
    var approval = repository.wizardApproval(owner, review.approval());
    var live = Set.of("PENDING", "APPROVED", "DELEGATION_PREPARED");
    if (live.contains(approval.status())) {
      try {
        approval =
            repository.decideShellDelegation(
                owner.projectId(), owner.conversationId(), review.approval(), false);
      } catch (IllegalStateException conflict) {
        approval = repository.wizardApproval(owner, review.approval());
        if (live.contains(approval.status())) throw conflict;
      }
    }
    print("承認状態 " + approval.status());
  }

  private boolean stop(ReadingRun owner, Review review) {
    try {
      var report = command.attempt(owner, review.plan(), Action.STOP);
      print("停止要求後の Attempt 状態 " + report.state() + " / Attempt ID " + report.attempt());
      if ("STOPPED".equals(report.state()) && report.operations().isEmpty())
        denyFixed(owner, review);
      return Set.of("STOPPED", "UNKNOWN").contains(report.state());
    } catch (RuntimeException failure) {
      printFailure(failure);
      return false;
    }
  }

  private void fixedResult(SubAgentCommand.WizardOwner selection, ReadingRun owner, Review review) {
    while (true) {
      selection.requireCurrent();
      Report report;
      try {
        report = command.attempt(owner, review.plan(), Action.SHOW);
        print(
            "承認状態 " + command.wizardApprovals().wizardApproval(owner, review.approval()).status());
      } catch (RuntimeException unavailable) {
        printFailure(unavailable);
        print("状態照会 /subagent attempt show " + review.plan());
        return;
      }
      printResult(report);
      boolean stoppable = Set.of("PREPARED", "READY", "ACTIVE").contains(report.state());
      switch (ask(
          "u: 状態を更新 / d: 詳細 / "
              + (stoppable ? "s: 停止を要求 / " : "")
              + (canDiscard(report) ? "c: 取り消す / " : "")
              + "b: 終了 > ")) {
        case "u" -> {}
        case "d" -> {
          selection.requireCurrent();
          printDetails(owner, review);
          print(
              "実行記録 "
                  + report.runtime()
                  + " / リモート停止 "
                  + report.remoteStop()
                  + " / リモート照会 "
                  + report.remoteLookup());
        }
        case "s" -> {
          selection.requireCurrent();
          if (stoppable) stop(owner, review);
          else invalid();
        }
        case "b" -> {
          return;
        }
        default -> invalid();
      }
    }
  }

  private void printDetails(ReadingRun owner, Review review) {
    print("計画 ID / Attempt ID " + review.plan() + " / 承認 ID " + review.approval());
    print(command.fixedPlans().disclosure(owner, review.plan(), null));
  }

  private void dispatchResult(Supplier<?> execution, BooleanSupplier cancel) throws IOException {
    print("実行を要求しました。Esc: 停止を要求");
    var result = new AtomicReference<DelegationCliResult>();
    dispatch.await(
        () -> {
          try {
            result.set(DelegationCliResult.completed(execution.get()));
          } catch (RuntimeException error) {
            result.set(DelegationCliResult.failed(error));
          }
        },
        cancel);
    var envelope = result.get().envelope();
    print(envelope.code() + " / " + envelope.message());
    if (envelope.data() instanceof Result local) {
      print("Run 状態 " + local.state() + " / Run ID " + local.runId());
      print("観測モデル " + local.observedModel() + " / 結果状態 " + local.resultStatus());
      print(local.output());
    } else if (envelope.data() instanceof java.util.Map<?, ?> fixed
        && fixed.containsKey("summary")) {
      print("実行状態 " + fixed.get("state"));
      print(fixed.get("summary"));
    } else if (!java.util.Map.of().equals(envelope.data())) {
      print(envelope.data());
    }
    envelope.actions().forEach(this::print);
  }

  private void printResult(Report report) {
    print("Attempt 状態 " + report.state());
    if ("UNKNOWN".equals(report.state())) print("発行・結果・請求の確定には追加確認が必要です。");
    for (var operation : report.operations()) {
      print(
          "操作 "
              + operation.ordinal()
              + " / 終了 "
              + operation.terminal()
              + " / 結果採用 "
              + operation.adopted()
              + " / トークン "
              + (operation.observedTokens() == null ? "未確認" : operation.observedTokens()));
      if (operation.summary() != null) print(operation.summary());
    }
  }

  private void addSource(Draft draft) {
    if (draft.sources.size() == 16) {
      print("固定資料は 16 件までです。");
      return;
    }
    String path = raw("プロジェクト相対パス（/back: 戻る / /cancel: 取り消す）> ").strip();
    if ("/back".equals(path)) return;
    try {
      var relative = Path.of(path);
      if (path.isEmpty()
          || path.contains(":")
          || relative.getRoot() != null
          || path.startsWith("\\")) throw new IllegalArgumentException();
      for (Path part : relative) {
        if (part.toString().startsWith(".")) throw new IllegalArgumentException();
      }
      String normalized = relative.toString().replace('\\', '/');
      if (draft.sources.contains(normalized)) print("その資料は追加済みです。");
      else draft.sources.add(normalized);
    } catch (IllegalArgumentException invalid) {
      print("プロジェクト内の相対パスを入力してください。");
    }
  }

  private void removeSource(Draft draft) {
    var choices = draft.sources.stream().map(path -> new Choice<>(path, path, null)).toList();
    var selected = choose("削除する資料", choices);
    if (selected != null) draft.sources.remove(selected);
  }

  private void expected(Draft draft) {
    String value = block("完全一致の結果条件 JSON（空欄で削除）", 16_384);
    if (value == null) return;
    if (value.isBlank()) {
      draft.expected = null;
      return;
    }
    try {
      draft.expected = ExpectedOutputConditions.validate(value, null).toString();
    } catch (IllegalArgumentException invalid) {
      print("完全一致の結果条件を空でない JSON オブジェクトで入力してください。");
    }
  }

  private String block(String label, int limit) {
    print(label + "。単独の . で完了、/back で戻る、/cancel で取り消す。");
    var lines = new StringBuilder();
    boolean first = true;
    while (true) {
      String line = raw("> ");
      if (".".equals(line)) return lines.toString();
      if ("/back".equals(line)) return null;
      if (lines.length() + line.length() + (first ? 0 : 1) > limit) {
        print("入力は " + limit + " 文字までです。入力し直してください。");
        return null;
      }
      if (!first) lines.append('\n');
      lines.append("..".equals(line) ? "." : line);
      first = false;
    }
  }

  private <T> T choose(String label, List<Choice<T>> choices) {
    print(label);
    for (int i = 0; i < choices.size(); i++) {
      var choice = choices.get(i);
      print(
          (i + 1)
              + " "
              + choice.label()
              + (choice.unavailable() == null ? "" : "（選択不可 " + choice.unavailable() + "）"));
    }
    if (choices.stream().noneMatch(choice -> choice.unavailable() == null))
      print("利用可能な候補がありません。b で戻れます。");
    while (true) {
      String answer = ask("番号 / b: 戻る / c: 取り消す > ");
      if ("b".equals(answer)) return null;
      try {
        int index = Integer.parseInt(answer);
        if (index >= 1 && index <= choices.size()) {
          var choice = choices.get(index - 1);
          if (choice.unavailable() == null) return choice.value();
          print(choice.unavailable());
          continue;
        }
      } catch (NumberFormatException invalid) {
        // Menu navigation requires an explicit available choice.
      }
      invalid();
    }
  }

  private String raw(String prompt) {
    String answer = input.apply(prompt);
    if (answer == null) throw new org.jline.reader.EndOfFileException();
    if ("/cancel".equals(answer)) throw new Cancelled();
    return answer;
  }

  private String ask(String prompt) {
    String answer = raw(prompt).strip();
    if ("c".equals(answer)) throw new Cancelled();
    return answer;
  }

  private void invalid() {
    print("表示された操作を入力してください。");
  }

  private void printFailure(RuntimeException failure) {
    print(reason(failure));
  }

  private String reason(RuntimeException failure) {
    var problem = DelegationProblem.find(failure);
    if (problem != null) {
      return switch (problem.code()) {
        case WIZARD_STANDING_GRANT ->
            "WIZARD_STANDING_GRANT / 常設 Grant が適用されます。/subagent grant list と既存の plan・run --plan 手順を使用してください。";
        case WIZARD_ADDITIONAL_DISCLOSURE ->
            "WIZARD_ADDITIONAL_DISCLOSURE / 資料の追加開示には別承認が必要です。既存の plan・run --plan と attempt disclosure 手順を使用してください。";
        case PROFILE_REVOKED, EXECUTION_OWNER_DENIED ->
            problem.code() + " / 設定または Project・Session を確認し、ウィザードを開き直してください。";
        case MANUAL_SHELL_OWNER_REQUIRED ->
            problem.code() + " / Shell で Project と Session を選択してください。";
        case INVALID_INPUT, INVALID_TASK -> problem.code() + " / タスク、固定資料のパスと許可範囲、結果条件を確認してください。";
        default ->
            problem.code()
                + (problem.reason() == null ? "" : " / " + problem.reason())
                + " / 設定は /subagent backend status <profile> で確認できます。";
      };
    }
    var cause =
        failure instanceof dev.mikoto2000.rei.chatgpt.ChatGptException problemCode
            ? problemCode.code().name()
            : Code.INTERNAL_ERROR.name();
    return cause + " / /subagent backend status <profile> で確認してください。";
  }

  private void print(Object value) {
    output.println(
        CredentialMask.redact(String.valueOf(value)).replaceAll("[\\p{Cc}\\p{Cf}&&[^\n\t]]", ""));
    output.flush();
  }

  private static final class Cancelled extends RuntimeException {}
}
