"""Build peers in target only. The ordinary test classes and application are never edited."""
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, "scripts/rehearsal")
import peer

peer.build()
test = Path("src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java")
original = test.read_text("utf8")
anchor = 'assertThat(status.path("host").path("phase").asString()).isEqualTo("WAITING");'
assert original.count(anchor) == 1
probe = """
                Controls716.waiting(sourceHost.authority(), () -> {
                  var meter = JSON.valueToTree(
                      fixedPlans.budget(stoppingOwner, "usage", id, null, null, null, null));
                  assertThat(meter.path("host").path("phase").asString()).isEqualTo("WAITING");
                  assertThat(meter.path("host").path("writes").asInt()).isZero();
                });"""
overlay = peer.TARGET / test.name
overlay.write_text(original.replace(anchor, anchor + probe), "utf8")
subprocess.run([peer.TOOLS / "javac", peer.cp(43), "-proc:none", "-encoding", "UTF-8",
                "-d", peer.OUT, overlay, *sorted(Path("scripts/perf716").glob("*.java"))], check=True)
