[CmdletBinding()]
param(
    [ValidateRange(1, 65535)][int]$Port = 8080,
    [string]$Java = '',
    [string]$Regions = '',
    [string]$WorkDir = ''
)

$ErrorActionPreference = 'Stop'
$RepoRoot = Split-Path -Parent $PSScriptRoot
$Jar = Join-Path $RepoRoot 'app\target\mshd-core-2.0.0.jar'

if (-not (Test-Path -LiteralPath $Jar -PathType Leaf)) {
    throw "未找到可执行 JAR：$Jar。请先在 app 目录运行 .\mvnw.cmd package。"
}

if ([string]::IsNullOrWhiteSpace($Regions)) {
    if ($env:MSHD_REGIONS) {
        $Regions = $env:MSHD_REGIONS
    } else {
        $FullRegions = Join-Path (Split-Path -Parent $RepoRoot) 'region_code(1).xls'
        $FallbackRegions = Join-Path $RepoRoot 'app\src\test\resources\test-regions.csv'
        if (Test-Path -LiteralPath $FullRegions -PathType Leaf) {
            $Regions = $FullRegions
        } elseif (Test-Path -LiteralPath $FallbackRegions -PathType Leaf) {
            $Regions = $FallbackRegions
            Write-Host "提示：未检测到外置全量字典 region_code(1).xls，已自动回退到仓库内置轻量演示字典：$Regions" -ForegroundColor Yellow
        } else {
            $Regions = $FullRegions
        }
    }
}
if (-not (Test-Path -LiteralPath $Regions -PathType Leaf)) {
    throw "未找到地区字典文件：$Regions。请通过 -Regions 或环境变量 MSHD_REGIONS 指定（支持课程 .xls 或 12 位编码 .csv）。"
}

if ([string]::IsNullOrWhiteSpace($Java)) {
    if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
        $Java = Join-Path $env:JAVA_HOME 'bin\java.exe'
    } else {
        $Java = 'java'
    }
}

if ([string]::IsNullOrWhiteSpace($env:MSHD_ADMIN_PASSWORD) -or [string]::IsNullOrWhiteSpace($env:MSHD_PROVIDER_KEY)) {
    throw "请先在当前进程环境设置 MSHD_ADMIN_PASSWORD（至少 12 位）和 MSHD_PROVIDER_KEY（至少 16 位），详见 .env.example。"
}

if ([string]::IsNullOrWhiteSpace($WorkDir)) {
    $WorkDir = Join-Path $RepoRoot 'app'
}
New-Item -ItemType Directory -Force -Path $WorkDir | Out-Null

Write-Host "启动 MSHD 2.0：http://127.0.0.1:$Port/"
Write-Host "使用 Java：$Java"
Write-Host "地区字典：$Regions"
Write-Host "运行目录：$WorkDir"

Push-Location -LiteralPath $WorkDir
try {
    & $Java -jar $Jar "--server.port=$Port" "--mshd.regions=$Regions"
    if ($LASTEXITCODE -ne 0) { throw "MSHD 退出，退出码 $LASTEXITCODE" }
} finally {
    Pop-Location
}
