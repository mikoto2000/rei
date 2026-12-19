# Phase 8-D　R93〜R97 独立レビュー対応

[初回の製品経路](phase-08-d.md)・[初回の観測](phase-08-d-verification.md)・[今回の検証と独立レビュー](review-r93-r97-verification.md)

対象は、同じ本人が起票し、同じ turn 内で固定資料一件の `rei_read_source` を一度だけ許す隔離試験構成。実際の Shell、承認、ParentBoot、操作台帳、保護保存を通り、元の配送と両効果の範囲を証明する制御 RPC を使う。通常配布は従来の no-tools を維持し、実 Runtime への追加開示は無効。**8-D 全体は PARTIAL、実環境は NOT READY**。この判断は 0.162.1 の単発観測や Fixture の合否で変えない。

## R93

初回の照合は発行 ID、ordinal、payload、独立ファイルの存在を確認した。両方の外部効果が未確認でも S（storage.db）の追加 Operation だけを POSSIBLE から TERMINAL に変えると、復元を通過した。現在の結果参照や採用、観測小計も別時点に戻せた。履歴と現在状態の両方が揃うことを要求する。

### 保存と照合

1. 初回を P、追加を D と呼ぶ。同一の専用原資に二枠を確保し、元の親と Attempt、元の boot・lease のまま処理する。要求、実行、開示、発行は各段階で別々に判定する。P の人間決定を D の決定に転用しない。事前の固定決定も追加承認も一回限り。Grant debit は 0。無関係な Caller や Standing Grant へ拡張しない。
2. [HostDisclosure](../../../src/main/java/dev/mikoto2000/rei/storage/HostDisclosure.java) の正の連番は、予約、要求、取得、固定応答、承認、発行、受領、効果別の COVERAGE、ADOPTED の履歴。直前の digest、連番、段階、詳細から proof を計算する。要求には元の接続・thread・turn・call・型付き id、固定資料・応答版の拘束がある。独立領域の `source-<root>.<n>` と全段を照合し、末尾の現行像と次ファイルの不在も確認する。
3. [HostState](../../../src/main/java/dev/mikoto2000/rei/storage/HostState.java) は同じ schema 40 の `delegation_host_events` の負の連番を使う。元の scope、root、Attempt、前の proof、連番に、状態の digest、観測済み小計または unknown、Operation 数を束縛する。対象は Attempt 全列、予約、準備・承認の decision / target / kind、保護計画、親、原資・管理経路の登録と installation、ordinal 順の Operation と App Session。日常の boot 更新や停止と区別するため、親の現在の state / epoch / stop_version は停止証跡と別途突合する。保護本文は参照だけで済ませず、元の所有者で読み出し digest を照合する。
4. S の writer が直前像を検査し、変更と同じ transaction 中に新しい像を算出する。独立領域の `source-<root>.-<n>` を CREATE_NEW と force で先に固定し、S の証跡行を入れて commit する。DB とファイルを一つの atomic commit と仮定しない。プロトコルの進行、終端、採用のいずれでもファイルだけが先行すれば次の発行を拒否する。停止は破損中でも許すが、不一致の現行像を改めて証跡に記録しない。読取・復元で失われた証跡を補完しない。旧記録でこの根拠が足りないものも閉鎖する。DDL、バージョン、既存の旧 writer 拒否を維持した。
5. [HostReceipts](../../../src/main/java/dev/mikoto2000/rei/storage/HostReceipts.java) は同じ照合処理を起動、発行・切戻し、効果の確定、採用、診断で使う。P/D と独立した managed、各 op-* を検査する。P は claim だけで済ませず、launch、thread/start、turn/start の意図が確定した後も、実送信直前に同じ照合と lease の検査を行う。同一の読取内で経路の全件走査を原資ごとに一度行い、個々の発行照合は残す。ホスト行が消えても、計画種別、専用原資、親の source 権限を調べる。発行済みなのに所有行が見つからない場合は終端・採用を拒否する。Host 三表を失っても元の親や計画の痕跡があれば通常原資扱いに戻さない。通常台帳から同じ ID を指定しても元の開示経路の観測・確定権は得られない。
6. 親停止は独立 pending、C の停止意図、S の CLOSED と停止行、C 確定、独立 done の順。CLOSED は両証跡、元の要求、版と現在の root が必須。停止完了証跡が足りない状態を復元だけで完了させない。正規の OPEN の回収は元の停止手順を使う。復元に成功しても新しい応答先や送信権は発生しない。

### 効果と会計

| 独立に確認した効果 | P | D | 残る曝露 | 採用 |
|---|---|---|---:|---|
| 両方を保存 | TERMINAL | TERMINAL | 0 | 元の権限、検証、採用 CAS が必要 |
| P のみ | TERMINAL | POSSIBLE | 1 | 不可 |
| D のみ | POSSIBLE | TERMINAL | 1 | 不可 |
| どちらも未確認 | POSSIBLE | POSSIBLE | 2 | 不可 |

上表は両方を claim した場合。COVERAGE は各効果の上限で、証拠を得た瞬間には S の結果保存が未完了でもよい。P と D の保存の間で停止しても、保存していない側を解放しない。D には固定 frame、P には保護結果を対応付ける。両効果が終端し、P の検証済み参照と ADOPTED および COMPLETE が対応して初めて採用を認める。通常の中間状態と、証明のない終端への書換えを区別する。

turn の累積値は既知の小計。D の内数を足し直さない。確定額と内部呼出回数は不明のまま。DB だけが古い場合にも、同じ所有者の独立した連鎖から小計と発行数を保守的に表示する。独立側だけでは commit 成功、外部終端、採用を証明できない。根拠が足りなければ小計は不明、件数は安全側に拘束する。試験では D 発行前のバックアップへ戻しても 2 件と 70 トークンを残した。現在像だけが不一致で、元の連鎖と同一の instance・lease・起動世代を確認できる場合、停止に伴う interrupt と受信観測に限って許す。遅着した累積使用量の増分は専用の observed 記録に残す。この印は現在像の digest には一致せず、発行や採用の権限を回復しない。連鎖自体が検査不能なら追加記録は行わない。データを自動修復せず、元の原資を閉じて照合する。

## R94

DB の COMPLETE だけを見ると、同一 boot でも証跡を失った後に成果を再提示できた。初回の信頼済み配送は `SourceDisclosure.requireDelivery` で本人、起票世代、期限、決定と現在の証跡、ADOPTED を再確認する。show / stop / reconcile と budget usage / exposure では二次的な採用・本文投影を禁止した。Goal、DAG、Scheduler、Dot でも元の権限や業務版が必要という契約を保つ。

| host.evidence | 診断と運用 |
|---|---|
| MATCHED | 現在像と証跡が対応する。停止済みでも履歴は照会できる。過去の成功は新しい権限にならない |
| UNVERIFIED | 元の独立領域を検査できる boot がない。本人への状態は UNKNOWN。再実行しない |
| INCONSISTENT | 検査時の欠損・内容不一致・証明不能。UNKNOWN として当該原資の新規発行、切戻し、成果投影、曝露の解放を拒否 |

不一致時の段階や件数は診断用。参照、本文、応答の識別子は再提示しない。所有者の停止を優先し、route suspend と rollback の二つの transaction を区別する。前者で受付を閉じ、後者で原資と履歴を再確認する。失敗しても旧経路を開かない。DB と独立領域の同時巻戻しを完全に検出する保証はない。障害時は受付停止のまま、正規の保管履歴、C、S、承認、独立領域を保全し、元の操作に照合する。

## R95

以前は現在の Policy から承認待機上限を再計算していた。30 秒から 10 秒へ短縮して 30 秒に戻すと、同じ承認で 10 秒を過ぎても送信できた。

- 待機開始は元の要求受信。待機幅は当初の最大 30 秒と適用した各 Policy の最小。wall clock は計画・承認・Policy の絶対期限を、単調時計は元の開始からの経過と観測済みの残り時間を拘束する。どちらかが期限に達したら同じ実行世代の送信を永久に閉じる。閲覧と実行側の更新を同期し、時刻巻戻しや再緩和を挟んでも復活させない。閲覧中だけ待機禁止（0 秒）や期限消失を観測した場合も閉じる。
- 待機上限は元の決定の有効期限を延長しない。発行はさらに lease、親、承認、RPC の全てが現在有効な間に限る。待機中の短縮を正の履歴にも記録し、claim 後と transport 内で再検査する。観測する前に消えた外部設定の変更までは保証しない。
- 送信後の追加推論には元の計画と実行期限が残る。承認待機上限を追加推論の期限として扱わない。別 boot に生きた待機は持ち越さない。

## R96

従来は生存確認の直後から write までの間の失効を扱えなかった。現在は Channel が poll で元の接続と配送世代を記憶し、パース済み要求と照合する。型付き RPC id の再利用や別 thread / turn / call への付け替えを許さない。一回限りの Reply が失効・切断と送信を直列化する。効果の証明と D の内数も同じ世代から一緒に得る。

- 親の停止フェンス、S の writer、元の承認フェンス内で再検査し、D の POSSIBLE、op-*、CLAIMED を保存する。保存直後にも現行権限を検査する。人間の決定を待つ間は writer を占有しない。
- WRITING を commit してから一度だけ submit する。writeAttempts はこの引渡し意図を数える。直前に失効して 0 byte を保証できる場合だけ REFUSED。送信開始を確定できない例外・部分切断・応答消失では UNKNOWN を維持する。送信意図の保存だけで wire 上の送信を断定しない。
- 送信が戻れば WRITTEN、受領確認があれば ACCEPTED。いずれも両効果の終端の証明にはならない。EOF 後は poll も interrupt も行わない。再配送で同じ決定を消費し直さず、別 RPC や別 Runtime へ再送しない。実プロセスにはこの原子的な送信・効果証明の契約がない。

## R97

- [R97-A #706](https://github.com/mikoto2000/rei/issues/706) は実機の有効化判断。初回の Codex App Server 0.162.1 の loopback 観測（35 秒待機、POST 1→2、禁止したい入力と組込み要求、stdin EOF 後も 6 秒存続）を保全した。RPC 寿命と人間待機、実効 Tool と組込み Tool、自動文脈、追加発行の一回性、両効果の終端、切断・interrupt・強制終了、外部停止と課金停止、production Host の本人性と管理者証明、配備隔離・復元・旧 writer 排除を証明するまで無効。実資格情報・実推論・課金を伴う試験は今回行っていない。
- [R97-B #707](https://github.com/mikoto2000/rei/issues/707) は性能と責務管理。履歴 1 万・10 万以上、同時待機 1・4・16、発行・診断・復元の p50 / p95 / p99、ロック・SQLite、polling、保護領域と証跡の容量を計る。[DAG #699](https://github.com/mikoto2000/rei/issues/699)、[Scheduler #701](https://github.com/mikoto2000/rei/issues/701)、[Windows CI #703](https://github.com/mikoto2000/rei/issues/703)、[Dot #704](https://github.com/mikoto2000/rei/issues/704) と対象を分ける。キャッシュによる証跡省略や履歴削除は採用しない。
- [8-E](../implementation-briefs/phase-08-e.md) は統合済み契約を保全した固定一件のみで開始可能。[9](../../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md) は原資、旧 writer、独立保管と復元、[10-D](../../agent-delegation-phase1/phase1-f/implementation-briefs/phase-10.md) は SDK 固有の有効化証拠を扱う。これらの実装は今回の範囲外。
