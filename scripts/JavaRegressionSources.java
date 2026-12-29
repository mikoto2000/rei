import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.lang.model.element.Modifier;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

/** Enumerate named test declarations from the tracked sources, independently of lane selectors. */
class JavaRegressionSources {
  private static final Set<String> TESTS = Set.of(
      "Test", "ParameterizedTest", "RepeatedTest", "TestFactory", "TestTemplate", "Property", "Example");
  private record SourceType(CompilationUnitTree unit, ClassTree type) {}

  public static void main(String... args) throws Exception {
    var sourcePaths = Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8).stream().map(Path::of).toList();
    var compiler = ToolProvider.getSystemJavaCompiler();
    var diagnostics = new DiagnosticCollector<JavaFileObject>();
    var rows = new TreeSet<String>();
    var types = new HashMap<String, SourceType>();
    try (var manager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
      var task = (JavacTask) compiler.getTask(null, manager, diagnostics, List.of("-proc:none"),
          null, manager.getJavaFileObjectsFromPaths(sourcePaths));
      for (CompilationUnitTree unit : task.parse()) {
        for (Tree type : unit.getTypeDecls()) {
          if (type instanceof ClassTree klass && unit.getPackageName() != null) {
            types.put(unit.getPackageName() + "." + klass.getSimpleName(), new SourceType(unit, klass));
          }
        }
      }
    }
    if (diagnostics.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR)) {
      throw new IllegalStateException("Java regression source inventory could not parse the tracked sources");
    }
    for (var entry : types.entrySet()) {
      var source = entry.getValue();
      String name = source.type().getSimpleName().toString();
      if (name.startsWith("Test") || name.matches(".*(?:Test|Tests|TestCase)")) {
        collect(source, entry.getKey(), types, rows);
      }
    }
    Files.write(Path.of(args[1]), rows, StandardCharsets.UTF_8);
  }

  private static void collect(SourceType source, String suite, Map<String, SourceType> types, Set<String> rows) {
    var klass = source.type();
    if (klass.getKind() != Tree.Kind.CLASS && klass.getKind() != Tree.Kind.RECORD
        || klass.getModifiers().getFlags().contains(Modifier.ABSTRACT)
        || live(klass.getModifiers().getAnnotations())) {
      return;
    }
    collectMethods(source, suite, types, new HashSet<>(), new HashSet<>(), rows);
    for (Tree member : klass.getMembers()) {
      if (member instanceof ClassTree nested && nested.getModifiers().getAnnotations().stream()
          .map(JavaRegressionSources::name).anyMatch("Nested"::equals)) {
        collect(new SourceType(source.unit(), nested), suite + "$" + nested.getSimpleName(), types, rows);
      }
    }
  }

  private static void collectMethods(SourceType source, String suite, Map<String, SourceType> types,
      Set<SourceType> visited, Set<String> overridden, Set<String> rows) {
    if (!visited.add(source) || live(source.type().getModifiers().getAnnotations())) {
      return;
    }
    for (Tree member : source.type().getMembers()) {
      if (member instanceof MethodTree method) {
        String signature = method.getName() + method.getParameters().stream().map(p -> p.getType().toString()).toList().toString();
        if (overridden.add(signature) && !live(method.getModifiers().getAnnotations())) {
          method.getModifiers().getAnnotations().stream().map(JavaRegressionSources::name)
              .filter(TESTS::contains).findFirst().ifPresent(kind -> rows.add(suite + "\t" + method.getName() + "\t" + kind));
        }
      }
    }
    var parent = resolve(source, source.type().getExtendsClause(), types);
    if (parent != null) {
      collectMethods(parent, suite, types, visited, overridden, rows);
    }
    for (Tree implemented : source.type().getImplementsClause()) {
      var contract = resolve(source, implemented, types);
      if (contract != null) {
        collectMethods(contract, suite, types, visited, overridden, rows);
      }
    }
  }

  private static SourceType resolve(SourceType source, Tree parent, Map<String, SourceType> types) {
    if (parent == null) {
      return null;
    }
    String name = (parent instanceof ParameterizedTypeTree generic ? generic.getType() : parent).toString();
    var resolved = types.get(name);
    if (resolved == null) {
      resolved = types.get(source.unit().getPackageName() + "." + name);
    }
    for (var imported : source.unit().getImports()) {
      if (resolved != null) {
        break;
      }
      String path = imported.getQualifiedIdentifier().toString();
      if (!imported.isStatic() && path.endsWith("." + name)) {
        resolved = types.get(path);
      } else if (!imported.isStatic() && path.endsWith(".*")) {
        resolved = types.get(path.substring(0, path.length() - 1) + name);
      }
    }
    return resolved;
  }

  private static boolean live(List<? extends AnnotationTree> annotations) {
    return annotations.stream().filter(annotation -> name(annotation).equals("Tag"))
        .flatMap(annotation -> annotation.getArguments().stream())
        .map(arg -> arg instanceof AssignmentTree assignment ? assignment.getExpression() : arg)
        .anyMatch(arg -> arg instanceof LiteralTree literal && "live".equals(literal.getValue()));
  }

  private static String name(AnnotationTree annotation) {
    String qualified = annotation.getAnnotationType().toString();
    return qualified.substring(qualified.lastIndexOf('.') + 1);
  }
}
