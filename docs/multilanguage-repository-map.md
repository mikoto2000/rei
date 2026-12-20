# Multilingual Repository Map and Impact

The existing `repositoryMap` and `changeTestImpact` READ Tools now share a bounded index for Java,
TypeScript/JavaScript, Rust, Go and Python. No source, package manager, build script, compiler processor
or language server is executed. Git inventory disables optional locks and repository-configured fsmonitor.
Java retains its structural AST parse and opt-in persistent metadata cache.

## Analysis contract

Each file adds `language` and `analysisMode`:

| Mode | Meaning |
|---|---|
| JAVA_AST | Existing parse-only Java declarations/imports; no compiler binding resolution |
| HEURISTIC | Bounded structural declaration and local-module candidates |
| INVENTORY_ONLY | File inventory without source-language analysis |

Heuristic results always set `partial` and warn that a semantic compiler/module resolver is absent.
`HEURISTIC_IMPORT` and `HEURISTIC_TEST_NAME_CANDIDATE` are candidate graph edges, never execution,
coverage or proof that other tests may be skipped. Impact traverses these edges through its existing
reverse graph and requests broad regression when the index is partial.
File/package/module metadata and SHA describe the bounded scan, not a complete repository dependency graph.

Supported structural candidates:

- Files ending in `.ts` (case-insensitive, including `.d.ts`) can use the opt-in tree-sitter-ng parser.
  The TypeScript grammar extracts named classes, interfaces, types, enums, functions, arrow
  declarations, and methods, including declarations inside namespaces and ambient modules.
  Parentheses can wrap an arrow initializer. Functions nested inside ordinary function bodies
  are outside this index.
  The index reads static imports and re-exports, including TypeScript `import = require()`,
  and `import()` and `require()` with a single string literal argument. It decodes string
  escapes before redaction and local resolution. Invalid escapes yield a partial syntax result.
  Multiline declarations and imports are supported.
- The lexical index handles `.ts` by default and always handles `.tsx`, `.mts`, `.cts`, `.js`, `.jsx`, `.mjs`, and `.cjs`.
  That index reads named declarations, single-line arrow declarations, basic methods and local imports.
- Rust: struct/enum/trait/type/function/module declarations and basic impl methods;
  module declarations, local crate/self/super use paths and bounded grouped use declarations.
- Go: package, type, function and receiver-method declarations; literal single/grouped imports resolved
  against observed local `go.mod` module names and package folders.
- Python: class/function/basic method declarations; explicit dotted and relative module imports,
  with candidates restricted to the source build root.

The lexical index masks comments and ordinary string and template literals. Unterminated comments or
strings can make a file unreadable. With tree-sitter-ng, broken top-level constructs are skipped,
and completely observed constructs can still contribute candidates. Invalid UTF-8, syntax errors,
native initialization, grammar ABI, parse and query failures, deadlines, and work or output limits
produce partial results with warnings. Use the warnings when deciding which regression tests to run.

Computed imports, aliases, TypeScript path mappings and package exports, Rust cfg and macros, Go build
tags, and Python runtime search paths may require additional analysis. The resolver reports only
unique observed local candidates. This includes mapping a `.js` specifier to a single observed
TypeScript source file. Indexing uses local repository files and the bundled parser.

## Build boundaries, cache and limits

Observed `pom.xml`, `package.json`, `Cargo.toml`, `go.mod`, `pyproject.toml` and `setup.py` files identify
nearest build roots. Cargo package and Go module names are bounded metadata observations, not evaluated
configuration. Boundaries without readable metadata fall back conservatively and remain partial.
Boundary changes invalidate heuristic namespace cache keys; observed identity changes alter Map version.
The selected `.ts` parser and its metadata format are part of the cache key and Map version. A `.ts`
file is cached only after successful analysis. The in-memory cache holds extracted Java metadata.
The optional SQLite index stores Java metadata only.

Existing source limits remain: 1,024 inventory entries, 128 KiB per source, 16 MiB combined read budget,
ten-second scan budget, 64 symbols and 128 imports per file, two cached Project roots,
100 displayed files and 200 displayed graph edges. Build metadata is bounded to 64 files and 16 KiB
per file and charged to the combined read budget. Lexer limits: 32,768 tokens, nested Rust comments
32 levels and grouped use nesting 16. Root escapes, symlinks outside root and sensitive/generated
paths are excluded. Credential-bearing import URLs/specifiers are replaced before output.

`summary.parsedJavaFiles` keeps its Java meaning; `summary.heuristicFiles` counts successfully observed
heuristic files. Legacy Java package summaries remain available; multilingual package/namespace facts
are exposed per file. Test candidates recognize existing test directories plus TS/JS `.test`/`.spec`,
Rust `tests`, Go `_test.go` and Python `test_*.py` conventions.

Both tools use the original TypeScript index when the setting is omitted. To opt in, set
`rei.repository-map.typescript-parser` to `tree-sitter-ng` and restart the Backend. The same JAR
supports switching back by removing the setting or selecting `legacy` and restarting. Clear
`REI_REPOSITORY_MAP_TYPESCRIPT_PARSER` if you used it to opt in. Legacy runs leave both native
libraries unloaded. With the new parser selected on a supported platform, the first eligible scan loads them.
Windows x64 is the qualified platform for the V1 Tree-sitter option. On ARM64, the Backend rejects
an explicit `tree-sitter-ng` setting before loading either native library. To start with the legacy
parser, remove the setting or select `legacy`, clear any environment override that enables Tree-sitter,
and restart the Backend.
Native parse failures yield partial results with warnings. The selected parser remains in use for later scans.
See [Backend configuration](configuration.md#repository-map--changetest-impact).

The TypeScript index shares the ten-second scan deadline and adds a per-file query work limit.
Each scan initializes its language, parser and compiled query on the first uncached eligible file.
It releases each query cursor and syntax tree before the next file and closes the remaining native
resources on the scanning thread when the scan exits.
Native parse and query callbacks observe the deadline and Run interruption. After returning from
native code, the tool closes its native handles and propagates Run cancellation. Library loading,
query compilation and any native operation that never reaches a callback can delay that return.
A stuck native call cannot be forcibly stopped safely inside the JVM.

## Verification

Packaged Backend verification covers Windows 11 x64 on Oracle JDK 25. It exercises both READ tools,
legacy by default, lazy native loading on opt-in, same-JAR rollback by removing the setting and restarting,
and cancellation recovery. Automated tests simulate Java's aarch64 and arm64 architecture names
and check startup with the legacy parser and the refusal of an explicit Tree-sitter opt-in.
ARM64 hardware testing is outside the V1 Tree-sitter qualification. Switching the default is a
separate decision and retains the cold-scan performance gate.

Fixtures cover all five language families, declarations/methods, local import chains and reverse Impact,
comments/strings, ambiguity, secret redaction, bounds, Python scope, module identity/version changes,
cache refresh, compiler absence and mixed Java persistence. A real Git fixture proves its fsmonitor can
execute in a control call while the Map never invokes it. No live semantic resolver quality is claimed.

Syntax references: [TypeScript modules](https://www.typescriptlang.org/docs/handbook/modules/reference.html),
[Rust use declarations](https://doc.rust-lang.org/reference/items/use-declarations.html),
[Go imports](https://go.dev/ref/spec#Import_declarations),
[Python imports](https://docs.python.org/3/reference/import.html).
