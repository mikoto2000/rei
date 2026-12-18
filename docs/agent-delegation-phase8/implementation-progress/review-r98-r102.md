# Phase 8-E　指摘根拠・人間の確認・履歴照合（R98〜R102）

[初回の実装と操作](phase-08-e.md)・[初回検証](phase-08-e-verification.md)・[今回の検証記録](review-r98-r102-verification.md)

## 提供範囲

信頼済み Host が明示的に選択されている場合に限り、local-shell の人が手動で静的な固定資料一組を Plan HTTP に送る。通常資料、固定リポジトリ資料、教材が対象。送信承認、ホスト採用、必要時の別評価、人間受領、個別解消確認、修正提案の新しい承認、実装・適用の判断は独立。提案は Change Set 保存まで。既存のレビュー、旧継続 claim、通常チャットと /resume は変更しない。通常の Shell・MCP への自動登録なし。

8-D は限定経路 PASS、全体 **PARTIAL**。実 Runtime の追加開示は無効。[#706](https://github.com/mikoto2000/rei/issues/706) と [#707](https://github.com/mikoto2000/rei/issues/707) は未解決。実環境は **NOT READY**。実資格情報、外部推論、課金、本番 DB は検証に使わない。

## R98　資料と指摘の根拠

初回は資料ごとの一引用を同じ資料の全指摘に流用し、パス・基準・メッセージ中心に旧 ID を選んでいた。同じ説明を別の行に書いた場合や別リポジトリの同名ファイルで誤対応する。次の二層に分離した。

* 固定 manifest は入力順に source（referenceId）、path、digest、series を持つ。series は種別・論理対象・パスを JSON にした SHA-256。通常資料と教材では target が論理対象。同じ依頼を再レビューするなら target を維持し、入力キーと revision で区別する。REPOSITORY の論理対象は宣言リポジトリ ID。宣言 SHA を系列や内容の判定に使わない。
* 各 finding は ID、発見版、対象資料 ID・パス・内容 digest、基準、深刻度、記述、根拠版と系列、引用原文、引用 SHA-256、位置、対応根拠、旧候補、状態を持つ。location は path と1始まりの行番号（LF を数える）、offset は Java 文字列の先頭からの UTF-16 単位。引用は資料中の一意な連続部分で、重なりを含む反復や行の不一致は拒否する。原文は保護した資料と応答から再構成する。C には manifest、索引と検証用ハッシュを保存する。

### 結果形式

共通 Plan HTTP、親コマンドの fixed-review/v1、他の Backend の schema は維持。固定レビューの検証器が references の順序・ID・path・sha256・quote を全資料で検証したうえで、findings 内の quote を照合する。同一 referenceId に一指摘だけなら、quote 省略時に資料の引用を使用できる。複数なら個別 quote が必須。入力の一部の例を示す。

~~~json
[
  {"referenceId":"source-1","criterion":"accuracy","severity":"high","location":"docs/a.md:1","quote":"original","message":"unsupported"},
  {"referenceId":"source-1","criterion":"accuracy","severity":"high","location":"docs/a.md:2","quote":"second","message":"unsupported"}
]
~~~

1依頼16版、1版16資料・32基準、1応答128指摘、持越し込み256指摘、引用2048文字まで。計画・開示本文の既存制限も同時に適用する。多数の旧 ID と引用 hash が計画に収まらない場合は承認前に拒否し、欠落させて送らない。個々の最大値を同時に達成できるという保証はない。

### 同一性

FindingIdentity がバッチ全体の対応候補を先に数える。モデルからの previous は候補であり、未知の ID、系列・基準違いは拒否。自動継承には系列・基準・一意な引用・記述の完全一致と双方向の一意性をすべて要求する。資料 digest と位置が同じなら CONTINUING、行移動や本文変更なら CHANGED。解消履歴があれば REOPENED が優先する。

記述の言い換え、同じ位置の別問題、同文の別引用、一対多・多対一で機械的に確定できない場合は独立 ID を作り、候補があれば UNVERIFIED_CANDIDATE と candidates を残す。候補なしは NO_MATCH。継承は UNIQUE_EVIDENCE。新 ID は依頼・版・応答内位置・根拠・記述・基準に束縛する。旧行の自動統合、意味の類似度や応答順による決着は行わない。異なる問題が引用も記述も完全に同じ場合の意味判定、手動 ID 統合は提供しない。

## R99　解消報告と確認

初回は資料と引用の変化・モデルの申告を強く扱い、直前の状態が未評価になると過去の解消を見失った。今回の state はその版の評価、lifecycle は OPEN / RESOLVED、proposal は修正後の根拠と確認可否を表す。

|入力・確認|処理|
|---|---|
|旧指摘の省略|同じ対象・基準なら UNEVALUATED、範囲外なら OUT_OF_SCOPE。ライフサイクルと確認済みの証拠を保つ|
|モデルの解消申告|previous、同じ記述・系列・基準、一意な対応、変更した資料、旧引用の消失、新しい別引用と位置を要求。RESOLUTION_PROPOSED のまま OPEN|
|資料の別箇所だけの変更、旧引用の取り直し|旧引用が残る等の矛盾は拒否。変更だけでは解消できない|
|送信承認、評価 PASS、accept|一括解消なし。人間受領は結果版と必要な評価の receipt を固定する|
|人が修正前後を確認し個別に確定|同じ受領・結果 digest・指摘 ID・根拠 proof で追加専用の RESOLUTION_CONFIRMED を記録。照会時の状態は RESOLVED。対象以外は変えない|
|再出現|確認を経た旧根拠が一致すれば未評価・対象外を挟んでも同じ ID で REOPENED、OPEN に戻る。再解消・再発も同様|

未実施検査、証拠不足、対象資料不足、Capability 不足、評価不能は unverified に記録する。モデル側の申告が一件でもあれば影響不明として確認を拒否。ホストは複数資料の横断的意味、教材の未達前提・演習・参照先検証、リポジトリ探索・ビルド・テストの未実施を加える。今回の独立例外は REPOSITORY の一資料で基準が予約語 `literal`、未確認がホストの探索・ビルド・テストのみの場合。人が旧文字列の消失と新文字列の存在だけを判断する基準に限定する。動作、ビルド、網羅性等を問う場合には使わない。人も必要な検査が未完了なら確定しない。未確認を機械的な検査成功へ読み替える経路はない。

### 操作例

[初回のコマンド](phase-08-e.md)で各版を plan、承認、run する。独立評価が必要なら evaluate で新 ID を起票し、その計画も個別に承認・実行する。同じ系列の第2版を作る例を示す。再レビュー前に第1版の必要な処理を終えること。

~~~text
/review rerun <id> --rev 1 --key input-2 --target v1 --source docs/a.md --criterion accuracy
/review plan <id> --rev 2 --profile personal
/approval approve <approval-id>
/review run <id> --rev 2 --plan <plan>
/review status <id> --rev 2 --format json
/review accept <id> --rev 2 --digest <digest>
/review confirm-resolution <id> --rev 2 --digest <digest> --finding <finding-id> --proof <proposal-proof>
~~~

`data.report.findings[]` で対象、原文、位置、proposal の新旧根拠と eligible を確認する。最後の値は `proposal.proof`。履歴の照合結果を表す `data.proof` とは区別する。CLI は人の確認を要求し、親 Tool に確認操作を追加しない。同じ確認の再配送は新規行も外部消費も作らない。親の結果 Tool は現行の有効なレビューに加え、含まれる引用・解消根拠の各版に result 許可が必要。許可不足なら全体を拒否する。

## R100　受領と証拠

初回の status は現行かつ有効な受領の照合に偏り、過去版や停止後に独立評価の証拠が失われても本文を提示し得た。今は履歴の事実、現在照合できること、今できる操作を分けている。

1. Project / Session / root / principal を照合する。本文、実行、受領、提案には選択 Host・owner epoch・現在権限・期限を要求する。現在版での新しい操作には有効な root と現在の依存関係が必要。
2. C の job と全 seq のイベント、各独立証跡、次 seq の不在、前版の最終 image、計画・承認・固定資料・評価基準を照合する。S の root、admission、予約、Attempt、Operation、終端と保護応答、独立の採用証跡、C の親コマンドと結果版を再検証し、指摘を再構成する。
3. 受領のある全版で、評価必須なら元依頼・版・結果 digest から別評価の ID を決定する。EVALUATED、同じ所有者・manifest・種別・対象・パス・基準、元版への正確な Link、別計画・Operation・Role、保護した PASS と対象 digest、評価自体の C・S・独立証跡を検証する。評価に渡すレビュー結果は採用した保護応答。過去版から再構成した引用の一括転送を避ける。
4. 元の authority・結果版・評価 digest（不要なら null）で receipt の一致を確認する。受領後の解消確認は receipt を変えず、個別の証拠を再適用する。停止は発行権限を閉じる。評価完了の行は維持し、後続版が参照する旧版の末尾に停止イベントを足さない。
5. 保存した提案では元の受領・必要な評価・版・結果・対象 finding と一ファイルの baseline を再照合する。別承認の提案結果と Change Set のプロジェクト・root・パス・変更前後の本文および記録のハッシュを確認する。新規提案は現行かつ有効な受領の NEW / CONTINUING / CHANGED / REOPENED に限る。保存済みの Change Set を削除・再生成・適用しない。

|詳細 status|解釈|
|---|---|
|receiptRecorded / proposalRecorded|確認できたイベントに残る受領・保存事実。イベントそのものの裏付けを失えば表示を控える。省略を未受領と解釈しない|
|proof=MATCHED|必要な履歴を現在照合できた。旧版・停止済みでも履歴照会可。現在の実行許可とは独立|
|HELD、proof=UNVERIFIED|欠落、不一致、現在権限の不足等で完全な照合ができない。本文、使用可能な receipt、Change Set 参照を返さない。証拠の補完、再評価、再受領、再送はしない|
|current / active|当該依頼の最新版か、当該 root が有効か。保存済み提案では from に元 id・revision・digest・finding、sourceCurrent / sourceActive に元レビューの状態を別掲。評価が停止した場合を含め、発行時は依存先の権限を改めて検証する|

診断、stop、reconcile は正規所有者のための操作。reconcile は既存の証拠を照合する。UNKNOWN、消費済みの承認と予約、使用量と未確認外部曝露を維持し、再配送で発行しない。

## R101　案B

宣言 Git SHA と資料の実体を同一視しやすかった。REPOSITORY の target は空白だけの ID や前後空白を許さず、`repo@<小文字16進40桁または64桁>` を指定する。plan、status、結果、履歴、再レビュー、修正提案の照会で scope の declaredRepository / declaredSha と gitVerification=UNVERIFIED、実体の順序付き manifest を区別する。指摘の evidence は根拠が属する版の系列・宣言 SHA・検証状態を持つ。持越しの際は当該 revision の scope を参照する。

|比較|扱い|
|---|---|
|同じリポジトリ・パスで宣言だけ変化|実際の digest が同じなら資料は同版|
|同じ宣言でも digest 変更|資料は別版。個別根拠の一致は別途照合|
|別リポジトリで同名ファイル|系列が異なり ID を継承しない|
|提案・後続実装|確認した一資料の本文・digest が baseline。後続工程で新たに固定・照合する|

checked は順序、資料 digest、逐語参照の静的検査。coverage は UNVERIFIED。未実施事項は report.unverified を確認する。commit 実体照合（案A）、追加取得、Git 操作、リポジトリ探索、ビルド、試験実行をレビュー経路に追加していない。

## 永続化と復元

[初回の保存順序](phase-08-e.md#永続化と順序)を維持する。S は storage.db schema 40 のまま。C は review_jobs と review_events の JSON を拡張し、既存の view を維持する。ReviewHistory は ParentBoot の排他内で C の transaction を開始し、履歴の組と独立ファイルを照合する。S の既存の認可・予約・操作・採用、C の結果保存と独立媒体の間に分散原子性を仮定しない。各追記で次版の独立証跡が存在しないことも確認し、C のみの巻き戻し時に前版を変更しない。C の新イベントは同じ transaction で追加し、独立の seq 証跡を commit 前に置く。片側だけの確定では保留する。確認は withReviewDecision 内で追記する。採用時の索引は保持し、review_findings 単独で解消済みと判断しない。確認イベントと照合後の status が必要。

* 形式2は job.format=2、manifest、索引 basis、確認後の confirmations を持つ。旧形式では追加項目の null をシリアライズせず旧 image を維持する。C の両表に INSERT_v2 トリガーを追加し、初期化を繰り返しても旧 INSERT ガードと UPDATE・DELETE 禁止を残す。C の専用 Connection は処理中だけ v1 と v2 関数を登録する。v1 のみを持つ旧プロセスの追記は失敗する。S の既存 writer 排除を維持する。
* format のない初回 8-E の行は historicalOnly、UNVERIFIED。所有者と旧記録・証跡の照合後、旧 ID・保存状態・受領の有無を履歴として提示する。既存の解消記録や評価参照・保護応答・digest は保全する。新しい根拠・解消確認・Git 証明・独立評価を合成せず、旧 ID の自動取り込みや有効な新規操作を認めない。さらに以前の ExternalAgent レビューは従来の legacy 読取 adapter を維持する。

## R102 と後続工程

[履歴・指摘照合・独立証跡の長期性能と責務整理 #709](https://github.com/mikoto2000/rei/issues/709) に登録。DAG #699、Scheduler #701、Windows CI #703、Dot #704、追加開示 #707 と関連する。1・4・8・16版、128件と持越し込み256件、複数資料・複数引用、原資全体1万・10万操作以上、同時受付・競合・停止、媒体遅延、C の transaction とロック、C・S・WAL・独立媒体、retention・復元、p50 / p95 / p99 を後続で計測する。今回は短時間の観察のみ。ReviewService の業務判断と依存照合、ReviewHistory の永続化、ReviewReport と FindingIdentity の検証境界は長期評価と併せて検討する。証拠照合や現行認可を省略するキャッシュは導入しない。

[8-F](../implementation-briefs/phase-08-f.md) へ渡すのは検証状態を伴う候補と参照のみ。[Phase 9](../../agent-delegation-phase1/phase1-f/implementation-briefs/phase-09.md) で旧参照、同等性、旧 writer と受付の切替を別途判定する。どちらも今回は実装しない。
