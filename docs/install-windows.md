# Install On Windows

This document is for end users installing a prepared Windows release bundle.

## Expected bundle contents

- `fiji-mcp-server.exe`
- `Fiji_Macro_Bridge.jar`
- `install_windows.ps1`
- `install.bat`
- `setup_clients.ps1`
- `setup_clients.bat`
- `uninstall_windows.ps1`
- `uninstall.bat`
- `LICENSE.txt`
- `THIRD_PARTY_NOTICES.md`
- `PYTHON_BUNDLE_LICENSES.md`
- `requirements-lock.txt`

## Default install path

The installer will:

1. Copy `fiji-mcp-server.exe` into `%LOCALAPPDATA%\FijiMacroBridge\`
2. Copy `Fiji_Macro_Bridge.jar` into Fiji's `plugins` directory
3. Run `setup_clients` to configure Claude Desktop, Codex app, and/or one custom JSON-based MCP config
4. Generate copy-paste snippets for manual setup, including the detected `FIJI_PATH`
5. If Fiji is auto-detected, show the detected path and let you accept it or choose another executable
6. Install an uninstaller into `%LOCALAPPDATA%\FijiMacroBridge\`
7. Run a small smoke test that validates installed files and manifest data
8. Show a final dialog that summarizes which client configs were updated, or the error if setup failed

## Run it

Double-click `install.bat`, or run:

```bat
install.bat
```

If you are updating an existing installation, close your MCP client and Fiji first so `fiji-mcp-server.exe` and `Fiji_Macro_Bridge.jar` are not locked and Fiji loads the matching plugin JAR on next launch.

If Fiji is found automatically, press Enter to accept the detected executable, type `select` to choose a different Fiji executable, or type `cancel` to stop.
The installer looks for `Fiji\fiji-windows-x64.exe` in your home folder, its `Apps`, `Desktop` and `Downloads` subfolders, and Program Files. It also checks legacy `Fiji.app` locations for `ImageJ-win*.exe` and `Fiji-windows*.exe`.

If Fiji is not installed in a standard location, pass the executable path explicitly:

```bat
install.bat -FijiPath "C:\path\to\Fiji\fiji-windows-x64.exe"
```

If you do not want the script to edit client configs automatically, use the `Skip` button in the client setup dialog. The installer will still generate manual setup snippets under `%LOCALAPPDATA%\FijiMacroBridge\`.

Re-run client setup at any time by opening `%LOCALAPPDATA%\FijiMacroBridge\setup_clients.bat`. It reads the installed manifest, so the original extracted ZIP is not required. To regenerate manual snippets without opening the client setup dialog or modifying client configs, run `setup_clients.bat -ManualOnly` from that folder.

Copy snippet contents into a separate client configuration file. The installer reserves its own `manual-setup-*` names and generates a new variant rather than overwriting any existing file with such a name. Uninstall preserves registered configs and changed or older snippets when their ownership cannot be confirmed.

At the end of client setup, a dialog reports either:

- which client configs were updated and where the manual snippets were written
- or the specific error that stopped setup

## Uninstall

Run:

```bat
%LOCALAPPDATA%\FijiMacroBridge\uninstall.bat
```

This removes:

1. Known installation files under `%LOCALAPPDATA%\FijiMacroBridge\` (the folder itself is removed if empty; unrelated files and backups are preserved)
2. `Fiji_Macro_Bridge.jar` from Fiji's `plugins` directory
3. The `fiji-macro` entry from Claude Desktop config if the installer added it
4. The managed `Fiji Macro Bridge` block from Codex app config if the installer added it
5. The `fiji-macro` entry from any custom JSON MCP config if the installer added it

Both setup and uninstall save a unique backup next to each existing config before rewriting it. Close the MCP client and Fiji first so the installed executable and plugin JAR are not locked.

## Troubleshooting

### Fiji was not found automatically

- Use `install.bat -FijiPath "C:\path\to\Fiji\fiji-windows-x64.exe"`
- Or type `select` when prompted and choose the Fiji executable manually

### Claude Desktop config update failed

- Use the generated `%LOCALAPPDATA%\FijiMacroBridge\manual-setup-claude-desktop.json` manually
- If you use the packaged Claude Desktop build, the config may live under `AppData\Local\Packages\...\LocalCache\Roaming\Claude\`
- If the config was modified, a timestamped backup should exist next to the original file

### Codex app config update failed

- Use the generated `%LOCALAPPDATA%\FijiMacroBridge\manual-setup-codex-app.toml` manually
- The default config path is `%USERPROFILE%\.codex\config.toml`

### Another JSON-based client should be configured instead

- Select `Custom JSON config` in the client setup dialog and use the `Browse...` button to choose the target file
- Or use the generated `%LOCALAPPDATA%\FijiMacroBridge\manual-setup-custom-json.json` manually

### The plugin does not appear in Fiji

- Confirm that `Fiji_Macro_Bridge.jar` exists in Fiji's `plugins` directory
- Restart Fiji after installation

## Notes

- Restart Claude Desktop or your MCP client after installation.
- The installer smoke test only checks installed files and generated JSON; it does not prove that Fiji is already connected.
- If you press `Skip`, use the generated manual setup snippets as the basis for your client-specific config.
