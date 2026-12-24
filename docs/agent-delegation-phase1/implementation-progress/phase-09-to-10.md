# Phase 9 から Phase 10-D 以降への引き継ぎ

[9 の最終評価](phase-09-final-assessment.md) · [残存 Issue](phase-09-final-issues.md) · [10 正式依頼](../phase1-f/implementation-briefs/phase-10.md) · [11 正式依頼](../phase1-f/implementation-briefs/phase-11.md)

## Phase 10-D の開始判定

**CONDITIONAL GO**。Phase 9 の正式完了を確認した後、次の依頼で、固定した Copilot Java SDK と制御可能な合成 RPC に限って進められる。今回は実装に着手していない。実設置の初期化は合成試験の前提に含めない。実運用に使う場合は別途、対象設置を確認する。

1. 依頼時の main と今回の統合版の差、P4 の管理・P5 の認可と会計、[10-A](phase-10-a-sdk-and-runtime.md) の Java SDK 2.0.12 / Runtime 1.0.125、[10-B](phase-10-b-administration.md) の登録・モデル、[10-C](phase-10-c-fixed-snapshot.md) の手動 Tool-free と [R41〜45](review-r41-r45.md) の証拠を照合する。採用版・配布物・OS・通信契約が変われば関連証拠を取り直す。
2. [8-D の限定契約](../../agent-delegation-phase8/implementation-progress/phase-08-d.md)、[R93〜97](../../agent-delegation-phase8/implementation-progress/review-r93-r97.md)、[共通条件](../phase1-f/live-and-copilot.md)をテストに固定する。合成設置で v1 の本人、Project、固定資料一件、モデル、登録世代、原資と有効期限を確定し、切替の未完了・外部保留を迂回しない。実資格情報を使わない。
3. 許可範囲は限定したホスト読取要求、許可・拒否、別の開示確認、停止・失効、応答一回性と会計・終端の合成実証。10-C を引き続き Tool-free で利用可能にする。新しい権限、任意のパス、Shell、外部の自動再送、実課金、既定有効化を含めない。
4. 必要な SDK 情報、本人・原資・権限の拘束、元要求への一回だけの応答先を確定できなければ当該経路を HOLD とし、拒否の試験と不足証拠の特定に限定する。保証を弱める変更は別判断とする。

## 追加開示を有効化する前の証拠

[#706](https://github.com/mikoto2000/rei/issues/706) の対象は Codex App Server。Windows の合成試験では35秒後に同じ id へ返信できたが、別起動で数値 id を再使用し、宣言外の path や別の組込み機能、EOF 後の残存も観測した。この一例から有効期限・発行回数・停止を決められない。8-D 全体の PARTIAL を維持し、以下を配布物・OS・認証登録・課金経路別に再実証する。Copilot は callback と SDK Session について独自に同じ問いに答える。

|確認対象|証拠と拒否条件|
|---|---|
|元の応答先|実体、接続世代、thread / Session、turn、型付き要求 ID、Operation と lease を対応付ける。本人待機中の寿命、同じ番号の再利用、取消・失効と返信引渡しの競合を試す。切断時は別接続へ再配送しない|
|権限と公開|Runtime からの資料要求の許可、ホストの読取、追加資料の外部送信、結果採用を分離。元資料への同意は追加開示に使わない。固定内容と送信量、現権限を直前にも照合。宣言外の引数・組込み Tool・自動コンテキスト、子への転送を実効的に止める|
|原資と発行|同一原資を別 Profile で増やさない。初回と追加を個別の意図、承認・予約、claim、独立証跡に結ぶ。ホストの一返信と Provider 内の追加推論・retry を別々に測る。強制不能な Strict 上限は拒否|
|観測と停止|各操作の効果終端、累積と内数、後着使用量、部分小計・欠損、重複排除を直接照合。停止後の採用禁止。interrupt、abort 受付、プロセス終了、外部停止、課金停止を分ける。証明不能なら UNKNOWN・曝露を保持して自動再送しない|
|配備と復元|production Host の本人性と管理者証明、実効隔離と通信先、crash 後の子孫回収、片側復元、旧 writer・保持接続の排除を確認。証拠不足時は新規受付・返信とも閉じる|

## 新規経路と後続工程

全経路で旧設定や履歴は新しい認可に転用しない。v1 の手動受付または Phase 8 の明示した管理対象からのみ発行する。認証状態、実際の利用権、モデル、課金主体、課金経路はそれぞれ別に確認する。

|経路|今後も維持する境界|
|---|---|
|Rei Local|固定した Role・Profile・Policy と接続、親予算、停止、読取範囲。Local で選んだ接続の原資も確認する|
|[Plan HTTP](phase-05-product.md)|固定 HTTP 入力と SSE の最終証拠。送信後の不明は自動で再送しない|
|[Codex App Server](phase-06.md)|Process / RPC / thread / turn と応答の相関。単純な接続回復で返信を再開しない|
|[Copilot](phase-10-backend-sharing.md)|SDK 固有型を SPI に出さない。R41 の待機と観測の分離、異常・停止時の abort 受付最大250 ms と一度の500 ms 観測。窓の終了は課金確定を表さない|
|[Codex CLI](review-r46-r50.md)・[Claude Code](review-r51-r55.md)|個別の配布物と認証、起動前の claim、stdin、制限付き出力と EOF・exit、子孫回収。Claude の Session owner と各 CLI の小計を別扱いにし、旧 CLI に戻さない|

- **10-E**　Session・実体の所有、再認証、元操作と世代、再接続・再配送と使用量の重複排除、権限縮小、R42 の異常終了後の回収、R43 の改名・別名・支払主体の連続性を確認する。自動委譲は有効な Standing Grant と現在の権限・共有上限を満たす能力だけ。旧案件の再開は行わない。
- **10-F**　8-F の隔離実装、固定成果、独立評価、本人受領と Git の個別判断を継承。実効 OS 隔離、保護物、未統合成果、途中終了後の照合、長期保存と復旧を確認する。旧案件の承認で適用しない。
- **11**　対象能力別に証拠の有効期限、性能と空き容量、管理者の診断・停止・照合、配布条件を判定する。Native Image の SDK、JNA・reflection、リソース、stdio、callback、各 OS・CPU の実バイナリと通常機能を検査。Copilot の JVM 限定を維持する選択肢も残す。静的照合だけで Native を公開しない。R45 の UX 支援は任意の改善。切り戻しは受付閉鎖と元 owner による照合に限定する。

## 実設置の別工程

[利用者向け手順](phase-09-direct-operations.md)を正とする。対象を指定して停止・独占権、実原資と外部終端、独立媒体、最新の設置と容量を確認する。許可された読取専用の status / dry-run で対象、除外理由、件数、容量、拘束、確認値を別媒体に保全する。利用者の対象確認と明示的な実行承認を受けた場合だけ、同じ確認値・停止条件で一度適用する。変化があれば再診断と再承認を要する。別 JVM の状態照会、消費・停止・共有データ・退避の照合後に許された経路だけを検討する。HOLD や不一致では再発行も上書き復元も行わない。保全コピーの処分は別判断とする。
