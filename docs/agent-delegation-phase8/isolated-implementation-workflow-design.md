# 8-F　隔離実装・評価・受領・Git

[既存の公開設計](../agent-delegation-phase1/phase1-f/workflow-and-rollout.md)に沿う。利用者は「差分を検査できた」「独立評価済み」「受領した」「commit 済み」「merge 済み」を別々に確認する。

## 実装者の選択

| 案 | 再利用と不足 | 判断 |
|---|---|---|
| 旧 Codex / Claude Adapter | [ExternalAgentDelegationService](../../src/main/java/dev/mikoto2000/rei/externalagent/ExternalAgentDelegationService.java).implement / executeSpecification の Proposer は提案取得、ホストが検査・適用。旧認可・プラン・CLI 契約で実行し、[IsolatedImplementationService](../../src/main/java/dev/mikoto2000/rei/externalagent/IsolatedImplementationService.java).implementAdmitted はテスト後 commit まで進む | 互換入口を独立維持。関数全体を呼ばない |
| 新 Codex CLI / Claude / App Server / Plan HTTP | 現能力は限定レビュー。提案 schema、外部公開、編集能力、内部再試行・課金を個別に実証する必要がある | 初回は実行不可。RPC や CLI が存在するだけでは書けない |
| Copilot | 固定資料の単発のみ | 専用の実装能力は 10-F |
| v1 Rei Local + ホスト適用 | 既存の Role、結果検証、共有枠を使い、限定した提案成果を検査できる。新しい提案用 Role と host 側の適用・分離したテスト能力が必要 | **初回候補**。実装者へ shell、直接編集・Git・テスト起動権を与えない |

F1 は既存の [ImplementationRequestService](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestService.java) と [ImplementationRequestRepository](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationRequestRepository.java) に新 owner の revision / phase 操作を加える。旧仕様・hash・由来メッセージ・実行 envelope・authorization・receipt を継承できる構造にする。旧 AUTHORIZED の自動許可や PARENT_LLM 評価を新操作の決定に読み替えない。F2 は [ImplementationProposal](../../src/main/java/dev/mikoto2000/rei/externalagent/ImplementationProposal.java).apply、[GitPatchInspector](../../src/main/java/dev/mikoto2000/rei/core/GitPatchInspector.java).capture、[SelfPatchReviewService](../../src/main/java/dev/mikoto2000/rei/core/SelfPatchReviewService.java) の検証・固定テストを段階別に利用する。F3 は独立評価と受領、F4 は人の個別 Git 決定。共通の権限検査・停止・台帳を迂回する Workflow engine を置かない。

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

[AcceptanceEvaluation](../../src/main/java/dev/mikoto2000/rei/externalagent/AcceptanceEvaluation.java)、既存 C.implementation_acceptance_evaluations の criterion と根拠を利用する。機械テスト、親コメント、独立評価、人の判断には別の provenance を持たせる。現行 [DelegationDefinitions](../../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationDefinitions.java).Role は成果・必須能力、Profile は type・接続・model・account・route、Policy は許可範囲を与えるが、異なる ID だけでは評価者の独立性を証明できない。管理側に実装担当と評価担当の実効主体・モデル・共有環境の関係を登録し、基準を満たす版を承認対象に追加する。管理者の評価用 Role / Profile allowlist から、実装者と別の登録評価主体、別の Run・会話・モデルコンテキスト、変更できない Policy の評価者をホストが選定。別名 Profile や自己選任を拒否する。独立性の証明が取れなければ保留。[評価者の選択肢](user-decision-points.md)を適用する。

評価者には仕様・基準・固定差分・テスト結果の read-only コピーだけを許可。公開範囲や課金が変わる評価は独立の認可・承認・予約と Attempt が必要。各基準の verdict / 根拠 / 欠落、評価者、成果 digest を保存。再評価は旧版を残し、新決定を発行。失敗を除外する評価者の自動差替えは不可。矛盾・不足は人に保留を提示し、単なる受領入力で PASS にしない。

## Git の確定と片側障害

1. 旧 merge の CREATE_NEW は二回実行抑止に使えるが、対象の変更との競合は別問題。新経路では **専用の detached 作業領域と管理 ref** を使う。保護 branch、PR 必須先、他者が checkout 中の ref、symbolic ref、lock を共有できない repo は更新しない。通常の利用者 checkout に対する直接 merge を提供しない。保護判定を plumbing で迂回しない。
2. commit は expected source ref / old head = 固定 base、対象 tree、作者・メッセージ規則と artifact へ決定を束縛。merge は別に expected source head = 確定 commit、expected target head = 承認時 base と target ref を固定。初回は対象が未進行で親関係・統合 tree が一意な構成に限定。競合解決や自動 rebase をしない。
3. 業務操作 ID、旧新 OID、親順・tree・メッセージ・作成情報、保護版、決定と epoch を保存する。変更意図と一回 claim を先に確定し、DB から独立した排他的証跡を作る。承認した内容で生成予定 OID を確定できない方式は不可。オブジェクト作成と ref 公開を別々に記録する。[commit-tree](https://git-scm.com/docs/git-commit-tree) 相当の生成後、実 OID・親・tree を照合する。
4. 発行時に現行承認・保護条件を再検査し、[update-ref の transaction](https://git-scm.com/docs/git-update-ref) 相当で source の期待値検査と target の old → new CAS を一括する。commit 時は専用 ref が対象。merge は承認済み二親と結果 tree を照合。保護・checkout 状態をその間固定できない構成は停止。適用後に結果と監査を保存する。
5. 外部成功後に停止したら人の reconcile で同じ claim、実 ref、親・tree、実行記録を照合。期待 new と証拠が一致なら結果だけ補記。old のままでも未実行とは限らない。別 commit や ref の巻戻し、証跡不足は UNKNOWN を保持。作り直し・再 merge・強制更新を拒否。受付重複は現状態を返す。

各段階の照会・停止は [CLI](cli-and-tool-contract.md)、障害注入は [F 群](test-strategy.md)。計画・提案の成立だけでは F 完了としない。隔離済み Fixture で受領後の二段階の Git 操作まで通し、実配備の能力とは分けて報告する。
