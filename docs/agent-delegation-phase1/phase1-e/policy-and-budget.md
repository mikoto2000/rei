# 恒常許可・Policy・予算

## v1 の設定語彙と既定値

`scope` は `subjects, projects, roles, agents, profiles, auth-refs, model-modes, billing-routes, purposes` の各 ID 配列を受け付ける。省略は無条件の外部許可を意味せず、特に恒常許可の必須 scope は下記で要求する。Policy を編集しても管理者実効上限・ToolPermissionGuard・入口制約・Role 要件を広げない。

| 項目 | v1 の型と既定 |
| --- | --- |
| `access` | `data-mode: local-only | fixed-snapshot | snapshot-tool | dynamic-project | isolated-workspace`（既定 local-only）、`paths` は Project 相対の許可 glob（外部は既定空）、`max-snapshot-bytes` は整数（既定 1 MiB、管理者上限と積集合）、`tool-allow` はホストの登録名配列。`filesystem: none | read | isolated-write`（既定 none）。`shell/network/redelegate/inherit-approvals` は boolean（既定 false）。`network` は Runtime 内部の通信制約。提供元への推論送信は `data-mode` 等で別認可 |
| `approval` | `external: deny | per-run | standing`（既定 deny）、`side-effects: deny | explicit`（既定 deny）。standing が一致しない場合は、管理者が個別承認を許し安全性が確認できる操作だけ承認待ち、それ以外は拒否 |
| `limits` | `timeout`（`[1-9][0-9]*(s\|m\|h)`、既定 120s、最大 24h）、`host-parallel`（既定 1、範囲 1〜32）、`max-attempts`（既定 1、範囲 1〜8）。Role/SubAgent の timeout と既存 Run/Goal の残枠で狭める。Role 専用の step/repair は Role 側で指定 |
| `budget` | `{ units: { unitName: { mode: strict | observed, limit?, currency? } } }`。strict は正の整数 limit 必須、observed は目標値として任意。money の unit は minor unit の整数と ISO 4217 currency。許容単位は `attempts, llm-calls, tool-calls, tokens, host-seconds, external-seconds, external-concurrency, provider-quota, money`。未指定は親・管理者の既存ポリシーを継承。Observed を有効化するには明示的な人間許可が必要 |
| `standing-grants` | 各要素は `{ id, scope, paths, operations, expires-at, limits: { per-activation-attempts, lifetime-attempts } }`。外部 grant の scope は上段の全項目を必須、各集合非空、`paths` は固定資料の実効範囲、`expires-at` は UTC ISO 8601 instant。v1 では `fixed-snapshot/snapshot-tool` の読み取り限定。作成・変更は人間のプレビュー・承認で署名済み既存決定を有効化。YAML を書いた時点では承認済みにならない |

`paths` は正規化した安全な Project 内パスに対する制約で、symlink を解決して範囲を広げない。dynamic-project／isolated-workspace では実効 OS／Runtime の保証と個別承認を要求。公開範囲を適切に強制できなければ拒否する。固定 Snapshot の恒常許可に、外部の動的読取や書込を含めない。

```yaml
api-version: rei.delegation/v1
policies:
  - id: night-review
    access:
      data-mode: fixed-snapshot
      paths: [docs/**]
      max-snapshot-bytes: 524288
    approval:
      external: standing
    limits:
      timeout: 10m
      host-parallel: 2
    budget:
      units:
        attempts: { mode: strict, limit: 2 }
        tokens: { mode: observed }
    standing-grants:
      - id: nightly-docs
        scope:
          subjects: [job-night-review]
          projects: [rei]
          roles: [reviewer]
          agents: [nightly-reviewer]
          profiles: [plan-personal]
          auth-refs: [personal]
          model-modes: [explicit]
          billing-routes: [personal-plan]
          purposes: [docs-review]
        paths: [docs/**]
        operations: [dispatch, snapshot-send]
        limits:
          per-activation-attempts: 2
          lifetime-attempts: 20
        expires-at: "2027-01-15T15:00:00Z"
```

Policy 内上限と grant の範囲の積集合を計画に固定し、登録世代・課金を実行時照合。既定の自動委譲は、agent の `auto-select` が true で入口と親が許可され、さらに外部経路では有効な恒常許可が必要。人間の明示派遣とは独立。夜間 Scheduler／Dot に人間の決定を代行させない。監査には主体、grant ID と版、scope、計画 digest、発行 operation と決定理由を保存する。取り消しは明示操作で即時適用し、期限到来と同様に後続の外部送信を止める。

恒常許可の activation と累積台帳の正規契約は [R11](review-r10-r15.md#r11-恒常許可の累積枠) を適用する。Phase 5 の Plan HTTP は確認済み口座につき一系統に制限する。Phase 8 は同一口座の複数用途について、口座・管理者上限と既存曝露、個別 Grant、Activation、親 Run／Goal の枠、現在の実効権限を発行時に同時に強制できるかレビューする。[R34 の認可・予算条件](../implementation-progress/review-r33-r36.md#r34-同一口座の恒常許可)

## 予算の合成と運用

親 Run／Goal／DAG・Project・アカウントの原資は同じ reservation を相関して二重に費消しない。最も狭い適用上限を使う。Strict 必須の単位を Observed で置換しない。実装が外部内部の時間・費用を抑止できなければ、ホスト期限・試行・並列の強制可能な枠と、残りの観測枠を明示する。quota 取得で、サービス側の今後の総使用量や制限を推定しない。

| 表示・操作 | 意味 |
| --- | --- |
| `usage` | 確定、推定、不明を scope と単位別に表示。不明は null／「不明」。受領した増分／累積の照合と会計キーを維持 |
| `holds` と `release-hold` | 対象の不明記録・拘束・親枠を表示。運用拘束解除は権限ある人間の限定決定。実際の消費ゼロ、元 Strict の空き、停止を意味しない |
| `add-budget` | 一回性の人間承認で明示した別枠を作る。既存上限との関係、単位、期限、旧不明を表示 |
| `exposure` と `add-parallel` | ホスト枠、外部稼働、停止未確認、サービス上限を別表示。対象の未知曝露と版、追加枠、対象 scope、有効期限を固定して人間承認。Strict を維持する作業には適用せず、管理者・サービス制限と U3 を迂回しない |

[操作の構文と承認](cli-and-api.md) · [R1 の会計](../phase1-d/budget-integration.md) · [R8 の曝露契約](../phase1-d/review-r5-r9.md)

## Phase 2〜4 見直し

Local の `access.filesystem` は Runtime 直接アクセスを宣言する。`none` でも `tool-allow` で許可されたホスト Tool を通せる。`read` は要求として保持し、直接機能を持たない Local Backend の計画は拒否する。操作開始時に固定した Tool/予算と現在の Role、Policy、deny overlay、既存の ToolPermissionGuard の積集合を適用する。既存の計画に新しい Tool・宛先・モデルを付与しない。
