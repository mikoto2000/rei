# 10-D　Copilot 固定資料一件の応答

[横断設計](phase-10-def-design.md) · [8-D](../../agent-delegation-phase8/implementation-progress/phase-08-d.md) · [元の 10-C](phase-10-c-fixed-snapshot.md)

## 利用範囲

専用の合成環境で、SDK の実プロセス接続を使う。試験入口は `PlanShellExecutionTest#copilotDisclosure`。配布 Bean の CopilotRuntime::owned は Isolated を実装しない。v1 設定の Tool 許可、通常 Shell からの有効化、Standing Grant、旧承認、履歴の移管は不可。10-C の通常経路は従来のまま Tool 定義ゼロ。production Host 無効、実 Runtime 追加開示無効、8-D 全体 PARTIAL。

1. CopilotFixture の合成登録、空の隔離 home、制御 stdio、SourceFixture の本人・プロジェクトと独立媒体を組み合わせる。`backend models` の明示更新 → `backend route activate personal` → `plan inspect --task review --source docs/a.md` を同じ /subagent から使う。共通の原資 witness が別 payer を拒否する。専用二枠を通常枠に加算しない。
2. `attempt disclosure <plan> --source source-1` で確認して本人が初回を承認する。承認前の run は不可。初回は本文を除いた目録、固定タスクと指示。単一の宣言は `rei_read_source`、引数は `sourceId=source-1` だけ。SDK 自動 handler なし。拒否時に空の結果を返信しない。
3. 実体ごとの受信窓と Session、唯一の進行 turn、要求・call・イベント ID を結ぶ。型付き要求 ID と固定応答を結合し、初回とは別の `attempt disclosure <plan> --source response` と `/approval approve <id>` が必要。応答 digest の対象は session.tools.handlePendingToolCall のパラメータ。外側の SDK 採番 JSON-RPC envelope は含めない。8-D のマスク、分類、上限、現在性、四認可、最短期限と一回性を適用する。期限切れ、別主体、失効、破損、切断時には同じ応答を再発行しない。
4. 送信権は専用 launcher が独立に確認する元の未回答要求に限る。WRITTEN は引渡し、ACCEPTED は SDK の success。completed 通知、idle、abort のみで Provider 終端を認定しない。隔離 peer が別に残す適用内容と効果 ID を照合し、初回・追加の二つと検証済み成果が一致した場合のみ採用。R41 の有限観測は一度だけ。API call ごとの既知小計を Session 行に記録し、未確定分は UNKNOWN。課金の確定や内部再試行の禁止は実証していない。
5. `attempt stop`、`attempt show`、`attempt reconcile`、`budget usage`、`budget exposure` は元 owner のローカル操作に限る。元 P と追加 D は同一 Attempt の ordinal 1 と 2。S の host_events と独立媒体、Session 行、承認、固定応答、操作を照合する。欠損では新規受付と返信を閉じ、保存された下限と未確認の曝露を残す。経路を suspend しても再送・自動解除しない。旧版と併走させない。

## 検査

設計レビューは `0567f49b2` に対し静的確認で GO。実装前に installSource の App 専用前提で 12 件が失敗した。初回接続後は試験の ParentBoot 未解放と既存 preapproved 用モード名の衝突を修正。d2 で 12/12。固定 SDK 2.0.12 の実 stdio と代替 Runtime を経由し、本人承認済み frame と保護保存の一致、元ファイル変更、追加決定失効・上限・元親停止・応答喪失・別 Session・二重通知・時限・承認直後の復元を検査。合成の初回 5 と追加 14 の既知小計は 19、使用量の確定は不明。DB 単独で小計を変更した場合は INCONSISTENT と独立媒体の下限 19 を確認する。

実機の raw 引数の完全性、要求待機中の lifetime、失効との排他、効果別識別子、内部再試行、実効 Tool 制限、外部停止・課金、crash 回収と独占配備の証明はない。[#706](https://github.com/mikoto2000/rei/issues/706) の App Server の結果を Copilot に流用しない。

## 独立レビューと判定

開始 `0567f49b2`、実装・検査終点 `b928aad10da4cf883ffde57dc1eff8bcf882ab94`。独立担当の初回 NO GO。初回だけ終端のケース、通常 ledger からの直接書込、初回の独立証跡欠落、各 call の Tool 数と終了事由、callback から承認期限までの起算について要修正。d-review-red の 2/3、red2 の 5/5 が失敗。初回・追加の効果別に確定し、S 以外の書込を拒否、発行前に初回証跡を要求、応答前後の call 制約を検査し、受信時に時計を開始。追加のみの証明の fixture と世代喪失後の abort 時にも後着 14 を含める期待値を修正した。途中 d4 の 63 件中失敗 1 は追加だけの証明。修正後 d-review-fix2 は 8/8。独立再レビューはソースと保存結果を確認して限定 GO、独立再実行なし。

d-final の copilotDisclosure 21 件と CopilotRuntimeTest、HostDisclosureTest の計 28 件全成功、Spotless、Checkstyle 0。再現は Windows JDK 25 で `.\mvnw.cmd -o -Pfull "-Dtest=PlanShellExecutionTest#copilotDisclosure,CopilotRuntimeTest,HostDisclosureTest" test spotless:check checkstyle:check`。全体で 10-C 等も再検査する。合成の一件開示 PASS、D 全体 PARTIAL、実機 UNVERIFIED。追加開示を使わない E と F は独立に進められる。E 開始 GO。
