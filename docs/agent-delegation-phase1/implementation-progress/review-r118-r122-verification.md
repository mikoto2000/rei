# Phase 9-B　R118〜R122 の再現手順・検証・独立再レビュー

[変更理由、18件の判定表と適用限界](review-r118-r122.md) / [初回結果の原記録](phase-09-b-verification.md)

## 対象と履歴

開始・再検証前の origin/main は `638a542d0d5c1754071398ac3d85adc7be250ef7`。初回検証 `30a5508c8e705e90a926ce176051f84edafb1ee0`、初回独立確認 `64fcc2365e3495a3ecfdf95dc11f7789e7e10bbb`、提出 `7cca384deb017ff50b3d47092fe29ac9d4184e59` を含む14コミットをそのまま継承した。専用ブランチ `codex/agent-delegation-review-r118-r122`、専用 checkout `r118/rei`。再検証対象は **`62ca597f50ad5eb8ba0afc67e72fd87b529e4de5`**。以後の差分は検証記録と文書に限定し、提出時に実装差分が空であることを照合する。S43 のまま。実際の統合コミットとマージ後の結果は PR と最終報告で識別する。

## 資材と機械照合

| 対象 | SHA-256 |
|---|---|
| [実行前に固定した manifest](review-r118-r122/rehearsal-lock.json) | `91bfb0ac4b3455eda8267d8b88e3b67b47521ac7da07de3bb75848abbf92c856` |
| WSL2 へ転送した一時 ZIP | `c128a644b739dd8f33e46eacc21115ad2a27eb401daf7042dbc5bcd514c2a32c` |
| [Windows の試験別結果](review-r118-r122/proof-Windows.json) | `7faa95bb06355ced7e68dcd6bae3c08f4c81e52c88abdc7ce19ad98a7ee97787` |
| [WSL2 の試験別結果](review-r118-r122/proof-Linux.json) | `28e45a3436a91e2ada06de0d4955bcceffb97b2b2788ea71551fe33d1e1b5512` |

[旧16構成](../../../scripts/rehearsal-versions.txt)は S28〜37、同じ S38 でも C2 と C3、S39〜42。[ビルド](../../../scripts/rehearsal-build.ps1)は空の target から各コミットの pom.xml、src/main、.mvn を git archive して行った。旧版の実装と現行の外部依存物、現行 test-classes と演習用クラスの組合せである。旧配布バイナリ全体、旧 JDK や旧ライブラリ一式の再現は保証しない。

[manifest](../../../scripts/rehearsal/manifest.py) は clean な検証版、旧 tar のコミットと digest、pom、コンパイル成功、生成版マーカー、19組の classes 等の出力（計69,718ファイルの相対名と SHA-256 を順序固定して集約）、スクリプト等32点、クラスパス順の325依存項目のファイル・版・SHA-256 を記録する。JVM の引数ファイルは実行ごとに生成する。依存物も含めて [WSL2 に転送](../../../scripts/rehearsal/linux.py)し、ZIP を照合後 Linux 側 /tmp 配下に新規展開した。JDK・Python・Git・SQLite は各 OS のものを使った。

- Windows 11 AMD64、JDK / javac 25、Python 3.12.10、SQLite 3.49.1、Git 2.55.0.windows.5。
- Ubuntu-24.04 x86_64、WSL2 6.18.58.1、JDK 25.0.5.1、Python 3.12.3、SQLite 3.45.1、Git 2.43.0。

[収集](../../../scripts/rehearsal/collect.py)は資材の事前・事後照合と子プロセスの終了0を要求する。各行には同じ版・manifest・batch・OS を付与し、[期待一覧](../../../scripts/rehearsal/contract.py)の ID、必須項目、成否、件数と完了 digest を検査する。例外、未完走や Skip を成功として保存しない。[集計](../../../scripts/rehearsal/compare.py)は重複・欠落・未知・異版・異資材を拒否し、OS 間で試験の内訳、台帳、既知小計、使用量不明、未確認外部、増分、拒否・復元・四判定を直接照合する。生成時のランダム値、OS 依存の容量と経過時間は同一性を求めない。これは信頼されたローカル実行者が別途保全した digest との突合であり、署名や第三者による配布物保証は提供しない。

## 再現手順

提出された記録だけを再照合する場合は、このリポジトリの提出ツリーで以下を実行する。合成 DB や実データ、旧クラスは不要。上表の結果ファイルの SHA-256 も個別に確認する。

```powershell
$env:JAVA_HOME='C:\Java\jdk-25'
$sha='62ca597f50ad5eb8ba0afc67e72fd87b529e4de5'
$pin='91bfb0ac4b3455eda8267d8b88e3b67b47521ac7da07de3bb75848abbf92c856'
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

実測は各1回、単位は ms。全47構成の最小〜最大を示す。旧取得・旧切り戻し、移行、最新取得・複製・検査・切り戻しの順で Windows は 578〜1844、563〜1968、1000〜11625、640〜2375、610〜2015、62〜593、578〜1812。WSL2 は 390〜942、363〜909、965〜5373、431〜931、364〜852、24〜97、369〜1022。複製と切り戻しはコピーまで、検査は復元直後の検証である。17 の S41/S42/S43 と18 の S40 で、作業コピー消失後に封印点の照合から隔離コピーの再検査までに要した時間は Windows 93/110/140/172、WSL2 34/46/39/50。停止・退避、診断や再配備は含めない。構成別の容量・時間は上記 JSON の各 REHEARSAL 行に記録した。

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
- 既存6 Backend、Goal・DAG・予定・Dot、旧・固定レビュー、旧・隔離実装、追加開示、SQLite 移行・復元を含む。Windows の内数は DelegationShellIntegrationTest 242、PlanShellExecutionTest 353、GrantBookTest 67、StorageMigrationCoordinatorTest 27、ImplementationWorkflowTest 47、SubAgentDagServiceTest 10。前回 CI の timeoutCanResumeRemainingChildrenWithoutResettingOriginalBudget は今回 Windows で1.809秒、成功。以前の UNKNOWN の原因は未確定で [#699](https://github.com/mikoto2000/rei/issues/699)・[#703](https://github.com/mikoto2000/rei/issues/703) に引き継ぐ。
- 別実行の inventory-generations、grant-writers 43 --adjacent、schedule-writers と dot-writers（通常・--adjacent）で旧起点と現行、隣接遷移、維持接続と再起動、未登録 DML の拒否を確認した。定期実行の gateway は0。回帰件数には加算しない。
- Backend 全体 Maven package / verify 成功（1時間35分）。ArchUnit 1、Architecture Guard 5、Spotless 3,668ファイル変更不要。Checkstyle 0、SpotBugs 0、CI 静的解析ゲートと各 gate・partition・性能報告の異常系対照が成功。Native は DelegationNative の静的照合のみ（main 292、test 16、commands 39、fields 86、records 15）。実バイナリと強制隔離の確認は含まない。
- 事前点検で無効時 CLI の検査、合成予定の再 claim と提案・先行版 digest の限界を確認し、[証拠の読み方](review-r118-r122.md)に反映した。製品側への修正、試験の削減、新規 Skip、閾値の変更はない。実環境の経路有効化、外部推論、本番移行は実施していない。関連 Issue の close は行わない。
