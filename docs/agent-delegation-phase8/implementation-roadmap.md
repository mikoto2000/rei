# Phase 8 分割実装と統合履歴

現在の提供範囲と完了条件は[最終総括](phase-08-final-assessment.md)、実装・試験は[要求別の証拠](phase-08-evidence.md)を正本とする。後続は[Phase 9 の段階ゲート](../agent-delegation-phase1/phase1-f/phase-09-roadmap.md)に従う。以下の個別経緯と設計時の予定は当時の記録。

8-D の [復元・期限・RPC の受け入れ条件](implementation-progress/review-r93-r97.md) を引き継ぐ。8-E は固定資料の手動経路を実装した。実 Runtime の追加開示は [#706](https://github.com/mikoto2000/rei/issues/706)、長期計測は [#707](https://github.com/mikoto2000/rei/issues/707) で別管理する。

8-A 以降の着手・受け入れ条件は[親 Host 契約](parent-host-contract.md)に従う。8-A と [R63〜R67](implementation-progress/review-r63-r67.md) は [PR #696](https://github.com/mikoto2000/rei/pull/696) で main へ統合。実配備は NOT READY。

[実装進捗](implementation-progress/README.md)と [8-B の検証](implementation-progress/phase-08-b-verification.md)を参照。8-B の [R68〜R72](implementation-progress/review-r68-r72.md) は [PR #697](https://github.com/mikoto2000/rei/pull/697) で統合。[8-C1 の限定 Goal 統合](implementation-progress/phase-08-c1.md)の[初回検証記録](implementation-progress/phase-08-c1-verification.md)に続き、[R73〜R77](implementation-progress/review-r73-r77.md) を [PR #698](https://github.com/mikoto2000/rei/pull/698) で統合した。

8-C2 は[単独 DAG](implementation-progress/phase-08-c2.md) の[検証記録](implementation-progress/phase-08-c2-verification.md)に続く[独立レビュー対応 R78〜R82](implementation-progress/review-r78-r82.md)と[再検証](implementation-progress/review-r78-r82-verification.md)を参照。Goal 配下の組合せには [R77 の並列予約・停止・受領](implementation-progress/review-r73-r77.md#r77) が別途必要。8-C2 と R78〜R82 は [PR #700](https://github.com/mikoto2000/rei/pull/700) で統合済み。

8-C3 は [予定発火と再配送](implementation-progress/phase-08-c3.md)・[検証](implementation-progress/phase-08-c3-verification.md)の限定経路を実装。[R83〜R87 の運用条件と引き継ぎ](implementation-progress/review-r83-r87.md)・[再検証](implementation-progress/review-r83-r87-verification.md)を参照。実環境は NOT READY。8-C4 は [固定 Dot Job](implementation-progress/phase-08-c4.md) と [検証](implementation-progress/phase-08-c4-verification.md) を参照。[R88〜R92 と四 Caller](implementation-progress/review-r88-r92.md)・[最終検証](implementation-progress/review-r88-r92-verification.md) の限定範囲に限り、独立レビュー GO、main 統合、統合後 CI 成功をもって 8-C4 と 8-C を正式完了とする。[PR #705](https://github.com/mikoto2000/rei/pull/705) で統合した。8-D は [限定開示](implementation-progress/phase-08-d.md) と [検証](implementation-progress/phase-08-d-verification.md) を参照。制御 RPC に限定し、実機契約は PARTIAL、実環境は NOT READY。8-E は[固定資料レビュー](implementation-progress/phase-08-e.md)と[検証記録](implementation-progress/phase-08-e-verification.md)に [R98〜R102](implementation-progress/review-r98-r102.md) と[再検証](implementation-progress/review-r98-r102-verification.md)を加え、独立 GO、main 統合、統合後 CI 成功で手動固定経路を正式完了とする。[PR #710](https://github.com/mikoto2000/rei/pull/710) の統合と CI 成功を確認した。8-F は[合成 repo での限定実装](implementation-progress/phase-08-f.md)と[検証記録](implementation-progress/phase-08-f-verification.md)を参照。[R103〜R107](implementation-progress/review-r103-r107.md) を含め [PR #714](https://github.com/mikoto2000/rei/pull/714) で統合した。8-D 全体は PARTIAL、実配備は NOT READY、旧経路の撤去は HOLD。

8-0 は調査・設計のみ。以下は設計時のレビュー単位と通過条件。各行で実装、品質、自己レビュー、独立レビュー、main 統合を一度閉じ、次の依頼を待つ。M / L は変更範囲の相対値。前提「A」はその承認済み契約を含む基準を指す。

| 単位・規模・依頼書 | 技術上の前提 | 利用者から見た最小合格点 |
|---|---|---|
| [8-A](implementation-briefs/phase-08-a.md) M | 5 の限定親経路と 3・4 の Local、8-0 の対象設計承認 | 同じ親要求は同じ receipt。二つの正規要求は別に追跡。停止後は証拠のみ |
| [8-B](implementation-briefs/phase-08-b.md) L | A の元発火・安定受付、R34 審査 | 同口座の別用途を別々に取消、共通上限と全期間消費を維持。移行不能時は理由表示 |
| [8-C1](implementation-briefs/phase-08-c1.md) M | A、外部自動は B | Goal の再評価・再開をまたぎ同じ親予算、先行不明を保持 |
| [8-C2](implementation-briefs/phase-08-c2.md) L | A、外部自動は B、Goal 配下の組合せのみ C1 | 必須依存を守り、独立 node の許可された続行と resume を両立 |
| [8-C3](implementation-briefs/phase-08-c3.md) M | A、外部自動は B | 予定発火単位で一回、現行の missed 集約と人の有効化を維持 |
| [8-C4](implementation-briefs/phase-08-c4.md) M | A、外部自動は B、既存 timer 利用 | 固定メンバーに限定、再配送で結果と承認が増えない |
| [8-D](implementation-briefs/phase-08-d.md) L | A、6 の管理 RPC、R37 審査。Grant 経由は B | 一つの固定資料の取得と応答を別々に拒否・照合できる。実配備は別判定 |
| [8-E](implementation-briefs/phase-08-e.md) L | A と手動固定 Snapshot。動的取得を選ぶ場合のみ D | 通常・資料・固定 repo・教材・再評価・提案を履歴から追跡。新旧差を表示 |
| [8-F](implementation-briefs/phase-08-f.md) L | A と Local。レビュー起点は E。[P8-U1=C](confirmed-decisions.md) を適用 | 隔離した提案・テストから独立評価、受領、別承認の commit と merge、障害照合まで |

## 技術依存と推奨順

厳密な依存は上表。A → B → C1 → C2 → C3 → C4 → D → E → F を推奨する。先に一つの外部経路で権限縮小と予算の最終一枠を固め、別 DB の Goal、並列、時刻、非同期再配送の順に障害点を増やす。最後に追加開示、業務の結果版、不可逆な Git 操作をレビューする。元の A〜F の目的を保ち、C を四つに分ける。大きい B、D、E、F は依頼書内で保存・発行・復旧の順に小さくコミットする。

- A 後に E の静的レビュー、F の単独仕様受付、D の単発契約、C の Local 経路を先行できる。C 同士に一律の前後関係はない。C4 の従来の再開予約は C3 の新規委譲に依存しない。
- B 前の単発 D / E は単一用途の承認と従来の共有拘束の範囲内だけ。D で追加曝露枠を強制できない環境は応答不可。B の審査を回避して自動発行を開かない。E の並列実行に C2 を使うなら双方を検証する。
- D の新規 Tool、E のレビュー、F の実装で実際に二箇所以上共通の意味を持つ処理だけを抽出。外部五経路の個別 protocol、Local の既存 Tool、業務固有の採否を SPI に混ぜない。

## 独立レビュー後の通過条件

依存と推奨順は維持する。[レビュー追加試験](test-strategy.md#レビュー追加試験)と[判断記録](review-r56-r62.md)を各依頼書に適用する。

- A は R56 の root 停止確定と R57 の callback 前受付をともに実証。C1〜C4 と E は元 DB の固有キーで同じ競合を検証する。
- B は R34 の七点と R58 の同一性審査・移行を完了するまで一系統。D は R37 の四認可と R59・R60 を初回の専用経路で検証。事前許可、追加承認、停止・失効、障害照合の順で進めるが、最初から全発行に上限を設ける。
- E の固定資料は D を待たない。F は R61 の適格評価者と R62 の限定経路を実証してから合格。機能差と旧経路維持を別欄で報告し、撤去は Phase 9 に渡す。

## 提出と中断

各行で[必須検証](test-strategy.md)と[後続境界](phase-boundaries.md)を適用する。前提不足なら該当機能だけ閉じ、独立して証明できた範囲と未達を分ける。受付後の owner 交代、重複発行、許可の拡張や未確定の喪失を発見した場合は対象の新規発行を止め、証拠保全と修正を優先する。

Phase 8 全体の合格は A〜F の採用範囲すべてで製品の正規入口、共通の承認・原資・操作・保存、拒否と再起動の証拠があり、組合せの競合と旧入口の非回帰を満たすこと。保留は能力・理由・維持入口と解除試験を列挙。必須の製品経路が Fixture だけの独立 mock に留まれば PARTIAL。全 Backend の実機有効化、旧経路撤去、10-D〜F は条件外。Phase 9 の受付切替は同等性のある対象だけを別審査する。

## 8-F 独立レビューの反映

8-F は [案Bによる改版・停止と評価の補強](implementation-progress/review-r103-r107.md) までを限定経路とする。長期性能は [#713](https://github.com/mikoto2000/rei/issues/713)。Phase 8 横断評価と Phase 9 開始判断は別に行う。
