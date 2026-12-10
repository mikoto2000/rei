# Phase 1-C 認可・承認・Policy

推奨案。許可は管理者の上限、Project と入口の制約、親の委譲可能範囲、Role／Profile の利用許可、今回のタスクと操作への認可をすべて満たして成立する。一つの許可が他の許可を代替することはない。承認者は実際の主体と承認権限を検証し、親 LLM、子、Backend の自己申告を人間による承認として使わない。[ToolPermissionGuard:17](../../src/main/java/dev/mikoto2000/rei/core/policy/ToolPermissionGuard.java#L17) [ExternalAgentAuthorization:10](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentAuthorization.java#L10) [ApprovalContinuationService:304](../../src/main/java/dev/mikoto2000/rei/core/policy/ApprovalContinuationService.java#L304)

| 決定 | 対象と消費 |
| --- | --- |
| 恒常設定 | 管理者の許容範囲と明示的な人間の許可。Project、Role、Profile、送信分類、期限・費用上限を設定できる想定。個別送信への代用は利用者判断待ち |
| 実行認可 | 受付 principal と親の委譲能力、Job の目的、Role/Backend Profile の組を評価。自動実行は Job 作成者の確認済み許可範囲に束縛 |
| 外部送信 | 送信本文またはアクセスし得る範囲、宛先、認証登録、モデル方式、期限、目的、予算に束縛する |
| Tool／ファイル操作 | 正規化済み引数と操作種別を都度検査。継承は明示許可された一回性のある、対象・効果を狭めた付与に限る |
| 成果採用／commit／merge | 採否は成果 hash と検証に束縛。commit と merge の権限を用途ごとに評価する。merge は対象 ref、base、commit、patch hash、独立評価を確認 |

## 実行計画を固定する

| 承認用の束縛 | 確定する内容 |
| --- | --- |
| 所有者と対象 | 人間／サービス principal、Project の実体、Session、親 Run、論理委譲、Workspace と基準版 |
| 実行・宛先 | Role 版、Profile 版、Backend 種類とバージョン、実効 Runtime 設定、宛先識別子、アカウント参照と認証登録の世代、課金経路、要求モデルまたは明示された許容モデル選択方式 |
| 入力と公開範囲 | タスク、指示、コンテキストの fingerprint、正規化済みパス、送信方式、実際に渡す snapshot の順序・hash、動的アクセス範囲と対象分類 |
| 強制条件 | 実効 Tool・ファイル・ネットワーク・拡張設定、Capability の証拠と検証規則、上限予算・期限、結果スキーマ・検証要件、反復や分割で変化を許容する範囲 |

型付きの正規化形式を版管理し、曖昧さなく直列化して計画 fingerprint を生成する。承認は発行者、対象操作、計画、期限、承認世代と one-shot claim に束縛。固定 Snapshot は審査した保護済みバイト列から送信し、実ファイルを後から開き直して代用しない。外部送信直前に実効設定・登録世代・現行 Policy・対象の hash と所有 lease を再確認する。正当なアクセストークン更新では同一登録と宛先を再確認し、生値の変更だけで承認を変えない。別登録・スコープ拡大・宛先や課金経路の変更は新計画。固定モデルの条件と異なるモデルが観測された場合は、証拠を保存して後続の派遣と成果採用を止め、計画と課金経路を照合する。古い決定の使い回しや暗黙の別接続への切替を拒否する。承認待ちに Role／Profile が編集された場合、旧版を使う意図と現行権限を人間が確認できる場合だけ同計画を扱い、再解決した別計画には新決定を要求する。

監査には参照、境界、マスク済みプレビュー、判定理由、digest の方式と版を保持する。資格情報、生の prompt・資料・環境変数を通常ログへ出さない。低エントロピーな機密内容の指紋も外部公開せず、内容参照はアクセス制御されたストアへ保存する。証拠に不足があれば停止する。[RunLlmConnectionFactory:344](../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnectionFactory.java#L344) [ChatGptSubAgentBackend:704](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L704) [ChatGptSubAgentBackendTest:515](../../src/test/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackendTest.java#L515) [ImplementationRequestService:398](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java#L398)

## 自動委譲の暫定運用

| 利用場面 | 暫定推奨 |
| --- | --- |
| 人間が Backend を明示 | その候補だけ検査。明示指定と外部送信承認は別判定 |
| 人間が Role のみ指定 | 承認済み既定 Profile を選ぶ。外部へ公開する場合は宛先を表示して承認へ |
| 親が Role を選択 | 親に付与された Role 候補と目的に限定。選ばれた Role で権限を広げない |
| 親が Profile を選択 | 許可候補から提案のみ。外部・別アカウント・既定モデル運用の許可、送信承認を個別評価 |
| Goal / Scheduler / Dot | 事前承認された実行目的・Profile・Project・公開範囲・予算に限定。越境は待機に落として利用者に提示 |

[安全境界](security-and-capabilities.md) · [利用者判断](user-decision-points.md)
