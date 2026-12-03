# Fiji Macro Bridge

[English README](./README.md)

AI エージェント（Claude Desktop、Claude Code、Codex などの MCP クライアント）から、**GUI で動いている Fiji** を ImageJ マクロで操作するための MCP ブリッジです。ツールは意図的に最小限にしています。

- **ツールは4つだけ。** 今のモデルは ImageJ マクロを十分に書けるので、Fiji のコマンドごとにツールを用意するのではなく、マクロ実行と結果の読み取りだけを提供しています。ツール定義がモデルのコンテキストを圧迫しません。
- **処理は Fiji の中で完結。** 処理は普通の ImageJ マクロとして Fiji で実行されるので、各手順を確認・再実行でき、エージェントなしでも再現できます。
- **デバッグのループ向け。** `run_macro` は実行による変化（追加されたログ行、新しく開いた画像、Results Table の行数）を返し、エラーはテキストで返します。操作を止めてしまうモーダルダイアログは監視スレッドが閉じて、その内容をエラーとして返します。
- **ローカルホストのみ。** Fiji プラグインはループバックインターフェースでのみ待ち受けます。

初回リリースは Windows を主な対象にしています。他の OS でもソースからビルドできますが、動作確認はまだしていません。

詳細仕様は [SPEC.md](./SPEC.md) を参照してください。

## ツール

| ツール | 内容 |
|---|---|
| `launch_fiji` | ブリッジプラグイン付きで Fiji を起動します。すでに接続済みなら `Already connected` を返します。 |
| `run_macro` | 動作中の Fiji で ImageJ マクロ（IJ1 マクロ言語）を実行します。成功時はマクロの戻り値、追加されたログ行数、新しく開いた画像、Results Table の行数を JSON で返し、失敗時はエラーメッセージを返します。 |
| `get_results` | 共有の Results Table を compact JSON で返します。 |
| `get_image_content` | アクティブな画像を PNG で返します（ROI やオーバーレイは焼き込み）。エージェントが画像を見られます。 |

ファイルを開く、画像一覧を取る、Log ウィンドウを読む、計測、バッチ処理などは、すべて `run_macro` に渡すマクロとして書きます。

## クイックインストール（Windows）

1. [GitHub Releases](https://github.com/kusumotok/Fiji-Macro-Bridge/releases) から `fiji-macro-bridge-windows-x64.zip` をダウンロードして展開します。
2. `install.bat` を実行します。プラグインの Fiji へのコピー、MCP サーバーのインストールに加えて、Claude Desktop、Codex アプリ、任意の JSON 形式の MCP 設定を自動で設定できます。
3. MCP クライアントを再起動します。
4. エージェントに `launch_fiji` を呼ばせて接続を確認します。
5. アンインストールは `%LOCALAPPDATA%\FijiMacroBridge\uninstall.bat` で行います。

詳しい手順は [docs/install-windows.md](./docs/install-windows.md) にあります。

一般の利用者は、ソースを clone せずにリリース配布物を使ってください。

## ソースからビルド

```bash
pip install -r server/requirements.txt
cd plugin
mvn package
```

生成された `plugin/target/Fiji_Macro_Bridge.jar` を Fiji の `plugins/` に置き、Fiji で `Plugins > Macro Bridge > Fiji Macro Bridge` を実行します。

ソースビルド時の MCP サーバーのコマンドは `python server/fiji_mcp_macro.py` です。最小の設定例:

```json
{
  "mcpServers": {
    "fiji-macro": {
      "command": "python",
      "args": ["path/to/Fiji_Macro_Bridge/server/fiji_mcp_macro.py"],
      "env": {
        "FIJI_PATH": "path/to/Fiji.app/ImageJ-win64.exe",
        "FIJI_PORT": "5048"
      }
    }
  }
}
```

`launch_fiji` は内部で `ImageJ-win64.exe -eval "run('Fiji Macro Bridge', '5048');"` を使ってプラグインを起動します。

Windows 向けのパッケージング手順は [docs/build-windows-release.md](./docs/build-windows-release.md) にあります。

## セットアップする AI エージェント向け

ユーザーからこのブリッジのインストールを頼まれた場合:

1. Windows ではリリース配布物と `install.bat` を優先してください（クイックインストール参照）。ソースビルドは他の OS の場合か、ユーザーが希望した場合だけにしてください。
2. ユーザーが MCP クライアントを再起動したら `launch_fiji` を呼びます。`Already connected` か起動成功のメッセージが返れば正常です。
3. 画像ファイルなしで一通り確認できます:
   - `run_macro` に `newImage("bridge-test", "8-bit ramp", 256, 256, 1); run("Measure"); return getTitle();` を渡す
   - `get_results` で計測値が1行返る
   - `get_image_content` でランプ画像が返る
   - 起動直後の最初の `run_macro` が `There are updates available` のようなエラーを返した場合は、マクロ実行中に Fiji の起動時ダイアログが出たためです。ダイアログはブリッジがすでに閉じています。途中で作られた画像を閉じて（`close("bridge-test");`）、もう一度実行してください。
4. ツールはこの4つだけです。archive 済みの [fiji-mcp-bridge](https://github.com/kusumotok/fiji-mcp-bridge) にあった `check_connection`、`list_open_images`、`get_log`、`run_script`、`open_image`、`get_window_screenshot` などは**ありません**。同じことは `run_macro` で ImageJ マクロを使って行ってください（例: `getList("image.titles")`、`getInfo("log")`、`open(path)`）。
5. `run_macro` が受け付けるのは ImageJ マクロ言語だけです。JavaScript や Groovy は使えません。
6. うまくいかない場合は、[Issues](https://github.com/kusumotok/Fiji-Macro-Bridge/issues) で報告できることをユーザーに伝えてください。

## 制約

- 対話のないマクロのみ対応しています。ユーザー入力を待つマクロ（`waitForUser`、`Dialog.create` など）は使えません。操作を止めるモーダルダイアログは可能な範囲で閉じ、エラーとして返します。
- マクロのタイムアウトは既定で600秒です。タイムアウト後もマクロが裏で動き続けることがあり、Fiji の再起動が必要になる場合があります。
- `get_results` は共有の Results Table 全体を返します。新しい計測だけが欲しい場合は、先に `run("Clear Results");` を実行してください。
- 同時に扱える Fiji は1つだけです。

## 経緯

このブリッジは、約40個のツールを持っていた [fiji-mcp-bridge](https://github.com/kusumotok/fiji-mcp-bridge)（archive 済み）を作り直したものです。今のモデルではツールを増やしても Fiji の操作能力に目立った差はなく、コンテキストの消費だけが大きくなりました。議論は [fiji/fiji-llm#22](https://github.com/fiji/fiji-llm/issues/22) を参照してください。

役に立ったら、リポジトリにスターを付けてもらえると、ほかの人が見つけやすくなります。

## License

MIT
