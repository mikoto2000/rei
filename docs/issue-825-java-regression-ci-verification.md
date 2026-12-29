# #825 Java 回帰 CI の再実行検証

GitHub 上の `main` は指定基点 `6063d8c464f4b8ec6458c678e18996196966ac07` と一致した。作業前のローカル `main` は `00d467e638112e2fbc0786cebc48827053d437d4`、ローカルの `origin/main` は `01b4c536e98edf04edd475827db12bd2ab661170` を指していた。専用ブランチ `codex/issue-825-ci-api-403` は指定基点から作成した。 [GitHub の比較](https://github.com/mikoto2000/rei/compare/6063d8c464f4b8ec6458c678e18996196966ac07...main)

PR #824 の run `52616387227`、attempt 2 の集約ジョブ `162831110492` で、過去の試行メタデータの匿名 GET が HTTP 403 になった。基点の実装に認証ヘッダーはなく、当時のログには HTTP ステータスだけが残っている。403 の直接原因は未確定。 [#825](https://github.com/mikoto2000/rei/issues/825) [失敗ジョブ](https://github.com/mikoto2000/rei/actions/runs/52616387227/job/162831110492)

集約ジョブには `contents: read` と `actions: read`、同ジョブの checkout には `persist-credentials: false` を設定した。再実行時だけ解決ステップに `github.token` を渡す。Bearer 認証の送信先は `api.github.com` 上の同一リポジトリ・同一 run の試行メタデータ、試行別ジョブ一覧、成果物一覧の GET に限定した。 [組み込みトークン](https://docs.github.com/en/actions/tutorials/authenticate-with-github_token) [試行メタデータ](https://docs.github.com/en/rest/actions/workflow-runs#get-a-workflow-run-attempt) [試行別ジョブ一覧](https://docs.github.com/en/rest/actions/workflow-jobs#list-jobs-for-a-workflow-run-attempt) [成果物一覧](https://docs.github.com/en/rest/actions/artifacts#list-workflow-run-artifacts)

## ローカル検証

| 検証 | 実測 |
| --- | --- |
| `python -B -m unittest discover -s scripts -p test_java_regression.py` | Python 3.12.10 で基点 41 件、新版 49 件すべて成功。新版は 6.059 秒。 |
| `python -B -m unittest discover -s scripts -p test_responses_live_preflight.py` | 10 件成功、0.443 秒。 |
| `./scripts/test-test-performance-report.ps1` と `./scripts/test-check-test-partition.ps1` | 両方成功。レポート検証で PowerShell の `NoTypeInformation` 廃止警告あり。 |
| `python -B scripts/java-regression.py job-attempts` を子プロセスで実行 | 実 checkout SHA と合成 receipt を使用。初回は認証情報なしで全レーンに試行 1 を記録し、Architecture 名だけを出力。試行 2 はトークンがないため終了コード 1 で、選択 JSON とステップ出力は生成されなかった。 |
| `git diff --check` | 成功。 |

合成 HTTP では `urllib` の HTTPS 転送部分を差し替え、ソケットを開かずに実際のリクエスト生成・応答処理と `job-attempts` の入口を通した。初回は REST 0 件。試行 2、4、5 ではそれぞれ 5、9、11 件で、試行ごとのメタデータとジョブ一覧を取得してから、選択したレーン A の成果物一覧を 1 回取得した。G の失敗後の部分再実行、継承行の元 ID・別 ID・省略、A 自身の再実行、複数回の再実行、集約のみの再実行で、選択された試行・元 job ID・Architecture 名・artifact ID を照合した。

HTTP 401、403 の一次・二次レート制限と権限不足と原因不明、404、429、5xx、タイムアウト、通信障害、不正 JSON、不完全な一覧、トークン欠落、同一ホストと別ホストへのリダイレクトを検証した。失敗後の追加 HTTP リクエストや選択出力がないこと、許可した形式の診断項目だけが出力されることを確認した。応答本文やステータスメッセージ、ヘッダーと例外に混ぜた合成トークン・署名付き URL は診断に現れなかった。 [GitHub REST API の診断仕様](https://docs.github.com/en/rest/using-the-rest-api/troubleshooting-the-rest-api)

既存の回帰テストで、誤った run・HEAD/checkout SHA・レーン・試行・job ID、最新 job の失敗、古い receipt、Architecture ZIP の ID・名前・SHA-256・12 ファイルの不一致、XML の失敗や欠落、testcase の所有範囲・網羅性・期待 skip 理由の不一致が拒否されることを確認した。

## 未確認

実際の GitHub Actions 上での `github.token` の権限と REST 応答、通常の PR/main CI、部分再実行、および #824 の再検証は未実施。HTTP 検証は合成データで実施した。
