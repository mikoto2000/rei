# Phase 5 継続実装

## 基準

- 継続前の Phase 5 は `03efa5b71030580b3d5ed7fa8cf47df7bf8075ec`。
- Phase 5-I の継続起点と今回の実装基準は同じ SHA。Phase 5-II と III の作業コミットはない。
- 開始時の `origin/main` は `ee4020ac10269042baa1a4140d040222a8692321`。Phase 2〜4 承認 SHA `588b348b7e23ded07c532ac8ee8bff5452ac3942` と開始時の main は、いずれも継続前の Phase 5 に含まれる。
- [前回の main 統合記録](phase-05-delta.md) の PR #686、`/resume`、既存 Checkpoint、Agent ID 所有権を今回の実装で再定義しない。

## Phase 5-I の物理境界

| 境界 | 実装 |
| --- | --- |
| 既存人間承認 | `ToolApprovalRepository` と Shell の `/approval` が Project と Session を照合する。固定計画の digest は Attempt、準備済み Snapshot、プロファイル版、モデル、認証登録、課金ルート、有効期限、送信バイト列と対応する。承認の準備は元の DB の行で再開できる。 |
| 共有予算 | `GoalDelegationReservations` が同じ Goal の既存 LLM 呼び出し枠を使う。予約レシートは `goal_delegation_reservations` に保存する。予約と枠の減算は Goal の同一 connection 上で確定する。実トークンは後着の観測として保存する。厳密なトークン上限が有効な Goal は対象外。 |
| 保護 Snapshot | migration 29 が `storage.db` に `delegation_snapshots`、`delegation_protected_attempts`、`delegation_preparations` を追加し、所有者別の本文・SHA-256・容量と準備参照を保存する。本文 256 KiB、Project 8 MiB / 256 件、全体 64 MiB / 4,096 件の上限を設ける。現在は手動削除や自動 retention を提供せず、容量に達した場合は新規登録を拒否する。 |
| 固定送信 | 既存の Plan 資料検査・本文のマスク・`PlanClient` の JSON エンコーダーを再利用する。承認後は保護 Snapshot から同じバイト列を生成し、digest を照合して operation claim を確定してから非同期送信を開始する。 |
| 新旧の所有権 | migration 30 の `delegation_dispatch_routes` が OAuth の subject 由来のスコープと経路を結び、複数 worker の登録を調停する。旧 Plan 委譲が発行する直前に所有者を照合する。通常チャットと Codex App Server の経路をそのまま使う。既存の実行履歴を新しい Attempt に移管する機能はない。 |

承認と Goal は製品構成で `memoryConsolidationDataSource` を使う。準備、Goal の枠の移管、`storage.db` の準備参照と claim は別のローカルトランザクションとして扱う。テストでは承認・Goal・台帳を三つの一時 DB に配置して、その境界を確認する。台帳に claim が存在しないことを確定して Attempt を停止できた場合、Goal は台帳の未発行検証ポートを通じて同じ予約を一度だけ戻せる。発行意図が存在する場合は拘束を保持する。

固定計画の送信開始は承認 DB の writer を通し、準備済み承認の取消と直列化する。この間に HTTP 応答を待たない。結果の採用時にも許可を照合する。外部停止や課金停止の確認はここでは扱わない。

## 有効化に必要な作業

`ManagedPlanPreparation` には固定要求の内部接続がある。新経路を使う製品の YAML・CLI と、Goal の実行ライフサイクルにおける取消・予算の再照合は未接続。登録済みアカウントの運用枠が旧・新の両入口から重複利用されないことの証明、既存経路に残った結果不明の扱い、切り戻し、未確定参照に配慮した retention、複数 DB のバックアップと復元の整合性も製品有効化の条件に残る。

製品のロール検証と結果の保護保存、許可済み変換による分割・統合・修復・意味検証、恒常許可と正式な activation、照合・使用量不明・追加曝露・U3・通知の再配送は後続の Phase 5 作業として残る。



## 検証した条件

- `ManagedPlanPreparationTest` の3件で、実際の Shell `/approval`、3つの一時 SQLite DB、認証登録・モデルカタログを持つ `PlanClient` と guarded transport を使用した。元資料の差し替え後の送信 digest、claim 後の承認取消と曝露の保持、再オープン後の未発行予約の解放を確認した。結果保存・採否の callback は Fixture を使用した。
- 既存 `ChatGptSubAgentBackendTest` は 27 件成功。旧経路の検証に使う adapter は従来の `PlanInference` に留まり、製品の PlanClient は永続所有権を発行直前に検証する。
- 最終の対象99件は98件成功。失敗は開始時にも存在する ArchUnit 1 件で、全6ルールの差分は増減0件。最初の統合試験が検出した今回の循環依存2本を解消した。独立 SpotBugs は開始時と同じ4件。可変参照の保持による今回の2件を、生成時の依存注入と既存 Shell の方式に揃えて再検証した。
- 軽量 CLI の独立 reactor は224件成功。今回追加・変更した Java 31 ファイルの Spotless と独立 Checkstyle は成功した。Native バイナリ生成は `native-image` が未導入のため未実施。

## 開始時コードの回帰調査

- アーカイブした `03efa5b71` の全体実行は9,926件。成功9,899、失敗14、エラー1、Skip 12。元から存在する Activity 1件、ResumeOverview 9件、ArchUnit 1件、Responses 3件の失敗が再現した。
- アーカイブを外側の Git が無視する `target/` 内で実行したため、`ListFilePathRecoveryTest` は `pom.xml` を列挙できなかった。アーカイブ用コピーだけを独立した Git ルートとして再試験し、当該テストの成功を確認した。
- `ResponsesReasoningReplayTest` は単独3件成功。全体と同じ順序で `ResponsesAcceptanceApplicationIsolationTest` を先行させると、開始時コードだけで同じ3件が失敗した。隔離テストの Spring 起動引数 `--logging.level.root=OFF` が JVM の root logger に残り、後続の ListAppender に WARN イベントが入らない。検証用コピーで root の遷移 `INFO → OFF` を観測し、テスト終了時にレベルを戻した診断では4件すべて成功した。本体ブランチには診断用の変更を持ち込んでいない。
- 並列実行は対象から除いた。現在の Maven 設定は JUnit の並列実行を無効にし、fork 1本を再利用する。対象失敗には同じ JVM 内でのログ設定の持ち越しが必要だった。

## 完了判定と引き継ぎ

| 項目 | 判定・条件 |
| --- | --- |
| Phase 5-I | PARTIAL。固定要求の内部経路は実 SQLite と既存 Shell 承認を通る。既存稼働分を含む新旧切替の実証、恒常許可、製品の権限ガード接続と retention が残る。 |
| Phase 5-II | 未着手。分割・統合・修復・意味検証の各 Operation と、照合、拘束解除・追加枠、U3、通知の再配送が残る。 |
| Phase 5-III | 未着手。製品用 YAML・CLI と運用操作が残る。全体回帰と静的解析は現在の実装境界について実行した。 |
| R25 | PARTIAL。人間の Shell 決定、1回の予約、取消と送信の直列化を確認。製品の実権限と恒常許可の接続が残る。 |
| R26 | PARTIAL。既存 Goal 呼び出し枠の一回限りの予約、未発行の解放、claim がある場合の拘束を確認。その他の親 Run 予算、正式な activation、終了後の照合が残る。 |
| R27 | PARTIAL。保護本文と実送信 digest を照合した。保全期間、複数 DB の復元リハーサル、製品での資料認可と結果保存が残る。 |
| R28 | PARTIAL。新旧経路の排他を永続化した。更新前にすでに外部発行した旧 Attempt の曝露を照合できる入口と、安全な有効化・切り戻しの証拠が必要。 |
| R29–R31 | 今回の継続分では未達。過去の台帳の `POSSIBLE` / `UNKNOWN` を維持する。 |
| R32 | 全体品質ゲートは FAIL。追加分と既存負債の比較結果は検証欄を参照。 |

A（製品実装）と B（安全契約）は **PARTIAL**。C（全体品質）は **FAIL**。D（実環境）は **UNVERIFIED**。E（後続の着手可否）は Phase 6・7・10-A、10-B、10-C ともに保留とする。Phase 6・7 の運用接続では共通の発行所有権と権限・予算の照合を必要とする。Copilot の段階にも同じ契約を適用するため、基礎の製品実行を先行させない。U1〜U4 と R1〜R24 の変更判断を導入する必要はなかった。実アカウントの認証と課金経路を照合する live 試験は別途の実行承認を必要とする。

実行結果・予算・資料を作り替える権限を既存の `/resume` や Checkpoint から引き継がない。元の発行者に関する情報が不足する場合は、後から承認して旧経路へ渡す運用を設けない。


## 最終実装の回帰と品質

- ブランチは `codex/agent-delegation-phase5-completion`。今回の Phase 5-I の作業終了点と最終検証対象は `5027fd3c0ceff9d426f30648ce640fb47dcf7b32`。Phase 5-I の起点は `03efa5b71030580b3d5ed7fa8cf47df7bf8075ec`。Phase 5-II と III の機能実装には開始・終了 SHA がない。
- Backend は全9,940件、成功9,914、失敗14、エラー0、Skip 12。失敗の内訳は `ActivityIntegrationTest` 1、`ResumeOverviewRepositoryTest` 9、`PackageArchitectureTest` 1、`ResponsesReasoningReplayTest` 3で、いずれも開始時のコードで再現した。対象テストと、全体実行内の固定送信・台帳・保護 Snapshot・所有権のテストは成功した。
- 回帰は `maven.test.failure.ignore=true` で失敗後も全件の結果を集計した。終了コード0とテストゲートの PASS を区別する。
- 確認した診断用コピーでは、ロガー復元時に既定のログ出力先へのローテーションを試み、削除できなかったという警告が出た。実アカウントや本番 DB を接続した診断ではない。

```powershell
.mvnw.cmd -o '-Pintegration,quality' surefire:test '-Dmaven.repo.local=F:/project/rei/.m2/repository' '-Dmaven.test.failure.ignore=true' '-Dmaven.test.redirectTestOutputToFile=true'
.mvnw.cmd -o '-Pintegration,quality' verify -DskipTests '-Dmaven.repo.local=F:/project/rei/.m2/repository'
.mvnw.cmd -o -f terminal/pom.xml '-Dmaven.repo.local=F:/project/rei/.m2/repository' test
```

ログは Worktree の `target/phase5-verified-code-full-tests.log`、`target/phase5-verified-package-verify.log`、`target/phase5-verified-terminal.log` に保存した。開始時コードの回帰・二クラス再現・診断のログは `target/phase5-completion-baseline/` に保存した。


## 実装コミット

- `6e3d413d4` feat(delegation): prepare fixed-plan receipts through shell approvals
- `df502f9a4` feat(goal): reserve delegated requests against the existing call quota
- `c02392b0a` feat(delegation): bind durable preparation to a protected disclosure
- `bc10455fb` feat(approval): fence prepared delegation against concurrent revocation
- `53b330aab` feat(plan): persist account dispatch ownership on the existing HTTP path
- `a9097cace` feat(delegation): connect fixed Plan transport to durable approval and Goal quota
- `dda3b5290` fix(delegation): verify revocation and unused reservations through existing boundaries
- `5027fd3c0` fix(plan): keep dispatch ownership immutable and preserve shell scope
- 最終検証前および提出前に `git fetch origin` で確認した `origin/main` は `ee4020ac10269042baa1a4140d040222a8692321`。作業中に追加の main コミットや未取り込み差分は発生しなかった。
- 同じ実装 SHA の Spring Boot JAR `target/rei-0.0.1-SNAPSHOT.jar` の生成は成功。Maven `verify` は開始時からある全体 Spotless 22 ファイルで終了コード1。変更した31ファイルの Spotless、Checkstyle、軽量 CLI は成功し、独立 SpotBugs の指摘は開始時と同じ4件だった。
