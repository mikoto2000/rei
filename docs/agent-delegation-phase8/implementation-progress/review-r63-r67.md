# Phase 8-A 独立レビュー対応 R63〜R67

[初回実装](phase-08-a.md)の差分。U1〜U4、R1〜R62、P8-U1=C、単一 Grant と限定二経路を維持する。[検証記録](review-r63-r67-verification.md)に失敗の再現、試験名と再現手順をまとめた。

## R63

### 所有ファイルと実際のロック

旧実装では別名二つを同じ内容の新規ファイル B に移すと、開いたままの A から読み取った内容、Java の lock、二つの名前の相互一致は全て検査を通る。Windows と WSL2 Linux の独立 JVM が B で同じ installation を取得できた。実送信は行わず、二つ目の boot 登録で再現を止めた。

[JDK 25 の FileLock](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/channels/FileLock.html) は JVM 単位で、他の channel の close により OS の lock が失われるシステムもある。[fileKey](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/file/attribute/BasicFileAttributes.html#fileKey()) は取得不能になり得る。パスの比較、ハードリンク、起動時の fileKey の記憶、同内容の世代ファイルだけでは、開いた channel の実体と現在のパスの関係が抜ける。

[ParentOwnerLock](../../../src/main/java/dev/mikoto2000/rei/storage/ParentOwnerLock.java) は既存 JNA と JDK を使用し、対象を既定 FS の管理された単機に限定した。別 DB や監視プロセスは追加していない。

| 対象 | 取得・検査 | 失敗条件と限界 |
|---|---|---|
| 同一 JVM | 実体キーで OWNERS を先取りしてから一つの FileChannel を開き、先頭 0 から競合する範囲を排他取得。保存値の読み書きもその channel だけ。StorageDatabase の共有状態に CAS 登録 | 同一 inode の別名も二重 open の前に拒否。close で登録解除し旧 authority を失効 |
| Windows | 固定ドライブの NTFS。[CreateFile](https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-createfilew) で所有名の削除共有を許可しない handle を NIO open 前から channel close 後まで保持する。[FileIdInfo](https://learn.microsoft.com/en-us/windows/win32/api/winbase/ns-winbase-file_id_info) の volume serial と 128 bit ID を初回、保持 handle、現 owner で照合 | 別名の削除まで一律に阻止できるとは限らない。identity の存在と sameFile を毎回検査。未対応 API、共有違反、ID 取得不能は閉鎖 |
| Linux | unix:dev,ino と [カーネルのロック表](https://man7.org/linux/man-pages/man5/proc_locks.5.html)の POSIX WRITE、自 PID、major:minor:inode、開始 0、取得ごとに変える長さの末尾まで照合。nlink=2。[同一プロセス内の fd close](https://man7.org/linux/man-pages/man2/F_GETLK.2const.html)も考慮 | 保持中も unlink・rename 可。検査で所有 inode を再 open しない。Java lock が有効でも OS の記録が失われたら拒否。procfs 不可、別 namespace 等で対応不能なら閉じる。型の候補は ext2〜4、xfs、btrfs、tmpfs、overlay。実測は WSL2 の Linux 側だけ |

[ParentBoot](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) は storage root、storage.db、owner、独立ディレクトリと installation の実体を独立領域の `ownership-v1` に束縛する。既存の相互の配置 digest も検査する。fresh 時は所有名・identity・独立所有記録がなく、既存 root がないことが必要。旧形式の installation は自動で信頼し直さない。既存ファイルを削除して再設定してはならない。欠損・別実体・復元時は発行を止め、元の保管一式と管理記録を個別に照合する。DB の列追加・再作成・自動変換はない。

- constructor は照合と旧 root の閉鎖を経て登録。open は現在性 callback の前後、guard は開始時と callback 後に再検査する。root、pending、done、子 witness と S の owner・epoch を対象の境界で確認する。復旧時には C、S の既存 receipt、停止版、独立ファイル集合の対応も確認する。
- 実体検査に失敗した boot は以後の新規発行・採用を拒否する。結果不明、未確認曝露、debit、既知の使用量、停止記録を破棄しない。元 child への会計追記は root の発行権を必要としない。破損した記録から外部停止を推測しない。
- 管理領域の不変性を前提とした各境界での検査。権限を持つ改変者、同時に全証跡を復元した複製、inode 再利用を狙った偽装、別ホスト、共有 FS、カーネル侵害、検査と個別 syscall 間の敵対的差替えや電断耐性まで保証しない。書換可能な実配備や Native でこの構成を有効化しない。

## R64

### 呼出経路と検査の所在

旧 guard は同じ thread が mutex を保持するだけで work を実行できた。authority 検査内、停止 probe、別 root への呼出しで再現した。現在は公開される入口で再入を拒否する。guard は登録済み key に対する元の Runnable の参照一致を要求し、検査中の key と authority を finally で消す。検査済み処理の継続だけが private な Held メソッドで同じ権限を使う。S の中から authority や C を呼び直さない。

表の M は installation の開始・停止 mutex、C は Checkpoint、S は storage.db。矢印は順序であり、C の確認は S に入る前に終了する。省略欄は従来の危険箇所、または修正後の内部継続で再実行しない検査を示す。

| 外側の入口 | 内側の入口 | root | authority | 実行目的 | 保持 lock・順序 | 省略される検査 | 判定 |
|---|---|---|---|---|---|---|---|
| ParentBoot.open / guard | current・authority からの guard、open、change、stop | 同一・別 | 不明 | 起票・発行 | M → callback | 旧 inside は全検査を省略 | 修正。再帰拒否、実体再確認 |
| ParentActivation.guard / write | writeHeld → touch | 同一 | 同一 | 受付・保存 | M → C → S | 内側の authority 再帰 | 安全。requireScope と S の OPEN・epoch を要求 |
| beforeModel / accept | origin.begin、accept、既存 prefix の replay | 同一 | 同一 | 起票・再配送 | M → S 解放 → C、prefix ごとに再取得 | 旧 replay の現在性 | 修正。応答ごとに検査 |
| invoke / replay | C claim、callback、S 保存、保護読出し、投影、C response | 同一 | 同一 | 発行・投影 | claim 後 M 解放、保存・投影は別の M | callback に排他を継承しない | 安全。元 slot と現在権限、版1を照合 |
| checkpoint | permission と ACK 付き save | 同一 | 同一 | 親受領 | M → S 終了 → C | save 中の開始を許さない | 安全。全子の証跡と現在性を再検査 |
| PlanShellExecution → Command.fenced | create、intent、opening、bind、bound | 同一 | 同一 | 子の登録 | M → 独立記録 → S 終了 → C | 内部 authority | 安全。元 command で登録 |
| PlanShellActivations.record / reserve | recordHeld / reserveHeld → Command.check | 同一 | 同一 | 予約 | M → S monitor、S の 2 → 親枠 → 1 | 旧 inside の一括省略 | 修正。元の子・Attempt、権限範囲を照合 |
| SqliteDelegationLedger.fencedAttempt / claim | attemptHeld → Command.check | 同一 | 同一 | debit・lease・claim | M → S | 旧 inside の一括省略 | 修正。親なしの writer は親付き Attempt を拒否 |
| handoff → startFence | claimHeld、現在性、witness、非待機開始 | 同一 | 同一 | 発行 | M → S monitor → claim commit → config → 承認 → lease | 内側の C と authority | 修正。外側で検査し、実応答は外で待つ |
| finishReview / adoptProtected | startFence → 承認 callback → attemptHeld | 同一 | 同一 | 採用 | M → S monitor → config → 承認 → S 更新 | 内側の C と authority | 修正。保護経路と検証参照を要求 |
| DelegationAdministration.parentLocal | Command.local、reserveLocal | 同一 | 同一 | 予約 | M → S 終了 → 親枠 → S | local の入れ子 write | 修正。内部 writeHeld、予約不明は再消費しない |
| Command.startLocal | subscribe、接続検査 | 同一 | 同一 | 開始 | M → S 終了 → config → 非待機購読 | なし | 安全。未知 callback の開始や再入は拒否 |
| Command.adoptLocal / adopt | check、adoptHeld | 同一 | 同一 | 採用 | M → Local は config → S | 内側の guard | 修正。Local は設定を保持、HTTP は COMPLETE 必須 |
| ParentBoot.stop | pending・intent・停止版・配送 | 同一 | 失効 | 停止 | M → C → S 終了 → C、配送は M 外 | 旧 probe 内の現在性 | 修正。停止中の再入禁止、子の終了を M 内で待たない |
| registerParentAuthority / changeAuthority | reload・無効化・route・Grant 更新 → ParentBoot.change | 複数 | 更新中 | 失効 | 登録確認後に M、changing 中に各 root を止め、更新は M 外 | 未登録時の再帰・旧 inside | 修正。初回登録と交代を制限、変更失敗でも旧 root は閉鎖 |
| 親の取消・期限・正常終了 | RunExecutionContext → stop、遅延 handle | 同一 | 失効 | 停止 | Run の状態確定後、外側から M。取消 callback は外 | なし | 維持。遅着結果は不採用 |
| 診断・usage・終端観測 | 元の子・操作への追記 | 元 ID | 発行権不要 | 照会・証拠 | S または C の単独操作 | 発行の guard | 維持。発行・採用・権限の復活なし |

個別の config、承認、lease、Run の既存検査は短縮しない。手動 Plan の未束縛経路は既存の writer 検査を使う。設定更新は登録前なら registration 内で再入を拒否、登録後なら変更中の起票を拒否する。更新後は正規に起票した新しい親だけが候補。

## R65

### 観測元と採用した会計方式

対象は Spring AI **2.1.0**。元の [ModelTokenUsage](../../../src/main/java/dev/mikoto2000/rei/modelmessage/ModelTokenUsage.java) の totalTokens は backend 数値を優先し、なければ Usage の整数を返す。欠損とゼロを区別するため Local 親だけ from を使用し、入力・出力と total の整合も検査する。

- [EmptyUsage](https://github.com/spring-projects/spring-ai/blob/v2.1.0/spring-ai-model/src/main/java/org/springframework/ai/chat/metadata/EmptyUsage.java) は 0 を返す。[DefaultUsage](https://github.com/spring-projects/spring-ai/blob/v2.1.0/spring-ai-model/src/main/java/org/springframework/ai/chat/metadata/DefaultUsage.java#L82-L86) は未指定成分を 0 にし、total の省略時は合計を作る。[OpenAiChatModel の変換](https://github.com/spring-projects/spring-ai/blob/v2.1.0/models/spring-ai-openai/src/main/java/org/springframework/ai/openai/OpenAiChatModel.java#L1723-L1725)にも欠損時の 0 がある。[MessageAggregator](https://github.com/spring-projects/spring-ai/blob/v2.1.0/spring-ai-model/src/main/java/org/springframework/ai/chat/model/MessageAggregator.java#L154-L185) の正値の集約から最終報告の有無は判定できない。
- [Chat Completions の include_usage](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create) は終端付近の集計チャンクを要求できるが、切断時には欠け得る。れいの ChatConnectionService は名前付き OPENAI_COMPATIBLE、NONE 認証、CHAT_COMPLETIONS、streaming、LocalDelegationNetwork と接続束縛を検査する。この条件は互換サーバーの報告方式を証明しない。bindLocalModel が一般に返す能力には親の一購読も使用量方式もない。
- 元の per-onNext → 最初の非負値という更新は途中 0 や 5 で確定してしまう。一方、SubAgentRunner → BoundedToolLoop の集約後の転記は異なる値になり得て、上限なしでは予算側が記録しなかった。単純な全加算は累積値や再配送を二重計上する。

[LocalStreamUsage](../../../src/main/java/dev/mikoto2000/rei/subagent/delegation/LocalStreamUsage.java) は元 child、親予約、一購読に束縛した直列の観測器。信頼済み接続が方式を示す。本文、Tool 引数、レスポンスから方式を推定しない。

| 証拠 | 観測小計と親への反映 | 完全性 |
|---|---|---|
| parent-usage-cumulative | 同じ系列の非退行値だけを採り 5 → 40 → 40 → 80 なら 5 + 35 + 45。古い値は小計を下げない | 末尾で報告があり正常完了、転記と整合性の検査に成功した場合だけ確定 |
| parent-usage-final | 一つの有効な最終値。重複は追加せず、異なる二値は矛盾 | 同上。途中だけの報告では確定しない |
| 差分・方式不明 | 現在の入力に差分ごとの耐久 ID がない。先頭の有効な単一標本だけを保全。推定加算や系列をまたぐ最大値を使わない | 常に不明。差分対応には元系列と一意な証拠ごとの非重複加算が必要 |
| 0・欠損 | EmptyUsage は欠損。通常の 0 は証拠にしない。0 → 80 は 80 | 欠損と区別できることを接続が別途実証した parent-usage-explicit-zero でのみ 0 を許す。通常の既定値変換では付与不可 |
| 古い値・異なる非空の応答 ID・矛盾・範囲外 | 既知小計を維持。入力または出力の退行も検査。別系列の数値を足さない | 不明を維持。ID がない場合は一購読一系列の実証が前提 |
| エラー・取消・遅着 | 届いた有効な小計を保持。破棄通知から拾えるチャンクにも同じ検査。購読後の新しい発行はしない | 正常終端でなければ不明。停止済みの採用権は戻らない |

### 一つの親原資と永続状態

1. 親の sharedLlmReservation を一回だけ消費。S の local_reserved は 0 → 2 → 1、開始時に local_calls=1、local_unknown=1。通常 Local、他 Backend の集約経路は維持する。
2. LocalAgentBackend → AuthorizedRequest → OperationGuard で観測を元の child へ渡す。root、receipt、child、attempt IS NULL、local_calls=1 が一致する S に小計を先に書く。確定前は不明。SubAgentRunner の親付き購読だけは集約後の二度目の token 転記を受けない。親の OutputLimitRunBudget は上限の有無にかかわらず正の増分を観測し、不明通知を別に扱う。token 上限を有効にしたまま不完全な系列を正常採用しない。実発行前の厳格な token 上限は保証しない。
3. 転記と SQLite は原子的な一つの更新にはならない。親への書込み結果が不明なら再転記せず、S を不明のまま残す。外部 Operation や補填用 debit は作らない。プロセス再起動でメモリ中の親消費を推測再構築せず、元 root を閉じる。
4. schema 36 を維持。新規 Local の plan に `usage-v2/` を付け、従来の revision と指紋を保持する。新方式の終端条件が成立した場合に限り confirmUsage で当該小計を照合し local_unknown=0。ParentDiagnostics は旧 local_calls=1 を元の小計と unknownUsage=1 で扱い、過去の DB を書き換えない。採否は別の親・config 検査。実行成功と完全な会計は独立している。

## R66

旧 Worktree の Matrix8.java は既存試験の継承と重複した初期化を含んでいた。準備、入力、Checkpoint を ParentActivationTest に一本化し、停止配送二箇所をパラメータ化した。応答消失では C のみを補って権限を再検査する。HTTP は実際の PlanShellExecutionTest の標準 34 × 2 で照合する。設計例 10 × 2 のための別 Fixture は作らない。

前回の ZIP 作成と Linux への搬送を [WSL 手順](../../../scripts/delegation-wsl.py) と [JUnit 選択](../../../scripts/DelegationLinux.java) に移し、Native の補助パーサーを [コンパイル結果の照合](../../../scripts/DelegationNative.java)に置換。チェックアウトに生成物や個人のパスを含めない。試験と台帳の対応は[検証記録](review-r63-r67-verification.md)にまとめた。

## R67

[親 Host 契約](../parent-host-contract.md)を正本にし、8-A〜F の各依頼書とテスト戦略に接続条件を追加した。汎用 Bean と実接続用 Capability は未提供。実環境は NOT READY。8-B 以降は実装していない。
