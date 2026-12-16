import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Static metadata comparison only. This does not run a native binary or initialize a Backend. */
public class DelegationNative {
  private static final String PREFIX = "dev.mikoto2000.rei.";
  private static final List<String> RECORDS = List.of(
      "delegationplan.VerifiedAppServerEnvironments$Environment",
      "delegationplan.PlanDisclosure$Document",
      "toolcontract.DelegationAttemptControl$Report",
      "toolcontract.DelegationAttemptControl$Operation",
      "copilot.CopilotDelegation$Binding",
      "copilot.CopilotInstallation",
      "copilot.CopilotSettings",
      "copilot.CopilotSettings$Install",
      "copilot.CopilotSettings$Account",
      "copilot.CopilotSettings$Environment",
      "copilot.CopilotTurn$Result",
      "copilot.CopilotTurn$Usage",
      "delegationplan.ClaudeCodeInstallations",
      "delegationplan.ClaudeCodeInstallations$Installation",
      "delegationplan.ClaudeCodeSnapshot$Input");

  private static Map<String, JsonNode> config(String scope) throws IOException {
    var file = Path.of("src", scope, "resources/META-INF/native-image/dev.mikoto2000",
        "rei-picocli/reflect-config.json");
    var entries = new HashMap<String, JsonNode>();
    for (var item : JsonMapper.builder().build().readTree(Files.readString(file))) {
      entries.put(item.path("name").asString(), item);
    }
    return entries;
  }

  private static boolean allows(JsonNode entry, String field) {
    if (entry == null) return false;
    if (entry.path("allDeclaredFields").asBoolean(false)) return true;
    for (var item : entry.path("fields")) {
      if (field.equals(item.path("name").asString())) return true;
    }
    return false;
  }

  public static void main(String[] args) throws Exception {
    var production = config("main");
    var test = config("test");
    var loader = DelegationNative.class.getClassLoader();
    for (var type : RECORDS) {
      var name = PREFIX + type;
      Class.forName(name, false, loader);
      var entry = production.get(name);
      if (entry == null || !entry.path("allDeclaredMethods").asBoolean(false)
          || !entry.path("allDeclaredConstructors").asBoolean(false)) throw new AssertionError(name);
    }
    int commands = 0;
    int fields = 0;
    boolean models = false;
    try (var files = Files.list(Path.of("target/classes/dev/mikoto2000/rei/subagent"))) {
      var names = files.map(file -> file.getFileName().toString())
          .filter(simple -> simple.matches("(DelegationCommands|SubAgentCommand)([$].*)?[.]class"))
          .map(simple -> PREFIX + "subagent." + simple.substring(0, simple.length() - 6));
      for (var name : java.util.stream.Stream.concat(names,
          java.util.stream.Stream.of(PREFIX + "temporal.TimerCommand")).toList()) {
        var type = Class.forName(name, false, loader);
        var annotated = Arrays.stream(type.getDeclaredFields()).filter(field ->
            Arrays.stream(field.getDeclaredAnnotations()).anyMatch(annotation ->
                annotation.annotationType().getEnclosingClass() == CommandLine.class)).toList();
        if (annotated.isEmpty() && !type.isAnnotationPresent(CommandLine.Command.class)
            && !production.containsKey(name)) continue;
        if (!production.containsKey(name)) throw new AssertionError(name);
        commands++;
        for (var field : annotated) {
          var key = field.getName();
          if (!allows(production.get(name), key)) throw new AssertionError(name + "." + key);
          if (test.containsKey(name)) {
            for (var declared : test.get(name).path("fields")) {
              type.getDeclaredField(declared.path("name").asString());
            }
          }
          fields++;
          if (name.endsWith("DelegationCommands$Models") && key.equals("environment")) models = true;
        }
      }
    }
    if (!models || test.isEmpty()) throw new AssertionError("Missing command metadata");
    System.out.printf("main=%d test=%d commands=%d fields=%d records=%d%n",
        production.size(), test.size(), commands, fields, RECORDS.size());
  }
}
