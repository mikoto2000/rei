# #716　待ち時間の内訳と改善候補

[結果](issue-716-performance-results.md)・[復元](issue-716-recovery-results.md)・[事前基準](issue-716-performance-plan.md)・[総括](issue-716-final-assessment.md)

## 測れたコストと推定の境界

| 環境 | 追加数 | exposure | states | seek | 初回 P06 | P06 p95 | enter | inside |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Win | 0 | 0.0021 | 0.0038 | 0.0010 | 13.852 | 11.956 | 7.781 | 4.520 |
| Win | 100 | 0.0119 | 0.0183 | 0.0014 | 14.925 | 13.706 | 7.834 | 4.662 |
| Win | 1000 | 0.1480 | 0.1881 | 0.0016 | 16.254 | 22.122 | 7.547 | 4.572 |
| Win | 10000 | 10.0624 | 11.7904 | 0.0015 | 34.076 | 34.501 | 8.197 | 4.539 |
| Win | 100000 | 103.5607 | 105.3635 | 0.0016 | 211.270 | 288.538 | 7.833 | 3.973 |
| WSL | 0 | 0.0020 | 0.0032 | 0.0008 | 19.987 | 17.538 | 33.987 | 3.479 |
| WSL | 100 | 0.0112 | 0.0163 | 0.0013 | 17.905 | 17.520 | 25.216 | 4.063 |
| WSL | 1000 | 0.1466 | 0.1694 | 0.0014 | 16.064 | 17.999 | 30.056 | 4.173 |
| WSL | 10000 | 3.9741 | 4.3679 | 0.0014 | 23.349 | 24.338 | 25.449 | 4.168 |
| WSL | 100000 | 38.6183 | 38.2568 | 0.0014 | 87.162 | 87.391 | 33.185 | 3.541 |

単位 ms。左3列は各 DB 閉鎖後の読み取り専用 Python SQLite の初回を除く10回の p50。exposure は同一原資の未確認件数を求める結合、states は状態別総数、seek は主キー1件（0件時は不在）。右は製品 Java の P06 初回・準備後10回の p95、証跡フェンスへの入場と callback 内の準備後 p50。Python と JDBC は版も接続条件も違うため両列の差引きや寄与率の算出はしない。

1. **同じ原資の履歴**。[claimHeld](../../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java) の先行操作控除を除いた中核の件数取得は両 OS の EXPLAIN で delegation_attempts_by_exposure → delegation_possible_operations の covering index。全 DB を無条件に走査していないが、この分布では過去のほぼ全 Attempt が同一 scope。10万で10,000件が POSSIBLE。seek はほぼ一定、states は SCAN と一時 B-tree。WSL dbstat では attempts 51,750,912 B、operations 12,944,384 B が支配的。索引が存在しても範囲の増大は避けられない。P06 の増加と向きが合う。JDBC の statement 別実行時間、同期書込み、OS ページキャッシュ別の寄与は未分離。states は探索用対照で、実際の全照会が全件走査するという証拠ではない。
2. **親の排他と再照合**。[ParentBoot](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) では mutex 内で owner と binding、独立ファイル、guard なら現在の権限等を確認する。enter はロック待ちと入場確認を含み、inside は callback 部分で取得前後を含まない。1千 M03 の1→16並列で Local p95 は Win 524→2,188 ms、WSL 427→2,044 ms。各8件なので最大値相当。読取専用 witness の enter p95 はそれぞれ15.5→32.7、41.6→23.4 ms と単調でない。排他の存在は確定、長い待ちの全てを mutex に帰属できない。単体 P08、親12件での P13-common と238件の P13 は、単一ファイルの照合と起動時の複数媒体の再点検を分けて測る必要を示す。独立証跡数だけ変えた実験は未実施。
3. **競合**。同一 Session の RUNNING 部分一意制約と SQLite エラー5を区別した。[GoalRepository](../../../src/main/java/dev/mikoto2000/rei/goal/GoalRepository.java) の claim・stop は別 transaction。停止前の閉鎖照合と書込みを含み、競合が起きた SQL や特定のロック昇格は未確定。新しい操作の受付に失敗した場合と、すでに claim した Goal の停止を確定できない場合では復旧手順が異なる。上位 GoalLoopService の全救済経路の再現ではない。追加のホスト再試行は0、ドライバ内部待機の回数は未取得。Windows 10万 M09 の ledger.stop は p95 232 ms、WSL 100 ms、両方16件。M06 の共有最終枠と M05 の二次承認には二重消費なし。
4. **接続・JVM**。1千件で C の取得成功は14,967 / 15,069、累積5.42 / 1.42秒。C のみで open の和は並列区間を含む。接続数そのものは同時保有数を表さない。S の transaction 開始・終了、fsync、プロセス待ちや個別の割当は未分離。GC 累計21 / 23 ms は当該 JVM 内の秒単位の遅延すべてを説明しない。M10 の割当増大には計測キューも含まれる。次回は専用の対照で JFR と DB の transaction 前後計時を取り、無計装との差も測る。
5. **保存物・復元・OS**。R05 はディレクトリ走査と digest、R06 はコピー・再走査・全列比較・整合性確認。10万で Win の R05 約0.5秒に対し R06 は約19秒。ファイル数と全行処理の双方を次の分離試験に残す。R09 は不一致前の現行点確認を含み、破損1ファイルの hash 単価ではない。合成 Git 初期化は Win 597〜666 ms、WSL 92〜137 ms（履歴登録込み）。R08 でも Git 子プロセスを起動し、0件の時点で約209〜239 / 6〜7 ms。複数ファイル照合、Git 起動、保護応答読込の寄与、Windows のファイルシステムや保護ソフトの固有コストは未確定。Dot は既存の submission と再開の照合、Scheduler は再発火拒否であり、polling 周期ごとのCPUや自動サービスの常時負荷を外挿しない。

## 提案する順序

全候補の効果は未実装の推定。費用は小（計測・切分け）、中（局所的な制御）、大（複数媒体の設計検証）の相対値。閾値超過のある測定を点数の平均で相殺しない。保全不能、二重発行などの P0 は観測していない。

| ID・優先度 | 条件・観測・利用者影響 | 原因の確度 | 次の比較案・負担・見込み | 必ず再検証する契約 | 時期と対応先 |
|---|---|---|---|---|---|
| A1 P1 | 1千件の混在で停止段階 BUSY、Win 6 / WSL 1件 RUNNING 残留。同じ Session の再利用を阻害 | 未確定状態は確認、競合 SQL は推定 | 同一 C writer を区分し、停止時の再読取と同じ claim に限った有限の確定処理を比較。中、残留削減を期待 | token・失効・現在権限、古い stop の拒否、発行再試行なし、停止不能を表示 | Goal を対象にする前。#716、#701、#704 |
| A2 P1 | Windows P06 は1千→10万で17.25倍、共有枠を使う新規受付が遅れる | 大きい同一 scope は確定、結合の寄与率は未確定 | POSSIBLE 側起点の実行計画と現状を分布別に比較。小〜中、探索範囲縮小を期待 | 先行枠控除、同一原資、Grant と手動の最終枠、UNKNOWN と失効 | 実環境前。#716、#699 |
| A3 P1 | 10万で 9-A 診断不可。対象を棚卸しできない | 64 MiB 超過確定 | 上限直下・直上の独立試験後、読み取り専用の逐次検査・総量制御を設計。大、対象拡大を期待 | 途中結果で許可しない、改変・リンク・別 owner と復元不能を拒否 | 該当規模の9-C 候補選定前。#722 |
| A4 P1 | M03 16並列 p95 は2.17 / 1.70秒。親238件の起動照合にも秒単位の待ち | 待ち確認、資源別の寄与未確定 | まず lane 別の待ちと保持を計時。受付の平準化と証跡読取のまとめ方を比較。中〜大、末尾短縮を期待 | 権限再確認、停止優先、独立 witness 全件、保存応答一回性 | 実環境前。#716、#699、#707、#709 |
| A5 P1（追加試験） | WSL R06 は1千→10万で約9倍、Win は約7倍。追加20万では両方10倍超。媒体不一致検出にも長い待ち | 反復走査確認、行比較・ファイル別の割合未確定 | R09 と全列多重集合・コピーを分離して全媒体の逐次照合を検討。大、一時メモリと待ちを削減 | 混版、余分な行、NULL、重複、別 owner、古い点すべて拒否 | 大規模の復旧手順を採用する前。#728、#716 |
| A6 P2 | 10万で約90 MiB、未受領・未統合資料とバックアップが増える | ファイル長確認、実配備の分布不明 | まず容量予報と保全用空き領域の試算。小、ディスク不足の早期発見 | 削除・圧縮・証跡省略を伴わず復元試験 | 実環境前。#713、#709、#728 |
| A7 P3 | C の取得累計、Git 起動、短期 heap 増加、polling の費用 | 一部推定、リークは未確認 | 経路内計時と反復時間の拡張。小、不要な最適化を避ける | プールの使い回しやキャッシュを無検証で導入しない | 後続。#703、#704、#713、#716 |

まず A1 の停止結果と A3 の診断範囲を明確にし、A2 は同じデータでクエリ計画だけを比較する。A4 は先に測定し、大きな排他設計の変更を保留する。性能を理由に保全を省いてはいけない。単独の新規課題に分ける候補は A1 の停止確定で、既存の共通基盤課題から切り分ける価値がある場合に限る。

## 既存課題との分担

開始時の本文・コメントと関連 PR を照合した。全11件は OPEN、各コメント0件。#703 は診断改善済み・原因調査継続、#716 は今回の対象。他の9件は機能実装・短期の証拠あり、個別の長期評価や実配備の完了は公開情報で確認できない。ステータスや担当者の変更は行っていない。比較元 f7c7befc3 以後に S43 のコンテキスト保存と調停、StorageDatabase、バックアップ、読み取り専用診断、Windows CI 診断が加わった。以前の数値は同一条件の分母に使わない。

| 課題 | 既存証拠と今回の使い方 | 残る検査または追記候補 |
|---|---|---|
| [#699](https://github.com/mikoto2000/rei/issues/699) | [8-C2](../../agent-delegation-phase8/implementation-progress/phase-08-c2-verification.md) 998a07407、R82 の node と guard の照合回数。今回の一要素と mixed の依存枝を分ける | 1/4/8/16 node・worker 別の費用 |
| [#701](https://github.com/mikoto2000/rei/issues/701) | [8-C3](../../agent-delegation-phase8/implementation-progress/phase-08-c3-verification.md) 608ba23b6、Windows 固定時計で未到来256・無関係1万、空の50回の中央値1.488 ms。今回は既発火の再 claim と Goal 競合 | 同時 due・系列末尾・別 Session の tick |
| [#703](https://github.com/mikoto2000/rei/issues/703) | [#727](https://github.com/mikoto2000/rei/pull/727) と #730 同一 SHA の B 1200秒中断・再実行918.409秒 | CI の遅延原因。製品の遅延判定と区別 |
| [#704](https://github.com/mikoto2000/rei/issues/704) | [8-C4](../../agent-delegation-phase8/implementation-progress/phase-08-c4-verification.md) e09cf1f31、WSL2 list 各10回の6番目は終了履歴0/1千で3.879/3.882 ms。今回は POST 後の HOST と既存 POLL の区別 | 高密度 polling、本文保管期間 |
| [#706](https://github.com/mikoto2000/rei/issues/706)・[#707](https://github.com/mikoto2000/rei/issues/707) | [8-D](../../agent-delegation-phase8/implementation-progress/phase-08-d-verification.md) 134ec6f6c、Windows 制御 RPC の承認確定から claim 約339 ms の単発。今回は承認決定前の同時照会 | 実 Runtime の隔離・送信保証と、大量の応答履歴の照合は別途 |
| [#709](https://github.com/mikoto2000/rei/issues/709) | [8-E](../../agent-delegation-phase8/implementation-progress/phase-08-e-verification.md) 0f4e13fce、詳細 status 3回計 rev2〜4 969〜1456 ms。今回は rev3 の受領保留と独立評価を含む | revision 数、指摘再照合単独の分布 |
| [#713](https://github.com/mikoto2000/rei/issues/713) | [8-F](../../agent-delegation-phase8/implementation-progress/phase-08-f-verification.md) edee6c602、両 OS 合成一置換の各操作1標本。今回は同じレシピの競合と未統合保管 | 多数の実装履歴・Git オブジェクトと作業領域のピーク |
| [#716](https://github.com/mikoto2000/rei/issues/716) | [R112](../../agent-delegation-phase8/implementation-progress/review-r108-r112-verification.md) を起点に同一 S/C と Owner、独立領域の干渉を計測 | 今回の優先順と対象別の再検証条件 |
| [#722](https://github.com/mikoto2000/rei/issues/722) | [9-A](review-r113-r117-verification.md) の静的上限を変更せずに R11 を実行 | 64 MiB 前後・4,096エントリ・命令上限を独立に変える |
| [#728](https://github.com/mikoto2000/rei/issues/728) | [9-B](review-r118-r122-verification.md) b778f1a1d、各85件の過去記録と今回の現行世代を区別。版固定・媒体確認・負例を再利用 | 旧世代別継続実行、資材保管と再生成費用 |

新しい課題は作成しない。性能改善の候補は上記の課題に紐付ける。
