# Phase 7-A 独立レビュー R46〜R50

対象は Codex CLI 0.162.1 を使う手動・人間承認付きの固定資料レビュー。標準配布の実環境判定は **NOT READY**。既存経路の利用方法と承認済み基準は [7-A の実装記録](phase-07-a-codex-cli.md) にある。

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

**バックプレッシャーと待機。** 匿名 pipe は有限で、Windows では満杯の同期 write が空きか失敗を待つ。Linux の blocking write も読取側の空きを待ち、すべての読取端が閉じると書込みエラーになる。子孫が持つ端点はルートの終了後も生き得る。Java の Future cancel や virtual thread の interrupt だけで OS write や別スレッドによる stream close が終了する保証はない。 [Windows の匿名 pipe](https://learn.microsoft.com/en-us/windows/win32/ipc/anonymous-pipe-operations)・[Linux pipe(7)](https://man7.org/linux/man-pages/man7/pipe.7.html)・[JDK 25 CompletableFuture](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/CompletableFuture.html)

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
