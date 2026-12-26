"""Compile disposable observers without editing product sources or their class directories."""
from pathlib import Path
import re

MAIN = Path("src/main/java/dev/mikoto2000/rei")
TEST = Path("src/test/java/dev/mikoto2000/rei")
TRACE = "dev.mikoto2000.rei.perf709.Trace709"


def once(source, original, replacement):
    if source.count(original) != 1:
        raise ValueError(f"Expected one instrumentation anchor: {original}")
    return source.replace(original, replacement, 1)


def method(source, signature, change):
    matches = list(re.finditer(r"^  " + signature + r"[^\{]*\{\n(.*?)^  }", source, re.M | re.S))
    if len(matches) != 1:
        raise ValueError(f"Expected one method: {signature}")
    start, end = matches[0].span(1)
    return source[:start] + change(source[start:end]) + source[end:]


def scope(phase, body, init="", name="perf709Span"):
    return (f'    try (var {name} = {TRACE}.enter({phase})) {{\n'
            + (f'      {name}.{init};\n' if init else '') + body + '    }\n')


def instrument(path):
    source = path.read_text(encoding="utf-8")
    rules = {
        "ReviewService": [
            (r"Map<String, Object> status\(", "service.status", "revision(rev)"),
            (r"private List<Source> material\(", "material", "revision(e.job().rev())"),
            (r"private List<Finding> preceding\(", "preceding", "revision(j.rev())"),
            (r"private Document read\(", "review.read", "revision(e.job().rev())"),
            (r"private static Report confirmed\(", "finding.confirmed", ""),
            (r"private Version version\(", "finding.index", ""),
            (r"private static String receipt\(", "receipt.hash", ""),
            (r"private Entry evaluation\(", "evaluation.verify", "revision(parent.job().rev())"),
            (r"private Document dependency\(", "dependency", ""),
            (r"private static String task\(", "plan.task", ""),
            (r"Map<String, Object> stop\(", "stop.service", "revision(rev)"),
            (r"private void close\(", "stop.close", ""),
        ],
        "ReviewHistory": [
            (r"int head\(", "c.head", ""),
            (r"Entry raw\(", "c.raw", "revision(rev)"),
            (r"void verify\(", "c.verify", "revision(entry.job().rev())"),
            (r"Entry latest\(", "c.latest", ""),
            (r"Entry save\(", "c.save", ""),
            (r"ReviewEvidence.Result inspect\(", "c.parentAndEvidence", ""),
        ],
        "ReviewReport": [
            (r"static Report parse\(", "report.parse", "revision(revision)"),
            (r"static java.util.Map<String, String> references\(", "report.references", ""),
        ],
        "FindingIdentity": [(r"static List<Finding> match\(", "finding.match", "revision(revision)")],
        "PlanClient": [(r"private PlanSseAssembler.Result inferEncoded\(", "http.infer", "bytes(body.length)")],
        "ReviewEvidence": [(r"private static Result read\(", "s.evidence", "")],
        "ProtectedDelegationSnapshots": [(r"static byte\[\] load\(", "s.protectedRead", "")],
        "StorageDatabase": [
            (r"private Connection open\(", "s.connection", ""),
            (r"public <T> T read\(", "s.read", ""),
        ],
        "ParentBoot": [
            (r"public void reviewWitness\(", "independent.reviewWitness", ""),
            (r"void checkFile\(", "independent.checkFile", ""),
            (r"private void witness\(", "independent.parentWitness", ""),
            (r"private void deliver\(", "stop.notify", ""),
        ],
    }
    for pattern, phase, init in rules[path.stem]:
        source = method(source, pattern, lambda body: scope(f'"{phase}"', body, init))

    if path.stem == "ProtectedDelegationSnapshots":
        source = method(source, r"static byte\[\] load\(", lambda body: once(
            body, "        return bytes;", "        perf709Span.bytes(bytes.length);\n        return bytes;"))
    if path.stem == "ReviewService":
        # This synchronous comparison checks the receipt after the separate evaluator traversal.
        source = once(source, "        current(\n            Objects.equals(evaluated, e.evaluation()) && receipt(e, evaluated).equals(e.receipt()));",
                      scope('"receipt.verify"', "        current(\n            Objects.equals(evaluated, e.evaluation()) && receipt(e, evaluated).equals(e.receipt()));\n",
                            name="perf709Receipt").rstrip())
        anchor = '    return instruction + "\\n" + j.purpose() + " " + json(j.spec()) + " " + json(j.from());'
        source = once(source, anchor, anchor.replace("return", "String perf709Task =", 1)
                      + "\n    perf709Span.bytes(perf709Task.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);"
                      + "\n    return perf709Task;")
    if path.stem == "ReviewHistory":
        source = once(source, "    return boot.reviewFence(() ->\n        tx.execute(status ->",
                      f'    return boot.reviewFence(() -> {{\n      try (var perf709Tx = {TRACE}.enter("c.transaction")) {{\n        return tx.execute(status ->')
        source = once(source, "                    })));", "                    }));\n      }\n    });")
    if path.stem == "ParentBoot":
        for pattern, name in [(r"private <T> T installationFence\(", "installation"),
                              (r"<T> T guard\(", "rootGuard"), (r"void stop\(Key", "stop")]:
            source = method(source, pattern, lambda body: lock(body, "mutex", name))
        for statement, label in [
                ('record(name(k) + ".pending", request);', "pending"),
                ('require(origin.closed(k.root(), request));', "originClosed"),
                ('record(name(k) + ".done", request);', "done")]:
            source = method(source, r"void stop\(Key", lambda body: once(
                body, f"        {statement}", scope(f'"stop.{label}"', f"        {statement}\n").rstrip()))
        source = method(source, r"void stop\(Key", lambda body: once(
            body, '        long revision = origin.intent(k, request);',
            '        long revision;\n' + scope('"stop.intent"', '        revision = origin.intent(k, request);\n').rstrip()))
        source = method(source, r"void stop\(Key", lambda body: once(
            body, '        origin.confirm(k, request);',
            scope('"stop.confirm"', '        origin.confirm(k, request);\n').rstrip()))
    if path.stem == "StorageDatabase":
        source = method(source, r"<T> T transactionGuarded\(", lambda body: lock(body, "state", "s.transaction"))
        for statement, phase in [("setAutoCommit(false)", "begin"), ("commit()", "commit"), ("rollback()", "rollback")]:
            source = method(source, r"<T> T transactionGuarded\(", lambda body: once(
                body, f"connection.{statement};", scope(f'"s.{phase}"', f"connection.{statement};\n").strip()))
    return source


def lock(body, monitor, name):
    anchor = f"    synchronized ({monitor}) {{"
    body = once(body, anchor, f'    var perf709Wait = {TRACE}.enter("{name}.wait");\n'
                f'{anchor}\n      perf709Wait.close();\n'
                f'      try (var perf709Hold = {TRACE}.enter("{name}.hold")) {{')
    if body.count("\n    }\n") < 1:
        raise ValueError(f"Missing lock end for {name}")
    start = body.index("\n    }\n", body.index("var perf709Hold"))
    return body[:start] + "\n      }" + body[start:]


def write(path, work, content):
    output = work / path.name
    output.write_text(content, encoding="utf-8")
    return output


def fixture_sources(repo, work):
    fixture = repo / TEST / "fixedreview/ReviewFixture.java"
    plan = repo / TEST / "subagent/delegation/PlanShellExecutionTest.java"
    adapter = """  void run709(java.nio.file.Path lab, dev.mikoto2000.rei.fixedreview.ReviewFixture fixture)
      throws Exception {
    root = lab;
    reviewFixture = fixture;
    scenario(false, false, false, null, null, false);
  }

"""
    anchor = "  private dev.mikoto2000.rei.fixedreview.ReviewFixture reviewFixture;\n"
    return [write(fixture, work, once(fixture.read_text(encoding="utf-8"),
                                    "public final class ReviewFixture", "public class ReviewFixture")),
            write(plan, work, once(plan.read_text(encoding="utf-8"), anchor, anchor + "\n" + adapter))]


def observer_sources(repo, work):
    paths = [MAIN / "fixedreview" / f"{name}.java" for name in
             ("ReviewService", "ReviewHistory", "ReviewReport", "FindingIdentity")]
    paths += [MAIN / "storage" / f"{name}.java" for name in
              ("ReviewEvidence", "ProtectedDelegationSnapshots", "StorageDatabase", "ParentBoot")]
    paths.append(MAIN / "chatgpt/PlanClient.java")
    return [write(path, work, instrument(repo / path)) for path in paths]
