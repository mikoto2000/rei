# Phase 1-D レビュー反映 R5〜R9

技術推奨。U1〜U4、R1〜R4、通常チャットの既存契約は維持する。`AgentBackend.start(AuthorizedRequest, ObservationSink)` の署名は維持し、request の限定アクセス、起動管理、観測契約を修正する。

## R5 発行を認可に結び付ける

Permit 単独交付は誤用しやすい。汎用 gate callback は意図を先に保存できるが、callback が別 transport を使う可能性が残る。**採用は操作種別ごとの認可済み transport と、限定 callback の組合せ**。実行アダプターに生の HTTP／RPC／Process／SDK client を依存注入しない。境界側で canonical operation、確定宛先、送信する不変バイト列・公開範囲を組み立て、登録・権限・期限・lease・枠を再検査する。操作 claim／意図・承認消費・予約の確定が読めた場合だけ、その同じデータを一度発行する。Permit を一般の値として戻さない。書き込み・Tool の実行や snapshot callback の応答も相応の境界で同じ検査を受ける。

| 操作 | 仲介と保証 |
| --- | --- |
| Plan HTTP、RPC request、SDK session 作成／send、外部 process 起動 | transport wrapper が入力を固定して発行。起動時に外部通信や副作用を起こし得るため、起動自体を対象操作に含める。追加 turn は別 claim |
| Rei の Tool、App Server の snapshot callback | ホストが操作・パス・参照権限・hash・予約を直前検査。登録した Tool と許可した操作を分ける |
| 認証・接続診断・モデル列挙 | 管理サービスが read／state change／paid の種別に応じて限定管理経路を使う。実行計画の Permit や親の Run 権限を流用しない |
| CLI/SDK の内部 Tool・通信 | ホストが個別発行を支配できない。起動前に公開範囲、実効設定、OS 制約と資格情報を固定。設定、callback、OS のどの保証かを表示し、必須範囲が証明できなければ拒否 |

ArchUnit でパッケージと生 transport 依存を検査し、テスト transport で「未 claim・期限切れ・payload 差替え・二重発行の出力ゼロ」を確認する。JVM 内の悪意あるコードの隔離は OS／別プロセスの責務。commit と外部受付の間の障害は不明として残す。現行の再利用点は [ToolPermissionGuard](../../../src/main/java/dev/mikoto2000/rei/core/policy/ToolPermissionGuard.java) と [Plan App Server](../../../src/main/java/dev/mikoto2000/rei/chatgpt/PlanAppServerClient.java)。

## R6 ハンドルが返る前の停止

同期ハンドル方式は空のハンドルを全アダプターへ強制する。取消トークンだけでは遅着資源を回収できない。**非同期 start を維持し、ホスト所有の起動スコープを事前登録**する。起動期も lease、採否フェンス、初期イベント sink、期限、資源の所有と cleanup を持つ。停止要求者は正規の Run 取消主体。アダプターは scope の取消を発行前に確認する。ローカル待機の解除は observer に限り、共有 client や Future の取消を外部停止へ投影しない。

| 境界 | 取り扱い |
| --- | --- |
| 起動前 | gate を閉じる。発行意図なしの証明がある操作は未発行 |
| process 起動中／SDK 初期化 | scope に専用 process または共有 lease を登録。専用のみ所有確認後に片付け、共有は自分の lease を返す。初期化内の通信が不明なら記録を残す |
| Session 作成中／送信後で参照未取得 | 新規操作を遮断し、操作 key と intent を保存。参照が無ければ外部停止は不明。取得後は所有を確認し、scope が対応する停止・照会だけ行う |
| 起動 Future の例外・timeout | 発行意図と既存証拠を評価。timeout 自体は未送信の証明に使わない。observer を外し、late completion handler を残す |
| 遅着ハンドル | 旧 epoch に対する所有確認・採否フェンスを経由。可能な scoped 停止を要求してから close を一度実施。外部参照や停止不明を失わない |
| 早期イベント／ハンドル前の終端 | sink を start 前に登録し、Attempt と Operation を照合して保存。終端とハンドル返却順を独立に扱う |
| 一件だけ取消された共有 Runtime | 該当 task lease と gate だけを閉じる。他試行のセッションや初期化を停止しない |

プロセス生成後・参照登録前のクラッシュ窓は残る。発行意図と外部曝露・予算を照合対象にし、テストでは上記の各境界に障害を注入する。

```mermaid
sequenceDiagram
    participant H as ホスト起動スコープ
    participant J as 試行記録
    participant B as Backend
    H->>J: lease と初期 sink を登録
    H->>B: start
    B-->>J: 早期の受付・終端観測
    H->>J: 取消と採否フェンスを確定
    Note over H,B: 新規発行を拒否
    B-->>H: 遅れてハンドルを返す
    H->>B: 対象に限り停止を要求しローカル資源を解放
    H->>J: 停止の証拠または不明を記録
```

## R7 観測を一系統で取り込む

逐次イベントの完全な再掲は二重計上とメモリ増加を招く。最終報告のみでは早期終端を失う。**最終報告は終端要約、成果参照、未送出の補完事実、観測終端位置・欠落範囲**。両経路を同じ取り込み口へ通す。provider event ID がなければ、アダプターが同一事実に同じ局所キーを割り当てて両経路で再利用する。再接続で同一性を証明できない差分は本文 hash だけで併合・加算せず、不明または照合待ちとする。

終端は相関付き外部終端・権威ある照会、Runtime の受付と終端観測、ローカル exit／待機解除を別範囲で比較する。同範囲の矛盾は優先度の高い情報で自動上書きせず、根拠を併記し照合まで採用保留。usage は前回の会計キー、累積の watermark、scope、増分の stable ID を維持。終端後や close 後に来た正当な情報は期限と所有権の範囲内で監査へ送る。bounded mailbox は進捗を集約・落とせるが、重要事実は専用の保存経路へ回す。保存できなければ欠落範囲を記録して確定と通知を抑止し、送信意図から不明を復元する。競合、再配送、別 scope の累積、障害後の復元をテストする。

## R8 外部曝露と追加運用枠

ホスト並列枠、確認できた外部稼働数、停止未確認の外部曝露、サービスが強制する上限を別に数える。Strict の枠は該当スコープで確認済み稼働と未知曝露を両方拘束する。サービス側の強制や他クライアントの実行を判定できなければ、アカウント全体の Strict を宣言しない。Observed では既知のリスクに対する限時の追加運用枠を人間が承認できる。

例えば外部同時枠 2 の両方が不明なら `稼働不明 2 / 元の枠 2` と表示する。Strict を維持する場合は照合または停止確認待ち。追加枠を許す場合は別の Observed 運用として、元の未知 2、追加枠、最大曝露を表示する。管理者・サービスの上限、Project／Profile／アカウント／Goal の共有枠、U3、副作用と追加予算の検査は維持。解除や追加承認で未知を「停止済み」に移さない。

対象の未知曝露 ID と版、共有スコープ、追加枠数、承認者、理由、期限を一つの claim に束縛する。重なった不明記録への追加承認で枠を累積しない。期限後は追加派遣を停止し、発行済み分は別に追跡する。遅延終端を照合したら旧曝露を確定し、新枠を個別に再計算する。予算解除と停止照合は独立。実行時の明示承認が必要で、設計上の再判断は不要。

## R9 Java の生成境界

公開 SPI に public constructor や汎用 DTO factory を置かない。JPMS 導入は見送る。unnamed module でも成立するよう、**公開 final class と package-private constructor を `subagent.execution` に同居**させる。実行 SPI はその読み取り投影型を参照し、host factory と coordinator は同じパッケージ。実装を継承・偽装できない。クラスの package を階層名で共有することに依存しない。

```java
// file: subagent/execution/AuthorizedRequest.java
package subagent.execution;

public final class AuthorizedRequest<P> {
    private final P approvedConfig;

    AuthorizedRequest(P approvedConfig) {
        this.approvedConfig = java.util.Objects.requireNonNull(approvedConfig);
    }

    public P approvedConfig() {
        return approvedConfig;
    }
}
```

`P` は信頼済み decoder で固定した不変投影に限定する。生資格情報と発行権は公開しない。実コードでは gate に保存済み claim、版、期限を再照合させ、同一パッケージの生成制約は早期誤用防止に留める。`spi` は定義型とこの読み取り投影だけに依存し、`execution` 内部サービスへの依存を ArchUnit で拒否する。interface だけの公開は任意実装を作成でき、別 package の sealed 実装は JPMS 無しでは成立しないため採用しない。型検査と runtime の forged/stale/replay fixture を両方要求する。
