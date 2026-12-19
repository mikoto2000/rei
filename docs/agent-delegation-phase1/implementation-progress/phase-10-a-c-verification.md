# Phase 10-A〜C　検証とレビュー記録

対象は手動・一回の Tool-free 固定 Snapshot 委譲。SDK の導入、管理操作、人間承認から結果の検証・採用までを製品のシェル入口から確認する。実アカウント、既存ログイン、外部推論・課金、本番 DB を使用していない。

## Git と統合基準

| 参照 | SHA・内容 |
| --- | --- |
| 開始時 `origin/main` | `9d281389953a1549bf0d89dafdfb778ecfa0701b` |
| 承認済み Phase 6 | `0ef083466006b2e7964065652b3bbbe8a96f21d3` |
| R37〜R40 | 検証実装 `e18b363687eb7212e065414d0e376968c21ce770`、文書を含む承認先端 `f189d243484929b95e73c6e3c58ec669f97075ca` |
| Phase 10 基準 | [PR #688](https://github.com/mikoto2000/rei/pull/688) のマージ `0072e9253f102747df944b727a3caf3b59930cf8`。GitHub の全 8 チェック成功。承認済み先端とマージ結果はツリー差分なし。 |
| 最終検証対象の実装 | `f2edeb95fe14c99058fc240f7675ca968d5fa768` |
| 専用ブランチ・作業場所 | `codex/agent-delegation-phase10-a-c`、`C:/Users/mikoto/.codex/worktrees/agent-delegation-phase10-a-c/rei`。実装以降の文書コミットを含む HEAD は `git rev-parse HEAD` と提出メッセージに記載。 |

開始時には Phase 6 とレビューが main に未統合だった。利用者の指示により先に PR で統合した。追加された範囲は品質改善・Checkpoint と補助接続の境界、Phase 6 の App Server・運用機能、R37 の Tool 境界・R38 の共通化・R39 の期限と失効・R40 の Runtime 同一性、およびマージコミット。Phase 10 はこのマージを直接起点とし、cherry-pick で重複取り込みする必要はなかった。通常のチャット、Provider 設定、`/resume`、Goal/Scheduler、旧 Backend の経路を維持した。

| ローカルコミット | 内容 |
| --- | --- |
| `3f0d0e504` | Java SDK 固定、配布物同一性、管理された stdio 起動と cleanup |
| `18cb266cb` | 認証世代、課金証拠、有効期限、メタデータ・profile 管理 |
| `a2dbaf10d` | R38 の共通観測と固有の保護 evidence |
| `a5306c3ac` | 人間承認、Snapshot、fence、製品経路、schema 33、障害試験 |
| `b9ab36a76` | 停止受理と idle の保存、v32 の実データ所有権継承テスト |
| `f2edeb95f` | 別 turn・報告モデル・Tool 使用の不一致を拒否、再オープンした台帳を含む製品試験 |
| `5827323eb` | Windows と Linux の配備・証拠、運用例、3 Backend の契約比較 |

## 再現

Windows x64 では JDK 25 と Maven Wrapper を使う。`REI_TEST_WINDOWS_CODEX` は既存 Phase 6 のテスト用に配備済みの Windows x64 Codex 0.162.1。Copilot は v2.0.12 の公式 Runtime を [10-A の SHA-256 と照合](phase-10-a-sdk-and-runtime.md) して事前配備する。

```powershell
$env:JAVA_HOME = 'C:\Java\jdk-25'
$env:REI_TEST_WINDOWS_CODEX = '<検証した Codex の絶対パス>'
$runtime = (Resolve-Path 'target/sdk-2.0.12/native/win32-x64').Path
$tree = 'bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce'
.\mvnw.cmd '-Pfull,quality' "-Drei.test.copilot.runtime=$runtime" "-Drei.test.copilot.tree=$tree" verify
.\mvnw.cmd -f terminal/pom.xml verify
```

前段の独立確認では `-Pfull -Dtest=PlanShellExecutionTest#copilotUsesApprovedSnapshotAndRetainsUncertainCharges,SqlitePlanDispatchOwnershipTest surefire:test` をコンパイル済みコードで実行した。次表の本回帰は `verify` の通常のコンパイルを含む。Native 設定は `python -B target/phase10-native-audit.py` で main/test の JSON を解析し、コンパイル済み picocli の command・field、関連 record の constructor・method を照合した。

WSL2 Ubuntu 24.04 では同じコミットのコンパイル済みクラスを JUnit Platform 6.1.3 / OpenJDK 25.0.5.1 で実行した。`CopilotRuntimeTest`、`CopilotManagementTest`、`PlanShellExecutionTest#copilotUsesApprovedSnapshotAndRetainsUncertainCharges` が対象。`linux-x64` の公式 JAR の SHA-1 を Maven Central と照合し、SHA-256 と配置ツリーを記録した。環境変数をクリアして開始し、Linux 側の一時 home に検証専用の配布物・依存・fixture を配置、終了時に削除した。専用 Worktree での実行コマンドは以下。

```powershell
wsl.exe -d Ubuntu-24.04 --cd /tmp --exec /usr/bin/env -i PATH=/usr/bin:/bin /usr/bin/python3 -I /mnt/c/Users/mikoto/.codex/worktrees/agent-delegation-phase10-a-c/rei/target/phase10-linux-test.py
```

別の Linux 開発環境では [10-A](phase-10-a-sdk-and-runtime.md) の配布物を事前に配置し、Maven の通常入口でも同じ対象を指定できる。

```sh
./mvnw -Pfull \
  '-Dtest=CopilotRuntimeTest,CopilotManagementTest,PlanShellExecutionTest#copilotUsesApprovedSnapshotAndRetainsUncertainCharges' \
  '-Drei.test.copilot.runtime=/opt/rei/copilot/2.0.12/native/linux-x64' \
  '-Drei.test.copilot.tree=93f92741e22b56c57172fe1d63e3875011fccfe0fa97cd25c20ba4b2d372defd' test
```

## シナリオと自己レビュー

| 対象 | 確認した境界 |
| --- | --- |
| SDK・起動 | `CopilotRuntimeTest`。インストール欠落、依存物の変更・追加、正規 protocol、Runtime / protocol 不一致、終了後の一時 home 削除。 |
| 管理・実プロセス | `CopilotManagementTest`。登録状態、offline、refresh、世代失効、古いキャッシュ、主体の未確認、初期化中の取消。公式 Runtime に無認証で接続して version/protocol と未認証状態を検査して終了。 |
| 製品 E2E 13 ケース | 正常、送信後に受付応答喪失、使用量欠損、使用量重複、別 turn の最終メッセージ、ユーザー側の turn 不一致、応答モデル差し替え、Tool 利用の事後報告、未許可モデル、未確認課金経路、Permission 要求、停止、認証失効。 |
| 正規の管理と復旧 | `PlanShellExecutionTest` で v1 YAML → reload → モデル取得 → route → plan → disclosure → 正規承認 → SPI → 公式 SDK / 別プロセス fixture → 証拠・採否 → 台帳を開き直してシェルから show/reconcile/budget を確認。承認前・同じ計画の再送は失敗。停止後に fixture が返す結果は採用しない。 |
| 共通契約 | `PlanHttpOperationTest`、`ManagedPlanPreparationTest`、`PlanShellExecutionTest`、`SqliteDelegationLedgerTest` など。既存の HTTP/App Server でも認可、claim、取消、期限、結果不明、独立承認 DB、終端・採否の分離を検証する。 |
| migration・所有権 | `SqlitePlanDispatchOwnershipTest`。一時 DB を v32 相当に戻し、既存の経路所有者とバックアップを確認して v33 へ更新。空の Copilot journal を追加し、列名が改変された schema を拒否する。 |
| 自己レビューでの修正 | `sendAndWait` の代替再発行経路を避け、`session.send` を単一入口にした。遅い receipt と保持すべき証拠を分離。新設の障害試験 13 件中 3 件で一度不正な成果が採用されたことを確認し、相関・報告モデル・Tool 観測の検査後に全件成功。SpotBugs が指摘したサービスの後置差し替えを constructor injection に変更した。 |

`--offline` と通常の起動時に推論を行わない。公開・保存する SDK の入力と結果、資格情報の生値、回復不能な外部状態の表現を確認した。実環境での利用権・請求経路、OS によるアクセス強制、Runtime の Provider 送信・内部動作、実アカウントでの停止・課金停止は未検証。固定資料・Tool 無効・一回性の運用証拠を満たすまでは実環境の推論を有効化しない。

## 検証結果

| 対象 | この実装に対する結果 |
| --- | --- |
| Windows Backend 全回帰（実 SDK、製品 E2E、SQLite、ArchUnit を含む） | 1,526 suite、**10,006 件中 9,996 成功**、失敗 0、エラー 0、Skip 10。前回比で 23 件増。製品シェル 39 件（Copilot 13）、SDK/管理 9 件、storage migration coordinator 27 件と所有権 5 件を含む。 |
| Windows 軽量 CLI | rei-cli 218/218、rei-launcher 6/6、計 **224/224**。失敗・エラー・Skip 0。独立 reactor の verify 成功。 |
| Windows コード品質・package | ArchUnit（アーキテクチャ関連 7 件）成功。Spotless 3,518 ファイルに要修正 0、Checkstyle 0、SpotBugs 指摘 0・解析エラー 0。Spring Boot JAR 生成、Maven verify は 28 分 20 秒で成功。 |
| WSL2 Linux x64 | **22/22**、失敗・エラー・Skip 0。Ubuntu 24.04、glibc 2.39、OpenJDK 25.0.5.1。公式 Runtime の無認証起動と Fixture の製品経路を独立に実行。 |
| Native 設定 | 本番 288 エントリ、37 command クラス、69 picocli フィールド、12 record。テスト 16 エントリ、7 クラス、21 フィールド。ソース設定とバイトコードの齟齬 0。GraalVM native-image がないため実バイナリ未検証。 |
| 依存・配布 | キャッシュ解決済みの `mvnw -o dependency:tree` が成功。Spring Boot JAR の `BOOT-INF/lib/copilot-sdk-2.0.12.jar` を確認。外部 Runtime classifier は別配備。 |
| Git | 主要単位完了時、回帰前と提出前に fetch して更新を照合した。最終 `origin/main` は `0072e9253f102747df944b727a3caf3b59930cf8`。作業中の追加変更・未取り込みは 0 件。元のローカル main は開始時のまま。 |

Skip 10 件の ID と理由はすべて `config/test-expected-skips.json` と一致。任意ベンチマーク入力 7 件、WSL Codex 実行体・PlantUML JAR・公式休日 CSV が各 1 件。Copilot 実 Runtime の opt-in 試験は Windows と WSL2 の両方で実行した。

ログは専用 Worktree の `target/phase10-f2edeb95f-verify.log`、`target/phase10-f2edeb95f-cli.log`、`target/phase10-f2edeb95f-wsl.log`。`.github/ci/static-analysis-gate.ps1` で実レポートも検査し、両解析とも指摘 0。文書 9 件の相対リンク 108 件と Windows 配布物のハッシュ 4 件を照合した。修正前の中断した検証は成功数に含めていない。

再接続して終端後の追加使用量を回収する機能はない。観測できた小計と台帳上の不明値を照合に利用する。強制終了・停電時の OS による子プロセス回収、実 Provider における請求確定・停止時刻は実機の管理証跡を要する。

## 判定と後続

| 判定項目 | 判定と範囲 |
| --- | --- |
| 10-A | **PASS**。固定版の公式 Java SDK・配布物を Windows x64 / WSL2 x64 で起動し、無認証、protocol・version・終了を検証。 |
| 10-B | **PASS**。登録世代・主体・課金経路の証拠・明示モデル・副作用を制限した管理と YAML を実装。 |
| 10-C | **PASS（製品経路・Fixture）**。正規承認、固定 Snapshot、予算・claim、公式 SDK の Session、終端・保護保存・採否・未知曝露を検証。 |
| R38 | **PASS**。3 経路を共通観測へ接続。transport 固有の相関・会計を保持。 |
| 安全契約 | **PASS（ホスト・Fixture）**。一回の発行、権限失効、停止と遅延結果、未知使用量、モデル・Tool 異常へのフェンスを確認。 |
| 全体品質 | **PASS**。全体回帰、CLI、ArchUnit、Spotless、Checkstyle、SpotBugs、package・verify、Native 設定の静的照合が成功。 |
| 実環境有効化 | **NOT READY**。実利用権・請求主体、実行環境の読み取り専用性・隔離、Provider に届く内容と内部一回性を示す運用証拠が必要。ARM64・DGX 実機、Native バイナリは未検証。 |
| 後続 | Phase 7 は共通契約を基に別依頼で着手可能。10-D〜F は各段階の Tool・復旧・隔離ゲートが必要。今回の実装は A〜C まで。実装完了に追加の利用者判断はない。 |

運用者向けには [インストール](phase-10-a-sdk-and-runtime.md)、[管理設定と証拠](phase-10-b-administration.md)、[実行・停止・照合](phase-10-c-fixed-snapshot.md) をまとめた。3 Backend の設計差分、SPI への影響、Phase 7 の引き継ぎは [R38 の結果](phase-10-backend-sharing.md) を参照する。
