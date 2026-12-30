# Fiji Macro Bridge v1 仕様

## 概要

Claude Desktop から GUI 動作中の Fiji を最小ツール面で操作する。

公開ツールは `launch_fiji`, `run_macro`, `wait_macro`, `get_results`, `get_image_content` の5つ。
Java 側は TCP + JSON の最小 bridge、Python 側は MCP 変換層のみを持つ。

## スコープ

- 対応操作は ImageJ Macro 実行、Results Table 読み出し、アクティブ画像の PNG 取得、Fiji 起動補助のみ
- `run_js`、ROI 専用ツール、window screenshot、`check_connection` ツールは v1 では扱わない
- Results Table は共有状態をそのまま返し、呼び出し単位の分離はしない

## 非対応

- Debug Window 相当の詳細診断情報の完全再現
- timeout 後の自動回復
- arbitrary Fiji version 互換
- 複数 Fiji インスタンスの同時制御
- old `fiji-mcp-bridge-1.0.0.jar` との同一ポート共存

## アーキテクチャ

`Claude Desktop -> MCP -> server/fiji_mcp_macro.py -> TCP:5048 -> FijiMacroBridge.java -> Fiji GUI`

- `launch_fiji` のみ Python から `subprocess.Popen` で Fiji を起動する
- Java/TCP の画像返却はPNG base64とメタデータ、MCP層では `ImageContent` と `TextContent` に変換する

## リポジトリ構成

- `server/fiji_mcp_macro.py`
- `server/requirements.txt`
- `server/requirements-build.txt`
- `server/fiji_mcp_macro.spec`
- `README.md`、`README.ja.md`
- `SPEC.md`、`THIRD_PARTY_NOTICES.md`、`docs/`
- `plugin/pom.xml`
- `plugin/src/main/java/fiji/mcp/FijiMacroBridge.java`
- `plugin/src/main/java/fiji/mcp/MacroJob.java`、`MacroPause.java`、`MacroLog.java`、`StartupNotice.java`、`ImageView.java`、`ResultsPage.java`
- `scripts/`
- `plugin/src/main/resources/plugins.config`
- `tests/`
- `.gitignore`、`.gitattributes`

## 公開インターフェース

### `launch_fiji`

- 入力: なし
- 出力は `"Already connected"` または起動成功・失敗テキスト。更新通知を閉じた場合はその旨を追記する

### `run_macro`

- 入力は必須の `macro` 文字列と任意の `wait_ms`（整数、0〜50000、既定50000）、補助実行時のみ `pause_id`
- 実行中は `{"state":"running","job_id":string,"elapsed_s":number}`
- 完了時は `{"state":"done","job_id":string,"result":string,"log_lines_added":number,"log_total_lines":number,"new_images_opened":[{"id":number,"title":string}],"results_table_rows":number}`
- 完了時にアクティブ画像があれば `active` に `id` と `title` を追加する
- 失敗時出力: `isError: true` と `Error: ...` テキスト

### `wait_macro`

- 任意の `job_id` と `wait_ms` を受け、指定した実行の状態または結果を上記と同じ形式で返す
- ID 省略時は直近の実行を選択し、一度も実行していなければ `{"state":"idle"}` を返す
- 親と補助を合わせて8件を Fiji プロセス内で保持する。直近の親を残して古い順に削除する。成功・失敗・中断とも再取得できる。未知または期限切れの ID はエラー
- `wait_ms` は応答の待ち時間のみを制御する。0 は即時確認。操作待ちに入った時点で待ち時間が残っていても応答する

### 操作待ち

| 操作 | 引数・応答 |
| --- | --- |
| 停止を確認 | `state: waiting_for_user`、`job_id`、`pause_id`、`elapsed_s`、`title`、`message`、`batch_mode`。通常画像があれば `image_at_pause` に ID とタイトル |
| 補助を実行 | `run_macro` に現在の `pause_id` と `macro` を渡す。補助の応答は別の `job_id` と `parent_job_id` を持つ。親の照会には補助実行中の `helper_job_id` が付く |
| 再開 | `wait_macro` に `pause_id` と `resume: true`。再開後の実行状態を返す。次の停止には新しい ID を発行する |
| 中断 | `wait_macro` に `pause_id` と `cancel: true`。Cancel ボタン相当の操作で、終了確認後に `canceled` を返す。変更の巻き戻しはしない |

- 再開と中断の同時指定、停止 ID の欠落・不一致、期限切れ、補助中の操作はエラー。通常の実行中には中断できない
- 親が停止している間の `wait_macro` は、ID を省略すると親を照会する。補助は明示した ID で照会する
- 画像、ROI、表、Log は Fiji 全体で共有される。補助の実行は短い非対話処理を想定する。補助の副作用は失敗しても残り得る。Javaプラグインが補助中に直接生成した待機ダイアログは、その子だけをキャンセルして明示エラーにし、親の操作待ちを維持する
- 補助・読み取りの開始時に、バッチモードと停止時からのアクティブ画像の変更を検査する。いずれかに該当したら拒否する。再開・中断は可能
- Fiji で直接 OK または Cancel を押した場合も同じ実行 ID で最終結果を取得できる

### ログ

- 実行開始から増えた共有 Log を `log` の文字列配列で返す。空なら省略。親のログには補助や他の処理の出力も含まれる
- 末尾50行、合計8,192 UTF-16 コード単位まで。省いた行数を `log_omitted` に、最後の1行も長すぎた場合は `log_truncated: true` を付ける
- `wait_macro` の `log_from` に前回の `log_total_lines` を渡すと、それ以降に絞る。省略すると同じ結果を再取得できる。ログの消去・書き換えを検出した場合は `log_reset: true` とともに変更部分を返す

### `get_results`

- 入力: `offset`（0始まり、既定0）、`limit`（1〜10000、既定100）
- 出力: `{"columns":["Label","Area"],"rows":[["cell-1",12.34]],"total":1,"offset":0}`。行は列名と同じ順序の2次元配列。行ラベルと測定列が同名の場合や重複列名の場合も、位置で区別して値を保持する。まだ行があれば `next_offset` を返す。
- 旧来の行オブジェクト配列形式は廃止。数値は Results Table の表示桁数に合わせたJSON number、NaN/Infinityと欠損ラベルはnull、文字列は文字列。空表も同じ形式。
- 各ページは共有の現在の表であり、スナップショットではない。ページ間に表を編集しないこと。全精度・大量データの解析はマクロでCSV保存を選べる。

### `get_image_content`

- 引数なし: 現在のアクティブ画像の表示を取得し、長辺が1568pxを超える場合に平均化縮小する（拡大しない）。ROIと可視Overlayを含む。非表示Overlayは含めない。
- 任意引数: `image`（画像IDまたは一意な完全一致タイトル）、`region: {x,y,width,height}`（元画像の0始まりピクセル座標、範囲外はエラー）、`max_size`（出力長辺上限1〜4096、既定1568）。
- `channels: [1,2]`、`slice`、`frame` は1始まり。未指定は現在の表示を使用。複数チャンネルの指定は原則composite、単一はcolor表示。`mode` は `composite`（選択チャネルを各LUTで加算）、`color` または `grayscale`（各1チャネル）。
- `display: {min,max}` は選択チャネル共通の一時B&C設定（有限のmin<max）。`lut` は単一非RGBチャネルのcolor/compositeで `grays/red/green/blue/cyan/magenta/yellow/fire/ice/spectrum` のみ。複数チャネルには元のチャネルLUTを使う。
- 出力: PNGの `ImageContent`、次に compact JSON `TextContent`。メタデータは `id,title,width,height,type,bit_depth,region,output_width,output_height,scale_x,scale_y`、該当時にC/Z/T数・選択チャネル・位置・表示・実際の校正・ROI/Overlayの有無を返す。scale_x/yは出力/元regionの比率。
- 元の画素、選択画像、C/Z/T、B&C、LUT、ROI、Overlayを変更しない。別平面の明示表示はコピー上で該当するOverlayのみ描画し、アクティブROIは元の表示平面でのみ含める。ROIが複製の対象外であっても `has_roi` は元画像の状態。
- マクロ実行中は排他を維持し、`waiting_for_user` の許容状態のみ読み取る。その間に別の画像を指定することは拒否する。

## Java Plugin 仕様

- クラス名は `fiji.mcp.FijiMacroBridge`
- メニュー登録は `Plugins>Macro Bridge, "Fiji Macro Bridge", fiji.mcp.FijiMacroBridge`
- 依存は `net.imagej:ij:1.54p` を `provided`、`org.json:json:20261213` を shade し `fiji.mcp.shaded.org.json` に relocate する（Fiji 同梱の org.json と衝突させない）
- Java 8 target

### TCP プロトコル

- request: `{"command":"...","args":{...}}`
- success: `{"status":"success","result":...}`
- error: `{"status":"error","error":"...","stackTrace":"..."}`
- 1 接続 1 リクエスト
- UTF-8
- 改行終端 JSON
- 内部用コマンドとして `ping -> "pong"`（readiness probe）、`startup_check`（起動後10秒以内の更新通知確認）、`run_helper`（`pause_id` 付き補助実行の旧JAR誤実行防止）を持つ
- 待受アドレスは IPv4 ループバック `127.0.0.1` 固定。プラグインメニューからの再実行時は待受を停止する
- ポートはプラグイン引数、IJM の `run` が渡す `Macro.getOptions()`、環境変数 `FIJI_PORT`、既定値5048の順で決める

### `run_macro`

- `Interpreter` を新規作成する。`setIgnoreErrors(true)` は使わない（エラー後も実行が継続し、エラーが検出できないため）
- `interpreter.run(args.getString("macro"), null)` を worker thread で実行する
- macro error 時は Interpreter が "Macro Error" dialog を出して中断するので、dialog monitor が本文を回収して error response にする
- dialog を回収できなかった場合は `wasError()` / `getErrorMessage()` と `getLineNumber()` を使って error response を返す
- `null` は `""` に正規化する
- `"[aborted]"` は success にせず `{"status":"error","error":"Macro aborted"}` を返す
- success 時は macro の戻り値文字列に加えて、実行前後の log 行数差分、新規オープン画像一覧、Results Table 行数を `JSONObject` で返す
- 既存のモーダルダイアログがある場合は実行を拒否する。実行中に操作不能な modal dialog（タイトルが空のものを含む）が出た場合は監視スレッドで自動で閉じ、タイトルと本文を error response として返す
- dialog を閉じる前に Interpreter を停止し、dialog の既定値のまま macro が続行しないようにする
- 本文は ImageJ の `MultiLineLabel` からも回収する
- worker thread 名は ImageJ の慣例どおり `Macro$` で終わらせ、`IJ.error()` 経由の中断を有効にする
- ダイアログ本文は AWT / Swing コンポーネントの表示テキストから回収する
- Debug Window の追加情報は取得しない
- マクロはワーカー上で実行し、ダイアログ操作は AWT のイベントディスパッチスレッド上で行う
- `ThreadMXBean` でワーカーが実際に待っている `WaitForUserDialog` を照合する。親の監視は停止中に他のダイアログを閉じない
- 補助または読み取り中は親のボタンを一時的に無効化する。補助でエラーが起きても親を再開しない。IJ1 1.54p の異常終了時は必要に応じて `Interpreter.setInstance` と `setBatchMode` を反射で呼ぶ
- 接続処理は最大16並列。クライアントの切断や待ち時間の経過で実行を中断しない
- マクロ実行と画像・表の読み取りは排他。親の操作待ち中のみ補助または読み取りを1件許可する。競合した操作は実行せず即時エラーを返す。実行中も `ping` と `wait_macro` に応答する

### `get_image_content`

- `ImageView` が画像ID/一意なタイトルもしくはアクティブ画像を解決する。既存の可視表示を取得するときはflatten/buffered imageを使用する。非表示Overlayがあるときは原画像の表示を変更せず、そのOverlayを除いた一時表示にアクティブROIだけ描画する。表示条件の指定時にはコピーした選択スライスのLUT・表示範囲で描画する。
- 複数チャネルは各色のRGBを加算し飽和を255で制限。指定regionを切り出して必要なときだけ平均化縮小。PNGとメタデータのオブジェクトをresultに入れる。window screenshotではない。
- B&C操作やC/Z/T移動は元画像で実行しない。

### `get_results`

- `ResultsPage` は共有 `ResultsTable` の列名と指定ページのセルを配列にする。行ラベルと測定列を別の実体として列挙し、見出しが同名でも列番号で読み取る。列名の走査はページに1回。表示精度は `getStringValue(col,row)` に従うが、有限値はJSON numberにする。
- 数値セルがNaNの場合のみ `stringColumns` 内の該当行の文字列を確認する。欠損・Infinityはnull。混在列でも数値を文字列化しない。ラベルは同一列順で返す。
- 新規計測だけ必要ならマクロで `run("Clear Results");` を実行してから測定する。ページ間の変更は検出しない。呼び出し単位の表の分離はしない。

### 実行制約

- 非対話マクロと IJ1 の `waitForUser` に対応する。任意の入力ダイアログへの回答、補助からの二重の操作待ちは非対応
- modal dialog は可能な限り回収して error response に変換するが、すべての UI 差分を保証しない
- `NaN` / `Infinity` は IJM 上の正常値として扱われるため、`run_macro` では汎用的な error にはしない
- timeout や dialog hang 後の Fiji 状態は不定
- 必要なら Fiji を再起動する

## Python MCP Server 仕様

- 依存は `mcp>=2.4.1,<3`、`jsonschema>=4.26,<5`、`anyio>=4.5`。SDK v2 low-level Serverのon_list_tools/on_call_toolで5ツールを登録し、入力を明示的にJSON Schema検証する。標準入出力はSDK v2のstdio_serverに委譲する（既存の二重ラップは不要）。v1互換のwireと現行wireはSDKが提供する
- `.env` や `python-dotenv` は使わない
- `FIJI_PATH` は未起動のFijiを起動する場合のみ必須
- `FIJI_PORT` は任意、既定値は `5048`
- `FIJI_TIMEOUT` は任意、既定値は `600`
- 接続先はIPv4ループバック `127.0.0.1` 固定（Java側も同じ）

### `_send_command`

- 1接続につき1件の JSON を改行付きで送り、通常リクエストの受信は `socket.makefile("rb").readline()` で1行だけ読む。deadline付きの制御リクエスト（`ping`、`startup_check`）は残り時間と8,192バイト上限を守って受信する。応答なしの切断は接続エラーにする
- Java error response は Python 側で例外化する
- `ConnectionRefusedError` は `"Fiji is not running. Use launch_fiji first."` のメッセージで例外化し、通常結果にはしない

### `launch_fiji`

- 先に protocol-level probe を送って既存 bridge 応答を確認する。制御リクエストは単調時計で最大3秒、応答がない/異なるサービスがポートを占有している場合はFijiを新規起動しない
- probe 成功なら `"Already connected"` を返して新規起動しない
- 未接続時のみ `[FIJI_PATH, "-eval", f"run('Fiji Macro Bridge', '{self.fiji_port}');"]` で起動する
- Windows では `CREATE_NEW_PROCESS_GROUP | DETACHED_PROCESS`
- 起動後は単調時計で最大30秒の全体deadlineを設け、`RETRY_INTERVAL = 2` と3秒以下の制御リクエストを使ってreadinessを確認する
- 接続後に内部コマンド `startup_check` を最大3秒（残りの起動deadline以内）で送る。起動通知確認が時間切れの場合は接続済みで通知状態未確認を返す。ブリッジ起動から10秒以内なら残り時間に限って更新通知を確認する。再接続で監視時間を延長しない。未対応の旧版は従来の起動応答を返す
- ImageJ Updater 2.0.3 のモーダル通知について、タイトル、質問、選択肢3件を照合し、AWT の `WINDOW_CLOSING` でキャンセルする。OK や更新・通知設定に関わる選択肢は押さない。通知を1回閉じた時点で確認を終える
- 起動応答の後で閉じた場合は、次の `launch_fiji` のテキストまたは `run_macro`・`wait_macro` の結果オブジェクトの `note` に一度通知する。実行履歴は変更しない

### `run_macro` と `wait_macro`

- 同名の TCP コマンドを送る。補助実行だけは旧プラグインでの誤実行を避けるため `run_helper` を送る。`wait_ms` は通信の余裕を確保するため最大 `max(0, FIJI_TIMEOUT * 1000 - 1000)` に短縮する
- success の result object を compact JSON にして `TextContent` で返す
- error は `isError: true` の `CallToolResult` で返し、本文は `Error: ...` の形の `TextContent` にする

### `get_results`

- offset/limitをTCP argsに送り、Javaから返るページオブジェクトをcompact JSONの `TextContent` にする。旧JARの配列は互換エラーとして返す。

### `get_image_content`

- 表示指定の引数をTCP argsに送る。resultは `{"png":base64,"metadata":object}`。
- MCPでは画像 `ImageContent` を先頭、メタデータ `TextContent` を次に返す。旧JARのbare base64は互換エラーとして返す。

## ビルド/配布仕様

- `pom.xml` は `maven-shade-plugin` で `org.json` のみ同梱する
- `plugins.config` を JAR に含める
- 生成物は `Fiji_Macro_Bridge.jar`
- `server/requirements.txt` はSDK v2（`mcp>=2.4.1,<3`）と直接使用する依存を指定する

## Claude Desktop 設定

- `command` は `python`
- `args` は `["path/to/Fiji_Macro_Bridge/server/fiji_mcp_macro.py"]`
- `env` に `FIJI_PATH` と `FIJI_PORT` を渡す
- `FIJI_PATH` の例は `path/to/Fiji/fiji-windows-x64.exe`（旧 `ImageJ-win64.exe` も可）

設定例:

```json
{
  "mcpServers": {
    "fiji-macro": {
      "command": "python",
      "args": ["path/to/Fiji_Macro_Bridge/server/fiji_mcp_macro.py"],
      "env": {
        "FIJI_PATH": "path/to/Fiji/fiji-windows-x64.exe",
        "FIJI_PORT": "5048"
      }
    }
  }
}
```

## テスト/受け入れ基準

- `mvn package` が成功し、JAR に `plugins.config` と shaded `org.json` が含まれる
- Fiji で `Plugins > Macro Bridge > Fiji Macro Bridge` 実行後に TCP `5048` が待受になる
- `run_macro("getTitle()")` で `result` を含む JSON object が返る
- `run_macro('open("..."); run("Clear Results"); run("Measure");')` が成功する
- macro 異常系では `Interpreter` または dialog monitor により Java error response になる
- `get_results` は列名と2次元配列、総行数のページオブジェクトを返す
- 数値列 `NaN` は JSON `null`
- Label があれば対応する列名とセルを返す
- `get_image_content` はPNGとソース座標・表示情報を返し、画像や表示状態を変えない
- `launch_fiji` は未接続時のみ起動し、接続済み再実行では `"Already connected"` を返す
- 70秒のマクロは既定の待ち時間で `running` を返し、`wait_macro` で結果を取得できる
- 単体の IJ1 を使う結合テストはビルド後に `python tests/macro_jobs.py path/to/Fiji/jars/ij-1.54p.jar --long` で実行する
- Windows 版 Fiji の GUI 試験には Python 3.11 以上、サーバー依存パッケージ、JDK 11 以上、Java 同梱の Fiji が必要。リポジトリ直下で `python tests/fiji_gui.py path/to/Fiji --long` を実行する。実行時にテスト用コピーを作り、専用ポートで起動し、終了時に削除する
- `--bundle release/windows-x64` で同梱 EXE と JAR を試験する。`--long` を省略すると長時間マクロの代わりに2.5秒のマクロを使う
- 同じ GUI 試験に `--updater early` または `--updater late` を指定すると更新通知だけを試験する。ネットワークの自動確認を切り、Fiji の `PromptUserToUpdate` を直接起動する
- `python tests/installer_paths.py` はテスト用の配置パターンからランチャーを検出する。インストールや設定変更は実行しない
- `python tests/installer_config.py` は独立した非ASCIIの一時パス・設定と実PowerShell 5.1で設定の保持、単独setup、後処理を検証する。ユーザー設定は変更しない。
- `python tests/probe_timeout.py [--bundle release/windows-x64]` は一時loopback listenerで未接続・応答なし・遅延応答・異常応答と全体deadlineを検証する。
- `tests/DataEdges.java` はImageJ及びorg.jsonと該当ソースをclasspathに置くヘッドレス試験で、表の同名列・行ラベル・ログの境界を確認する。
- GUI試験は `tests/read_views.py` の1万行超の表、表示桁数、混在値、画像サイズ、region、C/Z/T、LUT/B&C、非破壊性も検証する

## 制約と前提

- v1 は Windows + Claude Desktop を主対象とする
- arbitrary string column 対応は `ij 1.54p` の private `stringColumns` 反射に依存する
- reflection が使えない別バージョン互換は v1 では追わない
- `run_js` は追加しない
- 接続先はIPv4ループバック `127.0.0.1` 固定（Java側も同じ）、port は `FIJI_PORT` で上書き可能

## 参照元

- 前身実装: https://github.com/kusumotok/fiji-mcp-bridge
