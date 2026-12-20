# Phase 9-A　独立レビュー R113〜R117

[検証記録](review-r113-r117-verification.md)・[実行手順](phase-09-a-inventory.md)・[初回提出時の証拠](phase-09-a-verification.md)

対象は管理権のある運用者が用意した静止コピー。既存の JVM 入口、標識、私有権限、SQLite メモリ画像、query_only、前後の媒体照合、出力の機密制約を維持する。SQL は固定し、媒体から読み取ったパス・コード・ビューを実行しない。診断は集計のみ。件数の一致から復元可能とは判定しない。

## R113　使用量の単位

[UsageInventory](../../../src/main/java/dev/mikoto2000/rei/subagent/inventory/UsageInventory.java) は [予算照会](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanBudgetManagement.java)・[親の診断](../../../src/main/java/dev/mikoto2000/rei/storage/ParentDiagnostics.java) を参照する。以前の集計は全 journal を一つの SQL で結び、一表の欠損で他の小計も失っていた。現在は表ごとに可用性を判定し、operation と plan_ref、epoch を対応させる。集計先は JSON の data.accounting。観測のある範囲だけを示し、記録がない Backend の利用実績は断定しない。

| 集計先 | 観測トークンの出所 | 不明・拘束の扱い |
|---|---|---|
| LOCAL | attempt がなく local_calls=1 の親受付ごとに local_tokens | usage-v2/ より前、値なし、local_unknown は未確認。metrics.localUnknown はこの件数。外部の合計に足さない |
| HTTP | 通常 Plan・固定レビューの操作行 observed_tokens | 未報告の操作は不明。記録ありでも請求の確定を意味しない |
| APP | App Session の累積 observed_tokens、なければ同一操作の台帳値 | 記録行欠損・台帳未報告・値の矛盾は未確認。異なる値は JOURNAL |
| HOST | 親の App Session の累積値だけ。子応答の内数を足さない | [R93〜96](../../agent-delegation-phase8/implementation-progress/review-r93-r97.md)。独立連鎖の一致は未検証。親子とも終端でも attempt ごとに使用量不明1、曝露は操作行数と2の大きい方を拘束 |
| COPILOT | Session の observed_tokens | 部分観測。旧記録でも未確定。afterClose の矛盾は終端後も曝露に含む |
| CLI、CLAUDE | 各 process の subtotal | 送信回数や内部課金は不明。台帳の複製を足さない |
| UNVERIFIED | 該当なし | owner 不明、未識別の形式、未来 epoch、異種・重複 journal 等は通常の小計から外す。原記録を保存して再照合 |

- operations は操作行数（LOCAL は呼出済み受付数）。observedSubtotal は token 単位の既知分。記録がなければ null または項目なし。明示的な観測ゼロと区別する。metrics.operationSubtotal は操作台帳の生の投影、operationUsageMissing はその NULL 行数で、Backend 別の小計に加算しない。
- usageUnreported は対象の記録はあるが使用量が得られない単位数。missingJournals は必要な Backend 行がない操作数。HOST の応答には別 turn の行を要求しない。表・列がなければ missing に記し、判定できない件数をゼロで埋めない。unattributedJournals は孤立・別種・重複等で帰属できない記録行数。journalConflicts は操作の帰属や数値の不整合。両者を加算しない。
- unknownUsage は不明・部分観測・矛盾のある単位数。unconfirmedExternal は未確認外部操作の拘束数。metrics の両値と小計は外部分のみ。通常は操作単位で POSSIBLE と Copilot の終了後矛盾を一度数える。HOST は [HostReceipts](../../../src/main/java/dev/mikoto2000/rei/storage/HostReceipts.java) と同じ4手掛かり（plan、call、原資の制限、親 authority）を個別に探す。独立領域の保存済み小計と停止をこの診断だけで確定できない。HOST と UNVERIFIED が重なる不整合時には安全側の拘束が重複し得る。実発行回数として使わない。
- certainty は REPORTED_ONLY または UNVERIFIED。exposure は LOCAL_RECORDS_ONLY または UNVERIFIED。いずれも請求額・外部停止・利用枠の回復を証明しない。部分復元や証跡不足では、既消費・不明・停止条件を元の単位で維持する。

## R114　成果と履歴

[Inventory](../../../src/main/java/dev/mikoto2000/rei/subagent/inventory/Inventory.java) の metrics で保全対象を探す。媒体や列の欠損は missing で確認する。複数条件が同じ版に該当するため、以下の数を合算して成果総数にしない。

| 対象 | 取得項目と数え方 |
|---|---|
| 旧レビュー | legacyReviewsStarted は STARTED、legacyReviewResults は result のある行。legacyReviewAmbiguous は未知状態・所有情報不足・成功時の結果欠損等 |
| 旧実装 | legacyClaims は claim_owner あり。legacyExecutionUncertain は EXECUTING、VERIFYING、UNKNOWN。legacyResultsAvailable は RESULT_AVAILABLE。legacyImplementationAmbiguous は未知状態や必要な所有・receipt 情報の欠損 |
| 旧結果の限界 | legacyAcceptance は常に UNVERIFIED。技術結果から評価・人間受領・Git 統合を推定しない。旧行があれば LEGACY_RESULT を残す |
| Review | id・rev ごとの最新 seq が REVIEWABLE なら pendingReviews。受領記録・欠損は reviewReceipts・reviewGaps で別集計 |
| 変更提案 | 一件置換と複数文書の PROPOSED は pendingChanges・pendingDocuments。適用途中・巻戻し途中・結果不明は uncertainChanges・uncertainDocuments。復旧し得る repository の取得メソッドは使わない |
| Implementation | id・rev ごとに ALLOCATING 以後を含む未統合版を unmergedRevisions に保全。allocatingRevisions は確保開始後 ALLOCATED なし。awaitingEvaluation は TESTED 後 EVALUATED なし、awaitingAcceptance は EVALUATED 後。採否済み・停止済みを待機対象から外す |
| Git | acceptedUnmerged は ACCEPTED があり MERGED なし。openCommitClaims・openMergeClaims は同じ版の後続確定がない claim 数。履歴は実体の証明に使わない。停止・却下でも未統合物の保全は継続 |

## R115　独立した三つの判断

1. data.comparison.changeBinding.equivalence は C の保存内容だけを判定する。[照合条件](phase-09-a-routes.md#候補の読み方と利用者判断) が全件成立したら EQUIVALENT、根拠不足は UNVERIFIED。旧新の実行者や別 ID 間の同一性は証明しない。
2. rehearsal はその内容の隔離比較に限る。C の全一件置換束縛、S40 または S43 の新規起源、世代1〜指定世代の COMPLETE、対象となる S の表・列と空の発行領域、観測された保留理由を検査する。孤立 alias、履歴、消費、受付、予約、親停止、Host、証跡の不一致は HOLD。M・W の未提供、C の別業務表の未提供、発行なしによる小計なしはこの限定比較の必須証拠に含めない。提供された証拠の不整合を無視しない。
3. 全経路の migration と設置全体の data.migration は無条件 HOLD。CANDIDATE は隔離比較だけに使う。書込み、評価、適用、移転、旧受付停止の権限を持たない。

metrics.migrationHistory は1から申告世代までの整数の完了番号の異なり数。migrationAnomalies は履歴総行数からこの値を引いた余剰（重複、未完了、範囲外等）の行数。履歴の欠番は前者と世代の差で検出する。現世代の完了行 migrations が1、欠番・余剰ともに0であることを求める。いずれかが不明または不一致なら ORIGIN で演習を保留する。

## R116 と R117

#725 により現行 S は43。CLI は1〜43を受け付け、未対応の将来世代は拒否する。[追加媒体](phase-09-a-storage.md)の4件数を contextSelections・legacySelections・selectionRebuilds・selectionTurnSources として世代に応じて記録する。現行で表が欠ければ候補は保留。本文・実パス・再構築状態・利用許可は推定しない。S40 の限定比較は維持、41・42 は正式な再現試験外のため HOLD。

正式スキーマと #720・#721・依存更新・#724・#725 の統合試験は[検証記録](review-r113-r117-verification.md)に記載。R117 は [#722](https://github.com/mikoto2000/rei/issues/722) に登録済み。[共通基盤 #716](https://github.com/mikoto2000/rei/issues/716) と測定条件を共有し、静止コピー固有の上限・照合時間・メモリを独立に扱う。性能は未実証。DB ごとに64 MiB、W 4,096 エントリ、SQLite 10,000 命令間隔で4,000回の上限を維持する。

## 保留と次工程

[Phase 8 限定範囲](../../agent-delegation-phase8/phase-08-final-assessment.md) の正式完了と [R1〜112 の証拠](../../agent-delegation-phase8/phase-08-evidence.md) を維持。R33・R62・R70、R101 案B、R106 案B、P8-U1=C、U1=B・U2=B・U3=B・U4=C は変更しない。#699、#701、#703、#704、#706、#707、#709、#713、#716 は継続。8-D 全体と旧機能全体は PARTIAL。production Host と実 Runtime 追加開示は無効、OS 強制隔離と Native 実バイナリは UNVERIFIED、実配備 NOT READY。Release U0・U1 は GO、U2・U3 と旧経路撤去は HOLD。U4・旧データ処分は HOLD で別承認。

9-B は未着手。独立 GO、main 統合、統合後 CI 成功を確認した後、対象と読取権限の確認、世代別対応表の承認、旧環境の隔離再現が必要。[18シナリオ](phase-09-a-scenarios.md) に原資・受領・Git の照合を引き継ぐ。今回の Git 操作は開発リポジトリのレビュー統合だけ。実 DB・支払・実資格情報・実行対象の repository に対する操作なし。
