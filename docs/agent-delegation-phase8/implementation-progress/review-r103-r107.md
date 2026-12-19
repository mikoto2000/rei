# Phase 8-F　独立レビュー R103〜R107 と本人の操作

[初回の手順](phase-08-f.md#本人の操作)・[今回の検証記録](review-r103-r107-verification.md)・[正式依頼](../implementation-briefs/phase-08-f.md)

信頼済み試験 Host が所有する専用の合成 bare repository で、手動の本人が `note.txt` 一件の置換を扱う。初回の実装記録と検証記録は当時の履歴として残す。停止、現在性、評価、改版には本書を適用する。通常 Shell からの利用、実利用者の資産、モデルの直接編集、任意コマンド、追加資料の取得、任意テスト、外部推論は対象外。U1〜U4 と P8-U1=C を維持する。

## R103　証跡欠損時の停止

以前は全履歴を復元できなければ停止できず、業務の STOPPED と親停止が分かれ、部分確定を安全に再提示できなかった。[ImplementationHistory](../../../src/main/java/dev/mikoto2000/rei/implementation/ImplementationHistory.java) と [ImplementationService](../../../src/main/java/dev/mikoto2000/rei/implementation/ImplementationService.java) は停止時だけ、本人の手動 Shell、Host の cancel 権限、C の先端 revision、同じ project・session・local-shell のその版の行と独立した連番証跡の一致で対象を確認する。提案や評価の保護本文は認証に使わない。この縮小した確認を run、受領、Git 操作には使わない。

1. 本人は `/implementation cancel <id> --rev 1` を送る。所有者不一致は拒否、対応する所有証跡を一件も確認できない場合は `OWNERSHIP_UNAVAILABLE`（終了 5）。別の所有者への移転や本文の開示をしない。版違い、媒体競合、受付を証明できない場合は終了 6。管理者が C の所有行と独立証跡を原本で照合し、同一世代に限り再提示する。
2. 既存の設置排他内で対象世代の独立要求を記録する。世代は project・session・principal・依頼 ID・revision で決まる。要求と確認に別の識別子を使い、既存の世代許可にも段階を追記する。業務履歴の全検証が通る場合だけ STOPPED を一度追記する。STOPPED、独立要求、確認済み記録、世代の停止記録のいずれでも発行を閉じる。判明した欠損を新規記録で置き換えない。
3. 排他を抜け、評価と提案の二つの固定 slot を個別に処理する。既存の [ParentBoot](../../../src/main/java/dev/mikoto2000/rei/storage/ParentBoot.java) が、その本人の登録済み親だけを照合して止める。親がまだ開いていないときも世代の停止で遅延開始を閉じる。片方の停止が失敗しても他方を試す。親に通知を試みただけでは、保存できなかった停止要求の受付成功を返さない。
4. 親の `.pending`、C の intent、S の CLOSED と停止行、C confirmed、`.done` の順を維持する。C の未確認 intent があれば S が OPEN でも CLOSED でも元の親証跡と `.pending` が必要。S のみ確定したときは同じ要求・元の revision を検査して C の確認へ進む。欠損が残る間は保留。停止処理で欠けた所有・受付証跡を再発行しない。

| 応答 | 判断と次の操作 |
|---|---|
| `stop=REQUESTED` | 要求が残っている。親、確認、媒体に未照合があれば保全して同じ cancel を再提示 |
| `stop=CONFIRMED` | 対象の受付閉鎖を確認。過去の確認は現物の完全性や実行終了を証明しない |
| `executionStop=UNCONFIRMED` | モデルや処理の実停止は未確認。子の終了や費用消滅を推定しない |
| `business=HELD` | 業務の STOPPED を確認できない。正常な採用には進めず、同じ cancel で再照合 |
| `current=HELD` またはエラー | 欠損や不一致を原本で照合する。受付未確認のときは成功として扱わない |

実行中の停止も既存の消費・観測済み使用量と UNKNOWN を保持する。停止後の新しい実行、受領、commit、merge、次版への進行は禁止。既公開 ref の巻き戻しも行わない。公開済みで C の結果だけが失われた場合の `reconcile` は後述の読戻しに限る。

## R104　期限と失効

従前の時刻と登録の比較だけでは、時刻を戻すと承認が有効になる。R95 の期限を短縮する考え方を使い、RPC や資料開示の許可を持ち込まず、[ImplementationLifetime](../../../src/main/java/dev/mikoto2000/rei/storage/ImplementationLifetime.java) を ParentBoot ごとに共有する。

- 起票の独立証跡に対応する世代許可を一度だけ作る。起票行の像と発行時刻を記録し、期限は保護された登録から採る。ファイルが欠けた既存版は再発行不可。初回実装の旧記録に後から有効な許可を与えない。
- 生存中は絶対期限までの残量と直前の残量から単調時計の経過分を引いた値の短い方を使う。起票前への逆行、単調時計の逆行、残量ゼロは失効側。観測した EXPIRED / REVOKED は同期して追記し、同じ boot でも残量ゼロを維持する。再起動後は永続記録と現在の登録、壁時計、実行権限を再検査する。単調時計の値を異なる boot 間で比較しない。
- 実装、固定検査、評価、受領、各 Git 操作で登録全体、epoch、期限、必要な許可、設定版、実効 actor を確認。登録の交換や期限緩和、deny を解除しても観測済みの拒否を取り消せない。承認・計画・評価・Git claim の使い回しもできない。継続的な外部監視は行わないため、未観測の変更を Host が同一 epoch で巻き戻す運用は禁止。独立領域を含めた一括巻き戻しや信頼時計の破壊を検出する保証はない。
- 停止・状態照会には各自の本人権限を使う。照会時に権限喪失を観測すればその世代を閉じる。既公開 Git 成果の `/implementation reconcile <id> --rev 1 <claim>` は元の登録、所有・公開証跡、両 Attempt、固定成果、object と ref を照合して結果だけを補記する。期限を延ばさず、改めて ref を書かず、未確定な効果を再実行しない。

## R105　基準ごとの根拠

従前はモデルが返した判定と理由だけでは基準を裏付ける箇所が不明だった。[Assessment](../../../src/main/java/dev/mikoto2000/rei/implementation/Assessment.java) は 8-E の個別引用と同じく、保護された対象版との対応を Host が再計算する。

| 証拠 | 確認できる内容と限界 |
|---|---|
| 機械検査 | `literal-v1` の固定した二つの検査記録、同じ patch の digest、置換後本文の指定文字列。ビルドや一般的な要求の充足は証明しない |
| 独立判断 | 仕様、artifact、評価 Attempt・子・モデル、選定根拠、応答証跡、基準 ID と本文 SHA-256、`modelVerdict` と理由。各 ID が過不足なく一回必要 |
| `basis` | `note.txt` の変更後の版、固定 diff の digest、hunk 内の一意な追加行と引用、recipe と検査 digest、機械検証の対象内か。行番号は固定差分内の位置 |
| `missing` | 評価者の不足申告と Host 側の不足理由。削除行・ヘッダー・重複・引用なし・別基準・文字列と無関係な引用を根拠にしない |
| 本人の決定 | 全基準の有効判定が VERIFIED かつ不足なしでのみ受領可能。独立評価、受領、commit、merge を別々に保存 |

現在の機械検査の適用範囲は基準本文が `contains ` に登録文字列を続けたものに一致する場合だけ。例えば `contains after` に対して一意な `+after` があり検査も成功している場合、独立した判断の根拠にできる。`the build works offline` は同じ検査から確認できず、モデルが VERIFIED と返しても有効判定は NOT_VERIFIED。理由だけで補完せず、却下は可能。旧評価の ID は保護本文の当時の JSON で算出し、新規フィールドを補って再採番しない。

P8-U1=C を維持。[R61 の選定](phase-08-f.md#p8-u1c-と-r61) の主体・管理者・権限の独立性、モデル多様性の下限、登録と実測の照合、同じ成果の恣意的再選定禁止を継続する。評価者に操作権限を与えない。

## R106　案Bでの継続

同じ依頼の次版に旧 repository を再利用すると、一つしかない専有領域を安全に分離できない。本人が明示的に次版を依頼し、信頼済み Host が新しい合成 bare repository を正規登録する。旧版でまだ領域を確保していない場合も同じ要件を課す。同一 repository 内の複数 Worktree、自動処分、所有の付替え、否定的評価の自動再実行は行わない。

1. 本人が `/implementation status <id> --rev 1` で先端を確認。REQUESTED、PLANNED、APPROVED、TEST_FAILED、REJECTED からだけ進める。評価を受けた場合は `/implementation reject <id> --rev 1 <artifact> <evaluation>` で却下を明示する。評価済みのまま、受領済み、停止、未確定の実行・公開、保管不整合では進めない。
2. Host は同じ本人・会話で、全前版より大きな epoch と、全前版と異なる絶対パス・物理 identity を持つ別の合成 repository を登録。新しい seed、baseline、専有・隔離条件、期限、固定 recipe、実装者、評価候補を検査する。登録は試験 Host の責務で、任意パスを CLI から渡す機能はない。確保済みの旧領域は元の所有証跡、現物・patch、該当する実装と評価の受付・消費を照合し、保持する。
3. 同じ delivery を指定し、[本人の操作](phase-08-f.md#本人の操作)の例の objective を更新して `/implementation request delivery --rev 2 <spec-json>`、`/implementation plan <id> --rev 2` と進む。旧判断、旧先端の証跡、仕様と repository の識別子を `previous` に残す。全操作を `--rev 2` にし、新しい計画の approve-run、run、test、evaluate、accept を行う。commit、merge はそれぞれ新しい artifact・commit とこの版の base で本人が判断する。
4. 旧版の status は `successor` と `latestRevision`、旧評価、却下、消費を表示する。通常の過去版は HISTORICAL。完了した子の使用量は保護結果から読み、S や独立証跡と不一致なら `usageEvidence=HELD` とする。業務履歴の連鎖を復元できなければ照会も閉じる。新旧を切り替えて同じ承認を使ったり古い版を更新したりできない。

[永続化と復旧](phase-08-f.md#永続化と復旧) の C の連番、S の schema 40、独立領域、Git を引き続き利用。今回の追加 migration はない。1依頼24版・512行の上限を維持。別媒体の同時確定は仮定しない。媒体が欠けた場合は最後の完全な組と現物を突き合わせ、未知をゼロや未実行に戻さない。

## R107 と引き継ぎ

[Issue #713](https://github.com/mikoto2000/rei/issues/713) に単発測定、関連課題の分担、長期の測定計画を記録。履歴1万件・10万件以上の照合、Git 起動回数、同時依頼、停止受付、保存・復元、責務分割と retention は後続。履歴の自動削除、先行キャッシュ、長期性能の認定は行っていない。

[旧経路の比較](phase-08-f.md#r62-の経路別比較)と合わせ、Phase 8 全体の横断評価では A〜F の組合せ、停止と同時発行、追加開示と承認、版をまたぐ所有権・復元、旧経路での未確定実行を再確認する。Phase 9 開始可否は別判断。経路別に同等性、復元・切り戻し、運用者が保全する旧領域と未統合成果を示すまで撤去 HOLD。8-F 限定経路の成否、実配備 NOT READY、旧機能同等性 PARTIAL、撤去 HOLD を分ける。OS 強制隔離 UNVERIFIED、production Host と実 Runtime 追加開示は無効、8-D 全体 PARTIAL を維持する。
