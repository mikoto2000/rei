package dev.mikoto2000.rei.core;

import static dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.Warning.OUTPUT_LIMIT;
import static dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.Warning.QUERY_FAILURE;
import static dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.Warning.SYNTAX_ERROR;
import static dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.Warning.WORK_LIMIT;

import dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.Budget;
import dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.DeadlineReached;
import dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.Result;
import dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.Warning;
import dev.mikoto2000.rei.core.TreeSitterTypeScriptIndex.WorkLimitReached;
import dev.mikoto2000.rei.core.chat.RunCancellation;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.treesitter.TSInputEncoding;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSQuery;
import org.treesitter.TSQueryCursor;
import org.treesitter.TSQueryMatch;
import org.treesitter.TSTree;
import org.treesitter.TreeSitterTypescript;

/** Extracts metadata from bytes without accessing files or evaluating code. */
final class NativeTypeScriptIndex implements AutoCloseable {
  private static final int EXPECTED_ABI = 14;
  private static final int MAX_SYMBOLS = 64;
  private static final int MAX_IMPORTS = 128;
  private static final int MAX_NAME = 2048;
  private static final String REDACTED = "IMPORT_METADATA_REDACTED";
  private static final String QUERY =
      """
      [
        (class_declaration name: (type_identifier) @name)
        (abstract_class_declaration name: (type_identifier) @name)
      ] @class
      (interface_declaration name: (type_identifier) @name) @interface
      (type_alias_declaration name: (type_identifier) @name) @type
      (enum_declaration name: (identifier) @name) @enum
      [
        (function_declaration name: (identifier) @name)
        (function_signature name: (identifier) @name)
        (generator_function_declaration name: (identifier) @name)
      ] @function
      [
        (variable_declarator name: (identifier) @name
          value: [(arrow_function) (parenthesized_expression)])
        (assignment_expression left: (identifier) @name
          right: [(arrow_function) (parenthesized_expression)])
      ] @arrow
      [
        (method_definition name: [(property_identifier) (private_property_identifier)] @name)
        (method_signature name: [(property_identifier) (private_property_identifier)] @name)
        (abstract_method_signature name: [(property_identifier) (private_property_identifier)] @name)
      ] @method
      [
        (import_statement source: (string) @source)
        (import_statement (import_require_clause (string) @source))
        (export_statement source: (string) @source)
      ]
      (call_expression
        function: [(import) (identifier) @callee]
        arguments: (arguments (string) @source) @arguments)
      """;

  enum Resource {
    LANGUAGE,
    PARSER,
    TREE,
    QUERY,
    CURSOR
  }

  enum Lifetime {
    ACQUIRED,
    CLOSED
  }

  enum Phase {
    PARSE,
    QUERY
  }

  private final String queryText;
  private final Consumer<Phase> progress;
  private final BiConsumer<Resource, Lifetime> observer;
  private final Thread owner = Thread.currentThread();
  private Owned<TreeSitterTypescript> language;
  private Owned<TSParser> parser;
  private Owned<TSQuery> query;
  private Warning unavailable;
  private boolean closed;

  NativeTypeScriptIndex() {
    this(QUERY, (resource, lifetime) -> {}, phase -> {});
  }

  NativeTypeScriptIndex(
      String queryText, BiConsumer<Resource, Lifetime> observer, Consumer<Phase> progress) {
    this.queryText = queryText;
    this.observer = observer;
    this.progress = progress;
  }

  NativeTypeScriptIndex(BiConsumer<Resource, Lifetime> observer, Consumer<Phase> progress) {
    this(QUERY, observer, progress);
  }

  Result extract(byte[] source, String namespace, String pkg, Budget budget) {
    requireOwner();
    if (closed) throw new IllegalStateException("TypeScript scan is closed");
    if (unavailable != null) return TreeSitterTypeScriptIndex.empty("UNREADABLE", unavailable);
    Warning failureStage = Warning.INITIALIZATION;
    try {
      budget.check();
      if (query == null) {
        language = own(new TreeSitterTypescript(), Resource.LANGUAGE, TreeSitterTypescript::close);
        acquired(Resource.LANGUAGE, budget);
        parser = own(new TSParser(), Resource.PARSER, TSParser::close);
        acquired(Resource.PARSER, budget);
        if (language.value().abiVersion() != EXPECTED_ABI
            || !parser.value().setLanguage(language.value())) {
          unavailable = Warning.ABI;
          return TreeSitterTypeScriptIndex.empty("UNREADABLE", unavailable);
        }
        budget.check();
        failureStage = Warning.QUERY_SETUP;
        query = own(new TSQuery(language.value(), queryText), Resource.QUERY, TSQuery::close);
        acquired(Resource.QUERY, budget);
      }
      failureStage = Warning.PARSE_FAILURE;
      // A cancelled parse can leave resumable native state. Every file starts from scratch.
      parser.value().reset();
      budget.check();
      TSTree parsed = parse(source, budget, parser.value());
      if (parsed == null) {
        budget.check();
        return TreeSitterTypeScriptIndex.empty("UNREADABLE", failureStage);
      }
      // Own the returned tree before checking a stop observed inside JNI.
      try (var tree = own(parsed, Resource.TREE, TSTree::close)) {
        acquired(Resource.TREE, budget);
        failureStage = QUERY_FAILURE;
        try (var cursor = own(new TSQueryCursor(), Resource.CURSOR, TSQueryCursor::close)) {
          acquired(Resource.CURSOR, budget);
          return collect(
              source,
              namespace,
              pkg,
              budget,
              tree.value().getRootNode(),
              query.value(),
              cursor.value());
        }
      }
    } catch (DeadlineReached expired) {
      RunCancellation.propagate(null);
      return TreeSitterTypeScriptIndex.empty("DECLARATION_LIMIT", Warning.DEADLINE);
    } catch (RuntimeException | LinkageError failure) {
      RunCancellation.propagate(failure);
      if (budget.expired()) {
        return TreeSitterTypeScriptIndex.empty("DECLARATION_LIMIT", Warning.DEADLINE);
      }
      if (failureStage.preventsFurtherAttempts()) unavailable = failureStage;
      return TreeSitterTypeScriptIndex.empty("UNREADABLE", failureStage);
    } finally {
      if (query == null || unavailable != null) releaseResources();
    }
  }

  @Override
  public void close() {
    requireOwner();
    closed = true;
    releaseResources();
  }

  private void requireOwner() {
    if (Thread.currentThread() != owner) {
      throw new IllegalStateException("Native TypeScript scan belongs to its opening thread");
    }
  }

  private void releaseResources() {
    try (var acquiredLanguage = language;
        var acquiredParser = parser;
        var acquiredQuery = query) {
      language = null;
      parser = null;
      query = null;
    }
  }

  private TSTree parse(byte[] source, Budget budget, TSParser parser) {
    // The reader copies the original UTF-8 bytes into the binding's scratch buffer.
    return parser.parseWithOptions(
        new byte[4096],
        null,
        (buffer, offset, position) -> {
          if (offset >= source.length) return 0;
          int count = Math.min(buffer.length, source.length - offset);
          System.arraycopy(source, offset, buffer, 0, count);
          return count;
        },
        TSInputEncoding.TSInputEncodingUTF8,
        state -> stopRequested(Phase.PARSE, budget));
  }

  private boolean stopRequested(Phase phase, Budget budget) {
    progress.accept(phase);
    return budget.stopRequested();
  }

  private void acquired(Resource resource, Budget budget) {
    observer.accept(resource, Lifetime.ACQUIRED);
    budget.check();
  }

  private <T> Owned<T> own(T value, Resource resource, Consumer<T> close) {
    return new Owned<>(
        value,
        () -> {
          close.accept(value);
          observer.accept(resource, Lifetime.CLOSED);
        });
  }

  private record Owned<T>(T value, Runnable release) implements AutoCloseable {
    @Override
    public void close() {
      release.run();
    }
  }

  private Result collect(
      byte[] source,
      String namespace,
      String pkg,
      Budget budget,
      TSNode root,
      TSQuery query,
      TSQueryCursor cursor) {
    var warnings = EnumSet.noneOf(Warning.class);
    var symbols = new ArrayList<LocatedSymbol>();
    var imports = new ArrayList<LocatedImport>();
    var unitSymbols = new ArrayList<LocatedSymbol>();
    var unitImports = new ArrayList<LocatedImport>();
    var unitWarnings = EnumSet.noneOf(Warning.class);
    var match = new TSQueryMatch();
    try {
      budget.check();
      if (root.hasError()) warnings.add(SYNTAX_ERROR);
      for (var unit = root.getNamedChild(0); !unit.isNull(); unit = unit.getNextNamedSibling()) {
        budget.visit();
        if (unit.hasError() || unit.isMissing()) {
          if (mayContainUnterminatedMultilineText(source, unit, budget)) break;
          continue;
        }
        cursor.execWithOptions(query, unit, state -> stopRequested(Phase.QUERY, budget));
        budget.check();
        while (cursor.nextMatch(match)) {
          budget.check();
          var captures = new Captures();
          for (var capture : match.getCaptures()) {
            budget.visit();
            captures.add(query.getCaptureNameForId(capture.getIndex()), capture.getNode());
          }
          if (captures.source != null) {
            String value = importValue(source, captures, budget, unitWarnings);
            if (value != null)
              unitImports.add(new LocatedImport(captures.source.getStartByte(), value));
          } else {
            LocatedSymbol symbol = symbol(source, namespace, unit, captures, budget, unitWarnings);
            if (symbol != null) unitSymbols.add(symbol);
          }
        }
        // A stopped cursor also returns false, so check before committing this unit.
        budget.check();
        if (cursor.didExceedMatchLimit()) throw new WorkLimitReached();
        symbols.addAll(unitSymbols);
        imports.addAll(unitImports);
        warnings.addAll(unitWarnings);
        unitSymbols.clear();
        unitImports.clear();
        unitWarnings.clear();
      }
    } catch (WorkLimitReached exhausted) {
      warnings.add(WORK_LIMIT);
    } catch (DeadlineReached expired) {
      warnings.add(Warning.DEADLINE);
    } catch (RuntimeException | LinkageError failure) {
      RunCancellation.propagate(failure);
      warnings.add(QUERY_FAILURE);
    }
    RunCancellation.propagate(null);

    List<RepositoryMapService.Symbol> orderedSymbols =
        symbols.stream()
            .sorted(Comparator.comparingInt(LocatedSymbol::offset))
            .map(LocatedSymbol::value)
            .distinct()
            .limit(MAX_SYMBOLS + 1L)
            .toList();
    List<String> orderedImports =
        imports.stream()
            .sorted(Comparator.comparingInt(LocatedImport::offset))
            .map(LocatedImport::value)
            .distinct()
            .limit(MAX_IMPORTS + 1L)
            .toList();
    if (orderedSymbols.size() > MAX_SYMBOLS || orderedImports.size() > MAX_IMPORTS) {
      warnings.add(OUTPUT_LIMIT);
    }
    String status =
        warnings.contains(QUERY_FAILURE)
            ? "UNREADABLE"
            : warnings.contains(SYNTAX_ERROR)
                ? "LEXICAL_ERROR"
                : warnings.isEmpty() ? "HEURISTIC" : "DECLARATION_LIMIT";
    return new Result(
        new HeuristicSourceIndex.Parsed(
            pkg,
            status,
            List.copyOf(orderedSymbols.subList(0, Math.min(MAX_SYMBOLS, orderedSymbols.size()))),
            List.copyOf(orderedImports.subList(0, Math.min(MAX_IMPORTS, orderedImports.size())))),
        List.copyOf(warnings));
  }

  /**
   * The grammar can recover after treating an unterminated opening delimiter as an error token.
   * Later apparent declarations could still be inside the comment or template.
   */
  private static boolean mayContainUnterminatedMultilineText(
      byte[] source, TSNode unit, Budget budget) {
    var damaged = new ArrayDeque<TSNode>();
    damaged.add(unit);
    while (!damaged.isEmpty()) {
      var node = damaged.removeLast();
      boolean error = node.isError();
      for (var child = node.getChild(0); !child.isNull(); child = child.getNextSibling()) {
        budget.visit();
        if (child.hasError()) damaged.add(child);
        if (error && !child.isMissing()) {
          int offset = child.getStartByte();
          String type = child.getType();
          if (type.equals("`")
              || (type.equals("/") && offset + 1 < source.length && source[offset + 1] == '*'))
            return true;
        }
      }
    }
    return false;
  }

  private static LocatedSymbol symbol(
      byte[] source,
      String namespace,
      TSNode unit,
      Captures captures,
      Budget budget,
      EnumSet<Warning> warnings) {
    if (captures.name == null || captures.declaration == null) return null;
    var declaration = captures.declaration;
    TSNode lineNode;
    String prefix = namespace + ".";
    String kind =
        switch (captures.kind) {
          case "class" -> "CLASS";
          case "interface" -> "INTERFACE";
          case "type" -> "TYPE";
          case "enum" -> "ENUM";
          case "method" -> "METHOD";
          default -> "FUNCTION";
        };

    if (kind.equals("METHOD")) {
      budget.visit();
      var body = declaration.getParent();
      String type = body.getType();
      if (!type.equals("class_body") && !type.equals("interface_body")) return null;
      budget.visit();
      var owner = body.getParent();
      if (declarationAnchor(owner, unit, budget) == null) return null;
      var ownerName = owner.getChildByFieldName("name");
      budget.visit();
      if (ownerName.isNull()) return null;
      if (ownerName.getEndByte() - ownerName.getStartByte() > MAX_NAME * 4) {
        warnings.add(OUTPUT_LIMIT);
        return null;
      }
      prefix += text(source, ownerName) + ".";
      lineNode = declaration;
    } else if (captures.kind.equals("arrow")) {
      if (!hasArrowValue(declaration, budget)) return null;
      budget.visit();
      var statement = declaration.getParent();
      String type = statement.getType();
      if (!type.equals("lexical_declaration")
          && !type.equals("variable_declaration")
          && !type.equals("expression_statement")) return null;
      lineNode = declarationAnchor(statement, unit, budget);
      if (lineNode == null) return null;
      budget.visit();
      if (!TSNode.eq(statement.getNamedChild(0), declaration)) lineNode = declaration;
    } else {
      lineNode = declarationAnchor(declaration, unit, budget);
      if (lineNode == null) return null;
    }

    if (captures.name.getEndByte() - captures.name.getStartByte() > MAX_NAME * 4) {
      warnings.add(OUTPUT_LIMIT);
      return null;
    }
    String name = prefix + text(source, captures.name);
    if (name.length() > MAX_NAME) {
      warnings.add(OUTPUT_LIMIT);
      return null;
    }
    return new LocatedSymbol(
        captures.name.getStartByte(),
        new RepositoryMapService.Symbol(name, kind, lineNode.getStartPoint().getRow() + 1, false));
  }

  private static boolean hasArrowValue(TSNode declaration, Budget budget) {
    String field = declaration.getType().equals("assignment_expression") ? "right" : "value";
    budget.visit();
    var value = declaration.getChildByFieldName(field);
    while (!value.isNull() && value.getType().equals("parenthesized_expression")) {
      budget.visit();
      value = value.getNamedChild(0);
      while (!value.isNull() && value.isExtra()) {
        budget.visit();
        value = value.getNextNamedSibling();
      }
    }
    return !value.isNull() && value.getType().equals("arrow_function");
  }

  /** Returns the local declaration line within a source file, namespace, or ambient module. */
  private static TSNode declarationAnchor(TSNode node, TSNode unit, Budget budget) {
    var anchor = node;
    boolean crossedScope = false;
    while (!TSNode.eq(node, unit)) {
      budget.visit();
      var parent = node.getParent();
      if (parent.isNull()) return null;
      switch (parent.getType()) {
        case "export_statement", "ambient_declaration" -> {
          if (!crossedScope) anchor = parent;
        }
        case "statement_block" -> {
          budget.visit();
          var owner = parent.getParent();
          if (owner.isNull()
              || (!isNamespace(owner) && !owner.getType().equals("ambient_declaration")))
            return null;
          crossedScope = true;
        }
        case "internal_module", "module" -> {}
        case "expression_statement" -> {
          if (!isNamespace(node)) return null;
        }
        default -> {
          return null;
        }
      }
      node = parent;
    }
    return anchor;
  }

  private static boolean isNamespace(TSNode node) {
    String type = node.getType();
    return type.equals("internal_module") || type.equals("module");
  }

  private static String importValue(
      byte[] source, Captures captures, Budget budget, EnumSet<Warning> warnings) {
    if (captures.callee != null && !text(source, captures.callee).equals("require")) return null;
    if (captures.arguments != null) {
      for (var argument = captures.arguments.getNamedChild(0);
          !argument.isNull();
          argument = argument.getNextNamedSibling()) {
        budget.visit();
        if (!argument.isExtra() && !TSNode.eq(argument, captures.source)) return null;
      }
    }
    int start = captures.source.getStartByte() + 1;
    int length = captures.source.getEndByte() - start - 1;
    if (length <= 0) return null;
    String value =
        TypeScriptStringLiteral.decode(
            new String(source, start, length, StandardCharsets.UTF_8), budget);
    if (value == null) {
      warnings.add(SYNTAX_ERROR);
      return null;
    }
    // Treat query/fragment and authority credentials as sensitive even in a malformed URI.
    int scheme = value.indexOf("://");
    int authority = value.startsWith("//") ? 2 : scheme < 0 ? -1 : scheme + 3;
    int userInfo = authority < 0 ? -1 : value.indexOf('@', authority);
    int path = authority < 0 ? -1 : value.indexOf('/', authority);
    if (value.indexOf('?') >= 0
        || value.indexOf('#') >= 0
        || (userInfo >= 0 && (path < 0 || userInfo < path))) return REDACTED;
    String safe = HeuristicSourceIndex.safeImport(value);
    if (safe.isBlank()) return null;
    if (safe.length() <= MAX_NAME) return safe;
    warnings.add(OUTPUT_LIMIT);
    return null;
  }

  private static String text(byte[] source, TSNode node) {
    int start = node.getStartByte();
    return new String(source, start, node.getEndByte() - start, StandardCharsets.UTF_8);
  }

  private record LocatedSymbol(int offset, RepositoryMapService.Symbol value) {}

  private record LocatedImport(int offset, String value) {}

  private static final class Captures {
    private TSNode declaration;
    private String kind;
    private TSNode name;
    private TSNode source;
    private TSNode callee;
    private TSNode arguments;

    private void add(String label, TSNode node) {
      switch (label) {
        case "name" -> name = node;
        case "source" -> source = node;
        case "callee" -> callee = node;
        case "arguments" -> arguments = node;
        default -> {
          declaration = node;
          kind = label;
        }
      }
    }
  }
}
