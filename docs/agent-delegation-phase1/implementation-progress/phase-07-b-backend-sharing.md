# Phase 7-B　6 Backend の能力と後続実装の境界

## 現在使える能力

| Backend | 許可・入力と発行の単位 | 相関、結果、停止と会計 |
| --- | --- | --- |
| Rei Local | 既存の接続・モデルとホスト管理の LLM / 許可 Tool loop。既存 Run の予算と権限を利用 | ホストが各 step を所有する。委譲先 CLI の Session やプロセス回収は適用外 |
| Plan HTTP | 固定 Snapshot の HTTP 要求。対応する管理経路で限定 Standing Grant を利用可能 | HTTP/SSE の終端・報告量と元 Operation を対応付ける。未知の送信は再試行しない |
| Codex App Server | 管理配備のプロセスと RPC。承認済みの `thread/start`・`turn/start` | thread/turn と累積値。割り込み受付、外部終端、成果採用は個別に記録 |
| Copilot Java SDK | 管理された SDK Client と Session、固定資料を一回送信 | idle の後も有限時間 callback で終端・call ごとの使用量を受領する。SDK の配送完了・請求・外部停止は別に証拠が必要 |
| Codex CLI | 管理した専有プロセスに固定 stdin。Plan の認証世代・課金原資を使う | JSONL の thread と turn 完了、累積小計、exit、EOF を照合。旧 CLI との排他が実環境の条件 |
| Claude Code | 専有プロセスに固定 JSON stdin、登録 API key、明示モデル、手動 per-run。新規 Session のみ | stream-json の init、message、result、元 Session owner、両パイプの終了と exit を照合。トークン小計・モデル内訳・推計金額は観測値 |

CLI の2経路は手動の固定資料レビューに限定する。上位 Run、Goal、DAG、Scheduler、Dot、Standing Grant、隔離実装 Workflow に新経路の起動権限はない。各 Backend の有効化は配備ごとに判断する。[7-A の運用](phase-07-a-codex-cli.md)・[7-B の運用](phase-07-b-claude-code.md)

## R35・R38・R50 の判断

`BackendRegistry` と `AgentBackend` で経路を選択する。外部固定実行の共通部分は `PlanShellExecution`、`PlanDisclosure`、`PlanRouteWitness`、`SqliteDelegationLedger`、`FixedSnapshotBackend`、`FixedSnapshotOperation` が担う。各 Backend が `SnapshotObservation` で報告した終端と候補を、`ProtectedPlanOutcomes` と共通の承認・lease フェンスで検証、保存、採用する。Claude の event 型を共通 SPI に追加する必要はなかった。

| 再利用・抽出した実装 | 実際の利用箇所と保証範囲 |
| --- | --- |
| `VerifiedCliExecutable` | Codex CLI と Claude Code が絶対パス、対象 OS、版、配置ツリーと個別ファイルの SHA-256 を照合する。各 CLI の名前、版、配備登録は個別に管理 |
| `ClaimedCliProcess` | 両 CLI の起動直前の再照合、handoff、launch intent、同一 claim の固定バイト送信、両出力の並行読み取り、有限 drain と終了・cleanup。子は `ExternalAgentProcessRunner.OwnedTree` が所有関係を確認して扱う |
| `CliJsonLines` | 両 CLI の厳密 UTF-8・改行 framing・量の上限・深度・重複キー・末尾チェック。行の意味はそれぞれの parser に渡す |
| `RegisteredCredentialFile` | Copilot と Claude の管理者指定ファイルに同じ ACL、サイズ、実体パス、digest の検査を適用。認証契約と支払者の解決は別々 |
| 個別に保持 | Claude の起動引数・入力の符号化・認証・課金・Session owner・メッセージ/要求 ID、使用量・推計金額・終端判定。Codex の thread/turn や Copilot の API call ID への変換は行わない |

CLI の writer は8 KiBごとに権限を見直す。停止時に既にカーネルへ送った範囲は取り消せない。共有した2秒の I/O drain が切れた時は新しい送信権限を得ず、未確認の入出力・外部曝露を保持する。Windows の PID 再利用と Linux の reparent に備えて捕捉できた子孫の所有権を照合する。全子孫の完全捕捉、親異常終了時の自動回収は OS ごとの実環境条件である。[R46〜R50 の契約](review-r46-r50.md)

## 引き継ぎ

- **Phase 8** は選択した Backend の能力と親 Run の起動権限を照合する。R34 の複数 Grant と口座共通の予算・不明曝露、R37 のホスト Tool と追加開示を独立に承認する。上位の Goal/DAG/Scheduler/Dot、業務レビュー・実装 Workflow への接続では、成果候補と人間による採否を分ける。
- **Phase 9** は旧 Codex・Claude の認証、Session、支払者、未確定操作、発行者、独立 witness、復元前後の台帳を棚卸しする。切替前に同じ原資に対する旧発行を閉じる。未確定曝露と旧監査記録を保全し、U4 に基づく旧専用データ撤去には独立の判断を要する。
- **Phase 10-D〜F** は Copilot の限定ホスト Tool と追加開示・会計、Session 継続と所有者再照合、再接続・再配送時の重複防止、自動委譲と隔離された実装について個別に実証する。CLI のプロセスを再起動するだけで既発行の操作を復旧した扱いにはできない。
- **Phase 11** は JVM / Native の機能差、Windows・Linux の OS レベル隔離と親死亡時の回収、ARM64 / DGX Spark、配布物と依存物の同一性を検証する。実アカウント・実課金・Provider 停止の検証は、対象配備について別途明示的に許可された場合に実施する。

## Phase 7 完了時の能力一覧

表は新しい Backend の製品入口を対象とする。外部5経路の固定資料は、実行内容と公開範囲を承認・計画に固定して保護保存する。Rei Local はホスト側の Run、権限・Tool loop を使用する。

| Backend | 手動・委譲・承認 | Tool・ファイルと Session | 停止・終端・復旧 | 予算・使用量・曝露 | 配備と既存経路との差 |
| --- | --- | --- | --- | --- | --- |
| Rei Local | v1 手動。既存の手動・親 Tool・durable Run は各入口の承認と親予算。新規外部用 Standing Grant は適用外 | 許可したホスト Tool と資料参照。任意の直接ファイルアクセスや外部 CLI Session を提供しない | ホストの取消・結果・Checkpoint の契約。外部 Runtime 回収は適用外 | ホスト側 step・呼出予算。外部5経路の発行・確定請求・曝露台帳の対象外 | 管理者が選んだ無認証 loopback の確認済み接続が前提。旧チャット・親 Run は既存契約 |
| Plan HTTP | 手動 per-run、範囲を固定した親 Run 用 Standing Grant。現行の単一口座制限は R34 | Tool-free の固定 HTTP 入力。外部直接 FS・ホスト Tool・Session 継続は非対応 | SSE 終端の照合、ホスト停止、台帳照合。リモート停止・外部結果再取得は非対応 | ホストが発行を制御する HTTP 操作・予約は Strict。Provider 使用量は報告依存。UNKNOWN・未確認曝露を保全 | 実口座・課金は配備別に未検証。新規管理領域の所有権と witness が必要 |
| Codex App Server | 手動 per-run。恒常許可・親の自動委譲は未実装 | Tool-free、直接 FS は隔離立証が条件。ホスト Tool・旧 thread 継続は非対応 | RPC interrupt、thread/turn の終端。接続中の停止受付と外部停止を個別に記録。再起動後はローカル照合 | 操作・ホスト期限を強制。RPC の累積量は Observed。Provider 内部・請求は不明。未確認曝露を保全 | 実環境 UNVERIFIED。Windows x64 の無課金試験を継承。OS ごとの隔離・回収が条件 |
| Copilot SDK | 手動 per-run、Standing Grant・親自動委譲は未実装 | Tool-free、SDK Session の新規作成だけ。ホスト Tool・直接 FS・Session 継続は未提供 | abort 受付、idle、有限 callback と終端。再接続・クラッシュ時の Runtime 回収は未検証 | 予約・ホスト発行と期限を強制。API call 単位の小計・不明・外部曝露。確定請求は未確認 | JVM 限定、標準 NOT READY。Windows x64／Linux x64 の無認証 Runtime 確認済み。Native は起動拒否 |
| Codex CLI | 手動 per-run。Standing Grant・親自動委譲は非対応 | Tool-free の固定 stdin。任意 FS・ホスト Tool・旧 Session 継続は非対応 | プロセス停止、thread/turn 終端と exit/EOF。再起動後は台帳照合。子孫・ホスト異常終了回収の実証が必要 | 操作・ホスト期限を強制。JSONL の既知小計は Observed。内部回数・請求・未確認曝露に独立証拠が必要 | 標準 NOT READY。JVM Windows／Linux x64 Fixture、Native 実動作未検証。旧 CLI の Shell・作業ツリー実行を引き継がない |
| Claude Code | 手動 per-run。Standing Grant・親自動委譲は非対応 | 固定 stdin、Tool-free。任意 FS・ホスト Tool・旧購読 Session 継続は非対応 | 管理プロセス停止、Session owner、result・両 pipe と exit。台帳から照合。外部停止・課金停止は未確認 | 操作とホスト期限を強制。message、主ループ、モデル別の観測を分離。推計額・不明・未確認曝露を保全 | 標準 NOT READY。JVM Windows／Linux x64 Fixture、Native は起動拒否。旧購読と登録 API key の機能差は R54 |

外部5経路の使用量は、取得できた報告とその集計単位で判断する。人間による運用拘束の解除は Provider 停止や請求確定の証拠にはならない。新しいホスト Tool の追加開示、上位 Workflow 全体の接続、旧受付・所有権の移行は後続作業である。今回の試験は JVM 上で行い、Native 設定は静的に照合する。実 Native バイナリ、ARM64、DGX Spark の運用能力は未検証。実行可否は引き続き各配備の証拠に従う。[Claude の会計・移行判断](review-r51-r55.md)・[Phase 7 完了検証](review-r51-r55-verification.md)
