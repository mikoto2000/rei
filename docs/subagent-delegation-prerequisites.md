# SubAgent 委譲の前提条件

通常のセットアップ・起動・会話は [README](../README.md) の手順で利用できます。通常の Goal、DAG、Scheduler、Dot も既存の手順に従います。以下の追加条件は、選んだ委譲入口と実行先に適用されます。

**実環境は NOT READY（未有効）。** このガイドの「対応済み」は記載した範囲で現行の受付があることを示します。「条件付き」は指定の入口・構成・承認を要するもの、「未検証」は動作を確認できていない環境や能力、「対象外」は撤去済みの入口や現行ガードで拒否する構成です。切替状態の判断は[共通運用手順](agent-delegation-phase1/implementation-progress/phase-09-direct-operations.md)を参照してください。

## 入口を選ぶ

| 入口 | 確認する条件 | 現行の範囲 |
| --- | --- | --- |
| 通常起動・通常会話、通常の Goal／DAG／Scheduler／Dot | README と選択した接続先の要件。管理 Host に選択されていない通常 Run は、委譲用の所有権初期化に進みません。 | 対応済み。[現行の受付表](agent-delegation-phase1/implementation-progress/phase-09-direct-cutover.md#廃止提供依存の境界) |
| 定義・計画の確認 | `/subagent config`、`/subagent plan`、利用可能なオフライン照会で v1 の Agent／Role／Profile／Policy の参照と状態を確認します。オンラインの `refresh` は照会先と通信し得ます。 | 対応済み。設定やモデルの表示、計画、承認、発行はそれぞれ別段階です。[共通運用手順](agent-delegation-phase1/implementation-progress/phase-09-direct-operations.md) |
| Shell の簡易な手動委譲 | v1 Agent／Role／Profile／Policy、許可された接続・モデル、Tool・データ制限、期限、単独予算、切替状態を確認します。Rei Local の Profile を使う `/subagent run` が入口です。 | 現行受付あり。手動 Local には管理親の bind と独立した親 Run 領域は不要です。制御した loopback で確認済み。[手動 Local の検証](agent-delegation-phase1/implementation-progress/phase-09-direct-verification.md) |
| Shell の外部固定計画 | `/subagent plan` で実行先と開示する資料を固定し、正確な計画への人間承認を得て `run --plan` を使います。下記の外部実行の共通条件と Profile の条件を確認します。 | 条件付き。旧外部の精算を証明できず外部発行が HOLD の設置では発行できません。[共通運用手順](agent-delegation-phase1/implementation-progress/phase-09-direct-operations.md) |
| 管理 Host が選択する親 Run | 信頼済み構成層が明示選択した Run について、元の project／session／principal／task、Checkpoint の開始世代と lease を照合します。設置単位の `ParentBoot`、C の ParentOrigin、S の台帳、独立領域が必要です。現在の権限・停止・消費を再照合し、親の共有予約、Grant の累計、同じ原資の曝露を継承します。 | 隔離構成で条件付き。標準配布の汎用 Host は未配線で実配備は未検証です。[Host 契約](agent-delegation-phase8/parent-host-contract.md)・[選択処理](../src/main/java/dev/mikoto2000/rei/core/chat/ChatExecutionService.java#L728-L756) |
| 管理 Goal／DAG／Scheduler／Dot | 管理親の条件に加え、Goal は正規起票と元予算、DAG は元の graph／node と並列残枠、Scheduler は予定発火とサービス主体、Dot は Dot／Job の依頼者と固定 member を確認します。再配送は元の receipt と起点の権限・予算を使います。 | 条件付き。各入口で正規起点と失効・停止を照合します。[Caller ごとの条件](agent-delegation-phase8/parent-host-contract.md#後続-caller-の着手と受け入れ) |
| 固定資料レビュー／隔離実装 | 正規の資料と業務 revision、手動の受付枠または選択済みの管理親、現在版への結果投影を確認します。隔離実装では隔離作業領域を使い、実装者と独立評価者の主体・受付・予約を分け、人間による受領と Git 操作ごとの承認を得ます。 | 条件付き。合成・隔離環境で確認した範囲に限られます。実 Runtime の追加開示・継続・実装提案や OS による強制隔離は未検証です。[固定レビューと隔離実装](agent-delegation-phase8/parent-host-contract.md#固定資料レビューの手動受付)・[Phase 8-F](agent-delegation-phase8/implementation-progress/phase-08-f.md)・[Phase 10 最終評価](agent-delegation-phase1/implementation-progress/phase-10-final-assessment.md) |
| 移行・オフライン inventory | 停止中の隔離コピーと、所定の世代・指紋・独立 witness を照合します。合成 fixture の生成元に必要な所有権リンクと、リンクを含めない診断入力を区別します。 | 限定的な診断。移行可否は HOLD です。[オフライン診断の手順と観測](agent-delegation-phase1/implementation-progress/phase-09-a-inventory-smoke.md) |
| 旧 `/agent`、旧 `--backend` 直送、旧親 Tool の動的発行、旧案件の再開・受領 | 既存の旧定義は照会・検査できます。 | 旧発行・再開・受領は対象外です。[現行の受付表](agent-delegation-phase1/implementation-progress/phase-09-direct-cutover.md#廃止提供依存の境界) |

## 実行先を選ぶ

Profile の型は[現行の定義](../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java#L345-L385)に従います。外部 5 型のすべてで `model.mode` に `explicit` を設定し、`model.id` に利用権のあるモデル ID を指定します。`codex-app-server`、`codex-cli`、`claude-code`、`copilot` を Agent の許可 Profile に含める場合、Role が Tool を一つでも要求すると設定検査で拒否されます。[Role と Profile の組み合わせの検査](../src/main/java/dev/mikoto2000/rei/subagent/delegation/DelegationConfigLoader.java#L134-L145)

外部計画に対する本人の承認と現在の権限をそれぞれ照合します。固定資料、配備・認証の世代、利用権のあるモデル、課金原資、予算予約、一回限りの claim、期限、独立した発行証跡と永続台帳を発行前に確認し、結果の採否と停止も元の操作に結び付けます。登録や起動の確認はこの照合の一部です。同じ原資の Profile 別名は共通枠を使います。停止や消費が不明なら `UNKNOWN` として観測済みの使用量、予約・debit、未確認の曝露を保全し、再発行を保留します。[外部計画の運用](agent-delegation-phase1/implementation-progress/phase-09-direct-operations.md)・[停止と復旧の契約](agent-delegation-phase8/parent-host-contract.md#installation-の寿命)

| Profile | 追加条件 | 確認済みの範囲と未検証事項 |
| --- | --- | --- |
| `rei` | 名前付き接続参照とモデル、Role・Tool・データ制限に適合する接続能力。管理親で使う場合は Tool-free の Local と、非待機の一回購読、再購読なし、開始と停止の直列化、使用量報告の証拠が必要です。 | 手動 Local は制御した loopback、管理親は限定した接続構成で確認済み。任意の接続の transport・内部 retry・使用量は未検証です。[手動 Local](agent-delegation-phase1/implementation-progress/phase-09-direct-verification.md)・[親 Local の能力条件](agent-delegation-phase8/parent-host-contract.md#local-の能力証明) |
| `plan-http` | 管理された SIWC 登録、本人と認証世代、利用権のあるモデル、固定送信先、使用量・停止・外部証跡。モデルは明示指定です。CLI 実行体は不要です。 | 制御した HTTP・限定親経路で確認済み。実資格・課金・停止は未検証です。[Phase 9 の検証](agent-delegation-phase1/implementation-progress/phase-09-direct-verification.md)・[Host 契約](agent-delegation-phase8/parent-host-contract.md) |
| `codex-app-server` | 管理登録した実行体と環境（OS、版、protocol、指紋）、隔離された起動・認証と原資、明示モデル、元の要求と停止の相関。Tool を要求する Role は設定検査で拒否されます。 | Windows x64 は固定した実行体の起動・隔離・期限終了、WSL2 側はプロトコル Fixture を確認しました。実アカウントの推論・課金・停止と追加開示は未検証です。[Phase 6](agent-delegation-phase1/implementation-progress/phase-06.md) |
| `codex-cli` | 承認されたネイティブ CLI の固定版・指紋、管理された専用実行環境、Rei の Plan 登録と明示モデル、固定資料、実行・停止の能力証拠。専用環境の認証と、専用配備の `CodexCliAdmission` による認定が必要です。Tool を要求する Role は設定検査で拒否されます。 | **標準配布では認定が提供されず、実推論を発行できません。** 無認証の起動検査と合成試験の範囲です。対象アカウントでの実推論・課金・停止は未検証です。[Phase 7-A の配備条件](agent-delegation-phase1/implementation-progress/phase-07-a-codex-cli.md#管理運用) |
| `claude-code` | 管理された CLI 配備、組織の API 資格と明示モデル、課金原資の登録、専用環境と独立 witness。専用配備の `ClaudeCodeAdmission` による認定が必要です。Tool を要求する Role は設定検査で拒否されます。 | **JVM の標準配布では認定が提供されず、実推論を発行できません。** Native Image でも推論プロセスの起動前に拒否されます。無認証検査と合成の固定レビューで確認済み。実 API・課金・停止は未検証です。[Phase 7-B の配備条件](agent-delegation-phase1/implementation-progress/phase-07-b-claude-code.md#配備認証の登録) |
| `copilot` | 管理された Runtime、固定した Java SDK／protocol と指紋、GitHub 主体・課金先・明示モデル、固定資料、明示承認。Tool を要求する Role は設定検査で拒否されます。 | Phase 10 の試験は SDK 2.0.12／Runtime 1.0.125／protocol 4。実 Runtime は無認証の起動・疎通・終了まで、D〜F は Fake を使用しました。実 Runtime の追加開示、実資格・課金・停止、Native 実体は未検証です。[登録と管理](agent-delegation-phase1/implementation-progress/phase-10-b-administration.md)・[最終評価](agent-delegation-phase1/implementation-progress/phase-10-final-assessment.md) |

## 所有権確認を使う場合のストレージ

以下は `ParentBoot` で親 Run の所有権を照合する経路と、それを使う隔離実装・fixture 生成に適用します。通常起動・会話、SQLite 自体、Shell の簡易な手動委譲では、この所有者リンクを設置する必要はありません。外部固定計画の独立した発行証跡は上記の外部実行の契約に従います。

| 確認する条件 | 実装と適用範囲 |
| --- | --- |
| Windows の媒体 | **ローカル固定ドライブの NTFS**。ロック取得前に `DRIVE_FIXED` とファイルストアの `NTFS` を確認します。ReFS はハードリンクを作成できる環境でも現行ガードで対象外です。NTFS 上でも実行主体が下記の操作を行える必要があります。[ロック前の実体確認](../src/main/java/dev/mikoto2000/rei/storage/ParentOwnerLock.java#L34-L54)・[Windows のガード](../src/main/java/dev/mikoto2000/rei/storage/ParentOwnerLock.java#L181-L210) |
| Linux の媒体 | 既定のファイルシステム provider による正規パスを使い、ローカルの ext2／ext3／ext4、xfs、btrfs、tmpfs、overlay がコード上の候補です。device／inode を取得し、`/proc/locks` で実ロックを照合します。各 FS の永続性・復旧は未検証です。WSL2 の試験範囲は Linux 側の FS です。共有 FS、別ホスト、複製配備は対象外です。[実体の確認](../src/main/java/dev/mikoto2000/rei/storage/ParentOwnerLock.java#L73-L96)・[ロックの照合](../src/main/java/dev/mikoto2000/rei/storage/ParentOwnerLock.java#L127-L152)・[Host 契約](agent-delegation-phase8/parent-host-contract.md#実配備前に残る検証) |
| ロック、ハードリンク、同期書き込み | 実行主体が DB と同じディレクトリで `.parent-owner` の排他ロックを取り、初回にロックを保ったまま `.parent-owner.identity` を同じファイルへのハードリンクとして作成できること。運用中はロックを保持し、`Files.isSameFile` で照合できること。Linux 側はリンク数も確認します。所有者記録と独立証跡の書き込みには `force(true)` が成功する必要があります。[所有権の初期化と同期書き込み](../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java#L120-L185)・[照合処理](../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java#L188-L209) |
| DB と独立証跡の位置・権限 | S（`storage.db`）を含むディレクトリと独立領域は相互に包含しない正規パスを使います。対応する C（Checkpoint の ParentOrigin）と独立証跡の保管場所・管理主体を確認し、S と独立領域は一般利用者や子 Runtime の書き換え範囲から外します。独立性は保管場所・権限・復元の契約です。別の物理ドライブは一律要件に含まれません。片側だけの復元や証跡の欠損では発行を止めます。[パス検査](../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java#L106-L131)・[ファイル実体による binding](../src/main/java/dev/mikoto2000/rei/storage/ParentOwnerLock.java#L115-L124)・[設置と復元](agent-delegation-phase8/parent-host-contract.md#installation-の寿命) |

## 判定できない場合

1. 使う入口、選択する Profile、実行主体、設置の切替・停止状態を確認します。接続設定やモデル表示だけで判断できない項目は、元の承認、現在の権限、配備世代、原資・残枠、停止記録と照合します。
2. 所有権確認が必要な経路では、対象の媒体と実パス、所有者・書き込み権限、C／S／独立証跡の保管場所と世代、子 Runtime の書き込み範囲を既存の記録から読み取りで確認します。操作自体の確認が必要なら、同じ実行主体で、許可済みの私有の使い捨て領域にある空の合成ファイルや合成 DB とローカル Fake に限ります。
3. 判定不能や証跡の欠損は未検証として記録し、発行は保留します。既存データや証跡を変更せず管理者に照合を依頼します。この確認に実環境の初期化、有効化、ACL・OS 設定の変更は含まれません。

## 確認済みの範囲

- [#713 の再現記録](agent-delegation-phase8/implementation-progress/issue-713-reproduction.md)では Windows の再試行がロック中のリンク作成で拒否され、CLI 計測は 0 件でした。別の ReFS ボリュームは製品ガードの対象外でした。[Phase 8-F の初回記録](agent-delegation-phase8/implementation-progress/phase-08-f-verification.md)の Windows／WSL2 各 1 標本は別の試行です。
- [#722 の合成スモーク](agent-delegation-phase1/implementation-progress/phase-09-a-inventory-smoke.md)では Windows は生成元のリンク事前確認、WSL2 は一覧取得で停止し、配布 JAR の実測は両環境とも 0 回でした。DB 容量・件数・SQLite の進捗上限は inventory 固有です。空き容量・タイムアウトの開始条件は当該試行に限ります。
- [Phase 9 の検証](agent-delegation-phase1/implementation-progress/phase-09-direct-verification.md)と [Phase 10 の最終評価](agent-delegation-phase1/implementation-progress/phase-10-final-assessment.md)の PASS は制御した構成での結果です。実環境は NOT READY です。管理 Host の製品配線、実 OS・FS の権限と強制終了・電断からの回収、実接続の挙動、外部の本人・課金・停止、Native／ARM64 は未検証です。
