# Fiji Macro Bridge

[English README](./README.md)

Claude CodeやCodexなどのAIエージェントから、ImageJマクロを通じて **動作中のFiji（ImageJ）** を操作するためのMCPブリッジです。

- **MCPツールは4つだけ。** Fijiのコマンドごとに個別のツールを提供するのではなく、AIモデル自身のImageJマクロを記述する能力を利用し、コンテキストの消費を抑えます。
- **確認・再現可能なワークフロー。** 画像処理は標準的なImageJマクロを用いてFiji内で実行されます。AIエージェントなしでも、処理内容の確認、変更、再実行が可能です。
- **反復的なデバッグ向けの設計。** 実行結果、エラーメッセージ、画像によるフィードバックを提供します。操作を妨げるモーダルダイアログは可能な範囲で自動的に閉じ、その内容をエラーとして返します。
- **ローカルホストのみ。** Fijiプラグインはループバックインターフェースでのみ待ち受けます。

Windowsで動作確認済みです。他のOSではまだ動作確認を行っていません。

## クイックインストール（Windows）

1. [GitHub Releases](https://github.com/kusumotok/Fiji-Macro-Bridge/releases) から `fiji-macro-bridge-windows-x64.zip` をダウンロードして展開します。
2. `install.bat` を実行します。インストーラーはFijiプラグインとMCPサーバーをインストールし、Claude Desktop、Codexアプリ、または独自のJSON形式のMCP設定を構成できます。
3. MCPクライアントを再起動します。
4. `launch_fiji` を呼び出し、接続を確立または確認します。

Windows用のビルド済みリリースパッケージを使用する場合、別途Pythonをインストールする必要はありません。

詳しいインストール手順は [docs/install-windows.md](./docs/install-windows.md) を参照してください。

アンインストールするには `%LOCALAPPDATA%\FijiMacroBridge\uninstall.bat` を実行してください。

## 手動インストール

Windows用インストーラーやソースからのビルドを使用せずにインストールすることもできます。

**動作要件：** FijiおよびPython 3.10以上。

1. [GitHub Releases](https://github.com/kusumotok/Fiji-Macro-Bridge/releases) から `Fiji_Macro_Bridge.jar` をダウンロードし、Fijiの `plugins/` ディレクトリに配置します。
2. このリポジトリから `server/` ディレクトリを取得します。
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
        "FIJI_PATH": "/path/to/Fiji/executable",
        "FIJI_PORT": "5048"
      }
    }
  }
}
```

使用する環境に合わせて、パス、Pythonの起動コマンド、設定形式を変更してください。

5. MCPクライアントを再起動し、`launch_fiji` を呼び出します。

Fijiの `Plugins > Macro Bridge > Fiji Macro Bridge` から、ブリッジプラグインを手動で起動することもできます。

このインストール方法はWindowsで動作確認済みですが、他のOSではまだ確認していません。

## 動作確認

外部の画像ファイルを使用せずに、4つすべてのMCPツールを確認できます。

1. `launch_fiji` を呼び出します。起動成功のメッセージ、または `Already connected` が返れば、接続は正常です。
2. `run_macro` に以下のImageJマクロを渡します。

   ```
   newImage("bridge-test", "8-bit ramp", 256, 256, 1);
   run("Measure");
   return getTitle();
   ```

3. `get_results` を呼び出し、新しい計測結果が記録されたことを確認します。
4. `get_image_content` を呼び出し、生成された画像が返されることを確認します。

このテストでは新しい画像が作成され、共有のResults Tableに計測結果が追加されます。ユーザーの許可なく既存の計測結果を消去しないでください。

## MCPツール

| ツール | 説明 |
|---|---|
| `launch_fiji` | ブリッジプラグイン付きでFijiを起動します。すでに接続が確立されている場合は `Already connected` を返します。 |
| `run_macro` | ImageJマクロ（IJ1）を実行します。マクロの実行結果、追加されたログ行数と総ログ行数、新しく開いた画像、Results Tableの行数をJSON形式で返します。失敗時はエラーメッセージを返します。 |
| `get_results` | 共有のResults Table全体をコンパクトなJSON形式で返します。 |
| `get_image_content` | ROIやオーバーレイを描画した状態で、アクティブな画像をPNGとして返します。 |

ファイルを開く、画像一覧を取得する、ログを読み取る、計測を行う、バッチ処理を行うといったその他の操作は、`run_macro` にImageJマクロを渡すことで実行します。

例：

| 操作 | ImageJマクロ |
|---|---|
| 画像を開く | `open(path)` |
| 開いている画像の一覧を取得する | `getList("image.titles")` |
| Logウィンドウを読み取る | `getInfo("log")` |
| 計測を行う | `run("Measure")` |

## 制約

- FijiはGUI付きで動作している必要があります。
- `run_macro` はImageJマクロ言語（IJ1）のみに対応しており、JavaScript、Groovy、その他のスクリプト言語には対応していません。
- `waitForUser` や `Dialog.create` など、ユーザー入力を必要とするマクロには対応していません。
- 既定のタイムアウトは600秒です。タイムアウト後もマクロが実行され続ける場合があり、Fijiの再起動が必要になることがあります。
- `get_results` は共有のResults Table全体を返します。以降の計測結果のみを取得したい場合は、必要に応じて事前に `run("Clear Results");` でテーブルを消去してください。
- `get_image_content` が返すのはアクティブな画像であり、Fijiウィンドウ全体のスクリーンショットではありません。
- 同時に操作できるFijiインスタンスは1つだけです。

## ソースからのビルド

ソースビルドは主にコントリビューターや上級ユーザーを対象としています。一般利用者はビルド済みのリリース配布物を使用してください。

```bash
python -m pip install -r server/requirements.txt
cd plugin
mvn package
```

生成された `plugin/target/Fiji_Macro_Bridge.jar` をFijiの `plugins/` ディレクトリに配置し、手動インストールの説明に従ってMCPサーバーを設定してください。

Windows向けリリースのパッケージング手順は [docs/build-windows-release.md](./docs/build-windows-release.md) を参照してください。

詳細な技術仕様は [SPEC.md](./SPEC.md) を参照してください。

## 開発経緯

このプロジェクトは、約40個のMCPツールを提供していた、現在はアーカイブ済みの [fiji-mcp-bridge](https://github.com/kusumotok/fiji-mcp-bridge) を作り直したものです。

私がClaudeやCodexを使用した経験では、ツールを4つに削減してもFijiの操作能力は目立って低下せず、一方でコンテキストの消費を大幅に削減できました。これは小規模なモデルやローカルモデルにも当てはまるとは限りません。

そのため、旧実装に存在した `check_connection`、`list_open_images`、`get_log`、`run_script`、`open_image`、`get_window_screenshot` などのツールは利用できません。

関連する議論は [fiji/fiji-llm#22](https://github.com/fiji/fiji-llm/issues/22) を参照してください。

## 問題報告

インストールや動作に問題がある場合は、[GitHub Issues](https://github.com/kusumotok/Fiji-Macro-Bridge/issues) で報告してください。

## License

MIT
