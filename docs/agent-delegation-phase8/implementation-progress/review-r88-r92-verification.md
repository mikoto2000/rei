# R88〜R92 検証記録

[判断と状態対応表](review-r88-r92.md)・[初回検証](phase-08-c4-verification.md)

## 基準と再現

開始時と最終検証前の origin/main は b870b673c08601cb9566078e68a388137f9c6cd9。Phase 8-C4 の 4e195e594f2b1f51a93d07d84fb3dd0ba0a38061 は同じ main を祖先とし、ローカルと origin が一致。初回検証 e09cf1f31857ada1df1b9810c914ff271441e912 の後は文書だけ。専用ブランチ codex/agent-delegation-review-r88-r92、Worktree は C:/Users/mikoto/.codex/worktrees/review-r88-r92/rei。

最終実装 SHA は 061ed514c80693bd6121a410159852aa20a8f69b。[再現コマンド](phase-08-c4-verification.md#再現手順) の旧 JVM 生成、JDK 25、固定した Windows Codex / Copilot、Maven profile、CLI、静的ゲート、writer、Native 設定と WSL2 の手順を再利用する。今回は vc3、vc2、v37、v36 と実行体を初回の検証用領域から複製した。専用 target の classes、test-classes、surefire-reports を退避して再コンパイル。旧版との比較は次の通り。

~~~powershell
.\mvnw.cmd -Pfull '-Dtest=DelegationShellIntegrationTest#dot*,PlanShellExecutionTest#dot*+goalAndDotShareTheLastSlot,Dot*Test,PackageArchitectureTest' test
git diff --check b870b673c08601cb9566078e68a388137f9c6cd9 HEAD
git diff --exit-code 061ed514c80693bd6121a410159852aa20a8f69b HEAD -- . ':(exclude)docs/**'
git log --reverse --oneline b870b673c08601cb9566078e68a388137f9c6cd9..HEAD
git diff --name-status b870b673c08601cb9566078e68a388137f9c6cd9 HEAD
~~~

## 反例と TDD

追加は DelegationShellIntegrationTest → DotJobFixture の実経路 68 件。実 SQLite、同一設置の別 Connection、制御 clock、キューと Future を使用。プローブは保存前後の失敗・応答消失を注入する。旧版では未実装の注入点まで到達しない場合も Red に含む。既存の停止競合、loopback、直接 SQL の rollback・内容変更も別途照合した。

| 検査 | 追加 | 修正前の失敗 / エラー | 直接確認したこと |
|---|---:|---:|---|
| dotAdmission | 7 | 7 / 0 | POLL 一枠を別接続が確保、満枠・期限・rollback・独立保存後の障害・応答消失。未発行側は root、子受付、提出、モデル呼出し各 0。確定済みの場合のみ checkpoint 1 |
| dotResumeProof | 19 | 13 / 0 | ADMITTED 先行、同数の内容差、別 run、履歴・両 checkpoint、復元、取消、重複、応答消失、入場競合。正常は予約・キュー・READ_ONLY 入場各 1、矛盾時の追加入場 0 |
| dotHumanEvidence | 14 | 7 / 4 | 2 回の部分検証と肯定で 3 版・採用 1・通知 1。過去の部分検証の再提示で 2 版のまま。終端再提示で検証 1・親通知 1。通知失敗・否定復元・別証跡・権限失効・停止 |
| dotOpening | 19 | 9 / 3 | S / C 保存点、owner・request、permit、WAITING・公開・checkpoint、別 Session と再起動。元 request・member・CREATE 各 1、本人停止 1、権限不明時の停止 0、子起動 0 |
| dotContinuity | 6 | 5 / 0 | 取消直後の片側復元、依存の終了・理由・版、Session 交代、head 不一致。確認失敗時の新規検証・再開を拒否 |
| dotBoundary | 3 | 3 / 0 | 依存取消後の起動 0、予定時刻を変えた配送の投入 0、停止後は ADMITTED を保全し入場 0 |

初回の増分 javac は基準版 testCompile の完了前で参照先が未生成だったため、完了後に再実行。基準試験 19 件成功。R89 の最初の修正後、afterEntry で意図的に STARTED に戻した行を末尾で ADMITTED と期待していた。復元状態を保持したことを検査して 19 件成功。事前の既存関連回帰 109 件成功。SpotBugs の EI_EXPOSE_REP2 は checkpoint repository 自体の保持を版照合関数のみに変更し、再解析で Checkstyle・SpotBugs ともに 0 件。既存の除外条件・閾値・Skip は変更していない。
