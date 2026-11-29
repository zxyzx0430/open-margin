# Machine record for installer lifecycle actions. ASCII for Inno extraction.
function Get-OmInstallKey {
    param([string]$AppRoot)
    $path = [IO.Path]::GetFullPath($AppRoot).TrimEnd('\', '/').ToUpperInvariant()
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $id = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($path))).Replace('-', '')
    } finally { $sha.Dispose() }
    return ('HKLM:\SOFTWARE\OpenMargin\Installations\' + $id)
}

function Get-OmInstallOwner {
    param([string]$AppRoot)
    return (Get-ItemProperty -LiteralPath (Get-OmInstallKey $AppRoot) -ErrorAction SilentlyContinue)
}

function Register-OmInstallOwner {
    param([string]$AppRoot, [string]$OriginalUserSid, [string]$StateRoot)
    $key = Get-OmInstallKey $AppRoot
    $current = Get-OmInstallOwner $AppRoot
    if ($current -and $current.OwnerSid -ne $OriginalUserSid) {
        throw 'This installation belongs to another Windows account.'
    }
    if (-not (Test-Path -LiteralPath $key)) { New-Item -Path $key -Force -ErrorAction Stop | Out-Null }
    Set-ItemProperty -LiteralPath $key -Name OwnerSid -Value $OriginalUserSid -ErrorAction Stop
    Set-ItemProperty -LiteralPath $key -Name StateRoot -Value ([IO.Path]::GetFullPath($StateRoot)) -ErrorAction Stop
}
