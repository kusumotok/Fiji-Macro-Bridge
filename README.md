# Fiji Macro Bridge

[日本語版 README](./README.ja.md)

An MCP bridge that lets an AI agent (Claude Desktop, Claude Code, Codex, and other MCP clients) drive a **running Fiji GUI** through ImageJ macros, with a deliberately small tool surface.

- **Four tools only.** Current models write ImageJ macro competently, so the bridge exposes macro execution plus a few ways to read results back, instead of one tool per Fiji command. This keeps tool definitions cheap in the model's context.
- **Work stays inside Fiji.** Processing runs as ordinary ImageJ macro in your Fiji, so every step can be inspected, re-run, and reproduced without the agent.
- **Built for the debug loop.** `run_macro` reports what changed (log lines, newly opened images, Results Table rows) and returns errors as text, and a watcher closes blocking modal dialogs and reports their contents instead of leaving Fiji hung.
- **Localhost only.** The Fiji plugin listens on the loopback interface only.

Windows is the primary target of the first release. Other platforms can build from source but have not been tested yet.

Detailed specification (Japanese): [SPEC.md](./SPEC.md)

## Tools

| Tool | What it does |
|---|---|
| `launch_fiji` | Starts Fiji with the bridge plugin, or returns `Already connected` if the bridge is already running. |
| `run_macro` | Runs an ImageJ macro (IJ1 macro language) in the running Fiji. On success returns JSON with the macro's return value, log lines added, newly opened images, and Results Table row count. On failure returns the error message. |
| `get_results` | Returns the shared Fiji Results Table as compact JSON. |
| `get_image_content` | Returns the active image as a PNG (with ROI/overlay flattened), so the agent can see it. |

Everything else (opening files, listing images, reading the Log window, measurements, batch processing) is done by writing macro code for `run_macro`.

## Quick install (Windows)

1. Download `fiji-macro-bridge-windows-x64.zip` from [GitHub Releases](https://github.com/kusumotok/Fiji-Macro-Bridge/releases) and extract it.
2. Run `install.bat`. The installer copies the plugin into Fiji, installs the MCP server, and can configure Claude Desktop, the Codex app, or a custom JSON MCP config for you.
3. Restart your MCP client.
4. Ask the agent to call `launch_fiji` to check the connection.
5. To uninstall, run `%LOCALAPPDATA%\FijiMacroBridge\uninstall.bat`.

Full instructions: [docs/install-windows.md](./docs/install-windows.md)

Most users should use the release bundle rather than cloning the source.

## Build from source

```bash
pip install -r server/requirements.txt
cd plugin
mvn package
```

Copy the generated `plugin/target/Fiji_Macro_Bridge.jar` into Fiji's `plugins/` folder, then run `Plugins > Macro Bridge > Fiji Macro Bridge` in Fiji.

The MCP server command for a source build is `python server/fiji_mcp_macro.py`. Minimal client config:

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

`launch_fiji` starts the plugin internally with `ImageJ-win64.exe -eval "run('Fiji Macro Bridge', '5048');"`.

Windows packaging steps: [docs/build-windows-release.md](./docs/build-windows-release.md)

## For AI agents setting this up

If a user asked you to install this bridge:

1. On Windows, prefer the release bundle and `install.bat` (see Quick install). Use a source build only on other platforms or when the user asks for it.
2. After the user restarts the MCP client, call `launch_fiji`. Expect `Already connected` or a successful launch message.
3. Verify end to end without needing any image files:
   - `run_macro` with `newImage("bridge-test", "8-bit ramp", 256, 256, 1); run("Measure"); return getTitle();`
   - `get_results` should return one row of measurements.
   - `get_image_content` should return the ramp image.
   - If the first `run_macro` right after launch returns an error such as `There are updates available`, Fiji's startup dialog appeared while the macro was running. The bridge has already closed it. Close any partly created image (`close("bridge-test");`) and run the check again.
4. Only these four tools exist. Tool names from the archived [fiji-mcp-bridge](https://github.com/kusumotok/fiji-mcp-bridge), such as `check_connection`, `list_open_images`, `get_log`, `run_script`, `open_image`, and `get_window_screenshot`, are **not** available. Do the same things with ImageJ macro through `run_macro` (for example `getList("image.titles")`, `getInfo("log")`, `open(path)`).
5. `run_macro` accepts ImageJ macro language only, not JavaScript or Groovy.
6. If something fails, tell the user they can report it at [Issues](https://github.com/kusumotok/Fiji-Macro-Bridge/issues).

## Limitations

- Non-interactive macros only. Macros that wait for user input (`waitForUser`, `Dialog.create`, and similar) are not supported. Blocking modal dialogs are closed where possible and returned as errors.
- The default macro timeout is 600 seconds. After a timeout the macro may keep running in the background, and Fiji may need to be restarted.
- `get_results` returns the whole shared Results Table. Run `run("Clear Results");` first if you only want new measurements.
- One Fiji instance at a time.

## Background

This is a rewrite of the archived [fiji-mcp-bridge](https://github.com/kusumotok/fiji-mcp-bridge), which exposed about 40 tools. With current models, the larger tool set did not noticeably improve how well they operated Fiji, but it consumed much more context. See the discussion in [fiji/fiji-llm#22](https://github.com/fiji/fiji-llm/issues/22).

If this bridge is useful to you, a star on the repository helps others find it.

## License

MIT
