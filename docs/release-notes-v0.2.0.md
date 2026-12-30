# v0.2.0

Feature, reliability, and packaging update for Fiji Macro Bridge.

## Breaking changes and upgrade notes

- **Update the server and Fiji plugin JAR together.** Close your MCP client and Fiji before running `install.bat`, then restart them so both `fiji-mcp-server.exe` and `Fiji_Macro_Bridge.jar` come from `v0.2.0`. If an earlier `v0.1.0` JAR returns the old table or image response format, the server reports that the JAR must be updated.
- **`get_results` response format changed.** Instead of returning the entire Results Table as an array of row objects, `get_results` now returns a paged object (`columns`, 2D `rows`, `total`, `offset`, and `next_offset` when more rows exist; default 100 rows, `limit` up to 10,000). Numeric cells use the table's displayed decimal precision, and duplicate column names or row labels are preserved by column position.
- **`get_image_content` response format changed.** Returns the rendered PNG `ImageContent` (auto-downsampled only when the long edge exceeds `max_size`, default 1568 px, with hidden overlays excluded) followed by a compact JSON `TextContent` block containing source coordinates, output dimensions, scale factors, C/Z/T state, and pixel calibration metadata.
- **Manual / source Python requirements.** Running `server/fiji_mcp_macro.py` directly now requires Python 3.11 or later with MCP Python SDK v2 (`mcp>=2.4.1,<3`, `jsonschema>=4.26,<5`, `anyio>=4.5`). Older MCP clients remain supported over the wire by the SDK. No separate Python installation is needed for the Windows release ZIP.

## What's new

- **Added `wait_macro` (5 MCP tools total).** Long-running macros return `"state": "running"` with a `job_id` after `wait_ms` (default up to 50s) and continue executing in Fiji. Use `wait_macro` to poll or wait without re-executing the macro, retrieve bounded log output incrementally via `log_from`, or recover the latest parent job after a client reconnect.
- **Interactive `waitForUser` support.** Macros calling `waitForUser` pause with `"state": "waiting_for_user"` and a unique `pause_id`. Users can act directly in Fiji and click OK/Cancel, or agents can inspect the paused image/table, run short helper macros via `run_macro` with `pause_id`, and confirm (`resume: true`) or abort (`cancel: true`) via `wait_macro`.
- **Non-destructive image inspection.** `get_image_content` accepts optional `image` (ID or exact unique title), 0-based `region` crops at native pixel resolution, `max_size`, 1-based `channels` / `slice` / `frame`, `mode` (`composite`, `color`, `grayscale`), temporary `display` (`min`, `max`), and temporary single-channel `lut` without modifying Fiji's active image or GUI state.
- **Macro error, dialog, and startup handling.** Improved macro error detection and modal dialog dismissal (stopping the interpreter before closing blocking dialogs), dismisses Fiji's standard startup update notification within 10 seconds of bridge startup without updating or changing reminder settings, binds explicitly to `127.0.0.1`, and enforces bounded readiness probes.
- **Windows installer and runtime updates.** Supports Claude Desktop, Codex app, and custom JSON client configs, standalone `setup_clients.bat` re-runs from `%LOCALAPPDATA%\FijiMacroBridge\`, UTF-8 / non-ASCII Windows paths, config backups, and safe uninstallation. Updated bundled dependencies (`org.json 20261213` and security-patched Python 3.14.11+ runtime in `fiji-mcp-server.exe`).

## Release assets

- `fiji-macro-bridge-windows-x64.zip` — prebuilt Windows bundle containing:
  - `fiji-mcp-server.exe`
  - `Fiji_Macro_Bridge.jar`
  - `install.bat` / `install_windows.ps1`
  - `setup_clients.bat` / `setup_clients.ps1`
  - `uninstall.bat` / `uninstall_windows.ps1`
  - `LICENSE.txt`
  - `THIRD_PARTY_NOTICES.md`
  - `PYTHON_BUNDLE_LICENSES.md`
  - `requirements-lock.txt`
- `Fiji_Macro_Bridge.jar` — standalone Fiji plugin JAR for manual installations (identical to the JAR bundled in the ZIP)

Detailed Windows install instructions are in [install-windows.md](./install-windows.md).

## Known limitations

- Fiji must run with a GUI.
- Dialogs requiring value entry or choices (such as `getString`, `getBoolean`, or `Dialog.create`) and nested `waitForUser` calls inside helper macros are not supported.
- After an unrecoverable UI hang or socket timeout, Fiji may need to be restarted.
- Local loopback connections (`127.0.0.1`) do not use authentication.
