param(
    [string]$InstallRoot = ""
)

$ErrorActionPreference = "Stop"

function Write-Utf8NoBom {
    param(
        [string]$Path,
        [string]$Content
    )

    $parent = Split-Path -Parent $Path
    if ($parent -and -not (Test-Path -LiteralPath $parent)) {
        New-Item -ItemType Directory -Path $parent -Force | Out-Null
    }

    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Content, $utf8NoBom)
}

function ConvertTo-Json2 {
    param([Parameter(ValueFromPipeline)][object]$InputObject, [int]$Depth = 10)
    process {
        $compressed = $InputObject | ConvertTo-Json -Depth $Depth -Compress
        Format-Json $compressed
    }
}

function Format-Json {
    param([string]$Json, [int]$IndentSize = 2)

    $indent = 0
    $sb = [System.Text.StringBuilder]::new()
    $inString = $false
    $escape = $false

    foreach ($ch in $Json.ToCharArray()) {
        if ($escape) {
            $sb.Append($ch) | Out-Null
            $escape = $false
            continue
        }
        if ($ch -eq '\' -and $inString) {
            $sb.Append($ch) | Out-Null
            $escape = $true
            continue
        }
        if ($ch -eq '"') { $inString = -not $inString }
        if ($inString) {
            $sb.Append($ch) | Out-Null
            continue
        }
        switch ($ch) {
            '{' {
                $sb.Append($ch) | Out-Null
                $indent++
                $sb.Append("`n" + (' ' * ($indent * $IndentSize))) | Out-Null
            }
            '[' {
                $sb.Append($ch) | Out-Null
                $indent++
                $sb.Append("`n" + (' ' * ($indent * $IndentSize))) | Out-Null
            }
            '}' {
                $indent--
                $sb.Append("`n" + (' ' * ($indent * $IndentSize))) | Out-Null
                $sb.Append($ch) | Out-Null
            }
            ']' {
                $indent--
                $sb.Append("`n" + (' ' * ($indent * $IndentSize))) | Out-Null
                $sb.Append($ch) | Out-Null
            }
            ',' {
                $sb.Append($ch) | Out-Null
                $sb.Append("`n" + (' ' * ($indent * $IndentSize))) | Out-Null
            }
            ':' {
                $sb.Append(': ') | Out-Null
            }
            default {
                if ($ch -ne ' ') {
                    $sb.Append($ch) | Out-Null
                }
            }
        }
    }

    $sb.ToString()
}

function Invoke-DeferredCleanup {
    param([string]$TargetDir)

    $target = (Resolve-Path -LiteralPath $TargetDir).Path
    $manifestFile = Join-Path $target "install_manifest.json"
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $hash = [Convert]::ToBase64String($sha.ComputeHash([IO.File]::ReadAllBytes($manifestFile))) }
    finally { $sha.Dispose() }
    $pathB64 = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($target))
    # Encode the path as data (not shell syntax), and only remove known install
    # artifacts. Keep other files and backups even if they live in this folder.
    $cleanup = @'
$ErrorActionPreference = "Stop"
Start-Sleep -Seconds 2
$target = [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String('__PATH__'))
$manifestFile = Join-Path $target "install_manifest.json"
if (-not (Test-Path -LiteralPath $target -PathType Container)) { exit }
if ((Get-Item -LiteralPath $target).Attributes -band [IO.FileAttributes]::ReparsePoint) { exit }
if (-not (Test-Path -LiteralPath $manifestFile -PathType Leaf)) { exit }
$sha = [Security.Cryptography.SHA256]::Create()
try { $hash = [Convert]::ToBase64String($sha.ComputeHash([IO.File]::ReadAllBytes($manifestFile))) }
finally { $sha.Dispose() }
if ($hash -cne '__HASH__') { exit }
$manifest = Get-Content -LiteralPath $manifestFile -Raw -Encoding UTF8 | ConvertFrom-Json
$protected = @($manifest.configured_clients | Where-Object { $_.path } | ForEach-Object { [IO.Path]::GetFullPath($_.path) })
$files = @('fiji-mcp-server.exe', 'setup_clients.ps1', 'setup_clients.bat', 'uninstall_windows.ps1', 'uninstall.bat')
foreach ($name in $files) {
    $path = Join-Path $target $name
    if ($protected -notcontains $path -and (Test-Path -LiteralPath $path -PathType Leaf)) { Remove-Item -LiteralPath $path -Force }
}
# A template may have been adopted as a live config or edited by a user.
# Only clean up explicitly recorded, unchanged snippets within this install.
foreach ($entry in @($manifest.manual_setup_files)) {
    if (-not $entry.path -or -not $entry.sha256_base64) { continue }
    $path = [IO.Path]::GetFullPath($entry.path)
    if ((Split-Path -Parent $path) -ne $target -or $protected -contains $path) { continue }
    if ((Split-Path -Leaf $path) -notmatch '^manual-setup-(claude-desktop|codex-app|custom-json)(-[0-9a-f]{32})?\.(json|toml)$') { continue }
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { continue }
    if ((Get-Item -LiteralPath $path).Attributes -band [IO.FileAttributes]::ReparsePoint) { continue }
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $digest = [Convert]::ToBase64String($sha.ComputeHash([IO.File]::ReadAllBytes($path))) }
    finally { $sha.Dispose() }
    if ($digest -ceq $entry.sha256_base64) { Remove-Item -LiteralPath $path -Force }
}
Remove-Item -LiteralPath $manifestFile -Force
if (-not (Get-ChildItem -LiteralPath $target -Force | Select-Object -First 1)) {
    [IO.Directory]::Delete($target, $false)
}
'@
    $cleanup = $cleanup.Replace('__PATH__', $pathB64).Replace('__HASH__', $hash)
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($cleanup))
    $windowsPowerShell = (Get-Command powershell.exe -ErrorAction Stop).Source
    Start-Process -FilePath $windowsPowerShell -ArgumentList "-NoProfile", "-NonInteractive", "-EncodedCommand", $encoded -WindowStyle Hidden
}

function Backup-File {
    param([string]$Path)
    $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
    $backupPath = "$Path.bak-$stamp-$([guid]::NewGuid().ToString('N'))"
    Copy-Item -LiteralPath $Path -Destination $backupPath
    return $backupPath
}

if (-not $InstallRoot) {
    $InstallRoot = Join-Path $env:LOCALAPPDATA "FijiMacroBridge"
}
$InstallRoot = (Resolve-Path -LiteralPath $InstallRoot).Path
if ((Get-Item -LiteralPath $InstallRoot).Attributes -band [IO.FileAttributes]::ReparsePoint) {
    throw "Refusing to uninstall through a reparse point: $InstallRoot"
}
$manifestPath = Join-Path $InstallRoot "install_manifest.json"
if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw "Install manifest not found: $manifestPath" }

$manifest = Get-Content -LiteralPath $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
if (-not $manifest.install_root -or [IO.Path]::GetFullPath($manifest.install_root) -ne $InstallRoot) {
    throw "Install manifest does not match this installation directory."
}

function Remove-ClaudeServerEntry {
    param([string]$ConfigPath)

    if (-not $ConfigPath -or -not (Test-Path -LiteralPath $ConfigPath -PathType Leaf)) {
        return
    }

    $raw = Get-Content -LiteralPath $ConfigPath -Raw -Encoding UTF8
    if ([string]::IsNullOrWhiteSpace($raw)) {
        return
    }

    $config = $raw | ConvertFrom-Json
    if (-not ($config.PSObject.Properties.Name -contains "mcpServers")) {
        return
    }
    if (-not ($config.mcpServers.PSObject.Properties.Name -contains "fiji-macro")) {
        return
    }

    $config.mcpServers.PSObject.Properties.Remove("fiji-macro")
    $json = $config | ConvertTo-Json2 -Depth 20
    $null = Backup-File $ConfigPath
    Write-Utf8NoBom -Path $ConfigPath -Content $json
}

function Remove-CodexManagedBlock {
    param([string]$ConfigPath)

    if (-not $ConfigPath -or -not (Test-Path -LiteralPath $ConfigPath -PathType Leaf)) {
        return
    }

    $raw = Get-Content -LiteralPath $ConfigPath -Raw -Encoding UTF8
    if ([string]::IsNullOrWhiteSpace($raw)) {
        return
    }

    $begin = "# BEGIN Fiji Macro Bridge"
    $end = "# END Fiji Macro Bridge"
    $updated = [regex]::Replace($raw, [regex]::Escape($begin) + ".*?" + [regex]::Escape($end) + "(\r?\n)?", "", 'Singleline')
    if ($updated -cne $raw) {
        $null = Backup-File $ConfigPath
        Write-Utf8NoBom -Path $ConfigPath -Content $updated
    }
}

if ($manifest.configured_clients) {
    foreach ($client in $manifest.configured_clients) {
        if ($client.name -eq "claude-desktop") {
            Remove-ClaudeServerEntry -ConfigPath $client.path
        } elseif ($client.name -eq "custom-json") {
            Remove-ClaudeServerEntry -ConfigPath $client.path
        } elseif ($client.name -eq "codex-app") {
            Remove-CodexManagedBlock -ConfigPath $client.path
        }
    }
}

if ($manifest.installed_jar -and (Test-Path -LiteralPath $manifest.installed_jar -PathType Leaf)) {
    Remove-Item -LiteralPath $manifest.installed_jar -Force
}

if (Test-Path -LiteralPath $InstallRoot) {
    Invoke-DeferredCleanup -TargetDir $InstallRoot
}

Write-Host ""
Write-Host "Removed Fiji Macro Bridge from:"
Write-Host "  $InstallRoot"
if ($manifest.installed_jar) {
    Write-Host "Removed plugin JAR:"
    Write-Host "  $($manifest.installed_jar)"
}
if ($manifest.configured_clients) {
    foreach ($client in $manifest.configured_clients) {
        Write-Host "Removed managed client config from:"
        Write-Host "  $($client.path)"
    }
}
Write-Host ""
Write-Host "Scheduled removal of local installation files (other files and backups are preserved)."
Write-Host "Restart your MCP client if it is running."
