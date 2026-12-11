# Phase 5 の検証と自己レビュー

判定は **PARTIAL**。現行の SQLite 台帳、認可済み単一 Plan HTTP 操作と SPI の接続は Fixture で検証した。製品入口を構成するための共有予算・既存承認の準備 receipt、旧新入口の発行所有、保護 Snapshot 保存と多段操作、照合と運用操作は未完成のため、製品の新経路は無効として扱う。実アカウントによる外部推論や本番 DB の移行は行っていない。

## 検証対象

- 作業開始時、最終検証前、提出前の `origin/main` は `ee4020ac10269042baa1a4140d040222a8692321`。
- Phase 2〜4 の承認済み成果は `588b348b7e23ded07c532ac8ee8bff5452ac3942`。両方を含む統合起点は `7fcdf5d57148dc318ffb6d1a5e1cbf27e8845e48`。
- 最終検証対象の実装コミットは `80ff66d6468b7b6dc60bb45f1bafc86c9ecf3607`。検証後は文書のみを変更した。
- 専用ブランチは `codex/agent-delegation-phase5`。元の `main` は `ee4020ac1` のまま。統合起点から通常の `checkpoint` 実装パッケージへの差分は空。検証中に追加の main 更新は取得されなかった。

## 再現コマンド

Windows と OpenJDK 25。Maven キャッシュを指定してオフライン、全体回帰は `live` を除外した。全体テストに失敗があっても JAR と品質ゲートの結果まで取得するため、当該コマンドに `maven.test.failure.ignore` を指定した。

```powershell
.mvnw.cmd -o '-Pintegration,quality' verify '-Dmaven.repo.local=F:/project/rei/.m2/repository' '-Dmaven.test.failure.ignore=true' '-Dmaven.test.redirectTestOutputToFile=true'
.mvnw.cmd -o -f terminal/pom.xml '-Dmaven.repo.local=F:/project/rei/.m2/repository' test
.mvnw.cmd -o -Pfull '-Dmaven.repo.local=F:/project/rei/.m2/repository' '-Dtest=SqliteDelegationLedgerTest,PlanHttpOperationTest,PlanClientTest,ChatGptSubAgentBackendTest,AutonomousNotificationMigrationTest,CheckpointProtocolResumeTest,ChatConnectionServiceTest' '-Dsurefire.reportNameSuffix=phase5-final-targeted' surefire:test
```

## 結果

| 対象 | 全件 | 成功 | 失敗 | エラー | Skip |
| --- | ---: | ---: | ---: | ---: | ---: |
| Backend 全体回帰 | 9,926 | 9,900 | 14 | 0 | 12 |
| 最終実装と関連契約の独立実行 | 93 | 93 | 0 | 0 | 0 |
| 軽量 CLI 独立 reactor | 224 | 224 | 0 | 0 | 0 |

- 全体失敗のうち `ActivityIntegrationTest` 1 件と `ResumeOverviewRepositoryTest` 9 件を統合起点で再現した。ArchUnit の 1 件も起点で再現し、各ルールの依存一覧を比較した結果、最終成果による増減は 0。
- 残る 3 件は全体実行時の `ResponsesReasoningReplayTest` のログ捕捉。最終成果での単独実行は 3 件成功し、統合起点での関連スイートとの組合せでも失敗を再現できなかった。全体実行時の原因は未確定。
- Checkstyle と Phase 5 が変更した Java 11 ファイルの Spotless は成功。無指定の Spotless は統合起点と最終成果の双方で 22 ファイルが違反。SpotBugs は双方で `AuxiliaryChatRequest` の 3 件と `CheckpointController` の 1 件。Phase 5 で見つかった 2 件は修正し、再実行で消えた。
- JAR の package は成功。全体 `verify` は Spotless で終了コード 1。全体判定は不合格として扱う。
- Native reflection JSON 258 登録を解析し、委譲関連 27 件のクラスがコンパイル済み出力に存在することを確認した。GraalVM `native-image` は利用できず、Native バイナリの生成と動作は未検証。
- ローカルの全体ログは `target/phase5-final-80ff66d64.log`。基準比較は `target/phase5-baseline-*.log` と `target/phase5-baseline-source/target/architecture/`。

## 自己レビュー

既存 Plan の特徴は `ChatGptSubAgentBackendTest` と `PlanClientTest` を再利用し、発行直前の拒否、新しい固定要求の登録・モデル・実送信バイトの照合を追加した。SPI から台帳までの Fixture と、PlanClient から guarded transport までの Fixture は別々に検証した。

耐久台帳では、二つの worker の claim、承認参照の再利用拒否、恒常許可の activation・累積上限と再オープン後の失効、固定 digest の不一致、停止後の採用拒否、外部曝露と使用量不明の維持を確認した。発行意図の commit が期限を越える競合をレビューで見つけ、非同期 handoff の直前にも lease・deny・権限を再照合するテストを追加した。migration 28 は新規 DB と v26 の既存データ Fixture を通した。

実サービス側での重複実行・課金経路・停止確認の証跡は未取得。DB とは独立した通信結果を台帳の確定と同一視できないため、未確定の操作は曝露を保持する。認可済みの製品 Profile・CLI、共有予算の安全な準備、保護 Snapshot／通知／U3、多段派遣と既存入口の切り替えが残る。Phase 6・7・10 の製品接続はこれらの契約を検証してから扱う。

## コミット

- `7fcdf5d57` Phase 2〜4 と最新 main の統合
- `c9f6b5fe7` 作業基準と外部実行境界の記録
- `17b618b17` 耐久 claim と恒常許可
- `8f848e6d3` Plan HTTP の SPI Fixture 接続
- `47b023cf9` 発行直前の lease 期限の再検証
- `80ff66d64` 固定 SQL lookup と期限切れ Fixture の確定
