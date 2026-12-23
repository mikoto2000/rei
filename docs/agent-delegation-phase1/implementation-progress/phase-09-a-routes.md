# Phase 9-A　入口単位の同等性と移行候補

[診断と手順](phase-09-a-inventory.md)・[保全表](phase-09-a-storage.md)・[演習入力](phase-09-a-scenarios.md)

## 評価の単位

#717 のツリーと同じ実装を [旧入口の追跡](../../agent-delegation-phase8/current-implementation-inventory.md)、[6 Backend の能力](../../agent-delegation-phase8/backend-capability-matrix.md)、[R108〜R112](../../agent-delegation-phase8/implementation-progress/review-r108-r112.md) に照らした。[Phase 8 限定範囲](../../agent-delegation-phase8/phase-08-final-assessment.md)は正式完了。8-D 全体 PARTIAL、実配備 NOT READY、旧機能同等性 PARTIAL、撤去 HOLD。既存モデルの動作や接続、実際の利用者と配備数は調べていない。

各行を下表の経路ごと、さらに installation・Runtime 配置版・認証登録世代・支払主体・原資ごとに分ける。単一の適合結果を別バージョン、別名、別 Backend に流用しない。元の Project / Session / principal と Run・受付世代を必ず維持する。照合の運用責任はその設置の正規管理者、受領と新規の許可は当該本人に留める。表にない組み合わせは明示的対応なし。旧の選択肢がある場合は未代替、元々ない場合は NOT_APPLICABLE。

## 認証・課金と実行体

| 経路 | Runtime と世代を区切る要素 | 原資・認証と旧経路の関係 | 実行・観測と個別の不足証拠 |
|---|---|---|---|
| 旧通常チャット、旧 Local | 親 LLM Provider・モデル・接続と旧定義、子 Run | それぞれの接続世代・購読/API の証明を要する。モデル名から payer を推測しない | ToolPermissionGuard、現在権限、共有 Run、旧 checkpoint。通常 Provider の変更なし |
| 旧 /agent codex、ExternalAgent Codex | CodexExternalAgentExecutor、設定した executable と既存環境、機能検出 | 旧ログイン・設定・実モデル、Project/組織と支払者は別途照合。新登録への自動対応なし | ExternalAgentProcessRunner、旧予算、子孫停止・無活動期限、レビュー parser。外部停止・隔離・課金は別証明 |
| 旧 /agent claude、ExternalAgent Claude | ClaudeCodeExternalAgentExecutor、ClaudeCodeProcessRunner、保存 Session | 公式 CLI の本人の購読ログイン。API/cloud を除く。本人・作業範囲・継続の拘束あり | [R54・R55](review-r51-r55.md) により購読利用権と API 請求は個別決裁。代理 token 利用不可 |
| Rei Local | LocalAgentBackend、SubAgentRunner と実効接続・定義版 | 接続登録、Role/Profile/Policy、親 Run と子のモデル枠。親利用は Tool なし | 取消、子記録、部分会計。ホストから見る一購読を Provider 内部の一回とみなさない |
| Plan HTTP | 登録済み Plan の HTTP/SSE、固定入力と明示モデル | ChatGPT 主体・登録世代・経路。Plan の同一原資で旧・新と共有 | 操作の発行、SSE 終端、報告使用量。remote stop、replay、実口座は未確認。管理 multi Grant はここだけ |
| Codex App Server | 管理 Codex 配置、RPC、thread/turn | Plan 登録と同一原資を照合。インストール更新は再確認 | interrupt 受付と turn 終端を区別。累積値、追加開示は制御試験だけ。実 Runtime 追加開示は無効 |
| Codex CLI | [固定 0.162.1](phase-07-a-codex-cli.md)、管理実行体、専用 cwd/home、stdin と JSONL | 世代固定の Plan 登録と共通原資。旧 CLI との所有排他が必要 | 新規 thread、終端・exit・両 pipe の EOF、累積小計。旧認証環境や resume、直接作業を渡さない |
| Claude Code | 管理 2.1.341、専有 instance と Session | 登録 Anthropic API key の世代と明示モデル・BillingRoute。全 API 登録で `anthropic-api-shared` を共有 | result、exit、drain、部分報告と費用を区別。購読・継続未代替。Native 起動拒否 |
| Copilot SDK | [Java SDK 2.0.12 と Runtime 1.0.125](phase-10-a-sdk-and-runtime.md)、JVM 限定 | 登録世代、利用権、課金経路と支払主体。配備内で単一 payer に拘束 | abort、idle、後着観測、小計。旧 /agent に同名入口なし。改名と再登録の lineage、回収は[R41〜R45](review-r41-r45.md)の実証待ち |

管理外部5種は人の固定計画・資料の公開範囲、正規承認、予約、claim と witness、保護保存、検証・採否が共通。Plan HTTP の委譲許可を受けた親経路は用途・版・発火・共有枠も検査する。停止後の再採用・自動再発行なし。CLI の exit、ローカル停止、SDK の abort 受付は Provider 停止・精算の根拠にしない。使用量は別々の観測系列。厳密枠のない内部呼出回数・費用の推定禁止。

## R62 経路別の差

「外部旧二種」は Codex と Claude の各行に別々に適用する。「限定親」は [ParentBoot と元 Caller](../../agent-delegation-phase8/parent-host-contract.md) を使う明示組立で、Rei Local または固定 Plan HTTP が対象。production Host、OS 強制隔離、Native 実バイナリは前者が無効、後二者が UNVERIFIED。

| 入口と元 owner | 旧契約・保存と今回比較した能力 | 判定 / 分類 | 追加証拠・担当 |
|---|---|---|---|
| 通常チャット、/resume、cancel | ChatExecutionService、RunService、元 Session・checkpoint の継続。親の作り直しなし | NOT_APPLICABLE / HOLD | 9-B 復元対照。通常操作を維持 |
| 旧 /subagent 手動、v1 手動 Local | 元 owner の定義と履歴。新 Role・Policy と Local の受入れ。管理 ID は削除後も .local-owners が予約 | PARTIAL / HOLD | 9-B で R21、同一 ID の別定義、旧復旧先を確認 |
| /subagent plan・run、既存 Plan | PlanShellExecution と手動固定資料。外部5種は個別に成立。動的文脈・Session 継続なし | PARTIAL / HOLD | 9-B の承認世代、既存原資と発行履歴。旧 CLI と同じ配備とは限らない |
| 親 LLM、delegateTask、SubAgentTools | 旧 Tool と親 Run、StandingPlanDispatch。限定親は現在権限・停止版付き、全 Tool や全 Backend に適用しない | PARTIAL / HOLD | 9-B の親受領、R34・R68〜70、元 step 再配送 |
| Goal | GoalRepository の元開始。限定親は1〜16件逐次、別 Run 追加発行なし | PARTIAL / HOLD | 9-B の試行と再評価、停止、使用量 |
| DAG・並列 | DurableSubAgentRepository の graph・node と限定親予約。依存本文は後続 Local のみ。後続 Plan は順序だけ | PARTIAL / HOLD | 9-B の枝ごとの消費と受領順、動的 graph 未代替 |
| Scheduler | PersistentAgentScheduler、元予定と発火。限定親は固定1枠。boot を越えて発行権を再現しない | PARTIAL / HOLD | 9-B で R83 の due・再配送と旧 writer |
| Dot | DotDelegationService の依頼・投稿と元親。固定一名。POLL と HOST の混在、動的チームなし | PARTIAL / HOLD | 9-B で R88〜92 の lease・member・通知・再開版 |
| /agent、ExternalAgentTools、通常資料レビュー、再レビュー | 外部旧二種で review / reviewParallel / rereview、履歴と前回指摘。8-E は手動固定 Plan HTTP と独立評価・人間受領 | PARTIAL / HOLD | 9-B で revision、範囲と旧評価。R101 案B。自動解消不可 |
| Repository Review | 外部旧二種のリポジトリ文脈と実ファイル。8-E の申告 Git SHA は実体未確認 | NOT_EQUIVALENT / 未代替 | 9-B で履歴保全、10-F 等の実証後に再評価 |
| Tutorial Review | BeginnerReviewService・静的根拠・教材固有形式。固定指摘履歴が教材解析を代替しない | NOT_EQUIVALENT / 未代替 | 9-D まで旧出力・参照を維持 |
| continueReview、旧外部 Session | 旧保存先、owner、継続条件。固定一回の新規計画では引き継がない | NOT_EQUIVALENT / 未代替 | 9-B 保全、10-E 等で各 Runtime の再接続・権限実証 |
| 修正提案の**保存済み一件置換の束縛** | 旧 [ExternalAgentDelegationService](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java) の propose と 8-E の reviewProposal は同じ [TextChangeSetService](../../../src/main/java/dev/mikoto2000/rei/core/TextChangeSetService.java) で同じ Project、root、相対 path、前後 SHA-256 を NUL 区切りで束縛 | EQUIVALENT / 条件付き候補 | 9-B で C 内の ID を別々に維持し同じ digest を再照合。書込・枝刈り・承認・適用・複数編集は含めない |
| 直接実装 `/agent codex implement`、`/agent claude implement` | 外部旧二種の Proposer、既存テスト、専用 Worktree。8-F は合成 repo の Local 一置換、Host 検査、別主体評価 | NOT_EQUIVALENT / 未代替 | 9-B で旧成果保全。実環境では OS、recipe、隔離実証が必要 |
| 仕様起票・受付・評価 | prepareCodexImplementation / requestCodexImplementation、元仕様と previous、authorization・receipt。8-F は別業務版、明示判断 | NOT_EQUIVALENT / 未代替 | 9-B の owner、受領証跡。R106 案B、次版は別登録 |
| commit・merge | [旧 implementation 照会と merge](../../isolated-external-implementation.md)、IsolatedImplementationService の旧 receipt、期待 ref と claim。ManagedGit は合成 bare、別々の人間判断と公開証明 | NOT_EQUIVALENT / 未代替 | 9-B の実体、OID、到達性、元 owner による照合。自動再試行不可 |
| attempt show、stop、reconcile | PlanAttemptAdministration のローカル照会・停止。元応答を再取得する能力は増えない | PARTIAL / HOLD | 9-B で UNKNOWN・曝露、実効停止は11の検証対象 |
| 管理 Shell、Web API、MCP、Slack | DelegationCommands、既存 Tool と個別公開条件、RunRegistry。Tool 名一致で同権限にはならない。比較診断は JVM 管理入口のみ | UNVERIFIED / HOLD | 9-B で利用可能な旧 API と principal、9-C 以降に入口ごとに審査。未公開機能の追加なし |

## 候補の読み方と利用者判断

[R115 の三軸](review-r113-r117.md#r115独立した三つの判断) を個別に読む。C の照合結果は S の履歴が欠けても独立に表示できる。CANDIDATE には S の履歴と発行記録の確認が必要。

[Comparison](../../../src/main/java/dev/mikoto2000/rei/subagent/inventory/Comparison.java) の対象は保存内容の再計算だけ。C の全行が PROPOSED、上限 4,096、ID と Project が所定形式、ID 重複・Project 内 root 混在なし、前後・提案の digest が全件合うことを要求する。候補はさらに S40 または S43 の完了・新規起源・関連発行領域が空の限定入力で、所有不明、別名原資、参照不整合などの制止がない場合だけ。M/W 等が未提供でも C の独立した値の比較まで。設置と経路は常に HOLD。旧実行者の同一性、入力ファイル、権限と支払主体の確認を代替しない。

利用者判断 U1=B、U2=B、U3=B、U4=C、P8-U1=C を維持。9-A に追加判断なし。購読から API への変更、費用負担や許可の拡大、発行 owner 移管、機能差の受入れ、旧新規受付停止は対象者の明示判断が必要。Release U0/U1 のみ GO、U2/U3 は HOLD、U4 は HOLD・別承認。候補・保留・未代替とも 9-B で隔離保全試験の対象にできる。9-C への自動昇格なし。
