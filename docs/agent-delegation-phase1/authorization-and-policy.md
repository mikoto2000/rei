# Phase 1-C 認可・承認・Policy

推奨案。許可は管理者の上限、Project と入口の制約、親の委譲可能範囲、Role／Profile の利用許可、今回のタスクと操作への認可をすべて満たして成立する。一つの許可が他の許可を代替することはない。承認者は実際の主体と承認権限を検証し、親 LLM、子、Backend の自己申告を人間による承認として使わない。[ToolPermissionGuard:17](../../src/main/java/dev/mikoto2000/rei/core/policy/ToolPermissionGuard.java#L17) [ExternalAgentAuthorization:10](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentAuthorization.java#L10) [ApprovalContinuationService:304](../../src/main/java/dev/mikoto2000/rei/core/policy/ApprovalContinuationService.java#L304)

| 決定 | 対象と消費 |
| --- | --- |
| 恒常設定 | 管理者の許容範囲と明示的な人間の許可。Project、Role、Profile、送信分類、期限・費用上限を設定できる想定。各操作で条件に合う有効な恒常許可は個別承認を要しない。実行計画との束縛と監査は維持 |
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

監査には参照、境界、マスク済みプレビュー、判定理由、digest の方式と版を保持する。資格情報、生の prompt・資料・環境変数を通常ログへ出さない。低エントロピーな機密内容の指紋も外部公開せず、内容参照はアクセス制御されたストアへ保存する。証拠に不足があれば停止する。[RunLlmConnectionFactory:344](../../src/main/java/dev/mikoto2000/rei/llm/RunLlmConnectionFactory.java#L344) [ChatGptSubAgentBackend:704](../../src/main/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackend.java#L704) [ChatGptSubAgentBackendTest:515](../../src/test/java/dev/mikoto2000/rei/subagent/ChatGptSubAgentBackendTest.java#L515) [ImplementationRequestService:398](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java#L398)

## 自動委譲の確定方針

| 利用場面 | 確定方針の適用 |
| --- | --- |
| 人間が Backend を明示 | その候補だけ検査。明示指定とは別に外部送信を認可する |
| 人間が Role のみ指定 | 承認済み既定 Profile を選ぶ。外部へ公開する場合は恒常許可を照合し、適用できなければ待機または拒否 |
| 親が Role を選択 | 親に付与された Role 候補と目的に限定。選ばれた Role で権限を広げない |
| 親が Profile を選択 | 初期は外部自動委譲を不許可。設定後は許可候補から自律選択・派遣できる。登録・課金先・モデル選択方式・公開範囲を操作毎に検査 |
| Goal / Scheduler / Dot | 事前承認された実行目的・Profile・Project・公開範囲・予算に限定。越境は待機に落として利用者に提示 |

[安全境界](security-and-capabilities.md) · [利用者判断](user-decision-points.md)

## U1 と R3 恒常許可

恒常許可を主体・Project・Role/SubAgent・Profile・認証登録・モデル選択方式・課金経路・目的・公開範囲・操作・予算・許可期間と実行期限へ束縛する。設定は初期無効。固定 Snapshot と動的公開は別に扱い、まず確認可能な固定・限定アクセスを対象にする。動的公開の恒常許可は実効強制と監査を証明できる範囲に限る。

Scheduler・Dot・Goal も同じ判定を実施する。決定種別、許可 ID／版、該当範囲、実行計画 fingerprint、各操作を監査に紐付ける。許可変更・失効後は発行前に停止し、受付済み外部処理は停止・照合を試みる。許可超過は、承認可能な場合だけスコープを確定して待機する。再開時に新旧版を照合し、Tool と外部送信の許可は個別評価する。U3、予算拘束の例外解除、独立した merge は別途人間の操作を要求する。個別の人間承認も管理者上限・必須能力を上書きしない。

外部発行の認可は操作種別ごとの限定 transport に組み込み、個別 Tool と外部 I/O は同じ発行証跡を管理する。 [R5〜R9](phase1-d/review-r5-r9.md)
