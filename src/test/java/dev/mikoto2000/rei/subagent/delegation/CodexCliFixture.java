package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.chatgpt.PlanClient;
import dev.mikoto2000.rei.copilot.CopilotInstallation;
import dev.mikoto2000.rei.delegationplan.CodexCliAdmission;
import dev.mikoto2000.rei.delegationplan.CodexCliInstallations;
import dev.mikoto2000.rei.delegationplan.PlanShellExecution;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.json.JsonMapper;

/**
 * No network or real credentials. The native fixture consumes precisely the shipped exec argv and
 * stdin.
 */
public final class CodexCliFixture {
  private CodexCliFixture() {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  // Return from the real approval transaction and deny that same receipt before the writer starts.
  static dev.mikoto2000.rei.core.policy.ToolApprovalRepository revokeBeforeInput(
      javax.sql.DataSource db, java.time.Clock clock, Path root) {
    return new dev.mikoto2000.rei.core.policy.ToolApprovalRepository(db, clock) {
      @Override
      public void withPreparedFence(
          dev.mikoto2000.rei.tooldelivery.ReadingRun owner,
          Binding binding,
          String approval,
          Runnable start) {
        super.withPreparedFence(owner, binding, approval, start);
        org.awaitility.Awaitility.await()
            .atMost(java.time.Duration.ofSeconds(5))
            .until(() -> Files.exists(root.resolve("issued")));
        org.assertj.core.api.Assertions.assertThat(
                new org.springframework.jdbc.core.JdbcTemplate(db)
                    .update(
                        "UPDATE tool_approvals SET status='DENIED' WHERE id=? AND status='DELEGATION_PREPARED'",
                        approval))
            .isOne();
      }
    };
  }

  static void install(
      PlanShellExecution shell,
      Path root,
      String mode,
      PlanClient.AccountBinding account,
      String review)
      throws Exception {
    var registered = provision(root, mode, account.registration(), account.billingScope(), review);
    CodexCliAdmission isolated =
        candidate -> {
          if (!registered.equals(candidate))
            throw new IllegalArgumentException("Different fixture deployment");
        };
    shell.configureCodexCli(
        new CodexCliInstallations(List.of(registered)),
        mode.equals("cli-unverified") ? Optional.empty() : Optional.of(isolated));
  }

  public static CodexCliInstallations.Installation provision(
      Path root, String mode, String registration, String scope, String review) throws Exception {
    Path install = Files.createDirectory(root.resolve("install"));
    boolean windows = System.getProperty("os.name").startsWith("Windows");
    Path binary = install.resolve(windows ? "codex.exe" : "codex");
    var lines = new java.util.ArrayList<String>();
    lines.add(
        "{\"type\":\"thread.started\",\"thread_id\":\"00000000-1234-1234-1234-123456789abc\"}");
    lines.add("{\"type\":\"turn.started\"}");
    String kind = mode.equals("cli-tool") ? "command_execution" : "agent_message";
    lines.add(
        JSON.writeValueAsString(
            Map.of(
                "type",
                "item.completed",
                "item",
                Map.of("id", "item_0", "type", kind, "text", review))));
    String end =
        JSON.writeValueAsString(
            Map.of(
                "type",
                "turn.completed",
                "usage",
                Map.of(
                    "input_tokens",
                    mode.equals("cli-no-usage") ? 0 : 5,
                    "output_tokens",
                    mode.equals("cli-no-usage") ? 0 : 2,
                    "cached_input_tokens",
                    0,
                    "reasoning_output_tokens",
                    0)));
    if (!mode.equals("cli-incomplete")) lines.add(end);
    if (mode.equals("cli-duplicate")) lines.add(end);
    if (mode.equals("cli-extra")) lines.add("{\"type\":\"turn.started\"}");
    if (mode.equals("cli-broken")) lines.add("{");
    if (mode.equals("cli-limit")) lines.add("x".repeat(300000));
    Files.writeString(install.resolve("events"), String.join("\n", lines) + "\n");
    String version = mode.equals("cli-version") ? "0.0.0" : CodexCliInstallations.VERSION;
    String args =
        "-a never exec --ephemeral --skip-git-repo-check --ignore-rules --json --model allowed -";
    if (windows) {
      Path src = root.resolve("Peer.cs");
      Files.writeString(
          src,
          """
          using System;
          using System.IO;
          class Peer {
            static bool WaitForMarker(string root, string name, int timeout) {
              var ready=new System.Threading.Tasks.TaskCompletionSource<bool>();
              using(var watcher=new FileSystemWatcher(root,name)) {
                watcher.Created += (sender,eventArgs) => ready.TrySetResult(true);
                watcher.EnableRaisingEvents=true;
                return File.Exists(Path.Combine(root,name)) || ready.Task.Wait(timeout);
              }
            }
            static int Main(string[] argv) {
              if (String.Join(" ",argv)=="--version") {if(File.Exists("approved-input") || Environment.GetEnvironmentVariable("REI_PLAN_ACCESS_TOKEN")!=null) return 11; Console.WriteLine("codex-cli VERSION");return 0;}
              string install=AppDomain.CurrentDomain.BaseDirectory;
              string root=Path.GetDirectoryName(install.TrimEnd(Path.DirectorySeparatorChar));
              if ("MODE"=="cli-inherited" && argv.Length==1 && argv[0]=="hold") {
                File.WriteAllText(Path.Combine(root,"holder"),"ready");
                if(!WaitForMarker(root,"release",15000)) return 16;
                File.WriteAllText(Path.Combine(root,"finished"),"done"); return 0;
              }
              string home=Environment.GetEnvironmentVariable("CODEX_HOME");
              File.AppendAllText(Path.Combine(root,"issued"),home+Environment.NewLine);
              if ("MODE"=="cli-revoke-before-input") {
                if(Console.OpenStandardInput().ReadByte()>=0) File.WriteAllText(Path.Combine(root,"read-input"),"received");
                return 0;
              }
              if ("MODE"=="cli-closed-input") {Console.Write(File.ReadAllText(Path.Combine(install,"events"))); return 0;}
              if ("MODE"=="cli-inherited") {
                if(Console.OpenStandardInput().ReadByte()<0) return 14;
                File.WriteAllText(Path.Combine(root,"root-pid"),System.Diagnostics.Process.GetCurrentProcess().Id.ToString());
                if(!WaitForMarker(root,"fork",10000)) return 16;
                var info=new System.Diagnostics.ProcessStartInfo(Path.Combine(install,"codex.exe"),"hold");
                info.UseShellExecute=false;
                using(var holder=System.Diagnostics.Process.Start(info)) { }
                return 0;
              }
              if ("MODE"=="cli-hash") {
                using(var hash=System.Security.Cryptography.SHA256.Create())
                  File.WriteAllText(Path.Combine(root,"digest"),BitConverter.ToString(hash.ComputeHash(Console.OpenStandardInput())).Replace("-","").ToLowerInvariant());
                Console.Write(File.ReadAllText(Path.Combine(install,"events"))); return 0;
              }
              if ("MODE".StartsWith("cli-pressure-")) {
                if ("MODE"!="cli-pressure-unread" && Console.OpenStandardInput().ReadByte()<0) return 14;
                Console.Write(File.ReadAllText(Path.Combine(install,"events"))); Console.Out.Flush();
                // Keep the input pipe open without consuming more. The owner must stop this process.
                new System.Threading.ManualResetEvent(false).WaitOne(15000);
                return 15;
              }
              string input=Console.In.ReadToEnd();
              if (String.Join(" ",argv)!="ARGS" || !input.Contains("original") || input.Contains("replacement")
                  || !input.Contains("Review sources") || Path.GetDirectoryName(Environment.CurrentDirectory)!=home
                  || String.IsNullOrEmpty(Environment.GetEnvironmentVariable("REI_PLAN_ACCESS_TOKEN"))
                  || Environment.GetEnvironmentVariable("OPENAI_API_KEY")!=null) return 13;
              if ("MODE"=="cli-stderr") Console.Error.Write(new String('x',300000));
              Console.Write(File.ReadAllText(Path.Combine(install,"events"))); Console.Out.Flush();
              if ("MODE"=="cli-stop" || "MODE"=="cli-revoke" || "MODE"=="cli-expiry") WaitForMarker(root,"release",10000);
              return "MODE"=="cli-nonzero"?9:0;
            }
          }
          """
              .replace("VERSION", version)
              .replace("ARGS", args)
              .replace("MODE", mode));
      var csc =
          Path.of(
              System.getenv("SystemRoot"), "Microsoft.NET", "Framework64", "v4.0.30319", "csc.exe");
      // Redirected GUI-subsystem fixtures use the Java pipes directly on Windows. A console
      // subsystem can add a conhost child before the test-controlled child is created.
      var compiler =
          new ProcessBuilder(
                  csc.toString(), "/nologo", "/target:winexe", "/out:" + binary, src.toString())
              .redirectErrorStream(true)
              .redirectOutput(root.resolve("compile.log").toFile())
              .start();
      try {
        if (!compiler.waitFor(15, TimeUnit.SECONDS) || compiler.exitValue() != 0)
          throw new AssertionError("Fixture compilation failed");
      } finally {
        if (compiler.isAlive()) compiler.destroyForcibly();
      }
    } else {
      Files.writeString(
          binary,
          """
          #!/usr/bin/python3 -I
          import os,sys,pathlib,select
          install=pathlib.Path(__file__).resolve().parent
          if sys.argv[1:]==['--version']:
              if pathlib.Path('approved-input').exists() or os.getenv('REI_PLAN_ACCESS_TOKEN'): sys.exit(11)
              print('codex-cli VERSION')
              sys.exit(0)
          if 'MODE'=='cli-inherited' and sys.argv[1:]==['hold']:
              import time
              (install.parent/'holder').touch()
              until=time.monotonic()+15
              while not (install.parent/'release').exists() and time.monotonic()<until: select.select([],[],[],0.02)
              if not (install.parent/'release').exists(): sys.exit(16)
              (install.parent/'finished').touch(); sys.exit(0)
          home=os.environ['CODEX_HOME']
          with (install.parent/'issued').open('a') as out: print(home,file=out)
          if 'MODE'=='cli-revoke-before-input':
              if os.read(0,1): (install.parent/'read-input').touch()
              sys.exit(0)
          if 'MODE'=='cli-closed-input':
              sys.stdout.buffer.write((install/'events').read_bytes()); sys.exit(0)
          if 'MODE'=='cli-inherited':
              import subprocess,time
              if not os.read(0,1): sys.exit(14)
              (install.parent/'root-pid').write_text(str(os.getpid()))
              until=time.monotonic()+10
              while not (install.parent/'fork').exists() and time.monotonic()<until: select.select([],[],[],0.02)
              if not (install.parent/'fork').exists(): sys.exit(16)
              subprocess.Popen([sys.executable,'-I',__file__,'hold'],stdin=sys.stdin,stdout=sys.stdout,stderr=sys.stderr)
              sys.exit(0)
          if 'MODE'=='cli-hash':
              import hashlib
              (install.parent/'digest').write_text(hashlib.sha256(sys.stdin.buffer.read()).hexdigest())
              sys.stdout.buffer.write((install/'events').read_bytes()); sys.exit(0)
          if 'MODE'.startswith('cli-pressure-'):
              if 'MODE'!='cli-pressure-unread' and not os.read(0,1): sys.exit(14)
              sys.stdout.buffer.write((install/'events').read_bytes()); sys.stdout.flush()
              select.select([],[],[],15); sys.exit(15)
          data=sys.stdin.read()
          if (' '.join(sys.argv[1:])!='ARGS' or 'original' not in data or 'replacement' in data
              or 'Review sources' not in data or pathlib.Path.cwd().parent!=pathlib.Path(home)
              or not os.getenv('REI_PLAN_ACCESS_TOKEN') or os.getenv('OPENAI_API_KEY')): sys.exit(13)
          if 'MODE'=='cli-stderr': sys.stderr.write('x'*300000);sys.stderr.flush()
          sys.stdout.buffer.write((install/'events').read_bytes()); sys.stdout.flush()
          if 'MODE' in ['cli-stop','cli-revoke','cli-expiry']: select.select([],[],[],10)
          sys.exit(9 if 'MODE'=='cli-nonzero' else 0)
          """
              .replace("VERSION", version)
              .replace("ARGS", args)
              .replace("MODE", mode));
      Files.setPosixFilePermissions(
          binary, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
    }
    return new CodexCliInstallations.Installation(
        "fixture",
        "fixture-install",
        install,
        CopilotInstallation.treeDigest(install),
        HexFormat.of()
            .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(binary))),
        CopilotInstallation.platform(),
        CodexCliInstallations.VERSION,
        "default",
        registration,
        scope,
        "fixture-plan",
        "allowed");
  }
}
