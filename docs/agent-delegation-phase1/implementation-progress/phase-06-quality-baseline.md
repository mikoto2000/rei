# Phase 6 の比較基準と既存品質負債の解消

品質負債だけを修正した `ce631c7c52eb09c8d867bbe9186ae3c8bac3d322` を比較基準とした。JDK 25 の独立した checkout で、全体 `-Pfull,quality verify` が成功した。9,952 件中 9,940 件成功、失敗 0、エラー 0、環境条件付き Skip 12。軽量 CLI は 224 件すべて成功した。

## 作業起点

開始時の `git fetch origin --prune` で取得した `origin/main` は `9d281389953a1549bf0d89dafdfb778ecfa0701b`。直前の main `ee4020ac10269042baa1a4140d040222a8692321` からの first-parent 履歴は PR #687 のマージ 1 件。第 2 親は承認済みの Phase 5 と R33・R34 の文書を含む `ebd719fbf66720e9c0ac3329b6e9639a0f67e192`。マージ結果と承認済みコミットのツリーが一致し、PR #686 の /resume 変更も作業起点に含まれる。既存の修正を再適用せず、この main から専用 Worktree を作成した。

## 原因と修正

| 既存負債 | 原因と修正 | 確認 |
| --- | --- | --- |
| /resume のテスト 9 件 | 現行 Snapshot の `toolScope` を SQL 投影の既知キーに含めておらず、正規の保存データまで未知形式の経路に移行した。省略・null は既定の `STANDARD`、既知の二つの値は型を照合して投影する。未知の値や破損形式は従来の保守的な経路を維持する。 | `ResumeOverviewRepositoryTest`。履歴件数、Project の分離、中断実行の所有権、失敗時刻の境界、SQL のみで選別する契約を確認。 |
| 無効時の Activity wiring 1 件 | Mockito のサービスを Spring が実際の依存として初期化する構成で、無効時の検査に外部モデル配線の要求が混入した。初期化済みのテスト用 singleton を登録し、無効・遅延生成の同じ条件を検査した。 | `ActivityIntegrationTest.configurationIsLazyAndDisabled`。 |
| ArchUnit 1 件 | Checkpoint や補助 LLM が上位の実行コンテキスト・起動サービスに依存し、依存グラフに循環が生じた。復旧値、ToolScope、ドラフト入力、選択中の接続情報、補助リクエストを利用側が必要とする値と契約へ移した。 | `PackageArchitectureTest`。既存の C-business/E-core 許容リストから各 1 行を削除した。追加除外は 0。 |
| SpotBugs 4 件 | `AuxiliaryChatRequest` の nullable な Tool context 参照 3 箇所を修正。受付時の接続が欠けるか異なる場合は拒否し、一回用 options の空 context にも元の接続を復元する。`CheckpointController` の構築失敗時の継承に関する指摘は、継承不要なコントローラーを final にした。 | `PlanResponsesRequestTest` と Checkpoint/Web 回帰、全体 SpotBugs の警告 0、解析エラー 0。 |
| Spotless 22 ファイル | Phase 5 から残っていた対象と Q の変更対象を合わせ、整形前の検査が 34 ファイルを検出した。最後の Q コミットは全 34 ファイルの整形だけを扱う。 | 無指定の Spotless が Java 3,493 ファイルすべてで成功。Checkstyle 違反 0。 |

開始時の main を独立に展開して静的解析も再実行した。無指定の Spotless は 3,489 ファイル中 22 ファイルの違反、SpotBugs は `NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE` 3 件と `CT_CONSTRUCTOR_THROW` 1 件、解析エラー 0 で、いずれも終了コード 1。証跡は `target/phase6-start-spotless.log` と `target/phase6-start-spotbugs.log`。

起点で失敗した 3 クラスを再実行した結果は 27 件、失敗 11、エラー・Skip 0。修正後の関連機能テストは 43/43 成功し、独立した Q の全体回帰でも失敗した 3 クラスを含めて成功した。Q の JAR を生成して verify まで完了した。

## 再現

Windows の JDK 25 を `JAVA_HOME` に設定して次を実行する。品質ゲートではファイルやテストを絞らない。

```powershell
.\mvnw.cmd '-Pfull,quality' verify
.\mvnw.cmd -f terminal/pom.xml test
```

Q の Skip 12 件は Windows Codex 実行物の指定 2、WSL Codex 実行物 1、文書レンダラー 1、任意ベンチマーク入力 7、休日 CSV 1。独立 CLI の内訳は rei-cli 218、rei-launcher 6。専用 Worktree のログは `target/q-baseline.log`、`target/q-functional.log`、`target/q-spotless-before.log`、`target/q-full-verify.log`、`target/q-cli.log` にある。

[Phase 6 の検証対象・件数・判定](phase-06-verification.md)
