# 一件置換の補足シナリオ B01〜B09

[計画](phase-09-proposal-rehearsal-plan.md) · [業務比較](phase-09-proposal-equivalence.md) · [保全](phase-09-proposal-recovery.md) · [再現と検証](phase-09-proposal-verification.md)

本表は今回の依頼第10節 の識別子。従来の [A の18条件](phase-09-a-scenarios.md)・[B の18件](phase-09-b-scenarios.md)の合否はそのまま。全行は製品 a4184a42c、検証 e050f574d、S43、Windows 11 x64 と WSL2 Linux x64 共通。各行の入力と実測を [Windows](phase-09-proposal-evidence/proposal-Windows.json) と [Linux](phase-09-proposal-evidence/proposal-Linux.json) の records.id に対応付けた。B09 は人が検査した開始条件の評価を表し、テストプロセスの終了値から推論しない。

## 試料と識別

[同一ビルド](phase-09-proposal-evidence/proposal-lock.json) の一つの batch に対し各 OS で一組ずつ Project・Run・UUID を新規生成。B01〜06・08 は同じ組。B07 は全16条件が独立した Project と SQLite。UUID と hash は合成試料だけを記録し、DB、認証ファイル、保護本文を配布しない。

|環境|旧 Change Set|固定 Change Set|共通 proposal_hash 先頭12桁|
|---|---|---|---|
|Windows|4916755a-8918-4ab7-9424-820754c8ba24|c3d15d87-c472-478e-8b66-40a06ffb7cf6|cbcae9442f63|
|Linux|3ecfdb55-6b4a-4fcf-a465-bcb608260112|fa0ffb23-3536-4594-8382-d9aec9b5f9a1|c8c193421cc9|

入力は合成リポジトリの docs/a.md、一件の全文置換（前後 SHA-256 先頭12桁 0682c5f2076f → 81e766d8978e）。B02 の完全な値は各 JSON に保存。B03 の history、findings、receipt、approvals、B06 の accounting は照合用のダイジェスト。第三者による署名ではない。

## 期待・実測

|ID・旧検証との対応|経路・媒体・事前条件|期待と実測、残る限界|判定|
|---|---|---|---|
|B01 A14/B14|空の S/C/M と合成 Git、Shell と旧 ExternalAgent|各経路が自分の条件を満たした時だけ保存。正規の独立2件、適用0。実 Runtime は未使用|PASS|
|B02 A14・R115|C の2行、固定元資料と保護応答、9-A Inventory|原文・置換文、baseline/proposed/proposal hash と UUID を検査。2行とも適格。復元後も参照一致。ID や同一の意思への変換不可|PASS|
|B03 A14/B14|旧 previous と固定 REVIEW rev 1・PROPOSE rev 1、S と C|元レビュー、指摘、受付、別承認を追跡。旧の名指しと新の本人受領は別の前提。比較完了、業務の部分一致のみ|PASS|
|B04 B10/14/17|停止済みの一式、Points と元位置の履歴読取|両 ID、全134表、初回64エントリを照合。別配置の起動拒否。元位置の監査は成立。復帰権は未証明|PASS|
|B05 B11・R119|同時 JVM、S/C/M 書込中、復元コピー C|別 JVM 74、3媒体それぞれ点の作成を拒否。未登録レビュー追記不可。一方で旧互換の同値 UPDATE は2行に到達。全 writer の再流入排除は不足|PARTIAL|
|B06 B12/14|旧同一 Run、新同一受付・plan、元位置で照会|旧再要求を拒否。固定側は既受領レビュー、同じ指摘の提案依頼と実行を再提示、追加保存・発行・引落なし。同文の別 UUID は保持。停止・失効時や証跡欠損は拒否。提案単体の本人受領はこの経路にない|PASS|
|B07 A14/B14 補足|TextChangeSetService と保存 repository、下表の全16条件|境界ごとに全残存列・診断・原文を照合。差を再現。フル容量の全業務フローの UX は対象外|PASS|
|B08 B10/17/18|受付済み・未適用2件、停止後の監督系列|旧点拒否。最新69エントリと11→12イベントを保全、再読・閉鎖後の復元でも一致。元担当の権限再開は立証できず|PARTIAL|
|B09 I1〜6|B01〜08 と既存の U1・8-E/8-F 境界|[操作別判定](phase-09-c-readiness-reassessment.md)。実装を追加できる独立受付なし|NOT_READY|

## B07　新規に1件を要求した後の行数

[検証コード](../../../scripts/proposal/ProposalLimits.java) は one.txt の一件置換を正規 propose で初期化し、最古の1行だけ時刻を離す。通常は PROPOSED、終端条件ではその行を正規 discard、保護条件ではさらに protectDiagnosed を前提として設定する。後者は保護中の行を模した repository 対照で、診断・修復全体の成功ではない。旧は propose、新は同じ DataSource の Spring 取引内で reviewProposal を呼ぶ。

|初期件数|最古行|旧|固定|
|---|---|---|---|
|0|なし|1|1|
|5|未処理|6|6|
|127|未処理|128|128|
|127|終端|127、1行整理後に追加|128、全件保持|
|127|保護済み終端|128|128|
|128|未処理|128、拒否|128、拒否|
|128|終端|128、1行整理後に追加|128、拒否|
|128|保護済み終端|128、拒否|128、拒否|

拒否は各条件で2回、いずれも `Change Set capacity reached; inspect existing proposals`。記録全列が不変。成功時も追加 ID と全残存行、保護を確認。[保存処理](../../../src/main/java/dev/mikoto2000/rei/core/TextChangeSetRepository.java)の旧整理対象は Project の直近100件外、guard なしの APPLIED/STALE/DISCARDED/RECONCILED。実測はこのうち DISCARDED。新は整理しない。未受領・未適用を件数調整のために消していない。8-F 未統合物そのものや他の終端種別をこの試料で生成したとは扱わない。
