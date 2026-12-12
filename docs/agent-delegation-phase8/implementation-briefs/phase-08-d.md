# Phase 8-D 実装依頼　ホストの限定資料取得と追加開示

れいの Phase 8-D だけを実装し、独立してレビューできる状態で提出してください。[対象設計](../host-tool-and-disclosure-design-r37.md)、[依存関係](../implementation-roadmap.md)、[現行実装とテスト](../current-implementation-inventory.md)、[共通保存順序](../persistence-and-recovery.md)、[操作表](../cli-and-tool-contract.md)、[能力](../backend-capability-matrix.md)、[判断保留](../user-decision-points.md)を参照してください。

## 開始条件

A と R37 の対象設計が承認済みで、採用版 App Server の RPC と既存の管理経路を再照合できること。初回は人の単発決定、Grant を扱う場合は B が必要。設計案の承認状況を確認し、未承認の選択肢を既定で有効にしないでください。[U1〜U4](../../agent-delegation-phase1/confirmed-decisions.md) と R1〜R55 を維持してください。

`git fetch origin --prune` 後、最新 main と承認済み成果の SHA・ツリー・追加差分を照合し、専用ブランチ `codex/agent-delegation-phase8-d` と専用 Worktree を作成してください。他の作業ツリー・未コミット変更・ローカル main に干渉しないでください。

## 実装順と提出範囲

1. [PlanAppServerRpc](../../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java) の従来の reader と [ManagedAppServerTurn](../../../src/main/java/dev/mikoto2000/rei/chatgpt/ManagedAppServerTurn.java) の no-tools を固定。専用 opt-in の宣言を分け、実体・thread・turn・callId・RPC id・引数を厳密に検証します。
2. HostToolRequest と保護された固定資料の取得を狭い port で接続。S に K と実行 receipt、固定応答・宛先・承認版、外部送信 D の一意関連を追加。実行許可と開示許可を別判定にします。
3. 公開候補の分類、マスク、制限、最終 frame の digest 確定後に開示表示と追加承認待ちを接続。待てない、失効、期限、送信能力不足の場合は割込と保留。エラー応答を自動送信しません。
4. 親推論を維持した追加発行の予算・曝露・claim・witness を強制し、同じ channel へ一回だけ送ります。応答後の再推論・usage・終端と遅延を記録。既存の逐次 claim 制限を他経路で緩めないでください。

既存 writer の transaction と claim を用い、別 DB は同一 receipt で照合してください。S の変更には着手時点の次の migration と verify・backup 復元試験を使用してください。Project / Session / principal、現在権限との積、期限と owner epoch、承認、親・原資の予約を発行直前に照合し、停止後の採用、UNKNOWN の再発行、未報告量のゼロ化、暗黙の経路変更を禁止します。

## テストと完了条件

[試験表](../test-strategy.md) の D1〜D3 と A2。実際の管理経路と制御 RPC で Tool 実行、送信、採用、曝露を個別に検査し、旧 maxReads=0 も回帰してください。既存動作を Characterization で固定した後、t_wada 流 Red → Green → Refactor で挙動単位に細粒度コミットしてください。Clock / Latch / Barrier、独立 Connection と制御可能な Fixture を使い、実装した Application / CLI と保存先を通して確認してください。実時間の偶然に依存しないでください。

- **中断・切り戻し**　相関、同時曝露、現在権限、送信内容を証明できない構成は応答を閉じること。Fixture 単体のみなら部分判定。対象の新規受付を閉じ、元 owner の照会・停止・照合と証拠を維持。データの巻戻しや旧経路への再送を行わないでください。
- **対象外**　任意ファイル、Shell、書込み、ネットワーク、Copilot SDK の機能追加。実アカウント、外部課金、本番 DB、旧経路の撤去を含めません。
- **提出**　最終検証前と提出前に fetch し、追加変更の影響を反映・再検証してください。試験表の全体品質ゲート（Windows 全体、軽量 CLI、ArchUnit、Spotless、Checkstyle、SpotBugs、package / verify、SQLite、Native 静的検査と可能な WSL2 関連試験）と上記受け入れ条件が揃って合格です。実環境有効化は別判定です。
- 利用手順、変更ファイル・DB と復元手順、基準・最終コード・HEAD、コミット一覧、再現手順と件数、未達と制限、自己レビュー、10-D に渡す共通 port と個別 protocol の差を提出してください。別途指示がない限り push・PR・merge を行わず、この単位で停止し次の実装へ進まないでください。
