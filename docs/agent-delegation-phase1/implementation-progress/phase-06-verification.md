# Phase 6 統合検証

Windows x64・JDK 25 で、実装コミット `cfc07c86b46df86d2ff3dc634516b5d0391b234d` を独立した checkout に展開して検証した。対象の executable、設定、テストは提出ブランチと同一。実口座・課金・本番 DB は使っていない。

## 判定

| 項目 | 判定 | 根拠 |
| --- | --- | --- |
| Q 既存負債 | PASS | Q の比較基準で 9,952 件中 9,940 件成功、失敗・エラー 0、Skip 12。既存の 11 件、全体 Spotless、SpotBugs を解消した。 |
| A 製品機能 | PASS | v1 YAML、Shell、正規承認、予約、SPI、隔離 Runtime、保護保存、成果の採否、状態確認までを製品コードで通した。対象は Tool-free の手動固定 Snapshot 実行。 |
| B 安全契約 | PASS | 同一承認の再実行禁止、送信段階ごとの claim と権限確認、所有者の相関、停止後の採否、未確定曝露、旧経路との排他を確認した。限定 Tool は要求時に明示的に拒否する。 |
| C 回帰・品質 | PASS | 全体回帰、独立 CLI、ArchUnit、Checkstyle、SpotBugs、無指定の Spotless と Spring Boot の package/verify が成功。 |
| D 実環境 | UNVERIFIED | Windows のローカル実プロセスで版、メタデータ、thread の read-only 設定、期限と cleanup を確認した。実口座の権利、provider 側の推論・請求・停止は検証していない。実運用は初期無効。 |
| E 後続への着手 | 設計・実装に着手可 | 共通安全基盤と Runtime ごとの確認事項を [R35 の記録](phase-06-backend-sharing.md) に引き渡す。既存環境移行・複数 Grant の計画を維持する。 |

## 実行結果

| 対象 | 実行と結果 |
| --- | --- |
| 起点の品質負債 | 開始時の 3 クラスで失敗 11 件を再現。Q の原因・修正・比較基準は [品質負債の記録](phase-06-quality-baseline.md)。 |
| 最終全体 | `mvnw.cmd -Pfull,quality verify`、9,969 件中 9,959 成功、失敗 0、エラー 0、Skip 10。Q に比べて定義されたテストは 17 件、成功件数は 19 件増えた。Skip 内訳は任意ベンチマーク 7、WSL Codex 実行物 1、文書レンダラー用 PlantUML JAR 1、休日 CSV 1。実資格情報を使う `live` は別タグで除外した。 |
| 品質とパッケージ | Spotless は Java 3,501 ファイル全部で違反 0。Checkstyle 違反 0、SpotBugs 警告 0・解析エラー 0。Spring Boot JAR を生成し、verify は 2026-12-12 04:35 JST に終了コード 0（23 分 57 秒）。 |
| 独立 CLI | `mvnw.cmd -f terminal/pom.xml test`。rei-cli 218、rei-launcher 6。合計 224 成功、失敗・エラー・Skip 0。 |
| 製品 E2E と契約 | `PlanShellExecutionTest` 19 件。App Server 13、既存 Plan HTTP 5、v1 設定 1。下表の製品 Fixture は、Loopback のモデルカタログ、登録世代、保護 Snapshot、別 Connection の承認 DB、実コマンド、Backend、永続化を通る。 |
| RPC・競合・SQLite | `PlanAppServerRpcTest` 18 件。既存の `SqliteDelegationLedgerTest` や `SqlitePlanDispatchOwnershipTest` を含め、競合 worker、二重予約、失効、期限切れ、別 DB の復元、31→32 の既存行保持と不正なスキーマの拒否を検査。 |
| Windows 実プロセス | `WindowsPlanAppServerProcessTest` 2 件成功。Codex 0.162.1 にダミー資格情報と専用 home を渡し、メタデータ RPC、許可 Profile、thread、終了・cleanup を確認。この 2 テストでは推論 turn を開始していない。 |
| Windows MXC の実効境界 | 同じ実行ファイルを `target/qc/target/phase6-mxc-probe.py` から起動し、ローカル拒否サーバーのみに接続した。許可資料の読み取りは成功し、外部ファイルの読み取り、書き込み、loopback socket は OS が拒否。プローブの終了コード 0。検証用 Python に限り read を追加した。Tool-free turn で provider に提示された組込み要求は `request_user_input` のみ。製品の RPC 処理はこの要求を拒否する。記録は `target/phase6-cfc07c86b-mxc.log`。 |
| Native 設定 | 本番用 JSON 280 エントリ・試験用 16 エントリを解析。コンパイル済み委譲コマンド 37 クラスの Picocli フィールド 69（新しい `--environment` を含む）、保存・設定 record 4 型を本番ヒントと照合した。試験用の補足 7 クラス・21 フィールドも本番と合わせて確認した。登録不足 0。`native-image` は環境になく Native バイナリ生成は未実施。 |
| 外部環境 | `full` は Maven の定義に従い `live` タグを対象外とする。WSL/Linux 0.154.0 は Fixture の範囲。実アカウントの OAuth、外部推論、課金の結果は D に含めない。 |

### 13 件の App Server 製品シナリオ

| シナリオ | 確認した振る舞い |
| --- | --- |
| 正常 | 承認前は送信なし。承認後に元ファイルを変更しても固定済みの内容のみ送信する。成果契約に適合した結果に採用参照を付ける。重複した使用量は 34 のまま。 |
| 接続切断、turn の応答喪失 | 一回だけ発行し、受領できた範囲を台帳に残す。接続を失った後も観測小計 17 と使用量不明・未確定曝露を区別する。 |
| 別操作からの停止と遅延完了 | 所有者が停止した後の完了通知を記録し、結果を不採用のままにする。 |
| 未承認 Tool と限定 Tool の設定 | Runtime の Tool 要求を拒否する。ホストで利用可能な限定 Tool を Role に宣言しても、App 構成は `config validate` が診断して拒否する。 |
| thread 受領の保存失敗 | 注入した SQLite エラーの後に turn を開始せず、発行意図を残して再送を禁止する。 |
| 登録外アカウント、非公開モデル | Runtime の `account/read` と `model/list` で拒否し、turn を送信しない。 |
| 起動失敗、版不一致、不正 handshake | 発行が不明な状態を保ったまま、製品 CLI の JSON から診断を区別できる。 |
| 停止済み route の再有効化 | 以前の承認世代の計画は期限内でも拒否する。 |

旧 App Server の限定コールバックは、動的 Tool の結果を Runtime に返すと次の内部推論に使われ得る。新しい管理経路の承認は事前に固定した入力だけを対象とし、Tool 結果の追加開示やそれに伴う発行を個別に承認・会計する契約を持たない。このため `dynamicTools` は空とし、設定時・RPC 受信時の両方で拒否する。

状態確認のシナリオでは DB を新しいオブジェクトから開き直し、元の Project・Session の報告だけを照合する。実プロセスによる推論やアカウント間の課金処理を疑似 Runtime が保証することはない。既存 App Server の入口は managed の所有権がある間、起動・送信に進めない。

## TDD と自己レビュー

- RPC の早着終端と所有者の欠落を示す 2 テストが最初に失敗した。同じ接続で受理した thread/turn にだけ結び付け、保留フレームにも既存の件数・容量制限を適用した。
- 新しい v1 Profile の有効例が当初 `BACKEND_UNSUPPORTED` になった。明示の環境参照を追加し、任意 executable・未対応の Strict 予算などを拒否した。
- 再有効化後に古い承認が通る回帰を独立テストで確認し、承認内容に有効化世代を結び付けた。SQLite のスキーマ再検証で検出した DDL の末尾改行差は、両側の余白を正規化して修正した。
- 起動、バージョン、handshake、認証、モデルの診断 5 ケースが当初同じ表示だった。原因はホスト定義の値だけに限定して返し、送信の成否とは分けた。限定 Tool の YAML を静的検証が受理するケースも再現し、専用の診断にした。最後の関連テストは製品 CLI 19、RPC 18、パッケージ構造 1 の計 38/38 成功。
- 承認・予約の前、RPC の書き込み前、終端の保存、採用の各境界を追跡した。終端の通知だけでは採用されず、ホストの schema・参照・期待結果の検証と、実行中の権限確認を通る。停止要求・プロセス終了・課金停止を別の事実として扱う。途中 SHA の回帰結果は最終値に合算しなかった。

## Git と再現

開始時・最終統合検証開始時・提出時の `origin/main` は `9d281389953a1549bf0d89dafdfb778ecfa0701b`。Phase 5 承認済み `ebd719fbf66720e9c0ac3329b6e9639a0f67e192` を含む。作業基準は同じ main、品質基準は `ce631c7c52eb09c8d867bbe9186ae3c8bac3d322`。作業中の追加 upstream 変更は 0 件。専用ブランチは `codex/agent-delegation-phase6`、Worktree は `C:/Users/mikoto/.codex/worktrees/agent-delegation-phase6/rei`。実装検証後のコミットは文書のみ。最終 HEAD はこの検証記録を含むコミットとして `git rev-parse HEAD` で取得できる。

| コミット | レビュー単位 |
| --- | --- |
| `023b734a6` | /resume SQL 投影、Activity の無効化検査 |
| `1678d66b5` | 補助リクエストの接続、CheckpointController |
| `b4fc6120c` | 循環依存の除去と許容リストの縮小 |
| `ce631c7c5` | Q の書式整形 |
| `85101fcb5` | RPC の早着通知と所有者の照合 |
| `187876377` | v1 の Runtime 参照・予算の拒否条件 |
| `6cdd7a405` | 固定 Snapshot の入場・結果採用の共通化 |
| `a86074da8` | 操作に属する Runtime の発行意図・受領情報 |
| `4254a9528` | 旧経路の発行権確認と管理対象の単一 turn |
| `e2e9ef09c` | App Backend、実行計画、承認、共有曝露 |
| `b1bdfdf71` | 製品 CLI と障害注入 Fixture |
| `329b2aeed` | 通知・使用量、実プロセス、DB 移行 |
| `f2a544457` | 再有効化による失効、モデル一覧と使用量の診断 |
| `b34fd8d18` | SQLite カタログの DDL 照合 |
| `cfc07c86b` | 起動診断と限定 Tool の静的拒否。最終実装 |
| `4d91c12bc` | 運用手順、Q の基準、R35 と依頼書への反映 |

```powershell
$env:JAVA_HOME = 'C:\Java\jdk-25'
# 実プロセステストを含める場合、検証済み Windows x64 0.162.1 の絶対パスを指定する
$env:REI_TEST_WINDOWS_CODEX = '<Codex 0.162.1 の絶対パス>'
.\mvnw.cmd '-Pfull,quality' verify
.\mvnw.cmd -f terminal/pom.xml test
```

この Worktree に残した記録は `target/phase6-cfc07c86b-verify.log` と `target/phase6-cfc07c86b-cli.log`。プロトコルの抽出結果は `target/phase6-protocol/schema`、最終バイトコードに対するヒントの照合は `python -B target/phase6-native-audit.py` で再実行できる。

設定例と停止・有効化・切り戻しは [運用手順](phase-06.md)、移行と後続の各担当範囲は [共通化の記録](phase-06-backend-sharing.md) を参照。後続フェーズの実装は行っていない。
