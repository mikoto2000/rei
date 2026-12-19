# Phase 2〜4 最終統合検証

| 確認 | 結果 |
| --- | --- |
| 開始時・最終確認時の origin/main | `c3659565fdb6004d4c560f91c3f5d5426a95b2b8`。PR #686 を含み、追加取込は不要 |
| 最終検証した実装コミット | `1a1843982b79c87f9ee26ea710ba39b14b671940` |
| 全回帰の初回完走 | 修正前 `a4c54cf4f` で 9,885 件。失敗は Shell/Web ヘルプの 3 件のみ。エラー 0、skip 12 |
| ヘルプ修正後の関連回帰・package・品質 | 149 件、失敗とエラー 0 件、skip 0 件。初回の 3 件を含む |
| 軽量 CLI 独立 reactor | 224 件成功、失敗とエラー 0 件 |
| 構造検査 | PackageArchitectureTest と ArchitectureGuardTest 成功。既存の依存ベースラインを維持 |
| 静的解析 | Checkstyle の指摘 0 件、SpotBugs の警告とエラー 0 件 |
| 整形 | 今回変更した Java 30 ファイルの Spotless 成功。全リポジトリの実行では変更範囲外に 16 ファイルの既存差分を検出 |
| 利用者入口 | v1 YAML → 従来 Shell の config reload / plan / run → Local Runner → JSON envelope をテスト |
| 成果物照合 | 設計・操作文書の相対リンク、Picocli の Native 用ヒント、git diff --check |

全回帰と修正後の関連回帰・package・品質には `mvnw.cmd -Pintegration,quality verify` を使用し、Spotless の対象を今回変更した Java に指定した。最後の修正はコマンドグループの説明と、Web カタログにおける継承オプションのヘルプ表示に限定。最終コードでは失敗した試験と CLI・Web カタログ・補完・委譲・構造の関連試験を再実行した。軽量 CLI は `mvnw.cmd -f terminal/pom.xml test`。Maven にはローカル依存キャッシュを使用した。Native 用ヒントは静的に確認した。

ArchUnit の指摘は、Local の接続と既存予算・Run の受け渡しを `LocalDelegationModels`、`ModelCallReservation`、`ReadingRun` の型境界へ寄せて解消した。既存の予約と Tool gate を利用し、観測モデルと要求・解決モデルを分離する。設定パスの境界と失効エラーを明示し、SpotBugs を再確認した。

Phase 2〜4 の機能ゲートは PASS。Phase 5、旧データ処分、GitHub への公開・PR 作成・main マージは今回の実行範囲外。
