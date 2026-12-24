# Phase 10 から Phase 11 への引き継ぎ

[最終評価](phase-10-final-assessment.md) · [証拠対応表](phase-10-evidence.md) · [Phase 11 依頼書](../phase1-f/implementation-briefs/phase-11.md) · [案C'' の運用](phase-09-direct-operations.md)

## 開始と停止

限定検証の準備は CONDITIONAL GO。独立した最終受入、main 統合とその CI を確認し、実際に採用する版・配布対象・承認範囲で再判定する。今回の範囲にリリース、有効化、配備先の読取り・初期化・切替は含めない。production Host 無効。6 Backend で本人性や課金、外部効果の不明を別経路に逃がさない。依存する能力だけを閉じ、本人の診断と記録保全を続ける。2026-12-24 の [#761](https://github.com/mikoto2000/rei/pull/761) の main 統合（`d7157ae1be8055db3fa6b36be171927a70c98dfa`）とマージ後 CI を経て、Phase 10 の限定開発範囲は正式完了した。実環境は引き続き NOT READY で、本節の条件は有効のまま。

|条件|証明が必要な内容と不成立時の扱い|
|---|---|
|版と身元|SDK、Runtime、protocol、launcher、配置ツリー、権限と更新経路を OS・CPU ごとに照合。実 Runtime の GitHub 主体、委任権、組織の制約、モデル利用権、実課金先・経路の証明がない場合は静的管理まで。ログイン名だけで独立枠を設けない。改名・再登録・複数 Profile では R43 に従い原資 lineage、旧消費・不明使用量・曝露、独立証跡を継承し、並行別名を拒否する|
|10-D|元プロセス・接続世代・Session・turn と型付き ID の再利用、本人の承認待ち時間、失効と送信の排他、callback 終了後の再要求を実測。実引数と実ペイロード、内蔵 Tool・MCP・入力要求・自動文脈・通信先を検証。返信回数、内部 retry、追加推論数、効果ごとの外部終端と累積・差分使用量を独立照合。実機証明が揃うまで返信禁止|
|10-E|再認証と新世代を同じ主体・支払元に結ぶ証明、履歴の統合性、未配送区間、重複、元管理親、実停止と課金停止を照合。受信済みの照会と既存実行への再接続、新 Operation の権限を分離。元 boot の喪失時は自動復元も再送もしない。使われない継続情報に期限回収と容量制限が必要|
|停止・異常終了|Runtime 子孫を含む強制終了、JVM crash、OS 再起動・電断、片側復元、保持接続と旧 writer の排除。Windows Job Object 等と Linux process group 等の離脱例、所有権、隔離 home の資格情報残存を実測。PID や名前だけで回収しない。ローカル終了、abort 受付、外部停止、課金停止を個別に示し、立証まで台帳と外部曝露を保持|
|10-F|実効 OS 隔離と通信許可、実ファイルの読み書き範囲、Git の公開先・署名・所有権、評価者の主体と文脈分離を証明。実編集・任意コマンド・実運用先の Git 操作を許可しない。合成の検証結果を実リポジトリへ一般化しない|
|配布|Windows x64、Linux x64 と ARM64 は別判定。WSL2 での確認を Linux 全般に外挿しない。実行形式、依存物・ライセンス・notices・サイズと通常機能を検査。R44 の multi-release JAR、JNA、reflection、Jackson、ServiceLoader、resource、stdio、callback、回収を Native 実体で検証するまで起動拒否。JVM 限定提供も選択肢。R45 の診断・証拠ひな形は任意。秘密や権利を推測・自動承認しない|
|運用・案C''|実機の管理者診断と権限分離、媒体独立性、全媒体の同時巻戻し、復元完了時間、容量低下時の受付停止、片側復元時の再発行ゼロを確認。旧実行・不明曝露を残したまま経路を開かない。実設置単位で棚卸し、offline・旧 writer 排除、保全と復元演習、処分範囲・不可逆性の明示承認を経て切替を別途判断。旧経路への再接続は提供しない|

## #760 の解消（継続情報の上限と期限回収）

[設計](issue-760-session-retention-design.md) · [性能](issue-760-performance-results.md) · [検証](issue-760-verification.md) · [最終評価](issue-760-final-assessment.md)

Copilot Session の継続情報は起動単位のプロセス内だけで、未使用・計画作成中・承認待ちを合わせて 64 枠。期限は元計画と承認の早い方で、元計画の 300 秒を再付与しない。壁時計と単調経過の遅い側で判定するため、時計の巻戻しや設定更新で失効済みの権限は復活しない。前景の操作時と 10 秒間隔の予約で期限切れを回収し、実行中・参照中の候補は参照が外れるまで壊さない。再起動後は空で、同じ受付の再提示で追加発行・追加消費は生じない。永続台帳の操作・承認・予約・Grant・独立証跡は回収対象に含めず、従来どおり保全する。実行結果と `budget usage` に `continuationRetention` と `continuationLimit` を表示する。

Windows x64 と WSL2 Linux x64 の合成計測では、64 件の上限超過 6,400 件を含む反復で保持件数は 64 件を超えず、期限回収後は 0 件になった。旧二辞書の対照は同じ 6,400 件を保持し続けた。追加した 1 回継続の契約、失効・停止・UNKNOWN・再配送は製品経路の試験で維持を確認した。

実 Runtime に固有の Session 再認証・新世代・実行中への再接続、別 boot の自動復元、実機の停止・課金停止は未実証のまま（#759）。production Host と実 Runtime 追加開示は無効のまま。OS 強制隔離と Native 実体は UNVERIFIED のまま維持する。

## Issue と検証の対応

2026-12-24 の読取。Issue 状態は運用上の記録。今回の合成試験では更新していない。

|対象|状態|技術上残ること|
|---|---|---|
|[#706](https://github.com/mikoto2000/rei/issues/706)|OPEN|App Server の五条件は元実体と id、実効 Tool、追加効果の数と終端、停止、配備管理。8-D 全体は PARTIAL のまま。10-D は同じ観点で SDK 固有の実証が別途必要|
|[#759](https://github.com/mikoto2000/rei/issues/759)|OPEN|Copilot SDK の実 Runtime 契約・追加開示・Session 継続の有効化条件。合成の範囲で 64 枠と期限回収を実装したが、実機の再認証・新世代・再接続・実停止は未証明|
|[#760](https://github.com/mikoto2000/rei/issues/760)|解消|起動単位の継続情報は 64 枠以下、期限は元計画と承認の早い方。実 RT の自動復元・再接続は含めない|
|[#699](https://github.com/mikoto2000/rei/issues/699)、[#701](https://github.com/mikoto2000/rei/issues/701)、[#704](https://github.com/mikoto2000/rei/issues/704)|OPEN|DAG、Scheduler、Dot の長期反復と並列負荷、履歴・証跡の保存容量。今回の自動実行は管理親の一件限定|
|[#707](https://github.com/mikoto2000/rei/issues/707)、[#709](https://github.com/mikoto2000/rei/issues/709)|OPEN|開示承認待ち・独立媒体の照合、レビュー履歴と指摘突合の費用。SDK 待機時間と提案を含め実測|
|[#728](https://github.com/mikoto2000/rei/issues/728)|OPEN|移行・復元演習の証拠、継続実行と資材の管理。旧 writer 除外、保全媒体の確認が必要|
|[#703](https://github.com/mikoto2000/rei/issues/703)、[#732](https://github.com/mikoto2000/rei/issues/732)|CLOSED|Windows CI 時間変動・打切り時の診断と Goal 停止競合。ローカル分割照合で hosted runner の時間を保証しない|
|[#713](https://github.com/mikoto2000/rei/issues/713)、[#716](https://github.com/mikoto2000/rei/issues/716)、[#722](https://github.com/mikoto2000/rei/issues/722)|CLOSED|隔離実装、共通混在負荷・障害復元、読取診断の承認済み評価を維持。SDK 履歴を含めた長期容量や実設置時間は再見積もり|
|[#733](https://github.com/mikoto2000/rei/issues/733)、[#735](https://github.com/mikoto2000/rei/issues/735)、[#736](https://github.com/mikoto2000/rei/issues/736)、[#737](https://github.com/mikoto2000/rei/issues/737)|CLOSED|[#733](https://github.com/mikoto2000/rei/issues/733) は not planned。検索、競合、バックアップ、容量予測の状態から実機保証を導かない。新しい原資・使用量・同時数で測定|

後続候補は二件。優先度高は Copilot 固有の要求寿命、効果別終端と再接続時の本人性を同時に検証する実機試験で、[#759](https://github.com/mikoto2000/rei/issues/759) として起票済み。[#706](https://github.com/mikoto2000/rei/issues/706) の App Server 用 RPC 観測では代用できない。優先度中だった継続候補の件数上限と確実な期限回収は [#760](https://github.com/mikoto2000/rei/issues/760) で実装し、起動単位の 64 枠、元計画と承認の早い方を期限とする失効、再起動での空を検証した。連続起動時の残留領域の計測は、辞書がファイルを作らないことを確認した範囲で継続する。実 Runtime の別 boot 復元・実行中の再接続は未実証のまま。
