# Phase 9-B　R118〜R122 の再現手順・検証・独立再レビュー

[変更理由、18件の判定表と適用限界](review-r118-r122.md) / [初回結果の原記録](phase-09-b-verification.md)

## 対象と履歴

開始時・最初の再検証前の origin/main は `638a542d0d5c1754071398ac3d85adc7be250ef7`。初回検証 `30a5508c8e705e90a926ce176051f84edafb1ee0`、初回独立確認 `64fcc2365e3495a3ecfdf95dc11f7789e7e10bbb`、提出 `7cca384deb017ff50b3d47092fe29ac9d4184e59` を含む14コミットをそのまま継承した。専用ブランチ `codex/agent-delegation-review-r118-r122`、専用 checkout `r118/rei`。初回再検証後に [#727](https://github.com/mikoto2000/rei/pull/727)（Windows CI 診断、DAG の期限再開と取消試験）が main に入った。更新後の `3f3770ae4a19850f4c8003be113b6e3f5ae7f21e` を通常マージし、追加7ファイルをそのまま保全した。最終再検証対象は **`b778f1a1ddc722a2e990fb3f43e788ac4c14f158`**。以後の差分は検証記録と文書に限定し、提出時に実装差分が空であることを照合する。S43 のまま。実際の統合コミットとマージ後の結果は PR と最終報告で識別する。

### 上流変更を取り込む前の履歴

`62ca597f50ad5eb8ba0afc67e72fd87b529e4de5` の Windows 11,123件（Skip 10）、WSL2 1,224件、CLI 230件、両 OS 各85件、全品質ゲートは成功。DAG 再開1.809秒。これらの[旧記録](https://github.com/mikoto2000/rei/blob/e5250a6415d82b91c837e50237a8fc789711781c/docs/agent-delegation-phase1/implementation-progress/review-r118-r122-verification.md)は統合前の結果として保全した。更新後に現行 classes と test-classes を新規コンパイルし、全16旧世代の固定出力を再検査した。資材の差分は test-classes のみ。旧記録を新 pin で照合すると終了1で拒否された。以下の結果は新しい batch に限定する。

## 資材と機械照合

| 対象 | SHA-256 |
|---|---|
| [実行前に固定した manifest](review-r118-r122/rehearsal-lock.json) | `2191720bb74656f06bbe073c990a86a084d74de23cf5d4167e6a24c6f0e8bb56` |
| WSL2 へ転送した一時 ZIP | `7bc24b3108613f9e735aae4e5af7dd3c4c9d752c1ffe0970a4f15d29738060d1` |
| [Windows の試験別結果](review-r118-r122/proof-Windows.json) | `194c738f33ac477ea975b65abeb6d8c7ba0f2b99a592d5077133ce349114eefb` |
| [WSL2 の試験別結果](review-r118-r122/proof-Linux.json) | `f5ae98e687f518ef470d950588e9fb4d36a6cb49a098a849a15b8579ea418694` |

[旧16構成](../../../scripts/rehearsal-versions.txt)は S28〜37、同じ S38 でも C2 と C3、S39〜42。[ビルド](../../../scripts/rehearsal-build.ps1)は空の target から各コミットの pom.xml、src/main、.mvn を git archive して行った。旧版の実装と現行の外部依存物、現行 test-classes と演習用クラスの組合せである。旧配布バイナリ全体、旧 JDK や旧ライブラリ一式の再現は保証しない。

[manifest](../../../scripts/rehearsal/manifest.py) は clean な検証版、旧 tar のコミットと digest、pom、コンパイル成功、生成版マーカー、19組の classes 等の出力（計69,718ファイルの相対名と SHA-256 を順序固定して集約）、スクリプト等32点、クラスパス順の325依存項目のファイル・版・SHA-256 を記録する。JVM の引数ファイルは実行ごとに生成する。依存物も含めて [WSL2 に転送](../../../scripts/rehearsal/linux.py)し、ZIP を照合後 Linux 側 /tmp 配下に新規展開した。JDK・Python・Git・SQLite は各 OS のものを使った。

- Windows 11 AMD64、JDK / javac 25、Python 3.12.10、SQLite 3.49.1、Git 2.55.0.windows.5。
- Ubuntu-24.04 x86_64、WSL2 6.18.58.1、JDK 25.0.5.1、Python 3.12.3、SQLite 3.45.1、Git 2.43.0。

[収集](../../../scripts/rehearsal/collect.py)は資材の事前・事後照合と子プロセスの終了0を要求する。各行には同じ版・manifest・batch・OS を付与し、[期待一覧](../../../scripts/rehearsal/contract.py)の ID、必須項目、成否、件数と完了 digest を検査する。例外、未完走や Skip を成功として保存しない。[集計](../../../scripts/rehearsal/compare.py)は重複・欠落・未知・異版・異資材を拒否し、OS 間で試験の内訳、台帳、既知小計、使用量不明、未確認外部、増分、拒否・復元・四判定を直接照合する。生成時のランダム値、OS 依存の容量と経過時間は同一性を求めない。これは信頼されたローカル実行者が別途保全した digest との突合であり、署名や第三者による配布物保証は提供しない。

## 再現手順

提出された記録だけを再照合する場合は、このリポジトリの提出ツリーで以下を実行する。合成 DB や実データ、旧クラスは不要。上表の結果ファイルの SHA-256 も個別に確認する。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$sha='b778f1a1ddc722a2e990fb3f43e788ac4c14f158'
$pin='2191720bb74656f06bbe073c990a86a084d74de23cf5d4167e6a24c6f0e8bb56'
$proof='docs/agent-delegation-phase1/implementation-progress/review-r118-r122'
Get-FileHash "$proof/*.json" -Algorithm SHA256
python -B scripts/rehearsal/compare.py $pin $sha $proof
```

再実行には SHA の履歴を持つ新しい専用 checkout を上記実装 SHA で用意し、ローカル Maven 依存物、JDK 25、Python 3.12、Git、WSL2 を使う。作業 DB や既存の設置は入力しない。各コマンドで異常終了した場合はその試行を保留し、別試行の結果を混用しない。初回と同じ全回帰・writer 試験コマンドは[初回検証手順](phase-09-b-verification.md#再現)を参照。実 CLI 用に無認証検査専用の固定配布物を用い、全体 verify のコンパイル終了を確認してからクラスを固定する。以下が今回の演習用コマンド。新たな実行では固有 batch と新しい pin を記録する。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:PYTHONUTF8=1
$sha=git rev-parse HEAD
.\mvnw.cmd -o -Pfull dependency:build-classpath '-Dmdep.outputFile=target/parent-cp.txt' '-DincludeScope=test' test-compile
./scripts/rehearsal-build.ps1
$pin=python -B scripts/rehearsal/manifest.py $sha
python -B scripts/rehearsal/collect.py $pin $sha
$zip=python -B scripts/rehearsal/linux.py bundle $pin $sha
wsl.exe -d Ubuntu-24.04 -- python3 -B scripts/rehearsal/linux.py linux $pin $sha $zip
python -B scripts/rehearsal/compare.py $pin $sha
```

## 再検証の内訳

両 OS で `MATCH`。各85件、成功85、失敗・エラー・Skip は各0。起点・種別の47構成は増減なし。追加した構成内の検査を独立試験件数に二重計上しない。

| 各 OS の試験 | 初回 | 今回 | 備考 |
|---|---:|---:|---|
| 18シナリオ | 47 | 47 | 製品再配送9構成、媒体喪失4構成、四判定47構成を内包 |
| coordinator 中断 | 16 | 16 | S40/S43 各7段と新規初期化各1段。終了73、進捗、残存・再起動拒否を照合 |
| 正規追加開示 | 2 | 2 | human は正13・負15、after-stop は正10・負13、各2操作、既知70 |
| 整合点 | 5 | 5 | 旧5件を全て維持 |
| 元所有元の受領・公開履歴 | 0 | 1 | S43 で同一 C の移送後に正規ガードを再検査 |
| 障害復元 | 0 | 6 | 証明なし、未記録停止、pending、系列喪失、欠損、正常対照と再遮断 |
| 投影・意味 | 0 | 2 | 余分な履歴・欠損と保護成果・提案・旧受領の矛盾を拒否 |
| 集計 | 0 | 6 | 欠落・重複・同数置換・混在・未完・資材変更を検出 |

実測は各1回、単位は ms。全47構成の最小〜最大を示す。旧取得・旧切り戻し、移行、最新取得・複製・検査・切り戻しの順で Windows は 562〜1297、562〜1172、765〜6047、594〜1110、578〜1016、47〜296、562〜1094。WSL2 は 366〜651、352〜551、595〜3557、402〜682、378〜573、21〜70、354〜580。複製と切り戻しはコピーまで、検査は復元直後の検証である。17 の S41/S42/S43 と18 の S40 で、作業コピー消失後に封印点の照合から隔離コピーの再検査までに要した時間は Windows 78/110/63/109、WSL2 32/33/29/31。停止・退避、診断や再配備は含めない。構成別の容量・時間は上記 JSON の各 REHEARSAL 行に記録した。

## 初回失敗と修正

- 整合点の追加試験で helper 準備前の引数ファイル欠落を修正。停止証明 API がない段階の失敗を確認した。元媒体のない新規監督を通常初期化した試験で FileNotFoundError となったため、失効した tip と、再起動して停止証明を持たない監督を分けて HOLD を確認した。
- 製品経路の追加前は完了印不足で失敗。現行世代だけの開発確認で S43 を本来の旧世代向け故障注入に使うと変更が起きないケースがあった。正式世代で故障注入を維持し、経路単体の確認と分けた。Dot の保存文書不正は StorageDatabase が例外を包むため外側と原因を照合した。
- 投影検査の追加前は引数不足、異種の移行記録を混ぜた対照ではソートの型エラーが発生。多重集合の比較で異常を検出するよう修正。集計試験は契約実装前に import 失敗、実装後に全6件が成功。異なる SHA を指定した compare の実プロセスも終了1を確認した。

## 全体回帰・自己点検

| 検査 | 総数 | 成功 | 失敗 | エラー | Skip |
|---|---:|---:|---:|---:|---:|
| Windows Backend | 11,123 | 11,113 | 0 | 0 | 10 |
| WSL2 Linux x64 関連選択 | 1,224 | 1,224 | 0 | 0 | 0 |
| 軽量 CLI と端末 | 230 | 230 | 0 | 0 | 0 |
| 9-A InventoryTest（Windows 内数） | 29 | 29 | 0 | 0 | 0 |

- Windows の全1,568 XML を3分割定義に割り当てて check-test-partition.ps1 で A 4,156、B 6,556、C 411、計11,123、重複・漏れなしを確認。ローカルで起動可能な App Server / Copilot 用の3件は実行し、既定 Skip の残り10件を照合した。GitHub の実シャード実行は PR とマージ後に別確認する。CLI は224+6。WSL2 は127コンテナ、aborted 0。Windows と WSL2 の監査行は review 121、implementation 2、revision 1、handoff 1 の多重集合が一致。
- 既存6 Backend、Goal・DAG・予定・Dot、旧・固定レビュー、旧・隔離実装、追加開示、SQLite 移行・復元を含む。Windows の内数は DelegationShellIntegrationTest 242、PlanShellExecutionTest 353、GrantBookTest 67、StorageMigrationCoordinatorTest 27、ImplementationWorkflowTest 47、SubAgentDagServiceTest 10。前回 CI の timeoutCanResumeRemainingChildrenWithoutResettingOriginalBudget は今回 Windows で1.429秒、成功。以前の UNKNOWN の原因は未確定で [#699](https://github.com/mikoto2000/rei/issues/699)・[#703](https://github.com/mikoto2000/rei/issues/703) に引き継ぐ。
- 別実行の inventory-generations、grant-writers 43 --adjacent、schedule-writers と dot-writers（通常・--adjacent）で旧起点と現行、隣接遷移、維持接続と再起動、未登録 DML の拒否を確認した。定期実行の gateway は0。回帰件数には加算しない。
- Backend 全体 Maven package / verify 成功（1時間36分）。ArchUnit 1、Architecture Guard 5、Spotless 3,668ファイル変更不要（統合後は変更1件を再検査、既検査3,667件をキャッシュ照合）。Checkstyle 0、SpotBugs 0、CI 静的解析ゲートと各 gate・partition・性能報告の異常系対照が成功。Native は DelegationNative の静的照合のみ（main 292、test 16、commands 39、fields 86、records 15）。実バイナリと強制隔離の確認は含まない。#727 の .github/ci/test-full-test.ps1 も実行し、異常終了・診断失敗・並行動作など16件成功。DAG のモデル購読後の割り込みと再開、実時間の期限検査を維持した。
- 事前点検で無効時 CLI の検査、合成予定の再 claim と提案・先行版 digest の限界を確認し、[証拠の読み方](review-r118-r122.md)に反映した。製品側への修正、試験の削減、新規 Skip、閾値の変更はない。実環境の経路有効化、外部推論、本番移行は実施していない。関連 Issue の close は行わない。

## コミットと変更ファイル

着手時 main から最終記録の確定前までを示す。#727 の2コミットとマージは上流の変更に当たり、PR 差分からは除かれる。記録そのものの確定コミットとその後の文書追記を含む全履歴は、専用ブランチで `git log --reverse --oneline 638a542d..HEAD`、提出時の実装一致は `git diff --exit-code b778f1a1ddc722a2e990fb3f43e788ac4c14f158 HEAD -- . ':(exclude)docs/**'` で確認できる。明細は提出報告にも添える。

```text
3205233b8 Phase 9-B: pin historical writers and characterize isolated S/C/M startup
a6b7b14a8 Back up quiescent synthetic installations and verify independent restoration points
7b3ff5f49 Exercise adjacent grant, schedule and Dot writer transitions
86237508c Require a pinned source image and reject lost authority before restore
a8b29a226 Seed historical ledgers and exercise restored owners, grants and receipt fences
e67065f88 Rehearse cross-store faults, protected disclosure and interrupted Git publication
00aa356fa Compare eighteen scenarios and crash boundaries on Windows and Linux
db8c9b0d9 Reacquire coordinator and database exclusion at restore time
1b3c68dd8 Test absent payer evidence, reserved capacity and unresolved grant ownership
9cfd002e3 Verify individual business commits, historical evaluation and publication chains across rollback
30a5508c8 Check completeness and cross-platform ledger evidence for every rehearsal
7005bbc86 Preserve bounded Windows regression diagnostics for issue 703
b88b45041 Record generation-specific rehearsal results, boundaries and prerequisites for later routing
64fcc2365 Document final Windows, WSL2, CLI and static checks with reproduction steps
7cca384de Record independent Phase 9-B GO and remaining deployment holds
c4f2e455c Isolate Windows regression diagnostics from process supervision
7fc575d8c R119: 合成作業コピー喪失時は停止証明と独立した最新点を必須にする
65c0bac20 R118: 復元像で再配送を拒否し元設置の受領・公開証跡を再照合する
27194fb71 R120: 移行時の追加投影を限定し、業務証拠と保存・復元・実行可否を分離する
62ca597f5 R121: 両 OS のクラス・依存物を固定し、全試験の個別結果と終了状態を突合する
e7bdd8d21 R118〜R122 の判定境界、復元条件、両 OS の照合用資材を記録する
3f3770ae4 Merge pull request #727 from mikoto2000/codex/issue-703-windows-regression-diagnostics
e5250a641 全体回帰・監査・品質ゲートと前回 DAG 失敗の引き継ぎを記録する
b778f1a1d Merge origin/main #727 Windows CI diagnostics and DAG tests into Phase 9-B
```

上流の7ファイルを含む変更は以下の全56ファイル。確認用 JSON 3点を含む。試験用 DB、生ログ、実行体、旧クラスは含まない。

```text
.github/ci/WindowsRegressionDiagnostics.cs
.github/ci/WindowsRegressionJob.cs
.github/ci/full-test.ps1
.github/ci/test-full-test.ps1
.github/workflows/java.yml
docs/agent-delegation-phase1/implementation-progress/README.md
docs/agent-delegation-phase1/implementation-progress/phase-09-b-scenarios.md
docs/agent-delegation-phase1/implementation-progress/phase-09-b-verification.md
docs/agent-delegation-phase1/implementation-progress/phase-09-b.md
docs/agent-delegation-phase1/implementation-progress/review-r118-r122-verification.md
docs/agent-delegation-phase1/implementation-progress/review-r118-r122.md
docs/agent-delegation-phase1/implementation-progress/review-r118-r122/proof-Linux.json
docs/agent-delegation-phase1/implementation-progress/review-r118-r122/proof-Windows.json
docs/agent-delegation-phase1/implementation-progress/review-r118-r122/rehearsal-lock.json
docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09-b.md
docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09-c.md
docs/agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md
docs/agent-delegation-phase1/phase1-f/implementation-roadmap.md
docs/agent-delegation-phase1/phase1-f/phase-09-roadmap.md
docs/windows-regression-timeouts.md
scripts/dot-writers.py
scripts/grant-writers.py
scripts/rehearsal-build.ps1
scripts/rehearsal-versions.txt
scripts/rehearsal/CurrentChecks.java
scripts/rehearsal/DisclosurePeer.java
scripts/rehearsal/DotCheck.java
scripts/rehearsal/DueSeed.java
scripts/rehearsal/HistoryProbe.java
scripts/rehearsal/InventoryPeer.java
scripts/rehearsal/OwnerCheck.java
scripts/rehearsal/RestoredChecks.java
scripts/rehearsal/ReviewSeed.java
scripts/rehearsal/StoragePeer.java
scripts/rehearsal/boundaries.py
scripts/rehearsal/business.py
scripts/rehearsal/collect.py
scripts/rehearsal/compare.py
scripts/rehearsal/contract.py
scripts/rehearsal/custody.py
scripts/rehearsal/disclosure.py
scripts/rehearsal/evidence.py
scripts/rehearsal/fixtures.py
scripts/rehearsal/linux.py
scripts/rehearsal/manifest.py
scripts/rehearsal/peer.py
scripts/rehearsal/projections.py
scripts/rehearsal/publication.py
scripts/rehearsal/run.py
scripts/rehearsal/test_custody.py
scripts/rehearsal/test_evidence.py
scripts/rehearsal/test_history.py
scripts/rehearsal/test_loss.py
scripts/rehearsal/test_manifest.py
scripts/schedule-writers.py
src/test/java/dev/mikoto2000/rei/subagent/SubAgentDagServiceTest.java
```

## 独立再レビュー

**GO。対応必須の残件なし。** 実装に参加していない独立担当 review118 が事前確認と最終再審査を担当した。対象は最終検証版 `b778f1a1ddc722a2e990fb3f43e788ac4c14f158` と、上のコミット一覧に続く検証記録確定コミット `6112c3c574367440bed6203625f298a379521f82`。この節を含む最終追記コミットは PR の head で識別する。最新 main からの PR は49ファイルで、着手時からの累積56ファイルのうち上流の7ファイルを除く。

| 依頼 §13 | 独立確認の対象・判定根拠 | 判定 |
|---|---|---|
| 1 製品経路 | 受付・履歴・親・発火・Dot の製品実装、別配置拒否、元設置の対照、無効時 CLI の限界 | GO |
| 2 障害復元 | clone と withdraw / recover の停止・最新性・証明の違い、4構成と単体対照 | GO |
| 3 意味 | 追加投影・指摘・評価・提案・受領証拠、四判定の全実測行 | GO |
| 4 資材 | ローカル69,718ファイル、32スクリプト等、325依存物、ZIP 70,092項目、関連回帰の移送6,709ファイル | GO |
| 5 集計 | compare を再実行、両 OS の全結果・終了を再集計、混在等510変形を拒否 | GO |
| 6 R122 | GitHub で #728 の登録・範囲・#716 と #722 との分担を確認 | GO |
| 7 旧世代 | 全16の archive commit、旧 coordinator ソース・世代値、compiled.txt とビルド成功 | GO |
| 8 正式18件 | 正本と両 OS の47構成、中断16、製品2、単体20および時間表 | GO |
| 9 保全 | S/C/M 全行と独立証跡、内容と診断の比較、追加行の制約 | GO |
| 10 既存判断 | R33 の旧所有、R62 の範囲、R70 の lineage・予約・原資拘束 | GO |
| 11 既存拘束 | 未確認外部・既知小計・不明、停止・承認・失効の保全 | GO |
| 12 Git | 合成 claim と中断、参照・履歴・公開印、製品証跡との区別 | GO |
| 13 再配送 | 追加操作・消費・判断の増分なし、受領条件・保存層の区別 | GO |
| 14 保留 | 旧点、閉鎖不明、監督・独立点喪失時に復元や実行へ進めない | GO |
| 15 非回帰 | Phase 8、9-A、既存経路、旧 writer と監査125行 | GO |
| 16 全体品質 | Windows 全 XML、3分割の割当・内容、CLI XML、Linux 集計、静的解析 XML・各ゲート | GO |
| 17 引き継ぎ | 9-C は条件の記録まで。長期検証は #716・#722・#728 に残す | GO |
| 18 実環境 | NOT READY、撤去 HOLD、処分別承認を維持 | GO |
| 19 main | GitHub と origin/main の 3f3770ae4、両承認系列と #727 の継承 | GO |
| 20 版一致 | 実装検証後は文書・証拠のみ、初回からの累積変更一覧、11文書212リンク・見出し25件 | GO |

独立担当が検証スクリプトを読み、集計試験のうちファイル生成を伴わない5件を再実行した。保存済みの各 OS の85行それぞれに欠落・同数重複・上流統合前の行の混入を個別に与え、件数と digest を再計算しても全て拒否された。全回帰や DB 復元の二重実行はしていない。業務根拠や移行条件は実装・文書と検査結果の照合であり、実環境、将来の性能、CI の成功を先取りする判定ではない。正式完了には PR と統合後の CI 成功、マージツリーの一致が必要。
