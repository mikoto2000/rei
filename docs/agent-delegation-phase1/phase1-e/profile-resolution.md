# Profile・モデルの選択規則

## 解決順序

1. サーバーで principal、入口と Project/Session、親 Run または登録済み Job の所有を確定する。親 Tool の値で所有者を選ばない。
2. SubAgent ID を解決。Role だけの要求は、その Role を持ち主体が利用できる有効 SubAgent が一つなら解決し、ゼロなら `AGENT_NOT_FOUND`、複数なら `AGENT_AMBIGUOUS` とし許可候補を表示する。Role に直接 Profile を接続しない。
3. 明示 Profile、認可前に親が選択した許可候補、登録済み default の順に適用。default が利用不能でも自動切替しない。許可集合、Policy、アカウント登録、入口の自動選択権限をそれぞれ検査。Scheduler は保存した agent と Profile 選択制約を使い、Dot・Goal／DAG も同じ解決を通る。
4. 明示モデル override は登録の `allow-model-override` と Profile の allowed-ids、管理者の許可がそろう場合のみ。override がなければ Profile の `explicit/backend-default/runtime-auto`。要求 ID、解決後の選択方式、観測モデルを別記録。Runtime の既定・自動選択は課金経路と許容範囲を事前に拘束できる場合にのみ許可。
5. 認証登録、課金経路、用途別モデル、Role の必須能力、公開範囲、予算、期限を照合して計画を固定する。候補を表示した段階の結果には発行権がない。
6. 外部操作の直前に固定版と現在の上限を照合。能力喪失、登録失効、観測モデルの逸脱を検出したら後続を停止し、状態と費用を照合。別モデルや接続で続けるには新計画と再認可。

| 状況 | 診断と利用者ができる操作 |
| --- | --- |
| 明示 Profile 不許可／無効 | `PROFILE_DENIED` または `PROFILE_DISABLED`。許可済み候補を見せる |
| 既定 Profile 利用不能 | `DEFAULT_UNAVAILABLE`。認証、到達性、版のいずれを確認するか提示し、候補変更は明示操作 |
| 完全で有効な account catalog に ID が無い | `MODEL_NOT_LISTED`。型が手入力を許容し、管理者が別の信頼できる証拠を提供した場合だけ計画候補にできる |
| 一覧未対応／古い／部分 | `DISCOVERY_UNSUPPORTED/STALE/PARTIAL` を区別。登録済み手入力は許容方式の範囲で検証し、必須能力の証拠不足は `CAPABILITY_UNKNOWN` |
| 一覧にあるが能力不足 | `CAPABILITY_MISSING`。足りない要件を返し、Role を黙って弱めない |
| アカウントの期限・失効／課金先不明 | `AUTH_EXPIRED/AUTH_REVOKED/BILLING_UNVERIFIED`。元の登録別名で確認を依頼 |
| 承認後の変更 | `PLAN_STALE`。旧版の有効性を再評価し、新版を使うには新しいプレビューと認可 |

[設定のフィールド](configuration-design.md) · [管理・モデル取得](management-and-discovery.md) · [実行固定の前提](../phase1-d/execution-request-design.md)
