# #704　併走時の保留と共有 C の書き込み競合

#764 前の歴史的な診断。製品側の修正は #764 / #766 で別に統合され、限定セルの再確認は
[結果と統合範囲](issue-704-dot-performance-results.md) に収録した。

2026-12-25 JST。製品の確認基点は `d7157ae1be8055db3fa6b36be171927a70c98dfa`。
Windows 固定 NTFS と WSL2 ext4 の使い捨て合成 DB で検証した。試験器の修正対象は
Local ポリシーの割り当て、fixture の準備時刻、診断採取。現行製品の調査結果は下記の
独立した修正候補として扱う。確認時の GitHub main は基点より 3 commit 先で、差分ファイルは
README.md と docs/subagent-delegation-prerequisites.md。再現の基点を固定した。
[確認時の main](https://github.com/mikoto2000/rei/commit/ad8e9b44f82398c70ed24a1e6ed0e5fdb807a225)

## 初回と測定器の対照

| 対照 | 直接確認 |
|---|---|
| Windows 初回、同一ポリシー | 背景単独が完走。併走時 HOST は `registered` 後に `DELIVERY_UNCONFIRMED`、S は `UNKNOWN`。Scheduler は C に `DISPATCHING` が残り、後続ログが ParentBoot の `!failed` を拒否した。初回は最初の例外の記録がなく、Scheduler 側で先に失敗フラグが立った経路は未確定。 |
| Windows 再現、同一ポリシー、背景を終了まで待機 | JFR で `DelegationAdministration.parentLocal` の `runningPolicies.add(policy)` が HOST に `POLICY_BUSY` を返し、続いて `DotHost.deliver` が `DELIVERY_UNCONFIRMED` を返した。背景 Scheduler・Goal・DAG は完走。初回の Scheduler 保留は、旧試験器の失敗時割り込みと整合する。 |
| Windows、同じ権限の別ポリシー ID、計測区間内で試験器を初期化 | HOST は提出・再開・worker 入場まで完了。Goal の `GoalRepository` コンストラクタによる `CREATE TABLE IF NOT EXISTS agent_goal_stage_plans` が `SQLITE_BUSY` を返した。 |
| Windows、同じ権限の別ポリシー ID、準備済み | 背景単独は完走。併走で Goal の checkpoint 保存の JDBC commit と HOST の依存前提の読取りに `SQLITE_BUSY` を記録した。Scheduler は完了。S に HOST の Local 消費と子の採用を各一件保持し、Dot の受領票・採用・通知・再開と外部 Operation・debit は各 0 件。 |

JFR を外した最終の 0 件併走セルでは HOST が worker 入場まで完了し、Goal は
`BLOCKED / RECONCILE_ONLY` と診断された。そのセルの最初の例外は欠測。Dot 単独の
POLL/HOST 併走対照と既存の Goal 単独テストは完走した。

標準の併走セルでは HOST、Scheduler、Goal、DAG に同じ `local-only` と空のツール許可を持つ
別 ID を割り当て、同じ S・C・ParentBoot を共有する。Scheduler の登録・活性化、Goal の
保存サービスの初期化、DAG の checkpoint と worker の準備は負荷投入より前に行う。
背景の測定区間には Scheduler の tick、Goal の起票から検証、DAG の選択と実行を含める。
合成 C の busy timeout は製品の memory data source と同じ 5,000 ms。
`-Drei.dot.sharedBackgroundPolicy=true` は意図的に Local ポリシー ID を共有する診断用対照。
ポリシー拒否の起きた試行は時間分布から除外する。

## 製品側の最小再現と修正候補

`PersistentDependencyRepository.get` は行を読む途中で `parents` を呼ぶ。外側の
JDBC ResultSet が開いたまま、トランザクション外では前提の SELECT が別接続を借りる。
合成 C の rollback journal で、外側の読取りを保った状態から
`PersistentCheckpointRepository.save` の書き込みが commit を開始すると、書き込み側は既存
読取りの終了を待つ。前提 SELECT の別接続も commit を待つ。最小再現器は初期化後にこの順序だけを
latch で固定し、製品の読取り・保存メソッドを呼ぶ。測定器の JFR、Dot、Scheduler、Goal の
ワーカーや外部通信は起動対象の外に置いた。

- Windows NTFS と WSL2 ext4 の双方で、外側と前提 SELECT が別接続の場合、両方が約 5 秒で
  `SQLITE_BUSY` を返した。明示的な commit は失敗し、後続の JDBC `setAutoCommit(true)` は成功。
  読み直した checkpoint head は revision 2、今回の保存イベントは一件だった。
- 読取りを単一の Spring トランザクションで包んだ実験対照では、両 SELECT が同じ接続を使い、
  両 OS で読取り・commit とも成功し、revision 2 と単一イベントを確認した。
- 調査候補は、依存行と前提を一つの接続・一貫した読取りで返す方法、および checkpoint の
  commit エラー後の rollback・接続リセット・確定状態照合。初回の失敗と確定済み状態の両方を
  検査する回帰を製品側の別差分で用意し、レシート、既消費、保留、再開の一意性を照合する。
  WAL や timeout の変更、保留扱いの緩和は診断結果の採否に必要ない。

## 証跡の所在

独立の成果領域 `issue-704-evidence` に次のものを保管した。初回のログと合成 S・C・witness
のファイルコピーは SHA-256 を照合した。物理所有者のハードリンク関係を含む停止済み原本は、
試験器が記録した元の NTFS 位置に保存した。

- `windows-full-mixed-before-drain/` に初回のログ、raw spans、状態集計、S・C・witness のコピーとハッシュ。
- `windows-repro-full-mixed/` に同一ポリシー再現の例外 JFR と抽出ログ。
- `windows-distinct-policies/` に計測区間内初期化の対照と `SQLITE_BUSY` の例外 JFR。
- `windows-prepared-distinct-policies/` に準備済みの対照と checkpoint commit・依存前提 SELECT の例外 JFR。
- `windows-final-fixture/` に JFR を外した最終対照の状態と既存 Goal の確認ログ。
- `R92CheckpointContention.java`、`checkpoint-probe-windows-confirmed.log`、
  `checkpoint-probe-wsl.log` に最小再現と単一接続の対照。

0 件の異常系列は製品診断の原本に残し、後続の採用分布から除いた。
