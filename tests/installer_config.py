"""Exercise Windows PowerShell 5.1 with disposable Unicode paths and fake installs."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time


ROOT = Path(__file__).resolve().parents[1]
UPDATE = r"""
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -ne 5) { throw 'Expected Windows PowerShell 5.1' }
$errors = $null
$tree = [System.Management.Automation.Language.Parser]::ParseFile(
    $env:TEST_SETUP, [ref]$null, [ref]$errors)
if ($errors.Count) { throw $errors[0] }
foreach ($func in $tree.FindAll({param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst]}, $false)) {
    . ([scriptblock]::Create($func.Extent.Text))
}
$rejected = $false
try { $null = Assert-ClientConfigPathSafe $env:TEST_COLLISION (Split-Path -Parent $env:TEST_COLLISION) }
catch { $rejected = $_.Exception.Message -like 'Choose a separate client config file*' }
if (-not $rejected) { throw 'A new selection of a reserved snippet path was not rejected' }
$null = Update-ClaudeConfig -ConfigPath $env:TEST_JSON -ExePath $env:TEST_EXE -ResolvedFijiPath $env:TEST_FIJI
$null = Update-CodexConfig -ConfigPath $env:TEST_TOML -ExePath $env:TEST_EXE -ResolvedFijiPath $env:TEST_FIJI
"""


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def main():
    with tempfile.TemporaryDirectory() as temp:
        home = Path(temp) / "\u65e5\u672c\u8a9e [test] \u03b2"
        local = home / "Local"
        install = local / "FijiMacroBridge"
        install.mkdir(parents=True)
        fiji = home / "Fiji" / "fiji-windows-x64.exe"
        jar = fiji.parent / "plugins" / "Fiji_Macro_Bridge.jar"
        jar.parent.mkdir(parents=True)
        exe = install / "fiji-mcp-server.exe"
        for p in (fiji, jar, exe):
            p.write_bytes(b"disposable test fixture")
        for name in ("setup_clients.ps1", "setup_clients.bat", "uninstall_windows.ps1"):
            shutil.copy2(ROOT / "scripts" / name, install / name)

        # Custom config in the install dir must survive uninstall, with its backup.
        cfg = install / "custom-mcp-config.json"
        collision = install / "manual-setup-custom-json.json"
        toml = home / "config.toml"
        original = {"mcpServers": {"unrelated": {"command": "\u6d4b\u5b9a-\u03b2.exe"}}, "note": "\u7814\u7a76"}
        cfg.write_text(json.dumps(original, ensure_ascii=False), encoding="utf-8")
        collision_original = {**original, "mcpServers": {**original["mcpServers"], "fiji-macro": {"command": str(exe)}}}
        collision.write_text(json.dumps(collision_original, ensure_ascii=False), encoding="utf-8")
        toml_initial = 'note = "\u6d4b\u5b9a-\u03b2"\n[unrelated]\nvalue = "\u7814\u7a76"'
        toml.write_text(toml_initial, encoding="utf-8")
        manifest_file = install / "install_manifest.json"
        manifest = {"install_root": str(install), "installed_exe": str(exe),
                    "installed_jar": str(jar), "fiji_path": str(fiji), "configured_clients": [
                        {"name": "custom-json", "path": str(cfg)},
                        {"name": "custom-json", "path": str(collision)},
                        {"name": "codex-app", "path": str(toml)},
                    ]}
        manifest_file.write_text(json.dumps(manifest, ensure_ascii=False), encoding="utf-8")
        env = {**os.environ, "LOCALAPPDATA": str(local), "APPDATA": str(home / "Roaming"),
               "USERPROFILE": str(home), "TEST_SETUP": str(install / "setup_clients.ps1"),
               "TEST_JSON": str(cfg), "TEST_TOML": str(toml), "TEST_EXE": str(exe), "TEST_FIJI": str(fiji),
               "TEST_COLLISION": str(collision)}
        # No GUI, user configuration lookup or program launch. Test exact installed
        # BAT and PS1 path handling after original bundle has disappeared.
        subprocess.run(["cmd.exe", "/d", "/c", "setup_clients.bat", "-ManualOnly"], cwd=install, env=env, check=True)
        snippet = read_json(install / "manual-setup-claude-desktop.json")
        assert snippet["mcpServers"]["fiji-macro"]["command"] == str(exe)
        assert snippet["mcpServers"]["fiji-macro"]["env"]["FIJI_PATH"] == str(fiji)
        after_setup = read_json(manifest_file)
        assert after_setup["configured_clients"] == manifest["configured_clients"]
        assert read_json(collision) == collision_original
        new_custom = Path(next(entry["path"] for entry in after_setup["manual_setup_files"] if entry["client"] == "custom-json"))
        assert new_custom != collision and new_custom.exists()
        assert read_json(new_custom) == snippet
        # A generated file not explicitly registered, but edited after generation,
        # also must not be removed by uninstall.
        edited = install / "manual-setup-codex-app.toml"
        edited.write_text(toml_initial, encoding="utf-8")
        assert read_json(cfg) == original

        subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", UPDATE], env=env, check=True)
        updated = read_json(cfg)
        assert updated["mcpServers"]["unrelated"] == original["mcpServers"]["unrelated"]
        assert updated["note"] == original["note"]
        assert updated["mcpServers"]["fiji-macro"]["command"] == str(exe)
        assert toml.read_text(encoding="utf-8").startswith(toml_initial)
        assert read_json(next(install.glob("custom-mcp-config.json.bak-*"))) == original

        unrelated = install / "user-data.txt"
        unrelated.write_text("keep me", encoding="utf-8")
        subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                        "-File", str(install / "uninstall_windows.ps1")], env=env, check=True)
        deadline = time.monotonic() + 15
        while manifest_file.exists() and time.monotonic() < deadline:
            time.sleep(0.2)
        assert not manifest_file.exists(), "Deferred cleanup did not finish"
        assert not exe.exists() and not jar.exists()
        assert fiji.exists() and unrelated.exists()
        assert read_json(cfg) == original
        assert read_json(collision) == original
        assert read_json(next(install.glob("manual-setup-custom-json.json.bak-*"))) == collision_original
        assert edited.read_text(encoding="utf-8") == toml_initial
        assert not new_custom.exists()
        assert not (install / "manual-setup-claude-desktop.json").exists()
        assert toml.read_text(encoding="utf-8").strip() == toml_initial
        assert len(list(install.glob("custom-mcp-config.json.bak-*"))) == 2
        assert len(list(home.glob("config.toml.bak-*"))) == 2
    print("PASS standalone helper, Unicode config round trip, snippet collision protection, backups and deferred uninstall")


if __name__ == "__main__":
    main()
