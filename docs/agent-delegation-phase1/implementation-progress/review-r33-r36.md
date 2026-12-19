# Phase 5 独立レビュー R33〜R36

独立レビューは **条件付き PASS**。対象は `codex/agent-delegation-phase5-product` の `4b73dcfd01388a67eec39dc90de6c19c2415426c` における、単一ホスト・固定 Snapshot の Plan HTTP 製品経路である。[Phase 5 の製品接続・検証記録](phase-05-product.md) に当時の実行結果を残す。本記録は暫定制限の扱いと後続フェーズの受入条件を定める。[利用者判断 U1〜U4](../confirmed-decisions.md) と R1〜R32 を引き続き適用する。

設計反映時の `origin/main` は `ee4020ac10269042baa1a4140d040222a8692321`。レビュー対象がこの main を含み、実装ブランチの先端もレビュー対象と一致したため、この対象コミットを作業基準とした。main から追加で統合した差分はない。

## R33 既存環境の移行

**Phase 5 の暫定制限。** スキーマ 31 より前から存在する保存領域は、旧経路の未確定操作がないと証明できず、更新後も有効化を拒否する。既存テーブルが保持された場合も同じである。新規領域でも旧経路が取得済みの provider subject を引き継がない。新旧の発行所有権を永続化し、SQLite 復元による再発行を独立した発行証跡で防ぐ。切り戻しには未確定な外部発行が残っていないことを要する。[スキーマ移行](../../../src/main/java/dev/mikoto2000/rei/storage/PlanShellMigration.java) · [有効化と切り戻し](../../../src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java) · [新旧の発行所有権](../../../src/main/java/dev/mikoto2000/rei/storage/SqlitePlanDispatchOwnership.java) · [独立証跡](../../../src/main/java/dev/mikoto2000/rei/storage/PlanRouteWitness.java)

**Phase 9 の実装対象。** 既存利用者データを保持したまま、対応する既存領域と旧経路利用済み口座を移行できるようにする。対象は領域・旧経路・認証登録と provider subject／課金スコープの組で識別する。Phase 9 着手時に、実際の旧実装と提供元で可能な停止確認・履歴照会を調べ、証拠の入手方法と対応範囲を決める。

| 独立して実施する操作 | 完了の証拠と、失敗時に守る状態 |
| --- | --- |
| 1. 診断・棚卸し | 領域の由来と既存テーブル、旧 ExternalAgent／Plan HTTP の全受付・worker・再開待ちを調べる。認証登録と世代、provider subject、課金先を照合し、既存 ID・receipt・claim・承認・予算予約と消費を突き合わせる。移行候補と保留対象を分け、理由と再開条件を表示する。 |
| 2. 旧経路の新規受付停止 | 対象への全入口で停止を永続化し、遅延 worker や再起動でも新規発行できないことを確認する。既存 ID の照会・停止・照合は元の owner が担当する。 |
| 3. 旧操作の終了待ち・停止・照合 | 操作ごとに外部結果・使用量・停止確認の証拠を記録する。照会不能、タイムアウト、ローカル取消では終了や課金停止を確定しない。結果不明、使用量不明、停止未確認の曝露、保留中の予約と承認の消費記録を保持する。 |
| 4. 発行所有権の移行 | 双方の新規受付を閉じて旧 writer をフェンスし、対象の新規発行権だけを移す。既存操作は元の owner に固定し、新経路で旧 ID・承認・共有予算を再使用しない。SQLite 外の発行証跡を継承するか、安全に移したことを照合する。 |
| 5. 新経路の有効化 | 対象・完了段階・所有者と世代・独立証跡・保留の参照を既存領域ごとに永続化する。再起動・DB 復元後にも照合でき、所有者が一意で予算・権限の条件を満たす対象だけで、新規要求の受付を開く。 |
| 6. 障害復旧・切り戻し | 障害時は受付を閉じ、記録済みの段階と独立証跡から照合を再開する。切り戻しは新規受付停止後、未確定発行がなく、双方の所有権を証明できる場合に限り、まだ所有者のない新規要求を旧に戻す。発行済み ID・承認・消費を巻き戻さない。 |
| 7. 旧経路の撤去 | 受付切替とは別に、旧 ID の drain、保留中の照合手段・記録の保全、残存参照、保持期間を確認する。旧 ExternalAgent 固有データの実処分には U4 の dry-run、対象別のバックアップ復元実証、独立した明示承認を要する。 |

**照合できない場合。** 提供元が過去の状態を返さなければ、旧操作を不明のまま保全する。管理者は対象・曝露・根拠・再開条件を記録して対象単位で保留できる。Strict の上限、発行所有者、独立証跡を証明できない対象は fail-closed とし、理由を利用者に返す。他の対象は条件を個別に判定する。Observed で追加の曝露を引き受ける場合は、管理者が上限と対象を定め、追加運用枠を明示承認する。利用者判断 U3 の独立した新規委譲には、先に旧操作を照合し、現在の権限・新たな人間承認と予算を要する。どちらの判断でも旧操作・保留副作用・課金曝露は残り、Strict の不足分を補えない。

**保全対象。** 通常チャットの履歴と Checkpoint、Local SubAgent の Checkpoint、Project／Session／Run の所有権、認証登録、共有予算、承認と監査、未知の外部操作・使用量・曝露、独立した発行証跡と発行禁止状態、Git ref・Worktree・未マージ成果物を保持する。移行のための領域再作成や旧利用口座の一律除外は、Phase 9 の完了条件を満たさない。[Phase 9 の完了条件](../phase1-f/implementation-briefs/phase-09.md#r33-の移行完了条件) · [切替と復旧](../phase1-f/workflow-and-rollout.md) · [テスト戦略](../phase1-f/test-strategy.md)

## R34 同一口座の恒常許可

**Phase 5 の暫定制限。** `PlanStandingGrants` は確認済み provider subject の `billingScope` から `"plan-authority-" + hash(List.of(profile.billingScope()))` を生成する。口座ごとに一つの lineage を使い、台帳が最初の Project・Session・principal に結び付ける。改名、新しい表示 ID、YAML の再適用・reload、再承認、取消後の再有効化、再起動で既存の消費は消えない。別 Session に同じ口座の独立枠は作れない。[Grant の照合](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java) · [Grant の所有者と消費台帳](../../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java) · [製品経路](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java) · [発行前の安全制御](../../../src/main/java/dev/mikoto2000/rei/storage/PlanSafetyControls.java)

**Phase 8 の設計レビュー。** 同じ口座で Project A の技術調査、B のコードレビュー、C の文書レビューを行う場合、それぞれの所有者が承認した目的・公開範囲・累積枠を独立に扱い、全用途で口座共通の制約を守れるか検討する。

| 判定する単位 | 責務と照合内容 |
| --- | --- |
| Provider account／billing scope | 確認済み口座に共有予算、既消費、使用量不明、停止未確認の外部曝露、管理者上限を集約する。Grant を追加しても口座の原資は増えない。 |
| Grant と lineage | 個別 Grant は人間が承認した権限と累積利用枠を持つ。lineage は消費と失効の継続性を識別する。表示用 ID・設定版・承認した版を区別し、個別の `lifetime-attempts` と重なる許可を照合する。 |
| Activation と実行範囲 | ホストが検証した発火・受付の receipt を Project／Session／principal、Role／SubAgent／Profile、目的、公開範囲・操作に結び付ける。Goal／Scheduler／Dot／DAG／親 LLM の Tool 要求でも同じ境界を適用し、`per-activation-attempts` を照合する。 |

各発行時に、口座全体の枠・外部曝露・管理者上限、個別 Grant の累積枠、Activation 枠、親 Run／Goal の共有予算、固定計画と現在の実効権限のすべてを満たすこと。各新規 Grant は正規の人間承認を要する。権限縮小・失効・期限を発行前に反映し、他 Project／Session の承認を流用せず、親 LLM や外部 Backend による権限拡張を拒否する。重なる Grant の上限や権限を足し合わせない。どの Grant を適用したか一意に証明できない場合は発行を拒否する。一つの操作を一つの claim・receipt へ相関し、各予算・Grant 台帳には該当する消費を一回だけ記録する。

[R11](../phase1-e/review-r10-r15.md#r11-恒常許可の累積枠) の累積は、改名・再適用・版更新・再承認・取消後の再有効化・再起動をまたぐ。Activation、Goal、Scheduler、Dot、DAG の再作成で枠を迂回させない。Strict が強制できない単位は発行を拒否し、Observed は明示許可された範囲に限る。使用量不明をゼロとせず、旧曝露を新 Grant の承認で解放しない。

**既存 Grant の移行。** 現行の一系統から移す場合、累積消費、元の承認・失効記録、使用量不明・外部曝露、所有者、元の公開範囲、監査記録を相関して残す。削除・再作成によるリセットや残枠の複製を許さない。帰属を証明できない消費・曝露は口座共通の拘束として残し、旧承認から別用途の権限を生成しない。

[Phase 8 のレビューゲート](../phase1-f/implementation-briefs/phase-08.md#r34-の設計レビューゲート) で選択肢、既存記録の移行、[競合・予算試験](../phase1-f/test-strategy.md#r34-複数-grant-の設計検証) を評価する。永続化構造、認可方式、実装規模と採否は Phase 8 着手時に決め、必要なら独立したサブフェーズに分ける。未対応構成は一系統の制限を維持し、どの条件で追加 Grant を使えないか診断可能にする。

## R35・R36 の引き継ぎ

| 項目 | 引き継ぐ判断 |
| --- | --- |
| R35 共通基盤と Plan HTTP | 二つ目の外部 Backend を実装するときに両者の利用箇所を比較し、認可・予算・恒常許可・失効・永続化のうち同じ契約を持つ処理を抽出する。Plan HTTP 固有の請求・停止証拠は個別に扱う。 |
| R36 分割レビュー | Phase 5 で検証した範囲は各グループ内の結果に限る。グループをまたぐ結論は未検証として扱う。資料横断の意味検証と結果統合は将来の改善項目とし、Phase 5 の完了判定は当時の範囲に保つ。 |

Phase 6 実装で共通にした型、App Server 固有の停止・照合の範囲、Phase 7・10 の確認事項は [R35 の実装結果](phase-06-backend-sharing.md) に記録した。
