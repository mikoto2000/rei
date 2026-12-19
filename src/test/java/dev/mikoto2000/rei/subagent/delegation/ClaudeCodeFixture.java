package dev.mikoto2000.rei.subagent.delegation;

import dev.mikoto2000.rei.copilot.CopilotInstallation;
import dev.mikoto2000.rei.delegationplan.ClaudeCodeAdmission;
import dev.mikoto2000.rei.delegationplan.ClaudeCodeInstallations;
import dev.mikoto2000.rei.delegationplan.PlanShellExecution;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.json.JsonMapper;

final class ClaudeCodeFixture {
  private ClaudeCodeFixture() {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  static void install(PlanShellExecution shell, Path root, String mode, String review)
      throws Exception {
    Path token =
        Files.writeString(root.resolve("claude-test-key"), "synthetic-claude-key").toRealPath();
    if (Files.getFileAttributeView(token, PosixFileAttributeView.class) != null) {
      Files.setPosixFilePermissions(token, PosixFilePermissions.fromString("rw-------"));
    } else {
      var acl = Files.getFileAttributeView(token, AclFileAttributeView.class);
      var owner = acl.getOwner();
      acl.setAcl(
          List.of(
              AclEntry.newBuilder()
                  .setType(AclEntryType.ALLOW)
                  .setPrincipal(owner)
                  .setPermissions(java.util.EnumSet.allOf(AclEntryPermission.class))
                  .build()));
    }

    Path install = Files.createDirectory(root.resolve("install"));
    boolean windows = System.getProperty("os.name").startsWith("Windows");
    Path binary = install.resolve(windows ? "claude.exe" : "claude");
    String sid = "00000000-1234-1234-1234-123456789abc";
    var events = new ArrayList<String>();
    var init = new LinkedHashMap<String, Object>();
    init.put("type", "system");
    init.put("subtype", "init");
    init.put("apiKeySource", mode.equals("claude-init-auth") ? "oauth" : "ANTHROPIC_API_KEY");
    init.put(
        "claude_code_version",
        mode.equals("claude-init-version") ? "unexpected" : ClaudeCodeInstallations.VERSION);
    init.put("session_id", sid);
    init.put("model", "allowed");
    init.put("tools", List.of());
    init.put("mcp_servers", List.of());
    init.put("skills", List.of());
    init.put("plugins", List.of());
    init.put("permissionMode", "dontAsk");
    events.add(JSON.writeValueAsString(init));
    var message = new LinkedHashMap<String, Object>();
    message.put("id", "msg_fixture");
    message.put("model", mode.equals("claude-model") ? "other" : "allowed");
    message.put(
        "content",
        List.of(Map.of("type", mode.equals("claude-tool") ? "tool_use" : "text", "text", review)));
    if (mode.equals("claude-cost-only") || mode.equals("claude-extra-request"))
      message.put("usage", Map.of("input_tokens", 4, "output_tokens", 3));
    events.add(
        JSON.writeValueAsString(
            Map.of(
                "type",
                "assistant",
                "session_id",
                sid,
                "message",
                message,
                "request_id",
                mode.equals("claude-keyref") ? "req_synthetic-claude-key" : "req_fixture")));
    if (mode.equals("claude-extra-request")) {
      var extra = new LinkedHashMap<>(message);
      extra.put("usage", Map.of("input_tokens", 1, "output_tokens", 1));
      String event =
          JSON.writeValueAsString(
              Map.of(
                  "type",
                  "assistant",
                  "session_id",
                  sid,
                  "message",
                  extra,
                  "request_id",
                  "req_extra"));
      events.add(event);
      events.add(event);
    }
    var end = new LinkedHashMap<String, Object>();
    end.put("type", "result");
    end.put("subtype", mode.equals("claude-error-result") ? "error_during_execution" : "success");
    end.put("session_id", mode.equals("claude-foreign") ? UUID.randomUUID().toString() : sid);
    end.put(
        "uuid",
        mode.equals("claude-bad-result-id")
            ? "synthetic-claude-key"
            : "e6865127-8a66-489d-90dc-c6353a801fd3");
    end.put("is_error", mode.equals("claude-error-result"));
    end.put("permission_denials", List.of());
    end.put("num_turns", mode.equals("claude-extra") ? 2 : 1);
    end.put("result", review);
    if (!mode.equals("claude-no-usage")) {
      end.put(
          "usage",
          Map.of(
              "input_tokens",
              2,
              "output_tokens",
              3,
              "cache_read_input_tokens",
              1,
              "cache_creation_input_tokens",
              1));
      end.put("modelUsage", Map.of("allowed", Map.of("inputTokens", 2, "outputTokens", 3)));
      end.put("total_cost_usd", 0.002);
    }
    if (mode.equals("claude-cost-only") || mode.equals("claude-no-tokens")) end.remove("usage");
    if (mode.equals("claude-extra-iteration")) {
      end.put(
          "usage",
          Map.of(
              "input_tokens",
              4,
              "output_tokens",
              3,
              "iterations",
              List.of(
                  Map.of("type", "message", "model", "allowed", "input_tokens", 2),
                  Map.of("type", "fallback_message", "model", "other", "input_tokens", 5))));
    }
    if (!mode.equals("claude-incomplete")) events.add(JSON.writeValueAsString(end));
    if (mode.equals("claude-duplicate")) events.add(JSON.writeValueAsString(end));
    if (mode.equals("claude-broken")) events.add("{");
    Files.writeString(install.resolve("events"), String.join("\n", events) + "\n");
    String version = mode.equals("claude-version") ? "0.0.1" : ClaudeCodeInstallations.VERSION;
    if (windows) {
      Path src = root.resolve("ClaudePeer.cs");
      Files.writeString(
          src,
          """
          using System;
          using System.IO;
          class ClaudePeer {
            static int Main(string[] a) {
              if(String.Join(" ",a)=="--bare --version") {Console.WriteLine("VERSION (Claude Code)");return 0;}
              string install=AppDomain.CurrentDomain.BaseDirectory;
              string root=Directory.GetParent(install.TrimEnd(Path.DirectorySeparatorChar)).FullName;
              string home=Environment.GetEnvironmentVariable("CLAUDE_CONFIG_DIR");
              File.AppendAllText(Path.Combine(root,"issued"),home+Environment.NewLine);
              if("MODE"=="claude-before") {
                if(Console.OpenStandardInput().ReadByte()>=0) File.WriteAllText(Path.Combine(root,"read-input"),"received");
                return 0;
              }
              bool pressure="MODE".StartsWith("claude-pressure");
              if(!pressure) {
                string input=Console.In.ReadToEnd();
                if(!input.Contains("original") || input.Contains("replacement") || !input.Contains("Review sources")) return 12;
              }
              if (Environment.GetEnvironmentVariable("ANTHROPIC_API_KEY")!="synthetic-claude-key"
                  || Environment.GetEnvironmentVariable("CLAUDE_CODE_OAUTH_TOKEN")!=null
                  || !Array.Exists(a,x=>x=="--restricted") || a[Array.IndexOf(a,"--max-turns")+1]!="1"
                  || Array.IndexOf(a,"--tools")<0 || a[Array.IndexOf(a,"--tools")+1]!=""
                  || a[Array.IndexOf(a,"--model")+1]!="allowed" || !Array.Exists(a,x=>x=="--no-session-persistence")
                  || Directory.GetParent(Environment.CurrentDirectory).FullName!=home) return 13;
              if("MODE"=="claude-stderr") Console.Error.Write(new String('x',300000));
              Console.Write(File.ReadAllText(Path.Combine(install,"events"))); Console.Out.Flush();
              if(pressure) new System.Threading.ManualResetEvent(false).WaitOne(15000);
              return "MODE"=="claude-nonzero"?9:0;
            }
          }
          """
              .replace("VERSION", version)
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
          import os, pathlib, sys, select
          install=pathlib.Path(__file__).parent
          args=sys.argv[1:]
          if args==['--bare','--version']:
              print('VERSION (Claude Code)');sys.exit(0)
          home=os.environ['CLAUDE_CONFIG_DIR']
          with (install.parent/'issued').open('a') as f: print(home,file=f)
          if 'MODE'=='claude-before':
              if os.read(0,1): (install.parent/'read-input').touch()
              sys.exit(0)
          pressure='MODE'.startswith('claude-pressure')
          if not pressure:
              data=sys.stdin.read()
              if 'original' not in data or 'replacement' in data or 'Review sources' not in data: sys.exit(12)
          if (os.getenv('ANTHROPIC_API_KEY')!='synthetic-claude-key' or os.getenv('CLAUDE_CODE_OAUTH_TOKEN')
                  or '--restricted' not in args or args[args.index('--max-turns')+1]!='1'
                  or args[args.index('--tools')+1]!='' or args[args.index('--model')+1]!='allowed'
                  or '--no-session-persistence' not in args or pathlib.Path.cwd().parent!=pathlib.Path(home)): sys.exit(13)
          if 'MODE'=='claude-stderr': sys.stderr.write('x'*300000);sys.stderr.flush()
          sys.stdout.buffer.write((install/'events').read_bytes());sys.stdout.flush()
          if pressure: select.select([],[],[],15)
          sys.exit(9 if 'MODE'=='claude-nonzero' else 0)
          """
              .replace("VERSION", version)
              .replace("MODE", mode));
      Files.setPosixFilePermissions(binary, PosixFilePermissions.fromString("rwx------"));
    }
    var deployed =
        new ClaudeCodeInstallations.Installation(
            "fixture",
            "fixture-install",
            install,
            CopilotInstallation.treeDigest(install),
            hash(binary),
            CopilotInstallation.platform(),
            ClaudeCodeInstallations.VERSION,
            "default",
            "one",
            "fixture-admin",
            token,
            hash(token),
            "fixture-plan",
            "allowed");
    ClaudeCodeAdmission admission =
        candidate -> {
          if (!deployed.equals(candidate)) throw new IllegalStateException("Unexpected fixture");
        };
    shell.configureClaudeCode(
        new ClaudeCodeInstallations(
            true, root.resolve("credentials"), Set.of("inspect"), List.of(deployed)),
        mode.equals("claude-unverified") ? Optional.empty() : Optional.of(admission));
  }

  private static String hash(Path path) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
  }
}
