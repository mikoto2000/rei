# Issue #762 CI 5分目標の調査記録

2026-12-28 JST 時点で **CI 5分は未達**。通常の Windows 回帰は #796 で統合した A/B/C の逐次3分割を維持し、速度改善は保留する。基準は main `542d02c515d0cea1ab79f81de1308c72dc319910`、tree `61b15c830dad7ff6f688561b79f643d70a3753d9`。Issue は open のまま扱う。[Issue #762](https://github.com/mikoto2000/rei/issues/762) · [基準のmain](https://github.com/mikoto2000/rei/commit/542d02c515d0cea1ab79f81de1308c72dc319910)

以下の Java E2E は各試行の作成から Java 集約ジョブの終了まで。Windows runner 分は Windows 各ジョブの稼働秒の合計を60で割った値。全件照合では、パラメーター付きテストを含む ID、結果、skip 理由、Architecture 成果物を比較した。

## Windows 3分割と9分割

手動パイロットで同一 SHA `f9177d57446ece0416d953639772915b9ec8e708` を各1回実行した。両方の集約が成功し、全11,362 IDの結果、skip 13件の理由、Architecture 12点の正規化内容が一致した。Windows の観測上の runner image、JDK、MavenとWrapperのキャッシュ条件は同じだった。[3分割の実行](https://github.com/mikoto2000/rei/actions/runs/52091344827/attempts/1) · [9分割の実行](https://github.com/mikoto2000/rei/actions/runs/52094167190/attempts/1)

| 実測 | 3分割 | 9分割 |
| --- | ---: | ---: |
| Java E2E | 20分48秒 | 9分09秒 |
| 最長Windowsジョブ | 20分12秒 | 8分25秒 |
| Windows runner分 | 49.45 | 64.67 |

この1組では9分割で11分39秒短縮し、Windowsの総占有は約15.22 runner分増えた。この結果で確認できるのはこの2実行の差までで、5分には届かなかった。通常CIは3分割を継続した。[手動パイロットの登録 PR #793](https://github.com/mikoto2000/rei/pull/793)

## A/C の同一runner内並列化

#795 では、同じ Windows runner で、共有ビルド出力を使って最長クラスと残りを別JVMで実行する経路を追加した。既定はオフ。同一 SHA `c594c18cab4d84d32cf9073bb328a013e53af114` で、通常の逐次実行と、A/Cだけに並列化を適用した再実行を各1回行った。[PR #795](https://github.com/mikoto2000/rei/pull/795) · [逐次 attempt 1](https://github.com/mikoto2000/rei/actions/runs/52134387738/attempts/1) · [並列 attempt 2](https://github.com/mikoto2000/rei/actions/runs/52134387738/attempts/2)

並列版で、Cは16分49秒から14分02秒となり、488 IDとskip 0が逐次版と一致した。逐次のままのBも20分59秒から19分39秒へ変動し、6,678 IDの結果とskip 11件の理由が一致した。Architecture 12点も一致した。Aではワーカー終了後に残存子プロセスを検出して所有Jobを停止した。残存の起動元は公開ログから特定できず、AのXMLは発行されなかった。既存の集約ゲートは失敗したため、全件の一致と全体の短縮効果は判定できない。実験変数は終了後に元の未作成状態へ戻した。[Windows Aの失敗](https://github.com/mikoto2000/rei/actions/runs/52134387738/job/161220891441) · [Windows Cの成功](https://github.com/mikoto2000/rei/actions/runs/52134387738/job/161220891672) · [集約ゲート](https://github.com/mikoto2000/rei/actions/runs/52134387738/job/161228667177)

## 逐次3分割の再配分

#796 では `WindowsShellExecutionTest` と `ResponsesReplayContractTest` の全173 IDをBからAに移した。通常CIはマージ前後とも9件成功。A 4,369・B 6,505・C 488 IDとなり、全11,362 IDの結果、既定skip 13件の理由、Architecture 3 suiteと12点が一致した。全件の照合指紋は `75ad380233649a7955456a990b467b4545598bdc5eba04077403d4cc5de8d327`。[PR #796](https://github.com/mikoto2000/rei/pull/796) · [新配分PR](https://github.com/mikoto2000/rei/actions/runs/52155269089/attempts/1) · [新配分main](https://github.com/mikoto2000/rei/actions/runs/52158333233/attempts/1)

| 実測 | 旧配分main | 新配分PR | 新配分main |
| --- | ---: | ---: | ---: |
| Windows A | 12分43秒 | 20分22秒 | 23分00秒 |
| Windows B | 20分59秒 | 14分31秒 | 18分51秒 |
| Windows C | 16分49秒 | 18分20秒 | 20分05秒 |
| Java E2E | 21分20秒 | 20分43秒 | 23分26秒 |
| Windows runner分 | 50.52 | 53.22 | 61.93 |

約17分17秒という設計試算では、旧配分mainのBで観測した2クラスの243.343 suite秒だけをAへ移し、開始差と他工程の時間を据え置いた。新配分ではPRとmainの両方でAが最長となった。Cは割当が同じで、旧配分mainから新配分mainまでにジョブが3分16秒変動した。観測したWindows image、JDK、キャッシュは一致したが、実行順、個別runner、負荷は固定していない。mainの2分06秒増を再配分の因果効果と判断するには証拠が足りない。[旧配分main](https://github.com/mikoto2000/rei/actions/runs/52134387738/attempts/1) · [新配分main](https://github.com/mikoto2000/rei/actions/runs/52158333233/attempts/1)

## 5分までの差

| 新配分mainの実測 | ジョブ秒 | `Full regression` 秒 | XMLのsuite秒の和 |
| --- | ---: | ---: | ---: |
| A | 1,380 | 1,347 | 1,222.966 |
| B | 1,131 | 1,099 | 974.026 |
| C | 1,205 | 1,174 | 1,071.994 |

現在のsuite時間を固定して3レーンに完全に均等配分すると、合計3,268.986秒から得られる試算は、固定費と集約を除いた段階で約18分10秒。固定費と集約を0と仮定しても、現行の逐次3分割で5分に収めるにはsuite時間の合計を約72.5%減らす必要がある。公開ログだけでは、コンパイル、Maven/Surefireの起動、ログ出力などに残りの時間を個別に配分できない。[Aの実行](https://github.com/mikoto2000/rei/actions/runs/52158333233/job/161285110904) · [Bの実行](https://github.com/mikoto2000/rei/actions/runs/52158333233/job/161285111030) · [Cの実行](https://github.com/mikoto2000/rei/actions/runs/52158333233/job/161285110982)

最新のAでは `DelegationShellIntegrationTest` の242 IDが517.479 suite秒、Cでは `PlanShellExecutionTest` の430 IDが832.247 suite秒だった。最新のClient Rustジョブも303秒を要しており、全CIの5分を評価するにはその所要時間も確認が必要になる。[通常 Java CI](https://github.com/mikoto2000/rei/actions/runs/52158333233) · [Client Rustジョブ](https://github.com/mikoto2000/rei/actions/runs/52158333227/job/161285110797)

## 再開条件

1. A/Cの長時間テストについて、実行・初期化・待機のどこを短縮できるかを既存証跡で絞る。実シェルと子JVM、ケース独立性、承認・停止・拒否、実receipt、独立した証跡を維持した改善候補と、検証枠がそろった時点で再開を検討する。
2. レーン内並列化を再検討する場合は、Aで残存した子プロセスの所属と発生条件を特定する。正常終了・取消・残存を区別し、実行が所有するツリーだけを回収できることを限定試験で検証する。
3. 採否は、同じSHAと比較可能な標準runner条件での逐次対照と候補の結果で判断する。全11,362 IDの結果、skip 13件の理由、Architecture 12点、既存9チェック、所有子プロセスの退出を確認する。最長Windowsジョブ、Java集約を含む経過、runner占有を記録し、変動を超える短縮が最長経路で確認できた場合に採用を再検討する。

## 通常Java CIの9分割

通常の `Java regression` はWindows A〜Iの9ジョブで実行する。従来のA/B/C、POSIX、集約 `test` は同じ名前で残る。各Windowsジョブは従来どおり `-Pfull` で逐次実行する。Architectureの3 suiteと12成果物はAが担当する。

初期配分は `4717c97a` の[通常3分割の成功実行](https://github.com/mikoto2000/rei/actions/runs/52417998305/attempts/1)を基にした。保存済みXMLの全11,470 IDと既定skip 13件を再配分した結果を示す。CIでの実時間は通常PRで確認する。

| Windows | ID | skip |
| --- | ---: | ---: |
| A | 1,320 | 2 |
| B | 1,204 | 2 |
| C | 1,344 | 1 |
| D | 1,203 | 0 |
| E | 1,488 | 2 |
| F | 1,126 | 0 |
| G | 1,198 | 2 |
| H | 1,309 | 1 |
| I | 1,278 | 3 |

`java-regression-ownership.json` がB以外の所有先を定める。BはSurefireの既定選択から他レーンの所有分を除いた補集合なので、通常の新規クラスと、メソッド単位で割り当てる2クラスの新規メソッドはBに入る。既存クラスやメソッドのパラメーター追加は同じ所有先で実行される。一括指定のクラスに含まれる `@Nested` テストも同じレーンが担当し、そのクラス名で個別IDを照合する。

集約 `test` はWindows全レーンとPOSIXの成功を確認し、サニタイズXMLをrun・checkout SHA・attempt・レーン・ファイル指紋と照合する。部分再試行では[GitHubのattempt別ジョブ一覧](https://docs.github.com/en/rest/actions/workflow-jobs#list-jobs-for-a-workflow-run-attempt)から各レーンの直近の成功attemptを照合し、そのAのArchitectureを確認する。同じrunで再実行されていない成功レーンは再利用できる。最新ジョブが失敗・取消の場合や、成果物が欠落した場合は集約が失敗する。

網羅性は、所有表から独立した追跡Javaソースの構文解析と、既知の完全なXML IDの台帳 `java-regression-baseline.json` で確認する。構文解析は通常のJUnit・jqwik宣言を数える。動的テストやパラメーターの実行回数と完全なIDはXMLで確認する。意図したテストの改名・削除は、その変更と同じPRで台帳を更新する。意図したskipの変更は `config/test-expected-skips.json` の理由も更新する。

以前の同一SHAの手動比較1組では、Javaの経過が20分48秒から9分09秒、Windows runner占有が49.45分から64.67分（約31%増）だった。当時は11,362 IDで、占有時間は課金額と別の指標。通常PRでは全ID・結果・skip理由とArchitectureの正規化済み12点を確認し、queue、最長Windowsジョブ、集約を含む経過、標準runnerの占有、Rustを含む最終チェックまでの時間を記録する。全CIの5分達成は未確認。[手動3分割](https://github.com/mikoto2000/rei/actions/runs/52091344827/attempts/1) · [手動9分割](https://github.com/mikoto2000/rei/actions/runs/52094167190/attempts/1) · [Issue #762](https://github.com/mikoto2000/rei/issues/762)
