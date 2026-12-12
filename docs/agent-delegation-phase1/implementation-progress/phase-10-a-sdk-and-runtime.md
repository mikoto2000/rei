# 10-A　公式 Java SDK と Runtime の配備

2026-12-12（JST）に Microsoft のリリース、Java ソース、Maven Central の POM・配布物を照合した。採用版は **GitHub Copilot SDK for Java 2.0.12**。GA 系列の固定タグ、必要な stdio・Session・Permission・使用量 API の存在、JDK 25 での実プロセス起動を採用理由とした。公式タグは `04645ce13c6ccc80738c7db89706bacc9c04ae30`。[リリース](https://github.com/microsoft/copilot-sdk/releases/tag/v2.0.12)・[Java 実装と利用例](https://github.com/microsoft/copilot-sdk/tree/v2.0.12/java)・[SDK POM](https://repo.maven.apache.org/maven2/com/microsoft/copilot-sdk/2.0.12/copilot-sdk-2.0.12.pom)

| 層 | 対象と確認内容 |
| --- | --- |
| Java クライアント | `com.microsoft:copilot-sdk:2.0.12`。Java 17 以上の multi-release JAR。JDK 25 でコンパイルし、実 SDK の JSON-RPC を通した。アプリの通常起動では外部 Runtime は不要。 |
| Java 依存 | SDK POM は Jackson 2.23.0 を要求。Spring Boot の管理下で Jackson 2.21.8、Jackson 3.1.8、SLF4J 2.0.20、Logback 1.6.6 と共存。JNA 5.19.1 を含む。アプリの HTTP 接続、Spring の Provider、通常チャットのクライアントを置換する変更はない。 |
| Runtime 配布単位 | `com.microsoft:copilot-sdk-runtime:2.0.12:jar:win32-x64`。SDK の依存と別に管理者が配備する。実行時ダウンロードや既存の CLI への PATH 探索は行わない。初回の Maven ビルドは依存の取得、オフラインビルドは事前に解決した依存を要する。 |
| 配布条件 | SDK と Runtime artifact の POM は MIT。配布物に個別の第三者ライセンスがある。再配布時には同梱された notices（OneAuthInterop 等）と当該配布条件を確認する。Rei の Maven アプリには外部 Runtime 一式を組み込まない。 |
| バージョン | `getStatus()` で Windows 配布物は **1.0.125 / protocol 4** と報告。SDK 内蔵 metadata、登録版、Runtime 自己申告、`SdkProtocolVersion.get()` を照合する。 |
| 通信と認証 | ホストが所有する単一子プロセスとの stdio RPC。`ClientGitHubOptions.setUseLoggedInUser(false)`、登録済み token を明示指定。サービスへの通信は Runtime が所有する。Java が Provider の最終送信内容や請求を観測できる範囲には限界がある。 |

配布物の出典とライセンスは固定された版で確認できる。[Runtime 配布ディレクトリ](https://repo.maven.apache.org/maven2/com/microsoft/copilot-sdk-runtime/2.0.12/)・[ライセンス](https://github.com/microsoft/copilot-sdk/blob/v2.0.12/LICENSE)

## Windows x64 の配備

1. 管理者用の空の作業ディレクトリを用意する。以下の Maven コマンドでアーカイブを入手し、信頼できる配布元と SHA-256 を照合する。
2. 空のステージングディレクトリで JDK の `jar xf <取得したjarの絶対パス>` を実行する。`native/win32-x64` の **中身全体**をバージョン別の管理ディレクトリへ配置する。launcher、native module、DLL、付属ファイルを含める。検証した配布物の構成を下表と照合する。
3. サービス実行主体には読み取り・実行のみを許し、更新は管理者が停止・レビューして別ディレクトリへ配備する。新しい配布物、配置、OS、認証世代、課金経路には新しい有効化証拠が要る。

```powershell
.\mvnw.cmd dependency:copy '-Dartifact=com.microsoft:copilot-sdk-runtime:2.0.12:jar:win32-x64' '-DoutputDirectory=C:/staging/rei-copilot'
Get-FileHash -Algorithm SHA256 C:/staging/rei-copilot/copilot-sdk-runtime-2.0.12-win32-x64.jar
```

| Windows x64 識別対象 | SHA-256 |
| --- | --- |
| Maven 配布 JAR | `906f1296d2270979fbdd31ddbb2c98f128495202fc66febf9258725f4b0169d3` |
| `copilot-runtime.exe` | `14436ad35e9459c6663b3ea360d2556ac4f638dc904c5526eebd47490d993318` |
| `copilot-launcher.exe` | `34fad4cddbd48913de9bf8fb23431cae6c1089a897e93351558b9754c4121e85` |
| `runtime.node` | `f9c87966d2f05ca0d33c07873b90e347963ca0022f5c2e092c501ec83914ddc8` |
| 配置ツリー | `bde303c41534a0390cd9d6562d7d85b037f3af651d64832fadd8775f56d716ce` |

`CopilotInstallation.treeDigest` は相対パス（区切りは `/`）の辞書順で、各通常ファイルの UTF-8 パス、NUL、内容の SHA-256 の 32 バイトを順次ハッシュする。リンク、正規化パスの不一致、特殊ファイル、8,192 エントリ超過を拒否する。起動前と handshake 後に配置を検証する。これだけでは実行中の置換を OS レベルで排除できない。読み取り専用配置と実行主体に対するアクセス制御は管理者が現場で確認する。

## 起動・終了とサポート範囲

`CopilotRuntime` はプロセスごとに私有の一時 home と cwd を用意する。絶対パスの `RuntimeConnection.forSpawnedStdio`、`EMPTY`、`setAutoStart(false)` を使用する。home、temp、Git の非対話設定等の限定した環境だけを子へ渡す。Session 作成と一回の送信はそれぞれ別の発行境界になる。期限・取消で待機を打ち切り、`forceStop`、`close`、一時ディレクトリ削除を行う。ホストの強制終了やマシン電断後の子プロセス回収は実機未検証。外部の実行停止はローカル終了から推定できない。

| 環境 | 今回の確認範囲 |
| --- | --- |
| Windows x64 / JDK 25 | 公式配布 Runtime の stdio handshake、version、未認証、終了。製品 Session は同じ公式 Java SDK とローカル RPC fixture で検証。 |
| Linux x64 / WSL2 | Ubuntu 24.04、glibc 2.39、OpenJDK 25.0.5.1。公式 Linux x64 配布物で Windows と同じ無認証 handshake・終了を確認。SDK/管理・固定資料の製品契約は 22/22 成功。 |
| Windows ARM64・Linux ARM64 | 公式 classifier と実装の OS/CPU 分岐を確認。Linux 対象は glibc 系。実プロセスと権限・終了動作は対象環境で要検証。 |
| DGX Spark | Linux ARM64 配布が候補。該当機での ABI、隔離、認証は未検証。 |
| Darwin・Linux musl | 上流に配布がある。今回のホスト実装で有効化する対象外。 |
| GraalVM Native Image | Rei の CLI リフレクション設定を静的照合。実バイナリと SDK の実行は未検証のため Native Image 下の Copilot spawn を能力未確認として拒否する。 |

WSL2 の配布 JAR SHA-256 は `8b18fbe9b69a2e635923c212121be0a5446257ea362fdc4211d29542034f5c76`、`native/linux-x64` 全体は `93f92741e22b56c57172fe1d63e3875011fccfe0fa97cd25c20ba4b2d372defd`。Windows と同じ Maven 座標の classifier を `linux-x64` にして取得できる。Linux のファイルシステムに展開し、`copilot-runtime` と `copilot-launcher` に実行権限を付け、サービス主体がディレクトリを書き換えられないように配置する。

実 GitHub 認証・推論は今回の検証に含まれない。認証・課金証拠の設定と実行手順は [10-B の管理手順](phase-10-b-administration.md)、[10-C の手順](phase-10-c-fixed-snapshot.md) に記載した。

[強制終了時の回収試験と配備別の証跡](review-r41-r45.md#r42)。
