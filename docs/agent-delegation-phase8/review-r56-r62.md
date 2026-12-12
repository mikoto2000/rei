# Phase 8-0 独立設計レビューへの対応

対象は `b96b07d76ae71d268cc5c2b304ff3943d31cbe27` の条件付き PASS。今回の提出物は更新した設計と実装時の通過条件。[利用者判断 P8-U1=C](confirmed-decisions.md)は確定済み。技術案は以下の各正本で管理し、[旧レビュー](design-review.md)の判定は当時の記録として扱う。[検証結果](review-r56-r62-verification.md)と[試験の入力・期待値](test-strategy.md#レビュー追加試験)を参照。

## 指摘と判断の対応

| 指摘と現行の根拠 | 比較と採用した設計 | 実証が必要な点と閉鎖条件 |
|---|---|---|
| R56 高。元 DB の停止と S の更新間に別 worker が進み得る。StorageDatabase の monitor はプロセス内。ledger の handoff は claim 後にも supplier を呼ぶ | 二つの読取りでは間に更新できる。[起票元の閉鎖・共通排他・S の停止 commit](persistence-and-recovery.md#r56-停止の確定と排他)を採用。元の業務状態を残し、部分保存を独立記録で検出する | 8-A R56a〜d。別 boot、旧 epoch、分割開始、Local の効果、採用・投影を両順で試す。開始点を管理できない経路は無効 |
| R57。ToolLoopSupport のプロトコル保存や Run 単位の offer だけでは二件の正規受付と再配送を分けられない | call ID と Task hash は変更・一致があり得る。[親 step と元 ordinal](upper-execution-and-activation.md#r57-親の-tool-要求を固定する位置)をホストが保存し、同一入力の既存 receipt を返す | 8-A R57a〜d、C1〜C4 と E は CX。承認継続や Checkpoint で元記録を証明できなければ照合だけ |
| R58。PlanStandingGrants の scope 由来の単一系列と管理名だけでは独立した目的を表現できない | ID 自由新設は枯渇・失効を迂回する。[人の用途審査と消費系列](standing-grant-design-r34.md#r58-用途の確定と管理操作)を対応させる。原資は共有 | 8-B R58a〜c。旧系列を保持し分割・統合を拒否。帰属未解決なら発行保留 |
| R59。現行 claim は前操作の検証が必要で、曝露は scope 内の POSSIBLE を数える | 親に応答を含めるだけでは追加発行が不可視。単純に上限を増やすと通常発行にも影響。[未終端の親に限定した子 claim](host-tool-and-disclosure-design-r37.md#r59-同一-turn-の追加発行)を別に拘束する | 8-D R59a〜c。各 writer が追加枠を強制できない場合は送信不可。部分終端で全解放しない |
| R60。PlanAppServerRpc の従来の reader と固定版 schema は人の承認を待てる保証を与えない | 無期限保持・再接続を除外。[有限待機](host-tool-and-disclosure-design-r37.md#r60-追加承認と生きている応答先)を生存中の元 RPC に限定する | 8-D R60a〜c。実効待機時間、id 寿命、追加推論・停止を証明できなければ人待ちを閉じ、未承認エラーも送らない |
| R61。LocalAgentBackend の応答名等は実体の由来や評価主体を証明しない | A の一律許容と B の一律必須から C へ。[六経路の証拠](backend-capability-matrix.md#r61-実効モデルの証拠)と[評価者選定](isolated-implementation-workflow-design.md#r61-選定と実効モデルの再照合)を分ける | 8-F R61a〜d。独立性または required の相違未証明なら保留。自動降格・差替えなし |
| R62。旧 IsolatedImplementationService の commit 時点と対象 ref、旧 CLI の契約が新経路と異なる | 一括置換を退け、[限定完成・配備・同等性・撤去](isolated-implementation-workflow-design.md#r62-既存契約との比較)を個別判定する | 8-F R62a〜c と [Phase 9](../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md#r62-経路別の切替と撤去判定)。未代替の利用契約は維持 |

## 既存契約との照合

- [U1〜U4](../agent-delegation-phase1/confirmed-decisions.md)。外部自動は既定無効、恒常許可は対象限定。単位別 Strict / Observed、U3 の独立再実行、U4 の安全な撤去後の別処分を維持。旧 Session の保全は切替の安全確認に必要な期間に適用し、撤去後の恒久的な互換 API を要求しない。
- [R1〜R4](../agent-delegation-phase1/review-resolution.md)・[R5〜R9](../agent-delegation-phase1/phase1-d/review-r5-r9.md)の発行、停止、観測と運用拘束を分離。親 Run、Approval、Budget、既存 Repository を拡張し、SPI に Caller・RPC 型を渡さない。
- [R10〜R15](../agent-delegation-phase1/phase1-e/review-r10-r15.md)、[R16〜R18](../agent-delegation-phase1/implementation-progress/review-r16-r18.md)、[R19〜R24](../agent-delegation-phase1/implementation-progress/review-r19-r24.md)の登録権、現在権限、Role、旧 ID・データ、Workflow、人専用入口、直接 FS と Tool の分離、R23 を維持。通常 chat と /resume の変更なし。
- [R25〜R32](../agent-delegation-phase1/implementation-progress/phase-05-product.md) の固定計画、保護保存、親枠、所有権、通知と照合、製品試験を継承。[R33〜R36](../agent-delegation-phase1/implementation-progress/review-r33-r36.md) の移行保留、R34 の七判断、実例に基づく共通化と資料評価範囲を守る。
- [R37〜R40](../agent-delegation-phase1/implementation-progress/review-r37-r40.md)の要求・実行・開示・発行、共通観測、期限・実体固定を維持。[R41〜R45](../agent-delegation-phase1/implementation-progress/review-r41-r45.md)の後着、異常回収、課金主体、Native 制限、証拠支援の時期を維持。
- [R46〜R50](../agent-delegation-phase1/implementation-progress/review-r46-r50.md)・[R51〜R55](../agent-delegation-phase1/implementation-progress/review-r51-r55.md)の CLI 版固有の証拠、分割送信、使用量の重複除外、契約外の再実行検出、購読と API の差、共有原資の制限を維持。

[九つの依頼書](README.md#詳細設計と依頼書)の分割と推奨順は同じ。実装検証と実環境有効化はそれぞれ [後続の境界](phase-boundaries.md)で判断する。新たな利用者判断は求めない。
