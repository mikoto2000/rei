# 8-C　Caller ごとの接続

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

各 Caller の固有責務と共通契約の適用範囲は[8-C4 の実装記録](implementation-progress/phase-08-c4.md#四つの-caller-の再評価)を参照。実環境 NOT READY。

管理対象の発火では [未起票と結果不明](implementation-progress/review-r83-r87.md#r84-拒否と不明) を分ける。当回停止と将来分取消を独立に扱い、[各検査点で先行回を照合](implementation-progress/review-r83-r87.md#r86-現在性と時刻)する。

8-C3 の [実装範囲](implementation-progress/phase-08-c3.md#現行動作と差分) に従い、通常の SCHEDULED と管理対象の ARMED を分離する。実行中の将来分取消と [R56 停止・照合](implementation-progress/phase-08-c3.md#停止と照合) を別に扱う。

単独 DAG の [Local のデータ依存と外部の順序依存](implementation-progress/review-r78-r82.md#r78) および [wave と枝の停止](implementation-progress/review-r78-r82.md#r79) を適用する。

8-C2 の適用範囲は[単独 DAG の限定 Host](implementation-progress/phase-08-c2.md)。C2・A1・B2・CX、R77 の試験と適用外の組合せは[統合と検証](implementation-progress/phase-08-c2-verification.md)を参照。

C1 の提供範囲は [R74](implementation-progress/review-r73-r77.md#r74)、Goal 配下の node 起票と依存解放の境界は [R77](implementation-progress/review-r73-r77.md#r77) に従う。

[R72 の接続境界](implementation-progress/review-r68-r72.md#r72)に従い、各起票者の永続キーと元の root・使用版を引き継ぐ。再評価や再配送で共有残枠を取り直さない。[現在の上限検査](implementation-progress/review-r68-r72.md#r71)を全発行に適用する。

8-A 以降の着手・受け入れ条件は[親 Host 契約](parent-host-contract.md)に従う。8-C1〜C4 は元の起票と主体ごとに再配送を照合する。8-A の local-shell をサービス主体へ転用しない。

[上位受付](upper-execution-and-activation.md)を共通に使う。既存の起票機能を有効なまま維持し、新しい委譲だけ個別に opt-in とする。表の右側は設計案。現行の通常 Run が利用できることは、その起票主体が新しい外部操作を発行できる証拠にはならない。

| 受付主体 | Activation / admission key | 親予算・Grant・能力 | 停止・復旧・結果と UNKNOWN |
|---|---|---|---|
| 人 / Shell | 受付 receipt / plan | 単独枠・単発人間決定、対応手動 Profile | 元 attempt で照会・停止。別計画への置換禁止 |
| 親 LLM のホスト | 保存ルート / step と slot | Run 共有枠。Local、許可済み Plan HTTP のみ | 親取消で後続を閉じる。結果版を同じ会話に一回投影 |
| C1 GoalLoopService | goal と開始世代 / stage・目的・保存 slot | Goal と Run の実原資を重複排除。Goal 主体を明記した Grant。Local / 条件付 HTTP | pause と停止を区別。Checkpoint と元 claim から照合、未知の必須子は BLOCKED |
| C2 SubAgentDagService | graph 元世代または親 root / graph と node | graph と祖先、並列、同じ発火枠。DAG を許す Grant。Local / 条件付 HTTP | 残り wave の予約を止め既発行を追跡。成果 hash を node 別に照合 |
| C3 AgentScheduleDispatcher | 確定した予定発火 / action 内の slot | 発火上限と有限の親 Run、Scheduler を許す Grant。Local / 条件付 HTTP | 予定取消と稼働中子停止を区別。履歴と通知へ保留を反映 |
| C4 DotDelegationService | 元依頼世代または親 root / request と member slot | 依頼予算と親残、固定 Role。Dot を許す Grant。Local / 条件付 HTTP | 受付、submission、検証、再開 intent を別記録。人に status を返す |

現行の parent-run 許可を Goal や自律主体へ読み替えない。新しい caller 種別と固有の拘束を管理設定・承認文・監査へ同時に追加する。未登録は拒否。既存親入力から実際の起票元を判定できなければ、より弱い一般親経路に落とさない。

## C1　Goal

1. [GoalRepository](../../src/main/java/dev/mikoto2000/rei/goal/GoalRepository.java).claim / beginAttempt と [GoalLoopService](../../src/main/java/dev/mikoto2000/rei/goal/GoalLoopService.java).run の間で、保存済み goal ID、開始世代、親 run と claim、stage、残枠を記録する。claim token は所有検査用で、再起動後のキーには含めない。[GoalChatGateway](../../src/main/java/dev/mikoto2000/rei/goal/GoalChatGateway.java).dispatch から子へ現在の委任証明を渡す。
2. Goal のモデル呼出原資を使用するなら `GoalDelegationReservations.Binding` を (attempt, ordinal, plan digest) で一意化する。prepare と Goal 消費を同じ C transaction で行い、commit 後の参照を S に記録。親 sharedLlmReservation が同じ Goal を内包する場合は二重に tryReserve しない。Run に独立上限があればその差分だけ別に予約する。現行 Binding の ordinal は 1〜16、max_tokens が有効な Goal の外部予約は非対応。収まらない計画は発行前拒否。
3. 受領済みの検証結果と証拠参照を進捗・stage へ渡す。既存の [GoalCompletionGate](../../src/main/java/dev/mikoto2000/rei/goal/GoalCompletionGate.java) とファイル検査が達成を判定する。LLM の自己申告を達成根拠にしない。使用量は終了後も元 receipt に反映する。
4. pause / wait は次の発行を凍結し、稼働中は保存済み停止方針で追跡。cancel は子の採用も閉鎖。resume / restart は Goal attempt、wait、Checkpoint、未確定操作を先に読む。旧世代未照合なら再評価のみ可、同じ副作用の retry・修復・新 stage は不可。人が reconcile しても消費と未知は消えない。
5. 合格は通常呼出と最後の一枠を競わせ、先行不明を挟む再評価でも重複発行ゼロ、達成判定・停止・履歴が維持されること。

## C2　DAG と並列

[現行 graph](../durable-subagent-dag.md) の排他 human Project Run、cycle・未知 node 検査、graph と子の M 内一括保存を維持。新 node の owner と依存リスト、必要成果と入力版を SavedPlan に固定する。親が Goal なら C1 の予約が必要。通常 DAG は単独で実装できる。

- wave の候補は「必須の先行全件が採用済み、期待 hash と一致、親が有効」の node に限る。受付を永続化し親残と同時数を先に確保する。順不同に完了した値は node ID と revision で一度だけ保存。集約は計画順とし、到着順で依存先を置換しない。
- 例として A と B は独立、C は A 必須、D は B 必須。A の UNKNOWN で C を保留。部分続行を許す既存方針なら B と D は親枠・Grant・口座の曝露・並列余裕を個別検査し続行できる。同じ飽和口座なら B も発行しない。失敗時停止設定は維持。部分終了を全体成功にしない。
- 現行 execute の UNKNOWN 集約と新規発行判断を分ける。親停止で未発行 wave を閉じる。resume は既存の正確な人間指示と revision が前提。新 execution UUID を生んでも完了分は参照だけ、RUNNING / UNKNOWN は先に台帳照合。M の結果だけが遅れたら採用済み投影を再生する。
- 合格は上記四 node の順不同と再開で C の誤解放ゼロ、D の重複ゼロ、共通枠不増。

## C3　Scheduler

[現在の timer](../persistent-agent-scheduler.md) の PENDING → 人の activate → SCHEDULED を保つ。[PersistentAgentScheduler](../../src/main/java/dev/mikoto2000/rei/temporal/PersistentAgentScheduler.java).claimDue の更新と同じ C transaction で schedule ID・schedule 設定版、元 due（UTC instant）、zone、保存済み発火世代と run を記録。世代は新しい予定を確定する scheduleNext で進める。一意な予定行に対する再 claim は既存 receipt へ戻す。実際の開始時刻は履歴。DST の重複ローカル時刻は instant で判別。イベント待機は event cursor / 保存済み受理記録を使い、推測で予定時刻を補わない。

- 現行 finish は COMPLETED の場合に限り残回数を更新し、interval は完了基準、cron は指定 zone の次回へ進める。遅延分をまとめる。RUNNING 中や復旧時に取り逃した件数分を発行しない。同じ Project / Session の同時 claim 制限を維持する。
- 予定の承認と外部自動委譲は独立。発火時と送信時に現在の資格・期限・残数を検査。枯渇・失効は拒否を履歴に残し、暗黙 retry や別 profile を禁止。既存の不確かな発火は人の reconcile まで保持。次回予約取消を実行中の外部停止と表示しない。
- 合格は二 worker、遅延・時差・再配信で同じ予定に receipt 一つ、通常 timer と待機再開の繰返し規則不変。

## C4　Dot と固定メンバー

[既存 inbox](../dot-polling-delegation.md) は外部が polling する。受信者の claim を Rei の推論発行 claim に変換しない。新案はホスト管理の委譲を明示した request に限定。登録した Dot 主体と request ID、Project / root / Session / 起票 principal、実行世代、メンバーごとの固定 Role allowlist を束縛。外部から任意の owner・Role・世代を受け取らない。同じ依頼を polling と Backend の両方に実行させず、受付時に配送方式を固定する。

- 現行の親待機・MCP 権限・公開 payload と結果検査を維持。登録済み Role の追加・Job の再作成で Grant lifetime や元依頼予算を増やさない。Goal 予約付き Run の既存 Dot 拒否を解除しない。
- 同じ submission ID と fingerprint は同じ receipt、別内容は競合。ホスト側も同一 slot で重複排除。保存時の PENDING_REVIEW は採用前。期限・取消・権限喪失後は相関済み証拠のみ保全し、公開・自動再開しない。dot_audit と既存イベントに安全な要約を残す。
- 人の verify / resume と dot_resume_intents を維持。Scheduler による既存再開だけで新しい外部 Activation を発行しない。合格は再配送しても通知と受領が一回、別 member の代理承認・停止後の採用ゼロ。動的チームは対象外。

C1〜C4 は DB、再配送の意味、検証可能な終端が異なるため別レビューとする。ローカル限定は A の後、外部自動委譲は B の原資検査を通す。C3 による新規定期発行と C4 の既存 timer 利用は独立。組合せは両方の合格まで閉じる。

## R56・R57 の適用範囲

全 Caller が [S の停止確定](persistence-and-recovery.md#r56-停止の確定と排他) と [受付](upper-execution-and-activation.md#r57-親の-tool-要求を固定する位置)を共有する。上の表の元キーを起票元の現在版と同じ transaction で command receipt にし、S で root、枝、slot に一意な admission と固定選択を保存してから子を発行する。Checkpoint がない Caller では元の予約、node、発火、依頼の永続版が step に相当する。同じ元キーで異 digest は競合。証明不能なら照会のみ。

親全体の停止は元 DB の slot 閉鎖から S root の確定と元 receipt 反映まで共通排他。枝だけの取消は同順序で S に当該枝の閉鎖版も記録し、発行・採用では root と全祖先枝を同じ transaction で検査する。他の枝を進められるのは全体停止がなく依存・予算も許す場合のみ。Goal の pause は可逆な発行凍結、予定取消は未来の発火禁止であり、確定した root 停止を解除できない。Dot が別 connection なら S 内でも片側更新を照合する。C/M への採用版反映は元の destination receipt で一回、閉鎖後の再配送は監査だけとする。

## 8-C の限定範囲

[四 Caller の再評価](implementation-progress/review-r88-r92.md#四-caller-の再評価) に従う。Dot は提出 1 件を人間が部分検証から再判定できる。親が再開できるのは採用と通知を確認した同一依頼に対し、別途人間が確定した READ_ONLY の受付だけ。Scheduler の発火完了で業務上の完了を代用しない。
