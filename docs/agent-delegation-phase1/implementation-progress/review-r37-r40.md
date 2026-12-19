# Phase 6 独立レビュー R37〜R40

作業基準は `0ef083466006b2e7964065652b3bbbe8a96f21d3`。開始時の `origin/main` は `9d281389953a1549bf0d89dafdfb778ecfa0701b` で、この基準の祖先だった。Phase 6 の先端とレビュー対象は一致した。既存の U1〜U4・R1〜R36 を引き継ぐ。旧環境移行は Phase 9、複数 Grant は Phase 8、グループ横断の意味検証は将来の課題とする。

## R37

Phase 6 の Tool-free は固定 Snapshot に対する暫定的な安全制限。Role の Tool 要求は設定検証で拒否し、実行時にも Tool を広告せず、届いた要求を拒否する。許可済み Snapshot の外へ公開を広げるには、次の二つの認可が必要になる。

| 設計レビューの対象 | 判断・障害試験 |
| --- | --- |
| 実行主体（R22） | Runtime の直接 filesystem access、Runtime 固有 Tool、Rei が呼び出すホスト Tool、Rei 内の検証・保存を識別する。検証・保存の内部権限を Runtime に継承させない。 |
| ホスト Tool の実行 | Runtime と thread・turn・item を Delegation・Attempt・Operation および Project・Session・principal に結ぶ。Tool 名、固定した引数、資料、回数、期限を Role と Policy の積集合・現在権限に照合し、停止・失効を再確認する。 |
| 結果の外部開示 | 例えば readFile が成功しても読み取った全バイトの公開許可は得られていない。取得情報を分類し、事前承認範囲と突合する。マスク・容量制限後の実際の送信内容を固定し、範囲外には追加の人間承認を求める。認可済み結果と digest を保護保存し、送信先、認証登録世代、課金経路、外部発行の claim に束縛してから送る。 |
| 会計 | Tool 呼び出し、結果の外部送信、Runtime 内部モデル呼び出し、次の turn、観測使用量、課金、未解消の曝露を区別する。Runtime 内で再推論が何回生じるか強制できない場合は Strict 回数として広告しない。Observed Budget の単位・不明分・追加の曝露を操作者に示し、明示承認を得る条件を決める。 |
| 復旧 | 要求の重複と結果の再配送を別々に識別する。Tool 副作用の重複、実行後・送信前の障害、送信後の切断、Runtime・ホストの再起動を試す。失効・停止後は送信や採用を遮断し、配送済みか不明なら曝露と証拠を保持する。結果不明の操作を自動再送しない。 |

Phase 7 は CLI ごとに Tool 制御境界を確認し、10-A〜C は Tool-free の固定 Snapshot で進められる。Phase 8 の上位機能統合までに共通ホスト Tool 契約を設計レビューする。10-D が先行する場合も有効化前に共通契約を成立させ、対象 SDK の実際の能力と照合する。永続化構造、Tool protocol、製品に提供する範囲はこのレビューで決定する。

## R38

`FixedSnapshotBackend` が所有者と固定 Binding を検査し、`FixedSnapshotOperation` と台帳が発行・停止・採用を順序づける。Phase 7 または 10-C の先に着手する側で、新 Backend の具体的な呼び出し箇所を次表に加え、R35 の再利用範囲を決め直す。

| 現行の場所 | 次の Backend で突き合わせる意味 |
| --- | --- |
| `PlanShellExecution`、`PlanDisclosure.Document/Profile`、`PlanBudgetManagement` | 受付主体、固定入力・モデル・宛先、承認消費、操作の発行、予約・曝露。HTTP の複数グループと修復の発行枠を保持する。 |
| `FixedSnapshotOperation.Transport` の戻り値 `PlanSseAssembler.Result` | HTTP は SSE の部分出力、response ID、終端・利用量・エラーを解釈する。App Server は `AppServerSnapshot` → `ManagedAppServerTurn` で RPC 通知を解釈し同じ結果型へ写す。CLI の部分 stdout・exit code、SDK callback の完了を、それだけで推論の確定・課金停止の証拠にしない。 |
| `SqliteDelegationLedger`、App Server の journal | 発行 intent と外部参照、process・thread・turn・item の寿命、停止要求、確認済み終端、通信断による結果不明を独立して扱う。観測イベントの順序、重複、再配送、restart 後の帰属を比較する。 |
| `ProtectedPlanOutcomes`、`PlanAttemptAdministration`、`PlanDelegationNotices` | 証拠・成果の保存、ホストの検証、採否、所有者への照会、監査・通知の意味を比較する。終端証拠だけを受け取ったケースや停止後の到着を採用に変換しない。 |

比較には観測された使用量の単位（累積／差分、呼び出し／turn）、不明分、課金確定の情報源を含める。HTTP の詳細と各 Backend 固有の粒度を保存し、同じ意味と利用箇所が実証できた契約だけを共通化する。Provider 固有の SDK 型を共通 SPI に露出しない。新しいクラス名や継承構造はこの段階で決めない。既存 HTTP と App Server の試験を同じ変更で走らせる。

## R39

旧上限は Phase 5 の `f103b246d` が `PlanShellExecution.execute` に置いた固定計画シェル共通の 25 秒。Phase 6 はこの入口を再利用していた。Windows Codex 0.162.1／WSL 0.154.0 の stdio JSON-RPC は別々に初期化、要求の応答、turn の終端通知を返す。25 秒という protocol 定数、テスト用設定、親 Run の期限、SQLite の lease 上限に由来する値ではない。既存 HTTP シェルの 25 秒、独立した HTTP の受付経路、Local は従来の契約を使う。

| 層 | 既定値・上限と実効期限 |
| --- | --- |
| 管理者 | 既存の Spring Boot `rei.chatgpt-plan.execution.timeout`。既定 10 分、正の Duration で最大 30 分。単位付きの `90s`、`2m` や ISO-8601 の `PT90S` を指定できる。0、負値、上限超過は設定エラー。 |
| Role・Policy | 各 `limits.timeout` の既定は 2 分。単位は `s`・`m`・`h`、先頭 0 のない正整数 1〜5 桁、最大 24 時間。Profile に独立した timeout はない。 |
| 承認済み計画・lease | 計画は作成から 5 分で失効する。実行時の上限は管理者・Role・Policy・計画残時間・準備済み承認残時間・lease 上限（5 分）の最短。台帳の期限はミリ秒精度で、承認待ち時間は計画残時間から差し引く。lease の owner／epoch は一回の取得で全期間を覆い、更新は不要。失効・停止後の再取得や更新は行わない。v1 App Server は手動・per-run のみ。親 Run と Standing Grant は適用外で、既存の拒否を維持する。 |
| 起動・RPC・turn | 起動を含む同一の残時間を引き継ぐ。ワーカーの受付時点で期限切れ・停止・失効を検知した場合は、Runtime 用トークンの貸出や更新より前に終了する。版 probe は最大 10 秒かつ残時間以内。初期化 handshake、個々の RPC 応答、turn 通知は残りの単調時計予算を共有し、RPC ごとにリセットしない。短い polling で現行権限、承認、登録、lease を再確認する。 |
| ホスト待機・外部実行 | Backend の完了待ちも有限。壁時計の承認期限と取得時からの単調経過の早い方で待機を切る。送信前の writer fence と採用時の検証を維持する。ホストの期限で provider の停止や課金終了は証明できない。 |
| 停止後 | 相関済み turn には best-effort interrupt、セッション close、所有プロセスの後始末を行う。Windows の watchdog と WSL の片付け猶予は追加推論の許可を与えない。発行済みは UNKNOWN、曝露・不明使用量を保持して自動再送を禁止する。有限の後着観測窓で同じ thread/turn の終端と累積使用量を保存できる。未達の証拠は不明のままとし、遅延結果を採用しない。 |

例えば管理設定を `rei.chatgpt-plan.execution.timeout=90s`、Role を `limits: {timeout: 2m}`、Policy を `limits: {timeout: 75s}` にする。この計画を作って 250 秒後に実行すると残りは最大 50 秒。承認一覧のプレビューに設定上限と計画の失効日時、実行中の `/subagent attempt show <id> --format json` の `data.runtime.hostDeadline` に実際のホスト期限（UTC）を表示する。モデルカタログが古ければ実行前に `/subagent backend models <profile> --refresh` で登録に対応する一覧を再確認する。経過時間の延長で送信回数、予算・曝露の上限、既存の sandbox は増えない。

## R40

| 対象 | 現行の確認 | 実環境の有効化前に立証すること |
| --- | --- | --- |
| Windows の executable | 有効時はドライブ付き絶対 .exe パスを正規化し通常ファイルか確認。Windows launcher は同じパスで `--version` と stdio プロセスを別々に起動する。0.162.1 の版表示と RPC の OS・版を検査する。 | 試験で特定した x64 配布物の hash と、実際に起動するファイル・親ディレクトリ・依存 DLL・sandbox ヘルパーの対応。通常ファイルの確認はリンク先や二度の起動間の同一性を証明しない。 |
| WSL の executable | 明示 distribution と Linux 絶対パス、System32 の `wsl.exe`、`--exec`、固定のシェルと timeout を使用する。0.154.0 の版と RPC を検査。隔離 home、PID と CODEX_HOME を用いて停止対象を絞る。 | 対象 distribution の実配布物、Linux パス解決、symlink・mount、ローダーと共有ライブラリ、シェル・watchdog を含む環境を照合する。WSL のプロトコル fixture は実配布物の検証を代行できない。 |
| launcher と隔離 | `authority()` は Windows ではモード・executable・設定内容、WSL では distribution・executable・設定内容の SHA-256。隔離 cwd/home、制限環境、permission profile、thread 応答の sandbox・model/provider を照合する。 | 使用した Rei／launcher のビルドと依存物、sandbox／permission profile の実効性、実行時に選ばれたプロセスの実体を証拠に結ぶ。設定指紋自体には launcher の実装バイトや Runtime の binary hash は入らない。 |
| installation と登録 | `VerifiedAppServerEnvironments.require` が一意な environment、形式を検査した installation-ref、launcher 指紋・版・platform、認証名・登録世代・provider scope・請求経路・モデル、証跡の 64 桁 digest を検査する。環境は固定送信 digest にも入る。 | 承認済み installation-ref と実インストール、検証証跡の内容・出所、provider principal と請求先を突合する。evidence-sha256 は証跡を指す値で、毎起動時のバイナリ hash・配布元署名の検証ではない。 |

運用者は OS と脅威モデルに応じ、配布元と真正性（署名または信頼できる manifest）、検証した配布物 ID・hash、実行プロセス、実効権限の対応を示す。管理者管理の install 領域、書込権限、symlink／junction と親パス、PATH 解決と launcher が選び直す executable、依存物の解決を確認する。事前 hash 計算から起動までの差し替え（TOCTOU）と実行中の更新を評価し、例えば検証済み版の読み取り専用配置と更新手順の分離によって対応する。

自動更新・差し替え、launcher・依存物・配布物・permission profile の変更、登録世代・principal・請求経路の変更時には既存の検証状態の継承を止める。対応する実行経路を無効にし、変更の影響を再検証して新しい証跡で再有効化する。Phase 6 は既定無効のまま。ライブ推論・請求は別途の明示承認を要する。

Phase 7 は Codex CLI／Claude Code の実行体・インストール環境、10-A は Java SDK と同梱／別配布 Runtime・依存物・更新経路、10-B は当該 Runtime と認証登録、10-C は検証済み Runtime・認可済み計画・実起動を対応づける。Maven artifact の固定で外部プロセスの版や配布物までは保証できない。

[最終検証結果と変更文書一覧](review-r37-r40-verification.md)。
