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

    It 'routes an over-the-shoulder reboot through the original SID hive' {
        $sid = 'S-1-5-21-101-202-303-9999'
        (Get-OmResumeRegistryPath -OriginalUserSid $sid) | Should -Be ("Registry::HKEY_USERS\$sid\Software\Microsoft\Windows\CurrentVersion\RunOnce")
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
