# Windows Codex App Server の互換性診断

[#833](https://github.com/mikoto2000/rei/issues/833) の候補最低版は **0.180.0**。Windows のオフライン診断で番号の下限、配布物の出所、固定資料レビューに必要なプロトコル適合証拠を個別に確認する。Windows 経路の受け付ける版は 0.180.0 以上（既存の 0.162.1 経路も互換のため維持）に拡張した。追加観測で `thread/start` と MXC の隔離境界を確認したが、固定資料レビューの完走・実モデル推論・切断と未知イベントの製品 reader 判定は未確認で、実環境は **NOT READY** のまま。

照合した Rei の公開 `main` は [`3c41cb94383baa00f5808eac70bb60676d10af75`](https://github.com/mikoto2000/rei/commit/3c41cb94383baa00f5808eac70bb60676d10af75)。Codex の公開仕様は [`rust-v0.162.1`](https://github.com/openai/codex/tree/rust-v0.162.1) と [`rust-v0.180.0`](https://github.com/openai/codex/releases/tag/rust-v0.180.0) を比較し、後者のソースは [`cc8ab2ea5654c15673ca3095fee461c88429a0c3`](https://github.com/openai/codex/commit/cc8ab2ea5654c15673ca3095fee461c88429a0c3) で照合した。

## 記録済みの版出力を診断する

リポジトリのルートで Python 3.9 以降を使う。次の例は合成した版出力を渡す。

```powershell
python scripts/windows_app_server_compatibility.py 'codex-cli 0.180.0'
```

この例は `version_floor=MET`、`provenance=MISSING`、`protocol=NOT_CHECKED`、`runtime_readiness=NOT READY` を返す。`codex-cli X.Y.Z` の1行を受け取り、末尾の LF または CRLF は1個まで許す。各成分は先頭ゼロのない ASCII の非負整数（最大10桁）で、3成分を数値として比較する。最低版未満は `BELOW_MINIMUM`、プレリリース、ビルド接尾辞、空、多行、その他の不正形式は `INVALID_VERSION`。

`version_floor=MET` は、版番号が候補の下限を満たすことを示す。0.180.0 以上には同じ出所・プロトコル証拠の照合規則を適用する。後続版も診断コードを版ごとに変更せず、この規則と合成テストを再利用できる。未登録の候補は未確認として扱い、診断は実行許可を発行しない。

出所照合には `--architecture`（`x86_64` または `aarch64`）、`--distribution-sha256`（配布アーカイブ）、`--executable-sha256`（実行体）を渡す。プロトコル照合には、同じ配布物の `--config-sha256`（固定設定）と `--protocol-evidence-sha256`（検証報告）も渡す。ダイジェストは小文字の16進数64桁。診断の入力は記録済みの観測値で、出所と適合性の判断には独立してレビューされた完全一致の記録が必要になる。実行体、配布アーカイブ、検証報告は読み込まず、版取得プロセスも起動しない。

プロトコル証拠の照合は `provenance=MATCHED` の場合に限る。出所記録が未登録（`UNVERIFIED`）または観測値と不一致（`MISMATCH`）の場合は、同じ配布物のプロトコル証拠が登録されていても `protocol=NOT_CHECKED` を返す。

| 結果 | 出所 | プロトコル |
| --- | --- | --- |
| `NOT_CHECKED` | 最低版の条件を満たさない | 最低版の条件または出所照合が成立しなかった |
| `MISSING` / `INVALID` | 配布物の観測値が欠けている、または形式が不正 | 設定または検証報告の観測値が欠けている、または形式が不正 |
| `UNVERIFIED` | 同じ版・アーキテクチャのレビュー済み記録がない | 同じ版・アーキテクチャ・配布アーカイブ・実行体の組にレビュー済みの証拠がない |
| `MISMATCH` | 同じ版・アーキテクチャの記録はあるが、アーカイブと実行体の組が一致しない | 同じ配布物の証拠はあるが、設定と検証報告の組が一致しない |
| `MATCHED` | 同じ版・アーキテクチャ・配布アーカイブ・実行体の組がレビュー済み記録と一致 | 同じ配布物・設定・検証報告の組がレビュー済み記録と一致 |

別の版、アーキテクチャ、アーカイブ、実行体のプロトコル証拠は照合対象外。`UNVERIFIED` と `MISMATCH` はいずれも `runtime_readiness=NOT READY` になる。

現時点の CLI に登録された記録は0件。JSON の `runtime_readiness` は常に `NOT READY` で、診断の終了コードは `1`。コマンドの引数が不正な場合は `2`。診断は Rei の起動経路や設定の読み取りから独立している。実行時の設定は [Phase 4 利用手順](chatgpt-plan-subagents.md#phase-4-codex-app-server) を参照。

## 利用者による 0.180.0 の観測記録

2026-12-31 の利用者の記録では、npm の `@openai/codex` 0.180.0（Windows x64、`codex-cli 0.180.0`）を専用の空の `CODEX_HOME` と workspace、資格情報のない環境で stdio 起動した。`initialize` の応答は `userAgent=rei/0.180.0 (...)`、`platformFamily=windows`、`platformOs=windows`。初期化後に `remoteControl/status/changed`（`status=disabled`）と、設定によって `configWarning` を観測した。`permissionProfile/list`、`account/read`、`model/list` の応答は生成したスキーマと一致した。試験用 TOML に `[agents].enabled = false` を設定した場合は `--strict-config` で受理された。

| 観測対象 | SHA-256 |
| --- | --- |
| Windows x64 実行体 | `1ced3037c27ab68bd7e53e7ef5801293fea743ec7474b6318d2788c8d0bbf9a2` |
| 生成した `codex_app_server_protocol.schemas.json` | `361f85af12e3e9bc0f4246f1cc59ce05f2fad11f6b37f0c232eeb77f485ca4a0` |
| 生成した `ServerNotification.json` | `666d5447e8e3c826d9d340e62f67d88349b31932f33a88648a2f2ca74c6aa280` |

この観測の時点では、MXC の `CreateProcessSecurityEnvironment` が `0x80070005` を返したため、`thread/start` の成功、固定資料レビューの実行、MXC の隔離境界は **未確認**だった。この記録の範囲は初期化・起動通知・一部 RPC 応答の観測までで、診断 CLI のレビュー済み証拠への登録はない。実環境は **NOT READY**。

### 追加観測（2026-12-31、OS build 26300、非昇格）

同じ実行体（SHA-256 は上記と一致）を使い、[0.180.0 プローブ](probes/codex_app_server_windows_0180.py) で空の専用 `CODEX_HOME` と workspace から再現した。ローカル `127.0.0.1` の HTTP fixture は合成 SSE を返し、実推論・資格情報は使っていない。

| 観測 | 結果 |
| --- | --- |
| `thread/start` | 成功。`activePermissionProfile.id=rei-read`、`sandbox={type:readOnly, networkAccess:false}`、`instructionSources=[]`、`approvalPolicy=untrusted`、`approvalsReviewer=user` |
| `windowsSandbox/readiness` | `{"status":"ready"}` |
| MXC 隔離境界 | `sandbox --permission-profile rei-read` で許可資料 read 成功、外部 read・書込・socket 拒否（exit 0） |
| `turn/start` とツール広告 | fixture へ `Authorization: Bearer <dummy>` 付きで到達。広告は `message_user`（`type: namespace`）と `rei_read_source` のみ |
| 成功終端・使用量 | `turn/completed` が `status=completed` で正しい thread/turn に相関し、`agentMessage` の `phase=final_answer` が一意。`thread/tokenUsage/updated` の累計 `totalTokens` を確認 |
| `item/tool/call` 往復 | 数値 `id`、`tool=rei_read_source`、`callId`、`threadId`/`turnId` 相関。返答後は `dynamicToolCall` の `item/started`(inProgress)→`item/completed`(completed、`contentItems` 一致、`success=true`) |
| `turn/interrupt` | 空応答。`turn/completed` が `status=interrupted` に相関 |
| 通知列 | 成功 turn で `thread/status/changed`、`turn/started`、`item/*`、`thread/tokenUsage/updated`、`account/rateLimits/updated`、`turn/completed` を観測。`account/rateLimits/updated` は 0.162.1 のスキーマにもある通知 |
| 一時領域回収 | プロセス終了後に専用 home を削除できた（最大2秒の bounded retry） |

追加観測により、前回記録で未確認だった `thread/start` と MXC 隔離境界はこの範囲で確認した（固定資料レビューの完走や実モデル推論は依然として未確認）。残件：実モデル推論・請求・固定資料レビューの完走、切断・未知イベントの製品 reader 判定。0.180.0 の成功 turn が送る `account/rateLimits/updated` は `PlanAppServerRpc` の disclosure 経路の許容通知集合へ追加した（0.162.1 のスキーマにもある通知）。実環境は **NOT READY** のまま。

## 公開仕様と現行コードの差分

| 観点 | 静的に確認できたことと候補版の残件 |
| --- | --- |
| stdio・初期化 | `app-server --listen stdio://`、`initialize`／`initialized`、`permissionProfile/list`、`account/read`、`model/list`、`thread/start` は公開仕様にある。利用者の初期化と一部 RPC の観測は上記のとおり。追加観測では `thread/start` と `windowsSandbox/readiness=ready` まで確認した。現行の固定実行経路に対する候補版の適合性は未確認。 [CLI](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/cli/src/main.rs#L746) · [App Server 仕様](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/app-server/README.md) |
| アカウント・権限 | `account/read` に nullable な `userId` が追加された。候補版の固定レビューでは `refreshToken:false` と `account`／`workspaceRouting`／`userId` の非 null 拒否が必要。`permissions`、`activePermissionProfile`、`dynamicTools` は実験的。追加観測では `rei-read`、読取専用、`networkAccess:false`、`untrusted`／`user`、空の `instructionSources`、fresh ephemeral thread を確認した。`dynamicTools:[]` と実効ツール無効化は未確認。 [アカウント仕様](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/app-server/README.md#account-identity) · [thread の型](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/app-server-protocol/src/protocol/v2/thread.rs#L104) |
| Windows MXC・内蔵機能 | 公開仕様に `sandbox = "mxc"` と `windowsSandbox/readiness` がある。`worktrees` と `skill_search` は `Removed`、`multi_agent` は `Deprecated`。追加観測では固定 TOML の反映、`windowsSandbox/readiness=ready`、MXC 隔離境界（許可資料 read 成功、外部 read・書込・socket 拒否）を確認した。広告ツールは `message_user` と `rei_read_source` のみで、実効ツール無効化は未確認。 [Windows 仕様](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/app-server/README.md#windows-sandbox-implementation-selection) · [機能フラグ](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/features/src/lib.rs#L1969) |
| 終端・結果・使用量 | テキストの `turn/start`、終端 status、`turn/interrupt` の空応答、累積 `totalTokens` は維持。`ThreadItem` の Rust 型は変わり、JSON の `type`、`id`、`text`、`phase` はフラットな形を維持。終端の `items` は要約または空で、`phase` は省略可能。追加観測では成功終端（一意な `final_answer`）、累計 `totalTokens`、`turn/interrupt` の `interrupted` 相関、`item/tool/call` の `rei_read_source` 往復を確認した。候補版でも同じ thread／turn の確定終端にある一意な `final_answer` が必要。曖昧な項目、未確認の `moderation`、使用量・停止との相関は検証対象。 [item の型](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/app-server-protocol/src/protocol/v2/item.rs#L260) · [終端の生成](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/app-server/src/bespoke_event_handling.rs#L1425) |
| 通知・サーバー要求 | 公開通知に `thread/readState/changed`、`thread/section/changed`、`thread/sample/textDelta`、`thread/search/partial` が加わった。追加観測では成功 turn で `account/rateLimits/updated` も送られた（0.162.1 のスキーマにもある通知）。現行 reader には未処理通知を通過させる箇所がある。候補版では RPC の段階と送信元 thread／turn ごとの許容通知を定め、未確認の通知・要求・item を拒否し、応答前の正当な通知との区別を検証する必要がある。 [旧スキーマ](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/app-server-protocol/schema/json/ServerNotification.json) · [候補スキーマ](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/app-server-protocol/schema/json/ServerNotification.json) · [現行 reader](../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java) |

## 固定版の記述と検証範囲

| 参照先 | 固定条件の用途 |
| --- | --- |
| `WindowsPlanAppServerLauncher`、`PlanAppServerProperties`、`PlanAppServerRpc`、Phase 4 利用手順 | Windows 経路は **0.180.0 以上**（互換のため 0.162.1 も維持）を受け付ける。`--version` は `codex-cli <version>` の 3 成分を数値比較し、最低版未満・不正版は拒否する。`PlanAppServerRpc` の実際のプロトコル許容は版番号だけでは広げない |
| `WindowsPlanAppServerProcessTest`、`docs/probes/codex_app_server_windows.py`、Windows 切替報告 | 0.162.1 のプロセス・MXC の固定検証と履歴。0.180.0 の観測は `docs/probes/codex_app_server_windows_0180.py` の追加観測を含む |
| `PlanShellExecution.installSource`、`SourceDisclosure`、追加開示ゲート、`scripts/host-tool-loopback.py` | 8-D の 0.162.1 固定証跡。追加開示ゲートの版条件は 0.180.0 以上も受け付けるよう拡張した。実 Runtime の追加開示は無効のまま |
| `WslPlanAppServerLauncher`、WSL の試験と probe、初版報告 | WSL/Linux の **0.154.0** 固定経路と履歴 |
| `CodexCliInstallations`、`CodexCliEvents` | 個別の Codex CLI 経路の 0.162.1 固定条件 |

### #833 の受入条件

| 条件 | 結果 |
| --- | --- |
| 最低版未満、不正版、未確認・不一致の扱い | オフライン診断で達成。合成記録で後続版にも同じ照合規則を適用し、別配布物の証拠を流用できないことを確認。Windows 経路は **0.180.0 以上**（互換のため 0.162.1 を例外として維持）を受け付け、0.180.0 未満（0.162.1 を除く）・不正版は `--version` 段階で拒否する。RPC の handshake は期待版と異なる合成 userAgent を拒否し、この期待版と異なる合成 handshake の範囲では `initialize` だけを送信して `thread/start`、`turn/start`、発行・資料読取コールバックはいずれも0件にする |
| 0.180.0 の無認証・隔離起動と手動固定資料レビューの互換性 | **一部達成**。Windows 実行契約は 0.180.0 以上を受け付けるようになった。追加観測で `thread/start`、隔離境界、`turn/start`、成功終端、`rei_read_source` 往復、`turn/interrupt`、一時領域回収を確認した。実モデル推論・請求と固定資料レビューの完走は未確認 |
| 切断・停止・未知イベント・非互換と既存の保護 | 現行経路の非回帰と候補版の入口拒否を合成テストで確認。追加観測で 0.180.0 の通知順序、終端・使用量、`turn/interrupt` を確認した。切断と未知イベントの製品 reader 判定は **未確認** |
| 設定・対応範囲・未確認事項 | 達成。診断と現行の起動設定、候補版と既存の固定版の用途を上記に記録 |

```powershell
python -B -m unittest discover -s scripts -p test_windows_app_server_compatibility.py -v
$tests = 'PlanAppServerRpcTest,PlanAppServerAdmissionTest,PlanAppServerClientTest,WindowsPlanAppServerLauncherTest,HostToolRequestTest,HostDisclosureTest,PlanShellExecutionTest#approvedAppServerTurnUsesOnlyItsOwnedChannel+oneFixedSource+sourceStops+sourceAccounting'
.\mvnw.cmd -o '-Dtest.excludedGroups=live' "-Dtest=$tests" test
```

Java の回帰テストは合成セッション、テスト用ストレージ、`127.0.0.1` の模擬 HTTP サーバーを使う。実 Runtime を起動する `WindowsPlanAppServerProcessTest` と `WslPlanAppServerProcessTest` は今回の対象外。

[#830](https://github.com/mikoto2000/rei/issues/830#issuecomment-8243125029) は実環境の受入検証。認証・課金経路、実配備、追加開示、実効ツール制限、応答待機と接続寿命、内部 retry・追加推論、Provider 側の停止と課金、復元・証跡は別途証拠が必要。8-D 全体は PARTIAL、実環境は **NOT READY**。
