# 安全性・認可・隔離

実装確認済み。各保証の成立範囲はホストが検証する事実、外部製品への設定、OS に依存する動作を区別して示す。外部実機の有効性は未確認。テストの水準は [テスト調査](test-inventory.md) を参照。

```mermaid
flowchart LR
    U["人間 / 承認"] --> G
    subgraph JVM["れい JVM"]
        G["Project / Session / Run と Tool 権限"]
        P["宛先・送信計画・資格情報バインディング"]
        S["パス検証・snapshot・マスキング"]
        V["出力・差分・受け入れ検証"]
        G --> P
        G --> S
        S --> P
    end
    FS["Project / 隔離 Worktree"] --> S
    K["資格情報ストア / 承認済みリース"] --> P
    P --> H["Plan / OpenAI 互換 HTTP"]
    P --> X
    subgraph PROC["外部プロセス / OS"]
        X["Codex CLI / Claude CLI / App Server"]
        X --> BOX["製品設定と OS サンドボックス"]
    end
    X --> E["外部 Runtime / 推論サービス"]
    H --> E
    H --> V
    X --> V
    V --> W["別途認可された Git 取り込み"]
    W --> FS
```

| 保証 | ホスト強制 | バックエンド・OS・指示に依存する範囲 |
| --- | --- | --- |
| Project・Session・Run | 所有者スナップショット・Project root を捕捉。外部子は exclusive 相当・非再帰等、履歴照会には所有範囲を適用。MCP read-only で子権限を拡張させない | リポジトリ上の cwd 設定だけで任意処理を chroot できない |
| ファイルと symlink | レビュー対象の正規化／実パス、snapshot の対象・サイズ・禁止パス。Plan 引用はマスク済み snapshot の hash/引用に結ぶ。書込・適用にはホスト Tool／ワークフローの範囲検査 | CLI が自らアクセスする場合の実効範囲は CLI・OS 制約に依存。読み取り範囲の指示は補助 |
| 読取専用・書込・Shell | Local 子の Tool カタログで許可範囲を取る。親承認継承は opt-in、照合と一回消費が必要。隔離実装の Git／テストはホストが管理 | Codex CLI は読取・ネットワーク無効の権限構成、App Server は一時 thread を使い、cwd/model/provider、readOnly/no network、承認ポリシー、外部指示の自動取込がないことを RPC 応答で照合。`rei_read_source` には正確なパス、再読込拒否、追加予算予約のチェックがある。Claude は Tool 無効、隔離 cwd、外部拡張を制限する CLI 設定。CLI 自身のサービス通信は継続して必要 |
| 外部送信 | Plan/App Server は明示 role/account/model、送信対象と内容、期待条件を検証し、送信計画に結び付ける。ExternalAgent は provider 別の明示依頼、Tool 認可と対象検査 | Codex レビューに Project が見えるため、送信可能データは固定 snapshot と同じ保証にならない |
| 資格情報 | Plan の保護ストアと登録リース、資格情報スキャン・マスキング、CLI 用 env の制御と履歴の秘匿。Claude は購読認証を確認し API／クラウド上書きを除外 | CLI 独自保存と OS の保護、リモート側の処理に依存。シークレット検出は既知パターンの範囲 |
| 変更時の再承認 | 保存済み Run 接続の再検証。Plan は承認した指示／snapshot／宛先と実行を結合。仕様付き実装は版・hash と承認を結合し、merge は receipt/hash と独立評価を要求 | ローカルの権限を越えた操作をプロンプトで抑止する指示は強制境界にならない |
| Worktree・成果検証・Git | clean base、差分、制約、テスト、commit の実体・親・hash を確認。別の明示 merge、claim と事後判定。レビュー出力は採用前の外部入力 | Worktree の分離は Git 上の分離。隔離テストの OS 上のネットワーク封鎖やシステム権限分離は未確認。push はこの merge フローの機能に含まれない |
| fail-closed と停止後採用 | 不明能力・無効登録・未報告使用量・不明結果を用途別に遮断。停止後は通常結果を採用しないガードがあり、未知の副作用は照合が必要 | HTTP 切断後のリモート停止、CLI 子孫清掃後の外部サービスの停止、全経路の課金停止は未確認 |

[ToolPermissionGuard:17](../../src/main/java/dev/mikoto2000/rei/core/policy/ToolPermissionGuard.java#L17) [SubAgentToolPolicy:11](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentToolPolicy.java#L11) [SubAgentRunner:704](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java#L704) [ExternalAgentRequest:66](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentRequest.java#L66) [ExternalAgentSourceSnapshot:31](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentSourceSnapshot.java#L31) [ChatGptSubAgentBackend:1306](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L1306) [ExternalSourceRedactor:11](../../src/main/java/dev/mikoto2000/rei/subagent/ExternalSourceRedactor.java#L11) [ProtectedCredentialStore:27](../../src/main/java/dev/mikoto2000/rei/chatgpt/ProtectedCredentialStore.java#L27) [ClaudeCodeProcessRunner:12](../../src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeProcessRunner.java#L12) [CodexExternalAgentExecutor:346](../../src/main/java/dev/mikoto2000/rei/externalagent/CodexExternalAgentExecutor.java#L346) [ClaudeCodeExternalAgentExecutor:423](../../src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java#L423) [PlanAppServerRpc:232](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java#L232) [IsolatedImplementationService:496](../../src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java#L496)

## 統合で維持すべき契約

1. Project・Session・親 Run・人間の依頼を実行から切り離せないこと。子が権限を拡張せず、承認の一回性を保存すること。
2. 実行前に宛先、アカウント、モデル、認証世代、対象パス、転送予定データ、許可能力を確定し、変更されれば承認と実行の可否を再判定すること。
3. snapshot マスキング、CLI 資格情報の制約、通信・read-only の実効制御を、それぞれの境界で維持すること。
4. 派遣・操作・課金の不明を永続的に表現し、業務完了・採用・停止を推定だけで確定しないこと。
5. 隔離 commit、独立評価、親 merge の認可を分け、それぞれの証跡・ハッシュ・一回性を維持すること。

テスト確認済み。[ExternalAgentPolicyTest:59](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentPolicyTest.java#L59) [SubAgentParentApprovalTest:30](../../src/test/java/dev/mikoto2000/rei/subagent/SubAgentParentApprovalTest.java#L30) [ChatGptSubAgentBackendTest:515](../../src/test/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackendTest.java#L515) [ClaudeCodeReviewsTest:193](../../src/test/java/dev/mikoto2000/rei/externalagent/ClaudeCodeReviewsTest.java#L193) [PlanAppServerClientTest:98](../../src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClientTest.java#L98) [ExternalReviewHistoryTest:212](../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalReviewHistoryTest.java#L212)
