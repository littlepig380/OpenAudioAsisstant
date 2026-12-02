<#
OpenAudio Assistant（柚子）一键编译 + 装机脚本
================================================
用法（在项目根目录 OpenAudioAsistant 下运行）：

  powershell -ExecutionPolicy Bypass -File .\build_install.ps1             编译 + 装机 + 启动 + 验证
  powershell -ExecutionPolicy Bypass -File .\build_install.ps1 -NoInstall 仅编译不装机
  powershell -ExecutionPolicy Bypass -File .\build_install.ps1 -Clean     clean 后全量重编再装机

自动定位（换机器也能用）：
  - Gradle ：项目内 .temp\gradle-dist → 工作区 ..\.temp\gradle-dist → PATH
  - Java   ：Android Studio 自带 JBR（Java 17+）优先——PATH 上的 JDK 8 会让 Gradle 9 崩
  - adb    ：local.properties 的 sdk.dir → PATH → %LOCALAPPDATA%\Android\Sdk

铁律：脚本绝不 force-stop；覆盖安装后自动启动 App，由 onResume 拉回驻守服务。
#>
param(
    [switch]$NoInstall,
    [switch]$Clean
)

$proj = $PSScriptRoot
Set-Location -LiteralPath $proj
[Console]::OutputEncoding = [Text.Encoding]::UTF8

function Die($msg) { Write-Host $msg -ForegroundColor Red; exit 1 }
function Ok($msg)  { Write-Host $msg -ForegroundColor Green }

Write-Host "==== OpenAudio Assistant 编译装机 ===="

# ---- 1. Gradle 定位 ----
$gradle = $null
foreach ($g in @(
    (Join-Path $proj '.temp\gradle-dist\gradle-9.9.2\bin\gradle.bat'),
    (Join-Path $proj '..\.temp\gradle-dist\gradle-9.9.2\bin\gradle.bat')
)) { if (Test-Path -LiteralPath $g) { $gradle = $g; break } }
if (-not $gradle) {
    $c = Get-Command gradle.bat -ErrorAction SilentlyContinue
    if (-not $c) { $c = Get-Command gradle -ErrorAction SilentlyContinue }
    if ($c) { $gradle = $c.Source }
}
if (-not $gradle) { Die "[X] 未找到 Gradle（项目 .temp、工作区 .temp、PATH 都没有）" }
Write-Host ("Gradle    : " + $gradle)

# ---- 2. Java 定位（JBR 优先，避开 PATH 上的 JDK 8 坑）----
$jbrCandidates = @(
    'C:\Program Files\Android\Android Studio\jbr',
    (Join-Path $env:LOCALAPPDATA 'Programs\Android Studio\jbr'),
    (Join-Path $env:LOCALAPPDATA 'Android\Android Studio\jbr')
)
$jbr = $jbrCandidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
if ($jbr) {
    $env:JAVA_HOME = $jbr
} elseif (-not $env:JAVA_HOME) {
    $c = Get-Command java -ErrorAction SilentlyContinue
    if (-not $c) { Die "[X] 未找到 Java：请安装 Android Studio，或设置 JAVA_HOME（需 Java 17+）" }
    Write-Host "[!] 没有 Android Studio JBR，沿用 PATH 上的 java（若为 JDK 8，Gradle 会崩）" -ForegroundColor Yellow
}
if ($env:JAVA_HOME) { Write-Host ("JAVA_HOME : " + $env:JAVA_HOME) }

# ---- 3. 编译 ----
$tasks = @()
if ($Clean) { $tasks += 'clean' }
$tasks += 'assembleDebug'
Write-Host ("==== [1/3] Gradle " + ($tasks -join ' ') + " ====")
& $gradle $tasks
if ($LASTEXITCODE -ne 0) { Die "[X] 编译失败（见上方 Gradle 输出）" }
$apk = Join-Path $proj 'app\build\outputs\apk\debug\app-debug.apk'
if (-not (Test-Path -LiteralPath $apk)) { Die ("[X] 编译成功但未找到 APK：" + $apk) }
Ok ("[OK] 编译成功：" + $apk + "（" + [math]::Round((Get-Item -LiteralPath $apk).Length / 1MB, 1) + " MB）")

if ($NoInstall) { Write-Host "已按 -NoInstall 仅编译，跳过装机。"; exit 0 }

# ---- 4. adb 定位 ----
$adb = $null
$lp = Join-Path $proj 'local.properties'
if (Test-Path -LiteralPath $lp) {
    foreach ($line in Get-Content -LiteralPath $lp) {
        if ($line -match '^sdk\.dir\s*=\s*(.+)$') {
            $sdkDir = $Matches[1].Trim().Replace('\:', ':').Replace('\\', '\')
            $cand = Join-Path $sdkDir 'platform-tools\adb.exe'
            if (Test-Path -LiteralPath $cand) { $adb = $cand }
        }
    }
}
if (-not $adb) { $c = Get-Command adb.exe -ErrorAction SilentlyContinue; if ($c) { $adb = $c.Source } }
if (-not $adb) {
    $cand = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
    if (Test-Path -LiteralPath $cand) { $adb = $cand }
}
if (-not $adb) { Die "[X] 未找到 adb（local.properties 的 sdk.dir、PATH、默认 SDK 路径都试过了）" }
Write-Host ("adb       : " + $adb)

# ---- 5. 设备检查 ----
# 坑：管道单结果会被 PS 降级为标量字符串，字符串[0]会取到第一个字符（曾因此
# 把 serial 取成 'G'）。必须用外层 @() 强制结果为数组，再用纯字符串操作取 serial。
$rawOut = @(& $adb devices)
$devices = @($rawOut | Where-Object { $_.TrimEnd() -like '*device' })
if ($devices.Count -eq 0) { Die "[X] 没有已授权设备：请插好手机、打开 USB 调试并授权（可用 adb devices 查看状态）" }
$line0 = $devices[0].TrimEnd()
$serial = $line0.Substring(0, $line0.LastIndexOf('device')).Trim()
Write-Host ("目标设备  : " + $serial)
if ($devices.Count -gt 1) {
    Write-Host ("[!] 检测到 " + $devices.Count + " 台设备，装到第一台，serial=" + $serial) -ForegroundColor Yellow
    $devices | ForEach-Object { Write-Host ("    " + $_) }
}
Write-Host "==== [2/3] 安装到手机 ===="
& $adb -s $serial install -r $apk
if ($LASTEXITCODE -ne 0) { Die "[X] 安装失败（常见原因：存储不足 / 签名冲突 / 设备离线）" }
Ok "[OK] 安装成功"

# ---- 6. 启动 App 恢复驻守 + 验证 KWS ----
Write-Host "==== [3/3] 启动 App 并验证驻守 ===="
& $adb -s $serial shell monkey -p com.openaudio.assistant -c android.intent.category.LAUNCHER 1 2>$null | Out-Null
Start-Sleep -Seconds 8
$hits = @((& $adb -s $serial shell "logcat -d -t 300") | Select-String -Pattern 'KWS 引擎就绪|唤醒引擎|AssistantService')
if ($hits) {
    $hits | Select-Object -First 6 | ForEach-Object { Write-Host ("    " + $_.Line) }
    Ok "[OK] 服务已驻守（KWS 就绪），喊「柚子柚子」即可唤醒对话"
} else {
    Write-Host "[!] 最近日志未见 KWS 就绪，服务可能未拉起：请手动点开一次 App（切勿 force-stop）" -ForegroundColor Yellow
}
Ok "==== 完成 ===="
