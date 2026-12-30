# Fiji Macro Bridge

[日本語版 README](./README.ja.md)

An MCP bridge that allows AI agents such as Claude Code and Codex to control a running **Fiji (ImageJ)** instance through ImageJ macros.

- **Only five MCP tools.** Instead of exposing a separate tool for every Fiji command, the bridge relies on the AI model's ability to write ImageJ macros, keeping context overhead low while supporting long-running jobs and interactive pauses.
- **Inspectable and reproducible workflows.** Image processing takes place within Fiji using standard ImageJ macros that can be inspected, modified, and rerun without the AI agent.
- **Designed for iterative debugging.** The bridge returns structured execution state, bounded log tails, error messages, paged Results Table views, and non-destructive image views. Unhandled modal dialogs are automatically dismissed where possible and returned as errors, while `waitForUser` prompts pause cleanly for manual or helper actions.
- **Localhost only.** Both the Fiji plugin and MCP server communicate exclusively over IPv4 loopback (`127.0.0.1`). The local socket has no authentication, so any local process on the same machine can send commands while the bridge is listening.

Tested on Windows. Other operating systems have not yet been tested.

## Quick Install (Windows)

1. Download `fiji-macro-bridge-windows-x64.zip` from [GitHub Releases](https://github.com/kusumotok/Fiji-Macro-Bridge/releases) and extract it.
2. Close running MCP clients and Fiji (if updating an existing plugin), then run `install.bat`. The installer copies the Fiji plugin JAR and standalone MCP server executable, and can configure Claude Desktop, the Codex app, or a custom JSON-based MCP configuration.
3. Restart your MCP client (and Fiji, if it was open).
4. Call `launch_fiji` to establish or verify the connection.

No separate Python installation is required when using the prebuilt Windows release package.

- To reconfigure MCP clients or regenerate manual config snippets later, run `%LOCALAPPDATA%\FijiMacroBridge\setup_clients.bat`.
- To uninstall, run `%LOCALAPPDATA%\FijiMacroBridge\uninstall.bat`.
- Always pair `fiji-mcp-server.exe` and `Fiji_Macro_Bridge.jar` from the same release.

For detailed installation instructions, see [docs/install-windows.md](./docs/install-windows.md).

## Manual Installation

The bridge can also be installed without the Windows installer or building from source.

**Requirements:** Fiji and a security-patched Python 3.11 or later (MCP Python SDK v2; older MCP clients remain supported over the wire by the SDK).

1. Download `Fiji_Macro_Bridge.jar` from [GitHub Releases](https://github.com/kusumotok/Fiji-Macro-Bridge/releases) (matching the server version) and place it in Fiji's `plugins/` directory.
2. Obtain the matching `server/` directory from this repository.
3. Install the Python dependencies:

   ```bash
   python -m pip install -r server/requirements.txt
   ```

4. Configure your MCP client to run the Python server.

A minimal JSON configuration:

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

On Windows, set `FIJI_PATH` to `fiji-windows-x64.exe` (or `ImageJ-win64.exe` for older Fiji distributions). `FIJI_PATH` is required when `launch_fiji` launches a new Fiji process; `FIJI_PORT` (default `5048`) and `FIJI_TIMEOUT` (default `600`, in seconds) are optional. Adjust paths, Python command, and configuration format for your environment.

5. Restart your MCP client and call `launch_fiji`.

The bridge plugin can also be started (or stopped if already listening) manually from `Plugins > Macro Bridge > Fiji Macro Bridge` in Fiji.

This installation method has been tested on Windows, but not on other operating systems.

## Verification

All five MCP tools can be tested without an external image file.

1. Call `launch_fiji`. A successful launch message or `Already connected` indicates that the connection is working.
2. Call `run_macro` with the following ImageJ macro:

   ```javascript
   newImage("bridge-test", "8-bit ramp", 256, 256, 1);
   run("Measure");
   return getTitle();
   ```

3. Call `wait_macro` with `{}` to confirm that the latest job state (`done`) can be retrieved without re-running the macro.
4. Call `get_results` to verify that a new measurement row is returned in `columns` and `rows`.
5. Call `get_image_content` to verify that the generated image PNG and metadata JSON are returned.

This test creates a new image and appends a measurement to the shared Results Table. Do not clear existing measurements without the user's permission.

## MCP Tools

| Tool | Description |
|---|---|
| `launch_fiji` | Connects to an existing bridge or launches Fiji with the bridge plugin (`Already connected` if already listening). Dismisses Fiji's startup update prompt if it appears within 10 seconds of bridge startup, without updating or changing reminder settings. |
| `run_macro` | Executes an ImageJ macro (IJ1) and waits up to `wait_ms` (0–50000 ms, default 50000). Returns JSON with `state` (`done`, `running`, `waiting_for_user`, or `canceled`), `job_id`, macro `result`, bounded log output, newly opened images, active image info, and Results Table row count. With `pause_id`, runs a short helper macro during a `waitForUser` pause. |
| `wait_macro` | Waits for or polls a macro job (`job_id`, `wait_ms`, incremental `log_from`) without re-executing it, or confirms (`resume: true`) / aborts (`cancel: true`) a `waiting_for_user` prompt using `pause_id`. Without `job_id`, inspects the latest parent job (or `idle`). |
| `get_results` | Reads a page of the live shared Results Table (`offset`, default 0; `limit`, 1–10000, default 100) as `columns`, 2D `rows`, `total`, `offset`, and optional `next_offset`. |
| `get_image_content` | Returns a non-destructive PNG view of an open image plus source-coordinate and display metadata JSON, supporting optional target `image`, native-pixel `region`, `max_size`, `channels`, `slice`, `frame`, `mode`, temporary `display` range, and temporary `lut`. |

Other operations—opening files, listing images, saving CSVs, performing measurements, and batch processing—are performed through ImageJ macros passed to `run_macro`.

Examples:

| Operation | ImageJ macro |
|---|---|
| Open an image | `open(path);` |
| List open images | `return String.join(getList("image.titles"), "\n");` |
| Clear Results Table | `run("Clear Results");` |
| Perform measurements | `run("Measure");` |

### Long-Running Macros

`run_macro` waits up to 50 seconds by default (`wait_ms: 0` returns immediately) while execution continues in Fiji:

1. Call `run_macro({"macro": "wait(70000); return \"ok\";"})`.
2. While `state` is `"running"`, poll or wait using `wait_macro({"job_id": "..."})` — do not resubmit the macro.
3. Pass the previous `log_total_lines` as `log_from` in `wait_macro` to receive only newly added log lines (each reply includes up to 50 lines / 8,192 characters).

If the client disconnects and loses the ID, `wait_macro({})` inspects the latest parent macro. Because Fiji state is shared across clients, specify `job_id` explicitly when multiple clients share an instance. While a macro is running, new macros and table/image reads are rejected rather than queued or interrupted.

### Interactive Pauses (`waitForUser`)

When a macro executes `waitForUser`, it pauses with `"state": "waiting_for_user"`, returning `job_id`, `pause_id`, `title`, `message`, `batch_mode`, and `image_at_pause` while leaving the dialog open in Fiji.

- **Manual action in Fiji:** A person can adjust the image or ROI in Fiji and click **OK** or **Cancel** directly, then call `wait_macro({"job_id": "J"})` to retrieve the outcome.
- **Helper action via MCP:** Inspect the paused image with `get_image_content` or `get_results`, run a short non-interactive helper macro on the shared active image, and then confirm or cancel the prompt:

  ```text
  run_macro({"macro":"waitForUser(\"Draw a rectangle\"); getSelectionBounds(x,y,w,h); return \"\"+w*h;"})
  run_macro({"pause_id":"P","macro":"makeRectangle(3,4,10,11);"})
  wait_macro({"job_id":"J","pause_id":"P","resume":true})
  ```

- Pass `"cancel": true` instead of `"resume": true` to abort with `"state": "canceled"` (changes already made to images or tables remain).
- Each pause issues a fresh `pause_id`. Helpers do not auto-resume the parent, cannot use nested `waitForUser` prompts, and are rejected if the macro paused in batch mode or if the active image changed since the pause began.

### Observing Tables and Images

- **Paged Results Table (`get_results`):** `get_results({})` returns the first 100 rows (`columns`, 2D `rows`, `total`, `offset`, and `next_offset` if more rows remain); fetch subsequent pages with `get_results({"offset": 100, "limit": 100})`. Numeric cells use the table's displayed decimal precision as JSON numbers; `NaN`, `Infinity`, and missing labels are `null`. Duplicate column names and row-label columns are preserved by column position. Pages read the live table rather than a snapshot, so avoid editing the table mid-pagination; for full floating-point precision or bulk analysis, save a CSV via `run_macro`.
- **Non-destructive image views (`get_image_content`):** `get_image_content({})` renders the active display (including active ROIs and visible overlays, while excluding hidden overlays) downsampled with averaging to a maximum long edge of 1568 px (never upscaled), followed by compact JSON metadata (`id`, `title`, `width`, `height`, `type`, `bit_depth`, `region`, `output_width`, `output_height`, `scale_x`, `scale_y`, calibration, and C/Z/T details).
- **Zooming and multi-channel inspection:** Inspect native-resolution subregions with 0-based pixel coordinates (`{"region": {"x": 100, "y": 50, "width": 256, "height": 256}}`) or inspect specific 1-based planes and display settings (`{"channels": [2], "slice": 3, "frame": 1, "mode": "color", "display": {"min": 0, "max": 1000}, "lut": "green"}`) or another open image (`"image"` by ID or unique exact title) without modifying Fiji's GUI or image state.

## Limitations

- Fiji must run with a GUI.
- `run_macro` supports only the ImageJ macro language (IJ1), not JavaScript, Groovy, or other scripting languages.
- `waitForUser` is supported (top-level only), but dialogs that require entering values or choices—such as `getString`, `getNumber`, `getBoolean`, or `Dialog.create` (`GenericDialog`)—are not supported; modal dialogs are dismissed where possible and returned as errors.
- Per-call `wait_ms` is up to 50 seconds (use `wait_macro` to continue waiting), while the underlying TCP socket timeout defaults to 600 seconds (`FIJI_TIMEOUT`). If Fiji hangs on an unrecoverable UI or plugin operation, restarting Fiji may be necessary.
- `get_results` reads the live shared Results Table without per-call isolation; clear it beforehand with `run("Clear Results");` when appropriate.
- `get_image_content` renders image content, not a screenshot of the entire Fiji application window.
- Only one Fiji instance is controlled per bridge port.
- The MCP server and `Fiji_Macro_Bridge.jar` must match versions; earlier v0.1.0 JARs are incompatible with the paged table and image+metadata responses.

## Build from Source

Building from source is intended primarily for contributors and advanced users. General users should use the prebuilt release packages.

```bash
python -m pip install -r server/requirements.txt
cd plugin
mvn package
```

Copy the generated `plugin/target/Fiji_Macro_Bridge.jar` into Fiji's `plugins/` directory and configure the MCP server as described under Manual Installation.

For Windows release packaging instructions (which require a security-patched Python 3.14.11+ build environment), see [docs/build-windows-release.md](./docs/build-windows-release.md).

For the detailed technical specification, see [SPEC.md](./SPEC.md) (in Japanese).

## Background

This project is a rewrite of the archived [fiji-mcp-bridge](https://github.com/kusumotok/fiji-mcp-bridge), which provided approximately 40 MCP tools.

In my experience with Claude and Codex, reducing the tool set to a minimal five-tool surface (originally four, plus `wait_macro` for long-running and interactive macros) did not noticeably reduce their ability to operate Fiji, while substantially reducing context overhead. This may not apply to smaller or local models.

Tools from the previous implementation, such as `check_connection`, `list_open_images`, `get_log`, `run_script`, `open_image`, and `get_window_screenshot`, are therefore no longer available.

See [fiji/fiji-llm#22](https://github.com/fiji/fiji-llm/issues/22) for further discussion.

## Issues

If you encounter installation or runtime problems, please report them on [GitHub Issues](https://github.com/kusumotok/Fiji-Macro-Bridge/issues).

## License

MIT
