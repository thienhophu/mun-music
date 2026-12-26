# Nối điện thoại với xe giả lập (Desktop Head Unit), và thử nút điều khiển nhạc qua adb.
#   powershell -ExecutionPolicy RemoteSigned -File scripts\car-test.ps1            mở xe giả lập, chạy tới khi đóng cửa sổ của nó
#   powershell -ExecutionPolicy RemoteSigned -File scripts\car-test.ps1 -Keys      gửi play, next, previous, pause; CÓ PHÁT RA TIẾNG
#   powershell -ExecutionPolicy RemoteSigned -File scripts\car-test.ps1 -Sessions  chỉ liệt kê app nào đang giữ nút điều khiển
# -Keys và -Sessions chạy được ở cửa sổ khác trong lúc xe giả lập đang mở. Không đổi cài đặt nào của Android Auto.
# Biến DHU chỉ tới desktop-head-unit.exe nếu nó không nằm cùng SDK với adb.
param([switch]$Keys, [switch]$Sessions)
. "$PSScriptRoot\common.ps1"
# Hai cửa sổ cùng chạy thì mỗi bên một log.
Start-Log $(if ($Keys) { 'car-test-keys' } elseif ($Sessions) { 'car-test-sessions' } else { 'car-test' })
$auto = 'com.google.android.projection.gearhead'
$port = 'tcp:5277'
$keyCodes = @{ play = 126; pause = 127; next = 87; previous = 88 }
$forwarded = $false
$dhu = $null

function Assert-Unlocked {
    $state = (Invoke-Phone 'dumpsys window | grep isKeyguardShowing; dumpsys power | grep mWakefulness=') -join "`n"
    $ok = $state -match 'mWakefulness=Awake' -and $state -match 'isKeyguardShowing=false'
    Write-Check 'phone unlocked' $ok
    if (-not $ok) { throw 'Unlock the phone and keep the screen on.' }
}

# Danh sách này có số máy, hoặc địa chỉ IP khi nối adb qua WiFi, nên không ghi vào log.
function Get-Forwards { @(& $script:Adb forward --list 2>$null | ForEach-Object { "$_" }) }

function Test-Package([string]$Name) { (Invoke-Phone "pm list packages --user 0 $Name") -contains "package:$Name" }

# Tên bài nằm trong metadata và trong câu báo lỗi. Lọc ngay trên điện thoại, nên không lên màn hình và không vào log.
function Get-MediaState {
    $lines = Invoke-Phone ("dumpsys media_session | grep -E 'Media button session is|Last MediaButtonReceiver|^ *package=|^ *active=|state=PlaybackState|queueTitle=' " +
        "| sed -E 's/, error=.*//; s/queueTitle=.*, size=/queueSize=/; s/custom actions=.*, active item/active item/'")
    $found = @()
    $owner = ''
    $receiver = ''
    foreach ($line in $lines) {
        if ($line -match 'Media button session is ([\w.]+)') { $owner = $Matches[1] }
        elseif ($line -match 'Last MediaButtonReceiver') { if ($line -match "$([regex]::Escape($App))\b") { $receiver = $App } }
        elseif ($line -match '^\s*package=([\w.]+)') { $found += [pscustomobject]@{ Package = $Matches[1]; Active = $false; State = 'none'; Item = -1; Queue = 0 } }
        elseif ($found.Count) {
            $last = $found[-1]
            if ($line -match '^\s*active=(\w+)') { $last.Active = $Matches[1] -eq 'true' }
            if ($line -match 'state=PlaybackState \{state=(?:\w+\()?(\d+)') {
                $last.State = switch ($Matches[1]) { '0' { 'none' } '1' { 'stopped' } '2' { 'paused' } '3' { 'playing' } '6' { 'buffering' } '7' { 'error' } default { "state $_" } }
            }
            if ($line -match 'active item id=(-?\d+)') { $last.Item = [int]$Matches[1] }
            if ($line -match 'queueSize=(\d+)') { $last.Queue = [int]$Matches[1] }
        }
    }
    if ($owner -eq 'null') { $owner = '' }
    [pscustomobject]@{ Owner = $owner; Receiver = $receiver; Sessions = $found; Mine = ($found | Where-Object { $_.Package -eq $App } | Select-Object -First 1) }
}

function Show-Sessions($State) {
    Write-Info "media buttons go to: $(if ($State.Owner) { $State.Owner } elseif ($State.Receiver) { "$($State.Receiver), which is asleep" } else { 'nobody' })"
    foreach ($one in $State.Sessions) { Write-Info "$($one.Package)  active=$($one.Active)  $($one.State)  queue=$($one.Queue)" }
}

# Gửi một nút rồi chờ phiên nhạc của app đổi theo. Trả trạng thái cuối cùng đọc được.
function Send-Key([string]$Key, [string]$Name, [scriptblock]$Expected) {
    Invoke-Phone "input keyevent $($keyCodes[$Key])" | Out-Null
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        $mine = (Get-MediaState).Mine
        $ok = [bool]($mine -and (& $Expected $mine))
        if (-not $ok) { Start-Sleep -Milliseconds 300 }
    } until ($ok -or $clock.Elapsed.TotalSeconds -gt 12)
    Write-Check $Name $ok $(if ($mine) { "$($mine.State), item $($mine.Item + 1) of $($mine.Queue)" } else { 'no session' })
    if (-not $ok) { throw "Mun Music did not react to '$Key'." }
    $mine
}

function Test-Keys {
    $state = Get-MediaState
    Show-Sessions $state
    # Nút đi tới app đang giữ nó. Không phải Mun Music thì không gửi, để không điều khiển nhầm app khác.
    if ($state.Sessions | Where-Object { $_.Package -ne $App -and $_.State -in 'playing', 'buffering' }) { throw 'Another app is playing. Pause it first.' }
    $asleep = -not $state.Owner -and $state.Receiver -eq $App
    if ($state.Owner -ne $App -and -not $asleep) { throw 'The media buttons do not go to Mun Music. Play and pause a song in it, then try again.' }
    if ($asleep) { $name = 'play wakes the stopped app' } else { $name = 'play' }
    $sent = $false
    try {
        $sent = $true
        $first = Send-Key play $name { param($s) $s.State -eq 'playing' -and $s.Active }
        if ($first.Queue -lt 2) { throw 'The queue needs at least 2 songs.' }
        $second = Send-Key next 'next changes the song' { param($s) $s.Item -ne $first.Item -and $s.State -eq 'playing' }
        # Vừa từ bài cuối vòng về bài đầu thì trước nó không còn bài nào.
        $wrapped = $second.Item -eq 0 -and $first.Item -eq $first.Queue - 1
        if ($wrapped) { Write-Info 'previous not checked: the queue was at its last song. Run again.' }
        else { Send-Key previous 'previous goes back' { param($s) $s.Item -eq $first.Item -and $s.State -eq 'playing' } | Out-Null }
        Send-Key pause 'pause' { param($s) $s.State -eq 'paused' } | Out-Null
        $sent = $false
    } finally {
        # Hỏng giữa chừng thì đừng để nhạc chạy. Nút pause chỉ được gửi khi nó vẫn đi tới Mun Music.
        if ($sent) {
            try { if ((Get-MediaState).Owner -eq $App) { Invoke-Phone "input keyevent $($keyCodes.pause)" | Out-Null } } catch { Write-Info 'Pause the music on the phone by hand.' }
        }
    }
}

function Write-ManualSteps {
    Write-Host ''
    Write-Host 'Phải tự bật trên điện thoại (script không đổi cài đặt nào):'
    Write-Host '  1. Cài đặt > Ứng dụng > Android Auto > Cài đặt bổ sung trong ứng dụng.'
    Write-Host '  2. Phiên bản > chạm "Phiên bản và thông tin về quyền" 10 lần > OK để bật chế độ nhà phát triển.'
    Write-Host '  3. Menu ba chấm > Cài đặt cho nhà phát triển > bật "Unknown sources" (Nguồn không xác định).'
    Write-Host '  4. Menu ba chấm > "Start head unit server" (Khởi động máy chủ của thiết bị đầu). Làm lại mỗi lần thử.'
    Write-Host '  5. Lần đầu: đồng ý các điều khoản hiện trên điện thoại. Giữ máy mở khóa.'
    Write-Host 'Màn hình xe đen thì đóng cửa sổ xe, tắt rồi bật lại bước 4, chạy lại script.'
    Write-Host ''
}

function Get-DhuPath {
    $candidates = @($env:DHU, (Join-Path (Split-Path (Split-Path $script:Adb -Parent) -Parent) 'extras\google\auto\desktop-head-unit.exe'))
    $candidates | Where-Object { $_ -and (Test-Path $_ -PathType Leaf) } | Select-Object -First 1
}

try {
    Connect-Phone
    Write-Check 'one phone connected' $true
    if ($Sessions) {
        Show-Sessions (Get-MediaState)
    } else {
        Assert-Unlocked
        $installed = Test-Package $App
        Write-Check 'Mun Music installed' $installed
        if (-not $installed) { throw 'Install Mun Music first.' }
        if ($Keys) {
            Test-Keys
        } else {
            $path = Get-DhuPath
            Write-Check 'Desktop Head Unit found' ([bool]$path) $path
            $hasAuto = Test-Package $auto
            Write-Check 'Android Auto installed' $hasAuto
            if (-not $path -or -not $hasAuto) { throw 'Something is missing, see above.' }
            if (Get-Process ([IO.Path]::GetFileNameWithoutExtension($path)) -ErrorAction SilentlyContinue) { throw 'A Desktop Head Unit is already open. Close it first.' }
            Write-ManualSteps
            if ((Get-Forwards) -match "\s$port\s") { throw "$port is already forwarded. Remove it with: & '$script:Adb' forward --remove $port" }
            $forwarded = $true
            Invoke-Adb forward --no-rebind $port $port | Out-Null
            $ready = [bool]((Get-Forwards) -match "^$([regex]::Escape($script:Device))\s+$port\s+$port")
            Write-Check 'port 5277 forwarded' $ready
            if (-not $ready) { throw 'adb could not forward the port.' }
            # Phải chạy từ thư mục của nó để thấy các file cấu hình.
            $dhu = Start-Process $path -WorkingDirectory (Split-Path $path -Parent) -PassThru
            $early = $dhu.WaitForExit(5000)
            Write-Check 'Desktop Head Unit running' (-not $early)
            if ($early) { throw 'It closed at once. Is "Start head unit server" on (step 4)?' }
            Write-Info 'Leave this window open. In another one, -Keys tests the buttons. Close the car window to finish.'
            $dhu.WaitForExit()
        }
    }
    $script:Done = $true
} catch { Write-Check 'script' $false $_ } finally {
    if ($dhu -and -not $dhu.HasExited) { $dhu.Kill() }
    if ($forwarded) {
        # Rút cáp thì adb tự bỏ chuyển tiếp; hỏi lại danh sách mới biết chắc.
        & $script:Adb -s $script:Device forward --remove $port 2>$null | Out-Null
        $left = (Get-Forwards) -match "\s$port\s"
        Write-Check 'port forward removed' (-not $left)
    }
}
Complete-Script
