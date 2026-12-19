# R41〜R45 実装レビューの検証記録

## Git と対象範囲

| 対象 | 識別子 |
| --- | --- |
| 作業開始時の origin/main | `0072e9253f102747df944b727a3caf3b59930cf8` |
| レビュー済みブランチ先端と作業基準 | `0f49688c05c97cb88872a315a93b1de535e077b3` |
| 前回の A〜C 検証対象コード | `f2edeb95fe14c99058fc240f7675ca968d5fa768` |
| 今回の最終検証対象コード・テスト | `adde82ac0907522660e43abd161ae1174bfadee6` |
| 専用ブランチ | `codex/agent-delegation-review-r41-r45` |
| 専用 Worktree | `C:/Users/mikoto/.codex/worktrees/agent-delegation-review-r41-r45/rei` |

最初に fetch --prune し、レビュー対象以降の実装ブランチの追加コミットは 0 件。main はレビュー済み先端の祖先、A〜C の先端は main 未統合だったため、両方の履歴を含む先端から分岐した。main 固有コミット 0、実装ブランチ固有 8、ツリー差分 53 ファイルを確認した。別途のマージや二重適用は不要だった。Phase 2〜6、R33〜R40、通常チャットと /resume の実装を継承した。検証前にも fetch して基準を照合した。

## 再現と Red → Green

Windows x64 は JDK 25。A〜C の[固定配布物とハッシュ](phase-10-a-sdk-and-runtime.md)を事前配備する。REI_TEST_WINDOWS_CODEX は Phase 6 の Windows x64 非回帰用。Copilot の実プロセスには無認証の handshake・状態照会のみを行い、推論の試験は公式 Java SDK と専用 stdio Fixture で実行する。

```powershell
$env:JAVA_HOME = 'C:/Java/jdk-25'
$env:REI_TEST_WINDOWS_CODEX = '<検証専用 Codex 実行体の絶対パス>'
$runtime = '<検証済み win32-x64 ディレクトリの絶対パス>'
$tree = 'bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$runtime" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
```

| 障害を入れた境界 | 修正前の確認と最終検証での観点 |
| --- | --- |
| SDK idle と例外完了 | 製品 16 条件中 9 件が Red。idle 後の usage・追加 call、Permission・stop・失効後の遅延系列、異なる sourceSessionId、従来の per-call 値の確定扱いを検出。 |
| SQLite 復元と別名 | R43 の単独試験が Red。別名の activation が成功した。現在は同じ支払主体の世代・経路ローテーションを許し、新スコープを旧 DB 復元後も拒否する。Account ID・profile・資格情報・認証世代・route が異なる同一 payer の scope も検査した。 |
| 順不同の会計 | checkpoint と per-call の両方で、sequence 3 の後に 1 を流すと旧実装が 1 へ戻る Red を確認。別 event ID の同一 API call、同一 event UUID の重複、usage 欠損、別 Session と余分な turn を含めた。 |
| 終端・採否と停止 | Fixture は受付と abort の RPC を同期点にする。承認 DB の取消、資格情報更新、Clock による期限超過、手動 stop で元 Session の遅延使用量・aborted idle を残し、再採用・再送を拒否する。SQLite を開き直し show/reconcile、usage/exposure/holds を製品 CLI から照合する。 |
| 自己レビュー | nested providerModelMetrics の追加呼び出し、Fusion、候補と usage の API call 不一致を追加。修正前は 27 条件中 3 件で成果を採用して Red。正常 model.call 系列と idle 後の再開始も Fixture に加えた。強制 close 境界の隔離は、元 instance/発行 epoch の検査、採用済み参照の保全、照合対象曝露の再表示を確認する。idle の直後に stdio が閉じると旧コードが採用する単独 Red も再現。最終コードは SDK の getState により UNKNOWN・既観測使用量と曝露を保ち、同じ製品試験が Green。 |
| 品質ゲート | 中間版の SpotBugs が広すぎる例外の再送出を 1 件指摘。finally で拒否・abort・有限観測を実行し、元の例外を維持する構造に修正した。中断した中間版の回帰結果は最終集計から除外する。 |

WSL2 Ubuntu 24.04/Linux x64 は最終対象のコンパイル済みコードを JUnit Platform で実行。テスト用 home と空の環境から開始し、公式 linux-x64 配布物 SHA-256 `8b18fbe9b69a2e635923c212121be0a5446257ea362fdc4211d29542034f5c76`、配置ツリー `93f92741e22b56c57172fe1d63e3875011fccfe0fa97cd25c20ba4b2d372defd` を照合する。初回は Windows マウント上のクラスを直接読み、41 件中 39 件成功・2 件失敗。tail EOF の試験は送信前の CREATE_INTENT で終了し、正常系も UNKNOWN になった。同じビルドの classes/test-classes を SHA-256 `64f92211454ac512194bc28eeee7a35b8ca4bfb53f1777c241a7c12daf47702f` の ZIP にまとめ、Linux 側の専用一時領域に展開して再実行した。依存物・テスト条件・期限を変えず **41/41 成功**（56.224 秒）。初回失敗の厳密な原因は未特定。固定タグと配布 sources JAR の Session、Client、プロセス管理、idle、usage、shutdown、会計識別子、認証結果の 8 ファイルは改行を正規化して一致した。

最終 WSL 試験の起動コマンドは以下。専用 Worktree の target に置いたランナーは compile 済みの 2 ディレクトリと事前解決済みの依存を使用し、作成した Linux 一時ディレクトリを終了時に削除した。

```powershell
wsl.exe -d Ubuntu-24.04 --cd /tmp --exec /usr/bin/env -i PATH=/usr/bin:/bin /usr/bin/python3 -I /mnt/c/Users/mikoto/.codex/worktrees/agent-delegation-review-r41-r45/rei/target/r41-linux-local.py
```

Linux 側のチェックアウトで再現するときは [A〜C の Maven 検証手順](phase-10-a-c-verification.md#再現) の対象を `CopilotRuntimeTest,CopilotManagementTest,PlanShellExecutionTest#copilotUsesApprovedSnapshotAndRetainsUncertainCharges+copilotDisconnectAfterIdleKeepsEvidenceAndExposure` にする。

## 変更箇所

| 対象 | ファイル・内容 |
| --- | --- |
| 実行・会計 | `CopilotTurn`、`CopilotSnapshot`、`SqliteDelegationLedger`、`PlanAttemptAdministration`、`PlanBudgetManagement`。既存 schema 33 の所有関係を利用し、CLI でも小計・確定不明・採否を区別する。 |
| 有効化 | `CopilotEvidence`、`PlanRouteWitness`。配備証拠の追加と支払主体の新旧スコープ競合の拒否。SDK・Runtime version、YAML schema、Native 設定、DB migration に変更なし。 |
| テスト | `CopilotRuntimePeer`、`CopilotRuntimeTest`、`CopilotManagementTest`、`PlanShellExecutionTest`、`SqlitePlanDispatchOwnershipTest`。実 SDK、制御した RPC、元の SQLite 台帳を利用した。 |
| 文書 | [判断の正本](review-r41-r45.md)、本記録、[設計索引](../README.md)、[進捗索引](README.md)、[10-A](phase-10-a-sdk-and-runtime.md)、[10-B](phase-10-b-administration.md)、[10-C](phase-10-c-fixed-snapshot.md)、[R38](phase-10-backend-sharing.md)、[Capability](../phase1-d/capability-contract.md)、[ライフサイクル](../phase1-d/execution-lifecycle-integration.md)、[ロードマップ](../phase1-f/implementation-roadmap.md)、[Phase 7](../phase1-f/implementation-briefs/phase-07.md)・[8](../phase1-f/implementation-briefs/phase-08.md)・[10](../phase1-f/implementation-briefs/phase-10.md)・[11](../phase1-f/implementation-briefs/phase-11.md) の依頼書、[Live 有効化](../phase1-f/live-and-copilot.md)、[テスト戦略](../phase1-f/test-strategy.md)、[利用者向け案内](../../subagents.md)。 |

実装コミットは順に `dbb296faa`（RPC Fixture）、`4b1187218`（後着観測と採否）、`45e6b8f21`（課金主体と有効化）、`029d4c184`（Native 拒否の試験）、`57c8c3376`（追加呼び出しの照合）。判断文書は `ec732b6c1`、`0d7656c8a`、`a8f07464e`、`74f037141`、`78770a022` の順。その後の最終コードは `adde82ac0`（idle 直後の通信断）。提出 HEAD はこの検証記録を含むブランチ先端と提出メッセージに示す。

## 最終検証

| 対象 | 最終コードの結果 |
| --- | --- |
| Windows Backend 全体 | 1,526 suites、10,026 件。成功 10,016、失敗 0、エラー 0、Skip 10。Skip の ID・理由は既存の想定リストと一致。 |
| 製品経路 | Copilot 30/30。これを含む PlanShellExecutionTest 56/56。SDK 6/6、管理 5/5。公式 Windows Runtime の無認証 handshake を含む。 |
| 既存経路と SQLite | PlanHttpOperation 1、ManagedPlanPreparation 3、PlanAppServerRpc 21、Local を使う SubAgentRunner 38 と DelegationShellIntegration 1、SqliteDelegationLedger 12、SqlitePlanDispatchOwnership 6 を含む全体回帰が成功。 |
| WSL2 Linux x64 | Linux 一時領域の最終クラスで 41/41。失敗・エラー・Skip 0。stdio EOF、Permission・stop・失効後の会計、公式 Runtime の起動・終了を含む。上記の初回失敗を別記した。 |
| 軽量 CLI | rei-cli 218/218、rei-launcher 6/6、計 224/224。失敗・エラー・Skip 0、独立 reactor の verify 成功。 |
| 品質とパッケージ | アーキテクチャ試験 7 件成功。Spotless 3,518 ファイル・要修正 0、Checkstyle 0、SpotBugs 0・解析エラー 0。CI スクリプトで XML のバージョンと解析状態も合格。Spring Boot JAR に copilot-sdk-2.0.12.jar を確認。全体 Maven verify は 29 分 38 秒で成功。 |
| Native 設定 | main JSON 288 項目、command 37・picocli field 69・record 12。test JSON 16 項目、command 7・field 21。最終バイトコードとの照合に成功。Native 実バイナリ生成・実行は未検証。 |
| 文書・Git | 更新文書 18 件の相対リンク 212 件（見出し参照 35 件）で不整合 0。git diff --check も成功。最終 fetch 後の origin/main は `0072e9253f102747df944b727a3caf3b59930cf8`、レビュー済み先端にも追加変更なし。 |

専用 Worktree の `target/r41-adde82ac0-verify.log`、`r41-adde82ac0-cli.log`、`r41-adde82ac0-wsl.log`（初回）、`r41-adde82ac0-wsl-local.log`（最終）、`r41-adde82ac0-native.log` と Surefire・静的解析の XML が実行記録。WSL2 の Windows マウントからの初回起動時間には再現性の制約がある。両 OS とも実アカウントでの推論・課金は実施していない。

## 判定と提出範囲

| 項目 | 判定 |
| --- | --- |
| R41 | **PASS**。実 SDK で後着会計・終端と候補を分離し、停止済み・異常・切断での不採用を確認。完全配送や Provider の課金確定の保証はない。 |
| R42 | **PASS（今回の範囲）**。現在の cleanup の限界を調査し、有効化証拠に異常終了回収を追加。OS ごとの強制終了・電断・資格情報の実証は実配備前。 |
| R43 | **PASS（今回の範囲）**。新スコープへの迂回を再現して閉じた。同じ witness 配備の別主体を許すには、安定識別または正規の lineage 移行が必要。 |
| R44 | **PASS（今回の範囲）**。JVM 限定、Native での起動前拒否を確認し、Phase 11 の配布判断を明記。 |
| R45 | **PASS（今回の範囲）**。静的収集・明示メタデータ照会・人間の実証を分け、将来の診断・ひな形作成の課題を記録。 |
| 品質／Phase 10-A〜C | **PASS／PASS**。最終実装に対する回帰・品質ゲートを通過し、独立レビュー対応を完了した。 |
| 実環境 | **NOT READY**。実権利・課金、OS 隔離、Provider 側の一回性・停止、異常終了回収、課金主体移行の配備別証拠が必要。ARM64、Native 実バイナリも未検証。 |
| Phase 7 | **別依頼で着手可**。今回は既存の利用者判断を維持し、後続フェーズは未着手。追加の利用者判断はない。成果は専用ブランチのローカルコミット。 |
