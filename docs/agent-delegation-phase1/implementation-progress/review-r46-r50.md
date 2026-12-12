# Phase 7-A 独立レビュー R46〜R50

対象は Codex CLI 0.162.1 を使う手動・人間承認付きの固定資料レビュー。標準配布の実環境判定は **NOT READY**。既存経路の利用方法と承認済み基準は [7-A の実装記録](phase-07-a-codex-cli.md) にある。

## R46

**実行許可とプロセス起動。** `PlanShellExecution.cliInstall` は環境に一致する唯一の管理配備を選び、登録・認証世代・課金原資・経路・モデルを照合して `CodexCliAdmission.require(installation)` を呼ぶ。経路の activate、配備 identity の算出、計画の slots/digest の計算、実行用 operation の構築がこの照合を通る。標準配布では Admission が空で `CAPABILITY_UNVERIFIED` になる。Fixture だけが自分の配備に限って許可を渡す。

| 境界 | 現行の確認 |
| --- | --- |
| 固定計画と承認 | `CodexCliSnapshot.digest` に配備、Profile、固定 argv、config、実際の stdin の hash を含める。人間承認、予算予約、lease は既存台帳で管理する。 |
| 発行直前 | `FixedSnapshotOperation` が `handoffFixedInference` を一度通す。独立 witness、現在の Profile・Policy・元資料の公開権限、支払主体、承認、lease を照合する。管理された絶対パスを検証し、無資格情報の別プロセスで版を確認する。 |
| 推論可能な起動 | 発行フェンス内で再び配備を検証し、停止・実効期限を確認し、operation に対応する instance の launch intent を保存する。その後 `CodexCliProcess` の `ProcessBuilder.start()` が専用 home/cwd と限定環境で一度起動する。Admission 自体は OS 上のプロセスを生成しない。 |
| 起動後 | 現在権限、登録と lease を監視する。停止後も元の instance の監査受領は可能。成果採用には現在有効な権限が必要。 |

**実環境の解除条件。** 配備 hash・更新停止・読み取り専用領域・依存物を確認し、検証から起動までの差し替えを防ぐ。承認した配備／計画／現在許可／claim を、起動したプロセスと OS の隔離・寿命管理の証拠まで対応付ける。実効的なファイル・Shell・ネットワーク・Tool 制限、許可失効、捕捉・停止・回収を同じ設定で試験する。許可済み launcher からプロセスを受け取る方式と、既に強制隔離されたホスト内からの起動は候補である。Windows の Job Object と sandbox、Linux の namespace・cgroup・process group は、それぞれ寿命・アクセス・離脱のどれを制御するかを実測する。

認証主体・利用権、実際の課金原資と旧経路の排他、未確定曝露の共有も配備ごとに証明する。YAML、任意 UUID、事前の boolean、Fixture の成功は有効化証拠に使えない。
