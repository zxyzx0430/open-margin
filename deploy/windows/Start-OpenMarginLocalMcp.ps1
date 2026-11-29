# Local read-only MCP for stdio-capable desktop AI clients.
# No stdout log messages: stdout is reserved for JSON-RPC protocol frames.
$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
Set-Location $root
. (Join-Path $PSScriptRoot 'setup/lib/DockerTarget.ps1')
$dockerTarget = @(Get-OmLocalDockerArguments)

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
  [Console]::Error.WriteLine("Open Margin local MCP: Docker Desktop is required.")
  exit 1
}

$dockerPath = (Get-Command docker).Source
if (-not (Test-OmDockerProjectOwner -DockerPath $dockerPath -ProjectName 'personal-finance-system' -AppRoot $root)) {
  [Console]::Error.WriteLine('Open Margin local MCP: the local project does not belong to this installation.')
  exit 1
}
# No TTY: preserve the stdio wire protocol end to end.
& docker @dockerTarget compose -p personal-finance-system --project-directory $root -f (Join-Path $root 'compose.yaml') exec -T finance-api python /app/mcp_stdio.py
$code = $LASTEXITCODE
if ($code -ne 0) {
  [Console]::Error.WriteLine("Open Margin local MCP stopped (code $code). Check Docker Desktop.")
}
exit $code
