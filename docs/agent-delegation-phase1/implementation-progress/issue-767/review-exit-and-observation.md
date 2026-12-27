# #767 再レビュー指摘への対応

この修正の親は `c681546e0b0c32a063b06d8b28812d557bb1a8a9`、元の main 基点は `8c0a6289200d208aebe5f53ed7c3e0e0b9dbd71f`。独立レビュー `01a2b4a3-973d-7323-b7cb-d6022ce24f20` の追加指摘2件を対象とした。候補のコミットとツリー、差分・試験ログの SHA-256 は `target/review767/ownership/receipt.json` に記録する。 [初回候補の検証結果](correctness-windows.json) · [前回の修正と検証結果](review-followup.md)

## 計測プロセスと結果の確定

- Windows は計測ランチャーを起動時に専用の無名 Job Object に所属させる。期限超過・中断時はその Job だけを終了させる。起動したプロセスの終了と Job 内の稼働数がゼロであることを照合する。計測用のビルドと計測器コンパイルにも同じ所有範囲を適用する。Java の別 JVM 試験も子の終了待ちの結果を検査する。 [起動時の Job 指定](https://learn.microsoft.com/windows/win32/api/processthreadsapi/nf-processthreadsapi-updateprocthreadattribute) · [Job 内の稼働数](https://learn.microsoft.com/windows/win32/api/winnt/ns-winnt-jobobject_basic_accounting_information)
- WSL2 はゲストの専用 supervisor が Bash を起動し、展開から期限を計る。subreaper が孤児となった子孫を引き受け、`waitpid` の `ECHILD` で子孫が残っていないことを検証する。ホストの中断や期限超過は反復固有のファイルでゲストへ伝える。ゲスト側の期限も有効で、ゲストの退出レシートと Windows 側 `wsl.exe` の Job 退出を照合する。 [Linux の subreaper](https://man7.org/linux/man-pages/man2/PR_SET_CHILD_SUBREAPER.2const.html)
- 生 JSON は当該 run ID、OS、反復番号、事前登録済みの反復 ID を Java が出力する。収集器は必要なプロセスの終了確認と終了コード0が揃ってから生 JSON を読み、4項目を照合する。集計時も再照合する。先在した生 JSON、別 run・別反復の結果、退出未確認は不成立。期限超過・中断・失敗は反復 `FAIL` とし、OS を単独指定しても非ゼロで終了する。

## 最初の会計観測

`Journal.usage` が受け取った最初の calls と部分集計を、永続化前にメモリーへ保持する。結果採用後にこれらを Session 行と照合し、会計全体および正規成果の既存検査を通ってから任意保存を試行する。観測後の永続記録をカウンターと部分集計の両方が整合する形で変えても `CONFLICT` になる。正常な最終使用量未確定時は `unknownUsage=1` と `observedTokens=null` を保つ。

## Windows の軽量検証

- Python は Windows で11件成功、Linux 専用1件をスキップした。ネイティブ Windows で親・子・孫を起動し、準備完了後の期限超過と中断を別々に検査した。3つのプロセスハンドルで退出を確認し、独立した対照は両方で生存した。先に出力した成功形式 JSON はどちらも公開されなかった。収集器・集計器で先在ファイル、旧 run・別反復 ID、ゲスト退出レシートの欠落、単独指定時の非ゼロ終了を合成検査した。Windows 上のゲスト通信はスタブで検査した。
- JDK 25 で差分を個別コンパイルし、保持・会計の単体12件が成功した。変更した `src` 配下5ファイルの Spotless を確認した。Windows の実起動経路の小規模なディスク監視4例と、予約・前景除去および競合の合成確認も再実行した。
- 合成 CLI は19件を実行した。親候補では18件成功し、追加した採用前改変の1件で誤って `COMPLETED / NOT_RETAINED` を返すことを再現した。修正候補は19件成功、スキップ0件。追加ケースで `CONFLICT`（終了コード6）、任意保存の試行0件、追加送信0件を確認した。正規成果の台帳状態 `COMPLETE` と再送フェンスも照合した。

## 再試験計画

1. #762 と重い処理が重ならない実行枠を確保し、旧 #760 JVM の扱いを本人と調整する。候補の SHA・ツリー、JDK 25、Windows 固定 NTFS、WSL2 ゲストのローカル領域、および空き容量を実行直前に確認する。今回は既存 JVM を停止していない。旧 PID が残留した原因は未特定。
2. 新候補で Windows のオフライン全体コンパイル、保持・会計・合成 CLI と関連回帰、Checkstyle・SpotBugs・Spotless を再実行する。過去候補の回帰証跡は各候補にひも付けて維持する。
3. WSL2 はゲストで親・子・別セッションの孫および独立対照による小規模試験を実行し、Windows ホストからの中断とタイムアウト、ゲストの退出レシート、Windows 側 Job の終了を接続経路で照合する。製品回帰用のクラスと依存のレシートを新候補から作り、focused 119件と関連318件を個別に実行する。
4. 退出確認後に、固定した同一 run ID で Windows／WSL2 各3回の本測定を行う。各系列2,000標本、ウォームアップ500、G1・512 MiB、保持上限64、8件・64件の予約回収 p95 ≤ 1 ms を含む登録済み条件で判定する。

今回は WSL を起動せず、WSL2 の実プロセス試験・製品回帰、両 OS の性能本測定、全体ビルド・回帰、Checkstyle・SpotBugs、独立再レビューは未実施。実利用 DB、実アカウント、資格情報、実 Runtime、実外部サービス、課金は使用していない。push・PR は未実施。
