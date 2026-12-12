# Phase 7-A 独立レビュー R46〜R50

対象は Codex CLI 0.162.1 を使う手動・人間承認付きの固定資料レビュー。標準配布の実環境判定は **NOT READY**。既存経路の利用方法と承認済み基準は [7-A の実装記録](phase-07-a-codex-cli.md) にある。今回のコミット、再現手順、試験結果は [レビュー検証記録](review-r46-r50-verification.md) にまとめた。

## R46

**実行許可とプロセス起動。** `PlanShellExecution.cliInstall` は環境に一致する唯一の管理配備を選び、登録・認証世代・課金原資・経路・モデルを照合して `CodexCliAdmission.require(installation)` を呼ぶ。経路の activate、配備 identity の算出、計画の slots/digest の計算、実行用 operation の構築がこの照合を通る。標準配布では Admission が空で `CAPABILITY_UNVERIFIED` になる。Fixture だけが自分の配備に限って許可を渡す。

| 境界 | 現行の確認 |
| --- | --- |
| 固定計画と承認 | `CodexCliSnapshot.digest` に配備、Profile、固定 argv、config、実際の stdin の hash を含める。人間承認、予算予約、lease は既存台帳で管理する。 |
| 発行直前 | `FixedSnapshotOperation` が `handoffFixedInference` を一度通す。独立 witness、現在の Profile・Policy・元資料の公開権限、支払主体、承認、lease を照合する。管理された絶対パスを検証し、無資格情報の別プロセスで版を確認する。 |
| 推論可能な起動 | 発行フェンス内で再び配備を検証し、停止・実効期限を確認し、operation に対応する instance の launch intent を保存する。その後 `CodexCliProcess` の `ProcessBuilder.start()` が専用 home/cwd と限定環境で一度起動する。Admission 自体は OS 上のプロセスを生成しない。 |
| 起動後 | 現在権限、登録と lease を監視する。停止後も元の instance の監査受領は可能。成果採用には現在有効な権限が必要。 |

**実環境の解除条件。** 配備 hash・更新停止・読み取り専用領域・依存物を確認し、検証から起動までの差し替えを防ぐ。承認した配備／計画／現在許可／claim を、起動したプロセスと OS の隔離・寿命管理の証拠まで対応付ける。実効的なファイル・Shell・ネットワーク・Tool 制限、許可失効、捕捉・停止・回収を同じ設定で試験する。許可済み launcher からプロセスを受け取る方式と、既に強制隔離されたホスト内からの起動は候補である。Windows の Job Object と sandbox、Linux の namespace・cgroup・process group は、それぞれ寿命・アクセス・離脱のどれを制御するかを実測する。

認証主体・利用権、実際の課金原資と旧経路の排他、未確定曝露の共有も配備ごとに証明する。YAML、任意 UUID、事前の boolean、Fixture の成功は有効化証拠に使えない。

## R47

**発行と入力の境界。** 修正前にも、固定計画、人間の承認、予算予約、claim・独立 witness、launch intent、プロセス起動を順に通し、最初の write の直前に停止と期限を調べていた。ところが一回の `write(input)` の中では権限を再確認しなかった。160 KiB の同じ固定入力で、writer の二回目の確認から失効するテストを先に追加した。旧実装は入力全体を送って正常成果を返し、期待した拒否を再現できなかった。

| 時点 | 挙動と台帳上の意味 |
| --- | --- |
| claim 前 | 承認・予算・所有権の拒否は推論プロセス起動に達しない。claim 後、intent の保存や起動で例外が出た場合は、発行境界の証拠に従い元の操作を保全する。 |
| 起動後、最初の write 前 | writer が取消・現在の認証世代・Policy・資料権限・承認・lease・残り時間を照合する。失効時は新しいバイトを書き始めず、既に永続化した発行を取り消さない。 |
| 送信中 | 固定済みバイトを先頭から最大 8 KiB ずつ送る。各 write の前に同じ確認を行う。監視側も失効、期限、子孫、ストリーム異常を調べ、終了処理に入ると以後の送信を閉じる。送信中の write と OS に渡ったバイトは取り消せない。新規の承認・予約・送信・再読込は行わない。 |
| write 完了、stdin close 後 | writer の完了はホスト側の配送結果。CLI の全量読取、Provider での推論開始・完了・請求は独立した事実。途中で正常 JSONL や exit 0 が届いても、送信失敗または回収未確認なら採用しない。 |
| 受領・採用 | 元のプロセスからの thread、終端、既知使用量、異常、終了コードを既存の instance・operation・epoch に結び付ける。stdout/stderr の間に全順序を仮定しない。保護保存、ホスト検証、現在権限での採用を通す。停止後の証拠で成果採用を再開しない。 |

**バックプレッシャーと待機。** 匿名 pipe は有限で、Windows では満杯の同期 write が空きか失敗を待つ。Linux の blocking write も読取側の空きを待ち、すべての読取端が閉じると書込みエラーになる。子孫が持つ端点はルートの終了後も生き得る。Java の Future cancel や virtual thread の interrupt だけで OS write や別スレッドによる stream close が終了する保証はない。 [Windows の匿名 pipe](https://learn.microsoft.com/en-us/windows/win32/ipc/anonymous-pipe-operations)・[Linux pipe(7)](https://www.man7.org/linux/man-pages/man7/pipe.7.html)・[JDK 25 CompletableFuture](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/CompletableFuture.html)

writer は claim の処理が戻った後に動く。DB・承認のフェンスは短い確認と起動に使い、pipe 書込み待ち中には保持しない。監視側が所有ルートを停止する際は `ProcessHandle` 経由でシグナルを送る。JDK の `Process.destroyForcibly()` が Unix 側で行うストリーム close を監視スレッド上で待つ経路を避け、stdin の close は writer に任せる。捕捉済み子孫の待機には計 1 秒、ルートの終了待ちには最大 1 秒を用いる。回収処理後に writer と stdout/stderr の読取り完了を合わせて最大 2 秒待つ。これらは停止・観測猶予であり、新たな発行を認める期限には加算しない。 [OpenJDK 25 Unix ProcessImpl](https://github.com/openjdk/jdk/blob/jdk-25%2B36/src/java.base/unix/classes/java/lang/ProcessImpl.java)

**運用上の読み方。** schema 34 の `drained=1` は所有ルートの回収処理と三つの I/O の正常完了を表す。OS 隔離、ホスト障害時の完全回収、一時領域の削除や Provider 停止の証明には使えない。`STDIN_INCOMPLETE` は writer の異常完了、`STDIN_UNCONFIRMED` は有限待機後も writer の終了を確認できなかったことを示す。先に観測した異常には入力診断を追記する。バイト数・本文・トークンの生値から外部実行を推定しない。未確認の writer/reader 又は回収失敗があれば専用 home を保全し、自動削除を控える。通常の削除失敗は `Codex runtime cleanup incomplete` となる。

部分送信、切断、停止後に外部終端を確定できない場合は、元の operation を UNKNOWN とし、同じ計画の再実行を拒否する。たとえば Fixture の累積小計 7 と `terminal=completed` が DB 再オープン後に見えても、確定使用量は不明で曝露を保持する。読取端を保持した未捕捉の子孫には OS 隔離による回収が必要であり、writer 自体の絶対時間内の終了は保証できない。

## R48

**所有の照合。** `OwnedTree.hasDescendants` と `close` は、ルートの生存と開始時刻を列挙前後で照合する。子からルートまで、生きている親と開始時刻の前後関係を各段で確認し、JVM 自身と祖先を除いて得た `ProcessHandle` を保持する。終了前にも除外対象、生存、開始時刻の取得可否を確認し、捕捉済みの子から停止を要求する。終了待機を超え、生存を確認した対象があれば失敗を返す。PID のみを保存して再起動後に kill する経路はない。

| 対象 | 確認できたことと限界 |
| --- | --- |
| Java SE 25 | `descendants()` は変化するプロセス集合のスナップショット。開始時刻は Optional。保持した handle は PID に加えて実装が取得した開始時刻を持つ。`isAlive()` のあとに同じ所有関係が存続するという API の保証はない。 [ProcessHandle](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/ProcessHandle.html)・[OpenJDK 実装](https://github.com/openjdk/jdk/blob/jdk-25%2B36/src/java.base/share/classes/java/lang/ProcessHandleImpl.java) |
| Windows x64、Oracle JDK 25+36 | 終了要求時に PID で OS handle を開き、そこから得た開始時刻と保存値が一致すれば、同じ OS handle に `TerminateProcess` を適用する。保存時刻が 0 の場合は例外扱い。取得時刻の精度、親 PID の再利用や列挙漏れを含め、完全捕捉の証拠にはできない。 [Windows の destroy0](https://github.com/openjdk/jdk/blob/jdk-25%2B36/src/java.base/windows/native/libjava/ProcessHandleImpl_win.c#L329-L365) |
| WSL2 Linux x64、Ubuntu OpenJDK 25.0.5.1+2 | 開始時刻を取得して保存値と照合した後に `kill(pid, signal)` を別に呼ぶ。時刻 0 の例外があり、照合からシグナルまでを単一の OS handle に固定しない。実行環境の `libjava.so` の `destroy0` でもこの順序を確認した。Java 側で直前にもう一度時刻を読むだけではこの競合は解消できない。 [Unix の destroy0](https://github.com/openjdk/jdk/blob/jdk-25%2B36/src/java.base/unix/native/libjava/ProcessHandleImpl_unix.c#L271-L289) |

**通常回収と異常終了。** 所有を確認できた子孫について停止を要求できる。全子孫の発見、停止要求の成功、ホスト異常終了後の回収、Provider の停止、課金停止には、それぞれ別の証拠が要る。継承 pipe の試験では、ルートの生存中の列挙と次の列挙の間に子を作り、ルートを終了させた。元の pipe が開いたままでも監視は有限で戻り、writer の終了は未確認と報告する。自分のテスト用子プロセスは明示の release で終了させる。第三者プロセスの誤終了を再現したという結果ではない。

**有効化前の検証。** 短命な中間親の終了、再親化、グループ離脱、pipe 継承、PID 再利用、所有確認と終了要求の競合を対象とする。Windows では Job Object 等への起動時からの所属と離脱制限、Linux では process group の限界、cgroup や安定した OS handle による所有・停止を検証する。さらに親強制終了、JVM crash、WSL インスタンス停止、電断・再起動で、実際の子孫、残った資格情報、一時 home/cwd の所有者と instance を照合する。所有者を特定できない対象は保全し、元の不明曝露・予算・witness を維持する。Phase 7-B の launcher も独立に立証する。

## R49

対象は採用済みの Codex CLI **0.162.1**。要求・CLI の解決・Provider 側の実行を以下の根拠で区別する。 [固定リリース](https://github.com/openai/codex/releases/tag/rust-v0.162.1)・[公式の非対話実行](https://developers.openai.com/codex/noninteractive/)

| 項目 | 固定版と Rei で確認できる範囲 |
| --- | --- |
| 要求モデル | `--model <id>` を固定 argv・計画 digest に含める。明示モデルと管理配備のモデルが一致することを確認する。 |
| CLI の解決と送信 | exec は config のモデルと Provider ID を thread に渡し、その turn は新たなモデル指定を省略する。Responses リクエストの model は解決済み `model_info.slug`。ソース上の組立てまでは追えるが、個別の外部要求・実行モデルの署名付き受領書は JSONL にない。 [exec の thread/turn 作成](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/exec/src/lib.rs#L1100-L1258)・[Responses 本文](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/core/src/client.rs#L970-L1010) |
| 実際のモデルとエラー | CLI は `ModelRerouted` を `item.completed` の `type=error` に変換する。`ModelVerification` は JSONL へ転送しない。サーバーの Error 通知は `type=error` となる。Rei は error item と想定外イベントをそれぞれ異常として記録し、以後の正規の終端・使用量を受けても成果を採用しない。通知がないことから Provider 内のフォールバック不在は証明できない。 [固定版のイベント変換](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/exec/src/event_processor_with_jsonl_output.rs#L439-L535) |
| ホストの発行 | 一回限りの承認・予算・claim と launch intent で推論可能なプロセスの発行を制限する。資格情報を持たない版確認は別プロセス。 |
| CLI 内部の発行 | `request_max_retries=0` は HTTP retry policy の追加試行数、`stream_max_retries=0` は通常の stream 再試行の予算を制限する。`supports_websockets=false` でこの固定 Provider に WebSocket transport を選ばない。接続失敗の無制限 retry には別の feature があり、Rei は `unbounded_connection_retries=false` も明示している。 [設定からの変換](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/model-provider-info/src/lib.rs#L448-L515)・[HTTP の試行](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/codex-client/src/retry.rs)・[stream 再接続の分岐](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/core/src/responses_retry.rs#L88-L161) |
| 認証・turn の内側 | 固定設定の `env_key` は管理登録に由来し、`requires_openai_auth=false`。上流の recoverable auth error には独立した回復分岐があり、turn 内にも Tool や追加入力に伴う follow-up がある。実際の回復条件と発行回数は Provider と配備に依存する。一般的な retry 値だけで網羅できない。 [認証回復の分岐](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/core/src/client.rs#L1470-L1550)・[同一 turn の継続条件](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/core/src/session/turn.rs#L540-L660) |
| 終端・利用量・課金 | JSONL は単一 thread/turn、最終メッセージ・エラー・報告された Tool、turn 終端と直近の thread 累積 tokens を表す。サンプル欠損時には上流がデフォルトの数値を生成する。Rei は正の小計のみを記録し、同じ値を加算しない。Provider の call ID ごとの送信数、実際の推論回数、利用権や課金確定を表す証拠はない。 [イベント型](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/exec/src/exec_events.rs)・[累積使用量の変換](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/exec/src/event_processor_with_jsonl_output.rs#L118-L140) |

**配布物での照合。** Windows x64 と WSL2 Linux x64 の公式配布物の hash を再照合した。空の専用 home と限定環境で `features list` を実行し、該当キーだけを省いた場合は `stable true`、製品と同じ設定では `stable false` を両 OS で確認した。推論・ログイン・認証状態の探索は不要だった。既存設定でこの特定の retry は閉じている。 [固定版の feature 既定値](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/features/src/lib.rs#L1345-L1350)

最終ビルドの `CodexCliEvents` に、固定版の reroute に対応する error item とトップレベル error を個別に入力した。それぞれ `UNEXPECTED_ITEM`、`UNEXPECTED_EVENT` が記録され、後続の `turn.completed` と小計 7 は同じ thread に残った。いずれも成果と外部終端の確定を拒否した。

**有効化前の証拠。** 同じ配備・明示モデル・認証主体・課金経路で、送信されたモデル、実効モデル、reroute、再認証、切断、内部の再送、Tool loop・追加 turn、外部発行回数、停止・請求を照合する。照合できるまで Provider のモデル呼び出し回数は Strict に含めない。7-B でも採用版と配備に固有のイベントと課金契約から調べる。

## R50

Phase 7-B で比較する単位を下表に示す。今回、共通 SPI、継承関係、永続状態の追加はない。

| 同じ責務なら再利用を検討する処理 | 各 CLI で実際に比較する点 |
| --- | --- |
| 登録済み executable と制御済みの起動 | どの時点で発行し得るか。配備 hash、OS 隔離、許可、claim と実プロセスを対応付けられるか。 |
| 固定 stdin、writer、独立した stdout/stderr、上限と有限 drain | 入力の承認単位、最初・途中の失効確認、pipe 詰まり、端点継承、終了後の未読分、診断、未確認時の一時領域保全を実プロセスで比較する。 |
| 期限、取消、プロセス停止、子孫と専用 home/cwd、限定環境、cleanup | 起動前・実行中・クラッシュ後の OS 所有権、外部停止、CLI の終了証拠を比較する。R47 の writer は新規発行の権限を持たない。 |
| 既存の採否・台帳 | `FixedSnapshotOperation`、`SnapshotObservation`、`ProtectedPlanOutcomes` が既に担う claim、観測、保護保存、検証・採否を使う。CLI 通知型を共通 SPI に渡さない。 |

認証、起動引数、Provider 設定、stdin の符号化、JSONL / stream-json の意味、thread・Session owner、実効モデル、利用量の単位、終端・exit code、Tool・Permission、retry、外部 Session 復旧は各 Backend の契約として検査する。`CodexCliEvents`・`CodexCliJournal` の型を、Claude Code の schema や台帳の前提にしない。

7-B の順序は [正式な実装依頼書](../phase1-f/implementation-briefs/phase-07.md#7-b-の作業順序) に定める。R35・R38 に従い、実際の二つの利用箇所で意味と異常時の振る舞いが一致したものを抽出する。Phase 8 は複数 Grant と共有原資、追加開示・ホスト Tool の認可／会計、Phase 9 は新旧経路の所有権・既存曝露の移行、Phase 11 は実環境別の有効化証拠と Native 配布の採否を引き継ぐ。R33〜R45 の担当時期は従来の計画に従う。
