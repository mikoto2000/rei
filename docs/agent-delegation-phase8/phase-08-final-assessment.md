# Phase 8 最終総括

**採用範囲は、同じ設置の共通委譲基盤で動く明示選択の限定経路。** 正式完了には[検証・独立再レビュー](implementation-progress/review-r108-r112-verification.md)の合格、通常の PR 統合、提出ツリーとの一致と統合後 CI 成功をすべて要する。統合の成否と確定 SHA はこの文書を導入した PR の merge 記録と Actions で確認する。

最終検証コードは `b0e2a6f88a31c7d18a4e104dbc69d86be73897e5`。Phase 8 は、予算と所有者を失わず親や業務から子を起動し、元の業務に一度だけ結果を反映するための工程である。レビューと実装ではモデルの応答後にも根拠照合、人の判断、操作ごとの承認を残した。今回追加したのはその接続を通す試験、Linux の試験選択と文書。製品コード、永続化形式と既定設定の変更はない。

## 能力別の評価

[要求・実装・試験の対応表](phase-08-evidence.md)に、正式要求、継承条件、R34 の七判断、R37 の四認可、R56〜R112、A1〜F3・CX、六つの Backend と後続条件を記載する。[実装履歴](implementation-progress/README.md)には各時点の成否と対象版を残した。

| 単位 | 限定範囲の判定 | 成立すること | 越えない境界 |
|---|---|---|---|
| 8-0 | PASS | 現行調査、分割、責務と P8-U1=C の確定 | 配備能力を追加しない |
| 8-A | PASS | 選択された親 Run、元 slot、永続受付、停止、応答復旧 | 通常配布の汎用 Host は無効 |
| 8-B | PASS | 管理 Plan HTTP 固定レビューの複数用途。共通原資、用途別 Grant と親枠を同時検査 | 旧系列の帰属不明を自動解消しない |
| 8-C1 | PASS | 単一開始の Goal、固定列の逐次処理と業務再評価 | 追加発行や Goal 内並列なし |
| 8-C2 | PASS | 単独 DAG、並列予約、枝停止、受領順序、証拠照合 | 依存本文は後続 Local のみ。動的 graph なし |
| 8-C3 | PASS | 元予定・due・世代ごとの有限受付と再配送 | 再起動で発行権は戻らない |
| 8-C4 | PASS | 固定一名の Dot、依頼、受領、元親の再開確認 | 動的チーム、POLL と HOST の二重配送なし |
| 8-D 限定 | PASS | 制御した App Server RPC の固定一件、四認可、送信と証拠 | **8-D 全体は PARTIAL**。実 Runtime 追加開示は無効 |
| 8-E | PASS | 手動 Plan HTTP の固定資料、指摘履歴、独立評価、受領・修正提案 | R101 案B。repo SHA は申告。Git 実体との対応は UNVERIFIED |
| 8-F | PASS | 合成 bare repo、Local 提案、Host 適用、固定検査、別主体の評価、人間受領、個別 commit と merge | R106 案B。次版は別登録。利用者の実 repo を渡さない |

### 横断契約

[R108 と R109 の試験記録](implementation-progress/review-r108-r112.md)を参照。単一の ParentBoot の下で受付、予約、採用、Caller の受領を区別した。競合試験では最終一枠を二重消費せず、停止先行では後続の採用を禁止し、片側だけの復元で発行権を作り直さない。新しい連続試験ではレビュー側3件・実装側2件の受付を同じ設置で照合した。合成 Git の二親マージ後も元の指摘、Change Set と人の受領を追跡できる。別の試験では元レビュー停止後に実装モデルの購読は0件。実データや実課金を要しない検証である。

| レビュー | 判定と成果 |
|---|---|
| R108 | PASS。九つの入口と共通契約の代表的な組合せを確認 |
| R109 | PASS。新たな承認と再配送を含め、E から F の MERGED・再照会まで確認 |
| R110 | PASS。最終要求と現行・歴史的な根拠を区別 |
| R111 | PASS。上位依頼を維持し、9-A〜E の正式依頼と Release 判定を分離 |
| R112 | [#716](https://github.com/mikoto2000/rei/issues/716) 登録済み。測定自体は未実施 |

## 正式完了の判定単位

1. 採用した各限定経路と横断契約は PASS。正式完了の対象をこの表に限定する。最終ゲート未通過の間は完了保留とし、全条件成立をもって正式完了とする。
2. 当初構想の全能力は **PARTIAL**。実 Runtime 追加開示、旧全導線の代替、任意の作業領域、動的委譲、実 Session の一般継続は提供していない。
3. 実環境有効化は **NOT READY**。production Host 無効。実効隔離・OS 強制隔離、Native 実バイナリは **UNVERIFIED**。Copilot の Native 起動拒否を維持する。
4. 旧機能同等性は **PARTIAL**。旧 /agent、旧購読・Session、旧レビューと実装の Git 操作時点、管理外の CLI 能力等には差がある。通常チャット、通常の /resume と既存業務の既定経路を切り替えない。旧経路撤去は **HOLD**。
5. 正式完了後は 9-A の準備に着手可能。Phase 9-A〜E、10-D〜F、11 の実装は未着手。利用者判断 U1=B・U2=B・U3=B・U4=C、P8-U1=C、R101・R106 の案Bを維持。追加の方針変更なし。

## 運用上の条件

- [親 Host](parent-host-contract.md)の明示選択、同一設置の排他、旧 writer と既存接続の排除、本人性、元業務・承認・権限の現在性、業務 DB・S・独立領域・成果物を揃えた復元を実証する。欠損時には新規を閉じ、既消費・不明・曝露を保持する。
- [Backend 別](backend-capability-matrix.md)に実行体・依存物、実効モデル、認証・課金原資、共有上限、実効 Tool 制限、外部再試行、後着使用量、外部停止、異常終了時の回収を立証する。D の実有効化には [#706](https://github.com/mikoto2000/rei/issues/706) が必須。F の実配備には OS 隔離、作業領域・Git の所有と保護、別主体、評価根拠と実際の権限分離が必要。
- 長期運用は [#716](https://github.com/mikoto2000/rei/issues/716) と個別の [DAG #699](https://github.com/mikoto2000/rei/issues/699)、[Scheduler #701](https://github.com/mikoto2000/rei/issues/701)、[Dot #704](https://github.com/mikoto2000/rei/issues/704)、[開示 #707](https://github.com/mikoto2000/rei/issues/707)、[レビュー #709](https://github.com/mikoto2000/rei/issues/709)、[実装 #713](https://github.com/mikoto2000/rei/issues/713) で評価する。[Windows CI #703](https://github.com/mikoto2000/rei/issues/703) は回帰の時間変動を追う。個別課題は閉じていない。
- [9-A 棚卸し、B 隔離復元、C 対象別切替機構、D 統合・撤去判定、E 処分準備](../agent-delegation-phase1/phase1-f/phase-09-roadmap.md)を順に審査する。Release U0・U1 は GO、U2・U3 は HOLD、U4 は HOLD・別承認。10-D の限定 Tool、10-E の継続・復旧・自動委譲、10-F の隔離 Workflow は Copilot 固有の契約を別途検証する。11 で実機、配布、Native の採否と運用制限を最終判断する。
