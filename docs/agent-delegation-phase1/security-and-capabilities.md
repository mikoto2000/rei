# Phase 1-C 安全境界と実効能力

推奨案。Capability は用途に必要な単位で定義する。例えば外部の停止確認、承認済み資料読み取り、Tool 実行の証跡、厳密なトークン上限は別能力。それぞれ宣言主体、機能提供の有無、モデル条件、Runtime 版、対象環境・Project、検証方法・時刻・有効期限、観測証拠と不明理由を扱う。Capability 宣言と Policy 許可は別の入力。

## 実効能力の決定

1. Role／Workflow が必須能力と任意能力を要求する。必要な保証水準（ホスト強制、Runtime 強制、OS 強制など）も指定できる。
2. Backend とモデルの宣言を上限にし、該当 Profile・OS・実行設定・認証登録での証拠を照合する。古い、適用外、矛盾する証拠は未確認へ落とす。
3. Project、入口、親、管理者の Policy を適用し、許可された操作と範囲を得る。必須能力が未確認または拒否なら dispatch 前に停止。任意能力は確認済み範囲だけを Tool 登録と送信計画に反映し、成功条件をこっそり変更しない。
4. 実行中にリース・権限・実効制約が失効した場合は、後続の外部送信と Tool 応答を拒否し、必要なら停止要求と照合へ移る。

[LlmEndpointCapabilities:9](../../src/main/java/dev/mikoto2000/rei/llm/LlmEndpointCapabilities.java#L9) [SubAgentToolPolicy:11](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentToolPolicy.java#L11) [PlanAppServerRpc:230](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L230) [ClaudeCodeExternalAgentExecutor:537](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java#L537)

## 外部から見える範囲

| 方式 | 許可対象と強制 |
| --- | --- |
| Tool を持たない外部推論 | 正確な本文と指示、宛先、モデル方式。ファイルアクセスを与えず、本文に含めたデータを明示 |
| 固定 Snapshot | マスク済み送信バイトの hash、出典、順序、上限。分割・修復・再検討を条件に含め、条件外のファイル・新内容は新計画 |
| 限定 Tool 経由の Snapshot | マニフェストにある正確な相対パスと版の本文だけをホスト callback が提供。操作ごと、送信直前に許可・予約を再検査 |
| 動的な Project 参照 | 実パス・マウント・読取範囲・除外・ファイル種別・拡張・ネットワークと外部公開可能範囲を承認。事前承認できるのは範囲と条件。実際に何を送ったか観測できなければ監査に明記 |
| 隔離 Workspace 参照 | 親 Project のアクセスは個別制約、Workspace の実体と基準版を固定。外部へ見える内容と Git 分離を別評価 |
| 書き込み可能な隔離 Runtime | 書込範囲・実行ファイル・ネットワークを実効強制し、終了後に manifest と差分を検査。親の commit／merge はホストが独立して認可 |

動的アクセスでは、ホストがファイルを列挙するだけでは実効制約にならない。禁止データの除外を証明できない場合は動的経路を拒否し、承認可能な固定範囲の計画を利用者が明示的に選ぶ。固定方式への切替も新計画として扱う。[ExternalAgentSourceSnapshot:31](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentSourceSnapshot.java#L31) [ChatGptSubAgentBackend:1306](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L1306) [PlanAppServerClient:220](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClient.java#L220) [CodexExternalAgentExecutor:346](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/CodexExternalAgentExecutor.java#L346)

## 強制の境界と不変条件

| 保証の主体 | 実行時に確認する事項 |
| --- | --- |
| ホスト | Project / Session / Run の所有権、正規化と実体確認、symlink／reparse point・読取時競合への対策、snapshot・資格情報マスキング、Tool/書込引数、外部送信承認、結果 hash と採否 |
| Backend / Runtime | 起動環境、継承する設定・プラグイン・拡張・資格情報、実効 Tool 設定、Shell とネットワーク制約、stop／usage 証拠。アダプターは証明範囲も返す |
| OS | Runtime が越えられないファイル・プロセス・実行権限・ネットワーク境界。Worktree の分離や別プロセスだけから成立を推定しない |
| プロンプト | 行動意図、引用・形式を指示する。ファイル、Shell、外部通信の禁止を保証する証拠として使わない |

- 親・子による権限拡張を禁止し、Project / Session / Run を所有者と共に固定する。再委譲は明示権限と件数・深度制約がある場合にのみ評価する。
- 承認されていない送信、承認済み計画の差し替え、未確認の必須能力、無断の別 Backend・モデル選択方式・課金先への変更を拒否する。
- 外部停止、送信、終了、parse、受け入れを別の証拠で判断する。不明な派遣を自動再試行せず、使用量不明をゼロにせず、停止後の遅延成果を無条件に採用しない。
- 受け入れと merge を分離し、評価した hash と commit を merge 時に再読取する。claim 後の結果不明は照合する。秘密・生例外・外部未信頼結果を権限の根拠にしない。
- 複数の worker が同じ claim・承認・枠を二重消費できない。観測の訂正を残し、過去の申告を消して履歴を作り替えない。

[ExternalAgentPolicyTest:59](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentPolicyTest.java#L59) [SubAgentParentApprovalTest:30](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentParentApprovalTest.java#L30) [PlanAppServerClientTest:98](../../src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClientTest.java#L98) [IsolatedImplementationService:496](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L496)

## レビュー反映

恒常許可と U3 の人間決定はどちらも管理者上限を拡張しない。使用量の運用解除を停止確認や予算非消費の代用にしない。書込などの未確定副作用は U3 の新規委譲を遮断する。旧固有データを破棄しても、共有監査・承認・予算および未知の副作用の最小記録を維持する。

## Phase 2〜4 の操作境界

ホストが固定した権限を上限とし、モデルへの送信、過去の Tool 結果の再送、ホスト Tool 実行の直前に現在の構成と失効を再検証する。LAN Profile の通信は名前付き接続の固定と、専用 transport の接続先制限を併用する。[レビュー対応](implementation-progress/review-r19-r24.md)
