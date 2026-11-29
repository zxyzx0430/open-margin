# Shared by the wizard, watchdog and installer lifecycle hooks. ASCII for Inno extraction.
function Get-OmLocalDockerArguments {
    return @('--host', 'npipe:////./pipe/dockerDesktopLinuxEngine')
}

function Get-OmDockerOwnerVolume([string]$ProjectName) {
    return ($ProjectName + '_openmargin-install-owner')
}

function Get-OmDockerRecordedRoot([string]$DockerPath, [string]$ProjectName) {
    $target = @(Get-OmLocalDockerArguments)
    $ErrorActionPreference = 'Continue'
    $PSNativeCommandUseErrorActionPreference = $false
    $label = & $DockerPath @target volume inspect --format '{{index .Labels "org.openmargin.install-root"}}' (Get-OmDockerOwnerVolume $ProjectName) 2>$null
    if ($LASTEXITCODE -eq 0 -and $label) { return [string]$label }
    return ''
}

function Register-OmDockerProjectRoot([string]$DockerPath, [string]$ProjectName, [string]$AppRoot) {
    $target = @(Get-OmLocalDockerArguments)
    $root = [IO.Path]::GetFullPath($AppRoot).TrimEnd('\', '/')
    $ErrorActionPreference = 'Continue'
    $PSNativeCommandUseErrorActionPreference = $false
    $null = & $DockerPath @target volume create --label "org.openmargin.install-root=$root" (Get-OmDockerOwnerVolume $ProjectName) 2>$null
    return ($LASTEXITCODE -eq 0 -and (Get-OmDockerRecordedRoot $DockerPath $ProjectName) -eq $root)
}

function Test-OmDockerProjectOwner {
    param([string]$DockerPath, [string]$ProjectName, [string]$AppRoot)
    $target = @(Get-OmLocalDockerArguments)
    $ErrorActionPreference = 'Continue'
    $PSNativeCommandUseErrorActionPreference = $false
    try {
        $ids = @(& $DockerPath @target ps -aq --filter "label=com.docker.compose.project=$ProjectName" 2>$null)
        if ($LASTEXITCODE -ne 0) { return $false }
        $root = [IO.Path]::GetFullPath($AppRoot).TrimEnd('\', '/')
        $recorded = Get-OmDockerRecordedRoot $DockerPath $ProjectName
        if ($recorded -and $recorded -ne $root) { return $false }
        foreach ($id in $ids) {
            if (-not $id) { continue }
            $labels = & $DockerPath @target inspect --format '{{json .Config.Labels}}' $id 2>$null
            if ($LASTEXITCODE -ne 0 -or -not $labels) { return $false }
            $label = ($labels | ConvertFrom-Json).'com.docker.compose.project.working_dir'
            if (-not $label -or [IO.Path]::GetFullPath($label).TrimEnd('\', '/') -ne $root) { return $false }
        }
    } catch { return $false }
    return $true
}
