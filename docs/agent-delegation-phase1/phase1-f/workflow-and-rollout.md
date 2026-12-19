# Workflow と切替・復旧・旧データの処分

[R111 の工程とゲート](phase-09-roadmap.md)を適用する。以下の Release U0・U1 は GO、U2・U3 は HOLD、U4 は HOLD・別承認。利用者判断 U1〜U4 は不変。

## 公開 Workflow

初回は [8-F の限定経路](../../agent-delegation-phase8/isolated-implementation-workflow-design.md)と[P8-U1=C](../../agent-delegation-phase8/confirmed-decisions.md)を適用する。

```mermaid
sequenceDiagram
  participant U as 利用者
  participant W as Workflow
  participant A as 承認と台帳
  participant D as Delegation
  participant G as WorktreeとGit
  U->>W: /implementation request と spec
  W->>A: plan と grant を照合
  U->>A: 作業範囲と実行を承認
  W->>G: 予定した base から Worktree を作成
  W->>D: 限定した変更提案を委譲
  D-->>W: 固定資料への提案
  W->>G: ホストが検査と隔離適用を行い管理テストで成果を固定
  W->>D: 別の評価者に評価を委譲
  D-->>W: 評価と根拠
  U->>A: 評価済みの固定成果を受領
  U->>A: 受領とは別に commit を承認
  W->>G: 承認した head を commit
  U->>A: 対象と head を再確認し merge を承認
  W->>G: claim を照合して merge
  G-->>W: 最終 ref と結果
```

| 段階 | 公開操作の設計名 | 事前条件・出力 |
| --- | --- | --- |
| 仕様 | `/implementation request`, `plan`, `status` | request ID、base/ref、編集範囲、テスト、Profile 候補。ユーザーは spec 変更可。新 digest は旧承認を失効。 |
| 作業 | `/implementation approve-run <id>`, `run`, `cancel` | 最小権限 grant、isolated checkout、再試行可能な setup、実行 ID を記録。Lock と lease で並行操作を防止。 |
| 検証 | `/implementation diff`, `test`, `evaluate` | ファイル・テスト結果を artifact digest に固定。独立評価者に別選定と read-only workspace を要求。 |
| 採否 | `/implementation accept <id>`, `reject` | 人の受領と評価 verdict を独立記録。却下後は変更単位を新 revision で起こす。 |
| Git | `/implementation commit`, `merge` | それぞれ対象・承認者・期待 ref を照合。commit 前に差分、merge 前に head/base と保護条件を再検証。 |
| 復旧 | `/implementation reconcile <id>` | claim と Git ref を照合。外部成功後に保存失敗しても同じ merge を再実行せず結果を登録。 |

レビュー `/review request/plan/run/status/accept`、チュートリアルレビュー `/review tutorial request`、再レビュー `/review rerun`、修正提案 `/review propose-fix` を同じ request/revision/approval の契約に揃える。通常レビューは参照範囲と評価基準、チュートリアルは教材の順序・実行条件と成果、再レビューは旧指摘 ID と新 diff、修正提案は証拠・影響と提案パッチをそれぞれ保存する。修正実行が求められた場合は新しい `/implementation request` を作り、review の承認を実行に継承しない。親 Tool は request 作成・status/結果参照・提案まで。承認主体と承認 UI/API の principal をサーバー側で固定する。

## Release 段階

| 段階 | 新規要求の所有者 | 既存要求・切替条件 | 失敗時 |
| --- | --- | --- | --- |
| U0 inventory | legacy | 件数・状態・ID 参照・バージョン採取。fixture で復元できることを示す。 | 変更無しで中止。 |
| U1 探索 | legacy | 新 routing は静的/読取のみ、副作用や外部問い合わせ禁止の比較。契約差と未所有 ID がゼロ。 | new flags を閉じる。 |
| U2 選択切替 | per-entry/per-runtime に一意 | 新規を small cohort で新に割当。旧 ID は旧で read/resume/cancel、状態が不明なら止める。 | new の新規受付のみ停止。既存 owner は維持。 |
| U3 入口統合 | new | legacy 新規停止。legacy in-flight・承認・checkpoint・lease・worktree claim を drain または手動保留。2 窓分の照合とレポート承認。 | dual writer を作らず、まだ未所有の要求だけ旧受付に戻す。 |
| U4 旧データ処分 | new | U3 受け入れ後。対象別の保存義務、依存・保全・復元の証跡を確認して別権限で実行。 | バックアップ復元リハーサル。不可逆な対象は個別承認まで保留。 |

routing table は `entrypoint + operation + rollout cohort` をキーとし、create 直前に一度だけ評価する。`legacy:<id>` と `delegation:<id>` を永続関連付けし、再配送で設定が変わっても既所有者に返す。旧 ID は従来の cancel/refresh 経路を保持する。canary 比較は side effect を伴わず、記録済み入力と結果を使う。新旧の DB は各々一 writer。事故時は durable deny を先に確定し、実行済みか不明の外部要求と Git claim は隔離キューで照合する。

## 有効化と切り戻しの採否

有効化は local 手動、候補表示、外部単発、scope 限定の standing grant、上位入口の順。段階ごとに管理者と利用者の承認、differential fixture、残予算、未確定件数、取消・復元状況を照合する。エラー増加、重複受付、保護対象の取り違え、未計上使用量は promotion を停止し、operator が実行を保留できる。保留は対象、最後に成功した gate、receipt・evidence と再開条件を記録する。ロールバック前に owner map と lease を確定、対象外の通常チャットを維持する。古いバイナリで新状態を復旧する場合は stale writer を排除し、既に送信済みかを照合してから新規だけを開ける。

## U4 対象の棚卸し

| データ | 既存 owner | 読取停止・処分条件 |
| --- | --- | --- |
| 通常チャットと Local SubAgent の checkpoint、checkpoint heads/revisions/event keys | 通常チャット・Durable SubAgent | U4 対象外。既存の通常 retention だけを適用する。 |
| external review、review continuation、Claude session | Review repository・各 session ディレクトリ | 参照/再レビュー/export の需要を確認。client/session 外部側は別扱い。token や認証キャッシュを含めない。 |
| implementation request/evaluation、worktree metadata、merge claims | Implementation repository・Git executor | 残存 claims と対象 upstream を照合。dirty/unmerged/他ユーザー所有は保全。Git refs、外部 Worktree、既存成果物は処分対象から除外。 |
| Tool approval/continuation、Goal/attempt/history、RunRegistry | 既存承認、Goal/Scheduler、Run | 共有テーブルと共有データは U4 対象外。既存の通常 retention だけを適用する。 |
| legacy YAML/旧 exporter | 管理者 | 実効構成・rollback 参照・利用状況を照合し、再現・復元できる版を保管。 |

U4 は明示的な所有関係と allowlist を満たす旧 ExternalAgent 固有データに限る。認証、共有の承認・予算、安全記録・未確定操作、未マージ成果物は保護する。Phase 9 の独立した承認後にだけ実行し、通常 retention と別に運用する。

候補生成は dry-run。DB/テーブルごとの実在位置、ID allowlist、件数、関連、保持期限、backup checksum、法的・運用 hold を manifest に出す。実行時は同じ manifest を再計算し差があれば停止、参照順を検証して DB ごとに transaction、他 DB への処理は checkpoint 後に許す。ファイルは許可済み root の path と owner を再確認して同一 volume quarantine に移し、復元可能な状態で保持期間満了を待つ。再実行は manifest key で skip/reconcile。drop や物理削除の承認は dry-run と別で、今回の設計作業では実行しない。

## R21 の移行時フェンス

従来 Shell の Local 手動入口では、v1 ID を `.local-owners` に確定してから設定を公開する。削除・無効化した ID も予約を保持し、破損・読み取り失敗の場合は旧手動経路への切り替えを拒否する。未移行の親 Tool・上位機能と旧作業の復旧には適用しない。Phase 9 で旧受付の停止を証明して [移行フェンスを撤去](implementation-briefs/phase-09.md#r21-の移行フェンス撤去) する。

## Phase 9 の既存環境切替

各 Release 段階で、[R33 の移行手順](../implementation-progress/review-r33-r36.md#r33-既存環境の移行) に従って対象ごとの owner・保留・操作証跡を引き継ぐ。U0 で既存領域と旧経路利用済み口座を診断し、U2〜U3 の切替では旧新規受付の停止、未確定分の照合、発行権移行、新規受付開始に個別の判定を置く。旧経路は残存 ID の照合先を確保してから撤去する。切り戻し時の受付停止と対象の保留も個別に記録する。

Release 段階 U3（入口統合）とは別に、[利用者判断 U3](../confirmed-decisions.md) は旧実行が不明のままの独立した新規委譲を扱う。U4 の処分承認を R33 の移行や有効化の前提に含めない。

[Phase 9 の R62 ゲート](implementation-briefs/phase-09.md#r62-経路別の切替と撤去判定)を入口・利用契約別に適用する。限定 Workflow が成功しても旧の非代替機能と未解消成果を保持し、認証・課金変更、所有権移転、撤去、U4 処分を個別に判断する。

## Phase 9 の旧系列と発行所有権

[保留解消の証拠と順序](../../agent-delegation-phase8/implementation-progress/review-r68-r72.md#r70) を R62 の移行・撤去判定に加える。旧担当の照合手段を残す。片側復元と切り戻しでも旧 worker を再発行可能にしない。解けない対象は HOLD とし、有効化と U4 の処分承認を分ける。
