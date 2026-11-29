# Open Margin setup engine: secrets, Docker Compose, health waits.
# Windows PowerShell 5.1 compatible.

function Get-OmRepoRoot {
    if ($script:OmRepoRoot) { return $script:OmRepoRoot }
    $candidate = Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..')
    $script:OmRepoRoot = $candidate.Path
    return $script:OmRepoRoot
}

function Get-OmSecretsPath {
    return (Join-Path (Get-OmRepoRoot) 'secrets')
}

function Get-OmBackendEnvPath {
    return (Join-Path (Get-OmSecretsPath) 'backend.env')
}

function Get-OmEnvValueFromFile {
    param(
        [Parameter(Mandatory = $true)][string]$Name,
        [Parameter(Mandatory = $true)][string]$Path
    )
    if (-not (Test-Path $Path)) { return $null }
    $line = Select-String -Path $Path -Pattern ('^' + [regex]::Escape($Name) + '=') | Select-Object -First 1
    if (-not $line) { return $null }
    return $line.Line.Substring($Name.Length + 1).Trim()
}

function Set-OmEnvValueInFile {
    param(
        [Parameter(Mandatory = $true)][string]$Name,
        [Parameter(Mandatory = $true)][AllowEmptyString()][string]$Value,
        [Parameter(Mandatory = $true)][string]$Path
    )
    if (-not (Test-Path $Path)) { throw ('env file not found: ' + $Path) }
    $lines = [System.IO.File]::ReadAllLines($Path)
    $found = $false
    for ($i = 0; $i -lt $lines.Length; $i++) {
        if ($lines[$i] -like ($Name + '=*')) {
            $lines[$i] = $Name + '=' + $Value
            $found = $true
        }
    }
    if (-not $found) { $lines += ($Name + '=' + $Value) }
    $utf8 = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, (($lines -join [Environment]::NewLine) + [Environment]::NewLine), $utf8)
}

function Get-OmDeviceTokenFromFile {
    param([string]$Path = (Get-OmBackendEnvPath))
    return (Get-OmEnvValueFromFile -Name 'FINANCE_DEVICE_TOKEN' -Path $Path)
}

function Set-OmDeviceTokenInFile {
    param(
        [Parameter(Mandatory = $true)][string]$Token,
        [string]$Path = (Get-OmBackendEnvPath)
    )
    Set-OmEnvValueInFile -Name 'FINANCE_DEVICE_TOKEN' -Value $Token -Path $Path
}

function New-OmSecretValue {
    $bytes = New-Object byte[] 48
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

function Test-OmDaclRightsIncludesRead {
    param([string]$Rights)
    $value = $Rights.ToUpperInvariant()
    if ($value -match '(FA|FR|GA|GR|RX)' -or $value -eq 'M' -or $value -eq 'R') { return $true }
    if ($value -match '^0X([0-9A-F]+)$') {
        $mask = [Convert]::ToUInt32($Matches[1], 16)
        $readData = [Convert]::ToUInt32('00000001', 16)
        $genericRead = [Convert]::ToUInt32('80000000', 16)
        $genericAll = [Convert]::ToUInt32('10000000', 16)
        return (($mask -band $readData) -ne 0 -or ($mask -band $genericRead) -ne 0 -or ($mask -band $genericAll) -ne 0)
    }
    return $false
}

function Test-OmDaclSecurityDescriptor {
    param(
        [Parameter(Mandatory = $true)][string]$SecurityDescriptor,
        [Parameter(Mandatory = $true)][string]$Sid
    )
    $daclMatch = [regex]::Match($SecurityDescriptor, 'D:(?<Dacl>.*?)(?=S:|\z)', [Text.RegularExpressions.RegexOptions]::IgnoreCase)
    if (-not $daclMatch.Success) {
        return [pscustomobject]@{ HasDacl = $false; HasUserRead = $false; HasUserReadDeny = $false }
    }
    $dacl = New-Object System.Security.AccessControl.RawSecurityDescriptor('D:' + $daclMatch.Groups['Dacl'].Value)
    if ($null -eq $dacl.DiscretionaryAcl) {
        return [pscustomobject]@{ HasDacl = $false; HasUserRead = $false; HasUserReadDeny = $false }
    }
    $aces = @($dacl.DiscretionaryAcl)
    $allowRead = $false
    $denyRead = $false
    foreach ($match in $aces) {
        $ace = $match -as [System.Security.AccessControl.QualifiedAce]
        if ($null -eq $ace -or $ace.SecurityIdentifier.Value -ine $Sid) { continue }
        $mask = [BitConverter]::ToUInt32([BitConverter]::GetBytes([int]$ace.AccessMask), 0)
        if (-not (Test-OmDaclRightsIncludesRead -Rights ('0x' + $mask.ToString('X8')))) { continue }
        if ($ace.AceQualifier -eq [System.Security.AccessControl.AceQualifier]::AccessAllowed) { $allowRead = $true }
        elseif ($ace.AceQualifier -eq [System.Security.AccessControl.AceQualifier]::AccessDenied) { $denyRead = $true }
    }
    return [pscustomobject]@{
        HasDacl = ($aces.Count -gt 0)
        HasUserRead = ($allowRead -and -not $denyRead)
        HasUserReadDeny = $denyRead
    }
}

function Set-OmFileAcl {
    param([Parameter(Mandatory = $true)][string]$Path)
    $sid = $env:OPENMARGIN_ORIGINAL_USER_SID
    if (-not $sid) { $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value }
    $sid = (New-Object Security.Principal.SecurityIdentifier($sid)).Value
    $item = Get-Item -LiteralPath $Path
    $inherit = if ($item.PSIsContainer) { '(OI)(CI)' } else { '' }
    $tempRoot = $env:TEMP
    if (-not $tempRoot) { $tempRoot = [IO.Path]::GetTempPath() }
    $aclSavePath = Join-Path $tempRoot ('openmargin-acl-' + [guid]::NewGuid().ToString('N') + '.txt')
    $previous = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $applyOutput = @(& icacls.exe $Path /inheritance:r /grant:r (('*' + $sid + ':' + $inherit + 'F')) /grant:r ('*S-1-5-18:' + $inherit + 'F') /grant:r ('*S-1-5-32-544:' + $inherit + 'F') 2>&1)
        $applyExitCode = $LASTEXITCODE
        if ($applyExitCode -ne 0) {
            $summary = ($applyOutput | ForEach-Object { [string]$_ }) -join ' '
            throw ('icacls failed (exit ' + $applyExitCode + '): ' + $summary)
        }
        $verifyOutput = @(& icacls.exe $Path /save $aclSavePath 2>&1)
        $verifyExitCode = $LASTEXITCODE
        if ($verifyExitCode -ne 0 -or -not (Test-Path -LiteralPath $aclSavePath -PathType Leaf)) {
            $summary = ($verifyOutput | ForEach-Object { [string]$_ }) -join ' '
            throw ('icacls DACL verification failed (exit ' + $verifyExitCode + '): ' + $summary)
        }
    } finally {
        $ErrorActionPreference = $previous
    }
    try {
        $savedAcls = [IO.File]::ReadAllText($aclSavePath, [Text.Encoding]::Unicode)
        $descriptors = @($savedAcls -split '\r?\n' | Where-Object { $_ -match 'D:' })
        if ($descriptors.Count -eq 0) { throw ('empty DACL: ' + $Path) }
        $verification = @($descriptors | ForEach-Object { Test-OmDaclSecurityDescriptor -SecurityDescriptor $_ -Sid $sid })
        $nonEmpty = @($verification | Where-Object { $_.HasDacl })
        if ($nonEmpty.Count -eq 0) { throw ('empty DACL: ' + $Path) }
        $reader = @($nonEmpty | Where-Object { $_.HasUserRead })
        $denied = @($nonEmpty | Where-Object { $_.HasUserReadDeny })
        if ($reader.Count -eq 0 -or $denied.Count -gt 0) {
            $observedAces = @($descriptors | ForEach-Object {
                [regex]::Matches($_, '\(([^()]*)\)') | ForEach-Object { $_.Groups[1].Value }
            }) -join ' '
            throw ('installing user has no usable read grant for SID ' + $sid + '; ACL entries: ' + $observedAces + '; path: ' + $Path)
        }
        if (-not $item.PSIsContainer) {
            $stream = [IO.File]::OpenRead($Path)
            $stream.Dispose()
        }
    } finally {
        Remove-Item -LiteralPath $aclSavePath -Force -ErrorAction SilentlyContinue
    }
}
function New-OmSecrets {
    param(
        [string]$RepoRoot = (Get-OmRepoRoot),
        [string]$FinancePublicUrl = 'https://local.openmargin.invalid/finance',
        [string]$SyncPublicUrl = '',
        $Ports = (Get-OmDefaultPorts),
        [string]$Timezone = 'Asia/Shanghai',
        [int]$OwnerId = 1
    )
    $secrets = Join-Path $RepoRoot 'secrets'
    if (-not (Test-Path $secrets)) { New-Item -ItemType Directory -Force -Path $secrets | Out-Null }
    $backend = Join-Path $secrets 'backend.env'
    $ledger = Join-Path $secrets 'wallos-ledger.env'
    Set-OmFileAcl -Path $secrets
    $gate = $null
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        try {
            $gate = [IO.File]::Open((Join-Path $secrets '.bootstrap.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
            break
        } catch [IO.IOException] { Start-Sleep -Milliseconds 100 }
    }
    if (-not $gate) { throw 'Another setup is initializing this installation. Retry shortly.' }
    $created = $false
    $utf8 = New-Object System.Text.UTF8Encoding($false)
    $bootstrap = Join-Path $secrets '.bootstrap.json'
    try {
        if (-not (Test-Path $bootstrap) -and ((Test-Path $backend) -xor (Test-Path $ledger))) {
            throw 'A legacy secret file is missing. Restore the matching configuration from backup.'
        }
        if (-not (Test-Path $bootstrap) -and -not (Test-Path $backend)) {
            $device = New-OmSecretValue
            $admin = New-OmSecretValue
            $ledgerToken = New-OmSecretValue
            $nl = [Environment]::NewLine
            $be = @(
                'FINANCE_PUBLIC_URL=' + $FinancePublicUrl.TrimEnd('/')
                'FINANCE_SYNC_PUBLIC_URL=' + $SyncPublicUrl.TrimEnd('/')
                'FINANCE_DEVICE_TOKEN=' + $device
                'FINANCE_ADMIN_TOKEN=' + $admin
                'FINANCE_WALLOS_LEDGER_TOKEN=' + $ledgerToken
                'FINANCE_WALLOS_OWNER_ID=' + $OwnerId
                'FINANCE_TIMEZONE=' + $Timezone
                'FINANCE_OAUTH_CALLBACK_HOSTS=chatgpt.com,chat.openai.com'
            ) -join $nl
            $wl = @(
                'FINANCE_WALLOS_LEDGER_TOKEN=' + $ledgerToken
                'FINANCE_LEDGER_API_URL=http://finance-api:8767/api/v1/wallos-ledger'
                'FINANCE_WALLOS_OWNER_ID=' + $OwnerId
                'FINANCE_TIMEZONE=' + $Timezone
            ) -join $nl
            Write-OmBootstrapFile -Path $bootstrap -Content (@{ backend = $be + $nl; ledger = $wl + $nl } | ConvertTo-Json -Compress)
        }
        if (Test-Path -LiteralPath $bootstrap) {
            $pending = Get-Content -LiteralPath $bootstrap -Encoding UTF8 -Raw | ConvertFrom-Json
            foreach ($entry in @(@{path = $backend; content = $pending.backend}, @{path = $ledger; content = $pending.ledger})) {
                if (-not $entry.content) { throw 'Incomplete initialization record. Existing configuration was preserved.' }
                if ((Test-Path -LiteralPath $entry.path) -and [IO.File]::ReadAllText($entry.path) -cne $entry.content) {
                    throw 'Existing configuration differs from the initialization record.'
                }
            }
            foreach ($entry in @(@{path = $backend; content = $pending.backend}, @{path = $ledger; content = $pending.ledger})) {
                if (-not (Test-Path -LiteralPath $entry.path)) {
                    Write-OmBootstrapFile -Path $entry.path -Content $entry.content
                    $created = $true
                }
            }
            Remove-Item -LiteralPath $bootstrap -Force -ErrorAction Stop
        }
    } finally { $gate.Dispose() }
    Set-OmFileAcl -Path $backend
    Set-OmFileAcl -Path $ledger
    $envFile = Join-Path $RepoRoot '.env'
    if (-not (Test-Path -LiteralPath $envFile)) { [IO.File]::WriteAllText($envFile, '', $utf8) }
    Set-OmEnvValueInFile -Path $envFile -Name 'FINANCE_API_PORT' -Value ([string]$Ports.api)
    Set-OmEnvValueInFile -Path $envFile -Name 'WALLOS_PORT' -Value ([string]$Ports.wallos)
    Set-OmEnvValueInFile -Path $envFile -Name 'GATEWAY_PORT' -Value ([string]$Ports.gateway)
    if (-not (Get-OmEnvValueFromFile -Path $envFile -Name 'FINANCE_TIMEZONE')) {
        Set-OmEnvValueInFile -Path $envFile -Name 'FINANCE_TIMEZONE' -Value $Timezone
    }
    $release = Get-OmWindowsRelease -RepoRoot $RepoRoot
    if ($release) { Set-OmEnvValueInFile -Path $envFile -Name 'OPENMARGIN_RELEASE_REVISION' -Value $release.revision }
    return [pscustomobject]@{ created = $created; secretsPath = $secrets; backendEnv = $backend; ledgerEnv = $ledger; envFile = $envFile }
}

function Write-OmBootstrapFile {
    param([string]$Path, [string]$Content)
    $stage = $Path + '.partial'
    try {
        [IO.File]::WriteAllText($stage, $Content, (New-Object Text.UTF8Encoding($false)))
        [IO.File]::Move($stage, $Path)
    } finally {
        if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Force }
    }
}

function Invoke-OmDockerCompose {
    param(
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [string]$ProjectName = 'personal-finance-system',
        [string]$RepoRoot = (Get-OmRepoRoot),
        [int]$TimeoutSec = 0
    )
    $docker = Get-OmCommandPath 'docker'
    if (-not $docker) {
        return [pscustomobject]@{ exitCode = -1; output = 'docker not found' }
    }
    $composeFile = Join-Path $RepoRoot 'compose.yaml'
    if (-not (Test-Path $composeFile)) {
        return [pscustomobject]@{ exitCode = -1; output = ('compose file not found: ' + $composeFile) }
    }
    if (-not (Test-OmDockerProjectOwner -DockerPath $docker -ProjectName $ProjectName -AppRoot $RepoRoot)) {
        return [pscustomobject]@{ exitCode = -1; output = 'Docker Desktop Linux engine unavailable or the project belongs to another installation.' }
    }
    $allArgs = @(Get-OmLocalDockerArguments) + @('compose', '--project-name', $ProjectName, '--project-directory', $RepoRoot, '-f', $composeFile) + $Arguments
    Write-OmLog -Level INFO -Message ('docker ' + ($allArgs -join ' '))
    # docker writes progress to stderr; Windows PowerShell 5.1 with
    # $ErrorActionPreference=Stop turns the first such line into a terminating
    # error and aborts compose mid-build.
    $previous = $ErrorActionPreference
    $PSNativeCommandUseErrorActionPreference = $false
    try {
        $ErrorActionPreference = 'Continue'
        $output = & $docker @allArgs 2>&1 | Out-String
        $exitCode = $LASTEXITCODE
        return [pscustomobject]@{ exitCode = $exitCode; output = $output }
    } catch {
        return [pscustomobject]@{ exitCode = -1; output = $_.Exception.Message }
    } finally {
        $ErrorActionPreference = $previous
    }
}

function Wait-OmDockerReady {
    param([int]$TimeoutSec = 180)
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    do {
        $info = Get-OmDockerInfo
        if ($info.running) { return $true }
        Start-Sleep -Seconds 3
    } while ((Get-Date) -lt $deadline)
    return $false
}

function Start-OmDockerDesktop {
    $candidates = @((Join-Path $env:ProgramFiles 'Docker\Docker\Docker Desktop.exe'))
    $programFilesX86 = [Environment]::GetEnvironmentVariable('ProgramFiles(x86)')
    if ($programFilesX86) {
        $candidates += (Join-Path $programFilesX86 'Docker\Docker\Docker Desktop.exe')
    }
    foreach ($candidate in ($candidates | Select-Object -Unique)) {
        if (Test-Path $candidate) {
            Write-OmLog -Level INFO -Message ('starting Docker Desktop: ' + $candidate)
            Start-Process -FilePath $candidate -WindowStyle Hidden | Out-Null
            return $true
        }
    }
    return $false
}

function Wait-OmHttpOk {
    param(
        [Parameter(Mandatory = $true)][string]$Url,
        [int]$TimeoutSec = 120,
        [int[]]$AcceptStatus = @(200)
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    do {
        try {
            $response = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 5 -MaximumRedirection 2 -ErrorAction Stop
            if ($AcceptStatus -contains [int]$response.StatusCode) { return $true }
        } catch {
            if ($_.Exception.Response) {
                try {
                    if ($AcceptStatus -contains [int]$_.Exception.Response.StatusCode) { return $true }
                } catch { }
            }
        }
        Start-Sleep -Seconds 3
    } while ((Get-Date) -lt $deadline)
    return $false
}

function Invoke-OmComposeUp {
    param(
        [string]$RepoRoot = (Get-OmRepoRoot),
        $Ports = (Get-OmDefaultPorts),
        [string]$ProjectName = 'personal-finance-system',
        [string]$FinancePublicUrl = 'https://local.openmargin.invalid/finance',
        [switch]$SkipBuild,
        [switch]$NoBuild,
        [switch]$SkipHealth,
        [switch]$AdoptExistingVolumes
    )
    if ($NoBuild -and -not (Test-OmAvailableReleaseImages -RepoRoot $RepoRoot -ProjectName $ProjectName)) {
        return [pscustomobject]@{ ok = $false; output = '缺少当前版本的后端、Wallos 或网关镜像，请导入匹配离线包或联网构建。'; step = 'version' }
    }
    $gatewayProfile = 'windows-public-sync'
    if (Get-OmWindowsRelease -RepoRoot $RepoRoot) {
        $docker = Get-OmCommandPath 'docker'
        $target = @(Get-OmLocalDockerArguments)
        if (-not $docker) { return [pscustomobject]@{ ok = $false; output = '本机 Docker Desktop 不可用。'; step = 'docker' } }
        if (-not (Test-OmDockerProjectOwner -DockerPath $docker -ProjectName $ProjectName -AppRoot $RepoRoot)) {
            return [pscustomobject]@{ ok = $false; output = '已有清衡项目属于另一个安装目录，或无法检查本机 Docker。'; step = 'ownership' }
        }
        if (-not (Get-OmDockerRecordedRoot $docker $ProjectName)) {
            $containers = @(& $docker @target ps -aq --filter "label=com.docker.compose.project=$ProjectName" 2>$null)
            if ($LASTEXITCODE -ne 0) { return [pscustomobject]@{ ok = $false; output = '无法检查本机 Docker 服务。'; step = 'docker' } }
            $volumes = @(& $docker @target volume ls -q --filter "label=com.docker.compose.project=$ProjectName" 2>$null)
            if ($LASTEXITCODE -ne 0) { return [pscustomobject]@{ ok = $false; output = '无法检查本机 Docker 数据卷。'; step = 'docker' } }
            if ($volumes.Count -gt 0 -and $containers.Count -eq 0 -and -not $AdoptExistingVolumes) {
                return [pscustomobject]@{ ok = $false; output = '检测到未登记归属的清衡数据卷。请从原安装目录升级，或使用目录迁移助手。'; step = 'ownership' }
            }
            if (-not (Register-OmDockerProjectRoot $docker $ProjectName $RepoRoot)) {
                return [pscustomobject]@{ ok = $false; output = '无法登记本机 Docker 项目归属。'; step = 'ownership' }
            }
        }
    }
    $null = New-OmSecrets -RepoRoot $RepoRoot -Ports $Ports -FinancePublicUrl $FinancePublicUrl
    if (Get-OmWindowsRelease -RepoRoot $RepoRoot) {
        $gatewayProfile = Get-OmWindowsGatewayProfile -RepoRoot $RepoRoot -ProjectName $ProjectName
        if (-not $gatewayProfile) {
            return [pscustomobject]@{ ok = $false; output = '无法检查本机清衡网关配置。'; step = 'compose' }
        }
    }
    $composeArgs = @('--profile', $gatewayProfile, 'up', '-d')
    if ($NoBuild) {
        # Offline bundle path: images were loaded with `docker load` and must
        # not be rebuilt from a possibly incomplete source tree.
        $composeArgs += @('--no-build', '--pull', 'never')
    } elseif (-not $SkipBuild) {
        $composeArgs += '--build'
    }
    if (-not $NoBuild -and -not $SkipBuild) {
        $docker = Get-OmCommandPath 'docker'
        if (-not $docker) { return [pscustomobject]@{ ok = $false; output = 'Docker 未安装或不可用；请先安装并启动 Docker Desktop。'; step = 'pull' } }
        foreach ($image in @('python:3.11-slim', 'nginx:1.28-alpine', 'bellamy/wallos@sha256:0006879778f31a962a3873f7682514b92a3c7665dcbc4764fcc241ad968eaccd')) {
            $pullArgs = @(Get-OmLocalDockerArguments) + @('pull', $image)
            $pull = Invoke-OmDependencyCommand -FilePath $docker -Arguments $pullArgs
            if ($pull.exitCode -ne 0 -and $pull.output -match '(?i)(cannot connect to the docker daemon|error during connect|docker desktop is unable to start|the system cannot find the file specified.*docker)') {
                if (Wait-OmDockerReady) {
                    $pull = Invoke-OmDependencyCommand -FilePath $docker -Arguments $pullArgs
                }
            }
            if ($pull.exitCode -ne 0) {
                if (-not (Test-OmLocalImagePresent -DockerPath $docker -Image $image)) {
                    return [pscustomobject]@{ ok = $false; output = ('镜像拉取失败，请检查网络或在依赖检查页面导入离线镜像包后重试。 ' + (Protect-OmText $pull.output)); step = 'pull' }
                }
                Write-OmLog -Level WARN -Message ('using a locally available base image after a registry error: ' + $image)
            }
        }
    }
    $result = Invoke-OmDockerCompose -Arguments $composeArgs -ProjectName $ProjectName -RepoRoot $RepoRoot
    if ($result.exitCode -ne 0 -and $result.output -match '(?i)(cannot connect to the docker daemon|error during connect|docker desktop is unable to start|the system cannot find the file specified.*docker)') {
        if (Wait-OmDockerReady) {
            $result = Invoke-OmDockerCompose -Arguments $composeArgs -ProjectName $ProjectName -RepoRoot $RepoRoot
        }
    }
    if ($result.exitCode -ne 0) {
        return [pscustomobject]@{ ok = $false; output = $result.output; step = 'compose' }
    }
    $healthUrl = 'http://127.0.0.1:' + $Ports.api + '/health'
    if ($SkipHealth) {
        return [pscustomobject]@{ ok = $true; output = $result.output; step = 'compose'; healthUrl = $healthUrl }
    }
    $healthy = Wait-OmHttpOk -Url $healthUrl -TimeoutSec 240
    if (-not $healthy) {
        return [pscustomobject]@{ ok = $false; output = $result.output; step = 'health'; healthUrl = $healthUrl }
    }
    $wallosUrl = 'http://127.0.0.1:' + $Ports.wallos + '/login.php'
    if (-not (Wait-OmHttpOk -Url $wallosUrl -TimeoutSec 180)) {
        return [pscustomobject]@{ ok = $false; output = 'Wallos 尚未就绪。请检查 Docker 日志后重试。'; step = 'wallos'; healthUrl = $wallosUrl }
    }
    $gatewayPort = $Ports.gateway
    if ($gatewayProfile -eq 'windows-private-sync') { $gatewayPort = 18768 }
    $gatewayUrl = 'http://127.0.0.1:' + $gatewayPort + '/finance/health'
    $gatewayHealthy = Wait-OmHttpOk -Url $gatewayUrl -TimeoutSec 120
    if (-not $gatewayHealthy) {
        return [pscustomobject]@{ ok = $false; output = $result.output; step = 'gateway'; healthUrl = $gatewayUrl }
    }
    if (-not (Test-OmRunningRelease -RepoRoot $RepoRoot -ProjectName $ProjectName)) {
        return [pscustomobject]@{ ok = $false; output = '运行中的后端、Wallos 或网关与当前安装版本不匹配。'; step = 'version' }
    }
    return [pscustomobject]@{ ok = $true; output = $result.output; step = 'compose'; healthUrl = $healthUrl; gatewayUrl = $gatewayUrl }
}

function Test-OmRunningRelease {
    param([string]$RepoRoot, [string]$ProjectName = 'personal-finance-system')
    $release = Get-OmWindowsRelease -RepoRoot $RepoRoot
    if (-not $release) { return $true }
    $docker = Get-OmCommandPath 'docker'
    if (-not $docker) { return $false }
    $target = @(Get-OmLocalDockerArguments)
    $ErrorActionPreference = 'Continue'
    $PSNativeCommandUseErrorActionPreference = $false
    foreach ($service in @('finance-api', 'wallos')) {
        $container = Invoke-OmDockerCompose -RepoRoot $RepoRoot -ProjectName $ProjectName -Arguments @('ps','-q',$service)
        $id = $container.output.Trim()
        if ($container.exitCode -ne 0 -or $id -notmatch '^[0-9a-f]{12,64}$') { return $false }
        $revision = & $docker @target inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' $id 2>$null
        if ($LASTEXITCODE -ne 0 -or $revision -cne $release.revision) { return $false }
    }
    $profile = Get-OmWindowsGatewayProfile -RepoRoot $RepoRoot -ProjectName $ProjectName
    if (-not $profile) { return $false }
    $service = $profile.Substring('windows-'.Length) + '-gateway'
    $container = Invoke-OmDockerCompose -RepoRoot $RepoRoot -ProjectName $ProjectName -Arguments @('--profile',$profile,'ps','-q',$service)
    $id = $container.output.Trim()
    if ($container.exitCode -ne 0 -or $id -notmatch '^[0-9a-f]{12,64}$') { return $false }
    $revision = & $docker @target inspect --format '{{index .Config.Labels "org.openmargin.release-revision"}}' $id 2>$null
    return ($LASTEXITCODE -eq 0 -and $revision -ceq $release.revision)
}

function Get-OmWindowsGatewayProfile {
    param([string]$RepoRoot, [string]$ProjectName)
    $private = Invoke-OmDockerCompose -RepoRoot $RepoRoot -ProjectName $ProjectName -Arguments @('--profile','windows-private-sync','ps','--all','-q','private-sync-gateway')
    if ($private.exitCode -ne 0) { return $null }
    if ($private.output.Trim() -match '^[0-9a-f]{12,64}$') { return 'windows-private-sync' }
    return 'windows-public-sync'
}

function Test-OmAvailableReleaseImages {
    param([string]$RepoRoot, [string]$ProjectName = 'personal-finance-system', [string]$DockerPath)
    $release = Get-OmWindowsRelease -RepoRoot $RepoRoot
    if (-not $release) { return $true }
    if (-not $DockerPath) { $DockerPath = Get-OmCommandPath 'docker' }
    if (-not $DockerPath) { return $false }
    $target = @(Get-OmLocalDockerArguments)
    $ErrorActionPreference = 'Continue'
    $PSNativeCommandUseErrorActionPreference = $false
    foreach ($service in @('finance-api', 'wallos')) {
        $revision = & $DockerPath @target image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$ProjectName-$service" 2>$null
        if ($LASTEXITCODE -ne 0 -or $revision -cne $release.revision) { return $false }
    }
    return (Test-OmLocalImagePresent -DockerPath $DockerPath -Image 'nginx:1.28-alpine')
}

function Test-OmLocalImagePresent {
    param([string]$DockerPath, [string]$Image)
    $target = @(Get-OmLocalDockerArguments)
    try {
        & $DockerPath @target image inspect $Image *> $null
        return ($LASTEXITCODE -eq 0)
    } catch { return $false }
}

function Test-OmCurrentOfflineBundle {
    param($State, [string]$RepoRoot)
    if (-not $State.offlineImported) { return $false }
    $release = Get-OmWindowsRelease -RepoRoot $RepoRoot
    return (-not $release -or ($State.offlineBundleVersion -ceq $release.version -and
        $State.offlineBundleRevision -ceq $release.revision))
}

function Invoke-OmComposeDown {
    param(
        [string]$ProjectName = 'personal-finance-system',
        [string]$RepoRoot = (Get-OmRepoRoot),
        [switch]$RemoveVolumes
    )
    $composeArgs = @('--profile', 'windows-public-sync', 'down')
    if ($RemoveVolumes) { $composeArgs += '-v' }
    return Invoke-OmDockerCompose -Arguments $composeArgs -ProjectName $ProjectName -RepoRoot $RepoRoot
}

function Get-OmComposePs {
    param(
        [string]$ProjectName = 'personal-finance-system',
        [string]$RepoRoot = (Get-OmRepoRoot)
    )
    $result = Invoke-OmDockerCompose -Arguments @('--profile', 'windows-public-sync', 'ps', '--format', 'json') -ProjectName $ProjectName -RepoRoot $RepoRoot
    $items = [System.Collections.Generic.List[object]]::new()
    foreach ($line in (([string]$result.output) -split "`r?`n")) {
        $trimmed = $line.Trim()
        if (-not $trimmed) { continue }
        try { $items.Add(($trimmed | ConvertFrom-Json)) } catch { }
    }
    return [pscustomobject]@{ exitCode = $result.exitCode; items = $items.ToArray(); raw = $result.output }
}

function Restart-OmFinanceApi {
    param(
        [string]$ProjectName = 'personal-finance-system',
        [string]$RepoRoot = (Get-OmRepoRoot)
    )
    return Invoke-OmDockerCompose -Arguments @('--profile', 'windows-public-sync', 'up', '-d', '--force-recreate', 'finance-api') -ProjectName $ProjectName -RepoRoot $RepoRoot
}

function Invoke-OmComposeBackup {
    param(
        [string]$ProjectName = 'personal-finance-system',
        [string]$RepoRoot = (Get-OmRepoRoot)
    )
    return Invoke-OmDockerCompose -Arguments @('--profile', 'maintenance', 'run', '--rm', 'backup') -ProjectName $ProjectName -RepoRoot $RepoRoot
}
