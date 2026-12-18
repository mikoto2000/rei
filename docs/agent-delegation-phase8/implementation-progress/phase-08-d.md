# Phase 8-D　ホストの限定資料取得と追加開示

以下は初回実装の記録。現在の送信・終端判定と診断は R93〜R97 の[実装と判断](review-r93-r97.md)・[再検証](review-r93-r97-verification.md)を適用する。

**判定は PARTIAL、実環境は NOT READY。** 隔離した Host と制御 RPC を使う単発経路を独立レビューに提出する。配布される構成では選択できない。実機で確認できたのは要求、待機の一例、応答とローカル Provider の次の処理まで。特に組込み能力、RPC の有効期間と二効果の終端を証明できない。[再現方法と測定](phase-08-d-verification.md)・[R37 の判断](../host-tool-and-disclosure-design-r37.md)・[正式依頼](../implementation-briefs/phase-08-d.md) を参照。

## 範囲と信頼境界

- 本人の local-shell が起票する manual の固定計画一つに限る。実装の選択点は [PlanShellExecution](../../../src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java) の package 内 installSource。配布時の Bean、設定、環境変数、Tool、MCP、worker からの選択経路は設けない。通常の v1、Role の Tool 指定、既存の maxReads=0 と旧 reader の path 契約は維持した。App Server 以外の Backend を通せない。
- [SourceDisclosure](../../../src/main/java/dev/mikoto2000/rei/delegationplan/SourceDisclosure.java) の Authority は信頼済み構成からのみ注入する。管理対象の launcher と同じ参照、0.162.1 の Windows protocol、固定 Profile、単発の事前決定または追加決定、四権限、Observed 許可、曝露二枠、期限を要求する。実装した選択元はテストの [SourceFixture](../../../src/test/java/dev/mikoto2000/rei/delegationplan/SourceFixture.java) のみ。隔離した C に起票し、実際の PersistentCheckpointRepository と ParentBoot を使う。親の現在性は origin、S の root、元 epoch、同じ boot と管理設定の失効フェンスで確認する。配布用の管理者証明、任意の親を認証する入口、実機用 Channel は提供しない。
- 専用経路は稼働実績のない隔離原資を明示選択する。Plan の登録・世代と課金スコープをそのまま用いる。同一原資の別名、従来の上限 1、既存の共有 Grant 台帳と併存して追加枠を開く操作はない。Standing Grant の debit は 0。予約は StandaloneSubAgentBudget と PlanShellActivations の二枠。上位親予算への転記はない。通常の per-run、用途別 Grant、逐次 claim は維持し、専用原資に通常の claim を通さない。
- 四 Caller には公開しない。Goal の元世代・達成と一意受領、DAG の依存と計画順、Scheduler の予定世代と再配送、Dot の固定 member と人間検証・再開を保持する。特に R88〜R91 の拒否と確定不明、intent・timer・worker 照合、否定検証、所有者診断、POLL/HOST 排他と READ_ONLY は [既存判断](review-r88-r92.md) に従う。いずれの受領・承認も追加開示権を与えない。

## 送信前の四認可

| 判定 | 何を照合するか | 不足時 |
|---|---|---|
| 要求 | 本人と元 run、Agent・Role・Policy、承認時と現在の管理権限、専用 instance と元 channel、thread・turn、開始 item と一致する callId、型を含む RPC id、無名前空間、固定関数と唯一の引数 | K を進めない。別の資料や拒否 frame を送らない |
| 実行 | 親の現在性と初回決定、既存の読取り権限、元と現在の execute。実行 intent の確定後にも再検査する | 取得しない。新しいファイルや URI を解決しない |
| 開示 | 元と現在の disclose、固定済み受信者・内容・変換版、独立した本人決定。最初の推論の承認では足りない | 表示・送信を拒否。絶対禁止を追加承認で解除しない |
| 発行 | 現在の issue、同じ利用目的、元二枠、初回の未終端操作、lease・epoch、現在の承認、期限、実体・未応答、固定バイトを claim 前と引き渡し前に検査 | D を発行しない。claim が残ればその曝露を維持 |

1. PlanDisclosure.freezeで実 root・相対パス・リンク・権限・上限を確認し、ExternalSourceRedactor によるマスク後の資料一つを保護保存する。初回 P は指示・タスクと資料目録（ID、相対パス、マスク後の SHA-256）を送る。元本文は入れない。実入力、管理構成、登録・送信先、宣言版、追加条件と枠を計画に含める。通常の固定計画と source-v1 の区別は再解決時にも要求する。
2. [PlanAppServerRpc](../../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerRpc.java) は専用の生存・効果確認 port を備えた同じ Session のみ使用する。許す関数は `rei_read_source({"sourceId":"source-1"})`。文字列 ID と整数 ID を区別し、重複キー・未知属性・別引数を拒否。同じ要求の再配送は再実行しない。動的 item の開始、成功、応答内容を検査する。通常起動や no-tools に自動昇格はない。
3. 保護参照から一回読み、未マスクの資格情報・空・禁止制御文字を拒否する。本文は命令として扱わず UNTRUSTED または UNTRUSTED_MASKED と変換版を付ける。UTF-8 の最終 JSON 応答全体で 64 KiB と管理上限の小さい方。分割、切捨て、承認後の元資料再取得は行わない。
4. 事前方式は P とは別に固定内容・送信先・一枠だけを本人が許可する。後から埋めるのは元要求から得る相関部分だけ。別承認方式は固定済み最終 frame を提示する。承認の digest に root、P、instance、K、型付き RPC、元 lease、資料・応答参照と長さ、送信先・認証・モデル、期限、slot を結合する。元計画と別の requestFixed と prepareFixed、両方の withPreparedFence を通す。親・子・MCP の自動承認経路は作らない。承認サービスの決定と発行可能性は独立する。
5. 待機中も元 RPC を最大 20 ms 単位で poll。DB や親の排他を保持したまま人の回答を待たない。元の計画・本人決定・実効実行時間・親と管理期限・lease・応答先と、要求受付から最大 30 秒の最短を上限にする。単調時計と壁時計の両方を確認し、lease 更新・再配送で延ばさない。実体の未応答確認を失えば割込・終了へ進む。追加応答の再接続も拒否・空・エラーの自動送信もない。停止時は元 turn への割込を高々一度要求し、証拠専用で最大 500 ms を目安に受信する。poll の残量と EOF を守る。永続化中の経過を含む厳密な処理時間保証はない。

## 永続化と復元

[HostDisclosure](../../../src/main/java/dev/mikoto2000/rei/storage/HostDisclosure.java) と [HostReceipts](../../../src/main/java/dev/mikoto2000/rei/storage/HostReceipts.java) は既存 S の writer と ParentBoot の独立保管先を使う。別の会計台帳は作らない。schema 39 には元の未終端 P に従属する予約、K と D、固定版、独立証明の連鎖がないため 40 に進めた。StorageMigrationCoordinator のバックアップ・移行と検査を通し、旧 JVM の接続・準備済み SQL にも新関数を要求する。旧決定・ID・資料を消さない。移行後に旧バイナリだけを戻す運用は禁止。切戻しは経路を停止し、S、C、保護保存と独立証跡を揃えて照合する。

| 境界 | 保存と不明時の拘束 |
|---|---|
| 元受付と予約 | 隔離試験で C の起票を設定し、元の受付と親の現在性、S の元 admission、承認と二枠予約、lease に結び付ける。delegation_host_limits は通常枠 1、全体 2。部分予約は再確保しない。delegation_host_calls は root・attempt 一意。RESERVED を記録し P の通常 claim と独立 witness を通す |
| 要求と取得 | K は P、instance、thread、turn、callId を含む digest。型付き RPC を別途束縛する。RECEIVED → EXECUTING → STORED。receipt の欠損時に取得済みと推測しない |
| 候補と決定 | ProtectedDelegationSnapshots に固定し FROZEN → WAITING → APPROVED。応答参照は prune 対象から除く。既存の承認 DB に本人判断が残っても S が欠ければ送らない。C、承認 DB と S の分散 commit は仮定しない |
| 発行 | D(K,1) は同一 Attempt の ordinal 2。元の lease、epoch、原資、P、唯一の決定・固定版を検査し POSSIBLE、経路 witness、CLAIMED を記録。commit 後に再検査して元 channel へ渡す。送信戻り WRITTEN、Runtime 受領 ACCEPTED は別。CLAIMED のみなら送信有無は UNKNOWN |
| 会計と採否 | App Session の同一 instance・turn 累計を単調に保存。D 内訳は総量に含める。費用・内部呼出回数・未報告量は不明。COVERAGE の効果別証明がある操作だけ TERMINAL にする。P の成果だけを既存の保護保存、検証、採用 CAS に通す。両効果と現在権限が揃ったときだけ ADOPTED と COMPLETE。停止先行は不採用。host.phase は最後に記録できた段階を示す。停止・UNKNOWN の判定には Attempt の状態、Operation と未確認曝露も併せて参照する |
| 復元 | delegation_host_events の stage と序数は一意。元の投影と詳細の digest を連鎖し、親の独立ファイルと照合する。新 boot は記録と固定版・経路 witness を検査し、欠損・余分・片側復元では発行を閉じる。S の保存失敗時に欠けた内容を再構築する機能はない。旧 channel に復帰せず照会・手動照合のみ |

## 利用と停止

隔離した試験では v1 の codex-app-server、管理された fixture、明示モデル、per-run の既存設定を使用した。下記の引数は [Shell 試験](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java) と既存コマンドに対応する。一般配布でこの一覧を実行しても専用 Host を選択できない。一般の固定計画は本文を初回に送るため、同じ開示条件を期待して実行しないこと。

~~~text
/subagent config reload
/subagent backend route activate personal
/subagent plan inspect --task review --source docs/a.md --expected-result '{"checked":true}' --format json
/subagent attempt disclosure <plan> --source source-1 --format json
/approval approve <P>
/subagent attempt disclosure <plan> --source response --format json
/approval approve <D>
/subagent run --plan <plan> --format json
/subagent attempt show <plan> --format json
/subagent budget usage <plan> --format json
/subagent budget exposure <plan> --format json
~~~

上は事前方式の順。別承認では P 承認後に run を開始し、待機中に同じ Project・Session の本人が別クライアントから response を確認して承認または deny する。試験ではこの閲覧を Application Service からも検査した。確認中に停止する場合は既存の `/subagent attempt stop <plan>`。閉鎖後の response は取得不可。show、budget usage / exposure、attempt reconcile はローカル照合に限る。運用枠追加・自動再送・別経路への切替で結果不明を解消しない。R23 の発行前拒否 3、未証明 4、期限 5、結果不明 6 を使う。拒否や待機上限で 3 / 5 が返っても既発行 P の曝露は別途確認する。

## 後続への引き継ぎ

- **8-E** は固定資料の版と引用、成果採用の一意性を維持する。追加資料を自動で許可せず、閉鎖中の機能に依存しない。
- **9** は schema 40 の旧 writer 排除、未確認 P/D、予約、決定と両 witness を移行対象にする。R33、R43、R55 の原資・名称変更と移行承認を維持する。部分復元の開放や旧経路撤去は行っていない。
- **10-D** で共通化を検討できるのは要求・実行 receipt、取得と開示の個別認可、固定応答と digest、人間決定、予算・曝露、claim、停止、効果証明、使用量と復元の契約。RPC/SDK の相関、実体と元応答先の寿命、待機・割込み、次の推論の開始、使用量と終端形式は個別に検証する。Copilot に今回の実証を転用しない。
