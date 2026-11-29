function Get-OmWindowsRelease {
    param([Parameter(Mandatory = $true)][string]$RepoRoot)
    $path = Join-Path $RepoRoot 'windows-release.txt'
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return $null }
    $lines = @(Get-Content -LiteralPath $path -Encoding UTF8 -ErrorAction Stop)
    if ($lines.Count -ne 2 -or $lines[0] -notmatch '^[0-9A-Za-z][0-9A-Za-z.-]{0,63}$' -or
        $lines[1] -notmatch '^[0-9a-f]{40,64}$') { throw 'Invalid installed Windows release identity' }
    return [pscustomobject]@{ version = $lines[0]; revision = $lines[1] }
}

function Get-OmBuildRevision {
    param([Parameter(Mandatory = $true)][string]$RepoRoot)
    # Text normalization makes the Windows installer and Linux offline bundle
    # agree on the same source even when Git used different line endings.
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $parts = @('compose.yaml', '.dockerignore', 'deploy/windows/private-sync-gateway.conf',
            'deploy/windows/public-sync-gateway.conf')
        $parts += @(Get-ChildItem (Join-Path $RepoRoot 'backend') -File |
            Where-Object { $_.Name -notmatch '^(test|conftest|e2e_)' -and $_.Name -match '^(Dockerfile|requirements.txt)$|\.(py|js|html)$' } |
            ForEach-Object { 'backend/' + $_.Name })
        $parts += @(Get-ChildItem (Join-Path $RepoRoot 'deploy/wallos-extension') -File -Force |
            Where-Object { $_.Name -match '^(Dockerfile|\.dockerignore)$|\.(php|js|css)$' } |
            ForEach-Object { 'deploy/wallos-extension/' + $_.Name })
        $names = [string[]]$parts
        [Array]::Sort($names, [StringComparer]::Ordinal)
        $manifest = foreach ($name in $names) {
            $body = [IO.File]::ReadAllText((Join-Path $RepoRoot $name)).Replace("`r`n", "`n")
            $hash = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($body))).Replace('-', '')
            $name + '=' + $hash
        }
        return [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes(($manifest -join "\n")))).Replace('-', '').ToLowerInvariant()
    } finally { $sha.Dispose() }
}
