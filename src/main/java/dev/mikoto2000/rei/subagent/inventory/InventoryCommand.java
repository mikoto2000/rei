package dev.mikoto2000.rei.subagent.inventory;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mikoto2000.rei.subagent.DelegationCliResult;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import dev.mikoto2000.rei.toolcontract.DelegationProblem.Code;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import java.sql.SQLException;

/** Offline, installation-wide comparison. Never enter the normal startup on diagnostic errors. */
public final class InventoryCommand {
  private static final String OPTION = "--delegation-inventory";

  private InventoryCommand() {}

  public static boolean requested(String[] args) {
    return args.length > 0 && (OPTION.equals(args[0]) || args[0].startsWith(OPTION + "="));
  }

  public static int run(String[] args, PrintStream out) throws IOException {
    var result = inspect(args);
    var mapper = new ObjectMapper();
    if (java.util.Arrays.asList(args).contains("--json")) {
      out.println(mapper.writeValueAsString(result.envelope()));
    } else if (result.envelope().data() instanceof Inventory report) {
      out.println(
          "Release U0/U1   S"
              + report.generation()
              + "   "
              + report.storageOrigin()
              + "   migration="
              + report.migration());
      out.println(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
    } else {
      out.println(
          result.envelope().code()
              + "  HOLD  "
              + OPTION
              + " <absolute-offline-copy> <S-version> [--json]");
    }
    return result.exitCode();
  }

  static DelegationCliResult inspect(String... args) {
    try {
      if ((args.length != 3 && !(args.length == 4 && "--json".equals(args[3])))
          || !OPTION.equals(args[0])
          || !args[2].matches("[1-9]|[1-3][0-9]|4[0-3]")
          || args[1].replace('\\', '/').startsWith("//")) return failure(Code.INVALID_INPUT);
      Path target = Path.of(args[1]);
      if (!target.isAbsolute()
          || java.util.Objects.requireNonNull(target.getRoot()).toString().startsWith("\\\\")
          || target.getParent() == null
          || !target.equals(target.normalize())) return failure(Code.INVALID_INPUT);
      return DelegationCliResult.completed(
          new OfflineCopy(target, Integer.parseInt(args[2])).inspect());
    } catch (AccessDeniedException | SecurityException denied) {
      return failure(Code.PROFILE_DENIED);
    } catch (java.nio.file.InvalidPathException invalid) {
      return failure(Code.INVALID_INPUT);
    } catch (IOException | SQLException | RuntimeException unavailable) {
      return failure(Code.OWNERSHIP_UNAVAILABLE);
    }
  }

  private static DelegationCliResult failure(Code code) {
    return DelegationCliResult.failed(new DelegationProblem(code));
  }
}
