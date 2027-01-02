# Live AgentEvent Activity validation

## 手順プレビュー（#712 の静的プレビュー範囲）

基点は公開 main の `f19c6c596f6fe4a4eecc0d534547795c39dccfad`。Windows、Node.js 24.22.1、JDK 25、Maven 3.10.2、インストール済み Chrome で検証しました。サーバーと Native の境界には合成 fixture を使いました。

| 検証                               | 終了コード | 結果                                                                                                         |
| ---------------------------------- | ---------- | ------------------------------------------------------------------------------------------------------------ |
| 新規 Vitest の Red                 | 1          | 検証器の import が未解決、接続設定あり・なしの画面 2 件は導線が未実装                                        |
| 新規 Vitest の Green               | 0          | 52 件成功。厳格 JSON、境界値、文書内参照、記載順、編集・再入力、起動時の遷移、I/O 境界                       |
| 既存 Client 管理機能の合成テスト   | 0          | 3 件成功。Task の Project・Session 絞り込みと接続変更、Goal の Project 切り替え                              |
| 既存 Java 管理機能の合成テスト     | 0          | 22 件成功。Goal の照会・計画版 2 件、Agent 定義 13 件、Team の検証・表示 7 件                                |
| Playwright                         | 0          | 2 件成功。既定のデスクトップ幅とモバイル幅で、メインメニュー、ガイドのサンプル、診断、作業一覧への遷移を確認 |
| 型検査、ESLint、Prettier、差分検査 | 0          | すべて成功                                                                                                   |
| Vite と Windows Tauri debug ビルド | 0          | フロントエンド assets と `rei-client.exe` を生成                                                             |

クライアントの検証コマンドは `client` 内で実行しました。

```powershell
npm.cmd ci --offline --no-audit --no-fund
npm.cmd test -- src/App.planPreview.test.tsx src/features/plan-preview/validatePlan.test.ts
npm.cmd test -- src/features/tasks/Tasks.test.tsx src/features/recovery/GoalControls.test.tsx -t 'paginates|late reads|previous server response'
npm.cmd run test:e2e -- plan-preview.spec.ts
npm.cmd run typecheck
npm.cmd run lint
npm.cmd run format:check
node node_modules/prettier/bin/prettier.cjs --check src/styles.css ../docs/native-plan-preview.md ../docs/testdata/review-plan-preview.json
$env:CARGO_NET_OFFLINE = 'true'
npm.cmd run tauri -- build --debug --no-bundle
```

リポジトリ直下ではキャッシュ済み Maven Wrapper 3.10.2 の `mvn.cmd` を使いました。初回の `test` でコンパイルし、`integration` プロファイルで管理機能のケースを選択しました。

```powershell
mvn.cmd -o '-Dtest=GoalStageControllerTest,GoalStagePlanChangeTest#childrenCannotCompleteParentAndPlanHistoryRetainsConditionsAndBudgets,SubAgentConfigurationTest,TeamShellIntegrationTest#rejectsInvalidReloadAndKeepsThePreviousTeam' test
mvn.cmd -o -Pintegration '-Dtest=GoalStageControllerTest,GoalStagePlanChangeTest#stagePlanFreezesWholeGoalCompletionContract,SubAgentConfigurationTest,TeamShellIntegrationTest#rejectsInvalidReloadAndKeepsThePreviousTeam' surefire:test
git diff --cached --check
```

初回の Maven `test` は既定のタグ除外により Goal の照会テスト 1 件で終了コード 0 でした。制限環境での npm キャッシュ依存復元と Maven キャッシュロックの失敗は、オフラインでの再実行で解消しました。Vite は本番チャンクのサイズとブラウザーテスト用 `runner` の非推奨化について警告を出しました。

#712 の形式・静的検証・利用ガイドは部分達成です。LLM 生成、実行、実行状態管理、実環境での受入は未達です。Windows の製品実起動、実機のクリップボードと WebView での表示、上限近傍の実機計測、実データ・実 LLM、Android / iOS は未確認です。

### 独立レビュー後の成功通知

レビュー候補 `1f5abf192` に対する推奨を受け、手順プレビューに常設の `role="status"` を追加しました。成功時は工程数を通知し、入力の編集時は前回のプレビューと通知を消去します。接続設定あり・なしのテストで通知領域が同じ要素のまま更新されることと、通信・Native 呼び出し・保存が増えないことを確認しました。Playwright では Enter キーによる検証、フォーカス保持、編集・エラー時の通知消去を確認しました。

| コマンド                                                                                                                                                        | 終了コード | 結果                                                                                                   |
| --------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------- | ------------------------------------------------------------------------------------------------------ |
| `npm.cmd test -- src/App.planPreview.test.tsx --reporter=dot --no-color`（修正前）                                                                              | 1          | 1 件成功、2 件失敗。通知領域が未実装                                                                   |
| `npm.cmd test -- src/App.planPreview.test.tsx src/features/plan-preview/validatePlan.test.ts --no-color`                                                        | 0          | 52 件成功                                                                                              |
| `npm.cmd test -- src/features/tasks/Tasks.test.tsx src/features/recovery/GoalControls.test.tsx -t 'paginates\|late reads\|previous server response' --no-color` | 0          | 3 件成功、絞り込み 9 件                                                                                |
| 前掲の Maven `-Pintegration` による管理機能の `surefire:test`                                                                                                   | 0          | 22 件成功                                                                                              |
| `npm.cmd run test:e2e -- plan-preview.spec.ts mobile-ux.spec.ts`                                                                                                | 0          | プレビュー 2 件と既存モバイル導線 1 件が成功。既存モバイルテストのデスクトップ実行は定義どおりスキップ |
| `npm.cmd run typecheck`、`npm.cmd run lint`、`npm.cmd run format:check`、`git diff --cached --check`                                                            | 各 0       | 型・lint・整形・差分検査に成功                                                                         |
| `CARGO_NET_OFFLINE=true` で `npm.cmd run tauri -- build --debug --no-bundle`                                                                                    | 0          | Vite と Windows Tauri ビルドに成功。Vite のチャンクサイズ警告あり                                      |

スクリーンリーダー実機の発話と Native WebView での読み上げは未確認です。

## GitHub Actions の互換性修正（2026-11-21）

`npm ci` がローカルミラーの名前解決で失敗したため、ロックファイルの配布元126件を
公開 npm レジストリへ戻しました。パッケージのバージョンと integrity は変更していません。
空の別ディレクトリ・別キャッシュで公開レジストリから新規インストールし、
型検査・ESLint・Prettier・Vitest103件・本番ビルド・ブラウザ E2E38件が成功しました。

Windows CI の terminfo は SGR の mouse capability を返すため、X10 固定の処理をやめ、
端末の capability をデコードします。X10 / SGR、`\\E` / octal / デコード済みの形式と
capability なしの7ケースを、emacs / vi insert 両モードで検証しました。
マウスのキー定義を維持し、Windows パスとその末尾・UNC・空白入り引用符を保持します。
軽量 CLI186件と Backend の関連49件は成功し、Java 静的解析は指摘0件です。

Checkstyle の CI ゲートは現行14.4.0に合わせ、旧バージョン・指摘・不完全な解析・
不正なレポートを拒否する検証も維持しています。公式 Actions は Node.js 24 版を使用します。

## 依存更新の互換性レビュー（2026-11-21）

reqwest 0.13 の既定値では OS の証明書ストアを使うため、更新前の `rustls-tls` と同じ
Mozilla CA bundle を明示しました。`webpki-root-certs` は既存のロック済み1.0.12を直接参照します。
`tls_certs_only` を使い、ネイティブの信頼ストアは混ぜません。
根拠は [reqwest の移行案内](https://github.com/seanmonstar/reqwest/discussions/2906)を参照してください。

ローカルの実 TLS ハンドシェイクで、fixture CA を選択したときの接続成功、
未知の CA と hostname 不一致の拒否を確認しました。OS の証明書ストアは変更していません。
Rust native 全134件、厳格な Clippy、型検査・Vite build、Tauri debug assets 埋込みビルドは成功しました。
Android / iOS の実機と実サーバーを使う動作確認は今回も対象外です。

## 依存ライブラリ更新（2026-11-21）

Windows / JDK 25 / Rust 1.99.1 / Node.js 24.22.1。
Vite 8.3.8、Vitest 5.1.1、jsdom 31.0.1、reqwest 0.13.5、Argon2 0.6 を含む
最新安定版へ更新し、npm / Cargo のロックファイルも更新しました。

| 検証                                   | 結果                                                     |
| -------------------------------------- | -------------------------------------------------------- |
| Vitest                                 | 26 files / 103 tests、全成功                             |
| Rust `cargo test --features native`    | 132 tests、全成功（flat IPC の互換性2件を含む）          |
| Playwright Desktop / Mobile Chrome     | 38 tests、全成功                                         |
| typecheck / build / lint / Prettier    | 成功                                                     |
| `cargo fmt -- --check` / 厳格な Clippy | 成功                                                     |
| Tauri debug assets 埋込みビルド        | 成功                                                     |
| 旧 Argon2 0.5.3 で作成した Vault       | 既存値の取得、無変更での解錠、新規値の追記、再解錠が成功 |

Vite の通常の依存事前バンドルがこの環境で停止するため、開発時は
`experimental.bundledDev` を有効にし、設定を `runner` で読み込みます。
Vitest の `test` mode では無効にし、E2E は fixture 専用のエントリーと起動待ち URL を使います。
本番 bundle に fixture の会話データが混入しないことも確認しました。

警告対応では4箇所の `too_many_arguments` 例外を撤去し、タスク制御の引数を構造体へまとめました。
Tauri の `CommandArg` で既存の flat IPC 引数を読み取り、必須・省略可能な引数とエラーの互換性を実 IPC テストで確認します。
Windows の mock IPC テストにも Common Controls v6 の manifest を埋め込み、通常のアプリと同じ DLL 選択を使います。
Cargo の dev / test profile は、確定処理が失敗する incremental cache を使用しません。
Playwright の色指定は起動前に正規化し、警告をフィルターせずに競合を解消しています。
警告対応後の native 有効時132件、Vitest103件、E2E38件は全成功です。
Clippy / ESLint / 型検査 / 書式検査 / Tauri debug assets 埋込みビルドも警告なしで成功しました。
GUI 実操作、Android / iOS 実機、実モデルへの外部接続は今回の検証に含みません。

## Web API Phase 1〜4 対応（2026-10-03）

ブランチ `feature/native-client-web-api`、基点 `feature/web-api-phase4`（`a70dfb3`）。
既存 Rust HttpReiClient / Vault / RunManager / SSE / Session API を拡張し、
Workspace の read / write フォームと summary / image Run を追加しました。
サーバーコードと開始時の6ファイルの未コミット変更は、この実装に含めていません。

| 検証                                                          | 結果                                          |
| ------------------------------------------------------------- | --------------------------------------------- |
| Client Vitest                                                 | 14 files / 49 tests、全成功                   |
| Rust `cargo test`                                             | 77 tests、全成功（追加 Web API 契約11 tests） |
| Java `mvnw.cmd test`（JDK25）                                 | 2,596 tests、failure/error/skip=0             |
| Playwright Desktop / Mobile Chrome                            | 14 tests、全成功（Workspace 2 tests を追加）  |
| `npm run build` / typecheck / lint                            | 成功                                          |
| 変更対象の Prettier / `cargo fmt -- --check`                  | 成功                                          |
| `cargo clippy --all-targets --features native -- -D warnings` | 成功                                          |
| `cargo check --features native`                               | 成功                                          |
| `cargo build --features native --bin rei-client`              | Windows debug executable ビルド成功           |

E2E の最初の並列実行ではページ読み込み・Chrome session のタイムアウトがあり、
直列実行で確認しました。後片付け中の共有 Vite サーバー停止による失敗もあったため、
最終実行は `CI=1`、`--workers=1 --reporter=list` で専用サーバーを使用しています。
Workspace の selector は実際の accessible combobox role に合わせて修正しました。
テストの期待動作とタイムアウトは弱めていません。

Rust の incremental compilation の終了時に Windows access denied の警告が出ますが、
テスト・コンパイル・リンクは成功しています。Native GUI 実操作、実 LLM / 画像 provider、
LAN / Tailscale 実接続、Android / iOS 実機ビルドは未検証です。
接続と制限事項は [Web API ガイド](../docs/native-web-api.md) を参照してください。

## ユーザー／れいのアイコン（2026-09-22）

Settings の「ユーザーアイコン」で PNG / JPEG / WebP（2 MB 以下）を選択・リセットできます。
画像は端末内の WebView localStorage に保存し、サーバーには送信しません。
過去の会話と実行中の会話に共通で反映します。
れいの画像は `public/rei-avatar.png` に同梱し、会話・サイドバー・空の会話画面で使用します。

Frontend 41件、build（型検査含む）、lint が成功。
Playwright の Desktop / Mobile で画像選択、壊れた画像の拒否、再読込後の復元、
保存済み／実行中の会話への表示、リセットを検証しました。
全体検証ではページ読み込みの30秒タイムアウトが発生したため、複数回の
再読み込みを行うアイコンテストの制限を60秒に設定しています。
Tauri 実機でのファイル選択とネイティブ実行ファイルの再ビルドは未実施です。

## テキスト中心のイベント表示（追加検証）

`feature/native-plain-event-text`: イベントの枠・太字・段組みを取り除き、12px 等幅フォントのテキスト行に変更。Frontend 32件、Desktop／Mobile 10件、型・lint・format、Windows assets 埋込みビルドが成功しました。Rust／Server の変更はありません。

## 出力順のチャット表示（追加検証）

`feature/native-interleaved-events` で本文とイベントを出力順に混在表示するよう変更しました。Rust 60件、Frontend 31件、Desktop／Mobile Chrome 10件が成功。型・lint・format・clippy と Windows Tauri assets 埋込みビルドも成功しています。サーバーの変更はなく、Java 全体テストはこの追加変更では再実行していません。

開始／完了のイベントは届いた位置に残ります。連続した同一 Message の delta だけを結合し、完了本文の重複、再接続時の重複を防ぎます。過去 Session 履歴と永続化の方針は同じです。

## 初回ライブ Activity 実装の検証

2026-09-17、ブランチ `feature/native-live-agent-events`。Windows / JDK 25 / Rust 1.91.1 / Node 24.11.1。

| 検証                                                           | 結果                                                                         |
| -------------------------------------------------------------- | ---------------------------------------------------------------------------- |
| Server 全体（unit / integration / property / Shell 回帰）      | 1,816件中1,814件成功、2件既存スキップ、failure/error 0                       |
| Rust core / HTTP / SSE / application                           | 58件成功（全体57件の成功後、Projection回帰1件を追加して15件再検証）          |
| Frontend Vitest                                                | 29件成功                                                                     |
| Playwright Chrome Desktop / Mobile                             | 8件成功（1280×900 / 390×844）                                                |
| TypeScript / ESLint / Prettier                                 | 成功                                                                         |
| cargo fmt / clippy --all-targets --features native -D warnings | 成功                                                                         |
| Tauri Windows assets 埋込み debug build                        | 成功。`../target/native-live-desktop/debug/rei-client.exe`                   |
| Android aarch64 cross-check                                    | NDK の `clang.exe` / `aarch64-linux-android-clang` 未導入で ring build 停止  |
| iOS / 実機 Mobile                                              | Windows 環境のため未検証                                                     |
| 実サーバー / 外部 LLM を用いた手動操作                         | 未実施。結合テストはローカル mock HTTP/SSE、UI は command/event 境界 fixture |

通常の desktop 出力先は既存の Rei Client が起動中でロックされていたため、`CARGO_TARGET_DIR=F:\project\rei\target\native-live-desktop` を設定してビルドしました。既存プロセスは終了していません。

Server の実行:

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:REI_DATA_DIR='F:\project\rei\target\native-live-test-data'
.\mvnw.cmd -o -q '-Dmaven.repo.local=F:\project\rei\.m2\repository' test
```

sqlite-vec の依存取得とテスト用のファイル操作が可能な権限で実行しました。初回は sandbox による依存取得・ログ保存先の制限でエラーになり、テスト保存先を分離して再実行しました。全体検証で発見した既存テストの不安定要因も修正しました。

- ToolsTest: stdout と stderr の独立した読取を両方待つ。短いプロセスの auto 完了テストは PowerShell 起動を含むため待機上限を10秒にする。
- MemoryServicePropertyTest:生成された `OR` 等を FTS 演算子と解釈させず、検索対象のリテラルトークンとして引用する。
- 関連する production の Tool / Memory 実装は変更していません。
- スキップ2件は既存 `ExternalAgentPolicyTest`。

詳細な [イベント対応表・公開 schema・TDD記録](../docs/native-live-agent-events.md) を参照してください。過去イベントの永続化、SessionTurn の trace 拡張、ReplayBuffer retention の変更はありません。

## Previous Session History validation

検証環境: Windows / Rust 1.91.1 / Node 24.11.1、2026-09-17。
実装ブランチ: `feature/session-history-client`。既存 Session History API ブランチから作成し、Java サーバーは変更していません。

| 検証                                  | 結果                                                                    |
| ------------------------------------- | ----------------------------------------------------------------------- |
| Rust core / HTTP / application / SSE  | 51件成功（既存41件から10件追加）                                        |
| React / TypeScript                    | 27件成功（既存12件から15件追加）                                        |
| Playwright desktop / mobile           | 6件成功（既存4件から2件追加）                                           |
| TypeScript / ESLint / Prettier        | 成功                                                                    |
| cargo fmt / clippy native all-targets | 成功                                                                    |
| cargo check native                    | 成功                                                                    |
| Tauri desktop debug build             | 成功。assets 埋込み `src-tauri/target/debug/rei-client.exe`             |
| Android aarch64 check                 | 失敗。NDK の clang / aarch64-linux-android-clang 不在で ring build 停止 |
| iOS                                   | Windows のため build 未実施。共通 command / Rust / responsive UI を利用 |

コミット:

- `11e389b` feat: add server session history client and authoritative resume
- `1ccc77e` feat: add paged session history and resume UI
- `81e7960` test: cover final turn page and unauthorized session detail
- この検証記録・README・TDD の文書コミットを最後に追加。

## 設計と実装

既存は React → typed command → native DTO → Application / ConversationService → ReiClient という構造で、Conversation metadata を app.json に保存していました。RunManager、Projection、SSE parser/reconnect と credential vault は既存のものを使用します。

追加した主要 module は Rust の `domain/history.rs`、`api/history.rs`、`application/session_history.rs`、`dto.rs` と React の `features/history/` です。HTTP wire DTO、domain、UI DTO を分離し、domain に Deserialize / Serialize を持たせません。SessionHistoryService は ReiClient port に依存します。

一覧・詳細・Turn API は Rust で Bearer 認証を付与します。limit は1〜100、既定50。ID は path segment、cursor と project ID は query としてエンコードします。cursor は加工しません。本文や token を含む生エラーを UI に返さず、401、404、cursor/limit、通信失敗、500、不正レスポンスを application error に変換します。現行サーバーの400は詳細なエラーコードを返さないため、cursor付き400は InvalidCursor、cursorなし400は InvalidInput と扱います。limit は通信前に検証します。

Conversation の server title / project / timestamps / transcript は永続化しません。起動中の会話ハンドルと表示 cache のみ保持します。旧 app.json の conversations は読込み時に無視し、次の保存で除去します。再起動後は Session API から一覧を再取得するので別端末の会話も表示できます。

HistoryPager は items、nextCursor、loadingInitial、loadingMore、refreshing、error、stale を管理します。追加取得中の多重呼出しを防止し、server / project / session 切替後の遅延レスポンスを generation で無効化します。更新は cursor をリセット、取得失敗は既存表示を未同期として保持し、明示 retry で回復します。重複を sessionId / runId で排除し、警告には件数だけを記録します。

Conversation List は更新日時・title・project、All Projects filter、loading / empty / error / retry / more を表示します。選択時は Session detail を取得して project を固定し、Turn をサーバーの昇順のまま下へ追加します。null assistant は未記録として表示します。Desktop はサイドバーと詳細、Mobile は一覧と詳細を切替え、戻る操作と server selector を利用できます。

送信前に detail を再取得し、ConversationTarget::Existing の projectId / sessionId を使用します。404 / 409 では再送・自動 fork せず、409 は detail を再取得します。新規会話は sessionId を送らずサーバーで採番します。受理後は既存 RunManager へ登録して SSE 購読し、Tool Activity / Working Set / Stop / reconnect を継続します。送信受理時と terminal 時だけ履歴を更新し、message delta ごとに HTTP を呼びません。保存済み Turn とライブ Run を runId で同じ位置に統合します。

## 検証の範囲と制約

Rust Axum mock の結合テストでは一覧 → 詳細 → Turn → 同一 Session の POST → SSE completed と、再起動後の一覧再取得を確認しました。401 / malformed / opaque cursor / URL escaping / 404 / 409 / no retry / metadata非保存も検証しています。ブラウザテストは command/event 境界を置換しており、実 Tauri と Java Server を通した実機 E2E ではありません。

Playwright の最初の sandbox 内実行は6件成功後に子プロセス終了が停止したため中断し、通常実行権限で再実行して exit 0 を確認しました。最終変更後も6件成功・exit 0 を確認しています。スクリーンショットで desktop/mobile を確認し、横はみ出しチェックも通しています。

未検証: 実 Rei Server の API Key を用いた接続、Android APK / iOS build と実機、OS 通知。未対応: offline transcript、再起動前の active Run 自動復元、検索、削除API。履歴更新は取得済みページを先頭へ戻すため、続きは再度「次のメッセージ」を押して取得します。

サーバー更新日時はローカルでの会話選択や送信では上書きしません。Session API を使うには対応するサーバー実装が必要です。既存の server URL 変更・削除制約により、起動中に開いた会話がある場合はアプリ再起動後に設定を変更してください。

最終コミット後に `git status --short` が空であることを確認します。
