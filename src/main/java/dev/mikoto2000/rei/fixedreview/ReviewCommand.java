package dev.mikoto2000.rei.fixedreview;

import static dev.mikoto2000.rei.fixedreview.Review.check;

import dev.mikoto2000.rei.subagent.DelegationCliResult;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import dev.mikoto2000.rei.tooldelivery.ReadingRun;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import picocli.CommandLine;
import picocli.CommandLine.Option;

/** Manual shell only. The default command has no selected Host. */
@CommandLine.Command(name = "review")
public final class ReviewCommand implements Callable<Integer> {
  private final ReviewService service;
  private final LegacyReviews legacy;
  private final Supplier<ReadingRun> owner;

  public ReviewCommand() {
    this(null, null);
  }

  public ReviewCommand(ReviewService service, Supplier<ReadingRun> owner) {
    this(service, owner, null);
  }

  public ReviewCommand(ReviewService service, Supplier<ReadingRun> owner, LegacyReviews legacy) {
    this.service = service;
    this.owner = owner;
    this.legacy = legacy;
  }

  /** Register on the trusted host's Shell only. Do not publish a production default. */
  public static void install(
      CommandLine shell, ReviewService service, Supplier<ReadingRun> owner, LegacyReviews legacy) {
    shell.addSubcommand("review", new ReviewCommand(service, owner, legacy));
  }

  @CommandLine.Spec private CommandLine.Model.CommandSpec command;

  @CommandLine.Parameters(arity = "0..3")
  private List<String> words = List.of();

  @Option(names = "--source")
  private List<String> sources = new java.util.ArrayList<>();

  @Option(names = "--criterion")
  private List<String> criteria = new java.util.ArrayList<>();

  @Option(names = "--target")
  private String target;

  @Option(names = "--kind")
  private String kind;

  @Option(names = "--evaluate")
  private boolean evaluation;

  @Option(names = "--rev")
  private int revision;

  @Option(names = "--key")
  private String key;

  @Option(names = "--profile")
  private String profile;

  @Option(names = "--plan")
  private String plan;

  @Option(names = "--digest")
  private String digest;

  @Option(names = "--finding")
  private String finding;

  @Option(names = "--proof")
  private String proof;

  @Option(names = "--format")
  private String format = "json";

  @Override
  public Integer call() {
    DelegationCliResult result;
    try {
      result = DelegationCliResult.completed(dispatch());
    } catch (RuntimeException failure) {
      result =
          DelegationCliResult.failed(
              failure instanceof DelegationProblem
                  ? failure
                  : new DelegationProblem(Code.CONFLICT));
    }
    command.commandLine().getOut().println(Review.json(result.envelope()));
    return result.exitCode();
  }

  private Object dispatch() {
    if (service == null) throw new DelegationProblem(Code.CAPABILITY_UNVERIFIED);
    check("json".equals(format) && words.size() >= 2);
    boolean tutorial = words.getFirst().equals("tutorial");
    check(
        tutorial
            ? words.size() == 3 && words.get(1).equals("request") && kind == null
            : words.size() == 2);
    String action = tutorial ? "request" : words.getFirst();
    String id = words.getLast();
    boolean spec = Set.of("request", "rerun").contains(action);
    check(
        spec
            || kind == null
                && target == null
                && sources.isEmpty()
                && criteria.isEmpty()
                && !evaluation);
    check(
        (profile != null) == action.equals("plan")
            && (plan != null) == action.equals("run")
            && (finding != null) == Set.of("propose-fix", "confirm-resolution").contains(action)
            && (proof != null) == action.equals("confirm-resolution")
            && (key != null) == action.equals("rerun")
            && (digest != null)
                == Set.of("accept", "evaluate", "propose-fix", "confirm-resolution")
                    .contains(action)
            && (Set.of("request", "legacy").contains(action)
                ? revision == 0
                : action.equals("status") ? revision >= 0 : revision > 0));
    var selected = owner.get();
    var input =
        spec
            ? new Review.Spec(
                tutorial ? "TUTORIAL" : kind == null ? "DOCUMENT" : kind,
                target,
                sources,
                criteria,
                evaluation)
            : null;
    return switch (action) {
      case "legacy" -> {
        Review.allowed(legacy != null);
        yield service.legacy(selected, id, legacy);
      }
      case "request" -> service.request(selected, id, input);
      case "plan" -> service.plan(selected, id, revision, profile);
      case "run" -> service.run(selected, id, revision, plan);
      case "status" -> service.status(selected, id, revision, true);
      case "confirm-resolution" -> service.confirm(selected, id, revision, digest, finding, proof);
      case "accept" -> service.accept(selected, id, revision, digest);
      case "rerun" -> service.rerun(selected, id, revision, key, input);
      case "propose-fix", "evaluate" ->
          service.follow(selected, id, revision, digest, finding, action.equals("evaluate"));
      case "stop" -> service.stop(selected, id, revision);
      case "reconcile" -> service.project(selected, id, revision);
      default -> throw new DelegationProblem(Code.INVALID_ARGUMENTS);
    };
  }
}
