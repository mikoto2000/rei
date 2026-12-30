# #815 読み取り・検索結果の上限超過の回復と検証記録

## 対象と状態

- 対象 Issue: [#815](https://github.com/mikoto2000/rei/issues/815)
- 作業ブランチ: `issue-815`
- 開始時点の `HEAD`: `00d467e638112e2fbc0786cebc48827053d437d4`
- `origin/main` へ fast-forward 後: `915377583`（#820 / #824 の表示改善を含む）
- PR #824 は #818 の機能を取り込まず表示改善だけを main に残した状態で、受け入れ条件の残項目は未達だった。

## 調査で確認できた原因

- `readMultiFile` / `readSkillResource` の結果上限超過（`FileResultBudgetExceededException`）がツール境界からそのまま伝播し、Run 全体の失敗になっていた。
- 検索系（`searchAndRead` / `grepMultiQuery` / `searchFilePage`）は同じ例外を構造化された失敗結果へ変換していたが、読み取り系には同じ変換がなく、例外処理が不整合だった。
- 最終エンベロープ検査の `boundedFileResult` は種類付きの予算例外ではなく素の `IOException` を返しており、読み取り経路の上限超過判定が揃っていなかった。
- 上限超過の例外には、どの時点・どの軸（バイト／推定トークン）・上限値・計測値・結果件数を示す診断情報がなかった。
- 省略・切り詰めの状態は既存の `truncated` / `truncationReason` / `nextRead` で識別できるが、メタデータのみの超過と本文を含む超過の識別が限定的だった。

## 独立レビュー指摘への対応（2026-12-30）

独立静的レビューの必須指摘2件への対応内容。

- 指摘1「検索の上限超過では同じ Run が継続する経路が残っている」
  - `FileResultFailure.requiresUserInput()` の読み取り限定をやめ、上限超過の失敗結果（`readMultiFile` / `readSkillResource` / `searchAndRead` / `grepMultiQuery` / `searchFilePage`）をすべて利用者への案内でターン終了とする扱いに統一した。
  - `ToolLoopSupport.executeResumable` は上限対象ツールを含むバッチを常に再開可能経路へ通し、失敗後に同じ応答の後続ツールを `executed:false` として記録する。
  - 検索系の失敗結果も `manualReadNotice` が認識し、モデルへ失敗結果を返して同じ Run を継続させない。案内にはツールごとの絞り込み方法（例: `maxMatches`、カーソルを外す）を含める。
- 指摘2「先行ツールが外部応答待ちに入った場合、利用者の新規入力なしで Run が再開し得る」
  - `StagnationChatModel` の新規バッチ経路と承認再開バッチ経路の両方で、上限超過の案内がある場合は `RunExecutionContext.suspendIfWaiting` を呼ばないようにした。外部応答待ち（`requestDotResearch` の待機や継続サービス）による WAITING 遷移と、その後の自動再開を防ぎ、案内を返してターンを終了する。

### 追加した回帰テスト

- `ToolLoopSupportTest.onlyTheCurrentBudgetFailureBatchCanEndTheTurnWithANotice`（読み取り・スキル・検索3種すべてで案内が出ること、改変された案内や前のバッチでは出ないこと）
- `ToolLoopSupportTest.aSearchBudgetFailureClosesUnexecutedCallsAndEndsTheTurn`（検索の上限超過で後続ツールが `executed:false` になり、案内でターン終了すること）
- `StagnationChatModelTest.budgetNoticeEndsTheTurnWithoutWaitingForAnExternalDependency`（外部応答待ちの継続があっても上限超過の案内では待機・再開せず、案内を返してモデル呼び出しが1回で終わること）

### 再レビュー指摘への対応（補助エージェント経路・2026-12-30）

再レビューで「ローカル補助エージェント（`SubAgentRunner`）が使う `BoundedToolLoop` では、検索結果の上限超過後も同じ Run が継続する」と指摘された分の対応。

- `ToolLoopSupport.execute` で、実行するツール呼び出しを `BudgetClosedCallback` で包み、同一応答内で上限超過の失敗結果が出た以降の後続呼び出しを実行せず `{"success":false,"executed":false,"error":"tool_skipped_after_file_budget_failure"}` として記録するようにした。利用者へ直接案内できない入口でも、同じ応答のツールを続けて実行しない。
- `BoundedToolLoop.iteration` は `tools.execute` の結果に `manualReadNotice` があれば、次のモデル呼び出しへ進まず `BoundedToolLoop.ResultBudgetNotice`（固定の案内文のみ）でターンを終了する。
- `SubAgentRunner` は `ResultBudgetNotice` を受け取ったら修復サイクルや追加モデル呼び出しへ進まず、`FAILED` と固定の案内文だけで子の実行を終える。
- `LocalDelegationFailure` は `ResultBudgetNotice` の固定案内文だけを返し、ファイル本文・パス・認証情報・内部例外を出力に含めない。

#### 追加した回帰テスト（補助エージェント経路）

- `BoundedToolLoopBudgetNoticeTest.aBudgetFailureEndsTheTurnBeforeAnotherModelCallOrSiblingExecution`（上限超過後は同一応答の後続ツールが実行されず、モデル呼び出しが1回で終わること）
- `ToolLoopSupportTest.aBudgetFailureClosesUnexecutedCallsInTheBoundedEntry`（上限付き入口の `execute` で後続呼び出しが `executed:false` になること）
- `SubAgentRunnerTest.resultBudgetFailureEndsTheChildTurnWithoutRepairOrSiblingExecution`（上限超過の案内で子のターンが終わり、修復呼び出し・後続ツール実行が0件であること）

### 再々レビュー指摘への対応（証跡収集あり経路・2026-12-30）

再レビューで「証跡収集を有効にしたローカル補助ロールでは上限超過の停止判定が効かない」と指摘された分の対応。

- 原因: `SubAgentRunner.guarded` は証跡収集が有効なとき、ツール結果を証跡用 JSON の `output` へ包んで返す。一方、停止判定（`FileResultFailure.manualReadNotice`）はアプリが生成した失敗 JSON との完全一致だけを調べており、包まれた結果を認識できなかった。そのため同一応答の後続ツールが実行され得て、`BoundedToolLoop` も次のモデル呼び出しへ進み得た。
- 対応: `FileResultFailure.manualReadNotice` は、証跡収集が付けた包み（`evidenceId` と `output` を持つオブジェクト）の場合だけ `output` の内側を取り出し、その文字列が固定形式の上限超過結果と完全一致するか確認するようにした。包みの判定にも固定形式の完全一致以外の材料は使わず、本文やパスを停止判定に使わない。`ToolLoopSupport.BudgetClosedCallback`・`BoundedToolLoop`・`StagnationChatModel` は同じ `manualReadNotice` を通るため、証跡収集ありでも後続ツールの `executed:false` 記録と固定案内でのターン終了が効く。
- 証跡収集ありの経路でも、後続ツールは実行されず、モデル呼び出しは初回のみ、利用者向けの固定案内（`推定トークン` と `新しいメッセージ` を含み、`evidenceId` や生の失敗 JSON を含まない）で子の実行を終えることを確認した。

#### 追加した回帰テスト（証跡収集あり経路）

- `SubAgentRunnerTest.evidenceCollectionStillEndsTheChildTurnOnAResultBudgetFailure`（`evidenceTools: [readMultiFile]` の定義で上限超過を返し、後続ツールの実行0件・モデル呼び出し1回・修復0回・固定案内で FAILED 終了になること）

### 再々々レビュー指摘への対応（証跡上限の境界・2026-12-31）

再レビューで「証跡がすでに64件ある場合、実際の上限超過結果を受け取っても、停止判定に届く前に証跡の保存処理が `IllegalStateException` を投げ、子の最終結果が `INTERNAL_ERROR` になって固定案内が失われる」と指摘された分の対応。

- 原因: `SubAgentEvidence.capture` は観測内容が64件に達していると、結果の内容にかかわらず `IllegalStateException` を投げていた。上限超過の固定結果が届いた場合も停止判定（`FileResultFailure.manualReadNotice`）へ届く前に例外となり、`LocalDelegationFailure.describe` の `INTERNAL_ERROR` に化けていた。
- 対応: `FileResultFailure.isFixedBudgetFailure` を追加し、証跡が上限に達している場合も、固定形式の上限超過結果（証跡の包みは調べない完全一致）だけは証跡へ数えずそのまま返すようにした。観測内容の上限は64件のまま維持し、固定結果以外は従来どおり `IllegalStateException` とする。返された固定結果は `ToolLoopSupport` / `BoundedToolLoop` の停止判定に届き、後続ツール・追加モデル呼び出しへ進まず、利用者に新しい入力を求める固定案内で子の実行を終える。固定案内に本文・パス・資格情報は含まれない。

#### 追加した回帰テスト（証跡上限の境界）

- `SubAgentRunnerTest.evidenceLimitStillPassesTheFixedBudgetFailureToTheStopCheck`（64件の証跡がたまった状態で、固定形式の上限超過結果だけは記録せずそのまま返り、他の結果は従来どおり上限として拒否されること）
- `SubAgentRunnerTest.fullEvidenceStillEndsTheChildTurnWithTheResultBudgetNotice`（64件の証跡がたまった状態で65件目に上限超過が返っても、`INTERNAL_ERROR` にならず固定案内で FAILED 終了し、モデル呼び出し・ツール実行が65回で止まり、修復0回であること）

## 実装方針

1. `FileResultBudgetExceededException` に安全な `Diagnostic`（Stage、Limit、計測値、結果件数、Axis）を持たせ、本文や機密情報を例外メッセージへ含めない。
2. `FileResultBudget` / `SearchResultBudget` / `FileResultTokenPager` / `Tools.boundedFileResult` で同じ型の例外と診断を返す。
3. `ToolEventCallbackDecorator` で読み取り・検索の両方を同じ仕組みで短い JSON 失敗結果（`error`、`tool`、`limit`、`message`、`guidance`）に変換し、権限・キャンセル・期限・制御失敗は変換せず伝播させる。TOOL_FAILED イベントには診断を記録する。
4. 読み取り要求全体が上限超過になった場合、`ToolLoopSupport` は同一応答の後続ツールを `executed:false` として記録し、`StagnationChatModel` は利用者への案内を返してターンを終了する。利用者が条件を絞って新しいメッセージを送るまで待機し、自動再実行は行わない。
5. PR #824 の利用者向け表示（`FileResultBudgetMessage`）を維持し、診断がある場合は超過した制限軸を追加表示する。計測値や内部例外の本文は表示・公開しない。

## 検証結果

| 検証 | 結果 |
| --- | --- |
| `./mvnw.cmd -q -DskipTests compile` | 成功 |
| `./mvnw.cmd -q test`（fast 既定対象） | 成功（終了コード 0）※指摘対応後の再実行を含む |
| 対象テスト（`FileResultBudgetDiagnosticsTest`、`FileReadResultBudgetIntegrationTest`、`ToolEventCallbackDecoratorTest`、`ToolLoopSupportTest`、`ShellWebHistoryIntegrationTest`、`ShellAgentEventRendererTest`、`SseControllerTest`、`WebApiEventDtoTest`、`FailureDiagnosticsTest`、`StagnationChatModelTest`） | 失敗 0（終了コード 0） |
| 指摘対応後の対象テスト再実行（`ToolLoopSupportTest`、`StagnationChatModelTest`、`ToolEventCallbackDecoratorTest`、`FileResultBudgetDiagnosticsTest`、`FileReadResultBudgetIntegrationTest`） | 失敗 0（終了コード 0） |
| `./mvnw.cmd -q -Pquality verify -DskipTests "-Dspotless.check.skip=true"` | 成功（Checkstyle / SpotBugs 通過） |
| `./mvnw.cmd -q spotless:check "-DspotlessFiles=src/main/java/dev/mikoto2000/rei/toolcontract/FileResultBudgetMessage.java"` | 成功（変更対象ファイルの Spotless 通過） |
| 指摘対応後の変更ファイル5件の `spotless:check` | 成功 |
| 再レビュー対応後の変更ファイル7件（新規 `BoundedToolLoopBudgetNoticeTest` を含む）の `spotless:check` | 成功（`spotless:apply` で整形後） |
| 再レビュー対応後の対象テスト（`BoundedToolLoopBudgetNoticeTest`、`ToolLoopSupportTest`、`SubAgentRunnerTest`、`StagnationChatModelTest`） | 終了コード 0（整形前後で計3回実行。Maven の標準出力は UTF-8 として読めないため、合否は終了コードで確認） |
| 証跡収集あり経路の対応後の対象テスト（`SubAgentRunnerTest`、`ToolLoopSupportTest`、`BoundedToolLoopBudgetNoticeTest`、`StagnationChatModelTest`、`FileResultBudgetDiagnosticsTest`、`-Pintegration`） | 成功（91件、失敗・エラー・スキップ各0。`SubAgentRunnerTest` は40件。Maven ログの `Tests run` 行で件数を確認） |
| 証跡収集あり経路の対応後の変更ファイル（`FileResultFailure.java`、`SubAgentRunnerTest.java`、`StagnationChatModelTest.java`）の整形 | 成功（`spotless:apply` で整形後、全体 `spotless:check` の残りは差分外 `WindowsShellExecutionTest.java` の既存指摘のみ） |
| 全体 `spotless:check` | 差分外の `WindowsShellExecutionTest.java` に既存の書式指摘があり失敗（対象外ファイルは変更せず復元） |
| `git diff --check` | 成功 |
| 証跡上限の境界対応後の対象テスト（`SubAgentRunnerTest`、`ToolLoopSupportTest`、`BoundedToolLoopBudgetNoticeTest`、`StagnationChatModelTest`、`FileResultBudgetDiagnosticsTest`、`-Pintegration`） | 成功（終了コード 0。Maven の標準出力は UTF-8 として読めないため、ログへ出力して終了コードで確認） |
| 証跡上限の境界対応後の変更ファイル（`FileResultFailure.java`、`SubAgentEvidence.java`、`SubAgentRunnerTest.java`）の `spotless:check` | 成功（終了コード 0） |
| 証跡上限の境界対応後の `git diff --check` | 成功（終了コード 0） |

- 合成データでメタデータのみ・本文ありの上限超過、バイト／トークン／両方の制限軸を個別に確認するテストを追加・復元した。
- ツール間の不整合（読み取り・検索の両方で同じ結果契約）と、キャンセル・期限・権限拒否・無関係な IO 障害を上限超過として隠さないテストを確認した。
- 正常系の小規模読み取り・検索、`truncated` / `nextRead` による省略の識別は既存テストと統合テストで確認した。

## 未確認事項

- 本番ログでの実データ再現と、実モデル・実サービスを用いた再現は未実施。
- 独立静的レビューで指摘された2件（検索の上限超過で同じ Run が継続する経路、先行ツールの外部応答待ちによる新規入力なしの再開）は修正と回帰テストを追加した。再レビューは未実施。
- full プロファイル（`./mvnw.cmd test -Pfull`）の全体回帰は実行したが、Surefire のレポートが `DelegationShellIntegrationTest` / `LocalStreamUsageTest` 付近で更新されなくなり、Maven の出力取得も UTF-8 読み取り失敗となって終了コードを確認できなかった。プロセスを停止したため full 回帰の合否は未確認。fast 既定対象（`./mvnw.cmd test`）は指摘対応後も終了コード 0 で成功している。
- 旧SSE表示の回帰テストの一部（独立レビューで未確認と指摘）は今回の対応では追加確認しておらず、未確認のまま。
- 再レビュー対応（補助エージェント経路）のテスト合否は、Maven の標準出力が UTF-8 として読めないため終了コード 0 で確認した。`target/` はプロジェクトの検索対象外のため Surefire XML の件数確認は行っていない。
- 補助エージェント経路（`BoundedToolLoop` / `SubAgentRunner`）の実モデル・実ツールでの実行確認は未実施で、モックによる回帰テストのみ確認した。
- main 統合後の CI 確認は未実施（独立した担当への委譲経路がこの実行環境にないため、最終回答でも未検証として明記する）。
- 証跡上限の境界（証跡64件＋上限超過）はモックによる回帰テストのみで確認し、実モデル・実ツールでは未確認。再レビューも未実施。
