# Build Windows Release

This document is for maintainers preparing a Windows release bundle.

## Goal

Produce a release directory containing:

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

## Prerequisites

- Windows
- Patched Windows x64 Python 3.14.11 or later 3.14.x available via `py -3.14`. The executable contains the interpreter, so always use the current security-patched maintenance release. For an isolated Python installation, the caller can set `PYTHON_LAUNCHER` to a quoted absolute path to its python.exe before invoking the build script. If `.venv-release` was created with another Python version, preserve or rename that old local environment and let the build script create a new one; it will reject stale interpreters.
- Java / Maven available (the plugin is rebuilt for every release)

## One-command build

From the repository root:

```bat
scripts\build_windows_release.bat
```

The script will:

1. Create `.venv-release` if missing
2. Install `server/requirements-build.txt`
3. Freeze Python dependency versions to `requirements-lock.txt`
4. Generate `PYTHON_BUNDLE_LICENSES.md` including CPython runtime version and bundled license text (no local license-file paths)
5. Build `dist\fiji-mcp-server.exe` with `server/fiji_mcp_macro.spec`
6. Build the plugin JAR again to avoid mixing an updated EXE with a stale JAR
7. Collect release assets into `release\windows-x64`
8. Create `release\fiji-macro-bridge-windows-x64.zip`

## Verification

Before publishing the generated bundle, run the release verification checks against an isolated Fiji installation without modifying user configs:

```bat
.venv-release\Scripts\python.exe tests\installer_paths.py
.venv-release\Scripts\python.exe tests\installer_config.py
.venv-release\Scripts\python.exe tests\probe_timeout.py --bundle release\windows-x64
.venv-release\Scripts\python.exe tests\fiji_gui.py C:\path\to\Fiji --bundle release\windows-x64 --long
.venv-release\Scripts\python.exe tests\fiji_gui.py C:\path\to\Fiji --bundle release\windows-x64 --updater early
.venv-release\Scripts\python.exe tests\fiji_gui.py C:\path\to\Fiji --bundle release\windows-x64 --updater late
```

## Notes

- The bundled executable redistributes Python dependencies, so `PYTHON_BUNDLE_LICENSES.md` should be shipped with the release assets.
- The plugin JAR already embeds `META-INF/LICENSE` and `META-INF/THIRD_PARTY_NOTICES`.
- Commit source changes, but do not commit `dist/`, `build/`, `.venv-release/`, or `release/`.
- Upload `release\fiji-macro-bridge-windows-x64.zip` (and `release\windows-x64\Fiji_Macro_Bridge.jar` as a standalone asset for manual installations) to GitHub Releases.
