# 10-E　隔離 Session の明示継続と管理親

[設計・前提](phase-10-def-design.md) · [D](phase-10-d.md) · [R41〜R45](review-r41-r45.md)

## 操作と発行条件

通常設定と `/resume` は対象外。配布 Bean の launcher は隔離拡張を提供しない。v1 の通常 loader も Copilot と standing、auto-select の組み合わせを拒否する。以下は合成設置の組込み API と再現手順。

* `PlanShellExecutionTest#copilotContinue` では 10-C の本人の手動計画を承認・採用し、同じ Shell の `continueCopilot(selected, prior, task)` に元 Attempt と追加タスクを指定する。再提示や改竄から推測した履歴を採用しない。新計画の承認表示で元 Attempt、instance、Session、履歴 digest、タスク、資料、原資とモデルを確認し、新しい `/approval approve` と `/subagent run --plan` を要する。開示中、管理親、未採用、別 project/session、通常再試行には権利を渡さない。
* 継続は同じ boot の一回だけ。消費前に元の確定操作と S の Session 行、独立媒体の managed と op、元の承認期限・現在の制約を照合。保存資料と元指示を固定し、新しい発行の直前も元と新の承認、Profile、認証世代、登録、権限、lease と原資を検査する。新計画、予約と新 Operation の後に隔離プロセスを起動、再認証の照合を行い、別 instance と client turn に同一の完全な Session UUID を指定する。世代交替、新 payer、失効後の差し戻し、別名による独立枠は提供しない。
* SDK の `resumeSession` で pending 継続と transcript recovery を明示的に禁止。SDK が返す Session と `getMessages` を照合してからだけ send。制御 peer で確認した順序は user.message → assistant.turn_start → assistant.message → assistant.usage → assistant.turn_end → session.idle。単一 turn のこの六つの型付き記録を比較する。実サービスの順序保証や任意の過去履歴対応を意味しない。合成 peer の保存先は一時設置だけ。新規呼び出しに元 ID、同一 provider call、古い sequence や usage ID の再利用を認めず、再開後の世代と afterResume を記録する。会計 ID 等の証明がない元 turn は継続不可。手動 10-C は従来どおり未報告を UNKNOWN にできる。
* `#copilotParent` は検査用 loader、Copilot の隔離 launcher、明示モデルと許可口座、親専用の standing（parent-run、対象 project・role・agent・profile・目的・送信先・固定パス、root 当たり 1、通算 2）、人間の grant apply 承認が必要。正式な ParentBoot・checkpoint で受付を確定した親だけが dispatch を実行する。受付引数と command、子 ID、親予約、Grant debit、scope、発行印、採用と再投影を照合。モデル呼出し上限を保証せず一つの親予約を消費。将来の会話 Tool、Goal、Scheduler、Dot、DAG と D の追加開示には広げない。
* R41 の有限観測と停止、確認できない外部曝露の保持は共通。元 owner が attempt show / reconcile、budget usage / exposure でローカル照合し、親は root の停止と子への伝播を使う。自動復旧、新たな再認証、実行中の再接続、boot をまたぐ発行権の復元は拒否。プロセスの通常終了は既存 close。crash 後の自動 kill や残留 home の削除は行わず、元 worker・instance・独立証跡が不明なら隔離。旧 ID だけを使って回収しない。失効した未使用の継続情報のメモリ回収は boot 終了まで残る制限があり、長時間運用の前に上限・期限回収を要する。

## 検査と独立判定

開始 `5ea49e00c073c4f0d9219cedc13ec5214bb72408`。e-red の DISABLED、ea-red の POLICY_UNSUPPORTED を確認。e-resume 8/8、元承認も含む発行フェンスで e-fence 2/2。親の初回は S の touch を reader 接続で行って拒否された。正式な writer transaction を使用し ea3 は 4/4。再配送時に観測小計を 14 から 1 に戻した追加試験 ea-restore は失敗し、採用時の Session に対する再照合を追加した。正常系は再配送の callback 追加なし、1 root・1 reserve・1 debit・1 Operation・採用 1、再開前後は別の二発行、各 14 既知で課金不明。

独立担当の初回は NO GO。継続の会計 ID 再利用、Tool-free での toolCounts と finishReason の見落とし、元 op 単独欠落の 3 件。試験用別出力の初回は Launcher classpath 不備で未実行。修正後 e-review-red2 の 8 件が失敗。SDK 2.0.12 の UsageAccountingIdentity、AssistantUsageEvent に合わせ再開世代と本人の発行・相関証拠を検査。Tool 矛盾は会計記録後に拒否。同じ通知の二重充当は小計更新前に拒否。元発行印と親再投影の双方を強化し e-check は停止を含む 9/9。

e-all-rest 6/6、e-parent-proof 4/4。独立再レビューは静的と保存証拠で限定 GO、独立担当の再実行なし。指摘反映前の e-final は 126 件中 125 成功、配布物未指定の 1 Skip。静的検査 Spotless と Checkstyle は通過。修正後の 19 件を上記で確認した。全体回帰で再確認する。再現は `.\mvnw.cmd -o -Pfull "-Dtest=CopilotRuntimeTest,CopilotManagementTest,ParentActivationTest,PlanShellExecutionTest#copilot*" test`。実装・試験終点 `d26c7c05a268ec558d391d31304e09709f5390fd`。合成の同一 boot 明示継続と管理親の固定一件 PASS。実再接続、世代をまたぐ再認証、外部停止と回収は UNVERIFIED。E 全体 PARTIAL。新規の Tool-free 提案に限る F は GO。
