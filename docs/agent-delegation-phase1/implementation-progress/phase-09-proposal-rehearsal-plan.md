# 一件置換提案　9-A・9-B 補足検証計画

基点 [#755](https://github.com/mikoto2000/rei/pull/755) の `a4184a42c7fdbae61e49f7f916619bbbf1256de5`。目的は [T0/T1](phase-09-c-scope-proposal.md) の不足を同一の閉鎖点で再評価すること。[着手条件](../phase1-f/implementation-briefs/phase-09-c.md) は維持する。B01〜09 は本補足内の番号。従来の B14 を変更しない。

|対象|事前の合格条件|
|---|---|
|B01〜03|旧 Codex の依頼と成功済みレビュー、8-E の本人受領と個別承認を別々に通す。合成 Project の docs/a.md、original → proposed で二 UUID を維持し三つの hash と業務参照を照合する。SQL で業務履歴を補わない|
|B04〜06|S43/C/M、元資料、保護物、所有印と独立証跡を一括閉鎖。排他と最新 tip、復元後の全行と媒体、元設置での再照会、異なる配置の拒否、再配送後の件数を検査|
|B07|別の合成領域で両保存 API を空・通常・127・128と超過要求、終端行と guard の有無で比較。拒否と枝刈りも観測対象|
|B08|正規の追加記録と停止後、旧点は拒否、最新点を隔離復元。独立印の欠落や別主体・失効を受入れ根拠に使わない|
|B09|[正式条件 I1〜6](phase-09-c-readiness.md)を操作別に判定。U1 の比較、照会、生成、保存、受領・採用、適用、commit、merge を分ける|

[9-A](../phase1-f/implementation-briefs/phase-09-a.md) の限定比較、[9-B](../phase1-f/implementation-briefs/phase-09-b.md) の最新閉鎖証明、[R118〜122](review-r118-r122.md) の全媒体比較と別配置拒否を使う。S43 の現行世代のみ。Windows と WSL2 の隔離試験で、外部応答は固定または loopback。実環境の有効化、利用者データの読取・処分、製品や旧経路の変更、切替の実装は行わない。
