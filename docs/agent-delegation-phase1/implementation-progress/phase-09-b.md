# Phase 9-B　停止した合成環境の移行・復元演習

## 対象と着手条件

2026-12-20。開始時 fetch の origin/main は [#726](https://github.com/mikoto2000/rei/pull/726) の `638a542d0d5c1754071398ac3d85adc7be250ef7`。9-A 検証版 93a47be8a と独立 GO の系譜、統合後 CI 成功、S43 を確認。依頼 §3 の承認対象は [保全表](phase-09-a-storage.md)、[経路別評価](phase-09-a-routes.md)、[18シナリオ](phase-09-a-scenarios.md) に基づく合成データのみ。専用 checkout p9b/rei、実行者はローカルの作成者。生成先の作成・読書き、子 JVM の所有・終了、合成 Git の作成・照会だけを使う。既存 DB、実際の利用者の repository や資格情報、実 Runtime への発行、現用 writer 制御は対象外。実環境の操作権は得ていない。

正式版の再現には [コミット対応表](../../../scripts/rehearsal-versions.txt) の各ツリーから取り出した pom・src/main・.mvn を使う。c2 と c3 はいずれも S38 で C writer の境界が異なる。43 はこの checkout。JDK 25 で当時の実装を個別コンパイルし、実行時の外部ライブラリは現行テスト用 classpath に統一する。旧配布物全体の保証はしない。初回特性化で S28 の当時の業務 Repository と coordinator から S/C/M を生成、現行で S43 への移行とバックアップの生成を確認。独立領域を S の下に置くと ParentBoot が拒否したため別の兄弟ディレクトリに置く。各世代の実スキーマ・旧 writer の試験を開始条件の最終確認に使う。

## 実装前の調査と分担

- StorageMigrationCoordinator は .storage/instance.lock を保持し、StorageBackup が列挙するファイルのコピーと照合、履歴と user_version の確定を行う。現在世代なら照合のみ。C/M と外部の独立記録、合成 Git を含む同時点の証明は呼出側が負う。DB 間で commit を共有しない。
- C は Checkpoint、Goal、予定、旧レビュー・変更提案・旧実装、固定 Review と実装 event の正本。M は DurableSubAgentRepository。S は発行・会計・親受付・Dot・追加開示、W は旧印と独立証明。ParentBoot は配置に拘束される。復元位置の変更だけで再稼働させない。
- GrantSchema は旧決定を含む lineage の和集合を隔離し、GrantWriter・DotWriter・HostSchema と各接続が旧 writer を排除する。承認・予算・発行・停止は正規 ledger と既存の製品試験を再利用。独自の会計や移行 SQL は作らない。9-A は同一コピーの読取専用投影、復元証明は別に行う。
- [Phase 8 の順序](../../agent-delegation-phase8/persistence-and-recovery.md)、[R70](../../agent-delegation-phase8/implementation-progress/review-r68-r72.md)、[R93〜97](../../agent-delegation-phase8/implementation-progress/review-r93-r97.md)、[R103〜107](../../agent-delegation-phase8/implementation-progress/review-r103-r107.md)、[最終判断](../../agent-delegation-phase8/implementation-progress/review-r108-r112.md) を継承する。元 owner での照会と新規実行を分ける。合成の保持状態を作る DML は承認や発行を実行した証明に使わない。

## 受け入れ設計

[シナリオ原表](phase-09-a-scenarios.md#シナリオ) の各行と同じ番号で、世代・媒体・owner・初期状態・停止範囲を継承する。01〜04 は旧履歴、原資、各 Runtime の claim と部分観測、旧印を検査。05〜08 は所有と R70 の既知・不明・複数原資、別名を分ける。09〜13 は保護と媒体の片戻し、writer、予定・Dot、P/D。14〜16 は未受領、未統合、Git 公開。17〜18 は coordinator 中断と新しい拘束がある時の切り戻し。全行で通常対照と欠損・不確定時の拒否を組にする。合成 A の履歴を B に渡さない。復元単位内の名寄せは行わない。

移行前、移行後、障害後、検証済み別複製への復元、許可される切り戻し、再照会・再配送で各行の内容・ファイル・証跡を比較する。未解決のまま隔離・保留する事例と、正常に復元できる事例を区別する。全体を巻き戻した可能性が消せない場合、常に HOLD。U0/U1 GO、U2/U3 HOLD、U4・処分は HOLD かつ別承認。R62 の旧機能全体と 8-D 全体は PARTIAL。
