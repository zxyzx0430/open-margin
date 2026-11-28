#Requires -Version 5.1
<#
.SYNOPSIS
    Add or remove HTTP URL ACLs for the loopback setup wizard.

.DESCRIPTION
    HttpListener requires a URL reservation even for http://127.0.0.1/ unless
    the wizard runs elevated. This script keeps a narrow reservation for the
    un-elevated (`-NoElevate`) path only.

    Security model:
      - No BUILTIN\Users (S-1-5-32-545) and no Everyone (S-1-1-0) grant.
      - The reservation DACL grants only the installing/original user and
        BUILTIN\Administrators, expressed with SIDs so it works on localized
        Windows installations.
      - The user is resolved from -OriginalUserSid, then -OriginalUser, then
        the current WindowsIdentity. The current identity is a safe fallback
        under normal UAC elevation (same user SID).
      - An unresolved account aborts provisioning.

    The script records ownership for each reservation before lifecycle cleanup.

.PARAMETER DryRun
    Print the exact netsh argument vectors (and a machine-readable plan line)
    without changing any reservation. Never requires elevation.

.PARAMETER Remove
    Delete the reservations for the given ports instead of adding them.
#>
param(
    [int[]]$Ports = @(18770),
    [switch]$ChoosePort,
    [string]$AppRoot = (Join-Path $PSScriptRoot '..\..\..\..'),
    [switch]$Remove,
    [string]$OriginalUser = '',
    [string]$OriginalUserSid = '',
    [switch]$DryRun
)

$ErrorActionPreference = 'Continue'
. (Join-Path $PSScriptRoot '../lib/InstallOwner.ps1')
if ($ChoosePort) { $Ports = @(18770..18799) }
try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { }

$netsh = Join-Path $env:SystemRoot 'System32\netsh.exe'
if (-not (Test-Path $netsh)) { $netsh = 'netsh.exe' }

function Test-OmUrlAclAdmin {
    try {
        $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
        $principal = New-Object Security.Principal.WindowsPrincipal($identity)
        return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    } catch {
        return $false
    }
}

function Resolve-OmUrlAclUserSid {
    param([string]$ExplicitSid, [string]$User)
    if ($ExplicitSid) {
        $value = $ExplicitSid.Trim().TrimStart('*')
        try {
            return (New-Object System.Security.Principal.SecurityIdentifier($value)).Value
        } catch {
            throw ('invalid -OriginalUserSid: ' + $ExplicitSid)
        }
    }
    if ($User) {
        if ($User -match '^S-1-[0-9-]+$') {
            try { return (New-Object System.Security.Principal.SecurityIdentifier($User)).Value } catch { }
        }
        $candidates = New-Object System.Collections.Generic.List[string]
        $candidates.Add($User)
        if ($env:USERDOMAIN) { $candidates.Add($env:USERDOMAIN + '\' + $User) }
        if ($env:COMPUTERNAME) { $candidates.Add($env:COMPUTERNAME + '\' + $User) }
        foreach ($candidate in $candidates) {
            try {
                $account = New-Object System.Security.Principal.NTAccount($candidate)
                return $account.Translate([System.Security.Principal.SecurityIdentifier]).Value
            } catch { }
        }
    }
    if ($User) { throw ('Cannot resolve installing user: ' + $User) }
    try {
        return ([System.Security.Principal.WindowsIdentity]::GetCurrent()).User.Value
    } catch {
        return $null
    }
}

if (-not $DryRun -and -not (Test-OmUrlAclAdmin)) {
    Write-Warning 'URL ACL 需要管理员权限。请用管理员 PowerShell 运行本脚本；安装器已自动提权。'
    exit 1
}

try {
    $userSidValue = Resolve-OmUrlAclUserSid -ExplicitSid $OriginalUserSid -User $OriginalUser
} catch {
    Write-Error $_.Exception.Message
    exit 2
}
$fallbackToUsers = $false
if (-not $userSidValue) {
    Write-Error 'Could not resolve the installing user SID.'
    exit 2
}

$adminsSid = 'S-1-5-32-544'
# SDDL DACL: generic execute (listen) for the installing user and Administrators.
function ConvertTo-OmCanonicalSddl([string]$Value) {
    if (-not $Value) { return '' }
    try {
        $descriptor = New-Object Security.AccessControl.RawSecurityDescriptor($Value)
        return $descriptor.GetSddlForm([Security.AccessControl.AccessControlSections]::Access)
    } catch { return '' }
}
$sddl = ConvertTo-OmCanonicalSddl ('D:(A;;GX;;;' + $userSidValue + ')(A;;GX;;;' + $adminsSid + ')')

$installKey = Get-OmInstallKey $AppRoot
$recordsKey = Join-Path $installKey 'UrlReservations'
$records = Get-ItemProperty -LiteralPath $recordsKey -ErrorAction SilentlyContinue
if ($Remove) {
    $Ports = @($records.PSObject.Properties | Where-Object { $_.Name -match '^Port[0-9]{1,5}$' } |
        ForEach-Object { [int]$_.Name.Substring(4) })
}

$plan = foreach ($port in $Ports) {
    if ($port -lt 1 -or $port -gt 65535) { continue }
    $url = 'http://127.0.0.1:' + $port + '/'
    $verb = if ($Remove) { 'delete' } else { 'add' }
    $arguments = @('http', $verb, 'urlacl', ('url=' + $url))
    if (-not $Remove) { $arguments += ('sddl=' + $sddl) }
    [pscustomobject]@{ tool = 'netsh'; arguments = $arguments }
}

if ($DryRun) {
    $payload = [ordered]@{
        ok = $true; dryRun = $true; remove = [bool]$Remove; ports = @($Ports)
        originalUserSid = $userSidValue; administratorsSid = $adminsSid
        sddl = $sddl; fallbackToUsers = $false; commands = @($plan)
    }
    Write-Output ('OPENMARGIN_URLACL_PLAN=' + ($payload | ConvertTo-Json -Depth 8 -Compress))
    exit 0
}

$failures = 0
foreach ($port in $Ports) {
    if ($port -lt 1 -or $port -gt 65535) { continue }
    $url = 'http://127.0.0.1:' + $port + '/'
    $keyName = 'Port' + $port
    $property = if ($records) { $records.PSObject.Properties[$keyName] } else { $null }
    $recorded = if ($property) { ConvertTo-OmCanonicalSddl ([string]$property.Value) } else { '' }
    $current = & $netsh http show urlacl ('url=' + $url) 2>&1 | Out-String
    $match = [regex]::Match($current, '(?im)^\s*[^:\r\n]+:\s*(D:[^\r\n]+)\s*$')
    $currentSddl = if ($match.Success) { ConvertTo-OmCanonicalSddl $match.Groups[1].Value.Trim() } else { '' }

    if ($Remove) {
        if (-not $currentSddl) { continue }
        if ($recorded -and $currentSddl -ceq $recorded) {
            $null = & $netsh http delete urlacl ('url=' + $url) 2>&1
            if ($LASTEXITCODE -ne 0) { $failures++; continue }
        }
        Remove-ItemProperty -LiteralPath $recordsKey -Name $keyName -ErrorAction SilentlyContinue
        continue
    }
    if ($ChoosePort) {
        $listener = New-Object Net.Sockets.TcpListener([Net.IPAddress]::Loopback, $port)
        try { $listener.Start() } catch { $failures++; continue } finally { $listener.Stop() }
    }
    if ($recorded -ceq $sddl -and $currentSddl -ceq $sddl) { exit 0 }
    if ($currentSddl) { $failures++; continue }
    # Add is atomic. If another application owns the URL this fails without
    # replacing its reservation, including when it wins between show and add.
    if (-not (Test-Path -LiteralPath $recordsKey)) {
        New-Item -Path $recordsKey -Force -ErrorAction Stop | Out-Null
    }
    $null = & $netsh http add urlacl ('url=' + $url) ('sddl=' + $sddl) 2>&1
    if ($LASTEXITCODE -ne 0) { $failures++; continue }
    try {
        Set-ItemProperty -LiteralPath $recordsKey -Name $keyName -Value $sddl -ErrorAction Stop
    } catch {
        Write-Warning 'URL reservation was created, but ownership could not be recorded.'
        exit 1
    }
    Write-Output ('Reserved setup port ' + $port)
    exit 0
}

if ($failures -gt 0) { exit 1 }
exit 0
