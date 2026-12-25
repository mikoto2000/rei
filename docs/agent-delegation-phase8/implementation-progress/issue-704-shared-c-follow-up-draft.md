# Issue 下書き　共有 SQLite の依存照会と checkpoint 保存の競合

#764 起票前の記録。製品側の修正は #766 で統合済み。#704 の限定再確認は
[結果と統合範囲](issue-704-dot-performance-results.md) を参照する。

## 症状

通常の依存照会と checkpoint 保存が同じ SQLite DB で重なると、依存前提の SELECT と
checkpoint の JDBC commit が両方とも `SQLITE_BUSY` を返すことがある。
Windows x64 の NTFS と WSL2 x64 の ext4 で、rollback journal・busy timeout 5,000 ms を使う
使い捨て合成 DB で再現した。対象の製品 commit は
`d7157ae1be8055db3fa6b36be171927a70c98dfa`。

依存照会は外側の結果行をマップしている間に、前提を別接続で読む。
外側の読取りが続く間は writer の commit が待つ。commit 待ちの間、新しい読取りも
進めない。明示的な commit エラーの後に JDBC の `setAutoCommit(true)` が成功し、
保存を照合すると checkpoint head が進み、同じ保存イベントが一件記録されていた。

R92 の別々の試行では、HOST の提出が `DELIVERY_UNCONFIRMED` となる事例と、
Goal が `BLOCKED / RECONCILE_ONLY` となる事例を観測した。後者の試行では HOST は
worker 入場まで完了し、背景 DAG は未到達。後者の最初の例外は欠測のため、同一原因かの判断は保留する。

## 小さな再現

1. 新規 SQLite に `PersistentDependencyRepository` と `PersistentCheckpointRepository` を用意し、
   合成の親子依存と checkpoint revision 1 を保存する。
2. 依存照会で親 ID の SELECT を準備する直前に一時停止させる。別スレッドで checkpoint の
   revision 2 を保存し、commit 待ちに入るまで確認する。
3. 依存照会を解放し、読取りと明示的な commit の結果を記録する。読取りの接続数、cleanup の
   `setAutoCommit`、再読取りした head revision とイベント件数を確認する。
4. 比較として依存照会を一つの Spring read transaction に収めて同じ順序を再現する。
   最小対照では依存照会と commit の両方が成功し、revision 2 とイベント一件を確認した。

## 修正候補と検証

- 依存行と順序つき前提を同じ接続の一貫したスナップショットで読み、Project / Session の条件、
  並び順、ページの境界、現行の不整合判定を維持する。
- commit エラー時の rollback、接続 reset、永続状態の照合を検証し、確定が曖昧な場合は現行の
  保留と既消費を保持する。再提示時は同じ保存イベントと独立証跡を照合する。
- commit と応答の間の失敗を含む回帰で、同一 checkpoint の二重保存、再通知、worker の再入場が
  起きないことを両 OS で確認する。修正後に R92 の共有 C 併走セルを再校正する。
