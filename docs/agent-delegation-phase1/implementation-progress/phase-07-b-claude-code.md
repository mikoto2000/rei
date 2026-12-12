# Phase 7-B — Claude Code による固定資料レビュー

## 作業基準

[PR #690](https://github.com/mikoto2000/rei/pull/690) で Phase 7-A と R46〜R50 を統合した。base は `1f287bdcf1e9d2dc842bb1c3230aa028e0cc55dc`、head は `6c99a9471a85104a495c790d44b38800b5472deb`。Phase 7-A の `3f4faf35ad980db750cbf86dfd015dff69fd00af` は head の祖先。Windows A/B、POSIX、partition、静的解析、軽量 CLI、Native frontend、Native Rust の全8チェック成功後に通常の merge commit を作成した。fetch 後の `da2aea3c2b2195db899f0b9cfe8c8593bddb6a6b` と head のツリーは一致した。

## 旧経路

`/agent claude` のレビューは ExternalAgentReviewAdvisor と ExternalAgentDelegationService、ホスト Tool は ExternalAgentTools、エージェント選択は RoutingExternalAgentExecutor を通る。ExternalAgentConfiguration が ClaudeCodeExternalAgentExecutor と ClaudeCodeProcessRunner を組み合わせる。既存の実装・修正提案には個別の有効化条件と結果 schema がある。旧経路は公開対象を境界内から読み、隔離 cwd で版、help、購読認証を照合し、資料を stdin に渡す。API / cloud への切替を拒否する。任意の外部 Session UUID は同じ所有者の保存済みレビュー用で、Source root marker、履歴と実行種別の照合を要する。新経路に旧 Session、資格情報、作業ディレクトリを引き渡さない。[旧経路の運用](../../claude-code-reviews.md)

旧経路の固定範囲は ClaudeCodeReviewsTest の入力・購読・取消・モデル予算・履歴・Session 所有者、ClaudeImplementationAdapterTest の実装提案、ClaudeCodeExtensionsAdapterTest と ClaudeCodeExtensionServiceTest の設定を使って確認する。

## 採用する外部契約

設計時に参照した公式 native CLI 2.1.341 を固定する。Windows x64・Linux x64・Linux ARM64 の配布元はプラットフォーム別バイナリと SHA-256 を公開する。ARM64 の配布と DGX Spark 実機の動作確認は別の項目である。[固定版](https://github.com/anthropics/claude-code/releases/tag/v2.1.341)・[配布 manifest](https://downloads.claude.ai/claude-code-releases/2.1.341/manifest.json)

購読用 OAuth は Anthropic 自身のログインフローを使う。Rei が購読トークンを回収・代理保管する経路は提供しない。新しい登録の対象を運用者が管理する Anthropic API 資格情報に限定する。組織・利用権・モデル・費用負担・旧経路との排他は管理者が実証する必要がある。[認証の公式条件](https://code.claude.com/docs/en/legal-and-compliance)・[非対話 CLI](https://code.claude.com/docs/en/headless)
