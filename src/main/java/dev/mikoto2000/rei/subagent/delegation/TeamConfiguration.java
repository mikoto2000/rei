package dev.mikoto2000.rei.subagent.delegation;

import static dev.mikoto2000.rei.subagent.delegation.DelegationConfigLoader.id;
import static dev.mikoto2000.rei.subagent.delegation.DelegationConfigLoader.invalid;

import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.MarkedYAMLException;

/** Effective Team definitions are replaced as a unit only after validation. */
final class TeamConfiguration {
  private static final String VERSION = "rei.team/v1";
  private static final int MAX_MEMBERS = 16;

  record Snapshot(String revision, Map<String, TeamAdministration.Team> teams) {
    Snapshot {
      teams = Map.copyOf(teams);
    }
  }

  private final Path directory;
  private volatile Snapshot effective = new Snapshot("empty", Map.of());

  TeamConfiguration(Path directory) {
    this.directory = directory.toAbsolutePath().normalize();
  }

  Snapshot snapshot() {
    return effective;
  }

  DelegationConfiguration.Report load(DelegationDefinitions agents, boolean reload) {
    try {
      var candidate = read(agents);
      if (reload && !effective.revision().equals(candidate.revision())) effective = candidate;
      return new DelegationConfiguration.Report(
          true, candidate.revision(), effective.revision(), null);
    } catch (DelegationConfigLoader.Diagnostic error) {
      return new DelegationConfiguration.Report(
          false,
          null,
          effective.revision(),
          new DelegationConfiguration.Problem(
              error.code(),
              error.file(),
              error.line(),
              error.column(),
              error.field(),
              "Check the Team YAML and loaded Agent IDs. The effective Team revision is retained."));
    }
  }

  String init(String team, List<String> agents, DelegationDefinitions snapshot) {
    id(team, "team.id");
    if (agents.isEmpty()
        || agents.size() > MAX_MEMBERS
        || agents.stream().distinct().count() != agents.size())
      throw new DelegationProblem(Code.INVALID_ARGUMENTS);
    if (effective.teams().containsKey(team)) throw new DelegationProblem(Code.CONFLICT);
    var members = new ArrayList<Map<String, String>>();
    for (String agent : agents) {
      id(agent, "member.agent");
      if (!snapshot.agents().containsKey(agent)) throw new DelegationProblem(Code.AGENT_UNKNOWN);
      var member = new LinkedHashMap<String, String>();
      member.put("id", agent);
      member.put("agent", agent);
      members.add(member);
    }

    var document = new LinkedHashMap<String, Object>();
    document.put("api-version", VERSION);
    document.put("id", team);
    document.put("name", team);
    document.put("description", "Review a software change");
    document.put("leader", agents.getFirst());
    document.put("members", members);
    var options = new DumperOptions();
    options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
    String yaml = new Yaml(options).dump(document);

    // Windows reserves device names even with an extension. A dot cannot occur in a Team ID.
    String filename =
        (team.matches("(?:con|prn|aux|nul|com[0-9]|lpt[0-9])") ? "team." : "") + team + ".yaml";
    Path file = directory.resolve(filename);
    var parent = directory.getParent();
    if (parent == null) throw new DelegationProblem(Code.INVALID_CONFIGURATION);
    try {
      DelegationConfigFiles.directory(parent);
      if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
        try {
          Files.createDirectory(directory);
        } catch (java.nio.file.FileAlreadyExistsException concurrent) {
          // Check the directory before opening the new file.
        }
      }
      DelegationConfigFiles.directory(directory);
      Files.writeString(
          file,
          yaml,
          StandardOpenOption.CREATE_NEW,
          StandardOpenOption.WRITE,
          LinkOption.NOFOLLOW_LINKS);
      return filename;
    } catch (java.nio.file.FileAlreadyExistsException error) {
      throw new DelegationProblem(Code.CONFLICT);
    } catch (IOException error) {
      throw new DelegationProblem(Code.INVALID_CONFIGURATION);
    }
  }

  private Snapshot read(DelegationDefinitions agents) {
    var teams = new LinkedHashMap<String, TeamAdministration.Team>();
    var digest = DelegationConfigLoader.digest();
    try {
      if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS))
        return new Snapshot("empty", teams);
      DelegationConfigFiles.directory(directory);
      var paths = DelegationConfigLoader.files(directory);
      var inputs = new LinkedHashMap<Path, byte[]>();
      for (Path file : paths) {
        var filename = DelegationConfigLoader.filename(file);
        try {
          byte[] bytes = DelegationConfigFiles.read(file);
          inputs.put(file, DelegationConfigLoader.digest().digest(bytes));
          DelegationConfigLoader.update(digest, filename, bytes);
          var team = parse(bytes, agents);
          if (teams.putIfAbsent(team.id(), team) != null) throw invalid("DUPLICATE_ID", "team.id");
        } catch (MarkedYAMLException error) {
          var mark = error.getProblemMark();
          throw new DelegationConfigLoader.Diagnostic(
              "INVALID_YAML",
              filename,
              mark == null ? 1 : mark.getLine() + 1,
              mark == null ? 1 : mark.getColumn() + 1,
              "yaml");
        } catch (DelegationConfigLoader.Diagnostic error) {
          throw new DelegationConfigLoader.Diagnostic(
              error.code(), filename, error.line(), error.column(), error.field());
        } catch (IOException | RuntimeException error) {
          throw new DelegationConfigLoader.Diagnostic(
              "INVALID_CONFIGURATION", filename, 1, 1, "document");
        }
      }
      if (!paths.equals(DelegationConfigLoader.files(directory)))
        throw invalid("CONFIG_CHANGED_DURING_READ", "directory");
      for (var input : inputs.entrySet())
        if (!MessageDigest.isEqual(
            input.getValue(),
            DelegationConfigLoader.digest().digest(DelegationConfigFiles.read(input.getKey()))))
          throw invalid("CONFIG_CHANGED_DURING_READ", "document");
      return new Snapshot(HexFormat.of().formatHex(digest.digest()), teams);
    } catch (IOException error) {
      throw invalid("UNSAFE_CONFIG_PATH", "directory");
    }
  }

  private static TeamAdministration.Team parse(byte[] bytes, DelegationDefinitions agents)
      throws IOException {
    var doc =
        DelegationConfigLoader.Fields.of(
            DelegationConfigLoader.readYaml(bytes),
            "team",
            "api-version",
            "id",
            "name",
            "description",
            "leader",
            "members");
    if (!VERSION.equals(doc.required("api-version")))
      throw invalid("UNSUPPORTED_VERSION", "api-version");
    String team = id(doc.required("id"), "team.id");
    String leader = id(doc.required("leader"), "team.leader");
    var items = doc.items("members");
    if (items.isEmpty() || items.size() > MAX_MEMBERS)
      throw invalid("INVALID_LIST", "team.members");
    var members = new ArrayList<TeamAdministration.Member>();
    var ids = new java.util.HashSet<String>();
    for (var input : items) {
      var item = DelegationConfigLoader.Fields.of(input, "member", "id", "agent");
      var member = id(item.required("id"), "member.id");
      var agent = id(item.required("agent"), "member.agent");
      if (!ids.add(member)) throw invalid("DUPLICATE_ID", "member.id");
      if (!agents.agents().containsKey(agent)) throw invalid("REFERENCE_UNKNOWN", "member.agent");
      members.add(new TeamAdministration.Member(member, agent));
    }
    if (!ids.contains(leader)) throw invalid("REFERENCE_UNKNOWN", "team.leader");
    return new TeamAdministration.Team(
        team, doc.required("name"), doc.required("description"), leader, members);
  }
}
