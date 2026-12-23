# Phase 9 案C''　製品変更、隔離検証と独立レビュー

[決定と提供範囲](phase-09-direct-cutover.md)・[設計](phase-09-direct-design.md)・[受入条件](phase-09-direct-acceptance.md)・[運用手順](phase-09-direct-operations.md)

## 補足検証の統合

[PR #756](https://github.com/mikoto2000/rei/pull/756)。開始時の origin/main は `a4184a42c7fdbae61e49f7f916619bbbf1256de5`。対象は `2033b4cc27254b9778e6d053391c37dd5c6cfb78` までの8コミット、19ファイル。製品、既存試験、設定、DB、migration の変更なし。`e050f574dbfc4e4f894274f364491dc988279cb5` からの差は記録と証拠のみ。成果のハッシュ、リンク、見出し、表と差分を確認した。

|検査|PR|マージ後 main|
|---|---|---|
|Java 回帰|[成功](https://github.com/mikoto2000/rei/actions/runs/51358480079)|[成功](https://github.com/mikoto2000/rei/actions/runs/51363254368)|
|静的解析|[成功](https://github.com/mikoto2000/rei/actions/runs/51358480155)|[成功](https://github.com/mikoto2000/rei/actions/runs/51363254204)|
|Client|[成功](https://github.com/mikoto2000/rei/actions/runs/51358480046)|[成功](https://github.com/mikoto2000/rei/actions/runs/51363254168)|

両方とも9ジョブ全成功。通常の2親マージ `d9253a2de31bfcae5ebd0184197bdf313210167a` のツリーは承認先端と同じ `7e9bdcd435e59c8b036cdebf4f2be632c1f5424a`。マージ後の成功確認後、このコミットから `codex/agent-delegation-phase9-direct-cutover`、`C:/Users/mikoto/.codex/worktrees/p9direct/rei` を作成した。以後の作業はローカルのみ。

## 設計レビューと実装の対応

独立設計レビュー初回は NO GO。片側の記録消失で外部発行を再び開く危険、設置外の W・親所有印、C に残らない隔離実装、Tool Discovery 参照、M の未確定な旧チェックポイントを指摘。`86e66fba6` と `97a2b77b7` で二つの開始記録、設置範囲の限定、逆参照の保全、残存時の拒否を明記した。再レビューで利用者指定の14観点が GO となった後、製品変更を開始した。旧互換を条件とした [9-C の HOLD](phase-09-c-readiness-reassessment.md) はそのまま残す。

- 9-C は [DirectCutover](../../../src/main/java/dev/mikoto2000/rei/storage/DirectCutover.java)、[CutoverFacts](../../../src/main/java/dev/mikoto2000/rei/storage/CutoverFacts.java)、[CutoverFiles](../../../src/main/java/dev/mikoto2000/rei/storage/CutoverFiles.java)。Spring の起動、旧業務の実行、通常の migration を伴わない。S43 を維持。C の対象行だけを排他取引で削除し、件数・対象外行・スキーマ・媒体を検査する。
- 9-D は切替前の残存と、未完了の設置を通常起動から隔離する検査。親所有権・独立先、課金原資を証明できない環境を自動移行しない。受付時と発行時に Local と外部を分けて判定する。Local は製品の Runner、外部は製品の SQLite 台帳とその親・追加開示用の派生で検査する。既存の停止・証拠・会計と試験用の直接構築を区別する。
- 9-E は旧外部の直接実行、旧 Tool、Advisor、動的な親委譲、Shell、Web、軽量 CLI、補完・プロンプトの配線を終了した。旧 executor、サービス、旧 Tool 等9クラスを試験側へ移し、旧履歴の合成と旧契約の特性化を維持した。共有の仕様検証・教材の検査、読み取り用の repository、保全用の旧形式、既存の Runtime、一般の Git とプロセス管理は存続。共通の Runner に残る旧 API は製品配線で実行拒否する。古い有効化設定で再登録できない。
- 自動承認レビューが例外一覧の更新と共用管理機能の廃止を懸念したため、利用者確認後にそれぞれ範囲を限定した。`architecture.baseline.shrink` で解消済みの依存だけを削除。C-business 74、C-wiring 5、D 6、E 50、計135件削除、追加0。通常モードで再検査した。旧 `init` と対応する Web・軽量 CLI の生成だけを終了し、既存の照会・検査・再読込と v1 `config init` を保持した。
- 旧案件の変換、旧 Session の復活、新旧の選択・案件別の配信、旧版への自動復帰、旧機能の完全再現、全世代の互換証明は不要となった。共有保全、外部曝露、結果不明、障害回復の検査は継続。ソースが移動した過去の説明は統合時点への固定リンクに変更し、過去の判定や計測値を変更していない。

## 受け入れ試験の根拠

[DirectCutoverTest](../../../src/test/java/dev/mikoto2000/rei/storage/DirectCutoverTest.java) は各回で新しい一時領域を作る。`DelegationShellIntegrationTest` は実際の切替をはさんで正式な Local 経路を確認し、推論先を試験に閉じた。

|ID|検証したこと|判定|
|---|---|---|
|C01|未使用・Durable 無効の両構成で完了し発行判定を再読込|PASS|
|C02|旧成功レビューの件数を照合し Local 限定で完了|PASS|
|C03|未受領結果、未発行の要件確認と旧投影だけを削除。提案実体は残る|PASS|
|C04|診断の前後比較、内容変更後の古い確認値を拒否|PASS|
|C05|S・M のバイト、C の対象外、通常会話と資料の保全|PASS|
|C06|承認済み・消費済み、曝露、予約関連の証跡を維持。独立証跡が必要な設置は作業拒否|PASS|
|C07|共有の変更案、Tool Discovery と他表の UUID 参照を保全|PASS|
|C08|不明な所有、空白・制御文字、日時・hash の不正、異なる列型・必須条件、削除トリガーで表を保全または拒否|PASS|
|C09|STARTED、旧隔離 receipt、旧 checkpoint を検出し拒否|PASS|
|C10|UNKNOWN、POSSIBLE を保持し、既知14トークンのある設置も独立先の照合待ち|PASS|
|C11|旧履歴の初期化後も製品台帳の requireAdmission を拒否。使用枠を新設しない|PASS|
|C12|管理者確認なし、設置 lease と SQLite writer 競合、親所有印、旧発行印だけの残存で拒否|PASS|
|C13|退避先の衝突で処分前に停止|PASS|
|C14|開始、退避後、commit 前後の例外、片方の消失、コピー破損で再起動・再適用を遮断。S43 の移行記録・起源行欠落も拒否|PASS|
|C15|最新の追記を保ったまま同じ確認値を再提示。別の確認値は拒否|PASS|
|C16|v1 だけを受け付け、旧 Runner の直接発行を拒否|PASS|
|C17|旧 CLI・親 Tool・Web の拒否、既存定義を上書きしない|PASS|
|C18|未切替時と計画時は呼出し0、切替後の v1 Local は1回で SUCCESS、COMPLETED|PASS|
|C19|下記の全体回帰、Phase 8、9-A と復元関連|PASS|
|C20|独立管理コマンド、診断と終了値、提供終了・復旧表、リンクの照合|PASS|

## 保存内容の直接照合

JDK 25 で package した `rei-0.0.1-SNAPSHOT.jar` に DirectCutover と PropertiesLauncher が含まれ、旧直接サービスと旧 Codex executor が含まれないことを確認した。通常の Spring 試験で生成した合成の標準配置を `target/recheck-demo` に複製。旧成功レビュー1件、旧要件確認中の依頼1件、共有提案1件、承認済み行1件、通常文書を投入した。保全目録は対象ルートの外に置いた。運用手順のコマンドを毎回別 JVM で使用した。

|照合|観測|
|---|---|
|status、dry-run|NOT_STARTED → OFFLINE_CONFIRMATION_REQUIRED。旧レビュー1件180バイト、旧依頼1件170バイトを提示。外部保留あり。コピー1,554,261バイト、必要容量の目安69,519,189バイト。前後の全ファイルと SQL 集計は不変|
|対象 digest で apply、別 JVM で status|どちらも COMPLETE_LOCAL_ONLY。専用制御領域を除く元の9ファイル中 C だけが変化。S、M、資料など残る8ファイルは SHA-256 一致|
|SQLite 直接照合|Python sqlite3 の immutable 接続で S・M・C の表と各 sqlite_schema を含む225項目を比較した。各行の型を反映するタプル表現を並べ替え、件数とハッシュを照合。差は C の external_reviews と implementation_requests が各1→0だけ。共有の text_change_sets、tool_approvals は各1件のまま。残る223項目に差分なし。3 DB とコピーは integrity_check=ok、foreign_key_check=0行|
|保全と再提示|9ファイル・225項目とも保全コピーは処分前と一致。再提示は COMPLETE_LOCAL_ONLY で C のファイルハッシュも不変|

上記は合成設置での論理削除。障害注入は例外による中断であり、物理電断、ホスト侵害、設置全体の同時巻戻し、強制隔離の実証は含まない。処理時間と容量を本番に外挿しない。利用者の DB、リポジトリ、実資格情報、課金、旧案件は使用していない。

## 検証経過と自己点検

- 旧側の試験で履歴を生成できることを維持し、切替前の拒否と通過後の成果を検査した。自己点検で保全コピー破損と同じ列名を持つ異なる表定義を見逃す2件を Red とし、起動・再提示・照会での保全確認と列型・必須条件を追加。逆参照も確認した。
- 初期ビルドで解消済みの ArchUnit 例外の残存を検出。利用者承認の範囲で減らした。初期の Windows 試走2回は後続の変更で対象が古くなり途中終了、成功集計から除外した。SpotBugs の9件、続く SQL 3件はコード側で修正した。CLI の固定クエリと、スキーマ由来の制限付き識別子に対する全件検査とを分けた。抑制指定や閾値の変更なし。
- 初期 WSL2 は1,245件中27件で、管理委譲専用の試験に存在しない旧 Runner をコンストラクターで参照して例外。呼出し時の参照に変更し、代表13件と全件で再確認。旧形式生成の試験を3件追加した。Shell はクラス全件を実行するため、同じメソッドの重複指定を整理した。
- `7732d8ce7` の Windows 全件は失敗2・エラー1。Durable の構成試験に切替判定の依存を明示。Spring 統合試験では親の非公開会話、WorkingSet、読取結果の検査を共通の Local 起動に移し、旧単発・旧並列から発行しないことも検査。旧 /agent の案内は軽量文法と本体で引数の説明を統一した。対象7件の再確認を経て全体を再実行した。

## 独立実装レビュー初回と再検証

`1db34033c95bc7aecf6b0138cc8ba609b6d51495` は Windows 11,237件（Skip 10）、WSL2 1,251件で失敗・エラーなし。独立担当の代表試験も27件成功した。混在設置では4 DB の223表と4スキーマ、目録15項目を直接照合し、旧2件だけが消え、残り73行の内容が一致した。未使用、共有参照、実行中、外部発行保留、同一確認値の再提示、コピー破損の対照も成立した。ただし独立担当が製品 JAR で次の3件を再現し、初回は **NO GO** と判定した。これらの成績は修正後の集計に含めていない。

|指摘|修正と回帰条件|
|---|---|
|旧発行印のみの設置が外部可の COMPLETE になった|旧 writer は SQLite の確定より前に印を置く。`.storage/plan-route-witnesses` は他の独立先と同様に、子の列挙前に拒否する|
|S43 の版だけが正しく、起動できない設置でも処分できた|`StorageMigrationCoordinator.verifyReadyTables` の検査を共有。読み取り専用診断・保全コピー・排他取得後・処理後に照合し、`storage_migrations` の版43と `delegation_rollout_origin` の起源行を必須とした|
|所有者や値が不明でも削除候補になった|C の SQLite 保存型と文字列の内容、日時の型・順序、hash の形式を確認する。タブ・改行・NUL・改行しない空白、BLOB、非整数日時、非16進 hash 等で判定が確定しない場合は対象表を保全する|

`588adc354` で7件の失敗を再現して修正し、関連30件を再実行した。`54889851e` で旧 Runner の拒否をチェックポイント作成より前に移し、製品から撤去済みの `ExternalAgentCompletionCandidates` を Native の設定から除いた。以降の表は修正後の再実行のみ。

## 最終コードの検証

対象 `54889851e3d4908580fd30067531f625306b4906`。Windows で既存のコンパイル出力と試験記録を分離し、JDK 25 で初めから verify。終了まで約91分。WSL2 はこの回の転送物のみを使い、Linux 側の /tmp に展開した。135コンテナ、1,675.114秒。転送 ZIP の SHA-256 は `d05e9c7cc16461b7047b56d2b522165e06f891975957b449550daedafb4ecbad`。

|検査|総数|成功|失敗|エラー|Skip|
|---|---:|---:|---:|---:|---:|
|Windows Backend|11,244|11,234|0|0|10|
|うち DirectCutoverTest|27|27|0|0|0|
|うち StorageMigrationCoordinatorTest|27|27|0|0|0|
|うち InventoryTest|29|29|0|0|0|
|うち DelegationShellIntegrationTest|242|242|0|0|0|
|うち PlanShellExecutionTest|353|353|0|0|0|
|WSL2 Ubuntu 24.04 x64 関連|1,258|1,258|0|0|0|
|軽量 CLI・launcher|233|233|0|0|0|
|9-B 保全・復旧・履歴・証拠・目録|20|20|0|0|0|
|一件置換の補足検査|12|12|0|0|0|

- [基準 main の CI](https://github.com/mikoto2000/rei/actions/runs/51363254368/job/158701780554) は A=4,184、B=6,622、C=411、計11,217件。今回の純増は B の切替試験27件（通常15、障害4、片側消失2、S 不整合2、C の所有・値不明4）。既存テストの廃止契約は同じ試験内で終了・拒否と保全の検査へ変更した。最終 XML 1,574本を外側クラスで3分割し A=4,184、B=6,649、C=411、重複なし。CI 想定13 Skip のうち Windows App Server 2件と Copilot 1件も実行したため、ローカル集計時のみその3件を許可リストから差し引いた。残りは WSL App Server、PlantUML、外部の祝日 CSV と任意計測7件。リポジトリの想定 Skip や live 除外に変更なし。
- [#716 当時](issue-716-verification.md)の1,224件から WSL2 の増加は統合済みの GoalChatGatewayTest 2件、切替27件、旧手動2件、定義・Web 3件。軽量 CLI の230→233は統合済みの Goal 2件と下書き表示1件。今回の軽量 CLI は同じ件数で旧送信を拒否する検査に変更した。
- ArchUnit 1、Architecture Guard 5、構成レポート1、Spotless 3,690ファイル、Checkstyle と SpotBugs は指摘0、package / verify、CI 静的解析（正常・異常の対照を含む）、試験分割、性能レポートの対照が成功。PowerShell の NoTypeInformation 非推奨警告あり。Native 設定は main 291、test 16、commands 39、fields 86、records 15 の静的照合のみ。
- 補足の paired / restored と保留中・終端済み・guard の保存上限16条件も確認。#716 長期負荷と旧47構成全体は再実行していない。既存の外部独立先を含む復元、新規 Runtime 有効化、実利用者の原資や資材の検査、実課金、実環境への配備は未実施。

### 再現

[9-B 検証手順](phase-09-b-verification.md)と [#716 の資材条件](issue-716-verification.md)に従い、試験専用のデータ領域、ローカル Maven キャッシュ、版固定の配布物を使う。下記のファイル名は今回の専用 checkout での例。Windows Codex の SHA-256 は `dd13bdb162a184fa04039488b234a8258ef9b76f84e926c505d5742b19249a6a`。Copilot SDK 2.0.12 の Runtime はテスト用のみ。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:REI_TEST_WINDOWS_CODEX=(Resolve-Path target/codex.exe).Path
$sdk=(Resolve-Path target/sdk-win).Path
$tree='bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd -o -B '-Pfull,quality' "-Drei.test.copilot.runtime=$sdk" "-Drei.test.copilot.tree=$tree" '-Dmaven.test.redirectTestOutputToFile=true' verify
.\mvnw.cmd -o -B -f terminal/pom.xml clean verify
.\mvnw.cmd -o dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt'
python -B scripts/delegation-wsl.py bundle
$repo='/mnt/c/Users/mikoto/.m2/repository'
wsl.exe -d Ubuntu-24.04 -- python3 -B scripts/delegation-wsl.py linux "$repo/com/microsoft/copilot-sdk-runtime/2.0.12/copilot-sdk-runtime-2.0.12-linux-x64.jar" "$repo/org/junit/platform/junit-platform-launcher/6.1.3/junit-platform-launcher-6.1.3.jar"
$cp="target/classes;"+(Get-Content -Raw target/parent-cp.txt).Trim()
Set-Content target/native.args ('-cp "'+$cp.Replace('\','/')+'"') -Encoding utf8NoBOM
java '@target/native.args' scripts/DelegationNative.java
python -B scripts/proposal/prepare.py
python -B -c "import sys;sys.path.insert(0,'scripts/proposal');import proof;print(proof.unit());print(proof.dual.examine());print(proof.limits())"
```

9-B 関連20件には #716 の検証手順の v28 生成と `peer.frozen=True` の5モジュールを使用。静的解析は `.github/ci` の static-analysis-summary、static-analysis-gate、test-static-analysis-gate。`scripts` の test-check-test-partition、test-test-performance-report と check-test-partition を実行した。運用例の対象はすべて隔離した合成データ。実データでの試行は禁止。

## 独立実装再レビュー

**GO**。`d9253a2de..54889851e` の累積変更に対する限定実装判定。重大3件と軽微2件を解消し、必須の残指摘なし。代表試験と製品 JAR による直接照合は、独立担当が別の合成設置で再実行した。

- JUnit 61/61。切替27件、SQLite 移行27件、旧入口と製品 Shell Local の代表7件。旧 Runner の受付拒否は旧チェックポイントの作成前。撤去済みの補完型を除去した配布物で Native 設定の未解決の自アプリ型は0。
- 製品 JAR は12/12。SHA-256 は `a56d0f222280f8331ddd9c26766e4f960803235bca198fbc3a97428a19b86745`。旧発行印のみ、S43 の移行記録欠落、管理起源の正本欠落、sessions 表欠落では、診断と古い確認値による適用の双方で終了値4、データは不変。所有者のタブ・改行、完了値と hash の不正、BLOB・改行しない空白の3設置では、両表を各1件保持し COMPLETE_LOCAL_ONLY。
- 残る5設置は未使用、混在、共有参照、実行中、既存の外部曝露。混在では4 DB の223表・各 sqlite_schema・目録15項目を全件照合。旧レビュー1件180バイト、旧依頼1件170バイトだけが消え、残る73行は保持。確認値の再提示、異なる値の拒否、保全コピー破損時の拒否も確認した。
- Windows の XML 1,574本と軽量 CLI の39本を独自に集計し、上表と一致。WSL2 と9-B、補足試験、品質検査は実行記録を確認した。例外一覧の削除135件・追加0も照合した。専用 Worktree の `target/independent-recheck-junit/tests.log` と `target/independent-recheck-audit/audit.log` は生成物であり、Git 管理外。

## 限定実装の最終判定

|項目|判定|範囲|
|---|---|---|
|作業Ⅰの main 統合|PASS|#756、統合前後でツリーと CI を照合|
|案C'' 要求整理|PASS|単独利用、旧案件の継続・段階移行・完全互換を終了|
|Phase 9 再設計|PASS|9-C 停止・初期化、9-D 残存確認、9-E 旧専用処理撤去を一つの版で実施|
|独立設計レビュー|GO|再審査14項目。承認後に実装開始|
|旧機能の廃止範囲|確定|[入口別の提供範囲](phase-09-direct-cutover.md)に従い、通常業務と既存定義の照会を保持|
|初期化対象の識別|PASS|単独完了の旧レビュー、未発行の要件確認だけ。曖昧な表は保持|
|一括切替実装|PASS|停止済みの単独設置。診断対象の再照合、開始印、排他、保全、C での一括処理、完了判定|
|隔離環境での初期化・切替|PASS|合成データでの製品 JAR と再提示|
|共有・対象外データの保全|PASS|SQLite とファイルの直接照合|
|未確定外部操作・会計拘束|PASS|未確定の設置は HOLD。旧消費の可能性があれば共通外部の発行を拒否。停止・精算を推定しない|
|障害時の安全な扱い|PASS|例外中断・片側消失・退避破損・起動条件の欠落を拒否。自動復旧なし|
|旧コード撤去|PASS|製品の旧専用受付と直接発行を廃止。旧データの保全・履歴生成試験・共有コードは維持|
|新基盤の基本製品経路|PASS|v1 Local の手動実行。外部は従来の認可・会計条件を維持|
|全体回帰・品質ゲート|PASS|上記の最終コード、既存基準を維持|
|独立実装レビュー|GO|修正後の独立再実行・直接照合を含む|
|Phase 9 の限定実装|PASS|C01〜C20、隔離した合成設置の範囲|
|実環境への切替|別途判断|実環境有効化は NOT READY。配備せず、[事前確認](phase-09-direct-operations.md)と対象ごとの別承認を要する|
|実データの初期化|未実施|実データに対する事前診断も未実施|

Phase 8 限定提供と Phase 9-A・B は正式完了を維持。Phase 8-D 全体は PARTIAL。production Host と実 Runtime への追加開示は無効。OS 強制隔離、Native の実バイナリは UNVERIFIED。設置外の独立証跡や、両側の記録の同時巻戻しをこの機構だけで検証できない。確認不能なら停止し、保全媒体を照合する。Phase 10-D〜F、11 には着手していない。作業Ⅱ以降の push、PR、main 統合も行っていない。

## コミットと変更ファイル

### 作業Ⅰ

```text
33fa82349 docs: 一件置換提案の補足検証範囲と受入条件を固定
e436c004b test: 正規の旧レビューと固定レビューから一件置換を生成し元設置で再照合
6a63a8087 test: 両提案を同一整合点から復元し停止後の保全と保存上限を両 OS で検査
ff7487fe0 test: S43 同一ビルドの Windows と WSL2 の照合結果を保全
e050f574d test: 資材を Git 原本とバイト照合し閉鎖前後の目録と診断件数を検査
32e06b2f3 test: 原本照合済みの最終バッチに両 OS の全証拠を揃える
67ec99eac docs: 一件置換提案の業務差と最新拘束の復元を確認し 9-C の着手を再判定
2033b4cc2 docs: 独立追試の二段階の停止と補足検証 GO・9-C 保留を記録
```

変更ファイル19件。A は新規、M は更新、D は削除、R は移動。

```text
M  docs/agent-delegation-phase1/implementation-progress/README.md
A  docs/agent-delegation-phase1/implementation-progress/phase-09-c-readiness-reassessment.md
M  docs/agent-delegation-phase1/implementation-progress/phase-09-c-readiness.md
A  docs/agent-delegation-phase1/implementation-progress/phase-09-proposal-equivalence.md
A  docs/agent-delegation-phase1/implementation-progress/phase-09-proposal-evidence/proposal-Linux.json
A  docs/agent-delegation-phase1/implementation-progress/phase-09-proposal-evidence/proposal-Windows.json
A  docs/agent-delegation-phase1/implementation-progress/phase-09-proposal-evidence/proposal-lock.json
A  docs/agent-delegation-phase1/implementation-progress/phase-09-proposal-recovery.md
A  docs/agent-delegation-phase1/implementation-progress/phase-09-proposal-rehearsal-plan.md
A  docs/agent-delegation-phase1/implementation-progress/phase-09-proposal-scenarios.md
A  docs/agent-delegation-phase1/implementation-progress/phase-09-proposal-verification.md
A  scripts/proposal/LegacyProposal.java
A  scripts/proposal/OwnerProof.java
A  scripts/proposal/ProposalHistory.java
A  scripts/proposal/ProposalLimits.java
A  scripts/proposal/ProposalPeer.java
A  scripts/proposal/dual.py
A  scripts/proposal/prepare.py
A  scripts/proposal/proof.py
```

統合コミットは `d9253a2de31bfcae5ebd0184197bdf313210167a`。

### 作業Ⅱ以降

基準から最終検証までのコミットを示す。最後に検証記録・設計・運用手順・受入条件・工程表・索引の文書コミットを追加する。提出時の先端と全範囲は `git log --oneline --reverse d9253a2de..HEAD` と `git diff --name-status -M d9253a2de HEAD` で確認できる。

```text
a2fa4616c docs: 案C'' の停止・所有境界と Phase 9-C〜E の受入条件を再定義
86e66fba6 docs: 片側欠落と設置外の証跡、旧隔離領域を切替の停止条件に追加
97a2b77b7 docs: 旧 Durable 実行の未確定状態を保全し切替を拒否
b8bc607b4 feat: 設置を拘束したオフライン診断と二重記録付きの一括切替を追加
022ca8532 feat: 旧委譲を製品から外し、新規発行を共通基盤と切替記録に限定
45ee0654d chore: 旧製品コードの撤去で解消した依存の例外だけを削除
53d9010b5 feat: 旧形式の新規作成を終了し既存定義の検査と v1 管理を保持
7115f60ef fix: 切替対象の型と必須列を確認し再起動・再提示時に保全コピーを再照合
b64c0c9cc docs: 切替の操作と復旧条件を案内し旧コードの参照を廃止前の版に固定
4b5846bb6 refactor: 切替診断で定数クエリとスキーマ検証済みの識別子を区別
e642009b1 test: WSL2 で旧定義の作成拒否と既存の照会を検証し Shell 全件選択を維持
7732d8ce7 refactor: 初期化判定の二つの固定 SQL と検査専用の表識別子を分離
1db34033c fix: 終了案内を CLI 間で揃え、共通 Local 経由で親履歴と読取権限の隔離を検証
588adc354 fix: 旧発行印だけの残存と起動不能な S43 を拒否し曖昧な所有の表を保全
54889851e fix: 旧チェックポイントの作成前に受付を拒否し廃止済み補完の Native 設定を除去
```

変更ファイル114件。A は新規、M は更新、D は削除、R は移動。

```text
M  README.md
M  config/architecture/C-business-cycles.txt
M  config/architecture/C-wiring-cycles.txt
M  config/architecture/D-configuration.txt
M  config/architecture/E-core-concentration.txt
M  docs/agent-delegation-phase1/authorization-and-policy.md
M  docs/agent-delegation-phase1/backend-applicability.md
M  docs/agent-delegation-phase1/confirmed-decisions.md
M  docs/agent-delegation-phase1/domain-model.md
M  docs/agent-delegation-phase1/execution-recovery.md
M  docs/agent-delegation-phase1/implementation-progress/README.md
M  docs/agent-delegation-phase1/implementation-progress/phase-09-a-routes.md
M  docs/agent-delegation-phase1/implementation-progress/phase-09-c-candidates.md
A  docs/agent-delegation-phase1/implementation-progress/phase-09-direct-acceptance.md
A  docs/agent-delegation-phase1/implementation-progress/phase-09-direct-cutover.md
A  docs/agent-delegation-phase1/implementation-progress/phase-09-direct-design.md
A  docs/agent-delegation-phase1/implementation-progress/phase-09-direct-operations.md
M  docs/agent-delegation-phase1/implementation-progress/phase-09-proposal-equivalence.md
M  docs/agent-delegation-phase1/phase1-d/execution-request-design.md
M  docs/agent-delegation-phase1/phase1-d/existing-backend-mapping.md
M  docs/agent-delegation-phase1/phase1-e/recovery-and-tools.md
M  docs/agent-delegation-phase1/phase1-e/review-r10-r15.md
M  docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09-c.md
M  docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09-d.md
M  docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09-e.md
M  docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
M  docs/agent-delegation-phase1/phase1-f/implementation-roadmap.md
M  docs/agent-delegation-phase1/phase1-f/phase-09-roadmap.md
M  docs/agent-delegation-phase1/security-and-capabilities.md
M  docs/agent-delegation-phase8/current-implementation-inventory.md
M  docs/agent-delegation-phase8/implementation-briefs/phase-08-e.md
M  docs/agent-delegation-phase8/implementation-briefs/phase-08-f.md
M  docs/agent-delegation-phase8/implementation-progress/phase-08-f.md
M  docs/agent-delegation-phase8/isolated-implementation-workflow-design.md
M  docs/agent-delegation-phase8/review-workflow-design.md
M  docs/architecture/package-dependencies.md
M  docs/chatgpt-plan-subagents.md
M  docs/claude-code-extensions.md
M  docs/claude-code-reviews.md
M  docs/durable-subagent-dag.md
M  docs/durable-subagents.md
M  docs/external-agent-delegation.md
M  docs/external-review-continuation.md
M  docs/external-review-fix-proposals.md
M  docs/external-review-history.md
M  docs/isolated-external-implementation.md
M  docs/llm-codex-implementation-delegation.md
M  docs/material-review.md
M  docs/parallel-codex-reviews.md
M  docs/parallel-subagent-delegation.md
M  docs/subagent-consensus.md
M  docs/subagents.md
M  scripts/DelegationLinux.java
M  src/main/java/dev/mikoto2000/rei/chatgpt/ChatGptDelegationGuidance.java
M  src/main/java/dev/mikoto2000/rei/core/chat/ConversationInputRouter.java
M  src/main/java/dev/mikoto2000/rei/core/completion/PathFallbackCompletionProvider.java
M  src/main/java/dev/mikoto2000/rei/core/configuration/AiConfiguration.java
M  src/main/java/dev/mikoto2000/rei/externalagent/AcceptanceEvaluation.java
M  src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentCommand.java
D  src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentCompletionCandidates.java
M  src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentConfiguration.java
M  src/main/java/dev/mikoto2000/rei/externalagent/ExternalReviewRepository.java
M  src/main/java/dev/mikoto2000/rei/externalagent/ImplementationSpecificationValidator.java
M  src/main/java/dev/mikoto2000/rei/externalagent/MaterialReviewReport.java
M  src/main/java/dev/mikoto2000/rei/implementation/ImplementationService.java
M  src/main/java/dev/mikoto2000/rei/llm/LlmChatClientProvider.java
A  src/main/java/dev/mikoto2000/rei/storage/CutoverFacts.java
A  src/main/java/dev/mikoto2000/rei/storage/CutoverFiles.java
A  src/main/java/dev/mikoto2000/rei/storage/DirectCutover.java
A  src/main/java/dev/mikoto2000/rei/storage/InstalledDelegationAccess.java
M  src/main/java/dev/mikoto2000/rei/storage/ParentOwnerLock.java
M  src/main/java/dev/mikoto2000/rei/storage/SqliteDelegationLedger.java
M  src/main/java/dev/mikoto2000/rei/storage/StorageMigrationConfiguration.java
M  src/main/java/dev/mikoto2000/rei/storage/StorageMigrationCoordinator.java
M  src/main/java/dev/mikoto2000/rei/subagent/LocalAgentBackend.java
M  src/main/java/dev/mikoto2000/rei/subagent/SubAgentCommand.java
M  src/main/java/dev/mikoto2000/rei/subagent/SubAgentParentToolCatalog.java
M  src/main/java/dev/mikoto2000/rei/subagent/SubAgentRunner.java
M  src/main/java/dev/mikoto2000/rei/subagent/SubAgentTools.java
A  src/main/java/dev/mikoto2000/rei/toolcontract/DelegationAccess.java
M  src/main/java/dev/mikoto2000/rei/web/ResearchOperationsController.java
M  src/main/resources/META-INF/native-image/dev.mikoto2000/rei-picocli/reflect-config.json
M  src/main/resources/system-prompt.md
M  src/test/java/dev/mikoto2000/rei/core/configuration/AiConfigurationTest.java
M  src/test/java/dev/mikoto2000/rei/externalagent/AcceptanceEvaluationTest.java
R100  src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java  src/test/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java
R100  src/main/java/dev/mikoto2000/rei/externalagent/CodexExternalAgentExecutor.java  src/test/java/dev/mikoto2000/rei/externalagent/CodexExternalAgentExecutor.java
M  src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentCommandTest.java
R099  src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java  src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java
R100  src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentExecutor.java  src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentExecutor.java
R100  src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentReviewAdvisor.java  src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentReviewAdvisor.java
R099  src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentTools.java  src/test/java/dev/mikoto2000/rei/externalagent/ExternalAgentTools.java
R097  src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java  src/test/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java
R100  src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java  src/test/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java
A  src/test/java/dev/mikoto2000/rei/externalagent/LegacyAcceptance.java
M  src/test/java/dev/mikoto2000/rei/externalagent/MaterialReviewCommandTest.java
R100  src/main/java/dev/mikoto2000/rei/externalagent/RoutingExternalAgentExecutor.java  src/test/java/dev/mikoto2000/rei/externalagent/RoutingExternalAgentExecutor.java
M  src/test/java/dev/mikoto2000/rei/llm/LlmChatClientProviderTest.java
A  src/test/java/dev/mikoto2000/rei/storage/DirectCutoverTest.java
M  src/test/java/dev/mikoto2000/rei/subagent/DurableSubAgentConfigurationTest.java
M  src/test/java/dev/mikoto2000/rei/subagent/SubAgentCommandTest.java
M  src/test/java/dev/mikoto2000/rei/subagent/SubAgentIntegrationTest.java
M  src/test/java/dev/mikoto2000/rei/subagent/SubAgentManualCommandTest.java
M  src/test/java/dev/mikoto2000/rei/subagent/SubAgentParentToolCatalogTest.java
M  src/test/java/dev/mikoto2000/rei/subagent/delegation/DelegationShellIntegrationTest.java
M  src/test/java/dev/mikoto2000/rei/ui/shell/ContextCompletionTest.java
M  src/test/java/dev/mikoto2000/rei/web/ResearchOperationsControllerTest.java
M  src/test/java/dev/mikoto2000/rei/web/SubAgentControllerTest.java
M  terminal/cli/src/main/java/dev/mikoto2000/rei/cli/BackendClient.java
M  terminal/cli/src/main/java/dev/mikoto2000/rei/cli/CachedCatalog.java
M  terminal/cli/src/main/java/dev/mikoto2000/rei/cli/RemoteCommands.java
M  terminal/cli/src/main/java/dev/mikoto2000/rei/cli/TerminalClient.java
M  terminal/cli/src/test/java/dev/mikoto2000/rei/cli/RemoteCommandsTest.java
A  docs/agent-delegation-phase1/implementation-progress/phase-09-direct-verification.md
```
