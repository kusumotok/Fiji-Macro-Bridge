# Fiji Macro Bridge

[English README](./README.md)

Claude CodeやCodexなどのAIエージェントから、ImageJマクロを通じて **動作中のFiji（ImageJ）** を操作するためのMCPブリッジです。

- **MCPツールは5つだけ。** Fijiのコマンドごとに個別のツールを提供するのではなく、AIモデル自身のImageJマクロを記述する能力を利用することで、長時間実行や手作業の介入に対応しつつコンテキストの消費を抑えます。
- **確認・再現可能なワークフロー。** 画像処理は標準的なImageJマクロを用いてFiji内で実行されます。AIエージェントなしでも、処理内容の確認、変更、再実行が可能です。
- **反復的なデバッグ向けの設計。** 構造化された実行状態、上限付きの追加ログ、エラーメッセージ、ページ分割されたResults Table、非破壊の画像プレビューを返します。操作を妨げるモーダルダイアログは可能な範囲で自動的に閉じて内容をエラーとして返し、`waitForUser` は手作業や補助マクロのために安全に一時停止します。
- **ローカルホストのみ。** FijiプラグインとMCPサーバーはIPv4ループバック（`127.0.0.1`）でのみ通信します。ローカル接続に認証はないため、待受中は同一マシン上の他プロセスからもコマンドを送信できる点に注意してください。

Windowsで動作確認済みです。他のOSではまだ動作確認を行っていません。

## クイックインストール（Windows）

1. [GitHub Releases](https://github.com/kusumotok/Fiji-Macro-Bridge/releases) から `fiji-macro-bridge-windows-x64.zip` をダウンロードして展開します。
2. 起動中のMCPクライアントと（既存プラグインを更新する場合は）Fijiを閉じてから、`install.bat` を実行します。インストーラーはFijiプラグインJARと単体動作のMCPサーバー実行ファイルを配置し、Claude Desktop、Codexアプリ、または独自のJSON形式のMCP設定を構成できます。
3. MCPクライアント（および開いていた場合はFiji）を再起動します。
4. `launch_fiji` を呼び出し、接続を確立または確認します。

Windows用のビルド済みリリースパッケージを使用する場合、別途Pythonをインストールする必要はありません。

- 後からMCPクライアント設定を変更したり手動設定用スニペットを再生成したりするには、`%LOCALAPPDATA%\FijiMacroBridge\setup_clients.bat` を実行してください。
- アンインストールするには `%LOCALAPPDATA%\FijiMacroBridge\uninstall.bat` を実行してください。
- `fiji-mcp-server.exe` と `Fiji_Macro_Bridge.jar` は必ず同じリリースの組み合わせで使用してください。

詳しいインストール手順は [docs/install-windows.md](./docs/install-windows.md) を参照してください。

## 手動インストール

Windows用インストーラーやソースからのビルドを使用せずにインストールすることもできます。

**動作要件：** Fijiおよびセキュリティ更新済みのPython 3.11以上（MCP Python SDK v2を使用。旧世代のMCPクライアントとの通信もSDK側で対応します）。

1. [GitHub Releases](https://github.com/kusumotok/Fiji-Macro-Bridge/releases) からサーバーと同じバージョンの `Fiji_Macro_Bridge.jar` をダウンロードし、Fijiの `plugins/` ディレクトリに配置します。
2. このリポジトリから対応する `server/` ディレクトリを取得します。
3. Pythonの依存パッケージをインストールします。

   ```bash
   python -m pip install -r server/requirements.txt
   ```

4. Pythonサーバーを起動するようにMCPクライアントを設定します。

最小限のJSON設定例：

```json
{
  "mcpServers": {
    "fiji-macro": {
      "command": "python",
      "args": ["/path/to/server/fiji_mcp_macro.py"],
      "env": {
        "FIJI_PATH": "/path/to/Fiji/fiji-windows-x64.exe",
        "FIJI_PORT": "5048"
      }
    }
  }
}
```

Windowsでは `FIJI_PATH` に現行Fijiの `fiji-windows-x64.exe`（旧配布物では `ImageJ-win64.exe`）を指定します。`FIJI_PATH` は `launch_fiji` が未起動のFijiを新規起動する場合に必要です。`FIJI_PORT`（既定値 `5048`）と `FIJI_TIMEOUT`（既定値 `600` 秒）は任意です。使用する環境に合わせて、パス、Pythonの起動コマンド、設定形式を変更してください。

5. MCPクライアントを再起動し、`launch_fiji` を呼び出します。

Fijiの `Plugins > Macro Bridge > Fiji Macro Bridge` から、ブリッジプラグインを手動で起動（待受中の再実行で停止）することもできます。

このインストール方法はWindowsで動作確認済みですが、他のOSではまだ確認していません。

## 動作確認

外部の画像ファイルを使用せずに、5つすべてのMCPツールを確認できます。

1. `launch_fiji` を呼び出します。起動成功のメッセージ、または `Already connected` が返れば、接続は正常です。
2. `run_macro` に以下のImageJマクロを渡します。

   ```javascript
   newImage("bridge-test", "8-bit ramp", 256, 256, 1);
   run("Measure");
   return getTitle();
   ```

3. `wait_macro` を `{}` で呼び出し、マクロを再実行せずに直近の実行結果（`state: "done"`）を取得できることを確認します。
4. `get_results` を呼び出し、`columns` と `rows` に新しい計測結果が記録されていることを確認します。
5. `get_image_content` を呼び出し、生成された画像のPNGとメタデータJSONが返されることを確認します。

このテストでは新しい画像が作成され、共有のResults Tableに計測結果が追加されます。ユーザーの許可なく既存の計測結果を消去しないでください。

## MCPツール

| ツール | 説明 |
|---|---|
| `launch_fiji` | 既存のブリッジに接続するか、ブリッジプラグイン付きでFijiを起動します（接続済みの場合は `Already connected`）。ブリッジ起動後10秒以内にFijiの既知の更新通知が表示された場合は、更新や通知設定の変更を行わずに閉じ、その旨を応答します。 |
| `run_macro` | ImageJマクロ（IJ1）を実行し、最大 `wait_ms`（0〜50000ミリ秒、既定50000）待機します。`state`（`done` / `running` / `waiting_for_user` / `canceled`）、`job_id`、戻り値 `result`、追加ログ、新規オープン画像、アクティブ画像情報、Results Table行数をJSONで返します。`pause_id` 指定時は `waitForUser` 停止中の補助マクロを実行します。 |
| `wait_macro` | マクロを再実行せずに実行状態や最終結果を取得・待機します（`job_id`、`wait_ms`、差分ログ用の `log_from`）。`waiting_for_user` 中は `pause_id` と `resume: true`（OK）または `cancel: true`（Cancel）で応答できます。`job_id` 省略時は直近の親マクロ（未実行なら `idle`）を参照します。 |
| `get_results` | 共有のライブResults Tableをページ単位（`offset` 既定0、`limit` 1〜10000・既定100）で読み取り、`columns`、2次元配列 `rows`、`total`、`offset`、続きがある場合は `next_offset` を返します。 |
| `get_image_content` | 開いている画像を非破壊でPNG画像と元座標・表示メタデータJSONとして返します。任意の `image`、元画素の `region`、`max_size`、`channels`、`slice`、`frame`、`mode`、一時的な `display` 範囲、一時的な `lut` を指定できます。 |

ファイルを開く、画像一覧を取得する、CSVに保存する、計測を行う、バッチ処理を行うといったその他の操作は、`run_macro` にImageJマクロを渡すことで実行します。

例：

| 操作 | ImageJマクロ |
|---|---|
| 画像を開く | `open(path);` |
| 開いている画像の一覧を取得する | `return String.join(getList("image.titles"), "\n");` |
| Results Tableを消去する | `run("Clear Results");` |
| 計測を行う | `run("Measure");` |

### 長時間のマクロ

`run_macro` は既定で最大50秒待機し（すぐに応答が必要なら `wait_ms: 0`）、時間内に終わらない場合もFiji側で処理を継続します。

1. `run_macro({"macro": "wait(70000); return \"ok\";"})` を呼び出します。
2. `state` が `"running"` の間は、同じマクロを再送せず、返されたIDで `wait_macro({"job_id": "..."})` を呼び出します。
3. 進捗の `log` は直近50行・計8,192文字まで返ります。前回の `log_total_lines` を `wait_macro` の `log_from` に渡すと、新しく増えた行だけを受け取れます。

通信切断などでIDが分からなくなった場合は、`wait_macro({})` で直近の親マクロを確認できます。Fijiの状態は全クライアントで共有されるため、複数クライアントから利用する場合は `job_id` を明示してください。マクロ実行中は別のマクロや画像・表の取得は受け付けず、処理の自動中断も行いません。

### `waitForUser` で手作業を挟む

マクロが `waitForUser` に到達すると、ダイアログを開いたまま `state` が `"waiting_for_user"` になり、`job_id`、`pause_id`、`title`、`message`、`batch_mode`、`image_at_pause` が返ります。

- **Fiji上で人が操作する場合：** Fiji画面で画像やROIを操作して直接 **OK** または **Cancel** を押し、親の `job_id` で `wait_macro` を呼び出して結果を取得します。
- **MCPから補助マクロで操作する場合：** 停止中に `get_image_content` で画像やROI、`get_results` で表を確認し、親と画像を共有する短い補助マクロを実行してから再開または中断します（下の `J` と `P` は応答の `job_id` と `pause_id`）。

  ```text
  run_macro({"macro":"waitForUser(\"Draw a rectangle\"); getSelectionBounds(x,y,w,h); return \"\"+w*h;"})
  run_macro({"pause_id":"P","macro":"makeRectangle(3,4,10,11);"})
  wait_macro({"job_id":"J","pause_id":"P","resume":true})
  ```

- 中断する場合は `resume` の代わりに `"cancel": true` を渡します（`"state": "canceled"` で終了し、すでに行った画像や表への変更は残ります）。
- 停止のたびに新しい `pause_id` が発行されます。補助マクロが `"running"` になった場合は補助自身の `job_id` で完了を待ってください（親は自動では再開しません）。バッチモード停止中や停止時からアクティブ画像が切り替わった場合は補助と読み取りを拒否します。補助中の二重の `waitForUser` は使えません。

### 表と画像の観察

- **ページ分割されたResults Table（`get_results`）：** `get_results({})` は先頭100行を `columns`、2次元配列 `rows`、`total`、`offset`（続きがあれば `next_offset`）で返します。次ページは `get_results({"offset": 100, "limit": 100})` で取得します。数値はResults Tableの表示桁数に合わせたJSON数値、`NaN` / `Infinity` と欠損ラベルは `null`、同名列や行ラベル列は列の位置で区別されます。各ページはスナップショットではなくライブ表を参照するため、ページ取得の途中で表を編集しないでください。倍精度の全桁や大量データの解析にはマクロでのCSV保存を利用できます。
- **非破壊の画像取得（`get_image_content`）：** `get_image_content({})` は現在の表示（表示中のROIと可視Overlayを含み、非表示Overlayは除外）を、長辺が1568pxを超える場合のみ平均化縮小（拡大はしない）したPNGで返し、続けて元座標・サイズ・校正・C/Z/T情報のメタデータJSONを返します。
- **拡大観察とチャネル切り替え：** 元画素の0始まり座標での切り出し（`{"region": {"x": 100, "y": 50, "width": 256, "height": 256}}`）、1始まりのC/Z/Tや一時的な表示範囲・LUTの指定（`{"channels": [2], "slice": 3, "frame": 1, "mode": "color", "display": {"min": 0, "max": 1000}, "lut": "green"}`）、別画像の指定（`"image"` にIDまたは一意な完全一致タイトル）を行っても、Fiji上の画像や表示状態は一切変更されません。

## 制約

- FijiはGUI付きで動作している必要があります。
- `run_macro` はImageJマクロ言語（IJ1）のみに対応しており、JavaScript、Groovy、その他のスクリプト言語には対応していません。
- `waitForUser`（親マクロの1階層のみ）には対応していますが、`getString`、`getNumber`、`getBoolean`、`Dialog.create`（`GenericDialog`）など値の入力や選択を必要とするダイアログには回答できません（モーダルダイアログは可能な範囲で自動的に閉じ、エラーとして返します）。
- 1回の呼び出しの `wait_ms` は最大50秒（継続待機には `wait_macro` を使用）、TCPソケットのタイムアウトは既定で600秒（`FIJI_TIMEOUT`）です。回復不能なUI待機やタイムアウトが起きた場合、Fijiの再起動が必要になることがあります。
- `get_results` は共有のライブResults Tableを返し、呼び出し単位の分離は行いません。以降の計測結果のみが必要な場合は、事前に `run("Clear Results");` で消去してください。
- `get_image_content` が返すのは画像データの描画結果であり、Fijiウィンドウ全体のスクリーンショットではありません。
- 1つのブリッジポートで同時に操作できるFijiインスタンスは1つだけです。
- MCPサーバーと `Fiji_Macro_Bridge.jar` は同じバージョンで揃える必要があります（v0.1.0以前のJARは現在の表・画像応答形式と非互換です）。

## ソースからのビルド

ソースビルドは主にコントリビューターや上級ユーザーを対象としています。一般利用者はビルド済みのリリース配布物を使用してください。

```bash
python -m pip install -r server/requirements.txt
cd plugin
mvn package
```

生成された `plugin/target/Fiji_Macro_Bridge.jar` をFijiの `plugins/` ディレクトリに配置し、手動インストールの説明に従ってMCPサーバーを設定してください。

Windows向けリリースのパッケージング手順（セキュリティ更新済みのPython 3.14.11以降のビルド環境が必要）は [docs/build-windows-release.md](./docs/build-windows-release.md) を参照してください。

詳細な技術仕様は [SPEC.md](./SPEC.md) を参照してください。

## 開発経緯

このプロジェクトは、約40個のMCPツールを提供していた、現在はアーカイブ済みの [fiji-mcp-bridge](https://github.com/kusumotok/fiji-mcp-bridge) を作り直したものです。

私がClaudeやCodexを使用した経験では、ツールを最小限の5つ（当初の4つに、長時間実行と `waitForUser` 対応のための `wait_macro` を加えた構成）に絞ってもFijiの操作能力は目立って低下せず、一方でコンテキストの消費を大幅に削減できました。これは小規模なモデルやローカルモデルにも当てはまるとは限りません。

そのため、旧実装に存在した `check_connection`、`list_open_images`、`get_log`、`run_script`、`open_image`、`get_window_screenshot` などのツールは利用できません。

関連する議論は [fiji/fiji-llm#22](https://github.com/fiji/fiji-llm/issues/22) を参照してください。

## 問題報告

インストールや動作に問題がある場合は、[GitHub Issues](https://github.com/kusumotok/Fiji-Macro-Bridge/issues) で報告してください。

## License

MIT
