# Phase 8-C3　予定発火と再配送

## 実装前の確認リスト

- [x] 現行 cron の重複時刻・停止中の集約・単一 claim を固定する。
- [x] C の定義、元 due、世代、開始履歴と run を同時に確定する。
- [x] 信頼済み Host の選択、サービス主体、現在権限と一回の配送を検査する。
- [x] 共通の停止・固定受付・親予算・保護応答を Local と Plan から通す。
- [x] 専用 Grant と共有上限、停止、使用量、片側復元、再配送の増分を検証する。
- [x] 所有者限定の照合、全体回帰、品質、性能、自己レビューを記録する。

## 対象と境界

[正式依頼書](../implementation-briefs/phase-08-c3.md)の C3。対象は明示的に選択した一つの Host、本人の有限な時刻予約と発火ごとに一件の固定レビュー。製品の Application、Shell、既存の C・S、独立保管域、Local の制御モデルと Plan HTTP の loopback で検証する。[受け入れと検証結果](phase-08-c3-verification.md)参照。独立レビュー承認・main 統合は別途必要。実環境は **NOT READY**。

### 現行動作と差分

- [通常の予約](../../persistent-agent-scheduler.md)は AgentRunScope の Project、実パス、Session、作成 Run、action と日時を C に保存する。登録は PENDING。人が有効化すると SCHEDULED、イベント待ちは WAITING_EVENT。通常の Tool には同じ所有範囲の照会と待機中の取消だけを残す。登録済み action の上書き、一般的な編集・pause・再開操作はない。新規に作り直す場合も旧 run、履歴、消費は残す。
- `AgentScheduleDispatcher.tick` は既定無効。既存の Scheduler と Tool permission の両方が必要。1 Dispatcher は同時 1 件、C の部分一意 index は同じ Project・Session の RUNNING を 1 件に制限する。claimDue は due・ID 順の候補を writer 内で選び直し、RUNNING・新 run と履歴を同時保存。通常経路は従来の gateway、Goal 待機、`dot-resume:` に振り分ける。WAITING は完了を待ち、失敗・取消は繰り返さない。不確かな通常 run の手動照合は FAILED。再起動だけで RUNNING を再投入しない。
- interval は 1分〜366日。cron は秒 0 の六フィールドと明示した zone。どちらも 2〜100 回。成功時に remaining を 1 減算。interval は完了時計＋周期、cron はその時計から次の有効な時刻を求める。停止期間の穴は埋めず、実行中の追越しはない。DST の欠落・反復は既存の CronExpression と ZonedDateTime に従い、UTC instant を保存。人の照合で初めて finish できた回は、その時の時計を使う。時刻が巻き戻っても確定済みの発火世代は巻き戻さない。
- 管理対象の ID は `timer-managed-` で始まる。人の有効化後の待機状態を ARMED として区別し、SCHEDULED を読む旧 Dispatcher の通常 chat へ渡さない。`review/v1/` に続く action は手順のハッシュ。文字列を真似ても Host は作れない。既存の Web 投影、Tool、通常一覧、通常の activate・finish・reconcile には混ぜない。管理対象を最初に分岐し、Host 不在でも他の入口への再配送はしない。破損した定義は UNKNOWN に隔離し、他の予定の先頭に残さない。SQL 書込み失敗はその transaction を取り消す。

## 利用手順

### Host の責任

この版では管理者による明示組込みが必要。production の自動配線、任意の Shell 文字列・モデル出力からの新規登録、再起動時の暗黙の再選択は提供しない。実装例は [ScheduleFixture](../../../src/test/java/dev/mikoto2000/rei/temporal/ScheduleFixture.java)。既存の `ParentBoot` を 1 個だけ使い、同じ `memoryConsolidationDataSource` 上の checkpoint と timer を渡す。Host が独立の所有者認証、権限変更時の排他、実行期限、有限 worker の停止と回収を引き受ける。

1. 管理 Shell の呼出し元を `authenticatedShell` から得る。SHELL、EXCLUSIVE、非子 Session、親モデルの実行範囲外に限定する。単一のローカル利用者 `local-shell` が委任者かつ保護データの owner。任意の複数ユーザーやリモート呼出しには開かない。
2. `ScheduleDelegations.Authority` は Project の実在・実パス、Session の所有、サービス `rei-scheduler` への委任、Host 選択、現在の許可能力・Policy と期限を検査する。同期中にも呼ぶため I/O や再入を避け、変更は同じ Installation の `change` を通す。証明できなければ例外で拒否。配送 worker や RequestSource.WEB という内部 run の表現には権限がない。
3. `ScheduledReview.local` は管理済み rei の Tool-free profile に限定。`PlanShellExecution.scheduled` は [8-B の管理手順](phase-08-b.md)で管理者審査と人の承認を終えた原資を使う。subject に `scheduler` を明記し、対象 Project、モデル、account、目的、許可資料、期待結果、期限、上限を確認する。手動・Goal・DAG 単独の承認は不可。複数一致、グループ分割を要する資料、利用不能なモデルも拒否。登録時に開示物を保護保存し、元の参照と Grant の lineage、digest、決定を固定する。後からファイルや Grant を差し替えてもその内容に切り替えない。

以下は専用のテスト Project で使う Application 呼出しの形。`review` の選択はどちらか一方。Clock、登録者、boot、設定と executor は信頼済み Host が保有する。

```java
var service = new ScheduleDelegations(timers, boot, authenticatedShell, authority, executor);
var review = ScheduledReview.local(owner, admin, boot, "review", "Inspect");
var id = service.register(review, "policy1", clock.instant().plusSeconds(3600),
    action -> timers.scheduleInterval(Duration.ofMinutes(1), 2, action, owner.conversationId()));
```

Plan 側は次の選択を使う。ここでのモデル名と account は loopback 専用。cron では登録関数に `action -> timers.scheduleCron("0 * * * * *", "Asia/Tokyo", 2, action, owner.conversationId())` を使える。

```java
var review = plans.scheduled(owner, boot, new StandingPlanDispatch.Input(
    "inspect", "review", "default", "allowed", List.of("docs/a.md"), "{\"checked\":true}"));
```

### Shell

本人の Project と Session に切り替えて確認する。以下では ID を `<id>`、発火の run を `<run>` と表記する。最初に表示された本人の ID を使う。通常 timer の有効化、管理予約の有効化、Grant の承認は別の判断。管理専用の `stop` は通常の `/timer` 補完には出ない。

```text
/timer list --managed --format json
/timer show <id> --format json
/timer activate <id>
/timer history <id> --format json
/timer cancel <id>
/timer stop <id> --run-id <run>
/timer reconcile <id> --run-id <run> --format json
/timer reconcile <id> --run-id <run> --acknowledge-uncertain-side-effects
```

- `list` は該当所有範囲の ID を最大 256 件返す。`show` と `history` は予定の状態、定義版、due、zone、残回数、Host の選択、将来分の取消、各発火の世代・実開始・run・receipt と現在の整合性を返す。時刻は epoch ミリ秒。親の診断に停止版、子、Attempt、Grant、予約、使用量小計、欠損数、外部未確認数、採否・固定版を含む。資料・保護応答本文は表示しない。`selected` は現在の登録との対応のみを表し、送信可能性の保証には使わない。
- 管理操作は R23 の `rei.delegation/v1`。照合済み 0、所有範囲外 3、保留中・不整合は 6。登録不能や入力不備等は共通エラー。CLI の直接試験は本人 show JSON と別 Session の history 拒否、他の状態遷移は主として Application で検証。Shell 全例の実機確認は未実施。
- `cancel` は未取得を取消し、取得済みなら同じ run の将来分だけを C で取り消す。当回を閉じるには別途 `stop` が必要。`reconcile` は既に封印済みの同じ結果の履歴反映だけを許す。明示の不確定承認は未配送の STOPPED、または S の停止確定を確認した UNKNOWN で worker 不在時に限り予定を FAILED で閉じる。不明量や曝露を残すため、操作後も保留の診断を確認する。

## 発火と保存の順序

| 確定点 | 記録と確認 | 中断時の扱い |
|---|---|---|
| 登録 | C 既存の予定・繰返し行と `agent_schedule_bindings` を同じ transaction に保存。定義版は ID、登録時刻、Project・root・Session、作成 run、手順ハッシュ、周期または式・zone、総回数、サービス、委任者、Policy、期限に束縛。Host 内の permit は commit 後に公開 | 未公開なら起動できない。既存定義から権限を推測しない |
| 正規起票 | C `claimDue` で ARMED から RUNNING に更新し、開始履歴と `agent_schedule_firings` の CLAIMED を同時保存。ID・定義版・世代・元 due を長さ付き SHA-256 の `firing/v1` に固定 | 失敗は全体 rollback。commit 応答消失後は同じ run と receipt を読む。実開始・再配送回数を発火キーにしない |
| 配送 | `CLAIMED → DISPATCHING` の条件更新で一人だけが進む。手順、現在の権限、元開始履歴、残回数、直前 receipt と当該予定の過去世代を検査。`ParentBoot.openFiring` の root と task は receipt。authority にサービスと定義版、run・実開始を含める | 重複は新しい root を開かない。元 run を指定して照会する。途中状態で次の発火を作らない |
| 受付・予算 | C の `CheckpointParentOrigin` は実際の発火行を head として用いる。`ParentCommands.Batch` と `ParentActivation` の手順受付を一括保存。安定 slot `scheduler/v1/0`、path `scheduler`。root・子の独立 witness、S の親受付、子、予約、外部 claim を既存順で確定 | 停止や owner epoch 交代、権限縮小、既存 child、予約保留で後続を拒否。C から S の成功を推認しない |
| 結果 | 共通の採用判定と保護保存を経て S に version 1。親の受領処理で C の手順と response を結び、停止排他内で元の受付、child、保護参照と digest を RESULT に固定する。`.schedule` に C の結果と共通台帳の証明を独立記録してから ACK | RESULT だけでは成功扱いにしない。停止前に存在した封印と一致しない場合は採用や受領のやり直しを禁止 |
| 閉鎖・完了 | 正常時も親を閉じる。現在の証跡が MATCHED のとき、C で発火を COMPLETED にし、既存の finish、履歴、remaining、必要なら次 due・世代と前回 receipt を同時更新。新しい permit は元の選択と確定した次世代が一致する場合だけ公開 | ACK・finish の失敗では元 run の封印済み結果だけを照合する。採用後でも封印前に失敗した場合、採用済みの S は残し、後から新しい結果 receipt を作らない |

### 予算と外部送信

- 予定全体の上限は総回数・remaining と有効期限。発火の物理枠は `StandaloneSubAgentBudget.forFixedPlan(1, 1, 0)` による 1 回、親予約の正本と観測は S。Local は 1 購読で、外部 Attempt・Operation・Grant debit は作らない。Local 予約意図 2 と確認済み 1 を区別し、確認失敗で再利用しない。未報告を 0 に変換しない。
- 外部は人が承認した固定計画について、同じ account・課金原資・モデル・profile・資料・用途・決定版を再確認する。共通の `GrantBook`、`GrantPolicy`、`GrantReservations`、`PlanShellActivations` と操作台帳で、原資、lifetime、per-activation、未確認曝露、現行 Policy を適用。予約中の別経路と最後の枠も競合させる。新しい世代でも累積値を保持する。R68〜R71、LEGACY_UNRESOLVED の閉鎖を引き継ぐ。
- 予約、claim と HTTP handoff は別々の確定点。送信の可能性が残る Operation を自動で再送しない。後着の終端・観測量は元 Operation に照合する。過去の成果を差し替えない。token と Provider 課金確定は区別する。
- C、S、独立保管域、実際の購読・送信をまたぐ原子性は仮定しない。部分確定を保留し、現在の証跡・消費を保全する。動的な Goal・DAG 生成、Tool、追加開示、他 Backend への代替は提供しない。

### 停止と照合

将来分の取消は待機状態の条件更新または当回 run に対する FUTURE_CANCELLED。既に取得した当回は独立に進む。配送前の停止は CLAIMED から STOPPED への条件更新。配送と競合したら worker の閉鎖フラグと同じ親の R56 を使う。親公開を直列化し、参照取得のロックを解放してから親を停止する。外部終了や worker の終了を権限のロック内で待たない。

R56 の独立 pending、C intent、S root 閉鎖と停止版、C 確認、独立 done を引き継ぐ。確定後の予約、購読、claim、送信、採用、新規結果封印を認めない。取消通知や割り込みだけを停止完了の根拠にしない。`stopFence=COMMITTED` はホストの閉鎖。Provider の停止、課金停止、外部終端にはそれぞれ別の証拠が必要。

履歴上の COMPLETED と現在の `integrity` を別表示する。元の RUNNING・完了履歴、世代・定義版、root、C 手順、S の受付と採用版、保護成果、外部なら Operation と Grant debit、独立 root・child・発行証跡、停止の epoch と版を照合。封印未確認や読取不能は UNVERIFIED、期待値との矛盾は INCONSISTENT。証拠が不足する場合は過去の履歴を消さず、次世代を発行しない。別 boot は照会専用。新規配送権限を元の DB から復元する機能は提供しない。

## DB と切り戻し

- C は既存 `memoryConsolidationDataSource`。`ScheduleReceipts` が既存 Scheduler と同じ初期化順で新設する。`agent_schedule_bindings(id, revision, service, delegator, policy, expires, zone, total, generation, due, previous)` と `agent_schedule_firings(id, generation, due, started, run, revision, receipt, state, root, admission, child, response, digest)`。後者の主キーは ID と世代で、run・receipt・root・admission に個別の一意制約。`agent_schedule_history_owner(id, sequence)` を追加。既存の列や行を置換しない。
- S の `storage.db` は **38 → 38**。既存 parent、Grant、Attempt、Operation、保護保存を使う。`StorageMigrationCoordinator` の新規 migration は不要。検証用の一時 DB のみを使用する。
- 切り戻しは新規登録・予定を閉じ、実行中の停止、元 run の照合、元所有範囲の照会を維持する。独立領域を消さず、同じ原資に対する旧経路への自動転送も行わない。C、S、保護データと独立証跡を区別して保全する。整合するバックアップから隔離環境へ復元し、同じ所有範囲と witness を確認する。S だけ、C だけの巻戻しや証跡の再生成で利用枠を開けない。
- `CLAIMED` のままの未配送は元 run を確認して停止する。`DISPATCHING` で失われた worker、原本欠損、親の停止未確認、不完全な RESULT は保留を継続する。状況によっては同じ Session の通常予定も部分一意制約で待つ。復旧不能な中間状態の強制解除や定期実行の自動再選択は今回提供しない。

## 後続への引き継ぎ

8-C4 は Dot の元 submission と受理世代・承認版を正規の writer で固定し、他 worker でも同じ receipt を参照する。サービスと委任者、現在の権限、Host、Grant を別に確認し、R56 の停止後に新しい採用や結果 receipt を生成しない。片側確定では元の予約・観測・曝露を保全し、履歴と現在の証拠を分ける。Dot の既存再開予約をこの定期委譲に置き換えない。

Phase 9 では旧 writer と新しい予約状態の共存条件、旧履歴、途中の発火、停止・Grant と原資の独立証跡を移行対象として扱う。production Host には本人とサービス主体の証明、権限変更時の排他、稼働中の worker 回収、保護保存と witness の運用、実接続の認証・課金・停止の検証が必要。該当フェーズの実装は未着手。
