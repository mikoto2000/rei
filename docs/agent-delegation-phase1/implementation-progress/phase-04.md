# Phase 4 — v1 設定・管理・従来 Shell

基準コードは PR #686 を含む `c3659565fdb6004d4c560f91c3f5d5426a95b2b8`。Phase 3 の終点は `92d8870d3`。統合検証前の fetch で main の追加差分なし。

## 結果

Phase 4 の機能ゲートは **PASS**。従来 Shell の `/subagent` に登録一覧・定義詳細、YAML ひな形・検証・reload、モデル metadata・状態、plan・run を接続した。新 ID が管理設定に存在する場合は Local の新しいルートへ一度だけ派遣する。既存 ID と明示された旧外部経路は既存入口に残る。CLI の新しい引数・コマンドは Picocli の Native 用リフレクションにも登録した。

設定を複数ファイルから読み、厳密な型・参照・重複・パス・容量を検査する。不正候補は以前の有効 revision とともに診断を返す。Profile 停止は YAML の設定ファイルとは独立して保存し、reload 失敗や再起動でも適用する。既存接続の metadata だけを使用し、offline、設定検証、ひな形、補完から外部リクエストや推論を開始しない。

`researcher`・`reviewer`・`document-editor` の [v1 サンプル](../../../config/delegation/local-review.yaml) が、旧定義の prompt、Tool、schema、step、timeout、repair、evidence、意味検証、親承認契約と一致することを確認した。実効 Tool では Local Policy の読み取り許可に絞る。

## 検証

- 選択回帰 **104 件成功**。Model discovery の初回・cache・再取得・offline、設定不正と last-known-good、停止の永続化、3 Role の等価性、YAML → Shell plan/run → 既存 Local Runner、取消、Run/Result、旧 API と resume を含む。
- 軽量 CLI の独立 reactor **224 件成功**。従来のリモート Web 管理と新設した従来 Shell のコマンドは別入口。
- loopback HTTP fixture、mock モデル、テスト専用 SQLite を利用。実アカウント・実課金・外部推論を伴う試験はしていない。

## この段階の境界と引き継ぎ

Local Profile は既存の名前付き、無認証の loopback リテラルで、確認済み Chat Completions/streaming に限定する。Tool callback は接続が対応を宣言した場合だけ使用できる。管理者がローカルと確認したサービスを指すことが前提。実行要求は従来 Shell の Project/Session 選択から所有者を固定する。使用予算は既存の Run を再利用し、Local の新規手動実行は同じ Policy で 1 件を上限とする。

非対応の実行・Policy 効果は型エラーまたは診断で拒否する。外部 Runtime、恒常許可の累積・費用・曝露台帳、動的自動派遣、再開や結果不明の外部照合、Workflow の新しい書き込み操作は後続。v1 の `auto-select` は宣言を検査するが手動 CLI だけを有効化する。Local Profile の操作に必要な管理機能は共有 Application Service に留め、Web・Native Client・親 Tool の新規実行入口は追加していない。

Phase 5 の計画は [限定 Plan HTTP の実装依頼書](../phase1-f/implementation-briefs/phase-05.md) を参照。この段階の Local 用保護を、外部送信台帳や durable deny の複数 Runtime フェンスの証明として使用しない。
