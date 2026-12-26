"""Generate measurement-only sources with the existing #735 anchors and local DAG hooks."""

import re
from pathlib import Path

TRACE = "dev.mikoto2000.rei.perf699.DagTrace"


def statement(source, start, end, phase, node=None):
    assert source.count(start) == 1, start
    begin = source.index(start)
    finish = source.index(end, begin) + len(end)
    indent = re.match(r" *", start)[0]
    args = f'"{phase}"' + (f", {node}" if node else "")
    body = "".join("  " + line if line.strip() else line
                   for line in source[begin:finish].splitlines(keepends=True))
    variable = "perf_" + phase.replace(".", "_")
    return (source[:begin] + f"{indent}try (var {variable} = {TRACE}.span({args})) {{\n"
            + body + f"\n{indent}}}" + source[finish:])


def invoke(source, start, end, phase, kind="var", name=None):
    """Keep the declared result in its original scope."""
    assert source.count(start) == 1, start
    begin = source.index(start)
    finish = source.index(end, begin) + len(end)
    indent = re.match(r" *", start)[0]
    if name is None:
        return statement(source, start, end, phase)
    prefix = f"{indent}{kind} {name}"
    equals = source.index("=", begin)
    body = source[equals + 1:finish]
    return (source[:begin] + prefix + ";\n"
            + f'{indent}try (var perf = {TRACE}.span("{phase}")) {{\n'
            + f"{indent}  {name} =" + body.replace("\n", "\n  ")
            + f"\n{indent}}}" + source[finish:])


def method(source, signature, phase):
    """Wrap a method with an ordinary two-space method-closing brace."""
    assert source.count(signature) == 1, signature
    start = source.index("{\n", source.index(signature)) + 2
    end = source.index("\n  }", start)
    body = "".join("  " + line if line.strip() else line
                   for line in source[start:end].splitlines(keepends=True))
    return (source[:start] + f'    try (var perf = {TRACE}.span("{phase}")) {{\n'
            + body + "\n    }" + source[end:])


def dag(source, replace):
    source = method(source, "  public DagDelegation select(", "graph.select")
    source = method(source, "  public Outcome get(AgentRunContext", "graph.get")
    source = invoke(source, "    var graph =\n        repository.atomic(", "        });",
                    "graph.issue", "DurableSubAgentRepository.Checkpoint", "graph")
    source = statement(source, "    repository.claim(owner, saved.id()", ";", "graph.claim")
    source = replace(source, "          if (ready.isEmpty()) break;",
                     f"          if (ready.isEmpty()) break;\n          {TRACE}.ready(wave, ready);")
    source = replace(source, "        var nodes = results(owner, plan, true);",
                     f'        try (var perf = {TRACE}.span("graph.aggregate")) {{\n'
                     "        var nodes = results(owner, plan, true);")
    source = replace(source, "        else dispatch.aggregate(outcome, complete);",
                     "        else dispatch.aggregate(outcome, complete);\n        }")
    return source


def dispatch(source, replace):
    source = method(source, "  void open(SavedPlan", "root.open")
    source = method(source, "  public void stop()", "graph.stop")
    source = statement(source, "      memory.atomic(() -> {\n        for (var request : requests)",
                       "        return null;\n      });", "M.wave.claim")
    # The wave wrapper changes indentation by two.
    source = statement(source, "            memory.claimGraphRow(owner, row.id(), row.revision(), commands.receipt(i));",
                       ";", "node.claim.update", "request.id()")
    source = statement(source, '              memory.complete(row.id(), row.run(), "COMPLETED", json(receipt));',
                       ";", "M.receipt", "id")
    return source


def worker(source, replace):
    source = replace(source, "        var future =\n            new FutureTask<Item>(() -> {",
                     f"        var queued = {TRACE}.queued();\n"
                     "        var future =\n            new FutureTask<Item>(() -> {\n"
                     f"              try (var traceWorker = {TRACE}.worker(request.id(), queued)) {{")
    return replace(source, "                return new Item(request.id(), request.agent(), state, result, receipt);\n              }",
                   "                return new Item(request.id(), request.agent(), state, result, receipt);\n"
                   "              }\n              }")


def runner(source, replace):
    source = replace(source, """    var claimed =
        checkpoint == null
            ? null
            : durable.claim(parent, checkpoint.id(), checkpoint.revision(), runId);""",
                     f"""    DurableSubAgentRepository.Checkpoint claimed;
    try (var perf = {TRACE}.span("node.claim")) {{
      claimed = checkpoint == null ? null : durable.claim(parent, checkpoint.id(), checkpoint.revision(), runId);
    }}""")
    return statement(source, "          durable.complete(\n              claimed.id(),",
                     "              result.output());", "M.result")


def boot(source, replace):
    anchor = """    require(!inside());
    synchronized (mutex) {
      java.util.Objects.requireNonNull(authority, "Parent authority");"""
    source = replace(source, anchor, f"""    require(!inside());
    boolean measured = {TRACE}.inner();
    long requested = measured ? {TRACE}.start() : 0;
    synchronized (mutex) {{
      long acquired = measured ? {TRACE}.start() : 0;
      try {{
      java.util.Objects.requireNonNull(authority, "Parent authority");""")
    source = replace(source, "      checked = key;\n      checkedAuthority = authority;",
                     f'      if (measured) {TRACE}.record("root.guard.verify", acquired, {TRACE}.start());\n'
                     "      checked = key;\n      checkedAuthority = authority;")
    source = replace(source, """        checkedAuthority = null;
      }
    }
  }""", f"""        checkedAuthority = null;
      }}
      }} finally {{
        if (measured) {{
          long released = {TRACE}.start();
          {TRACE}.record("root.guard.wait", requested, acquired);
          {TRACE}.record("root.guard.hold", acquired, released);
        }}
      }}
    }}
  }}""")
    source = method(source, "  void verify() {", "root.installation.verify")
    source = method(source, "  void stop(Key k)", "root.stop")
    return witness(source, "witness.parent")


def witness(source, phase):
    # All current call sites have a single path argument, including directory.resolve(...).
    expression = r"Files\.readString\(((?:[^()]|\((?:[^()]|\([^()]*\))*\))+)\)"
    source, count = re.subn(expression, lambda match:
                           f'{TRACE}.readWitness({match[1]}, "{phase}")', source)
    if not count or "Files.readString(" in source:
        raise ValueError(f"Unmatched {phase} source")
    return source


def activation(source, replace):
    source = invoke(source, "    var ref =\n        snapshots.save(", "value.getBytes(StandardCharsets.UTF_8));",
                    "S.response.save", "ProtectedDelegationSnapshots.Ref", "ref")
    source = statement(source, "    write(c -> {\n      available(slot);\n      require(",
                       "      return null;\n    });", "S.response.version")
    source = statement(source, "      writeHeld(c -> {\n        checkProjection(c, slot.receipt());\n        require(",
                       "        return null;\n      });", "S.adopt")
    return method(source, "  public void seal(String memoryDigest)", "root.seal")


def generate(worktree, destination, common):
    replace = common.replace_once
    transforms = {
        "storage/StorageDatabase": lambda s: replace(
            common.wrap_method(s, "  <T> T transactionGuarded(", "  /**", common.instrument_writer),
            'DriverManager.getConnection(\n            "jdbc:sqlite:" + file.toUri()',
            'dev.mikoto2000.rei.perf699.DagJdbc.open(\n            "jdbc:sqlite:" + file.toUri()'),
        "storage/GrantBook": common.instrument_grants,
        "storage/SqliteDelegationLedger": common.instrument_exposure,
        "storage/PlanRouteWitness": lambda s: witness(common.instrument_witness(s), "witness.grant"),
        "storage/ParentBoot": lambda s: boot(s, replace),
        "storage/ParentActivation": lambda s: activation(s, replace),
        "checkpoint/CheckpointParentOrigin": lambda s: method(method(s,
            "  public boolean claim(Key", "C.slot.claim"), "  public void response(Key", "C.receipt"),
        "subagent/SubAgentDagService": lambda s: dag(s, replace),
        "subagent/DagDelegation": lambda s: dispatch(s, replace),
        "subagent/ParallelSubAgentDelegator": lambda s: worker(s, replace),
        "subagent/SubAgentRunner": lambda s: runner(s, replace),
    }
    root = worktree / "src/main/java/dev/mikoto2000/rei"
    for filename, patch in transforms.items():
        source = (root / (filename + ".java")).read_text(encoding="utf-8")
        (destination / (Path(filename).name + ".java")).write_text(patch(source), encoding="utf-8")
    # Share the fixture methods before the parentless benchmark's own measurement code.
    common_fixture = (worktree / "scripts/perf735/ManagedClaim735.java").read_text(encoding="utf-8")
    end = common_fixture.index("  private static Fixture seed(")
    (destination / "ManagedClaim735.java").write_text(common_fixture[:end] + "}\n", encoding="utf-8")
