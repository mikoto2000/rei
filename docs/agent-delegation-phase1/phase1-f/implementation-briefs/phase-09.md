# Phase 9 実装依頼書 — 新規受付切替と旧データ保全

## 改訂指示　案C''

旧案件の移送と段階展開を終了する。A・B は完了、C〜E は同じ版で実施する。
[確定判断と要求の変更](../../implementation-progress/phase-09-direct-cutover.md)、[切替設計](../../implementation-progress/phase-09-direct-design.md)、[受入基準](../../implementation-progress/phase-09-direct-acceptance.md) を正とする。実環境の操作は別承認。

## 以下は変更前の依頼書（経緯参照用）

**R111**　本書を上位要求として維持する。[9-A〜E の正式ロードマップと個別依頼書](../phase-09-roadmap.md)を順に適用する。[9-A](phase-09-a.md) の[診断・比較結果](../../implementation-progress/phase-09-a-inventory.md)を追加した。9-A の独立 GO と main 統合後に [9-B の復元演習](../../implementation-progress/phase-09-b.md)を実施。以下の同等性・復元実証は切替に必須であり、棚卸しと隔離演習で検証する。

[8-E の移行条件](../../../agent-delegation-phase8/implementation-progress/review-r98-r102.md) として、旧 ID・解消・評価・受領の記録を保全し、根拠不足は未確認のままにする。旧形式の参照可能性と現在の利用許可を別に判定する。系列・固定 manifest・実 digest・検査範囲と未実施事項を parity 比較の単位とし、宣言 Git SHA（未検証）から同一性を推定しない。旧 writer 排除、片側復元、継続 claim と切り戻しも確認する。

[R97 の引き継ぎ](../../../agent-delegation-phase8/implementation-progress/review-r93-r97.md#r97) に従い、元の管理経路、操作、承認、観測小計、未確認曝露と独立領域を一緒に照合する。旧記録の補完や暗黙の切戻しは行わない。

[8-D の共通契約と固有条件](../../../agent-delegation-phase8/implementation-progress/phase-08-d.md#後続への引き継ぎ) を参照。schema 40 の旧 writer 排除と P/D の保全を移行検証に含める。

8-C4 の [schema 39 と旧 writer、移行時の保全](../../../agent-delegation-phase8/implementation-progress/phase-08-c4.md#移行と復旧) を引き継ぐ。POLL の履歴を HOST の許可に変換せず、旧接続を停止して元の承認・曝露・再開版を照合する。

[R83 の C writer 世代と復旧](../../../agent-delegation-phase8/implementation-progress/review-r83-r87.md#r83-保存と配備)を移行判定に含める。旧接続の停止、S と独立保管域の一致、取消・不明の保全を確認し、永続予定から実行権を再構成しない。

[8-C3 の移行境界](../../../agent-delegation-phase8/implementation-progress/phase-08-c3.md#db-と切り戻し)も対象とする。管理予約を旧経路の SCHEDULED に変換しない。発火世代、旧履歴、消費、部分確定、未確認曝露、停止版、独立証拠を保持する。

れいのエージェント委譲基盤で、Phase 9 の範囲を実装してください。依頼開始時に Git を fetch し、承認済みの前段成果を基準にした専用ブランチ・Worktree を用意してください。起点 SHA と対象入口を記録してください。

| 項目 | 条件 |
| --- | --- |
| 規模 | L |
| 着手前提 | P8 と路線別同等性、復元 rehearsal |
| 目的・利用者に届く成果 | 対応する既存領域・旧経路利用済み口座をデータを保って移行し、単一の新規入口で既存 ID を照会し、処分対象を dry-run できる |
| 対象 | U0〜U3 owner cutover、read-only legacy、U4 dry-run/保全・別承認 |
| 対象外 | dirty worktree、Git ref、資格情報、共用 table のデータ削除 |
| 既存再利用・変更対象 | 既存 repositories、StorageMigrationCoordinator、Worktree とバックアップ契約 |
| 新規実装と変更手順 | 各入口を切替、出入りの ledger を比較、drain と retention、対象ごと復元 rehearsal |
| 中断条件 | 未解決 attempt・in-flight owner・hold の保全、Strict 上限、所有権を証明できない対象は保留。バックアップ復元未実証の対象は処分を保留 |
| 切り戻し | U3 は新規のみ復旧。U4 は個別承認・backup 復元。新 ID を旧で処理しない |
| 残留依存とリスク | 不可逆処分は別許可。active references が残る限り gate を保留 |

## 実装を始める前に

[Phase 1 の確定方針](../../confirmed-decisions.md)、[レビュー反映](../../phase1-e/review-r10-r15.md)、[Phase 1-F 計画](../README.md) を確認してください。当該 Phase の主要参照は [workflow-and-rollout.md](../workflow-and-rollout.md) · [persistence-design.md](../persistence-design.md) です。fetch 後に最新 origin/main と前 Phase の成果 SHA を比較し、差分が触れる機能・設定 schema・DB・権限を確認してください。前提が変わっていた場合は影響を示して実装計画を更新し、契約の変更が必要な場合はレビューに戻してください。

## 実装中に維持する条件

二重受付と他 owner の書き換えを防ぐ。実データの処分を個別承認・復元実証前に行わない。 原作業ツリーは専用 Worktree に持ち込まず、現行契約と新挙動を t_wada 流の Red → Green → Refactor で固めてください。characterization、各縦切り、切替など論理単位で小さくコミットしてください。

## 検証と完了の証跡

1. 既存 test と [現行特性化](../test-strategy.md) の該当 fixture を実行し、変更前後の入口・権限・副作用を記録してください。
2. 新規・回帰試験で次を示してください。旧 ID resume/cancel、二重受付ゼロ、quarantine/retry/復元、backup integrity。
3. 実装差分をレビューし、[設計](../README.md) の対象 gate と [切替・復旧](../workflow-and-rollout.md) の条件を満たした根拠を提出してください。未実施条件は保留理由と影響範囲を記載してください。
4. 変更ファイル、基準と成果の SHA、結果の再現コマンド、運用で残る capability と rollback 操作を提示してください。上記の中断条件が成立した場合は先へ進まず、最後に証明できた状態と復旧条件を記載してください。

Live や実データの処分を行う場合は、対象フェーズの gate と別途の実行承認が必要です。対象入口の所有者と既存 ID の継続を保ち、権限／課金／受付の unknown を成功扱いしないでください。

自己レビューの結果と、保留項目・後続への影響も報告してください。この Phase を提出したら作業を止め、利用者から次 Phase の指示を待ってください。

## R21 の移行フェンス撤去

旧 Shell の手動受付を停止し、移行済み・旧実行中・再開対象の ID を照合してから、新基盤が単独で受付を所有することを試験する。成立後に `MigratedAgentIds`、`DelegationConfiguration` の所有権永続化、`DelegationAdministration` と `SubAgentCommand` の新旧ルーティング、および `.local-owners` と `.local-owners.lock` を撤去対象にする。実運用ファイルの処分は独立の承認ゲートで扱い、deny overlay や Run・Checkpoint・承認・予算・安全記録へ適用しない。

## R33 の移行完了条件

[既存環境の移行手順・保全対象](../../implementation-progress/review-r33-r36.md#r33-既存環境の移行) を実装する。着手時に旧 worker と提供元の停止・照会能力を確認し、対応条件を明示する。以下を満たした証跡を提出する。

- スキーマ 31 前から利用する領域と旧発行経路が使用済みの口座を含む fixture で、通常チャット・Checkpoint・所有権・承認・予算・未マージ成果物を保持して、新経路から新規要求を受け付けられる。新規環境だけでの成功では完了にしない。
- 旧受付停止、照合と不明分の保全、発行所有権と独立証跡の移行、有効化、復旧・切り戻し、撤去を個別に実行・検証する。新旧 worker が競合しても同一操作を二重発行せず、承認・共有予算を二重利用しない。SQLite 復元でも発行権を巻き戻さない。
- 移行可能な対象と保留対象を識別できる。後者では発行を閉じ、理由・残る曝露・照合の再開条件を表示する。結果不明・使用量不明・停止未確認と関連する証跡を再起動後も追跡できる。
- 安全に切り戻せる条件と拒否する条件、旧経路を撤去できる条件を運用手順と試験で示す。実データの破棄には U4 の独立承認ゲートを適用する。[移行試験](../test-strategy.md#r33-既存環境からの移行試験)

旧 Claude の受付を停止する前に、購読の同等性、Session・履歴、認証・課金変更の明示同意を検証する。スコープ分割時には帰属未確定分と独立 witness を保全し、復元後も二重発行を拒否する。[R54・R55 の移行条件](../../implementation-progress/review-r51-r55.md)

## R62 経路別の切替と撤去判定

[8-F の経路別比較と保留条件](../../../agent-delegation-phase8/implementation-progress/phase-08-f.md#r62-の経路別比較)を起点とする。合成 repo の一件置換だけでは旧二 Adapter、購読、旧領域と未確定 claim を移せない。撤去 HOLD を維持し、比較を現行コードで更新し、直接実装、仕様経由、各 Runtime・認証・配備、関連するレビューと Session 継続ごとに次を提出してください。8-E / F の限定実装 PASS から一括切替・撤去を許可しません。

1. 旧の利用契約と代替先の実証結果、利用者、機能差、配備の有効化判定を記録。差のある利用条件を本人の同意なしに変更しないこと。R54 の購読と API、課金原資や利用枠の変更には別の明示判断が必要。代替不能・同等性未確認の経路は HOLD とし維持する。
2. 旧 Session・要求版・認可・実行・評価・受領・未受領成果、未マージ成果、Worktree の所有権、全 ref / OID、commit / merge の既存 claim または相当証拠を突合。存在しない証跡を作らず、不明副作用、独立 witness、使用量不明、曝露、未解消の参照を保護する。係属案件の照会・復旧担当を失わせない。
3. R33 の原資別の発行所有権を証明し、旧新二重受付を防止。復元と切り戻し rehearsal で ID・件数・digest・残枠・Git 状態を比較する。新規受付切替後も旧 ID は元 owner に残す。代替と同等性 PASS、対象配備の実証、残件の安全な解消、復元・監査・個別承認が揃った対象だけ撤去 GO。欠ければ HOLD。無断の新旧再送、reset、成果削除を行わない。
4. 旧専用データの処分 U4 は撤去判断から独立。dry-run、バックアップ、復元証明、保持・参照検査と別承認を省略しない。

[8-F の R103〜R107](../../../agent-delegation-phase8/implementation-progress/review-r103-r107.md) に従い、停止の部分確定と失効記録、旧版の評価 ID と消費、改版ごとの専有領域と旧 ref を照合対象に含める。案Bによる試験用の別登録で旧所有権の移行や撤去を許可しない。

## Phase 9 の旧系列と発行所有権

[R70 の正規解消手順](../../../agent-delegation-phase8/implementation-progress/review-r68-r72.md#r70)を必須とする。schema 37 の LEGACY_UNRESOLVED、原資不明の全 Plan 保留、旧形式の証跡を含む配備で検証する。[R68 の全 writer](../../../agent-delegation-phase8/implementation-progress/review-r68-r72.md#r68) の停止・旧版排除と [R69 の履歴・現在投影・独立領域](../../../agent-delegation-phase8/implementation-progress/review-r68-r72.md#r69) の対応を先に証明する。旧 lineage、消費、失効、使用量不明、UNKNOWN、外部曝露を保全し、管理者審査と将来分の人間決定を分離する。片側復元、切り戻しと二重発行禁止を実証する。欠落時は保留を維持し、有効化、旧受付の撤去、旧データ処分を個別に判定する。

## 管理 DAG の履歴移行

[R78〜R82](../../../agent-delegation-phase8/implementation-progress/review-r78-r82.md) に従う。M・C・S と独立保管域の片側復元、版違い、旧履歴を区別する。移行で権限や欠落証跡を再生成せず、使用済み枠、未確認曝露、固定受領を保持する。

## R88〜R92 からの移行条件

[部分確定と管理者手順](../../../agent-delegation-phase8/implementation-progress/review-r88-r92.md#r91-部分確定と運用) を実配備で検証する。全 Host・旧 writer・保持済み接続の停止と配備排他、Shell 本人性、S / C / 独立領域の整合バックアップと復元が必要。配送切替を禁止する .dot-host-* の保全、元 WAITING と同じ Session の再開受付の競合も検証する。証明不能なら管理者照合を案内し、機密を開示せず停止権限を新設しない。旧系列は既消費・未確認曝露・判断履歴を保全した正規の手続きでのみ解消する。保持期限前後の保留診断と [長期性能評価 #704](https://github.com/mikoto2000/rei/issues/704) を含める。

## 固定資料レビューからの引き継ぎ

[8-E の実装境界と旧経路の比較表](../../../agent-delegation-phase8/implementation-progress/phase-08-e.md) を確認する。旧 ID、旧 Session、購読、未確定消費、継続 claim を残し、業務ごとの同等性と所有者を照合してから撤去判断する。
