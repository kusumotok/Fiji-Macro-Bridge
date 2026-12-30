"""Test the Windows installer's path discovery without invoking installation or setup."""
from pathlib import Path
import subprocess
import tempfile


CHECK = r"""
$ErrorActionPreference = 'Stop'
$errors = $null
$tree = [System.Management.Automation.Language.Parser]::ParseFile(
    (Resolve-Path -LiteralPath $env:TEST_INSTALLER).Path, [ref]$null, [ref]$errors)
if ($errors.Count) { throw $errors[0] }
$find = $tree.Find({
    param($node)
    $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'Find-FijiPath'
}, $false).Body.GetScriptBlock()
foreach ($case in Get-ChildItem -LiteralPath $env:TEST_CASES -Directory) {
    $env:USERPROFILE = Join-Path $case.FullName 'User [test]'
    $env:ProgramFiles = Join-Path $case.FullName 'Program Files'
    ${env:ProgramFiles(x86)} = Join-Path $case.FullName 'Program Files (x86)'
    $expected = (Get-ChildItem -LiteralPath $case.FullName -Recurse -File | Select-Object -First 1).FullName
    $actual = & $find
    if ($actual -ne $expected) { throw "Expected '$expected', detected '$actual'" }
}
"""


def main():
    import os
    import sys

    installer = Path(sys.argv[1] if len(sys.argv) > 1 else "scripts/install_windows.ps1").resolve(strict=True)
    assert b"\x0c" not in installer.read_bytes()
    locations = [
        "User [test]/Fiji/fiji-windows-x64.exe",
        "User [test]/Apps/Fiji/fiji-windows-x64.exe",
        "User [test]/Desktop/Fiji/fiji-windows-x64.exe",
        "User [test]/Downloads/Fiji/fiji-windows-x64.exe",
        "Program Files/Fiji/fiji-windows-x64.exe",
        "User [test]/Fiji.app/Fiji-windows-x64.exe",
        "User [test]/Fiji.app/ImageJ-win64.exe",
        "Program Files (x86)/Fiji.app/ImageJ-win32.exe",
    ]
    with tempfile.TemporaryDirectory() as temp:
        for i, location in enumerate(locations):
            exe = Path(temp) / str(i) / location
            exe.parent.mkdir(parents=True)
            exe.touch()
        (Path(temp) / "invalid" / locations[0]).mkdir(parents=True)
        subprocess.run(
            ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", CHECK], check=True,
            env={**os.environ, "TEST_INSTALLER": str(installer), "TEST_CASES": temp},
        )
    print(f"PASS {len(locations)} launcher locations and non-file rejection")


if __name__ == "__main__":
    main()
