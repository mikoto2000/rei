# 親 Run を選択する Host の接続契約（R67）

適用範囲は[最終総括](phase-08-final-assessment.md)と[要求別の証拠](phase-08-evidence.md)を参照。設計上の候補と未選択の拡張は提供能力に含めない。

追加開示の権限は元の boot・root・応答先に限る。停止・復元後の診断から再生成しない。[親の停止と照合](implementation-progress/review-r93-r97.md#r93)

8-D の選択は隔離構成だけに許す。既存の親や member、Grant の選択を拡張しない。 [8-D の適用条件](implementation-progress/phase-08-d.md#範囲と信頼境界)

明示設置、元 owner での待機、停止と再開権限の公開順は[8-C4 の実装記録](implementation-progress/phase-08-c4.md#保存順序と停止)を参照。実環境 NOT READY。

[管理予定の次回許可](implementation-progress/review-r83-r87.md#r85-次回の実行許可)は生存中の同一選択に限定する。管理対象の登録・配送を外側の transaction で包まない。

8-C3 は [Host の責任](implementation-progress/phase-08-c3.md#host-の責任) に従う。本人のシェル、委任されたサービス、実行 worker を区別し、選択と現在性検査を既存の親の排他に接続する。

単独 DAG の [取消と発行の直列化](implementation-progress/review-r78-r82.md#r79)、[予約・会計の確定順](implementation-progress/review-r78-r82.md#r80) は他 Caller に権限を追加しない。

Goal Host の起票・停止は [R73](implementation-progress/review-r73-r77.md#r73)、予算移管の部分確定は [R75](implementation-progress/review-r73-r77.md#r75)、別 Caller との責務分担は [R77](implementation-progress/review-r73-r77.md#r77) を参照。

8-C1 の [限定接続](implementation-progress/phase-08-c1.md) は構成層が個別 Goal を選択し、独立 chat に限って選択を束縛する。未選択の Goal は汎用親 Host から権限を得ない。新しい既定 Bean は追加しない。

8-B の複数 Grant を使う Host は [全 writer の管理条件](implementation-progress/review-r68-r72.md#r68)を満たし、[管理者審査と実行 Policy](implementation-progress/review-r68-r72.md#r71)を別々に接続する。実行上限の変更も全 root の開始を凍結し、旧 root を閉じてから公開する。所有 lease の解放後は原資ごとの新しい版と再照合が必要。

**通常配布では無効。実環境は NOT READY。** 8-A の検証範囲は、制御した親からの単一 Standing Grant の Plan HTTP と Tool のない v1 Rei Local。[製品経路の検証](implementation-progress/review-r63-r67-verification.md)は、汎用 Host、実資格、実課金の検証を含まない。後続の Caller はこの文書を接続条件の正本とし、[確定判断](confirmed-decisions.md)と [R56〜R62](review-r56-r62.md) を引き継ぐ。

## 誰がどの Run を選ぶか

- 配備・認可を管理する信頼済みのアプリケーション構成層だけが [Host](../../src/main/java/dev/mikoto2000/rei/toolcontract/ParentCommands.java) を所有する。YAML、LLM、Tool 引数、クライアントの自己申告を登録根拠にしない。現在の本体には Host を生成する Bean がない。
- [ChatExecutionService](../../src/main/java/dev/mikoto2000/rei/core/chat/ChatExecutionService.java) は任意注入された場合に限り、Checkpoint 開始後、初回モデル前に候補を渡す。新規、非構造化、EXCLUSIVE、MCP 以外、project あり、子 session 以外、activeParentTask ありを全て要求する。この条件だけで許可しない。通常チャットの未選択 Run と通常の `/resume` は従来どおり。
- Host が元の Run、所有する project・session、人間の principal、永続 task、Checkpoint の開始世代と現在の lease を正規の保管元で照合する。8-A の principal は `local-shell` に限定する。サービス主体や任意のプロジェクトをこの値で代用しない。未選択なら null。選択済みの照合失敗は拒否し、他の Backend や旧経路へ自動移行しない。
- [RunExecutionContext](../../src/main/java/dev/mikoto2000/rei/core/stagnation/RunExecutionContext.java) の元の runId へ一度だけ bind する。失敗時は発行前に stop。登録前の停止には同じ元キーで stopBeforeOpen を使う。実行中は active callback に加え、owner、権限の縮小・失効、設定版、期限、現在の接続・モデル・利用条件を短時間で検査できることを要求する。callback は再入、停止完了待ち、外部 I/O を行わない。
- モデル前の step、応答の保護参照、元 ordinal と入力 digest を C（Checkpoint）の ParentOrigin に確定してから callback を許可する。S（storage.db）の root、admission、Attempt、操作は元 receipt で結び、採用済み応答版からのみ再投影・ACK する。人間承認と現在権限は独立して検査する。親の既存共有予約、Grant の累計、同一原資の曝露を別の枠で代替しない。

## installation の寿命

1. Host の構成層が migration 完了後の同じ StorageDatabase、対応する永続 Checkpoint の ParentOrigin、管理された独立領域から [ParentBoot](../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) を一つ生成する。両領域は相互に包含せず、一般ユーザー・子 Runtime の書換対象にしない。Tool 要求、Run、接続ごとの生成は禁止する。
2. [所有実体と照合条件](implementation-progress/review-r63-r67.md#r63)が成立し、起動時照合が完了してから利用する。Host は配備する管理サービスに同じ authority を登録し、設定変更との競合を防ぐ。旧 boot が登録中の交代を拒否する。S だけ、C だけ、独立領域だけの復元、所有記録の欠損、旧形式からの無証拠の更新は発行停止。手動で空の証跡を作らない。
3. 実行中は [権限と排他](implementation-progress/review-r63-r67.md#r64)を開始、予約、claim、採用、投影に適用する。設定 reload、無効化、route 変更、Grant 取消などは共通の変更入口で起票を凍結し、既存 root を閉じてから公開する。失敗しても旧 root の発行権を復活させない。
4. 正常終了、取消、期限、失効では親の共通停止を完了する。独立 pending、C の intent、S の停止 CAS と receipt、C の確認、done、子の配送状態を区別する。受付不能時に成功を返さない。Host 終了時は新規受付を止め、未完の root を閉じ、排他外で配送を確認してから close。close 自体は停止完了を証明しない。
5. crash 後は元の三領域と所有実体を検証して新 boot を開始し、旧 root を同じ停止版で照合する。既存配送のうち pending のみを処理し、旧 worker に開始権を戻さない。外部停止・課金停止が不明な操作は UNKNOWN、未確認曝露、既知使用量、元の予約・debit を残す。再接続、再発行、別の Run への付替えを行わない。
6. 所有者限定の[診断](cli-and-tool-contract.md)で root・受付・停止版・子配送・採否・usage を照合する。未選択、所有権不明、失効、能力未実証、証跡不整合、停止未確認を運用上区別する。所有権不明なら発行を閉じ、元の信頼領域で証跡を保全し管理者が照合する。診断権を再発行権へ変換しない。

## Local の能力証明

`parent-single-subscription` は、信頼済みの接続実装が指紋と版を固定し、以下を試験した組合せだけに付与できる。一般の Local 接続には付与していない。管理者の任意文字列やモデルの返答は証拠にならない。

- 実際の transport、scheduler、interceptor まで追跡し、購読開始は非待機、元の親予約で一購読、停止後に遅延開始なし、再購読・retry・暗黙の再送・別接続への切替なしを確認する。subscribe 呼出数だけから Provider の発行数を推定しない。応答待ちは排他外。開始時にブロックする接続は対象外。
- `rei-local` の Tool なし、直接の未承認送信・ファイル変更・再委譲なし。Tool 応答を検出したら採用を拒否する。事後検出を事前制限の代用にしない。
- [使用量の契約](implementation-progress/review-r63-r67.md#r65)を接続単位で別に実証する。一購読の証拠は累積方式・最後の報告の完全性・厳格な token 上限を証明しない。partial、欠損、取消、エラー時の観測を元 child へ残し、停止後の成果を採用しない。
- [ParentFixture](../../src/test/java/dev/mikoto2000/rei/subagent/delegation/ParentFixture.java) は永続起票と明示 bind を行う試験用構成。実際の Host 選択、実接続や Provider の一回性を証明しない。

## 後続 Caller の着手と受け入れ

8-A の最終独立レビューと main 統合後、[ロードマップ](implementation-roadmap.md)の各前提を満たす順に扱う。着手前に正規の owner・永続起票・選択条件・失効通知・予算・能力証拠の提供元を特定する。受け入れでは正常な一回の起票と、再配送、別 owner、権限喪失、未確認能力、停止との競合を実入口で試す。拒否時の発行・採用・消費増分ゼロを台帳で確認する。個別の ParentBoot や第二の実行台帳を作らない。

| 対象 | 各入口で追加確認すること |
|---|---|
| 8-B | 同じ root の二つの受付、親予約と Grant ごとの debit、口座共通枠・曝露の排他、別名による迂回拒否 |
| 8-C1 | Goal の正規起票・開始世代、元の親予算、停止後の旧 worker 拒否 |
| 8-C2 | 元 graph・node と安定受付、並列の残枠競合、別 node の成果流用拒否 |
| 8-C3 | 予定発火とサービス主体の対応、同じ発火 receipt の再配送で追加消費ゼロ |
| 8-C4 | Dot / Job の依頼者と固定 member、再配送と親停止の伝播 |
| 8-D | 追加送信ごとの開示・承認、開始と停止の直列化、親子の外部曝露 |
| 8-E | 業務 revision と受付、現在版への結果投影、旧版の拒否 |
| 8-F | 隔離実装、独立評価者と受領権、P8-U1=C、Git 操作の別の承認 |

## 実配備前に残る検証

管理 Host の製品配線、実 OS・FS と保護設定、強制終了・電断からの回収、実資格・利用権・課金経路、実際の Provider の発行と停止、Local の非待機開始・内部 retry・使用量が未確認。共有 FS、別ホスト、複製配備は対象外。Native バイナリ、ARM64、DGX Spark は未検証。確認できない構成は閉じる。実環境の有効化には別の判断を要する。

## Dot の受付と再開

[R88〜R91](implementation-progress/review-r88-r92.md) の順序を適用する。claim の独立保存は定員審査後の S transaction 末尾、実行権の公開は確定後。親の再開は queue、ADMITTED、enter の各境界で照合する。timer 取消の観測は C transaction 内で生存権限の失効だけを行い、Host ロック取得や DB 呼出しを禁止する。

## 固定資料レビューの手動受付

Grant を使わない一件の手動 slot、選択世代の再確認、既存停止フェンスの使用条件は [8-E の記録](implementation-progress/phase-08-e.md) を参照。

## 8-F の実装と評価

[実装と証拠](implementation-progress/phase-08-f.md#実行と証拠)の各 Local 受付は C の現在の RUNNING または EVALUATING だけを親の根拠にする。実装と評価で slot、親、子、認可と予約を分け、同じ設置の排他と停止契約に従う。Host は登録変更時に必ず epoch を進める。合成試験用の明示配線だけで、旧要求、親 LLM、レビューの受領には新しい権限を渡さない。

## 8-F 独立レビューの反映

8-F の [世代と停止権の契約](implementation-progress/review-r103-r107.md) を参照。本人の受付を証明できないときは、親停止を試みても成功と報告しない。C に未確認の停止意図があれば S の OPEN / CLOSED の双方で元の pending を検証する。
