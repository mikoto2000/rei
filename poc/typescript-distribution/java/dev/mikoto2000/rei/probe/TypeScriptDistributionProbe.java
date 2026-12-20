package dev.mikoto2000.rei.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TreeSitterTypescript;

/** One-shot smoke test for native loading and fixed TypeScript input in the Backend JAR. */
@Component
@ConditionalOnProperty(name = "rei.probe.typescript-distribution", havingValue = "true")
public class TypeScriptDistributionProbe {
  @EventListener
  void verify(ApplicationReadyEvent event) throws IOException {
    if (!event.getApplicationContext().getEnvironment().getProperty("rei.backend-mode", Boolean.class, false)) {
      throw new IllegalStateException("The TypeScript distribution probe requires --backend");
    }
    if (System.getProperty("tree-sitter-lib") != null) {
      throw new IllegalStateException("Run the TypeScript distribution probe without tree-sitter-lib");
    }
    System.out.printf(
        "REI_TS_PROBE runtime os=%s arch=%s java=%s loader=%s%n",
        System.getProperty("os.name"),
        System.getProperty("os.arch"),
        Runtime.version(),
        TSParser.class.getClassLoader().getClass().getName());
    System.out.printf(
        "REI_TS_PROBE core=%s grammar=%s%n",
        TSParser.class.getProtectionDomain().getCodeSource().getLocation(),
        TreeSitterTypescript.class.getProtectionDomain().getCodeSource().getLocation());

    byte[] fixture;
    try (var input = getClass().getResourceAsStream("/rei-probe/distribution.ts")) {
      if (input == null) throw new IOException("Missing distribution.ts probe fixture");
      fixture = input.readAllBytes();
    }
    var parser = new TSParser();
    var language = new TreeSitterTypescript();
    boolean accepted = parser.setLanguage(language);
    System.out.printf("REI_TS_PROBE grammarAbi=%d setLanguage=%s%n", language.abiVersion(), accepted);
    if (!accepted) throw new IllegalStateException("TypeScript grammar rejected");

    var tree = parser.parseString(null, new String(fixture, StandardCharsets.UTF_8));
    var root = tree.getRootNode();
    if (root.hasError() || root.getNamedChildCount() != 2) {
      throw new IllegalStateException("Unexpected TypeScript probe tree: " + root);
    }
    verifyNode(fixture, root.getNamedChild(0), "import_statement", "source", "string", "'./dependency'", 1);
    verifyNode(fixture, root.getNamedChild(1), "type_alias_declaration", "name", "type_identifier", "ProbeType", 2);
    System.out.println("REI_TS_PROBE PASS");
  }

  private static void verifyNode(
      byte[] fixture, TSNode node, String type, String field, String fieldType,
      String expected, int line) {
    var value = node.getChildByFieldName(field);
    if (!type.equals(node.getType()) || value.isNull() || !fieldType.equals(value.getType())) {
      throw new IllegalStateException("Unexpected TypeScript probe node: " + node);
    }
    int actualLine = node.getStartPoint().getRow() + 1;
    String actual = new String(
        fixture, value.getStartByte(), value.getEndByte() - value.getStartByte(), StandardCharsets.UTF_8);
    if (!expected.equals(actual) || actualLine != line) {
      throw new IllegalStateException("Unexpected TypeScript probe value: " + actual + " at " + actualLine);
    }
    System.out.printf("REI_TS_PROBE %s %s=%s line=%d%n", type, field, actual, actualLine);
  }
}
