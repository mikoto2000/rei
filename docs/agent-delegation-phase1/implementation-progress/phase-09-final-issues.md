# Phase 9 最終評価　関連 Issue と適用条件

2026-12-24 JST に GitHub の本文・状態・コメントと [#757 までの統合履歴](https://github.com/mikoto2000/rei/commits/f65057dfe7e7303b337959b487e0608ce5b3908e) を照合した。数値と当時の条件は[既存の課題別評価](phase-09-c-performance-impact.md)を参照。ここでは案C'' 採用後にどの判断に使うかを示す。各 Issue の状態は変更していない。

|Issue・状態|取り込まれた範囲|分類・残件と判断|
|---|---|---|
|[#699](https://github.com/mikoto2000/rei/issues/699) Open|#700 の DAG と #716 の混在試験|非阻害の長期改善。通常と管理 DAG の分岐数・worker 数別の排他、保持量、再照合を測る。実規模への拡張は結果を要する|
|[#701](https://github.com/mikoto2000/rei/issues/701) Open|#702 の予定と再配送、#716 の一部|非阻害の長期改善。同時 due、反復、他 Session の tick 遅延、容量を測る|
|[#703](https://github.com/mikoto2000/rei/issues/703) Closed|#754 で独自監視を終了し Wrapper 直接実行へ。30分上限と XML 検査を維持|実行方式は解消済み。時間変動は未解明。[#757 統合後の初回 B](https://github.com/mikoto2000/rei/actions/runs/51460441033/job/159024150186)で上限超過が再発。[同じ版の再実行](https://github.com/mikoto2000/rei/actions/runs/51460441033/job/159044228798)は16分08秒で成功。残る観測課題は既存経緯に関連付ける|
|[#704](https://github.com/mikoto2000/rei/issues/704) Open|#705 の Dot 一覧と固定 member|非阻害の長期改善。保持期限をまたぐ POLL / HOST 併走、再起動時の照合を実配備前に確認|
|[#706](https://github.com/mikoto2000/rei/issues/706) Open|#708 で制御 RPC。8-D は PARTIAL|10-D 着手時に検証対象を定める。実 Runtime での追加開示は[個別の有効化条件](phase-09-to-10.md)を満たすまで禁止。App Server と SDK で別々に立証|
|[#707](https://github.com/mikoto2000/rei/issues/707) Open|#708 の単発計測と #716 の待機点|非阻害の長期改善。資料追加時の履歴、独立証跡、本人承認の待ちと処理時間を分ける。#706 の実効制御を代替しない|
|[#709](https://github.com/mikoto2000/rei/issues/709) Open|#710 の固定レビュー、小履歴|非阻害の長期改善。版・指摘・本人受領・変更案の来歴照合と容量。照合を省略して短縮しない|
|[#713](https://github.com/mikoto2000/rei/issues/713) Closed|#744 の[計測入口](../../agent-delegation-phase8/implementation-progress/issue-713-reproduction.md)、固定12件|限定対応済み。大量履歴、並行実装、Git・NTFS、保全と復元ピークは 10-F の実配備前に確認|
|[#716](https://github.com/mikoto2000/rei/issues/716) Closed|#734 で[横断評価](issue-716-final-assessment.md)完了|評価作業は解消済み。性能は NEEDS_IMPROVEMENT。長期・高並列、停止時の SQLITE_BUSY、容量は配備条件。後続の修正を当時の測定値に遡及しない|
|[#722](https://github.com/mikoto2000/rei/issues/722) Closed|#747 の[9-A 診断再現器](phase-09-a-inventory-smoke.md)。固定3件|限定対応済み。当時の大規模 JAR 実測は両 OS とも0件。9-A の媒体上限や診断打切りで対象を特定できなければ実切替を保留。切替専用の診断とは別|
|[#728](https://github.com/mikoto2000/rei/issues/728) Open|#730 の旧世代・証拠固定と今回の再照合|非阻害の長期改善。資材再生成、保存期限、再検証周期、障害時保全、コスト管理。必要な版を復元できなければその対象は HOLD|
|[#732](https://github.com/mikoto2000/rei/issues/732) Closed|#746 の停止確定と照会、競合試験|限定対応済み。Goal の元実行、未閉鎖の委譲、実外部を照合できない設置は切替禁止。RUNNING の自動再発行不可|
|[#733](https://github.com/mikoto2000/rei/issues/733) Closed（not planned）|#748 の[履歴別計測](../../../scripts/perf735/README.md)と集計|本体高速化は未実施。長期改善へ。共有原資の claim が期限内に確定できない構成は有効化しない|
|[#735](https://github.com/mikoto2000/rei/issues/735) Closed|#745 の計測資材と親なし対照|限定対応済み。親付きの排他待ちと高並列の改善は未証明。受付・停止・会計の整合を優先する|
|[#736](https://github.com/mikoto2000/rei/issues/736) Closed|#742 の[逐次ハッシュ照合](issue-736-offline-verification.md)で固定試料のメモリを削減|限定対応済み。最新整合点のバックアップ、復元時間、全体のピークは対象設置で要確認。9-C の処分可否に測定値を流用しない|
|[#737](https://github.com/mikoto2000/rei/issues/737) Closed|#750 の[容量の事前診断](issue-737-capacity-preflight.md)|実環境の切替条件。保持・一時領域・退避・復元・検査の空き容量と inode を確認。予測値による製品側の全面強制は未実証|

案C'' で不要になったのは旧案件と新案件の並存・旧専用運用への復帰・全機能の同等移送を成立させるためだけの作業。上記16件には、全体がこの理由だけで不要になるものはない。個別の性能課題は限定開発を一律に止めない。対象構成で排他・停止・予算・復旧を保証できないときはその運用を止める。既存の課題と調査記録に対応付けられるため、重複起票や一律の状態変更は行わない。
