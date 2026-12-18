# Phase 8-E　受け入れ・検証・自己レビュー

[運用と旧機能比較](phase-08-e.md)・[正式依頼](../implementation-briefs/phase-08-e.md)・[試験表](../test-strategy.md)

## 作業基準

開始時、最終回帰前、提出前に `git fetch origin --prune` を実行。origin/main はいずれも `0d323368a7711506373217821de85a504b5a1b33`。この値を起点に `codex/agent-delegation-phase8-e` と専用の `C:/Users/mikoto/.codex/worktrees/phase8-e/rei` を作成した。元の F:/project/rei はローカル main 9d2813899、開始時の追跡・未追跡変更なし。元の作業場所と他の Worktree、既存ブランチには書き込んでいない。

- PR #708、R1〜R97 の統合履歴とツリーを確認。承認済み 0594e8b0fcbf33dc03bcecfac3d6462dde8f0ca5 と main の tree は ca13e49c588dfcaca68025d70305dc37f761f990 で差分なし。20950bf23fa300555ac1cd77807df48412bbed7c から承認版までは文書のみ。追加統合・二重適用なし。
- 最終コード・試験対象は `0f4e13fceae6a97a6cff3f3459519fb548523c22`。以降は文書だけ。最終 HEAD は末尾の検証記録を含むコミット。完全 SHA は提出報告と `git rev-parse HEAD` で確認できる。
- 正式設計と依頼の判断変更なし。通常・資料は DOCUMENT の固定資料、repo と教材は同じ静的経路の別種別。承認された一件は一度の送信に収まる一組。A の手動経路で成立し、B の自動化や D の追加開示に依存しない。試験表の例示の token 値にはこの経路の Fixture 実測を用いる。

## 失敗からの修正

|段階|初回の観測と再確認|
|---|---|
|旧機能の固定|既存結果、提案参照、旧 Session と Run、後続中断後の継続 claim を再オープンし、再取得を拒否。旧レビュー、教材、提案、継続などの関連 87 件成功。旧 API を残したまま履歴 adapter の照合と owner 不明の拒否を追加|
|指摘と受付|未定義のモデル・検証器から開始し引用・指摘のテストを通過。最初の縦断で同じ S を指す別ラッパーを拒否。実際に登録された ParentBoot の一致を照合。読取接続では writer 関数がなく失敗したため、既存の正規 writer で親を確認し、最小 3 件成功|
|製品試験|初回 25 件中 5 件失敗。教材の見出しと前提の扱い、別評価の既存 JSON 契約、破損時の run が 0 を返す問題を修正。失効時は発行後の成果拒否 5、再試行の権限拒否 3 を区別。製品 25 件を含む 38 件成功|
|旧履歴と親 Tool|未実装の窓口をテストから追加。RootCommand への直接登録で UI と業務層の循環を検出。信頼済み Host の明示登録に限定して関連 15 件成功。通常の Shell、MCP への公開なし|
|復元・現在性|障害注入 34 件中 4 件失敗。親の入力・batch 不一致、S の使用量後退時の既観測分欠落を修正。経路停止の診断は既存の能力未確認 4。34 件を含む 38 件成功。承認と C の DataSource の同一性も要求し 51 件成功|
|解消の根拠|未実施を残した解消報告が通る反例。資料と引用両方の変更、明示的な解消、未実施申告なしを要求。C の物理バックアップ復元を含む関連 53 件成功。途中の SpotBugs が検出した RuntimeException の再送出 1 件は既存の型付き競合診断で処理|
|停止と独立証跡|親受付証跡または停止確認を失った後、再停止でファイルを再作成する反例が 4 件中 2 件失敗。既登録の親は新規受付証跡を書かず、不完全な停止確認を補完しない。通常停止、再起動、両欠損の 4 件成功。標準のパラメータ試験にも追加|
|親 Tool の分類|78bc5b65a の全体回帰で BuiltinToolClassificationTest が未分類の 4 件を検出。上書き権限のテストも加えて 3 件中 2 件失敗を確認。照会 2 件は READ、起票 2 件は READ と LOCAL_WRITE を要求。管理設定は必須権限への追加だけを許し、3 件成功。Spotless の対象限定コマンドは Windows ラッパーで起動できず、全件の spotless:check で成功|

途中の d73d2fecf で開始した Windows 回帰は停止処理の修正を反映するため 1,588 件完了（成功 1,587、Skip 1、失敗・エラー 0）で中断。Maven の中断終了を成功扱いにしていない。78bc5b65a は上記の分類漏れ 1 件を含む 4,410 件終了（成功 4,402、エラー 0、Skip 7）で中断、修正後に全体を再実行。途中版 d73d2fecf の WSL2 は 1,102 件成功。両途中版の数は最終結果に合算しない。対象・閾値・期待 Skip の緩和なし。

## 受け入れと直接照合

[PlanShellExecutionTest の fixedReview](../../../src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java) 41 条件、[ReviewFixture](../../../src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java)、[照合単体](../../../src/test/java/dev/mikoto2000/rei/fixedreview/ReviewReportTest.java) 4 件、[旧履歴](../../../src/test/java/dev/mikoto2000/rei/externalagent/ExternalReviewHistoryTest.java) を使用。v1、picocli、実際の人間承認コマンド、Application、Plan HTTP、loopback、SQLite の別接続、保護保存と独立ファイルを通した。実行時間で勝敗を決めず、可変時計、CyclicBarrier、実送信の受信時コールバック、操作行成立、DB trigger で順序を固定した。

下表の「完了組」は C の job・SAVED 親コマンド、S の root、採用済み admission（review、version 1）、COMPLETE Attempt、TERMINAL Operation、preparation、予約済み call slot、原応答と検証済み参照、親 usage がそれぞれ同じ件数であることを SQL で確認したもの。各組で Operation と親 usage に同じ 34 tokens があり、合算で二重に数えない。Grant debit 0、POSSIBLE 0。受領は C の ACCEPTED イベント数。提案は text_change_sets 行数。検査ごとに独立した一時 DB を用いる。

|条件|HTTP 累計|完了組|観測小計|人間受領|提案|追加照合|
|---|---:|---:|---:|---:|---:|---|
|E1 通常・固定 repo・教材 各一件|1|1|34|0 → 1|0|指摘 1。承認前の起動 0。通常資料の原本変更後も旧本文だけ。repo の未ビルドと教材の未説明前提を表示|
|同時起票、同時受領、同値再提示|1|1|34|1|0|起票 ID、受領 receipt がそれぞれ同じ。違う digest は 6。同じ run 再提示で追加予約・発行・採用 0|
|E1 別評価|2|2|68|0 → 1|0|先に受領すると 3。別 Role・別承認で元結果 digest を評価。評価済み直後は未受領|
|E2 再レビュー|2|2|68|1|0|新 rev の承認前 3、旧 rev の受領・再実行 6、旧 digest 不変、同じ finding ID の CHANGED。新版の受領 0|
|E2 提案、保存後に同じ run を再配送|2|2|68|1|1|別の承認が必要。DB に PROPOSED 一件、同じ参照を返す。対象ファイルは元のまま|
|E2 変更案挿入後、参照確定前に DB 障害|2|2|68|1|0 → 1|提案と参照を一緒にロールバック。reconcile と応答喪失を想定した再配送で合計一件|
|A3・CX 採用直後に C 投影失敗|1|1|34|0 → 1|0|C finding 0 → 1。reconcile は既存版のみ。S の採用・使用量不変|
|A3・CX 同じ失敗点で親停止|1|1|34|0|0|S 採用 1 のまま reconcile は 6。C finding 0。投影済み・未受領で停止した別条件でも新規受領 0|
|CX 正常 DB 再オープン|1|1|34|1|0|別 boot で同じ digest、非 active。新規提案は 6|

### 障害時に守った境界

- 未選択、異なる DB、別 Project / Session、epoch 更新、期限切れ、Host 解除で送信を拒否。未配備 CLI は 4。通常の run からの迂回も拒否。同じ起票キーでの基準差替え、教材の順序差替えは 6。再起票なら別 approval を生成し、旧承認のみでは送信累計 1 のまま。資料外参照、引用欠落、曖昧な位置、基準変更、解消・再出現と未掲載を別々に照合。
- claim 成立で epoch を更新すると実送信 0、UNKNOWN Attempt 1、POSSIBLE 1。受信後切断は送信 1、POSSIBLE 1、観測 NULL、採用・指摘 0。未報告を 0 に変換しない。受信時停止・権限喪失・不正参照も各送信 1、Operation 1、採用・指摘 0。再発行なし。共通層の後着会計、停止、lease と復元は既存の parent、sourceStops、sourceAccounting、sourceReview 等も回帰。
- 受領済み receipt、親の input・batch、承認、経路、結果参照、独立採用像、C 末尾イベント、S 既観測量のいずれかを破損・失効させ、信頼済みの再表示を閉じた。S が 34 → 33 に後退したとき C の確認済み 34 を残す。通常接続での DELETE は拒否され、破損注入には試験 DB の制約除去が必要だった。
- root 証跡欠損時は停止を許可、閉鎖済みの確認欠損時は再停止 6。いずれも停止 1、送信 1、証跡の再作成 0。Host 無効後も元 owner が停止可能。C の受領直前像を VACUUM INTO で保存し、受領後に C だけ復元すると C 受領 0、S COMPLETE 1、HELD、本文なし、再受領と提案 6。
- 補助試験では最終版のプロダクション class に対して target 内に別コンパイルした Fixture を使用。異なる principal、計画前停止、承認直後停止、S だけ発行前の物理バックアップに戻す 4 条件が成功。停止は各 1、操作・送信 0。S 復元時は C 受領 1、S 操作 0 を直接確認し、同じ独立媒体で ParentBoot が不整合を拒否、累計送信 1 のまま。これらの補助試験は標準回帰件数に含めない。

## 再現手順

[前回の検証](review-r93-r97-verification.md)・[旧 JVM の準備](phase-08-d-verification.md#作業基準と再現)に従う。JDK 25、Windows x64、Ubuntu-24.04 WSL2 x64。Windows Codex 0.162.1 の SHA-256 は dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a。$verifiedCopilotDirectory は検証済み 2.0.12 の native/win32-x64。実資格情報、実推論、課金、本番 DB は使わない。対象を限定する test は診断用。全体検証は旧出力・XML を外し、新しくコンパイルしたものを使う。

~~~powershell
git fetch origin --prune
git rev-parse origin/main HEAD
git diff --exit-code 0594e8b0fcbf33dc03bcecfac3d6462dde8f0ca5 0d323368a7711506373217821de85a504b5a1b33
$env:JAVA_HOME='C:\Java\jdk-25'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:REI_TEST_WINDOWS_CODEX=(Resolve-Path target/codex.exe).Path
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -Pfull '-Dtest=ExternalReviewHistoryTest,ReviewReportTest,BuiltinToolClassificationTest,PlanShellExecutionTest#fixedReview' test
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$verifiedCopilotDirectory" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
.\.github\ci\static-analysis-gate.ps1
.\.github\ci\test-static-analysis-gate.ps1
.\scripts\test-check-test-partition.ps1
.\scripts\test-test-performance-report.ps1
.\mvnw.cmd -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test'
python scripts/schedule-writers.py
python scripts/grant-writers.py 40
python scripts/dot-writers.py
$cp="target/classes;"+(Get-Content target/parent-cp.txt -Raw).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
java '@target/native.args' scripts/DelegationNative.java
python scripts/delegation-wsl.py bundle
$repo='/mnt/c/Users/mikoto/.m2/repository'
wsl.exe -d Ubuntu-24.04 -- python3 scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
git diff --check 0d323368a7711506373217821de85a504b5a1b33 HEAD
git diff --exit-code 0f4e13fceae6a97a6cff3f3459519fb548523c22 HEAD -- . ':(exclude)docs/**'
~~~

WSL2 は /usr/bin/java を使い、依存物・ランタイム・class を Linux 一時領域に展開する既存手順。スクリプトの対象を固定レビューと指摘照合にも拡張した。軽量 CLI は Maven reactor の 218 + 6。Windows C は A 一覧の部分集合。C を先に割り当て、残りの A 一覧が A、元の A 一覧の補集合が B。ローカル検証では単一 verify の TEST-*.xml から外側クラスを求め、下記の別ディレクトリに一回ずつ配置。既存の expected skips から Windows の明示実行 3 件だけを除いたローカル用一覧を使用する。

~~~powershell
$ErrorActionPreference='Stop'
$root=Join-Path (Resolve-Path target) ('ci-check-'+[guid]::NewGuid())
New-Item -ItemType Directory -Path "$root/A","$root/B","$root/C" | Out-Null
$orig=Get-Content .github/ci/java-shard-a.txt
$sub=Get-Content .github/ci/java-shard-c.txt
foreach($file in Get-ChildItem target/surefire-reports -Filter 'TEST-*.xml') {
    $name=($file.BaseName.Substring(5).Split('$')[0].Replace('.','/')+'.java')
    $part=if($sub -ccontains $name){'C'}elseif($orig -ccontains $name){'A'}else{'B'}
    Copy-Item -LiteralPath $file.FullName -Destination "$root/$part/" -ErrorAction Stop
}
$localSkips=@(Get-Content config/test-expected-skips.json -Raw|ConvertFrom-Json|Where-Object {$_.Suite -notmatch '\.(WindowsPlanAppServerProcessTest|CopilotManagementTest)$'})
if($localSkips.Count -ne 10){throw 'Local count'}
$localSkips|ConvertTo-Json -AsArray | Set-Content -LiteralPath "$root/local-skips.json"
./scripts/check-test-partition.ps1 -ShardA "$root/A" -ShardB "$root/B" -ShardC "$root/C" -ShardList .github/ci/java-shard-a.txt -ShardCList .github/ci/java-shard-c.txt -ExpectedSkips "$root/local-skips.json"
~~~

## 性能観測

最終版の Windows JVM で全体検証と並行した短い観測。別コンパイルした計測用の呼出側は target 下に限定した。標準試験の代替や長期性能の合格基準には使わない。

|対象|観測|解釈|
|---|---|---|
|ReviewReport.parse|前版と同一の 1 資料・1 指摘は中央値 109 µs / p95 357 µs、1 資料・128 指摘 510 / 850 µs、16 資料・1 指摘 15 / 37 µs、16 資料・128 指摘 300 / 390 µs|各資料は引用行と約 1,700 文字。各条件で 30 回準備後 100 回、CONTINUING を確認。JIT・順序の影響があり、大きいほど速いとはいえない。旧指摘との比較は最大 128 × 256。意味検査や I/O は含まない|
|履歴と証跡|同じ依頼の詳細 status 3 回合計は rev 2 で 969 ms、rev 3 で 1,017 ms、rev 4 で 1,456 ms。4 件の送信と予約、136 tokens、受領 1|前版を順に再検証し、各版で独立証跡・保護本文・原資の発行履歴を読む。16 版で受付上限。原資全体の操作履歴は別に増える|
|C の transaction|5 シナリオで対象 DataSource の setAutoCommit(false) から commit 復帰まで計 243 区間。中央値 38.930 ms、p95 337.285 ms、最大 578.042 ms|読取・照合・親コマンド・保存を含む。ロック占有だけの時間は未分離。ネットワーク待ちを跨ぐ C の書込み transaction は置かない|
|同時起票・受領|2 呼出の CLI 経過は起票 87 / 155 ms、受領 227 / 421 ms。各一意|同じ親の排他を使用。別 owner の長期競合は未測定|
|変更案保存と旧履歴|Change Set 作成呼出 15.6 ms、これを含む C の区間 242.6 ms。旧結果一件と継続 claim の読取・照合 50 回合計 118.2 ms|新規に旧全件を読み直す処理なし。旧 ID と既存の正本を参照。大型の旧履歴移行は別途測定|

最終版の標準 large の本文は 28,009 B。本文・証跡を再確認する status 5 回合計は Windows 586.267 ms、WSL2 223.546 ms。C / S は順に Windows 180,224 / 555,008 B、WSL2 180,224 / 553,984 B。DB ファイルは初期テーブルや既存スキーマを含む時点サイズで、WAL、独立媒体、実際の増分や圧縮率は含まない。保護計画の本文、原応答、検証済み結果、親応答、承認資料は保持される。C は履歴ごとに参照と索引を保存し、目録は 16、基準 32、提案は 1 ファイル・置換後 65,536 B 以内。長期的には保護保存量と証跡数を同時に測る必要がある。

[#699](https://github.com/mikoto2000/rei/issues/699) は DAG、[#701](https://github.com/mikoto2000/rei/issues/701) は Scheduler、[#703](https://github.com/mikoto2000/rei/issues/703) は Windows 実行時間と診断、[#704](https://github.com/mikoto2000/rei/issues/704) は Dot、[#707](https://github.com/mikoto2000/rei/issues/707) は追加開示の長期性能。今回の固有課題は、固定版の連鎖と原資の全操作照合が同時に伸びる際の待ち時間。最大版数、別 Session 間の待ち、停止遅延、媒体の遅さ、保持容量を同じ条件で測る。短い測定から線形性や旧経路との速度差は断定しない。照合省略・証拠の間引きは行っていない。

## 最終回帰と品質

対象は 0f4e13fce。時間は各ランナーの計測値。並行実行した時間を足し合わせていない。

|対象|合計|成功|失敗|エラー|Skip|前回からの増分|時間|
|---|---:|---:|---:|---:|---:|---:|---|
|Windows Backend 全体|10,842|10,832|0|0|10|+47|verify 約 73 分（ログ 02:17:17〜03:30:47 JST）|
|WSL2 Ubuntu-24.04 Linux x64|1,104|1,104|0|0|0|+45|JUnit 38 分 50.751 秒|
|軽量 CLI|224|224|0|0|0|0|verify 23.962 秒|

- Windows 増分は旧履歴 1、指摘 4、製品経路 41、親 Tool の権限境界 1。WSL2 の追加は指摘と製品経路。Windows と WSL2 で同じ最終コンパイル済み class を使用。WSL2 bundle の SHA-256 は c69afef7976917b9fe7da5083d6d5f9c9e2e692e2f41c9a3edab11cc28b8bbe9。
- DelegationShellIntegrationTest 242 件（964.9 秒）、PlanShellExecutionTest 330 件（1,081 秒）。後者は fixedReview 41、oneFixedSource 13、sourceStops 19、sourceAccounting 32、sourceReview 55 を含む。両 OS の review-ledger 55 行（51 種類）を出現回数込みで比較し、差分 0。
- Windows の Surefire XML 1,538 件と軽量 CLI 39 件を再集計。Windows A 4,130（Skip 2）、B 6,378（Skip 8）、C 334（Skip 0）。check-test-partition は割当漏れ・重複・想定外 Skip なし。既存 Skip は WSL Codex、PlantUML、祝日 CSV 各 1 と、明示実行の計測 7。新規試験の Skip なし。
- GitHub への push・PR・Actions 実行は依頼範囲外。前回のリモート CI 値は比較基準のまま保持し、今回のローカル分割結果をリモート実績に置き換えない。
- Maven package、Spring Boot repackage、verify、ArchUnit を含む architecture 7 件が成功。CI 静的解析ゲートの Checkstyle、SpotBugs は各 0 件。verify に加えて target/spotless-index を退避後に `.\mvnw.cmd spotless:check` を再実行し、全 3,599 Java ファイルが整形済み、キャッシュ除外 0。
- schedule-writers の保持済み statement、別 JVM、Tool、Web、dispatcher、grant-writers の 36・37 → 40、dot-writers の C3・39 → 40 は旧接続と更新を拒否。既存 receipt と review は保全。S に構造変更なし。C の追加は [保存順序](phase-08-e.md#永続化と順序) を参照。
- Native 設定の照合は main 292、test 16、commands 39、fields 86、records 15。Native 実バイナリは未検証。分割検査、静的解析ゲート、試験性能レポートの自己試験も成功。PowerShell の NoTypeInformation 非推奨警告は性能レポート自己試験で発生した。
- Phase 8 設計と引継ぎ先の 63 文書で相対リンク 1,219 件、うち Markdown 見出し参照 214 件を照合し、未解決 0。基準との差分は git diff --check、検証 SHA 以後の文書外の差分は git diff --exit-code で確認。

## 自己レビューと判定

|項目|判定|確認範囲|
|---|---|---|
|開始条件・承認済み成果の維持|PASS|承認 tree と main が一致、既存 U1〜U4 維持|
|既存レビュー Characterization|PASS|旧結果、Session、継続、提案を保全|
|正規 Review Request・revision|PASS|明示選択、同一配送の一意性と旧版拒否|
|所有者・Project・Session・principal|PASS|local-shell 限定。現在の選択、epoch、期限を再確認|
|固定資料・manifest・評価基準|PASS|単一グループで順序を固定。変更時は別の承認|
|root Activation・durable admission|PASS|共通の親受付、版・目的ごとに一件|
|固定レビュー製品経路|PASS|選択済み Host で人間承認、Plan HTTP、操作台帳、業務投影まで|
|通常資料レビュー|PASS|固定本文・位置・引用を照合|
|固定リポジトリレビュー|PASS|指定 repo・版と許可済み列挙ファイル。Git の実体照合、ビルドなし|
|Tutorial Review|PASS|固定順序、前提、未実施を明示|
|finding・指摘履歴|PASS|初出、対応先、根拠、未評価を維持|
|rerun・再レビュー|PASS|別 rev・新規承認。旧版の receipt を残す|
|成果採用・固定応答版|PASS|親の採用版 1 と保護応答、別評価の再照合|
|人間受領|PASS|明示 CAS。同時受付で receipt 一件|
|修正提案・Change Set|PASS|別権限で固定一ファイル。参照確定と保存は一体|
|修正実装・適用の権限分離|PASS|適用、Git、後続処理に接続なし|
|予算・会計・外部曝露|PASS|同じ原資・親予算を使用。Grant debit なし|
|R56・R57 停止・再配送|PASS|親停止後に新たな採用・受領なし。再提示の追加消費 0|
|R93〜R96 の継承|PASS|同一 boot の欠損、操作・版・所有者・承認の照合。追加開示は無効|
|UNKNOWN・再送禁止|PASS|未確認曝露と不明量を維持。外部再送なし|
|障害復旧・片側復元|PASS|安全な既存版だけを再投影。証拠不足は保留または起動拒否|
|永続化・migration|PASS|C に 2 表・3 view、挿入制約と更新・削除禁止。S 40 → 40、追加 migration なし|
|CLI・Tool・所有者制限|PASS|明示した Host のみ。Tool は起票・照会・許可済み本文・提案依頼に限定|
|E1・E2・A3・CX|PASS|上記の手動固定経路、既存の共通停止・復旧を含む|
|既存レビュー機能の非回帰|PASS|旧 ID 参照と既存機能の全体回帰|
|Phase 8-A〜D の非回帰|PASS|親・Grant、Goal、DAG、予定発火、Dot、限定追加開示|
|既存 6 Backend 非回帰|PASS|Local、Plan HTTP、App Server、Copilot、Codex CLI、Claude Code の既存試験|
|全体回帰・品質ゲート|PASS|最終 SHA のローカル検証。リモート CI は未実施|
|Phase 8-E 全体|PASS|手動静的レビューと提案保存の限定範囲|
|独立レビューへの提出|GO|独立レビューそのものと統合は未実施|
|実環境有効化|NOT READY|production Host 未選択|
|Phase 8-D 全体|PARTIAL|限定製品経路のみ PASS|
|実 Runtime 追加開示|無効|動的取得・自動送信なし|
|Phase 8-F|独立レビュー・main 統合後に着手可能|今回未着手|
|追加の利用者判断|なし|既存判断の変更なし|

自己レビューでは、読取り許可・Tool 許可・開示・送信をそれぞれ確認した。承認済み本文だけを既存の no-tools 経路で送信する。親 Tool の起票許可から資料の再取得、追加開示や人間の受領を許可しない。計画を離れた書き込みや自動化はない。認証・購読、旧実行との排他、既存の停止条件、課金原資の witness は元の経路の制限を保つ。

残る確認は、実際の Host 配備、全 writer と独立媒体の保全、実認証・原資・課金・外部停止、Native バイナリ、長期負荷、R36 の資料横断の意味検証、R97 の実機検証。停止や不明状態を消す復旧、追加開示、実装作業を自動化しない。[#706](https://github.com/mikoto2000/rei/issues/706) と [#707](https://github.com/mikoto2000/rei/issues/707) は継続。8-F には新規起票に必要な参照のみ、Phase 9 には[新旧の比較と移行条件](phase-08-e.md#既存経路と-phase-9-の比較表)を引き継ぐ。8-F、9、10-D の実装、push、PR 作成、main 変更は行っていない。

## コミット一覧

基準から 14 件。末尾の SHA はこの文書を確定するため、外側の提出報告に記載する。

~~~text
784103e48 旧レビューの保存と中断済み継続 claim が同時に残ることを固定
aa3a489d8 固定目録と引用位置を照合し未評価の指摘を再レビュー履歴に残す
23db9405b 単発の固定 Plan を親 slot と停止フェンスに束縛し検証済み応答の独立証跡を保存
d433004c3 修正提案の保存を同じ業務トランザクションに限定し履歴を刈り込まない
19d3c97e5 固定レビューの起票から親受付・計画実行・人間受領までを接続する
98b711329 教材のページ順・別評価・再配送・提案保存と復元を製品経路で検証する
bbb87d2a6 信頼済み Shell と親 Tool の権限を分け、旧 owner を照合する読み取り窓口を接続する
17448b54f 親 step・発行時の入力・会計証跡の不整合を再照合し受領を止める
d1b772fd4 承認・受領・提案保存を同一の業務 DB に束縛し、無効化後の停止を維持する
d73d2fecf 解消報告に変更根拠を要求し、旧版の指摘を再承認対象に含めて片側復元を検証
78bc5b65a 親の停止時に欠損した受付証跡や停止確認を再作成しない
f71e7936a 固定資料の運用・新旧比較・停止復元と後続判断を記録する
0f4e13fce 固定レビューの照会と起票を権限分類し、管理設定でも書込権限を省略させない
HEAD      固定レビューの台帳照合・全体回帰・自己レビューと提出判定を記録する
~~~

## 変更ファイル一覧

基準から 41 ファイル、追加 3,735 行、削除 29 行。A は追加、M は変更。

~~~text
M	docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M	docs/agent-delegation-phase8/README.md
M	docs/agent-delegation-phase8/backend-capability-matrix.md
M	docs/agent-delegation-phase8/cli-and-tool-contract.md
M	docs/agent-delegation-phase8/implementation-briefs/phase-08-f.md
M	docs/agent-delegation-phase8/implementation-progress/README.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-e-verification.md
A	docs/agent-delegation-phase8/implementation-progress/phase-08-e.md
M	docs/agent-delegation-phase8/implementation-roadmap.md
M	docs/agent-delegation-phase8/parent-host-contract.md
M	docs/agent-delegation-phase8/persistence-and-recovery.md
M	docs/agent-delegation-phase8/review-workflow-design.md
M	docs/agent-delegation-phase8/test-strategy.md
M	scripts/DelegationLinux.java
M	src/main/java/dev/mikoto2000/rei/checkpoint/CheckpointParentOrigin.java
M	src/main/java/dev/mikoto2000/rei/core/TextChangeSetRepository.java
M	src/main/java/dev/mikoto2000/rei/core/TextChangeSetService.java
M	src/main/java/dev/mikoto2000/rei/core/policy/ToolApprovalRepository.java
M	src/main/java/dev/mikoto2000/rei/core/policy/ToolPermissionPolicy.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanAttemptAdministration.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/PlanShellExecution.java
M	src/main/java/dev/mikoto2000/rei/delegationplan/ProtectedPlanOutcomes.java
M	src/main/java/dev/mikoto2000/rei/externalagent/BeginnerMaterialAnalyzer.java
A	src/main/java/dev/mikoto2000/rei/fixedreview/LegacyReviews.java
A	src/main/java/dev/mikoto2000/rei/fixedreview/Review.java
A	src/main/java/dev/mikoto2000/rei/fixedreview/ReviewCommand.java
A	src/main/java/dev/mikoto2000/rei/fixedreview/ReviewHistory.java
A	src/main/java/dev/mikoto2000/rei/fixedreview/ReviewReport.java
A	src/main/java/dev/mikoto2000/rei/fixedreview/ReviewService.java
A	src/main/java/dev/mikoto2000/rei/fixedreview/ReviewTools.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentActivation.java
M	src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java
A	src/main/java/dev/mikoto2000/rei/storage/ReviewEvidence.java
M	src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java
M	src/main/java/dev/mikoto2000/rei/subagent/DelegationCliResult.java
M	src/main/java/dev/mikoto2000/rei/toolcontract/DelegationApprovalPort.java
M	src/test/java/dev/mikoto2000/rei/core/policy/BuiltinToolClassificationTest.java
M	src/test/java/dev/mikoto2000/rei/externalagent/ExternalReviewHistoryTest.java
A	src/test/java/dev/mikoto2000/rei/fixedreview/ReviewFixture.java
A	src/test/java/dev/mikoto2000/rei/fixedreview/ReviewReportTest.java
M	src/test/java/dev/mikoto2000/rei/subagent/delegation/PlanShellExecutionTest.java
~~~
