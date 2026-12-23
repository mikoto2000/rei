# 8-F　隔離実装・評価・受領・Git

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

[既存の公開設計](../agent-delegation-phase1/phase1-f/workflow-and-rollout.md)に沿う。利用者は「差分を検査できた」「独立評価済み」「受領した」「commit 済み」「merge 済み」を別々に確認する。

## 実装者の選択

| 案 | 再利用と不足 | 判断 |
|---|---|---|
| 旧 Codex / Claude Adapter | [ExternalAgentDelegationService](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java).implement / executeSpecification の Proposer は提案取得、ホストが検査・適用。旧認可・プラン・CLI 契約で実行し、[IsolatedImplementationService](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java).implementAdmitted はテスト後 commit まで進む | 互換入口を独立維持。関数全体を呼ばない |
| 新 Codex CLI / Claude / App Server / Plan HTTP | 現能力は限定レビュー。提案 schema、外部公開、編集能力、内部再試行・課金を個別に実証する必要がある | 初回は実行不可。RPC や CLI が存在するだけでは書けない |
| Copilot | 固定資料の単発のみ | 専用の実装能力は 10-F |
| v1 Rei Local + ホスト適用 | 既存の Role、結果検証、共有枠を使い、限定した提案成果を検査できる。新しい提案用 Role と host 側の適用・分離したテスト能力が必要 | **初回候補**。実装者へ shell、直接編集・Git・テスト起動権を与えない |

F1 は既存の [ImplementationRequestService](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java) と [ImplementationRequestRepository](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestRepository.java) に新 owner の revision / phase 操作を加える。旧仕様・hash・由来メッセージ・実行 envelope・authorization・receipt を継承できる構造にする。旧 AUTHORIZED の自動許可や PARENT_LLM 評価を新操作の決定に読み替えない。F2 は [ImplementationProposal](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationProposal.java).apply、[GitPatchInspector](../../src/main/java/dev/mikoto2000/rei/core/GitPatchInspector.java).capture、[SelfPatchReviewService](../../src/main/java/dev/mikoto2000/rei/core/SelfPatchReviewService.java) の検証・固定テストを段階別に利用する。F3 は独立評価と受領、F4 は人の個別 Git 決定。共通の権限検査・停止・台帳を迂回する Workflow engine を置かない。

## 状態と成果

| 段階 | 前提、不可変記録、次の操作 |
|---|---|
| REQUESTED / NEEDS_CLARIFICATION | 仕様と acceptance criterion ID、依頼者、由来の review / finding を C に起票。曖昧なら質問し停止 |
| PLANNED | canonical spec、Project / principal / Session、repo 実体・root、base ref と SHA、編集許可ファイルと元 hash、禁止面、隔離領域 ID と作成規則、Role / Profile / Policy・実効権限、テスト recipe と環境 digest、予算、期限、評価方針と期待成果を版付き plan digest に固定 |
| APPROVED → RUNNING | 人の approve-run と現在権限、残枠、claim 後にのみ専用領域を作成。許可した既存テキストから固定入力を作り、別の子 Run で提案を受領。owner・lease・base 再検査後、ホストだけが適用 |
| PATCHED → TESTED | 変更セットと manifest、差分と tree を固定し、承認済み recipe のみ実行。ログを保護し結果、終了理由、未実施も記録。テスト後に全対象を再照合。不一致、失敗、未知は受領不可 |
| FROZEN → EVALUATED | artifact digest に plan、base、正規化した path・mode・新旧 blob ID、差分バイト、tree ID、テスト recipe / 結果とログ digest、実装者と Attempt を含める。独立評価はこの値へ署名対象相当の検証可能な記録を結ぶ |
| ACCEPTED / REJECTED | 必須テストと独立 PASS が揃えば、人だけが artifact と評価版を照合して受領可能。却下は変更要求の新 revision。評価結果を書き換えない |
| COMMIT_CLAIMED → COMMITTED | 受領と別の commit 承認、期待 ref・head、artifact を確認。確定 commit OID と履歴を記録 |
| MERGE_CLAIMED → MERGED → RECONCILED | merge 専用決定、source・target と保護条件を照合し、期待した統合結果と DB の一致を記録。push は含めない |

仕様、基準 SHA、Profile、範囲、検証条件の変更は旧発行を閉じて再 plan・承認。変更後の差分や再テストは新 artifact 版、再評価と受領を要求。旧 digest の未使用決定を失効させる。承認や claim を取り消して既に生じた副作用を消さない。

## Worktree と検証主体

- 専用 repo identity と host が生成した worktree ID、canonical path、専用 ref、作成時 base、所有者と claim epoch を先に記録。既存 root、他 Worktree、既存ディレクトリ、リンク・junction・管理外 Git dir を拒否。原作業ツリーの dirty 変更、設定、認証領域をコピーしない。未登録・競合中・所有不明なら保留。
- 作成・編集・テスト・cleanup ごとに同じ owner とファイル実体を照合し、排他 lock と lease を再確認。lease 失効だけで実行中プロセスや Git の完了を推定しない。テストは別の使い捨て実行領域と最小環境で実行。コード・ビルド定義・hook・filter・submodule・外部通信を未信頼とし、親や他領域、共用 Git metadata、秘密へのアクセスを OS で遮断できない構成は実行不可。
- 既存 manifest 内の bounded text 置換だけ。パス逸脱、権限変更、バイナリ、想定外の untracked / ignored、相違する hash は拒否。外部出力をコマンドに使わない。テスト回数・wall time・プロセス量・stdout/stderr・ネットワークを制限。停止は採否を閉じてからプロセス回収、終了証拠不十分なら HELD。
- cleanup は成果・ログの保護を確認し、元 owner、実体、lease、dirty、未受領・未マージ、別利用者の変更、監査 hold を照合後に個別許可。失敗時に reset / 強制削除しない。旧 JSON receipt と `.merge-claim` を残す。

## 独立評価

[AcceptanceEvaluation](../../src/main/java/dev/mikoto2000/rei/externalagent/AcceptanceEvaluation.java)、既存 C.implementation_acceptance_evaluations の criterion と根拠を利用する。機械テスト、親コメント、独立評価、人の判断には別の provenance を持たせる。現行 [DelegationDefinitions](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationDefinitions.java).Role は成果・必須能力、Profile は type・接続・model・account・route、Policy は許可範囲を与えるが、異なる ID だけでは評価者の独立性を証明できない。管理側に実装担当と評価担当の実効主体・モデル・共有環境の関係を登録し、基準を満たす版を承認対象に追加する。管理者の評価用 Role / Profile allowlist から、実装者と別の登録評価主体、別の Run・会話・モデルコンテキスト、変更できない Policy の評価者をホストが選定。別名 Profile や自己選任を拒否する。独立性の証明が取れなければ保留。[確定した P8-U1=C](confirmed-decisions.md)を適用する。

評価者には仕様・基準・固定差分・テスト結果の read-only コピーだけを許可。公開範囲や課金が変わる評価は独立の認可・承認・予約と Attempt が必要。各基準の verdict / 根拠 / 欠落、評価者、成果 digest を保存。再評価は旧版を残し、新決定を発行。失敗を除外する評価者の自動差替えは不可。矛盾・不足は人に保留を提示し、単なる受領入力で PASS にしない。

## R61 選定と実効モデルの再照合

### v1 の評価設定

[DelegationConfigLoader](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java) の v1 で以下を受け付ける。評価用 Agent が参照する Policy の制約として使用する。Role は評価の職務と必要能力、Profile は選択モデルと接続、Policy は制約を持つ。候補ごとに弱い Policy を探せないよう、依頼側で評価に使う共通の最低条件を**候補比較前**に固定する。

```yaml
# policies の一要素に加える部分
evaluation:
  model-diversity: preferred
```

有効な既存 Policy で任意の evaluation 節全体を省略した場合だけ preferred。節内欠落、null、未知値・キー、重複は validate / reload 拒否。必要な Policy・管理設定・登録の欠損や読取失敗は新規評価を停止する。管理者最低条件、依頼時の固定条件、現在の条件、各評価用 Policy の最強を採る（allowed < preferred < required）。管理下限への明示的な緩和要求は診断して拒否し、省略時も管理下限を維持。管理設定変更で既決条件は緩まない。

| 実装と評価の関係 | allowed | preferred | required |
|---|---|---|---|
| SAME | 可 | 次順位 | 拒否 |
| DISTINCT | 可 | 優先 | 可 |
| UNKNOWN | 基本条件成立時のみ可 | 基本条件成立時のみ次順位 | 拒否 |

### 選定、発行、完了

1. 登録版から評価担当を列挙。実効主体・権限管理者の関係、別 Run・新規コンテキスト、独立した読取専用 Role、実装者が変更できない範囲を検査。本人の別名、同一の実行主体、不明な独立性は除外。認可・有効な Profile / Policy / Capability、明示モデル利用権、固定公開資料、予算、課金原資、残期限を満たす候補だけ残す。
2. [証拠と比較規則](backend-capability-matrix.md#r61-実効モデルの証拠)を適用。required 未達は除外。共通条件が preferred なら DISTINCT が先、残りは同順位。allowed は関係に順位を付けない。適格な候補内で管理者の固定優先順、次に不変の評価者 ID のバイト順。個別のより強い制約も守る。候補版、除外理由、比較根拠、選定順を保存。preferred で SAME / UNKNOWN を採った場合は適格な DISTINCT がなかった理由を記録。候補なしは保留。上限不足や失効でも自動降格しない。
3. 評価計画・承認 digest に実装者・実装 Attempt と実測証拠、選定評価者・Role・Profile、Policy 版と実効条件、選定理由、予定モデルと比較結果、証拠の版・期限、artifact digest、基準 ID と本文 hash、公開範囲、予算、Backend・宛先・登録世代・原資・期限を含める。評価用の別 Attempt・認可・予約に固定。発行直前に同じ決定と現在条件の積を照合し、変更で不成立なら停止。
4. 完了時に全呼出しの実測、主体、基準、artifact、資料範囲、権限と期限を再確認して比較を追記。UNKNOWN を許せるのは実行認可されたモデル同士の**由来の関係だけ**。予定外モデル、fallback、認証世代変更、証拠矛盾、必要な実行証明欠落は全段階で不採用。required で相違が証明できない結果は PASS 不可。既発行の会計と不適合の証拠は保存。
5. 人の受領、commit、merge の各決定・実行時にも元の評価版と証拠・現在条件、成果を照合。既決定の条件と異なる場合は保留。再評価は理由を伴う別の人間決定・新評価版。旧 verdict と全根拠を残し、不利な結果の自動引き直しや別経路への切替を禁止。

## Git の確定と片側障害

1. 旧 merge の CREATE_NEW は二回実行抑止に使えるが、対象の変更との競合は別問題。新経路では **専用の detached 作業領域と管理 ref** を使う。保護 branch、PR 必須先、他者が checkout 中の ref、symbolic ref、lock を共有できない repo は更新しない。通常の利用者 checkout に対する直接 merge を提供しない。保護判定を plumbing で迂回しない。
2. commit は expected source ref / old head = 固定 base、対象 tree、作者・メッセージ規則と artifact へ決定を束縛。merge は別に expected source head = 確定 commit、expected target head = 承認時 base と target ref を固定。初回は対象が未進行で親関係・統合 tree が一意な構成に限定。競合解決や自動 rebase をしない。
3. 業務操作 ID、旧新 OID、親順・tree・メッセージ・作成情報、保護版、決定と epoch を保存する。変更意図と一回 claim を先に確定し、DB から独立した排他的証跡を作る。承認した内容で生成予定 OID を確定できない方式は不可。オブジェクト作成と ref 公開を別々に記録する。[commit-tree](https://git-scm.com/docs/git-commit-tree) 相当の生成後、実 OID・親・tree を照合する。
4. 発行時に現行承認・保護条件を再検査し、[update-ref の transaction](https://git-scm.com/docs/git-update-ref) 相当で source の期待値検査と target の old → new CAS を一括する。commit 時は専用 ref が対象。merge は承認済み二親と結果 tree を照合。保護・checkout 状態をその間固定できない構成は停止。適用後に結果と監査を保存する。
5. 外部成功後に停止したら人の reconcile で同じ claim、実 ref、親・tree、実行記録を照合。期待 new と証拠が一致なら結果だけ補記。old のままでも未実行とは限らない。別 commit や ref の巻戻し、証跡不足は UNKNOWN を保持。作り直し・再 merge・強制更新を拒否。受付重複は現状態を返す。

各段階の照会・停止は [CLI](cli-and-tool-contract.md)、障害注入は [F 群](test-strategy.md)。計画・提案の成立だけでは F 完了としない。隔離済み Fixture で受領後の二段階の Git 操作まで通し、実配備の能力とは分けて報告する。

## R62 既存契約との比較

比較対象は旧実装依頼・直接実装とそれぞれの提案者。レビュー固有機能を実装の既得能力に含めない。右列は設計時の計画。[実装後の経路別比較](implementation-progress/phase-08-f.md#r62-の経路別比較)を優先し、同等性は入口・利用者・配備ごとに確認する。

| 能力 | 現行の到達点・根拠 | 8-F 限定経路と残差 |
|---|---|---|
| 仕様・要求 | ImplementationRequestService は仕様 hash、版、由来、許可パス、基準・recipe、認可、claim を保存。直接入口の条件は別。[ImplementationRequestServiceTest](../../src/test/java/dev/mikoto2000/rei/externalagent/ImplementationRequestServiceTest.java) | 既存要求を参照して新 revision に個別承認。自動許可・既決定を移さない |
| 提案・編集 | [CodexExternalAgentExecutor](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/CodexExternalAgentExecutor.java) と [ClaudeCodeExternalAgentExecutor](https://github.com/mikoto2000/rei/blob/d9253a2de31bfcae5ebd0184197bdf313210167a/src/main/java/dev/mikoto2000/rei/externalagent/ClaudeCodeExternalAgentExecutor.java) は構造化提案。ImplementationProposal.Edit の path、expectedSha256、replacement をホストが検査。[ImplementationProposalTest](../../src/test/java/dev/mikoto2000/rei/externalagent/ImplementationProposalTest.java) は全 baseline・二件目の公開失敗も検査 | Local から同じ限定置換を受け隔離適用。旧 CLI の選択・出力・予算を代替できるとは限らない |
| 新規・削除・移動 | 既存 regular file と固定 manifest が必要。この提案形式に作成・削除・rename はない。空文字置換は削除ではなく、内部 Move は書込み処理 | いずれも拒否。旧にこれらがある前提で拡張しない |
| テスト | IsolatedImplementationService の作業領域で管理者 recipe と SelfPatchReviewService.verify。[IsolatedImplementationServiceTest](../../src/test/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationServiceTest.java) が失敗・想定外ファイル・汚れを検査 | 分離した使い捨て環境。旧 recipe ごとに依存物、再現性、出力、隔離の差を照合 |
| 評価・受領 | 客観結果、別保存の PARENT_LLM、READY_FOR_APPROVAL と明示 merge。現行の成功を新しい受領に転用できない | P8-U1=C の独立評価と人の受領を追加。旧評価・判断・受領に相当する証拠は種別を変えない |
| commit | 旧は技術検証後に専用作業領域で commit し receipt を保存。新方式の事前 commit 承認・claim を旧に仮定しない | 人の受領後に別承認、管理 ref 限定 CAS。生成順序・対象に差 |
| merge | 元の clean な親で指定 hash、owner、基準、作業領域の再検証と .merge-claim、--no-ff。競合後の状態も残る | 別決定・保護検査・両 ref の期待値で管理対象のみ。一般の checkout へ統合不可 |
| Runtime・Session | [CodexImplementationAdapterTest](../../src/test/java/dev/mikoto2000/rei/externalagent/CodexImplementationAdapterTest.java) は read-only と共有予算、[ClaudeImplementationAdapterTest](../../src/test/java/dev/mikoto2000/rei/externalagent/ClaudeImplementationAdapterTest.java) は Tool-free と永続化なし。Codex 実装は新規 ephemeral 要求で外部 Session 指定拒否。Claude 実装も新規。旧レビューの継続は別契約 | Local の新規 Run のみ。旧レビュー Session、履歴、参照・継続権は元 owner が保持 |
| 認証・課金 | 旧 Codex は既存 CLI の環境・登録を個別確認。Claude 旧は auth status で claude.ai 購読を確認。Phase 7-B の API 専用経路とは異なる | Local 登録・利用枠を別確認。購読を API、旧環境を別原資へ暗黙移行しない |
| 停止・復旧・保全 | 既存 request の不明・再起動時の receipt 照合、Worktree・commit・merge claim と未統合成果。旧に存在しない証跡を成功扱いしない | R56・R57 と個別 Git claim。未受領・却下・未マージ・副作用不明を元の権限で照合可能に保つ |

**四判定を別欄で提出する。** 限定実装 PASS は要求から実際の分離テスト、独立評価、人間採否、両 Git 操作、障害復旧までの製品経路と非回帰を必要とする。配備の READY / NOT READY / UNVERIFIED は実効能力の証拠で決める。同等性は全契約の実証で PASS、差があれば PARTIAL、未調査は UNVERIFIED。撤去は [Phase 9 の正式ゲート](../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md#r62-経路別の切替と撤去判定)でのみ GO。現時点は限定設計、実機未検証、比較上の差あり、撤去 HOLD。

## 8-F 独立レビューの反映

[独立評価の基準別根拠と改版手順](implementation-progress/review-r103-r107.md) を適用する。前版の却下、消費、専有領域を保ち、次版は別の登録済み合成 repository と新しい本人判断を要する。
