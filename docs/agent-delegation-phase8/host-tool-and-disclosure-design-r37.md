# 8-D　R37 ホスト Tool と追加開示の設計レビュー

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

[R93〜R96 の確定点](implementation-progress/review-r93-r97.md) を適用する。四認可を保ち、承認待機中の閲覧にも期限の縮小を適用する。元の配送世代を失えば開示できない。

初回実装では本人の単発計画と専用 Channel に絞った。実機での有効化条件は未達。 [8-D の適用条件](implementation-progress/phase-08-d.md#送信前の四認可)

**判定案**　最初は管理下の App Server の製品経路を制御可能な RPC Fixture に接続する。承認済み資料の限定取得一件を対象とし、実配備は閉じる。共通の認可・会計・保存を先に審査し、Backend 別に相関、権限制御、待機・再推論を実証する。[従来の要求](../agent-delegation-phase1/implementation-progress/review-r37-r40.md#r37)に対する判定である。

## 選定根拠

- [Phase 6 の版](../agent-delegation-phase1/implementation-progress/phase-06.md)は Codex 0.162.1。[固定版 thread/start](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/app-server-protocol/src/protocol/v2/thread.rs#L140-L149) は experimental の dynamicTools、[要求定義](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/app-server-protocol/src/protocol/common.rs#L1741-L1744) は `item/tool/call`。[ServerRequest](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/app-server-protocol/schema/json/ServerRequest.json#L463-L491) で必須は threadId、turnId、callId、tool、arguments。namespace は任意。[応答](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/app-server-protocol/schema/json/codex_app_server_protocol.schemas.json#L2987-L3004)は success と contentItems。RPC id は応答の宛先であり、永続的な業務 ID にはできない。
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

## R59 同一 turn の追加発行

[SqliteDelegationLedger](../../src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java).claim が制限するのは scope 内の POSSIBLE 行（特定の U3 predecessor 調整あり）。requireAdmission の同一 owner の運用保留とも別。[DelegationConfigLoader](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java) の budget.units は tokens が observed、attempts と external-concurrency の strict 上限は 1、llm-calls は最大 16。spawned の strictConcurrency / strict calls は非対応。[PlanBudgetManagement](../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanBudgetManagement.java).handle は usage / holds / exposure を同じ status から返し、spawned の add-budget は attempts、strictConcurrency なら add-parallel を拒否する。この設定・旧表示・既存 U3 を子送信枠に読み替えない。

初回の成功例は **Attempt 1、実体 1、turn 1、実行 K 1、親 P と応答 D の発行 2、両方未確認なら曝露 2**。内部推論数は UNKNOWN。per-run のため Grant debit は 0。将来 Grant が正当に使える経路でも同じ Attempt の初回だけ 1。人が許可した専用配備でのみ、同じ原資に対し通常枠 1 のほか親に従属する D 専用 1、総曝露上限 2 を設定。個別の管理者上限・計画・承認と整合し全 writer が共通計数する場合だけ利用可。従来の max_active=1 のまま加算例外を設けない。通常発行の同時制限 1 を別途強制し、残った D のために旧経路も拘束する。専用枠の誤用を防げない共存構成は停止。

| 単位 | 予約 → 消費または占有 | 解放・表示 |
|---|---|---|
| Attempt / 親予算 | 実行前に既存全必要枠を確保、子登録と初回 claim に対応。D の費用上限も計画 | 一試行。既消費は返さず、未使用証明のある予約だけ閉鎖後に返す |
| 管理 Runtime 同時数 | 起動前予約 → instance 起動意図で 1 | 所有個体と子孫の終了確認まで保持。外部曝露と無関係 |
| 管理 turn 同時数 | turn 開始前予約 → 開始意図で 1 | 元 turn 終端の確認まで保持。切断だけなら不明 |
| Host Tool | K 受理で一枠 → 実行 CAS で一回消費 | 固定取得に失敗しても再消費・返金なし |
| Operation 発行数 / 未終端数 | P と D の slot を固定。各 claim で一回消費し未終端に加算 | 回数は通算。対象別の終端で未終端だけ減少。未送信の D 予約は発行数に含めない |
| 未確認外部曝露 | P 前に P と D の容量を別予約、各 claim で当該予約を POSSIBLE に置換 | 予約と使用中を重複計数しない。D が未発行なら送信権閉鎖・未発行証明後だけ解放。発行後は下記の効果別証明が必要 |
| 内部 model calls・tokens・費用・課金 | 強制不能な Strict は拒否。Observed の明示許可がある範囲で相関済みの値を追記 | 小計・報告額・確定値・不明を分離。外部同時数、非同期処理や請求確定を上記のホスト上限から推測しない |

ホストが強制する上五行と曝露の**許可枠**だけを個別の Strict とする。S writer で既存 POSSIBLE ＋未使用予約＋新規必要量を全経路で検査。事前に上限 1 と分かれば P 前に拒否、既発行後の縮小・競合なら D の発行ゼロ。D のみ、既存逐次 claim と別の限定分岐で、同じ owner / epoch・lease と原資、未終端 P、元 instance / thread / turn、唯一の K と結果、四つの認可、固定 frame、残期限を照合。D 予約の一回消費、決定使用、子 ordinal、POSSIBLE を一括 commit。R56 の開始検査・独立 witness を経て元 RPC へ。P 終端が先なら D を閉鎖し、D 先行なら両方を照合する。親子併存は他の並列発行に使用不可。

送信済み、RPC 受領、追加推論、turn 完了、Provider 終端、課金停止を別記録にする。両方を閉じるには、D の受領より後で、同じ turn の終端がその送信と派生処理をすべて含み継続が残らないという実証済み契約・相関証拠が必要。P だけ確認なら D、D だけなら P の曝露を保持。両方不明なら 2。停止や使用量報告だけでは減らさない。usage は instance・turn・stream・単位別に一つの累積系列を持ち、更新順と単調性を照合。例 40 → 70 → 70、内訳 D=30 なら親への増分は 40 と 30 の一回ずつ、総量 70。重複・古い値は増減ゼロ。独立差分は一意な証拠と非重複性を確認した場合のみ加算。矛盾・欠落なら小計と不明を残し照合。

### 親子がある場合だけ変更する判定

- 既存 observeTerminal は対象行を POSSIBLE から TERMINAL に変える。adoptValidated は validated_ref 設定後に操作件数と payload 数等から COMPLETE に進む。この二つを P/D の未確認のまま呼び通さない。RPC の観測を先に追記し、R59 の効果まで確認できた操作だけ TERMINAL にする。D は送信効果の証明を持ち、成果候補は P だけ。採用 CAS は要求権を閉じ、全 K 解決、各 D の未発行確定または効果終端、必要な開示の成功、P の終端・検証と R56 を同じ writer で検査する。拒否・中断経路は不採用。
- 現行 PlanBudgetManagement の status は operations.size を runtimeOperationsClaimed 等に使い、操作別 tokens の総和と null 件数を計算し、App Session の値で小計を上書きし得る。新しい親子形式だけは発行数 2、usage は turn 系列 1 と分ける。内訳 D に総量を複写せず、「総量に包含」を未報告と別表示する。旧形式の集計は維持する。
- [PlanShellActivations](../../src/main/java/dev/mikoto2000/rei/storage/PlanShellActivations.java).reportParentUsage は operation ごとに一回 INSERT 後 recordTotalTokens を呼ぶ。初回 per-run に上位の親予算がなければ親への転記は不要。上位で使う前に turn 単位の差分 receipt を既存親台帳と照合してから転記し、D 別の加算を禁止。受領不明時は再加算せず保留。親側で冪等性を証明できなければ、途中値は表示・監査専用として、完結時一度の総量または不明だけを反映する。

## R60 追加承認と生きている応答先

0.162.1 の[要求・応答の型と旧 reader](#選定根拠)からは応答可能な時間を決められない。8-D では版・構成別に無応答、期限、再配送、id 再利用、割込と close、再接続、追加推論、usage と turn 終端、停止後の配送を調べる。**待機保証のない Runtime で人待ちは不可**。即時の事前承認経路も相関・一回性・期限・停止が実証された場合に限る。

- 発行時に確定した親 Run、計画、元承認、適用 Grant、Role、Policy、管理者実行上限、lease、元 RPC の応答可能期限と、最初の待機開始＋管理者待機上限の絶対期限の最小を `waitUntil` とする。適用外のみ除外、必要値欠損・上限未設定なら待機不可。R39 の開始時単調時計の残量と壁時計の期限差の小さい方で制限し、短縮だけ許す。現在時刻が期限以上なら閉鎖。再配送・承認到着・RPC ごとの再計時、lease 更新、時計巻戻しで延長しない。再起動で元 instance の待機は失効。
- 保護した最終 frame を決定対象とし、元 Activation / Attempt / P、K の全成分、channel と RPC id の型・値、Tool 結果参照、加工版・容量・バイト digest、受信先・モデル、認証登録・世代、課金経路、D slot、owner / epoch、期限を固定する。事前決定は既承認の固定内容と機械的に束縛した相関部だけを許す。別決定はこの binding に一回。WAITING 中も reader が停止・切断を監視し DB lock を持たない。
- 事前承認済み、または期限内の同一決定に限り、元 channel・未応答 call・実体の生存、現在権限・決定・予算・期限を claim 時と引渡し直前に再照合。生存不明・切断・instance 交代・turn 終了・親停止・失効・期限到達・拒否のいずれかで送信権を閉じる。C に遅着した承認は履歴のみ。新しい Runtime や別 call で再利用不可。write と切断の競合は R56 により開始済み分を UNKNOWN とする。
- 待機中は実体・turn の同時枠、P の曝露、D の追加予約、親予算、消費した K、既知量・未報告量と課金不明を保持。閉鎖後も R59 の未発行証明がなければ D を返さない。未承認の拒否・空・エラー frame を送らず、元 turn の停止専用 interrupt が許可・実証済みなら一回要求し、それ以外は専用 channel を閉じ所有 Runtime を回収する。外部停止と課金停止は別照合。
- 現行 PlanAppServerRpc の一部異常時は最大 500 ms を目安に poll し、interrupted 後の pendingRefusal 送信経路がある。新経路では自動応答を遮断。初回は停止時から最大 500 ms、各 poll は残量以内、EOF・所有喪失・上限で終了する観測だけを許す。終端・usage を保存し、欠落は不明。cleanup の猶予は新しい発行・採用権を与えない。durable continuation と再接続送信は対象外。
