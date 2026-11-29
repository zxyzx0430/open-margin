BeforeAll {
    Import-Module (Join-Path $PSScriptRoot '..\OpenMargin.Setup.psd1') -Force -DisableNameChecking
}

Describe 'Windows release activation and ownership' {
    BeforeEach {
        $script:root = Join-Path $TestDrive '清衡 data path'
        New-Item -ItemType Directory -Path $script:root -Force | Out-Null
        Initialize-OmPaths -StateRoot (Join-Path $TestDrive 'state') -RepoRoot $script:root
        $script:revision = 'a' * 64
        Set-Content -LiteralPath (Join-Path $script:root 'windows-release.txt') -Value @('2.0.0', $script:revision)
    }

    It 'rejects old offline metadata and verifies the release identifier' {
        $state = [pscustomobject]@{offlineImported = $true; offlineBundleVersion = '1.3.1'; offlineBundleRevision = $script:revision}
        (Test-OmCurrentOfflineBundle -RepoRoot $script:root -State $state) | Should -BeFalse
        $state.offlineBundleVersion = '2.0.0'
        (Test-OmCurrentOfflineBundle -RepoRoot $script:root -State $state) | Should -BeTrue
        $state.offlineBundleRevision = 'b' * 64
        (Test-OmCurrentOfflineBundle -RepoRoot $script:root -State $state) | Should -BeFalse
    }

    It 'does not launch an offline service with old tagged images' {
        Mock -ModuleName OpenMargin.Setup Test-OmAvailableReleaseImages { $false }
        Mock -ModuleName OpenMargin.Setup New-OmSecrets { throw 'must not initialize' }
        Mock -ModuleName OpenMargin.Setup Invoke-OmDockerCompose { throw 'must not start' }
        $result = Invoke-OmComposeUp -RepoRoot $script:root -NoBuild -SkipHealth
        $result.ok | Should -BeFalse
        $result.step | Should -Be 'version'
        Should -Invoke Invoke-OmDockerCompose -ModuleName OpenMargin.Setup -Times 0 -Exactly
    }

    It 'revises the release identity when either Windows gateway changes' {
        foreach ($directory in @('backend', 'deploy/windows', 'deploy/wallos-extension')) {
            $null = New-Item -ItemType Directory -Path (Join-Path $script:root $directory) -Force
        }
        foreach ($file in @('compose.yaml', '.dockerignore', 'deploy/windows/private-sync-gateway.conf', 'deploy/windows/public-sync-gateway.conf')) {
            Set-Content -LiteralPath (Join-Path $script:root $file) -Value 'first'
        }
        $before = Get-OmBuildRevision -RepoRoot $script:root
        foreach ($gateway in @('private-sync-gateway', 'public-sync-gateway')) {
            Set-Content -LiteralPath (Join-Path $script:root "deploy/windows/$gateway.conf") -Value 'updated'
            $after = Get-OmBuildRevision -RepoRoot $script:root
            $after | Should -Not -Be $before
            $before = $after
        }
    }

    It 'uses the same release identity for LF and CRLF builds' {
        foreach ($directory in @('backend', 'deploy/windows', 'deploy/wallos-extension')) {
            $null = New-Item -ItemType Directory -Path (Join-Path $script:root $directory) -Force
        }
        $files = @('compose.yaml', '.dockerignore', 'deploy/windows/private-sync-gateway.conf',
            'deploy/windows/public-sync-gateway.conf', 'backend/app.py', 'deploy/wallos-extension/Dockerfile')
        foreach ($file in $files) {
            [IO.File]::WriteAllText((Join-Path $script:root $file), "first`nsecond`n")
        }
        $revision = Get-OmBuildRevision -RepoRoot $script:root
        foreach ($file in $files) {
            [IO.File]::WriteAllText((Join-Path $script:root $file), "first`r`nsecond`r`n")
        }
        Get-OmBuildRevision -RepoRoot $script:root | Should -BeExactly $revision
    }

    It 'retains an existing private gateway profile during release activation' {
        Mock -ModuleName OpenMargin.Setup Invoke-OmDockerCompose { [pscustomobject]@{exitCode=0; output='0123456789ab'} }
        (Get-OmWindowsGatewayProfile -RepoRoot $script:root -ProjectName 'synthetic-project') | Should -Be 'windows-private-sync'
        Should -Invoke Invoke-OmDockerCompose -ModuleName OpenMargin.Setup -Times 1 -Exactly -ParameterFilter {
            $Arguments -contains 'windows-private-sync' -and $Arguments -contains '--all'
        }
    }

    It 'routes an over-the-shoulder reboot through the original SID hive' {
        $sid = 'S-1-5-21-101-202-303-9999'
        (Get-OmResumeRegistryPath -OriginalUserSid $sid) | Should -Be ("Registry::HKEY_USERS\$sid\Software\Microsoft\Windows\CurrentVersion\RunOnce")
    }

    It 'uses a short RunOnce launcher when the installed paths would exceed the limit' {
        $scriptPath = 'D:\OpenMargin\app\deploy\windows\setup\Start-OpenMarginSetupWeb.ps1'
        $longState = 'C:\Users\Owner\AppData\Local\OpenMargin\' + ('test path\' * 22)
        $plan = Register-OmResumeRunOnce -ScriptPath $scriptPath -Arguments @('-Port','18780','-StateRoot',$longState,'-Resume') -DryRun
        $plan.command.Length | Should -BeLessOrEqual 260
        $plan.command | Should -Match 'HKCU:\\Software\\OpenMarginResume'
        $plan.mechanism | Should -Be 'runonce-registry-payload'
    }

    It 'rejects a Compose project owned by a different install path' {
        $fake = Join-Path $TestDrive 'project-docker.cmd'
        $other = 'C:\\OpenMargin\\other'
        @('@echo off',
          'if "%1" NEQ "--host" exit /b 1',
          'if "%2" NEQ "npipe:////./pipe/dockerDesktopLinuxEngine" exit /b 1',
          'if "%3" EQU "ps" echo audit-container',
          ('if "%3" EQU "inspect" echo {"com.docker.compose.project.working_dir":"' + $other + '"}'),
          'exit /b 0') | Set-Content -LiteralPath $fake -Encoding ASCII
        (Test-OmDockerProjectOwner -DockerPath $fake -ProjectName 'synthetic-project' -AppRoot $script:root) | Should -BeFalse
        (Test-OmDockerProjectOwner -DockerPath $fake -ProjectName 'synthetic-project' -AppRoot 'C:\OpenMargin\other') | Should -BeTrue
    }

    It 'resumes a partially committed first-time secret pair without rotating it' {
        Mock -ModuleName OpenMargin.Setup Set-OmFileAcl {}
        $secrets = Join-Path $script:root 'secrets'
        New-Item -ItemType Directory -Path $secrets -Force | Out-Null
        $be = 'FINANCE_WALLOS_LEDGER_TOKEN=synthetic-bridge'
        $wl = 'FINANCE_WALLOS_LEDGER_TOKEN=synthetic-bridge'
        [IO.File]::WriteAllText((Join-Path $secrets 'backend.env'), $be)
        $pending = Join-Path $secrets '.bootstrap.json'
        [IO.File]::WriteAllText($pending, (@{backend=$be; ledger=$wl} | ConvertTo-Json))
        $result = New-OmSecrets -RepoRoot $script:root
        [IO.File]::ReadAllText($result.backendEnv) | Should -Be $be
        [IO.File]::ReadAllText($result.ledgerEnv) | Should -Be $wl
        Test-Path -LiteralPath $pending | Should -BeFalse
    }
}
