# 一件置換の整合点・復元と切り戻し

[補足計画](phase-09-proposal-rehearsal-plan.md) · [B01〜09](phase-09-proposal-scenarios.md) · [実行証拠](phase-09-proposal-verification.md)

**内容 PRESERVED、復元 ISOLATED_ONLY、旧 writer 排除 PARTIAL、切り戻し PARTIAL**。最新媒体を隔離して確認できる。復帰先へ発行権を移す操作は HOLD のまま。

## B04　同一整合点

[9-B 本体](phase-09-b.md) と [R118〜122](review-r118-r122.md) の [custody](../../../scripts/rehearsal/custody.py) と [peer](../../../scripts/rehearsal/peer.py) を利用。[検証器](../../../scripts/proposal/dual.py)がランダムな所有印を置く一時領域でだけ実施。試験用配置を設置前に決める。既存利用者の DB を受け取る引数はない。

1. S43 は親受付、計画・試行・操作・会計、固定資料・結果。C は旧レビュー、固定の job・イベントとその投影、承認・checkpoint、二つの Change Set。M も正規の空の repository を初期化して対象に含める。Git は合成未コミット試料のみ。設定、元資料、独立した所有印と証跡、資格登録の合成領域、実 witness 一式も一括対象。9-A 出力用には W を同内容で複製し、元資料の別コピー、control.json も監督用に置く。これらの補助コピーを製品の保護参照の証明には使わない。
2. 唯一の生成 JVM の正常終了を待ち各 SQLite を DELETE journal に閉じ、sidecar 不在を確認。監督側の最新 tip と全ファイル目録を固定。S の製品 lease と S/C/M の BEGIN EXCLUSIVE を同時保持してバックアップする。版 1〜43 連続完了、integrity_check、foreign_key_check、全表の列順・型付き値と重複数、空ディレクトリ、全ファイルの長さと SHA-256、コピー前後の一致を要求する。
3. 復元は停止中の原本と監督系列の最新点を再検査し、新しい隔離先を作成。所有印二名だけはコピー内部で hard link を再構成し、原本の inode を共有しない。全行・全媒体、二 UUID と双方の履歴を検査する。別配置では ParentBoot による起動が拒否され、親が未設定のままなのを確認した。
4. [9-B 元位置対照](../../../scripts/rehearsal/test_history.py)と同様に、元設置で S・独立印・保護物を維持し、閉じた C を退避して同一バイトの C だけを戻した。再オープン前に全媒体を再照合。[元設置での検査](../../../scripts/proposal/ProposalHistory.java)は ReviewHistory・保護資料と応答・Change Set を直接読む。復元した別のディレクトリで旧権限を復活させていない。

## B05　排他の限界

|適用範囲|観測|残る条件|
|---|---|---|
|[旧 B11](phase-09-b-scenarios.md) S37/C2/C3/39/40 → 当時の現行版、旧 Host・保持 statement・新接続、旧 B14 の C|未登録更新の拒否、正規 writer の対照。S36→37 時点の raw 許容あり|世代限定の過去証拠。今回の C の全更新者や実配備への外挿不可|
|今回 S43 の同一設置|製品排他中の別 JVM が LOCKED・74。S/C/M 各一つの書込接続が残ると capture 拒否、点の発行ゼロ|開いたトランザクションと協調するプロセスに限る。休眠接続・再起動・監督外 writer の全排除は未証明|
|隔離コピー C の陰性対照|未登録接続で review_events への INSERT は rei_fixed_review_v 系関数なしで失敗。text_change_sets の同値 UPDATE は2行に到達。いずれも rollback、全行不変|レビューの writer 制約は提案表の全更新に及ばない。旧版の実バイナリによる改変やデータ消失を実証したものではない|

切替には同じ C を変更し得る旧提案、適用・整理・診断処理等を含む全 writer の停止と再流入禁止、未確定受付の識別が要る。排他が取れない間は退避や切替を確定しない。

## B06・B08　差し戻してよいもの

- 元位置を再使用する前に dirty を記録。書込中の旧点利用、停止確定後の旧点、最新を名乗る旧媒体、独立所有印欠落を拒否。別 root の inspect、別 session の詳細照会を拒否。復帰後は有効なプロファイルなし。保存された証拠の監査と現行の開示判断を分離し、詳細は HELD、再実行不可。選択を返さない場合も拒否。期限復活や旧新の一括取消対応は証明していない。
- 停止の時点を二つに分けた。初回復元時の親2件は OPEN/0。元位置の read JVM では [ParentBoot.recover](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) が既存の親を閉じる。この時点で CLOSED/1、独立証跡 pending と done が各2件増え、通常ファイルは44→48。9-A の読取専用診断とは異なり、製品再起動にはこの副作用がある。
- その後、別 JVM から固定 PROPOSE に同じ stop を2回要求し、通常ファイル48→49、review_events 11→12 と独立レビュー印1件を確認。元 REVIEW の本人受領は残り、提案 job は CANCELLED、Change Set 自体はどちらも PROPOSED。元の全イベントを保ち、旧レビュー・提案・承認・job・finding・操作・利用記録と予算引落に増減なし。適用・統合・消費の巻き戻しなし。失効は選択不能の対照であり、実権限サービスを移設していない。
- 最新点を隔離復元し、元設置でも再度同一 C のみを移し、追加後の全行が再照会後も同一であることを確認。さらに閉鎖し直して最新点を取得。閉鎖証明前の recover は拒否。唯一の作業コピーを隔離退避した監督者だけが閉鎖を記録し、旧点からの復旧を拒否、封印点から新しい隔離先へ全媒体を復元する。回収後に別配置での業務を開始しない。
- 最新 tip と生存中の監督者、元 owner、既存の停止・失効・会計、未受領・未統合成果を欠く場合は HOLD。設置全損後の再認可、突然の障害、独立制御も含む同時巻戻し、進行中の Git 公開、実配備の RTO/RPO は未検証。
