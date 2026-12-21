package dev.mikoto2000.rei.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/** Multilanguage保存と検索の窓口対応表の結果と状態の契約を検証するテスト。 */
class MultilanguageRepositoryMapTest {
  /** 保存や復元を既存データから独立して検証するための一時ディレクトリ。 */
  @TempDir Path root;

  /** 検証に使うパス一覧。 */
  List<String> paths = new ArrayList<>();

  /** {@code file} の条件を再現するため、検証用の操作や状態を扱う。 */
  void file(String path, String source) throws Exception {
    Path target = root.resolve(path);
    Files.createDirectories(target.getParent());
    Files.writeString(target, source);
    paths.add(path);
  }

  /** 検証で使用するサービスを、指定された条件に合わせて用意する。 */
  RepositoryMapService service() {
    return new RepositoryMapService(directory -> List.copyOf(paths));
  }

  RepositoryMapService treeSitterService() {
    return new RepositoryMapService(
        directory -> List.copyOf(paths),
        javax.tools.ToolProvider.getSystemJavaCompiler(),
        TypeScriptParserMode.TREE_SITTER_NG);
  }

  /** {@code item} の条件を再現するための補助情報を返す。 */
  RepositoryMapService.File item(RepositoryMapService.View view, String path) {
    return view.items().stream()
        .filter(value -> value.path().equals(path))
        .findFirst()
        .orElseThrow();
  }

  /** {@code edge} の条件を再現するため、検証用の操作や状態を扱う。 */
  void edge(RepositoryMapService.View view, String source, String target) {
    assertTrue(
        view.relations().stream()
            .anyMatch(value ->
                value.source().equals(source)
                    && value.target().equals(target)
                    && value.kind().equals("HEURISTIC_IMPORT")),
        () -> view.relations().toString());
  }

  /** 共通の実行基盤で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void typescriptAndJavascriptDeclarationsAndRelativeImportsAreExplicitlyHeuristic()
      throws Exception {
    file("client/package.json", "{\"name\":\"client\"}");
    file(
        "client/src/helper.ts",
        "export interface Data { value: string }\nexport function help(): void {}\nexport type Alias = Data;");
    file(
        "client/src/app.ts",
        "import type { Data } from './helper.js';\nexport class App {\n  run(): void {}\n}\nexport const boot = () => new App();\n/* class Invented {} */\nconst text = `function Fake() {}`;");
    file(
        "client/src/legacy.js",
        "const helper = require('./helper.js');\nexport function legacy() {}\n");
    file("client/src/app.test.ts", "import { App } from './app';\nfunction testApp() {}\n");
    var view = service().map(root, "", 100);
    var app = item(view, "client/src/app.ts");
    assertEquals("TYPESCRIPT", app.language());
    assertEquals("HEURISTIC", app.analysisMode());
    assertEquals("HEURISTIC", app.status());
    assertEquals("client", app.module());
    assertEquals(64, app.sha256().length());
    assertTrue(
        app.symbols().stream()
            .anyMatch(value -> value.name().endsWith("App.run") && value.kind().equals("METHOD")));
    assertTrue(
        app.symbols().stream()
            .anyMatch(value -> value.name().endsWith("boot") && value.kind().equals("FUNCTION")));
    assertTrue(
        app.symbols().stream()
            .noneMatch(
                value -> value.name().contains("Fake") || value.name().contains("Invented")));
    edge(view, "client/src/app.ts", "client/src/helper.ts");
    edge(view, "client/src/legacy.js", "client/src/helper.ts");
    edge(view, "client/src/app.test.ts", "client/src/app.ts");
    assertTrue(view.partial());
    assertTrue(
        view.warnings().stream()
            .anyMatch(value -> value.contains("heuristic") && value.contains("resolver")));
    assertEquals(4, view.summary().heuristicFiles());
    assertEquals(0, view.summary().parsedJavaFiles());
  }

  @Test
  @DisabledIfSystemProperty(named = "os.arch", matches = "(?i)aarch64|arm64")
  void typescriptMultilineDeclarationsFeedTheRepositoryMapAndReverseImpact() throws Exception {
    file("src/dep.ts", "export function dep() {}\n");
    file(
        "src/app.ts",
        """
        import {
          dep
        } from './dep.js';
        export const app =
          () => dep();
        """);
    file("tests/app.spec.ts", "import { app } from '../src/app';\n");
    var service = treeSitterService();
    var view = service.map(root, "", 100);
    var app = item(view, "src/app.ts");
    assertEquals(
        List.of(new RepositoryMapService.Symbol("src.app.app", "FUNCTION", 4, false)),
        app.symbols());
    assertEquals(List.of("./dep.js"), app.imports());
    edge(view, "src/app.ts", "src/dep.ts");
    var impact = new ChangeTestImpactService(service).analyze(root, List.of("src/dep.ts"), 100);
    assertTrue(
        impact.candidates().stream()
            .anyMatch(candidate ->
                candidate.path().equals("tests/app.spec.ts")
                    && candidate.testCandidate()
                    && candidate.distance() == 2));
  }

  @Test
  @DisabledIfSystemProperty(named = "os.arch", matches = "(?i)aarch64|arm64")
  void typescriptKeepsScopedDeclarationsAndParenthesizedArrowInitializers() throws Exception {
    file(
        "src/scoped.ts",
        """
        namespace Outer {
          export interface Data {
            get(): number;
          }
          namespace Inner {
            export function create() {}
          }
        }
        declare module 'synthetic-module' {
          interface Ambient {}
          function read(): void;
        }
        export const wrapped = (/* keep */ ((value: number) => value));
        direct = (() => 1);
        const invoked = (() => 1)();
        const sequence = (0, () => 1);
        function host() {
          function local() {}
        }
        """);
    var parsed = item(treeSitterService().map(root, "", 100), "src/scoped.ts");
    assertEquals("HEURISTIC", parsed.status());
    assertEquals(
        List.of(
            new RepositoryMapService.Symbol("src.scoped.Data", "INTERFACE", 2, false),
            new RepositoryMapService.Symbol("src.scoped.Data.get", "METHOD", 3, false),
            new RepositoryMapService.Symbol("src.scoped.create", "FUNCTION", 6, false),
            new RepositoryMapService.Symbol("src.scoped.Ambient", "INTERFACE", 10, false),
            new RepositoryMapService.Symbol("src.scoped.read", "FUNCTION", 11, false),
            new RepositoryMapService.Symbol("src.scoped.wrapped", "FUNCTION", 13, false),
            new RepositoryMapService.Symbol("src.scoped.direct", "FUNCTION", 14, false),
            new RepositoryMapService.Symbol("src.scoped.host", "FUNCTION", 17, false)),
        parsed.symbols());
  }

  @Test
  @DisabledIfSystemProperty(named = "os.arch", matches = "(?i)aarch64|arm64")
  void typescriptDecodesLiteralEscapesBeforeResolutionAndRedaction() throws Exception {
    file("src/dep.ts", "export const dep = 1;");
    file("src/other.ts", "export const other = 1;");
    file(
        "src/app.ts",
        """
        import '.\\/dep';
        export { other } from '.\\x2foth\\u0065r';
        require('.\\u{2f}joined\\
        Path');
        import('https:\\/\\/synthetic.invalid/with space\\x3fmasked-query');
        require('https://synthetic-user\\u0040synthetic.invalid/with space');
        import './synthetic\\u0000control';
        """);
    file("tests/app.spec.ts", "import '../src/app';");
    var maps = treeSitterService();
    var view = maps.map(root, "", 100);
    var app = item(view, "src/app.ts");
    assertEquals("HEURISTIC", app.status());
    assertEquals(
        List.of("./dep", "./other", "./joinedPath", "IMPORT_METADATA_REDACTED"), app.imports());
    edge(view, "src/app.ts", "src/dep.ts");
    edge(view, "src/app.ts", "src/other.ts");
    var impact = new ChangeTestImpactService(maps).analyze(root, List.of("src/dep.ts"), 100);
    assertTrue(
        impact.candidates().stream()
            .anyMatch(candidate ->
                candidate.path().equals("tests/app.spec.ts")
                    && candidate.testCandidate()
                    && candidate.distance() == 2));
  }

  @Test
  void unconfiguredMapsRetainTheLegacyTypeScriptIndex() throws Exception {
    file("src/feature.ts", "export const newArrow =\n  () => 42;\n");
    assertTrue(item(service().map(root, "", 100), "src/feature.ts").symbols().isEmpty());
  }

  @Test
  @DisabledIfSystemProperty(named = "os.arch", matches = "(?i)aarch64|arm64")
  void parserModeSeparatesVersionsAndKeepsOtherExtensionsOnTheirExistingPath() throws Exception {
    String multiline = "export const newArrow =\n  () => 42;\n";
    file("src/feature.ts", multiline);
    file("src/definition.d.ts", "export declare function declared(): void;\n");
    file("src/capital.TS", multiline);
    var unaffected =
        List.of("tsx", "mts", "cts", "js", "jsx", "mjs", "cjs", "java", "rs", "go", "py");
    for (String extension : unaffected) file("other/item." + extension, multiline);

    var nativeMaps = treeSitterService();
    var legacyMaps =
        new RepositoryMapService(
            directory -> List.copyOf(paths),
            javax.tools.ToolProvider.getSystemJavaCompiler(),
            TypeScriptParserMode.LEGACY);
    var nativeView = nativeMaps.map(root, "", 100);
    var legacyView = legacyMaps.map(root, "", 100);
    assertNotEquals(nativeView.version(), legacyView.version());
    assertEquals(nativeView.version(), nativeMaps.snapshot(root).version());
    assertEquals(legacyView.version(), legacyMaps.snapshot(root).version());
    assertEquals(
        "src.feature.newArrow", item(nativeView, "src/feature.ts").symbols().getFirst().name());
    assertEquals(
        "src.capital.newArrow", item(nativeView, "src/capital.TS").symbols().getFirst().name());
    assertEquals(
        "src.definition.d.declared",
        item(nativeView, "src/definition.d.ts").symbols().getFirst().name());
    assertTrue(item(legacyView, "src/feature.ts").symbols().isEmpty());
    for (String extension : unaffected) {
      assertEquals(
          item(legacyView, "other/item." + extension), item(nativeView, "other/item." + extension));
    }
  }

  @Test
  @DisabledIfSystemProperty(named = "os.arch", matches = "(?i)aarch64|arm64")
  void typescriptOmitsBrokenUnitsComputedImportsAndSecretsAndKeepsValidUnicodeMetadata()
      throws Exception {
    file(
        "src/app.ts",
        """
        export const broken = ;
        // function invented() {}
        const text = "require('synthetic-comment')";
        import('./ghost' + text);
        require('./extra', 1);
        export { dep } from './dep';
        require(/* literal */ './dep');
        import('./late');
        import imported = require('./assignment');
        import 'https://synthetic.invalid/with space?synthetic-token';
        export function 日本語(): void {}
        """);
    file("src/dep.ts", "export const dep = 1;");
    Files.write(root.resolve("binary.ts"), new byte[] {(byte) 0xc3});
    paths.add("binary.ts");
    var maps = treeSitterService();
    var view = maps.map(root, "", 100);
    var app = item(view, "src/app.ts");
    assertEquals("LEXICAL_ERROR", app.status());
    assertEquals(
        List.of(new RepositoryMapService.Symbol("src.app.日本語", "FUNCTION", 11, false)),
        app.symbols());
    assertEquals(
        List.of("./dep", "./late", "./assignment", "IMPORT_METADATA_REDACTED"), app.imports());
    edge(view, "src/app.ts", "src/dep.ts");
    assertEquals("UNREADABLE", item(view, "binary.ts").status());
    assertTrue(view.partial());
    assertTrue(view.warnings().stream().anyMatch(warning -> warning.contains("invalid UTF-8")));
    assertTrue(view.warnings().stream().anyMatch(warning -> warning.contains("syntax errors")));
    var impact = new ChangeTestImpactService(maps).analyze(root, List.of("src/dep.ts"), 20);
    assertTrue(impact.warnings().containsAll(view.warnings()));
    assertTrue(impact.partial());
  }

  /** グループ一覧機能単位一覧種別一覧を利用することを確認する。 */
  @Test
  void rustUseGroupsModulesTypesAndMethodsProduceLocalStructuralCandidates() throws Exception {
    file("crate/Cargo.toml", "[package]\nname = \"example\"\nversion = \"0.1.0\"\n");
    file(
        "crate/src/worker.rs",
        "pub struct Task {}\nimpl Task {\n pub fn run(&self) {}\n}\npub fn help() {}\n");
    file("crate/src/lib.rs", "mod worker;\nuse crate::worker::{Task, help};\npub fn start() {}\n");
    file("crate/tests/worker.rs", "use example::worker::Task;\n#[test]\nfn works() {}\n");
    var view = service().map(root, "", 100);
    var worker = item(view, "crate/src/worker.rs");
    assertEquals("RUST", worker.language());
    assertEquals("crate", worker.module());
    assertTrue(
        worker.symbols().stream()
            .anyMatch(value -> value.name().endsWith("Task.run") && value.kind().equals("METHOD")));
    edge(view, "crate/src/lib.rs", "crate/src/worker.rs");
    edge(view, "crate/tests/worker.rs", "crate/src/worker.rs");
  }

  /** 共通の実行基盤で、記録した情報を、定められた分類と集約の規則に従ってまとめることを確認する。 */
  @Test
  void goModulePackageGroupedImportsTypesAndReceiverMethodsStayWithinBuildBoundary()
      throws Exception {
    file("svc/go.mod", "module example.test/app\ngo 1.24\n");
    file(
        "svc/model/model.go",
        "package model\ntype Item struct {}\nfunc (i *Item) Value() string { return \"\" }\n");
    file(
        "svc/main.go",
        "package main\nimport (\n \"example.test/app/model\"\n \"fmt\"\n)\nfunc main() {}\n");
    file(
        "svc/model/model_test.go",
        "package model_test\nimport m \"example.test/app/model\"\nfunc TestValue() {}\n");
    var view = service().map(root, "", 100);
    var model = item(view, "svc/model/model.go");
    assertEquals("GO", model.language());
    assertEquals("model", model.packageName());
    assertEquals("svc", model.module());
    assertTrue(
        model.symbols().stream()
            .anyMatch(
                value -> value.name().endsWith("Item.Value") && value.kind().equals("METHOD")));
    edge(view, "svc/main.go", "svc/model/model.go");
    edge(view, "svc/model/model_test.go", "svc/model/model.go");
  }

  /** 共通の実行基盤で、指定した条件に対する結果と状態の変化を確認する。 */
  @Test
  void pythonClassesMethodsFunctionsAndRelativeImportsHaveScopedCandidates() throws Exception {
    file("lib/pyproject.toml", "[project]\nname = \"example\"\n");
    file(
        "lib/pkg/model.py",
        "class Item:\n    def value(self):\n        return 'result'\ndef load():\n    return Item()\n");
    file(
        "lib/pkg/use.py",
        "from .model import Item\nimport pkg.model\ndef use():\n    return Item()\n");
    file(
        "lib/tests/test_model.py",
        "from pkg.model import Item\ndef test_value():\n    assert Item().value()\n");
    var view = service().map(root, "", 100);
    var model = item(view, "lib/pkg/model.py");
    assertEquals("PYTHON", model.language());
    assertEquals("lib", model.module());
    assertTrue(
        model.symbols().stream()
            .anyMatch(
                value -> value.name().endsWith("Item.value") && value.kind().equals("METHOD")));
    edge(view, "lib/pkg/use.py", "lib/pkg/model.py");
    edge(view, "lib/tests/test_model.py", "lib/pkg/model.py");
  }

  /** 共通の実行基盤で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void impactUsesExistingReverseGraphAndLanguageTestConventionsWithoutCoverageClaims()
      throws Exception {
    file("package.json", "{}");
    file("src/helper.ts", "export function help() {}\n");
    file("src/app.ts", "import { help } from './helper';\nexport function app() {}\n");
    file("src/app.test.ts", "import { app } from './app';\n");
    var result =
        new ChangeTestImpactService(service()).analyze(root, List.of("src/helper.ts"), 100);
    assertTrue(
        result.candidates().stream()
            .anyMatch(value ->
                value.path().equals("src/app.test.ts")
                    && value.testCandidate()
                    && value.distance() == 2));
    assertTrue(result.partial());
    assertEquals("BROAD_REGRESSION_REQUIRED", result.regressionAssessment().scope());
    assertTrue(result.warnings().stream().anyMatch(value -> value.contains("coverage")));
  }

  /** 共通の実行基盤で、秘密情報の保護と利用範囲が契約に従うことを確認する。 */
  @Test
  void invalidLexicalSourceLimitsAndSecretsDoNotProduceInventedSymbols() throws Exception {
    file("bad.ts", "/* unterminated comment\nexport class Invented {}\n");
    file("large.py", "x".repeat(140000));
    file("secrets.rs", "pub struct Secret {}\n");
    file("normal.js", "export function visible() {}\n");
    var view = service().map(root, "", 100);
    assertTrue(view.partial());
    assertTrue(item(view, "bad.ts").symbols().isEmpty());
    assertEquals("LEXICAL_ERROR", item(view, "bad.ts").status());
    assertEquals("TOO_LARGE", item(view, "large.py").status());
    assertTrue(view.items().stream().noneMatch(value -> value.path().equals("secrets.rs")));
    var before = view.version();
    Files.writeString(root.resolve("normal.js"), "export function changed() {}\n");
    assertNotEquals(before, service().map(root, "", 100).version());
  }

  @Test
  @DisabledIfSystemProperty(named = "os.arch", matches = "(?i)aarch64|arm64")
  void treeSitterPreservesCompletedDeclarationsBeforeAnUnterminatedTemplate() throws Exception {
    file(
        "template.ts",
        "export function real() {}\nconst text = `unterminated\nexport class Invented {}\n");
    var parsed = item(treeSitterService().map(root, "", 100), "template.ts");
    assertEquals("LEXICAL_ERROR", parsed.status());
    assertEquals(
        List.of(new RepositoryMapService.Symbol("template.real", "FUNCTION", 1, false)),
        parsed.symbols());
  }

  /** 共通の実行基盤で、異常条件を所定の失敗として扱い、結果を呼び出し元へ伝えることを確認する。 */
  @Test
  void manifestChangeInvalidatesCachedNamespaceEvenWithoutSourceEdit() throws Exception {
    file("workspace/pkg/app.ts", "export function run() {}\n");
    var index = service();
    index.map(root, "", 100);
    file("workspace/package.json", "{}");
    var changed = item(index.map(root, "", 100), "workspace/pkg/app.ts");
    assertEquals("workspace", changed.module());
    assertEquals("pkg.app.run", changed.symbols().getFirst().name());
  }

  /** 共通の実行基盤で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void ambiguousLocalImportDoesNotChooseAFileOrCrossAnotherBuildRoot() throws Exception {
    file("one/package.json", "{}");
    file("one/src/helper.ts", "export function help() {}\n");
    file("one/src/helper.js", "export function help() {}\n");
    file(
        "one/src/app.ts",
        "import { help } from './helper';\nimport { other } from 'unknown-alias';\n");
    file("two/package.json", "{}");
    file("two/src/helper.ts", "export function other() {}\n");
    var view = service().map(root, "", 100);
    assertTrue(
        view.relations().stream().noneMatch(value -> value.source().equals("one/src/app.ts")));
    assertTrue(view.partial());
  }

  /** 共通の実行基盤で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void goModuleIdentityChangesRelationsAndVersionWithoutSourceEdits() throws Exception {
    file("go.mod", "module example.test/app\n");
    file("model/model.go", "package model\ntype Item struct {}\n");
    file("main.go", "package main\nimport \"example.test/app/model\"\nfunc main() {}\n");
    var index = service();
    var before = index.map(root, "", 100);
    edge(before, "main.go", "model/model.go");
    Files.writeString(root.resolve("go.mod"), "module example.test/renamed\n");
    var after = index.map(root, "", 100);
    assertTrue(after.relations().isEmpty());
    assertNotEquals(before.version(), after.version());
  }

  /** 共通の実行基盤で、保存した情報を、再起動や復元後の処理へ正しく引き継ぐことを確認する。 */
  @Test
  void heuristicSourcesWorkWithoutJdkCompilerAndJavaMetadataStillPersistsInMixedProjects()
      throws Exception {
    file("App.java", "class App {}\n");
    file("helper.ts", "export function help() {}\n");
    var withoutCompiler = new RepositoryMapService(directory -> paths, null).map(root, "", 100);
    assertEquals("HEURISTIC", item(withoutCompiler, "helper.ts").status());
    assertEquals("COMPILER_UNAVAILABLE", item(withoutCompiler, "App.java").status());
    var data =
        new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:sqlite:" + root.resolve("index.db"));
    var metadata = new SqliteRepositoryMapIndex(data);
    var index = service();
    index.setPersistentIndex(metadata);
    index.map(root, "", 100);
    assertEquals(Set.of("App.java"), metadata.load(root).keySet());
  }

  /** 共通の実行基盤で、秘密情報の保護と利用範囲が契約に従うことを確認する。 */
  @Test
  void credentialBearingModuleSpecifiersDoNotExposeSourceSecrets() throws Exception {
    file(
        "app.ts",
        "import one from 'https://example.invalid/mod?token=PRIVATE_IMPORT_SECRET';\nimport two from 'https://user:PRIVATE_BASIC_SECRET@example.invalid/mod';\nexport function app() {}\n");
    String result = service().map(root, "", 100).toString();
    assertFalse(result.contains("PRIVATE_IMPORT_SECRET"));
    assertFalse(result.contains("PRIVATE_BASIC_SECRET"));
  }

  /** 共通の実行基盤で、実施してはいけない操作や影響が、指定された条件で発生しないことを確認する。 */
  @Test
  void pythonRelativeImportsCannotClimbOutsideTheirBuildRoot() throws Exception {
    file("one/pyproject.toml", "[project]\nname='one'\n");
    file("one/pkg/app.py", "from ...two.model import Item\n");
    file("two/pyproject.toml", "[project]\nname='two'\n");
    file("two/model.py", "class Item:\n    pass\n");
    var view = service().map(root, "", 100);
    assertTrue(
        view.relations().stream().noneMatch(value -> value.source().equals("one/pkg/app.py")));
  }
}
