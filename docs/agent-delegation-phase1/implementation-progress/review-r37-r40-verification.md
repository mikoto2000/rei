# Phase 6 レビュー対応の検証

対象は `codex/agent-delegation-review-r37-r40` の `e18b363687eb7212e065414d0e376968c21ce770`。プロダクションコードの先端もこの検証対象に含まれる。Windows x64、JDK 25、SQLite と別 Connection の承認 DB、固定 Snapshot、loopback の登録・モデル、RPC fixture を使った。過去の [Phase 6 検証](phase-06-verification.md) は元の SHA の結果として保存している。

## 再現と結果

```powershell
$env:JAVA_HOME = 'C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX = '<検証済みの Windows x64 Codex 0.162.1 の絶対パス>'
.\mvnw.cmd '-Pfull,quality' verify
.\mvnw.cmd -f terminal/pom.xml test
```

| 検証 | 最終結果 |
| --- | --- |
| Backend 全体、ArchUnit を含む | 9,983 件中 9,973 成功、失敗 0・エラー 0・Skip 10。前回から試験と成功が各 14 件増えた。 |
| 関連テストの独立実行 | 76/76 成功。製品シェル 26（App Server 20、既存 HTTP 5、設定 1）、RPC 21、起動前受付 3、管理設定 10、プロセス期限 4、SQLite lease 等 12。 |
| Plan HTTP・Local | 全体回帰で `PlanHttpIntegrationTest` 3 件、`PlanHttpOperationTest` 1 件、`DelegationServiceTest` 3 件、`SubAgentRunnerTest` 38 件などが成功。 |
| 軽量 CLI | rei-cli 218、rei-launcher 6。合計 224/224 成功、失敗・エラー・Skip 0。 |
| 静的品質・package | ArchUnit PASS、全体 Spotless 対象 Java 3,502 ファイル・違反 0、Checkstyle 違反 0、SpotBugs 指摘 0・解析エラー 0。Spring Boot JAR を生成し、Maven verify は 34 分 40 秒で成功。 |
| Windows・Native 設定 | Windows x64 Codex 0.162.1 の SHA-256 を前回の検証値と照合。ダミー登録の実プロセス試験 2/2 成功。Native ヒントは本番 JSON 280 エントリ・37 クラス・Picocli フィールド 69・record 4 型、試験 JSON 16 エントリ・7 クラス・フィールド 21 をコンパイル済みコードと照合し不足 0。Native バイナリ生成は検証範囲外。 |

Skip 10 件は任意ベンチマーク入力 7、WSL の実行物指定 1、文書レンダラー用 PlantUML JAR 1、公式休日 CSV 1。Maven full は別タグの live を除外する。実アカウント、外部推論、請求、本番 DB を使っていない。

ログはこの Worktree の `target/r39-e18b36368-verify.log` と `target/r39-e18b36368-cli.log`。Native の検査は `python -B target/r39-native-audit.py`。文書 15 件の相対リンク 174 件（うち見出し参照 28 件）と Git の空白エラーを検査し、問題 0 件。専用 Worktree は `C:/Users/mikoto/.codex/worktrees/agent-delegation-review-r37-r40/rei`。

## R39 の特性化と障害試験

| 入力・障害 | 観測する契約 |
| --- | --- |
| 既存 lease に対し別 Connection から期限ちょうどに renew。停止後に元 owner・epoch で renew | いずれも拒否。新しい App Server 経路は計画・承認の残時間内で一度取得する。 |
| 管理設定、Role、Policy が既定のまま | 実行中の `attempt show` の期限は 120 秒後。仮想時刻を 75 秒進めても正常に採用し、同じ計画は再発行できない。 |
| 管理者 60 秒／Role 55 秒／Policy 45 秒がそれぞれ最短になる三構成 | 実際のホスト期限を確認し、境界で interrupt、未採用・UNKNOWN、相関済み終端と使用量の保護保存を確認。 |
| 計画の作成から 260 秒後、各設定は 600 秒 | 実行直前にモデルカタログを明示更新すると、残る許可は 40 秒。準備済みの承認と計画が切れる時点を越えて待機・採用しない。 |
| 別 DB で承認を取消した poll から終端が返り、その後に使用量が届く | 取得済みフレームも再確認し、証拠専用に保存する。終端の後の累積 34 を保存し、成果は採用しない。 |
| turn の受領後、Latch で応答を保留したままホスト時計を進める | Shell の完了待ちが独立して期限を迎え、worker の応答前に UNKNOWN を返す。応答解放後も採用・再送なし。 |
| RPC の時刻を handshake、次の RPC、turn 待機で期限まで進める | 各段階で同じ予算が尽き、セッションを閉じる。発行済み turn は interrupt を要求し、結果不明を保持する。 |
| ワーカーの受付前に期限切れ／停止 | Runtime 用トークンの貸出・更新やプロセス起動より前に TIMEOUT／CANCELLED を返す。Provider client と launcher の呼び出しはいずれも 0。 |
| 設定バインド・OS probe・非回帰 | 既定 10 分、有効な 30 分と不正な 0・負値・30 分超過、起動時版照合の最大 10 秒、既存 HTTP と Local の契約を既存テストでも検査した。 |

特性化は `SqliteDelegationLedgerTest`。Red では追加した期限・取消シナリオを含む 19 件のうち 6 件が失敗した。付随する調査で、計画とは別に登録世代付きのモデルカタログが 60 秒で失効することを確認した。遅延実行の fixture は正式な CLI の refresh を行い、製品のカタログ制限を維持した。さらに、ワーカーが待機中に失効・停止した際の受付テストで 3 件の Red を確認し、トークンの貸出・更新より前に遮断した。中断した旧候補の全体検証は集計に含めていない。

## 変更範囲と自己レビュー

- R39 の製品変更は `PlanShellExecution`、`AppServerSnapshot`、`ManagedAppServerTurn`、`PlanAppServerRpc`、`DelegationApprovalPort`、`ToolApprovalRepository`、`SqliteDelegationLedger`、`PlanAttemptAdministration`。設定 schema と DB schema は従来のものを使用する。Shell の取得・待機、承認所有 DB の読み取り、送信／採用 fence、終端と使用量の相関を再確認した。
- 追加・変更したテストは `SqliteDelegationLedgerTest`、`PlanShellExecutionTest`、`AppServerTurnFixture`、`ManagedAppServerTurnTest`、`PlanAppServerRpcTest`。時間は AdjustableClock・単調時計・Latch で制御する。
- 更新した文書は次表のとおり。過去の回帰結果は元コミットの記録として保持した。
- Phase 6 の品質負債解消基準は `ce631c7c52eb09c8d867bbe9186ae3c8bac3d322`、以前の最終検証実装は `cfc07c86b46df86d2ff3dc634516b5d0391b234d`、今回の作業起点は `0ef083466006b2e7964065652b3bbbe8a96f21d3`。開始・最終検証前・提出前の `origin/main` は `9d281389953a1549bf0d89dafdfb778ecfa0701b` で作業基準に含まれる。
- コミットは `ae4d77bee`（R37）、`495a4ee32`（R39 特性化）、`b8dc1a82f`（R38）、`7c0b01275`（R40）、`2f31fd97d`（R39 製品修正）、`609ab03c8`（R39 テストと運用文書）、`e18b36368`（待機中に失効したワーカーの資格情報取得を遮断）の順。最終の文書コミット SHA は提出時の HEAD。

| 変更した文書 | 対象 |
| --- | --- |
| 入口と記録 | [設計索引](../README.md)、[進捗索引](README.md)、[Phase 6 の運用](phase-06.md)、[共通化の引き継ぎ](phase-06-backend-sharing.md)、[R37〜R40 の判断](review-r37-r40.md)、本検証記録 |
| 設計とロードマップ | [Backend SPI](../phase1-d/backend-spi-design.md)、[Capability](../phase1-d/capability-contract.md)、[実装順序](../phase1-f/implementation-roadmap.md)、[Live／Copilot](../phase1-f/live-and-copilot.md)、[テスト戦略](../phase1-f/test-strategy.md) |
| 実装依頼書 | [Phase 6](../phase1-f/implementation-briefs/phase-06.md)、[Phase 7](../phase1-f/implementation-briefs/phase-07.md)、[Phase 8](../phase1-f/implementation-briefs/phase-08.md)、[Phase 10](../phase1-f/implementation-briefs/phase-10.md) |

## 完了判定

R37（暫定制限と Phase 8／10-D のレビュー条件）、R38（次の Backend の実利用箇所で比較）、R39（期限と失効の改善）、R40（実体同一性の調査と有効化条件）、品質、Phase 6 の独立レビュー対応をそれぞれ PASS とする。Phase 7・10-A〜C の Tool-free 経路は着手可能。R37・R38・R40 の後続作業、実アカウントでの利用権・課金検証、実環境での配布物同一性は今後の有効化条件として残る。追加の利用者判断はない。今回の作業は専用ローカルブランチへのコミットまでとし、後続フェーズの実装には着手していない。
