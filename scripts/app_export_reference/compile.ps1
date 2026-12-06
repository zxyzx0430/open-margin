<#
.SYNOPSIS
Compile the evidence harness against the real Android BillExport.kt.

.DESCRIPTION
The backend's App-format CSV export must match the Android exporter byte for
byte. This script compiles the unmodified android/.../BillExport.kt together
with scripts/app_export_reference/AppExportMain.kt, using the Kotlin compiler
jars already present in the Gradle cache. It does not download anything.

.EXAMPLE
pwsh -NoProfile -File scripts/app_export_reference/compile.ps1
#>
param(
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path,
    [string]$GradleCache = (Join-Path $env:USERPROFILE ".gradle\caches\modules-2\files-2.1"),
    [string]$OutDir = (Join-Path $RepoRoot ".tmp-appexport")
)

$ErrorActionPreference = "Stop"

$artifacts = @(
    @("org.jetbrains.kotlin", "kotlin-compiler-embeddable", "2.0.21"),
    @("org.jetbrains.kotlin", "kotlin-stdlib", "2.0.21"),
    @("org.jetbrains.kotlin", "kotlin-reflect", "1.9.23"),
    @("org.jetbrains.kotlin", "kotlin-daemon-embeddable", "2.0.21"),
    @("org.jetbrains.intellij.deps", "trove4j", "1.0.20200330"),
    @("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.10.1"),
    @("org.jetbrains", "annotations", "23.0.0")
)

$jars = foreach ($artifact in $artifacts) {
    $group, $name, $version = $artifact
    $jar = Get-ChildItem -Path (Join-Path $GradleCache $group) -Recurse -Filter "$name-$version.jar" |
        Where-Object { $_.FullName -match "\\$([regex]::Escape($version))\\" } |
        Select-Object -First 1
    if (-not $jar) { throw "Missing $name-$version.jar under $GradleCache" }
    $jar.FullName
}

$stdlib = $jars | Where-Object { $_ -match "kotlin-stdlib-2\.0\.21\.jar$" } | Select-Object -First 1
if (-not $stdlib) { throw "kotlin-stdlib-2.0.21.jar not found" }

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$compilerClasspath = $jars -join ";"
$billExport = Join-Path $RepoRoot "android\app\src\main\java\com\qingheng\app\billexport\BillExport.kt"
$harness = Join-Path $PSScriptRoot "AppExportMain.kt"

& java -cp $compilerClasspath org.jetbrains.kotlin.cli.jvm.K2JVMCompiler `
    -no-stdlib -no-reflect -jvm-target 17 `
    -classpath $stdlib -d $OutDir $billExport $harness
if ($LASTEXITCODE -ne 0) { throw "Kotlin compilation failed with exit code $LASTEXITCODE" }

Write-Output "Compiled to $OutDir"
Write-Output "Run with: java -cp `"$OutDir;$stdlib`" com.qingheng.app.billexport.AppExportMainKt <input.tsv> <output.csv>"
