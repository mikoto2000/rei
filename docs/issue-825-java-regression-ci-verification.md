# #825 Java 回帰 CI の再実行検証

GitHub 上の `main` は指定基点 `6063d8c464f4b8ec6458c678e18996196966ac07` と一致した。作業前のローカル `main` は `00d467e638112e2fbc0786cebc48827053d437d4`、ローカルの `origin/main` は `01b4c536e98edf04edd475827db12bd2ab661170` を指していた。専用ブランチ `codex/issue-825-ci-api-403` は指定基点から作成した。 [GitHub の比較](https://github.com/mikoto2000/rei/compare/6063d8c464f4b8ec6458c678e18996196966ac07...main)

PR #824 の run `52616387227`、attempt 2 の集約ジョブ `162831110492` で、過去の試行メタデータの匿名 GET が HTTP 403 になった。基点の実装に認証ヘッダーはなく、当時のログには HTTP ステータスだけが残っている。403 の直接原因は未確定。 [#825](https://github.com/mikoto2000/rei/issues/825) [失敗ジョブ](https://github.com/mikoto2000/rei/actions/runs/52616387227/job/162831110492)

集約ジョブには `contents: read` と `actions: read`、同ジョブの checkout には `persist-credentials: false` を設定した。再実行時だけ解決ステップに `github.token` を渡す。Bearer 認証の送信先は `api.github.com` 上の同一リポジトリ・同一 run の試行メタデータ、試行別ジョブ一覧、成果物一覧の GET に限定した。 [組み込みトークン](https://docs.github.com/en/actions/tutorials/authenticate-with-github_token) [試行メタデータ](https://docs.github.com/en/rest/actions/workflow-runs#get-a-workflow-run-attempt) [試行別ジョブ一覧](https://docs.github.com/en/rest/actions/workflow-jobs#list-jobs-for-a-workflow-run-attempt) [成果物一覧](https://docs.github.com/en/rest/actions/artifacts#list-workflow-run-artifacts)

## ローカル検証

| 検証 | 実測 |
| --- | --- |
| `python -B -m unittest discover -s scripts -p test_java_regression.py` | Python 3.12.10 で基点 41 件、レビュー修正前 49 件、修正後 52 件すべて成功。修正後は 6.551 秒。 |
| `python -B -m unittest discover -s scripts -p test_responses_live_preflight.py` | 10 件成功、0.463 秒。 |
| `./scripts/test-test-performance-report.ps1` と `./scripts/test-check-test-partition.ps1` | 両方成功。レポート検証で PowerShell の `NoTypeInformation` 廃止警告あり。 |
| `python -B scripts/java-regression.py job-attempts` を子プロセスで実行 | 実 checkout SHA と合成 receipt を使用。初回は認証情報なしで全レーンに試行 1 を記録し、Architecture 名だけを出力。試行 2 はトークンがないため終了コード 1 で、選択 JSON とステップ出力は生成されなかった。 |
| `git diff --check` | 成功。 |

合成 HTTP では `urllib` の HTTPS 転送部分を差し替え、ソケットを開かずに実際のリクエスト生成・応答処理と `job-attempts` の入口を通した。初回は REST 0 件。試行 2、4、5 ではそれぞれ 5、9、11 件で、試行ごとのメタデータとジョブ一覧を取得してから、選択したレーン A の成果物一覧を 1 回取得した。G の失敗後の部分再実行、継承行の元 ID・別 ID・省略、A 自身の再実行、複数回の再実行、集約のみの再実行で、選択された試行・元 job ID・Architecture 名・artifact ID を照合した。

HTTP 401、403 の一次・二次レート制限と権限不足と原因不明、404、429、5xx、タイムアウト、通信障害、不正 JSON、不完全な一覧、トークン欠落、同一ホストと別ホストへのリダイレクトを検証した。失敗後の追加 HTTP リクエストや選択出力がないこと、許可した形式の診断項目だけが出力されることを確認した。応答本文やステータスメッセージ、ヘッダーと例外に混ぜた合成トークン・署名付き URL は診断に現れなかった。 [GitHub REST API の診断仕様](https://docs.github.com/en/rest/using-the-rest-api/troubleshooting-the-rest-api)

既存の回帰テストで、誤った run・HEAD/checkout SHA・レーン・試行・job ID、最新 job の失敗、古い receipt、Architecture ZIP の ID・名前・SHA-256・12 ファイルの不一致、XML の失敗や欠落、testcase の所有範囲・網羅性・期待 skip 理由の不一致が拒否されることを確認した。

## 独立レビュー指摘の再検証

修正前の候補 `38b84aeea27f21d1a899adb79afcc7b9bb224749` は、全試行を取得してから試行メタデータを検証していた。修正後はメタデータを受信するたびに run ID・試行番号・HEAD SHA・イベント・workflow パス・UTC 開始時刻と試行順を照合してからジョブ一覧を取得する。ジョブ一覧も受信時に件数・ジョブの出自・時刻などを検証する。過去の試行の時刻上限は次の試行の開始時刻で確定するため、そのメタデータを照合した直後、次のジョブ一覧を取得する前に検証する。

最初の HTTP 200 に別 run ID、`head_sha` 欠落、不正な UTC 日付、署名付き URL を混ぜた workflow パスを与えた場合、いずれも GET 1 件で終了した。試行 2 のメタデータ不正と試行 1 の時刻上限違反は GET 3 件、最初のジョブ一覧の不正は GET 2 件で終了した。不完全なジョブ・成果物一覧と成果物の必須項目欠落も拒否した。診断に端点種別・run・試行・HTTP 200・Bearer 認証の有無・固定分類が含まれ、後続 GET、選択 JSON、ステップ出力、合成トークンや署名付き URL の露出がないことを照合した。

固定シードで作った 600 件の合成履歴を修正前後で比較した。採用 80 件の試行・成果物選択と、拒否 520 件の判定が一致した。

## 未確認

実際の GitHub Actions 上での `github.token` の権限と REST 応答、通常の PR/main CI、部分再実行、および #824 の再検証は未実施。HTTP 検証は合成データで実施した。
