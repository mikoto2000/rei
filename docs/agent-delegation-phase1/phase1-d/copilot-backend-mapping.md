# Microsoft Copilot Java SDK の SPI マッピング

2026-12-11 JST に GitHub の最新安定版表示と公開タグを確認。同じ `v2.0.11`、`fb287b4e21c276b3f44d5d6901538d323cd8a4cc` を参照する。前回と同じ安定版を設計基準とする。公開 main の `e52e1267ec8b2117d10a5533d8956cdc73bd7ff3`（2.0.12-preview.1）も比較した。create/resume の Java 署名は維持されるが、preview では権限 handler が必須から任意へ変わった。steering 時の clientTurnId の相関説明も変わっている。れいでは SDK 版の既定値に依存せず、明示的な host handler と厳格な相関を要求する。[preview の Java ソース](https://github.com/microsoft/copilot-sdk/blob/e52e1267ec8b2117d10a5533d8956cdc73bd7ff3/java/sdk/src/main/java/com/microsoft/copilot/CopilotClient.java#L1155)ここでの対応は公開ソースの静的確認に基づく。[リリース](https://github.com/microsoft/copilot-sdk/releases/tag/v2.0.11) · [前回の適合調査](../copilot-sdk-fit.md)

| SDK API／機能 | SPI への具体的な写像 |
| --- | --- |
| `CopilotClient` | アダプター内部で所有し、Runtime/認証登録/Project の分離単位ごとに管理。局所プロセスで障害を隔離するなら明示的な spawned stdio。in-process の native core は OS 隔離を提供しない |
| `createSession` / `CopilotSession` | `start` 内の副作用を起こし得る操作として `beforeOperation` を使い、所有者の session 参照を保存する。`BackendRun` は SDK session 自体を外に出さない。SDK session close の効果を検査し、共通ハンドル close では観測解放だけを保証する |
| `send` / `sendAndWait` | 受付と turn の相関を保持できる `send` と早期イベント登録を優先。便利な待機 API は待機解除を外部終端と同一視しない。継続は `start` の `Continuation` として同じ Session・別操作・別枠 |
| `listModels` / `getAuthStatus` | Phase 1-E の管理サービス。SDK が列挙した対象情報を Profile 解決の補助にする。catalog／認証状態だけで実効権限・課金経路を立証しない |
| カスタム Tool と権限要求 | 許可済み definition だけを登録し、`SessionPermissionOptions.setOnRequest` をホストの限定 gate と接続。応答期限への耐性を確認するまでは同期 callback で長時間の人間承認を待たない |
| 購読・usage | `session.on` と開始時 subscriber の登録を比較し、早期イベントを落とさない。scope と順序が確認できた `assistant.usage`／`session.usage_info`／checkpoint を `UsageObservation` へ。turn と session の累積を二重計上しない |
| `abort()` | `StopControl` の受付に写像。公開 event の abort／idle(aborted) は対応 turn が確実な場合だけ Runtime 停止証拠。SDK acknowledgement だけで外部推論・課金・副作用の停止を確定しない |
| `resumeSession`、履歴 | `RuntimeRecovery` は `continuePendingWork` の副作用、再登録する Tool と権限、セッションの所有、試行重複を確認できる環境のみ。`getMessages` の履歴取得を結果再取得の候補にできるが、ephemeral 終端や特定 operation の完全復元を保証しない。特定操作の冪等キー・安全な照会は未確認 |
| 実効 sandbox／結果 | プロセス境界と permissions 設定は別。OS・ネットワーク・継承設定の強制を確認する。受領した文章と成果を未信頼参照へ変換し、Role schema・証拠・採否はれいのホスト |

[CopilotClient の公開ソース](https://github.com/microsoft/copilot-sdk/blob/fb287b4e21c276b3f44d5d6901538d323cd8a4cc/java/sdk/src/main/java/com/microsoft/copilot/CopilotClient.java#L1182) · [CopilotSession の停止契約](https://github.com/microsoft/copilot-sdk/blob/fb287b4e21c276b3f44d5d6901538d323cd8a4cc/java/sdk/src/main/java/com/microsoft/copilot/CopilotSession.java#L3319) · [権限設定](https://github.com/microsoft/copilot-sdk/blob/fb287b4e21c276b3f44d5d6901538d323cd8a4cc/java/sdk/src/main/java/com/microsoft/copilot/rpc/SessionPermissionOptions.java#L35) · [イベント仕様](https://github.com/microsoft/copilot-sdk/blob/fb287b4e21c276b3f44d5d6901538d323cd8a4cc/docs/features/streaming-events.md) · [Runtime のプロセス境界](https://github.com/microsoft/copilot-sdk/blob/fb287b4e21c276b3f44d5d6901538d323cd8a4cc/docs/setup/in-process-runtime.md)

厳密な課金、停止証拠の scope、全通信の観測、OS 隔離とネイティブイメージ構成の実効性は未確認。固定 Snapshot の小さな読み取り経路を検証するところから始められる。現在の SPI を SDK 用に拡大する必要はない。
