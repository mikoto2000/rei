# 一件置換の保存内容と業務契約

[補足計画](phase-09-proposal-rehearsal-plan.md) · [実測](phase-09-proposal-scenarios.md) · [再判定](phase-09-c-readiness-reassessment.md)

**保存内容 EQUIVALENT、業務上 PARTIAL。** 同じ文書の同じ位置に同じ変更を意図したことは再計算できる。誰が何を頼み、どの指摘を認め、どちらの受付を再提示してよいかは二つの履歴が別々に決める。新規受付を相互に引き受けられるという主張は成立しない。

## 二つの製品経路

検証対象は 9-A [経路別評価](phase-09-a-routes.md) の `changeBinding` と、その供給元のうち旧 Codex の単発提案・8-E の固定レビュー一版だけ。現行 S43 の空の隔離設置、同一合成 Project、未コミットの docs/a.md に対し次を順に生成した。応答の文言と資料は試料。受付、UUID、承認処理、受領、保存・停止は実サービスの結果である。本人操作は試験が正規コマンドで代行し、実在ユーザーの意思を証明しない。

1. [固定側の試験](../../../src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java) の proposal を [Shell](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java) から実行。依頼、計画、承認、固定資料レビュー、本人受領、指摘指定、別計画、別承認、提案の順。Plan HTTP は loopback 限定。発行2回、S の terminal 2、完了 Attempt と消費済み承認各2、利用記録各34、Grant debit 0。C の DELEGATION_PREPARED と S の消費を別々に照合した。
2. [旧側の制御応答](../../../scripts/proposal/LegacyProposal.java) と [業務サービス](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java) を同じ Project・C で使用。名指しレビュー、別 Run の明示的な修正案依頼を実行。未指定の提案と同じ Run の再試行を拒否。executor は2回、external_reviews は SUCCESS 2行。実 Codex、外部 Session 継続、実課金は使わない。旧側に固定側の予約や承認を作り足していない。

## 束縛と履歴

- [照合](../../../scripts/proposal/dual.py)では、旧 SUCCESS の result.changeSetId と新 PROPOSE の result.change が異なる正規 UUID であり、両行が PROPOSED のまま対応することを検査。Project も UUID。絶対 root、相対 path、baseline、置換後本文と両本文の UTF-8 SHA-256 を照合。さらに Project、root、path、前後の SHA-256 をこの順に NUL 区切りで連結して SHA-256 を再計算した。UUID はこの提案 hash に含まれない。別設置・別 OS を同じ root とみなさない。
- 9-A の独立した read-only export も verifiedChangeBindings=2、C_PROPOSAL_DIGEST_ONLY。rehearsal と migration は共に HOLD。提案以外の実履歴を残した診断であり、承認済みの印ではない。
- 旧は previous → 同一 Project の成功済みレビュー、パス付き指摘1件、固有の session と異なる Run を検査。旧には固定 revision・同じ finding key・固定側の保護参照の保証がない。新は rev 1 の元 id と digest、finding、ACCEPTED の receipt、Job owner、Plan と Operation を保持。[元位置の照合](../../../scripts/proposal/ProposalHistory.java)では保護資料の path・原文・digest を再読し、応答の digest・参照・tokens、指摘と置換文、ReviewHistory.change が再計算する ID を含む固有の changeHash も検査した。両経路の指摘の意味同一性は仮定しない。
- 保存形式の共通部分は Change Set、来歴の保存形式は別。9-B 旧 B14 の非適格な試料を修正して同等扱いすることなく、個別の実測を追加した。採否の異なる証拠を同一 hash で集約しない。

## 操作の比較

|観点・分類|旧|固定|判断|
|---|---|---|---|
|主体・安全契約|当該 Run の現在の Project、実 root、provider と明示依頼を検査。履歴に session・run|local-shell、選択中の Project・root・session・profile と親、個別の子受付|同じ Project で session は別。旧の principal 対応、原資と新しい所有者の一致は証拠不足|
|利用者操作・業務前提|完了成功した元レビューを指定。通常のレビュー依頼では不可|受領済み最新版の rev・digest・finding を指定。受領前や旧 plan の流用は不可|新側の本人受領を代理作成しない。旧判断の相互変換機能なし|
|発行・安全契約|Run の一回性と委譲許可。固定側の別 ticket を要求しない|別計画、別の本人承認、実行時検査、予約・claim。再提示で新規発行なし|旧 Run の失効や中止を新 Plan の期限・停止と同一視できない|
|保存・機能差|対象パス内の一件を stageFix で保存。整理あり|固定本文を検査、同じ DataSource の取引内で reviewProposal を投影。整理なし|[境界 B07](phase-09-proposal-scenarios.md) で保存可否と残る行が異なる|
|受領・取消・期限|成功履歴と提案あり。新しい受領印や本人の適用判断はない|元レビューの受領と提案の保存は別。後者の receipt なし。停止後 CANCELLED、選択無効時に再実行不可|拒否・失効・期限超過や未受領を成功に変換しない。旧新対応の期限、却下済み案件移送は未証明|
|未統合・適用|提案の照会は可能。適用や採否は別操作|8-F の引き渡し・評価・採否・公開は別の権限|保持された未適用行に採用、commit、merge を推定しない。共通の再開操作はない|

旧新双方の `inspect` と `exportProposal` は同じ [TextChangeSetService](../../../src/main/java/dev/mikoto2000/rei/core/TextChangeSetService.java) を利用できる。固定履歴の詳細表示にはさらに現行の権限が要る。既存の共通読み取りに対して切替先となる別の受付は見つからなかった。
