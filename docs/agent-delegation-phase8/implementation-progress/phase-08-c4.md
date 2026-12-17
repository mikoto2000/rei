# Phase 8-C4　固定 Dot Job

## 着手時の調査と TDD

基準 b870b673c08601cb9566078e68a388137f9c6cd9（#702）。承認 c6fdb8badd922b035fee9832df3f51b828298fe7 の祖先関係を確認し、二ツリーの差分は空。着手時の Dot 44 件成功。

既存 Dot は一依頼一提出。独立したチーム定義・順序付き複数 member の writer はない。人の createHuman は project と session を照合。親の requestParent は EXCLUSIVE、人間入力の category 許可、実行中 Run、checkpoint、Tool 権限、既存予算を確認し、Goal 予約付き親を拒否。DotRequestRepository が S に PENDING を作り、親の場合は dependency と authority を bind し、保存済み tool 応答で WAITING に移した後に公開する。MCP は許可 project の一覧・取得・claim・submit の範囲。claim は期限・親・同時数を照合し CLAIMED。submit は submission と fingerprint で重複を排除し receipt、RESULT_RECEIVED、NOT_REQUESTED を保存。取消・期限切れ、未公開受付や lease 喪失の UNKNOWN は再配分しない。人の verify と依存完了、resume の REQUESTED、既存単発 timer、dispatch の STARTED、checkpoint 受付 ADMITTED、実際の READ_ONLY 実行は別境界。通常経路の特性は DotParentDelegationTest、DotMcpToolsTest、DotPersistenceConcurrencyTest、DotResumeIntegrationTest と再配送試験で固定する。

### 実装前 TODO

- [ ] S の配送確定と旧 writer・polling 排他、移行復元
- [ ] 固定 1 member、現在権限、root と子受付、Local と Dot 専用 Grant
- [ ] 提出、人の検証、採用・通知、再開と停止フェンス
- [ ] 異常・競合・復旧と直接計数、四 Caller、品質・自己レビュー
