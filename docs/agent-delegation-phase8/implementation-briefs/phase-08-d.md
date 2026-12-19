# Phase 8-D 実装依頼　ホストの限定資料取得と追加開示

初回実装に [R93〜R97](../implementation-progress/review-r93-r97.md) と [反例試験](../implementation-progress/review-r93-r97-verification.md) を追加する。限定経路を統合しても実 Runtime への追加開示は無効、全体は PARTIAL。

[実装記録](../implementation-progress/phase-08-d.md)・[受け入れと検証](../implementation-progress/phase-08-d-verification.md)。実機に対する受付は閉鎖中。

8-C4 からの [権限・追加開示・再開の引き継ぎ](../implementation-progress/phase-08-c4.md#後続への引き継ぎ) を参照。固定メンバーの承認だけではホスト Tool や追加資料を許可しない。

れいの Phase 8-D だけを実装し、独立してレビューできる状態で提出してください。[対象設計](../host-tool-and-disclosure-design-r37.md)、[依存関係](../implementation-roadmap.md)、[現行実装とテスト](../current-implementation-inventory.md)、[共通保存順序](../persistence-and-recovery.md)、[操作表](../cli-and-tool-contract.md)、[能力](../backend-capability-matrix.md)、[確定判断](../confirmed-decisions.md)と[独立レビュー対応](../review-r56-r62.md)を参照してください。

## 開始条件

[親 Host 契約](../parent-host-contract.md)を適用する。着手前に Host の選択・正規起票・現在性・Capability の検証元を特定する。受け入れでは未選択・失効・未証明時の発行と採用を拒否し、追加送信ごとに開示と開始・停止を照合し、親子の曝露を保持する。個別の ParentBoot や別台帳は作らない。

A と R37 の対象設計が承認済みで、採用版 App Server の RPC と既存の管理経路を再照合できること。初回は人の単発決定、Grant を扱う場合は B が必要。設計案の承認状況を確認し、未承認の選択肢を既定で有効にしないでください。[U1〜U4](../../agent-delegation-phase1/confirmed-decisions.md) と R1〜R55 を維持してください。

`git fetch origin --prune` 後、最新 main と承認済み成果の SHA・ツリー・追加差分を照合し、専用ブランチ `codex/agent-delegation-phase8-d` と専用 Worktree を作成してください。他の作業ツリー・未コミット変更・ローカル main に干渉しないでください。

## 実装順と提出範囲

1. [PlanAppServerRpc](../../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java) の従来の reader と [ManagedAppServerTurn](../../../src/main/java/dev/mikoto2000/rei/chatgpt/ManagedAppServerTurn.java) の no-tools を固定。専用 opt-in の宣言を分け、実体・thread・turn・callId・RPC id・引数を厳密に検証します。
2. HostToolRequest と保護された固定資料の取得を狭い port で接続。S に K と実行 receipt、固定応答・宛先・承認版、外部送信 D の一意関連を追加。実行許可と開示許可を別判定にします。
3. 公開候補の分類、マスク、制限、最終 frame の digest 確定後に開示表示と追加承認待ちを接続。待てない、失効、期限、送信能力不足の場合は割込と保留。エラー応答を自動送信しません。
4. 親推論を維持した追加発行の予算・曝露・claim・witness を強制し、同じ channel へ一回だけ送ります。応答後の再推論・usage・終端と遅延を記録。既存の逐次 claim 制限を他経路で緩めないでください。

既存 writer の transaction と claim を用い、別 DB は同一 receipt で照合してください。S の変更には着手時点の次の migration と verify・backup 復元試験を使用してください。Project / Session / principal、現在権限との積、期限と owner epoch、承認、親・原資の予約を発行直前に照合し、停止後の採用、UNKNOWN の再発行、未報告量のゼロ化、暗黙の経路変更を禁止します。

## R59・R60 の実装順と合格条件

[R59 の計数](../host-tool-and-disclosure-design-r37.md#r59-同一-turn-の追加発行)と[R60 の待機](../host-tool-and-disclosure-design-r37.md#r60-追加承認と生きている応答先)を適用してください。以下は依頼内の作業順で、既存試験 ID の D1〜D3 とは別です。

1. D1 は事前承認済みの固定資料一つ。要求・実行・開示・発行の四認可、K と D、停止・失効、予約・claim・witness、重複排除と観測を最初から強制。1 実体・1 turn・1 Tool・2 Operation を上限 1 で拒否、専用追加曝露を明示した Fixture でだけ許可します。
2. D2 は加工済み frame、決定版、元 channel と RPC、slot に固定した別承認を実装。0.162.1 の無応答・待機上限・割込・再配送・id 寿命・追加推論の実証を要求し、未証明の人待ちは無効にします。
3. D3 は親・計画・元決定・適用 Grant・Role・Policy・管理者・lease・Runtime と待機上限の最短期限、停止、失効、実体消失を競合試験。遅着承認、再接続、空応答・拒否応答でも送信を再開しません。
4. D4 は送信後切断と部分終端、累積・内訳の重複、有限観測、再起動を検証。発行数、各同時枠、Grant debit、既知小計・不明と未解消曝露を照合します。[追加試験](../test-strategy.md#レビュー追加試験) R59a〜c・R60a〜c を必須とし、Fixture と実機を別判定にしてください。

## テストと完了条件

[試験表](../test-strategy.md) の D1〜D3 と A2。実際の管理経路と制御 RPC で Tool 実行、送信、採用、曝露を個別に検査し、旧 maxReads=0 も回帰してください。既存動作を Characterization で固定した後、t_wada 流 Red → Green → Refactor で挙動単位に細粒度コミットしてください。Clock / Latch / Barrier、独立 Connection と制御可能な Fixture を使い、実装した Application / CLI と保存先を通して確認してください。実時間の偶然に依存しないでください。

- **中断・切り戻し**　相関、同時曝露、現在権限、送信内容を証明できない構成は応答を閉じること。Fixture 単体のみなら部分判定。対象の新規受付を閉じ、元 owner の照会・停止・照合と証拠を維持。データの巻戻しや旧経路への再送を行わないでください。
- **対象外**　任意ファイル、Shell、書込み、ネットワーク、Copilot SDK の機能追加。実アカウント、外部課金、本番 DB、旧経路の撤去を含めません。
- **提出**　最終検証前と提出前に fetch し、追加変更の影響を反映・再検証してください。試験表の全体品質ゲート（Windows 全体、軽量 CLI、ArchUnit、Spotless、Checkstyle、SpotBugs、package / verify、SQLite、Native 静的検査と可能な WSL2 関連試験）と上記受け入れ条件が揃って合格です。実環境有効化は別判定です。
- 利用手順、変更ファイル・DB と復元手順、基準・最終コード・HEAD、コミット一覧、再現手順と件数、未達と制限、自己レビュー、10-D に渡す共通 port と個別 protocol の差を提出してください。別途指示がない限り push・PR・merge を行わず、この単位で停止し次の実装へ進まないでください。

## 8-C の完了条件からの引き継ぎ

[四 Caller と Dot の判断](../implementation-progress/review-r88-r92.md) を前提とする。Caller と委譲先の元権限と現在権限の積集合を毎回確認し、能力追加と資料追加開示を個別に許可する。親 LLM、子、worker、MCP は人間承認を代行しない。正規受付と Tool 実行の一意性、用途別 Standing Grant と原資の共有、停止後の発行・採用禁止を試験する。人間の検証版と固定応答、通知と親再開の証跡を結び、部分確定は照合できる元受付だけを扱う。未確認の操作を自動再送しない。
