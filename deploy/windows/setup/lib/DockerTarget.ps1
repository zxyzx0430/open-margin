# Shared by the wizard, watchdog and installer lifecycle hooks. ASCII for Inno extraction.
function Get-OmLocalDockerArguments {
    return @('--host', 'npipe:////./pipe/dockerDesktopLinuxEngine')
}

function Test-OmDockerProjectOwner {
    param([string]$DockerPath, [string]$ProjectName, [string]$AppRoot)
    $target = @(Get-OmLocalDockerArguments)
    try {
        $ids = @(& $DockerPath @target ps -aq --filter "label=com.docker.compose.project=$ProjectName" 2>$null)
        if ($LASTEXITCODE -ne 0) { return $false }
        $root = [IO.Path]::GetFullPath($AppRoot).TrimEnd('\', '/')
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
