# Backend 追加・変更時の影響

以下は提案設計での変更範囲。共通 SPI の修正は、既存の表現で必須能力や信頼境界を正確に扱えない場合に限る。

| ケース | クラス・設定・Registry | Role / Policy / Workflow・親 Tool と CLI/Web | 検証 |
| --- | --- | --- | --- |
| OpenAI 互換 LLM 接続 | 既存 LLM 接続の登録。新プロトコルなら LLM 側 adapter。Backend Registry は変更なし | Role と Workflow は選択結果を読む。LLM 接続設定に新候補が見える | 接続固定、認証、モデル能力の既存テスト |
| Rei の別モデル | 同じ Rei Backend の Profile 追加。クラス・Registry はそのまま | 許可候補とモデル要件を検証。Tool/UI は共通 ID | 解決、必須能力拒否 |
| 同一 Runtime の別アカウント | Profile と登録を追加 | Policy に新宛先・課金枠を明示。既存承認を流用しない。UI では登録と宛先を表示 | 所有・アカウント束縛、セッション隔離 |
| 外部 Runtime の別モデル | 同じ Profile 種別の選択方式を追加または変更 | Role は必要能力のみ。新モデル／費用の束縛を承認。UI は catalog と観測を区別 | 不適合拒否、応答モデル不一致 |
| 新しい外部ハーネス | adapter、型付き config、起動 Bean、必要な capability / codec | 通常の入口は共通。Policy は公開範囲・実効能力を設定。Workflow は既存 Result を利用 | 必須契約と宣言した能力、接続先の安全境界 |
| Copilot SDK | `copilot` アダプター、Profile、SDK 境界。Registry は Bean を拾う | 所有・予算・snapshot 条件を選択。共通 Tool と API は型 ID で扱う | [Copilot の対応表](copilot-backend-mapping.md) の未確認項目 |
| モデルディスカバリー追加 | Phase 1-E の管理ポートに実装。run SPI はそのまま | CLI/Web/GUI は共通サービスで表示 | catalog、認証・権限、観測時刻、料金の分離 |
| 外部状態照会追加 | `ExecutionLookup` と立証可能な scope 登録。設定の有効化 | Retry を増やさず Reconcile で利用。診断の表示を追加し得る | 読取専用、再開しない、scope と相関 |
| Runtime 版で能力が変化 | descriptor・実効証拠・対応 adapter の版を変更 | 旧計画を黙って継続しない。候補不足は拒否。UI に証拠を表示 | 旧 Profile、許可・登録の失効、判定の差 |
| 既存 Backend 廃止 | 新規 Profile を無効化。保留確認後 Bean と専用設定を撤去 | Role の候補と恒常許可を更新。旧 UID を別 Backend に置換しない。一覧では非利用可を明示 | 過去の安全記録、未知の照合手段、通常 Chat 回帰 |

Registry は検索、新規 Runtime はフレームワークの外側、Role は業務契約を保つ。任意 class loading や SKU ごとの新しい共通インターフェースは不要。追加 capability は実効保証の差を既存の型で検査できるかを確認してから拡張する。
