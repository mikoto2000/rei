# Live テスト運用と Copilot 段階移行

[10-D〜F の限定範囲](../implementation-progress/phase-10-final-assessment.md)では制御した別プロセスだけが追加開示、明示継続、管理親の委譲、固定提案に参加する。通常配備には公開しない。[実配備別の確認事項](../implementation-progress/phase-10-to-11.md)は能力ごとに判定し、共有原資と未確認の外部曝露を維持する。

[案C'' 統合後の開始・有効化条件](../implementation-progress/phase-09-to-10.md)を適用する。実 Runtime の追加開示と production Host は無効。切替完了、管理画面の表示、SDK の無認証起動から実行許可を推定しない。

10-D のホスト Tool は [8-D の有効化条件](../../agent-delegation-phase8/implementation-progress/review-r93-r97.md#r97) を SDK ごとに判定する。固定資料への承認は追加開示の承認を兼ねない。

通常 CI は stub、fixture executable、fake credential を使う。Live の提案 Env 名は `REI_DELEGATION_LIVE=1`、`REI_DELEGATION_LIVE_RUNTIME`、`REI_DELEGATION_LIVE_PROFILE`、`REI_DELEGATION_LIVE_MAX_ATTEMPTS`、`REI_DELEGATION_LIVE_MAX_COST`。既定値は未設定で skip。既存 credentials への自動 fallback、共有 account の自動発見、実行の retry は無効。外部アクセスを伴う metadata と推論は別の許可操作とし、runtime / profile / principal / route / model / project / TTL を実行前に一致させる。推論は利用者が別途明示的に承認し、cap 未設定・金額不明・通貨不一致・確認済み課金経路なし・残予算不足なら開始しない。認証・秘密・出力の取り扱いを専用 test profile に分離しマスクする。費用、試行数、cancel 結果、remote ID と未確定状態だけを記録対象にする。

| 検証 | 資格と実行条件 | 収集／停止 |
| --- | --- | --- |
| fixture | 開発者と CI。実 account や課金経路不要。 | 正常・欠損・unknown・cancel・cleanup を必須化。 |
| live metadata | 管理者登録済み RuntimeEnvironment と AccountBinding、読み取り allowlist、必要なネットワーク権限。 | metadata 起動回数と証跡を採取。認証要求や inference が出たら停止。 |
| live inference | 経路と principal ごとの明示承認、確定した budget と max attempts、隔離された入力。 | 先に小規模 smoke。同時実行 1。unknown は reconciliation、未承認の retry 無し。 |
| local integration | 現行 CI fixture。Tool 通信は deny 判定または stub。 | Result と持続状態を確認。 |

## Copilot A〜F

| 段階 | 進行条件 | 検証・停止 |
| --- | --- | --- |

| A 依存と起動 | SDK と Runtime を版固定し Java 25、Windows/Linux と ARM64、配布・更新・ライセンスを確認。spawned を先行し JVM 内障害を分離 | [既存調査](../copilot-sdk-fit.md) と [公式リリース](https://github.com/microsoft/copilot-sdk/releases) を照合。OS/JDK/version の fixture。 |
| B 管理 | Runtime 登録、auth status、diagnose、models、Profile 作成、能力表示 | status の transport call・process spawn が 0。default/refresh/offline と失効を試験。 |
| C 最小実行 | Tool-free または固定 Snapshot、モデル選択、明示認可、構造化結果、観測使用量 | authenticated principal と請求経路の証跡。停止と送信結果不明、上限が証明されない構成は診断のみ。 |
| D 限定 Tool | host callback、権限要求、固定 Snapshot の読み取り、operation ごとに認可 | 予期しない引数・別ファイル・別 principal・deny 変更の race を拒否。 |
| E 追加能力 | session 継続と再開、状態／結果の再取得、イベントと条件付き自動委譲 | lease と所有者、取消と重複イベント、durable grant・予算、provider 照合機能を capability 単位で確認。 |
| F 隔離実装 | 承認済み Worktree、artifact、ホスト検証、独立評価と人による受入 | P8 Workflow の gate と分離が揃った後だけ。失敗した能力に限定して停止。 |

最終工程まで延期すると基盤は SDK に引きずられにくいが、権限や停止の差を把握するのが遅れる。P4/P5 の管理・固定 Snapshot・共通台帳を実証後、A〜C を独立に先行する。D〜F は用途別の権限・分離と P8 の同等性を証明後に段階適用する。SDK API の存在だけで実効安全や厳密な課金額を判定しない。今回 live gate は実行していない。

## 実環境の有効化条件

実配布物・launcher・依存物・起動プロセス・登録・請求を一組の証跡に束縛し、差し替え時には再検証する。 [判断と検証条件](../implementation-progress/review-r37-r40.md#r40)。

[実環境の crash 回収、支払主体 lineage、運用証拠の追加条件](../implementation-progress/review-r41-r45.md)。

Codex CLI の標準配布は **NOT READY**。配備ごとに、許可・claim と実際の OS 隔離、停止中の stdin、子孫回収、モデルと発行回数の証拠を照合する。 [7-A レビューの有効化条件](../implementation-progress/review-r46-r50.md)

Claude Code の標準配布は NOT READY。固定版・OS 隔離、実認証・支払者・利用権、旧経路との排他、Provider 発行回数・停止・実請求と crash 後の回収には配備別の証拠を要する。[Phase 7 の運用](../implementation-progress/phase-07-b-claude-code.md)・[会計と移行](../implementation-progress/review-r51-r55.md)
