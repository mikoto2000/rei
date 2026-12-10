# Phase 3 — Local の縦方向実装

基準コード `c3659565fdb6004d4c560f91c3f5d5426a95b2b8`、前段 `1d7bf2056`。次段開始前の fetch で main の追加差分なし。

**PASS**。アプリケーションサービスから AgentBackend SPI を経由し、固定した接続で既存 SubAgentRunner を起動する。登録、Profile/Model の許可リスト、Role と Policy の積集合、必須能力を開始前に解決する。不変の計画は一度だけ dispatch でき、生成される認可済み要求はホストの実行パッケージ内で構築する。

既存 LLM Provider の pinned transport と BoundedToolLoop、ToolPermissionGuard、共有または単独 Run 予算、結果 envelope/schema、証跡・意味検証とイベントを再利用した。Local は既存の明示構成済み接続、無認証の loopback リテラル、確認済み Chat Completions/streaming に閉じた。既存 LLM の対話選択を変更しない。新しい caller の同一 Plan からの二重起動、未対応 Profile/能力、再委譲を拒否する。既存の手動・親 Tool・durable 経路はそれぞれ固有の回復責務を持つ。

契約・実 Runner・loopback HTTP fixture・停止と解放・既存承認・共有予算・通常 resume の Maven 対象 74 件すべて成功。実アカウントと外部推論は使用していない。Role 等の公開設定、管理・CLI、独立した停止の利用者導線は Phase 4 へ。Phase 5 の外部送信台帳は未導入。
