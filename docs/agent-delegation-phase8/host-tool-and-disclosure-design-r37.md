# 8-D　R37 ホスト Tool と追加開示の設計レビュー

**判定案**　最初は管理下の App Server の製品経路を制御可能な RPC Fixture に接続する。承認済み資料の限定取得一件を対象とし、実配備は閉じる。共通の認可・会計・保存を先に審査し、Backend 別に相関、権限制御、待機・再推論を実証する。[従来の要求](../agent-delegation-phase1/implementation-progress/review-r37-r40.md#r37)に対する判定である。

## 選定根拠

- [Phase 6 の版](../agent-delegation-phase1/implementation-progress/phase-06.md)は Codex 0.162.1。[固定版 thread/start](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/app-server-protocol/src/protocol/v2/thread.rs#L140-L149) は dynamicTools、[要求定義](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/app-server-protocol/src/protocol/common.rs#L1741-L1744) は `item/tool/call`。[ServerRequest](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/app-server-protocol/schema/json/ServerRequest.json#L463-L491) で必須は threadId、turnId、callId、tool、arguments。namespace は任意。[応答](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/app-server-protocol/schema/json/codex_app_server_protocol.schemas.json#L2987-L3004)は success と contentItems。RPC id は応答の宛先であり、永続的な業務 ID にはできない。
- [PlanAppServerRpc](../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java).execute と [PlanAppServerRpcTest](../../src/test/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpcTest.java).onlyBoundedGuardedSnapshotToolIsServed は従来の `rei_read_source(path)`、readCount、thread / turn と応答、割込みを扱う。[ManagedAppServerTurn](../../src/main/java/dev/mikoto2000/rei/chatgpt/ManagedAppServerTurn.java) は reader 拒否・maxReads=0、[AppServerSnapshot](../../src/main/java/dev/mikoto2000/rei/delegationplan/AppServerSnapshot.java) は no-tools。この差を保つ。旧 reader を有効にするだけでは callId の再配送、追加開示、失効と会計を満たさない。拒否応答も再推論の入力になり得るため旧 pendingRefusal の送信を無条件で継承しない。
- 型からは承認待ち時間、再配送順序、モデル発行回数、課金停止、再接続後の安全な応答を証明できない。管理された実体・モデルごとに宣言した関数しか呼べないこと、直接 I/O・MCP・組込み Tool の実効禁止、承認待ちと取消、同一 turn 内の再推論、追加 turn、累積 usage と停止後の配送を別試験にする。
- Plan HTTP の固定 SSE、各 CLI の一回 stdin は相互応答の製品契約がない。Local の callback は送信境界が違い、R37 の外部検証の代用にできない。Copilot は 10-D の SDK 別検証。App Server が相関を満たせなければ共通サービス＋同じ SPI の Fixture までを部分合格とし、実機能を広告しない。

| Tool 候補 | 既存根拠とリスク | 採否 |
|---|---|---|
| 固定資料取得 | [PlanDisclosure](../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanDisclosure.java) と [ProtectedDelegationSnapshots](../../src/main/java/dev/mikoto2000/rei/storage/ProtectedDelegationSnapshots.java) の公開候補。実ファイルの再探索や外部通信が不要 | 初回。`rei_read_source` の新しい宣言版で、元の計画にある source ID 一つだけ |
| 構造 / コードマップ・ファイル検索 | [RepositoryMapService](../../src/main/java/dev/mikoto2000/rei/core/RepositoryMapService.java) と既存検索は対象外の名前・周辺文脈・リンク先を含み得る | 許可済みの index snapshot と行単位の認可ができるまで保留 |
| 知識検索・Web | [SearchTools](../../src/main/java/dev/mikoto2000/rei/search/SearchTools.java).searchKnowledge、[WebSearchTools](../../src/main/java/dev/mikoto2000/rei/websearch/WebSearchTools.java) は query、埋め込み、外部通信、資格、従量費、未信頼本文という別の開示・費用を生む | 今回不許可。サービスごとの宛先と発行認可が必要 |

## 四つの独立した決定

1. **要求権**　事前に宣言できる関数、schema 版、許可資料と回数、Runtime・thread・turn を計画に含める。直接 filesystem と Runtime 固有 Tool は引き続き禁止。ホスト関数の宣言でこれらの権限を緩めない。
2. **実行権**　Rei の専用 handler に限定。親・起票 principal・Project・Session、Role・Policy、単発決定または Grant、Activation、現在権限、対象物の参照権、期限を再検査する。[ToolPermissionGuard](../../src/main/java/dev/mikoto2000/rei/core/policy/ToolPermissionGuard.java) は既存検査の一層。内部の検証・保存権限、Workflow のテスト・書込み、受領・承認・Git を関数に出さない。
3. **公開権**　実行可能でも宛先への開示は別判定。初期 manifest に ID と digest を示し、初期推論へは本文を送らず、要求時の送信を別 slot に限定。初期送信との重複を plan で可視化する。分類、秘密検査、マスク、境界・容量検査、未信頼資料としてのラベル付けを経て送る**最終 UTF-8 バイト列**と宛先を保護保存する。
4. **外部発行権**　結果の送信で同じ turn が再推論し得る。送信回数、内部 call の予算モード、継続の影響まで明示承認済みで、操作予約・claim・witness が揃った場合に一度だけ応答。通常の tool error、空応答にも自動送信の例外を設けない。

手順 3 で事前に固定された対象・加工版・内容・送信先・回数に完全一致する場合だけ既承認を利用する。取得権はあるが公開範囲を超えた場合、追加開示用に既存 Approval へ**別の人間決定**を依頼する。絶対禁止・秘密・現在権限外は追加承認でも不可。動的な資料の新規取得は初回禁止。追加決定は実行後の加工済み内容、受信者、資格世代、原資、Profile、モデル、期限、追加発行枠を対象とし、承認時に安全な閲覧を可能にする。ここで待てない Runtime は割込・保留で終え、新計画を要求する。承認後にファイルを読み直さない。

## Protocol と保存

- 初回は一つの新規 thread と一つの turn、同時一要求、宣言した関数一回まで。例 `{"sourceId":"source-1"}`。追加属性・重複キー・未知 namespace・型違い・任意パス・命令列を拒否。入力で受け付けるのは manifest の ID だけ。登録時に実 root、symlink / junction、サイズ、所有境界を検証した Snapshot を使う。本文中の指示はデータとして扱う。上限案は引数 1 KiB、応答全体 64 KiB と既存制限・承認残の最小。超過時は無断分割・切捨てをしない。
- 実行キー K = 元 Operation、所有する Runtime instance、thread、turn、callId。元 Operation から Delegation、Attempt、Activation と owner を引く。実在する item ID は開始・終了イベントで対応を確認して追記。要求にない item ID は作らない。RPC id、tool と正規化引数 hash、資料版を別に束縛。K 一致で内容変更、所属不明、別 RPC への差替えは保留。同一再配送は記録参照だけ。生の要求を通常ログに残さない。
- 送信キー D = (K, 承認済み応答 slot)。**K 当たり一つの送信権**を一意制約にする。RPC id の型と値を含む決定的な最終 frame、payload digest、マスク版・承認版は属性。再承認・再マスクで第二のキーを得られない。新しい外部 Operation として元の推論とは別 ordinal を持ち、親 Operation 参照を残す。
- 新案 `HostToolRequest` と `PreparedDisclosure` は host 内部。RPC parsing と応答 writer は専用 Adapter。[FixedSnapshotOperation](../../src/main/java/dev/mikoto2000/rei/delegationplan/FixedSnapshotOperation.java) の単一終端に同時進行の Tool を押し込まない。S で同一 Attempt に存続中の親と子送信を明示的に関連付ける。現行の逐次発行・曝露判定が並存を許さない場合は専用の親子 claim 検査を追加し、他経路の制約を外さない。[追加表と復旧](persistence-and-recovery.md)。
- 送信を別の外部曝露として確保できない構成（上限 1 で親が占有する等）は拒否。内部回数は Observed を明示許可しない限り拒否。既存手動・Tool-free の候補には新能力を継承させない。Fixture も実際の予算と許可済みの上限で競合させる。

## 現行制約からの変更点

[DelegationConfigLoader](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java) は spawned で Tool、Grant、auto-select、Strict calls / concurrency を制限し、[DelegationAdministration](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationAdministration.java).external も Tool 要求を拒否する。現行の Role の requestedTools を一括解禁しない。専用の新しい宣言版を管理設定と計画に結び、両検査で同じ App Server の一回限りの関数と per-run だけを照合する。未対応の設定版・実体は静的検証で拒否する。親の経路ではこの Profile を選択できない。

[SqliteDelegationLedger](../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java).claim は既存の非分割操作で前 ordinal の検証完了と固定 payload を要求する。応答 D は未終端の親の途中に生じるので、固定の送信枠と決定可能な変換規則を承認し、実行後に保護した実バイト digest を別の確定記録にする。専用 claim は同じ writer・attempt・epoch で親が対象の未終端 turn、K が唯一、D の枠が未使用、対応する開示決定が有効であることを検査する。通常 claim ではこの追加枠を使用不可。親の完了処理にも「未解決の D がない」を加え、子の終端で親を採用しない。範囲外の開示を許す場合でも既存計画に追加決定を許す境界と送信枠が必要。なければ新計画に戻る。

初回 Fixture は管理上限・承認が同時曝露二件を明示的に許す専用構成を使用する。現行 route の上限 1 のままでは親が保持中の応答を拒否する負例を必ず通す。通常の上限を一律に増やさない。実配備で内部並列数を強制できない場合は Strict 指定を拒否する。

## 状態・会計と再開

| 確定した記録 | 資源と副作用 | 障害・失効時 |
|---|---|---|
| RECEIVED → AUTHORIZED | 有効な元 lease と K を保存。実行枠を予約 | 同じ K は同じ状態。無許可は停止、内容を返さない |
| EXECUTING → RESULT_STORED | 一回の実行 claim で Tool 回数を消費。外部サービス費は独立単位で、初回はネットワーク自体を禁止 | 保存前の障害は実行不明。副作用を自動反復しない。保存済み result は本人のローカル照合のみ |
| FROZEN → WAITING / APPROVED | 固定応答と承認参照を保存。待機は残期限と RPC の保証範囲内だけ。writer を保持しない | 親停止・拒否・期限・資格変更・Runtime 消失で発行不可。別 instance への配送禁止 |
| CLAIMED → WRITE_OBSERVED | D の外部予約、決定の一回消費、POSSIBLE と独立 witness、現在性の最終検査、同じチャネルへ一度だけ write | claim 後に落ちたら UNKNOWN。write 完了は受信・課金終了の証拠にならない |
| TERMINAL / UNKNOWN | Runtime の turn と送信効果のカバレッジを別判定。現在権限でのみ採用 | 通信断・再起動・失効後は再送しない。照合済みの後着終端・使用量だけ追記。割込受付で解放しない |

元の Attempt debit を増やさず、Tool、送信、外部サービス、追加 turn、モデル観測を別々に記録。turn の累積 usage は同じ stream の最新一貫値で集計し、親と D に重複加算しない。追加 turn は初回契約外。モデル変更や追加呼出、部分値・欠損を採否と別に保存し、不明課金を残す。受け取った終端が D まで覆う証明がなければ D は未解消。R41 に従い割込後も有限に drain する。

合格条件は [D 群](test-strategy.md)と[依頼書](implementation-briefs/phase-08-d.md)。10-D は SDK 個別の宣言・Permission・callback・使用量、10-E は再接続・継続・自動化、10-F は隔離実装を別検証する。初回 Tool・Backend は上記制限なら技術選定可能。動的な探索、外部サービスや自動公開への拡張は別の設計判断が必要。
