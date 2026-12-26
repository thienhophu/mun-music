# Phần dùng chung của các script; không chạy riêng.
# Mọi lệnh tới điện thoại chỉ chạm com.munmusic.app và gói .test. Không có lệnh nào gỡ app hay xóa dữ liệu của app.

$App = 'com.munmusic.app'
$Root = Split-Path $PSScriptRoot -Parent
$script:Failed = 0
$script:Done = $false

function Start-Log([string]$Name) {
    # Thư mục build/ không được commit.
    $folder = Join-Path $Root 'build\test-logs'
    New-Item -ItemType Directory -Force $folder | Out-Null
    $script:Log = Join-Path $folder "$Name.log"
    "$Name $(Get-Date -Format s)" | Out-File $script:Log -Encoding utf8
}

function Write-Log($Text) { $Text | Out-File $script:Log -Append -Encoding utf8 }

function Write-Check([string]$Name, [bool]$Ok, [string]$Detail = '') {
    if (-not $Ok) { $script:Failed++ }
    $line = '{0}  {1}  {2}' -f $(if ($Ok) { 'PASS' } else { 'FAIL' }), $Name, $Detail
    Write-Log $line
    Write-Host $line
}

function Write-Info([string]$Text) { Write-Log $Text; Write-Host "      $Text" }

function Complete-Script {
    Write-Host "Log: $script:Log"
    if ($script:Failed -or -not $script:Done) { Write-Host 'RESULT: FAIL'; exit 1 }
    Write-Host 'RESULT: PASS'
    exit 0
}

function Invoke-Gradle([string[]]$Tasks) {
    $java = @($env:JAVA_HOME) + @(Get-ChildItem 'C:\Program Files\*\jdk-21*' -Directory -ErrorAction SilentlyContinue | ForEach-Object FullName) |
        Where-Object { $_ -and (Test-Path (Join-Path $_ 'bin\java.exe')) } | Select-Object -First 1
    if (-not $java) { throw 'JDK 21 not found. Set JAVA_HOME.' }
    $old = $env:JAVA_HOME
    $env:JAVA_HOME = $java
    try {
        $output = & (Join-Path $Root 'gradlew.bat') -p $Root --offline --continue --console=plain @Tasks 2>&1 | ForEach-Object { "$_" }
        $ok = $LASTEXITCODE -eq 0
    } finally { $env:JAVA_HOME = $old }
    Write-Log $output
    if (-not $ok) {
        $output | Where-Object { $_ -match '^e: |FAILED|What went wrong|^> .*(fail|error|Could not)' } | Select-Object -First 25 | ForEach-Object { Write-Host "      $_" }
    }
    $ok
}

function Connect-Phone {
    $candidates = @($env:ADB, "$env:ANDROID_HOME\platform-tools\adb.exe", "$env:ANDROID_SDK_ROOT\platform-tools\adb.exe")
    $properties = Join-Path $Root 'local.properties'
    if (Test-Path $properties) {
        $sdk = Select-String $properties -Pattern '^sdk\.dir=(.+)$' | Select-Object -First 1
        if ($sdk) { $candidates += ($sdk.Matches[0].Groups[1].Value -replace '\\(.)', '$1') + '\platform-tools\adb.exe' }
    }
    $candidates += (Get-Command adb.exe -ErrorAction SilentlyContinue).Source
    $script:Adb = $candidates | Where-Object { $_ -and (Test-Path $_ -PathType Leaf) } | Select-Object -First 1
    if (-not $script:Adb) { throw 'adb.exe not found. Set the ADB environment variable.' }
    $line = & $script:Adb devices | Where-Object { $_ -match '\tdevice$' } | Select-Object -First 1
    if (-not $line) { throw 'No phone connected (or USB debugging is not allowed yet).' }
    $script:Device = ($line -split '\t')[0]
}

# Trong lệnh chỉ dùng nháy đơn: PowerShell 5.1 làm mất nháy kép khi gọi chương trình ngoài.
function Invoke-Adb {
    $output = & $script:Adb -s $script:Device @args | ForEach-Object { "$_" }
    Write-Log "> adb $args"
    Write-Log $output
    $output
}

function Invoke-Phone([string]$Command) { Invoke-Adb shell $Command }

# Truy vấn MediaStore. Điều kiện có nháy đơn nên phải bọc lại cho shell của điện thoại.
function Invoke-Media([string]$Verb, [string]$Where) {
    $quoted = "'" + ($Where -replace "'", "'\''") + "'"
    $columns = if ($Verb -eq 'query') { '--projection _id' }
    Invoke-Phone "content $Verb --uri content://media/external/audio/media $columns --where $quoted" | Where-Object { $_ -match '^Row:|Exception|Error' }
}

function Install-Apk([string]$Path) {
    # Chỉ cài đè. Khác khóa thì lỗi và dừng ở đây, không bao giờ gỡ để cài lại.
    $output = Invoke-Adb install -r (Join-Path $Root "app\build\outputs\apk\$Path")
    if (-not ($output -match '^Success')) { throw "Could not install $Path`: $($output | Select-Object -Last 1)" }
}

# Chỉ bắt đầu khi không ai đang dùng điện thoại: mở khóa, đang ở màn hình chính hoặc Mun Music, không có gì đang phát.
function Assert-PhoneFree {
    $state = (Invoke-Phone ("dumpsys window | grep -E 'mCurrentFocus|isKeyguardShowing'; dumpsys power | grep mWakefulness=; " +
        "echo home=`$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1); " +
        "echo playing=`$(dumpsys audio | grep -c state:started)")) -join "`n"
    if ($state -notmatch 'mWakefulness=Awake' -or $state -notmatch 'isKeyguardShowing=false') { throw 'The phone is asleep or locked. Unlock it and leave it on the home screen.' }
    if ($state -notmatch 'playing=0') { throw 'Something is playing on the phone.' }
    $launcher = [regex]::Match($state, 'home=([\w.]+)/').Groups[1].Value
    $front = [regex]::Match($state, 'mCurrentFocus=.* ([\w.]+)/').Groups[1].Value
    if ($front -ne $App -and $front -ne $launcher) { throw 'Another app is in front.' }
}

function Assert-AppInFront {
    if (-not ((Invoke-Phone 'dumpsys window | grep mCurrentFocus') -match "$([regex]::Escape($App))/")) { throw 'Mun Music is no longer in front.' }
}

function Get-Volume {
    $match = [regex]::Match(((Invoke-Phone 'cmd audio get-stream-volume 3') -join "`n"), '->\s*(\d+)|volume is (\d+)')
    if (-not $match.Success) { throw 'Could not read the media volume.' }
    [int]($match.Groups[1].Value + $match.Groups[2].Value)
}

function Set-Volume([int]$Level) {
    Invoke-Phone "cmd audio set-volume 3 $Level" | Out-Null
    if ((Get-Volume) -ne $Level) { throw "The media volume is not $Level." }
}
