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
| `./mvnw.cmd -q test`（fast 既定対象） | 成功（終了コード 0） |
| 対象テスト（`FileResultBudgetDiagnosticsTest`、`FileReadResultBudgetIntegrationTest`、`ToolEventCallbackDecoratorTest`、`ToolLoopSupportTest`、`ShellWebHistoryIntegrationTest`、`ShellAgentEventRendererTest`、`SseControllerTest`、`WebApiEventDtoTest`、`FailureDiagnosticsTest`、`StagnationChatModelTest`） | 失敗 0（終了コード 0） |
| `./mvnw.cmd -q -Pquality verify -DskipTests "-Dspotless.check.skip=true"` | 成功（Checkstyle / SpotBugs 通過） |
| `./mvnw.cmd -q spotless:check "-DspotlessFiles=src/main/java/dev/mikoto2000/rei/toolcontract/FileResultBudgetMessage.java"` | 成功（変更対象ファイルの Spotless 通過） |
| 全体 `spotless:check` | 差分外の `WindowsShellExecutionTest.java` に既存の書式指摘があり失敗（対象外ファイルは変更せず復元） |
| `git diff --check` | 成功 |

- 合成データでメタデータのみ・本文ありの上限超過、バイト／トークン／両方の制限軸を個別に確認するテストを追加・復元した。
- ツール間の不整合（読み取り・検索の両方で同じ結果契約）と、キャンセル・期限・権限拒否・無関係な IO 障害を上限超過として隠さないテストを確認した。
- 正常系の小規模読み取り・検索、`truncated` / `nextRead` による省略の識別は既存テストと統合テストで確認した。

## 未確認事項

- 本番ログでの実データ再現と、実モデル・実サービスを用いた再現は未実施。
- full プロファイル（`./mvnw.cmd test -Pfull`）の全体回帰は実行したが、Surefire のレポートが `DelegationShellIntegrationTest` / `LocalStreamUsageTest` 付近で更新されなくなり、Maven の出力取得も UTF-8 読み取り失敗となって終了コードを確認できなかった。プロセスを停止したため full 回帰の合否は未確認。fast 既定対象（`./mvnw.cmd test`）は終了コード 0 で成功している。
- 独立レビューおよび main 統合後の CI 確認は未実施（独立した担当への委譲経路がこの実行環境にないため、最終回答でも未検証として明記する）。
