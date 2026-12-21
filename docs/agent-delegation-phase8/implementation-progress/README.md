# Phase 8　実装進捗

[Phase 8 の最終判定](../phase-08-final-assessment.md) · [要求と証拠](../phase-08-evidence.md) · [R108〜R112 と横断試験](review-r108-r112.md) · [最終検証](review-r108-r112-verification.md)。以下は各統合時点の履歴。

[確定した設計と判断](../README.md)を起点に各実装の適用範囲と検証を管理する。

| 対象 | 状況 | 記録 |
|---|---|---|
| 8-0 | R56〜R62 と P8-U1=C を含めて main に統合 | [PR #695](https://github.com/mikoto2000/rei/pull/695)・[設計の検証](../review-r56-r62-verification.md) |
| 8-A | 新規親の二経路を限定実装。[PR #696](https://github.com/mikoto2000/rei/pull/696) で R63〜R67 とともに main へ統合 | [実装と利用手順](phase-08-a.md)・[検証と自己レビュー](phase-08-a-verification.md) |
| R63〜R67 | 8-A の所有権・排他・使用量・障害回帰を補強。実配備は NOT READY | [対応](review-r63-r67.md)・[検証](review-r63-r67-verification.md)・[親 Host 契約](../parent-host-contract.md) |
| 8-B | 同一原資の複数 Standing Grant。[PR #697](https://github.com/mikoto2000/rei/pull/697) で R68〜R72 とともに統合。実環境は NOT READY | [実装と利用手順](phase-08-b.md)・[検証と自己レビュー](phase-08-b-verification.md) |
| R68〜R72 | 8-B の旧 writer 排除、証跡、現行上限を補強。移行判断を Phase 9 に引き継ぐ | [対応](review-r68-r72.md)・[検証](review-r68-r72-verification.md) |
| 8-C1 | Goal の限定 Local・Plan HTTP。実環境は NOT READY | [起票と利用手順](phase-08-c1.md)・[検証と自己レビュー](phase-08-c1-verification.md) |
| R73〜R77 | C1 の開始・予算・復元を補強。[PR #698](https://github.com/mikoto2000/rei/pull/698) で C1 とともに main 統合 | [対応と提供範囲](review-r73-r77.md)・[再検証](review-r73-r77-verification.md) |
| 8-C2 | 単独 DAG、Local 並列、限定 Plan HTTP。実環境は NOT READY | [実装と復旧](phase-08-c2.md)・[統合と検証](phase-08-c2-verification.md) |
| R78〜R82 | Local 依存データ、並列停止・予約、履歴照合と性能評価 | [対応](review-r78-r82.md)・[再検証](review-r78-r82-verification.md) |
| 8-C3 | [PR #700](https://github.com/mikoto2000/rei/pull/700) 後の Scheduler。限定 Host、実環境 NOT READY | [実装と利用手順](phase-08-c3.md)・[受け入れと検証](phase-08-c3-verification.md) |
| R83〜R87 | 旧 writer、発行前拒否、世代更新、証拠照合と性能 | [判断と配備条件](review-r83-r87.md)・[再検証](review-r83-r87-verification.md) |
| 8-C4 | 固定 Dot Job の限定 Host。R88〜R92 を反映、実環境 NOT READY | [実装と四 Caller](phase-08-c4.md)・[受け入れと検証](phase-08-c4-verification.md) |
| R88〜R92 | 受付拒否、再開、検証版、所有者、長期評価 | [現行契約と四 Caller](review-r88-r92.md)・[検証と判定](review-r88-r92-verification.md) |
| 8-D | 制御 RPC での一件開示。実機契約は PARTIAL、実環境 NOT READY | [実装](phase-08-d.md)・[検証](phase-08-d-verification.md) |
| R93〜R97 | 復元と診断、期限短縮、RPC の世代照合。8-D 全体 PARTIAL、実環境 NOT READY | [実装と判断](review-r93-r97.md)・[再検証](review-r93-r97-verification.md) |
| 8-E | 信頼済み Host・手動 Plan HTTP の固定一組。実環境 NOT READY | [実装と操作](phase-08-e.md)・[検証と判定](phase-08-e-verification.md) |
| R98〜R102 | 個別引用・解消確認・旧版証拠・宣言 Git SHA（案B）・[#709](https://github.com/mikoto2000/rei/issues/709) | [設計と操作](review-r98-r102.md)・[再検証](review-r98-r102-verification.md) |
| 8-F | 手動の合成 repo 限定。独立評価と個別 Git 判断。実配備 NOT READY、旧経路 HOLD | [実装・操作・R62](phase-08-f.md)・[検証と自己レビュー](phase-08-f-verification.md) |
| R103〜R107 | 部分停止、世代の失効、個別根拠、別の合成 repository による次版（案B）、[#713](https://github.com/mikoto2000/rei/issues/713) | [契約と操作](review-r103-r107.md)・[検証](review-r103-r107-verification.md)・[合成タイミング再現](issue-713-reproduction.md) |
