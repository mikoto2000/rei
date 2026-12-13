# Phase 8-B　同じ Plan 口座の複数 Standing Grant

**初回レビュー時点の記録。** 現在は [schema 38 と旧 writer 制御](review-r68-r72.md#r68)、[証跡 v2](review-r68-r72.md#r69)、[旧系列の保留](review-r68-r72.md#r70)を適用する。下記の複数 Grant 利用手順には、審査担当の登録後、初回審査前に Host による [原資別の実行 Policy 公開](review-r68-r72.md#r71)が加わる。

[実装依頼](../implementation-briefs/phase-08-b.md)・[R34 と R58](../standing-grant-design-r34.md)・[検証記録](phase-08-b-verification.md)を併読する。

**適用範囲**　管理された Plan HTTP の固定資料レビューに限る。製品用の管理 CLI、既存の人間承認、親の起票、実際の HTTP アダプターと保存処理を接続した。試験先は loopback。一般配布には用途審査担当を認証する Host、親を起票する汎用 Bean のどちらも登録しない。実環境は NOT READY。利用者判断 U1〜U4、P8-U1=C、R1〜R67 を変更していない。

## 変更前の契約

- [PlanStandingGrants](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanStandingGrants.java) は確認済み原資のハッシュだけで `plan-authority-…` を生成していた。v1 の同じ Policy から主体、目的、全パスに一致する一件を選び、Project、Role、Agent、Profile、口座、経路、期限と有効性を確認する。単発の人間承認と恒常許可は別経路。
- `grant apply` の期待版は YAML。申請は lineage 主キー、所有者と設定名の組に一意制約。別 Session への上書きは不可。ToolApprovalRepository で人が固定 binding を承認し、同じ apply が承認フェンス内で決定を確定。旧 confirm は現値を更新していた。履歴にある決定 ID と現値だけでは、各 Attempt の当時の許可本文までは証明できない。revoke は YAML や認証接続を要求せず、保存した申請と版を使う。
- PlanShellActivations が親カウンターに先立って予約意図を保存し、prepareGranted が保護参照、承認、予算、発火を結ぶ。初回 claim で初めて debit が生じる。運用上の保留は owner 内で検査し、POSSIBLE は scope 内の全 owner を集計。取消後にも別 owner の手動発行を止めることを特性化試験で確認した。

## R34 の七条件

| 条件 | 実装と境界 |
|---|---|
| 1　用途と権限 | 1 purpose 対 1 lineage。Project、Session、principal を固定。今回の製品 Shell 本人は local-shell。異なる principal は台帳でも検査する。実行主体の local-shell と parent-run、Role、Agent、資料、操作、目的は固定版単位。所有者間で許可を合成しない。 |
| 2　共通原資 | 確認済み subject の既存 billing scope に通算 Attempt 上限を一つ置く。管理者の認証済み上限内に制限する。元の外部曝露上限 1、既存の運用保留、Strict と Observed、旧新排他を維持。 |
| 3　継続と選択 | [GrantBook](../../../src/main/java/dev/mikoto2000/rei/storage/GrantBook.java) の所有者別名と履歴を残す。設定変更後も既存業務なら同じ purpose を指定。静的候補を先に数え、失効、枯渇、原資不足を理由に選び直さない。 |
| 4　旧系列 | [GrantSchema](../../../src/main/java/dev/mikoto2000/rei/storage/GrantSchema.java) で schema 36 の系列自体を残し、過去の帰属は保留。元の消費、承認、UNKNOWN、保護参照を移し替えない。 |
| 5　発火と予算 | [GrantReservations](../../../src/main/java/dev/mikoto2000/rei/storage/GrantReservations.java) が予約開始と claim で照合。上位は root、手動は元の起票 Run。初回 debit 一つを発火と全期間の双方で集計。 |
| 6　競合と復旧 | S の writer と短い transaction、R64 の変更排他、申請・決定・履歴の CAS、R63 の独立所有と経路の独立証跡を使用。外部送信、C の決定、S の確定はそれぞれの境界を保持。 |
| 7　縮退 | 審査権限なし、履歴不明、移行不整合、証跡不一致、旧 writer 混在では複数発行を開かない。読み取り、停止、保存済み申請の取消、ローカル照合を優先。single や旧経路への自動復帰なし。 |

## 利用手順

[親 Host 契約](../parent-host-contract.md)の排他と現在性を満たす専用配備が前提。既存の確認済み管理経路を activate する。全発行 writer が同じ DB と独立領域を使用し、旧 writer と未管理経路を排除できる Host だけが、起動時に PlanShellExecution.installGrantReviewer を一度呼ぶ。コールバックは実際の管理者認証・対象 scope の管理権を検査して担当者と許容最大値を返す。選択中の owner の人間承認は別に必要。試験の固定担当者を実配備に使わない。管理コマンドは親 Tool に公開しない。

既存 v1 の `approval.external: standing`、`standing-grants` に固有 ID で複数の定義を置く。各 ID の対象は一つ。Role、Agent、Profile、Project、auth-refs、billing-routes、subjects、purposes、許可パス、期限、明示モデル、dispatch と snapshot-send を設定する。paths は Policy の許可要素を使用。発火上限は既定 1、全期間は必須。試験の構成例は [PlanShellExecutionTest](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java) の二つの製品試験にある。A は inspect・review・docs/a.md、B は audit・audit・docs/b.md。Project、Session は別で同じ default / fixture-plan。上限値は試験入力。

```text
/subagent config validate
/subagent config reload
/subagent backend route activate personal
/subagent grant list --format json
/subagent grant compare docs-review --format json
/subagent grant review docs-review --expect <config> --serial <serial> --kind independent --reason <根拠参照> --format json
/subagent grant apply docs-review --expect <config> --review <receipt> --format json
/approval approve <approval>
/subagent grant apply docs-review --expect <config> --review <receipt> --format json
/subagent plan inspect --task review --source docs/a.md --format json
/subagent run --plan <plan>
/subagent activation show <root> --format json
/subagent grant list --activation <root> --format json
/subagent grant revoke docs-review --expect <保存済みconfig> --grant-revision <revision>
```

1. 一覧は当人の系列、別名、保留・失効、保存した設定版、承認版、消費と残数、指定発火の消費と残数、共通集計を返す。残数は算術上の値。有効予約・期限・原資・現在権限が別途必要。表示上の管理名に権限はない。共通小計の欠損は unknownUsage と区別する。
2. compare は管理者専用。候補の固定内容、過去の owner、用途・境界・経路、旧名、失効、決定、既存消費、未確認使用量・曝露を比較する。重複が疑われる改名や文言の微修正を独立新設にしない。根拠は秘密や本文を含まない監査参照を指定。管理者が同じ業務だと判断した場合は次の継続操作を使う。Session・所有者の移管、原資変更、分割・統合は不可。
3. 審査と申請を分けて履歴化する。審査単独で有効にならない。apply の APPROVAL_REQUIRED は申請作成成功を表す。owner は scope、実行主体、目的・許可パス、モデル、制限、既消費、曝露、期限、審査参照を確認。承認後の同じ apply で一度だけ有効化。拒否・失効・設定削除後の再作成・boot 変更に旧決定を転用しない。承認を伴わない表示専用改名は作らず、設定 ID の改名も新しい人間決定を要求する。
4. 設定が一件の従来 single は `grant apply <id>`、`grant revoke <id>` を維持。現行版で記録済みの single を multi にする最初の審査は continue のみ。複数定義があれば未審査の single 新設を拒否する。旧版の履歴不足は後述の保留対象。
5. 取消は保存名を用い、設定削除後も可能。次の更新では新しい config と直近 serial を取得する。競合時は履歴を再読し、同じ receipt を他の設定や系列へ流用しない。

```text
/subagent grant compare renamed --format json
/subagent grant review renamed --expect <config> --serial <serial> --kind continue --purpose <purpose> --grant-revision <revision> --reason <根拠参照>
/subagent grant review <id> --expect <config> --serial <serial> --kind unresolved --reason <要照合参照>
/subagent grant limit <id> --expect <config> --serial <serial> --limit <上限> --reason <根拠参照>
```

継続後の apply と人間承認は独立新設と同じ。unresolved は未有効のまま履歴に残す。既存用途を保留する場合は purpose と grant-revision も指定する。上限の変更は現在の管理権、履歴版、正の上限、管理者最大値が必要。limit と unresolved は台帳で検証。R23 の JSON envelope と終了コードを維持し、引数 2、権限・予算 3、未対応 4、所有確認不可 5、版競合 6 を区別する。

## 候補と版の固定

明示モデルと実行主体、owner、Role、Agent、Profile、Policy、操作、資料・公開先、登録、課金原資、経路、設定版、権限制御を含む Profile 版、設定・経路世代、上限と期限を正規化して保存する。ハッシュには不変の purpose と lineage、審査 receipt、boot を含め、決定 ID を承認版の一意キーにもする。設定版は権限変更時に更新し、同じ YAML に戻っても途中の切替を忘れない。Profile や登録が変わっても同じ原資に新しい枠は生まれない。

ホストは親入力の許可キーを限定し、Grant ID の自己申告を受け付けない。設定候補の主体、目的、全資料の範囲が一意であることを先に検査。owner・Role・Agent・Profile・Policy などが合わなければ拒否する。さらに履歴上の異なる系列で同じ目的文字列があれば、旧名や失効・保留も含め安全側に拒否する。文字列一致は拒否条件に限る。言い換えが同じ業務かの判断は管理者の責任である。重なる保留は旧計画も閉じる。別用途への付替え、繰り返しの自動申請、別 Backend への切替は行わない。

準備時に Attempt と承認版を一度だけ結ぶ。親 admission の lineage・digest も保持。予約時、準備確定、lease、claim、handoff、検証・採用で現投影を確認する。親への応答・再配送は元の権限確認と保護応答、Checkpoint ACK を使用する。設定 reload や安全性変更、経路変更、用途審査、申請、取消、上限変更は DelegationAdministration.changeAuthority の排他を通す。R64 の保守的な一括閉鎖により、別 Grant の進行中 root も停止し得る。他者の承認版・消費・権限自体は更新しない。

## 全発行経路と会計

| 経路 | 強制点と限界 |
|---|---|
| Plan HTTP 手動、従来 single、複数 Grant、親 | 既存の固定 Snapshot と保護 outcome、正規承認、PlanShellActivations、SqliteDelegationLedger の claimHeld と handoff を通る。親の入れ子と手動が同じ原資を別勘定にしない。 |
| App Server、Codex CLI | 同じ Plan subject の verified route と scope。active Backend の排他を維持。FixedSnapshotOperation も handoffFixedInference から同じ発行 writer へ入る。恒常許可の対象外。 |
| Copilot、Claude Code | R43 の witness 配備別単一支払主体、R55 の anthropic-api-shared を維持。Plan の用途審査で別原資を生成しない。両者とも手動限定のまま。 |
| 旧経路、管理操作、Local | SqlitePlanDispatchOwnership と PlanRouteWitness の旧新排他。multi の rollback による LEGACY への付替えは拒否。reconcile、stop、一覧、比較では推論を発行しない。Local は外部原資に課金せず R65 の親への観測を維持。 |

実装上、共有上限の単位は確認済み口座での通算 Attempt。発行済みの異なる Attempt 数と未発行の有効予約を合算する。別残高は持たない。既存の Operation 数、呼出し slot、親予算、曝露、期限も別に検査する。内部呼出し・金額等の未確認値を Strict と称さない。上限より既消費が多い場合も消費を減らさず、新規発行を停止する。

- 予約は S の writer で他の予約と既消費を検査し、`reserved=0 → 2` と発行前の独立証跡を確定。親の実カウンターを消費し、同じ起票だけが 1 に進める。2 は中断時にも再取得・自動返却しない。1 の未発行分は確実に閉じた Attempt なら通算対象から外す。親カウンター自体の払戻しを仮定しない。
- 系列では既存 debit と未発行予約を Attempt ごとにまとめ、lifetime と (lineage, root) の双方を検査。初回 claim で一度だけ debit。分割・修復は承認済みの操作順・slot と親予算を別途検査する。異なる Attempt は別消費。旧 activation の文字列を新しい root に書き換えない。元 run の一意制約、親 admission と使用版の対応を保持し、同じ文字列なら保守的に同じ発火の制限に入れる。
- 共有曝露は全 Project の POSSIBLE を参照する。予約時にも確認し、実際の消費確定は既存 claim で行う。独立再実行 U3 は同じ本人、元の UNKNOWN、対応する predecessor、既存の期限付き追加許可を再検査する専用経路を維持する。承認済みの追加予算や追加並列枠で通算上限や不明使用量を変更しない。Grant の代替には使えない。
- 終端、既知の使用量、不明分、運用保留、成果の採否は独立。停止後も対応する証拠を受領し、採否フェンスを再開しない。操作照合は `/subagent attempt show <plan>`、`attempt stop`、`attempt reconcile`、`budget usage`、`budget exposure` を同じ管理面で行う。

## schema 37 と復旧

StorageMigrationCoordinator の 36 の直後に追加。新規テーブルはすべて storage.db の `delegation_grant_` 配下。旧テーブルの置換・削除なし。

| 接尾辞 | 保存内容と制約 |
|---|---|
| manifest | 移行元の表別件数と順序付き全列 SHA-256。長さと NULL も区別する。 |
| books | scope 主キー、管理上限と履歴連番。0 は従来 single。multi に入った口座を 0 に戻す操作はない。 |
| authorities、aliases | lineage と purpose は一対一。所有者・原資を固定。所有者と名前の組を永続予約し、現 revision と状態・審査参照を保持。 |
| history、reviews | scope と連番、receipt で一意。管理者の判断、根拠、時刻、比較時点の記録、候補本文と digest。承認・失効・上限変更、multi の予約と発行意図も追記。 |
| applications、versions | 審査に対する申請、run、boot、digest。系列と版が主キー。正規 decision と審査は各一回。承認変更時は旧版を残す。 |
| uses | Attempt 主キー、系列と版の複合参照と元の発火。保護資料の本文は従来の保護保存を使用。 |

列と制約の正本は GrantSchema。履歴への更新・削除をトリガーで禁止。従来の grants、grant_requests、decisions、grant_debits、attempts、operations、shell_activations、exposure と親の受付・ACK に責務を残す。S の権限確定と版・投影更新を同一 transaction にまとめ、申請の run・boot・digest・審査・期待 revision を再照合。C での人間決定だけでは発行しない。設定・資格・承認 DB と S の分散 transaction を仮定しない。

### 移行時の照合表

| 対象 | 移行前の保全 | 移行後の照合 |
|---|---|---|
| DB と所有権 | 各 writer と起票を停止。S、承認、Checkpoint、登録と独立領域を同じ閉鎖時点で保全。schema、実体、route owner と installation を記録。 | S の既存バックアップと schema 検査を確認。R63 の ownership-v1 と実体が一致しなければ停止。旧 writer は版検査で拒否し multi の発行には直前の専用意図も必須。 |
| 旧認可 | 旧名、owner、設定版、承認・申請・決定、取消履歴と確認できる用途を列挙。 | 旧 lineage と現存名をそのまま保留系列と alias に保存。用途や歴代承認の推測禁止。旧 run と debit、原資・系列・発火別消費が不変であることを確認。 |
| 発行と残責務 | Attempt、Operation、POSSIBLE、UNKNOWN、停止、既知と不明の usage、予約、保護 Snapshot と結果参照を保全。 | S の manifest は元表の全列を移行前後で比較。DB 外の承認・監査・保護物の実体・独立証跡は別途確認する。履歴不足や不一致に新しい残数を割り当てない。 |
| 独立証跡 | 管理経路の managed、op-*、grant-* と親・子証跡を削除しない。 | 審査・版変更・予約・claim 時の連番と receipt を独立領域と検査。DB だけの巻戻し、証跡だけが先行する状態、過去の送信記録欠落で新規発行を閉じる。 |

36 の有効投影だけからは、用途審査・各回の承認版を確定できない。旧系列は全件 `LEGACY_UNRESOLVED` とし、Attempt から原資が一意に判明した場合はその原資、不明なら Plan 系全体を発行保留にする。移行を繰り返しても系列や枠を増やさない。新形式で初めて登録した single のみ、記録された purpose を manager が continue し、本人が再承認して multi 化できる。

異常時は新規起票を閉じ、旧データ、各 DB の整合バックアップと独立領域を保全し、元 owner で照会・停止・照合する。予約意図や送信可能性が残れば再送禁止。移行中断は coordinator の回復判定に従う。復元で一致しない証跡の自動再生成、旧バイナリでの書込み、立証できない同一性の手動上書きは行わない。DB と全独立領域を同時に巻き戻す攻撃の検出はこの実装の保証外。配備側で独立領域の保全・耐巻戻しが必要。

## 後続への引き継ぎ

- 8-C1 以降は各 Caller の正規起票者、元の永続キー、祖先予算、停止・再開と現在権限を [親契約](../upper-execution-and-activation.md) に結び、同じ系列・発火・原資を使う。Goal の再評価や Job の再作成で履歴を作り直さない。どの Caller も今回未接続。
- 別 owner への移管、業務の分割・統合には、元と移行先の対応、全消費・取消・未確認曝露の保全、二重発行禁止、片側復元時の停止、独立の承認と照合が必要。旧 ExternalAgent の移行と所有権の切替は Phase 9 に残す。
- 実環境には管理者の認証、目的の同一性審査、安定した課金主体、全 writer の排他、信頼できる証跡と復元手順、OS・権限・送信先ごとの実証が必要。限定試験だけで有効化しない。連番と履歴を毎回照合するため大規模配備時の性能も別途検証する。
