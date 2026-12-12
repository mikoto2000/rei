# Copilot SDK 固定 Snapshot 委譲の独立レビュー R41〜R45

対象は JVM 上の手動・一回・Tool-free の固定 Snapshot 委譲。実環境は **NOT READY**。本書を運用条件と後続計画の正本とする。元の [A〜C 検証](phase-10-a-c-verification.md) は当時の履歴である。

## R41

### 固定版で確認できる配送契約

Java SDK 2.0.12、Runtime 1.0.125、stdio protocol 4 を維持した。タグのコミットは `04645ce13c6ccc80738c7db89706bacc9c04ae30`。配布ソース JAR の SHA-256 は `0485ff6d8a3676689490c357c50154420ee5248e7c6f1cf85d803569b2187fec`。以下は Java 実装と同版の生成 schema から確認できる範囲である。任意の実 Provider の配送率や課金停止時刻は別途実証を要する。[固定リリース](https://github.com/microsoft/copilot-sdk/releases/tag/v2.0.12)・[配布ソース](https://repo.maven.apache.org/maven2/com/microsoft/copilot-sdk/2.0.12/copilot-sdk-2.0.12-sources.jar)

| 対象 | 固定版の意味と製品側の扱い |
| --- | --- |
| `session.send`、`user.message` | 一度送ったメッセージの受付応答とイベントは別配送。Runtime、Session、clientTurn、送信内容、受付 messageId を照合する。再発行しない。 |
| `assistant.turn_start/message/turn_end` | user turn、assistant turn、interaction、明示モデルと候補を照合する。turn_end は当該 turn の境界。以降に usage が到着しないという保証はない。異なる turn が現れた後は turn ID のない使用量を帰属させない。候補と会計で与えられた apiCallId の矛盾、Fusion、model.call の再開始・失敗、集計内の追加 Provider 呼び出しも拒否する。 |
| `assistant.usage` | event UUID は配送の重複、apiCallId は呼び出し単位。任意の accounting は sourceSessionId・sequence・usageId を持つ。usage に turn ID はない。モデル、呼び出し数、retry/attempt、Tool の実績を検査する。 |
| `session.idle` | エージェントループの idle。abort 状態と mode は任意。Provider の請求確定や callback の drain を示すフィールドはない。 |
| Permission、Tool、abort | Permission callback は常に拒否する。通常イベントの配送を待たずに RPC 応答が進む。Tool・モデル変更・追加呼び出しは成果拒否。abort の future が表すのは要求の受付で、以降に終端や使用量が到着し得る。 |
| shutdown、使用量 checkpoint | shutdown は routine/error と任意の Session 集計を持つ。checkpoint は Session 単位の再構成用で、任意の source watermark を持つ。いずれも turn の確定請求ではない。製品は ID、対応する watermark、nano-AIU、premium requests の限定投影を保存する。shutdown が届いた経路の成果は保守的に拒否する。 |
| callback、切断、終了 | reader は内部要求を取り扱い、通常イベントを Session ごとの executor 上で受信順に直列配送する。handler の例外は SDK のエラーポリシーに従って処理され、例外完了は配送終了を意味しない。`Session.close()` は detach 後のキュー消尽を待たずに戻り得る。`Client.forceStop()` は即座に callback を retire し、すでに handler を取得した callback の完了までは待たない。強制終了・通信断では未配送分が失われ得る。 |

イベント ID と会計 watermark を、未配送のイベント一覧や外部の確定通知として使う根拠はない。この経路は SDK 履歴取得、replay、cursor、再接続、再起動に依存しない。[Session の send・enqueueEvent・abort・close](https://github.com/microsoft/copilot-sdk/blob/04645ce13c6ccc80738c7db89706bacc9c04ae30/java/sdk/src/main/java/com/microsoft/copilot/CopilotSession.java)・[Client の forceStop](https://github.com/microsoft/copilot-sdk/blob/04645ce13c6ccc80738c7db89706bacc9c04ae30/java/sdk/src/main/java/com/microsoft/copilot/CopilotClient.java)・[session-events.schema.json から生成された型一式](https://github.com/microsoft/copilot-sdk/tree/04645ce13c6ccc80738c7db89706bacc9c04ae30/java/sdk/src/generated/java/com/microsoft/copilot/generated)

### 待機・観測・採用

従来は idle または異常で future が完了すると、その後の callback を直ちに捨てた。現在は候補の通知、取り消せない拒否、観測終了を分離する。ホストの通常待機には既存の単調時計・承認・権限・lease の期限を適用する。エラーまたは停止で待機を抜けたとき、同じ Session の abort 受付を最大 250 ms 待つ。その後、正常時を含めて **一度だけ 500 ms**、元の接続を受動観測する。イベントによる延長はない。割り込みで待機を打ち切って成果を拒否する。窓の末尾で SDK のローカル接続状態も読み、すでに切断が判明していれば候補を拒否する。追加の照会 RPC は発行しない。以後は Runtime を後始末する。SDK の終了処理と SQLite の書き込み時間は別枠である。

正常経路では相関した turn_end、idle、候補、受付 ID を確認し、後着したモデル・Tool・追加推論の矛盾があれば採用を止める。窓内の使用量欠損は UNKNOWN。検証済み候補だけが既存の保護保存・再認可・採用フェンスを通る。停止・拒否・権限失効・期限切れは後着イベントで取り消せない。abortAccepted・ローカル exit を外部の停止確認に使わない。SDK が境界をまたいですでに取得していた関連 callback を実際に届けた場合は、該当 operation の監査欄、共有曝露スコープの発行禁止、実行中なら UNKNOWN への遷移を同一 SQLite トランザクションで記録する。採用済みの参照は保持し、照合対象の曝露を CLI に示す。SDK が破棄したイベントの内容はホストから復元できない。

### 会計と記録

schema 33 の操作行と `delegation_copilot_sessions` を再利用する。instance と attempt の元の発行 epoch を照合し、終了後の監査追記を元操作に限定する。追記に新しい発行権限、予算予約、承認消費は伴わない。`usage_samples` は新規操作で calls、turnEnd、host/anomaly、任意の shutdown/checkpoint 等を持つ JSON。既存の配列形式の行はそのまま照会できる。固定 Snapshot の本文・正常候補は従来の保護保存経路に置き、監査欄には入力・生成本文・Permission の引数・資格情報を書かない。

同一 event UUID を再加算せず、同一 API call の補完は小計を再計算する。古い accounting sequence を請求状態の更新に使わず、累積 quota は最大観測値として保持する。provider call の矛盾や再試行を検出した場合は拒否し、相関できる既知分を残す。event ID だけの資料は固有の API call 数に換算しない。SDK の input/output のうち既知の項目だけが `observed_tokens` の小計になる。quota、model multiplier、AI credit status、nano-AIU は通貨額・最終 token に変換しない。上限は event ID 2,048、異なる使用量キー 8、quota 16 件。上限を越えた観測の完全性は保証できず、成果を拒否する。

`attempt show/reconcile` は所有者に紐づく元の台帳を開く。`budget usage/exposure` は証拠が無ければ小計 null、既知なら小計を表示し、確定使用量は null、unknownUsage は残す。古い行の per-call 値も確定請求として表示しない。Strict は従来の一発行予約のまま。Ledger・承認 DB・保護結果の所有権と Plan HTTP/App Server の会計を変更しない。

## R42

Rei の JVM が動作し続ける場合、`close()` は SDK の `forceStop` を要求して最長 5 秒待ち、`client.close()` を呼び、作成した home/cwd を片付ける。SDK は spawned stdio の直接の子 Process と採取した子孫 ProcessHandle を持ち、終了時に再取得した子孫と統合して深い順に停止・強制終了・待機する。Rei は home 全体の権限を OS sandbox とみなさない。プロセスが exit した事実、Pipe が EOF になった事実、Provider 側で作業・課金が停止した事実は各々独立している。[固定版のプロセス管理](https://github.com/microsoft/copilot-sdk/blob/04645ce13c6ccc80738c7db89706bacc9c04ae30/java/sdk/src/main/java/com/microsoft/copilot/CliServerManager.java)

| 実環境有効化前の試験 | 証跡と判定 |
| --- | --- |
| Windows x64 | JVM 強制終了・crash、stdio 切断、Runtime が生成した子・孫を含む残存を実測。Job Object 等の寿命管理または SDK が提供する同等の仕組みの範囲を実証する。 |
| Linux x64 / WSL2 | プロセスグループ・セッションからの離脱、親の異常終了・EOF、WSL インスタンス停止と再起動を区別する。Runtime・孫の回収とローカル資源残存を確認する。 |
| OS 異常終了・電断・次回起動 | 原 instance・操作・起動世代と OS 所有者を照合し、必要な監査記録を保全する。残存する一時 home/cwd・状態・資格情報の範囲を調査し、所有者確認後に処理する。PID の再利用や名前の似た第三者ディレクトリを含む陰性試験が必要。 |
| 台帳・課金 | 元の操作、承認・claim、使用量不明、未確認の外部曝露を再オープンして確認する。ローカルの掃除またはプロセス消滅で曝露を解放しない。 |
| ARM64 | 配布 classifier と実マシンの OS ごとに同じ系列を検証する。x64 の結果で代用しない。 |

上記を配備単位で実証し `verified.runtime-crash-recovery` に結び付ける。異常終了で finally が実行される保証も、標準入出力切断で Provider まで停止する保証もない。今回の x64 無認証試験の範囲は通常の起動・終了である。Phase 7 と 10-E は各 Runtime の既存の回収・照合手段から確認し、OS 固有の方式を検証結果で選ぶ。

## R43

`getAuthStatus()` が返すのは認証状態、方式、host、login、状態メッセージ。Rei は設定した GitHub host/login と一致することを検査する。表示名、変更可能な login・組織名、REST の user/org ID、Rei の account ID、認証世代、論理 BillingRoute はそれぞれ異なる。個人、組織、Enterprise の利用権、選択モデル、契約上の支払主体・予算枠は管理者が確かめる。GitHub の安定したオブジェクト ID が得られても、その ID だけで今回の支払主体は確定しない。[SDK の認証結果](https://github.com/microsoft/copilot-sdk/blob/04645ce13c6ccc80738c7db89706bacc9c04ae30/java/sdk/src/main/java/com/microsoft/copilot/rpc/GetAuthStatusResponse.java)・[ユーザー API](https://docs.github.com/en/rest/users/users)・[組織 API](https://docs.github.com/en/rest/orgs/orgs)・[個人の課金](https://docs.github.com/en/copilot/concepts/billing-and-usage/individuals/billing)・[組織と Enterprise の課金](https://docs.github.com/en/copilot/concepts/billing-and-usage/organizations-and-enterprises/billing)

現在の曝露キーは github.com と小文字化した billingOwner のダイジェスト。Profile、認証ファイル、Account ID、世代や BillingRoute の変更は、それだけで旧曝露を消さない。別名称の billingOwner とそれに対する新しい証拠を登録した場合、従来は別の枠を開けた。固定された独立 witness 配下に初回スコープを排他的に記録し、activation で DB の旧経路と既存の Copilot witness ディレクトリも検査する。既存の同一スコープは照合後に継承し、異なるスコープや旧複数スコープは発行を閉じる。旧 SQLite の復元後も独立 witness による拒否を維持する。認証世代・経路の更新時は既存の suspend・使用中チェックを通す。

この暫定制限では一つの witness 配備で二つ目の真正な支払主体も有効化できない。同一性を判断できるまで、スコープの統合や過去の曝露解放を自動化しない。DB と独立 witness を同時に巻き戻したり新規配置した場合の連続性はソフトウェアだけでは証明できない。運用で witness の場所・アクセス・保全を固定し、`verified.billing-lineage` で履歴の連続性を実証する。

移行では元の主体・別名・認証登録と世代・BillingRoute・共有予算・累積消費・不明使用量・曝露・発行 ownership・承認・audit・独立 witness を突合する。同じ主体の改名では Provider 証拠、または重複登録を検出できる管理 lineage と明示的な移行承認を要する。新 UUID の自由発行は同一性の証明にならない。別主体への変更では旧拘束を保存し、独立した新契約の根拠を要する。旧新が競合する同時発行、別名による二重登録、認証ローテーション、片側バックアップ復元、途中 crash と再試行、未確定・複数 Grant を含む移行を Phase 7/8/10-E の該当経路で試験する。[R33 の移行と R34 の Grant](review-r33-r36.md)

## R44

| 配布 | Copilot 固定 Snapshot の選択時 |
| --- | --- |
| JVM / Spring Boot JAR | 登録した公式 SDK/Runtime と有効化証拠を照合し、一回の手動操作を行える。実環境の運用許可は配備別。 |
| GraalVM Native Image | 未対応。`CopilotRuntime.owned` が imagecode を検知し、配置物の検査・Runtime spawn・推論より前に `CAPABILITY_UNVERIFIED` で拒否する。通常の Native チャットや Local の起動に Copilot 配備を要求しない。 |

Phase 11 は採用時点の SDK の Native 対応と配布条件を再確認する。multi-release JAR、JNA と platform 依存物、reflection、Jackson、ServiceLoader、resource を照合した後、Windows/Linux・x64/ARM64 の実バイナリで起動、stdio RPC、callback、停止・異常終了、通常機能とサイズを比較する。選択肢は実証済み classifier のみを有効化する方式と JVM 版限定の継続。ユーザー向けの機能差、診断、依存物とリリース制限を記録する。今回の JVM 上の拒否試験と Native 設定の静的照合は、Native バイナリの動作試験とは別の証跡である。

## R45

手作業による hash・設定・報告の転記を減らす将来の UX 課題。既存の管理 CLI、設定生成、offline/refresh の区別を利用し、diagnose・installation 初期設定・evidence template の形を検討する。コマンド名は未確定。Phase 11 の必須条件には含めない。

| 出所 | 候補となる内容 | 操作者の判断 |
| --- | --- | --- |
| ローカル・静的 | SDK 版、OS/architecture、登録済み配置先・配布物と配置ツリーの hash、設定、権限、登録世代、静的 Capability | 管理者が指定したパスだけを読む。Runtime 起動・資格情報探索・生値の出力を行わない。 |
| 明示的な外部メタデータ操作 | 実測 Runtime version/protocol、認証主体、モデル一覧、取得できた状態と観測時刻 | 明示的な操作と許可済みの登録を要する。静的生成と分離し、推論を開始しない。 |
| 管理者の実証 | 契約・モデル利用権、組織条件、実際の支払主体・ルート、実効 Tool-free・固定コンテキストと隔離、Provider 発行回数・内部 retry、停止・課金、異常時回収 | 対象と期限を指定した実証報告を保存する。ひな形の verified は false/未設定。実証・承認・明示的な適用を経てから有効化できる。 |

## 後続の担当

| フェーズ | このレビューから引き継ぐ判定 |
| --- | --- |
| 7 | Codex/Claude 各 CLI でプロセス回収、外部終端、後着会計、支払主体・曝露の単位を確かめる。R35/R38 は実際の共通呼び出し箇所で判断する。 |
| 8 | R34 の複数 Grant と口座共通の予算・曝露を台帳で保全する。R37 の Tool と追加開示は Grant・支払主体・承認の各境界で再検査する。 |
| 10-E | Session/Runtime の所有者と epoch、再認証、再接続・再配送、使用量の重複排除、回収と主体移行を検証してから継続・自動委譲を扱う。 |
| 11 | R44 の配布判断を行う。実環境ごとの同一性、利用権、隔離、実効 Tool-free、Provider 単一発行、停止・回収・課金を検証し、運用者向け診断と制限を示す。 |

実アカウントの権利、課金経路・停止、実 Provider 発行回数や内部 retry、実効 OS 隔離、crash 回収と課金主体移行の実証が揃うまで実環境は **NOT READY**。Fixture の成功は配備の verified に転用しない。R33〜R40 の既存の実施時期を維持する。
