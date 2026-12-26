# Đo bản đang cài trên điện thoại: khởi động, cuộn danh sách, bộ nhớ. Nên cài bản release trước (phone-test.ps1 làm việc đó).
#   powershell -ExecutionPolicy RemoteSigned -File scripts\phone-perf.ps1 [-Playback] [-ScreenOff]
# -Playback   phát hai file im lặng tự tạo, âm lượng 0, và xem audio offload. THAY hàng chờ đang có trong app.
# -ScreenOff  như -Playback, thêm một lần tắt màn hình. Điện thoại bị khóa sau đó, script không mở lại được.
param([switch]$Playback, [switch]$ScreenOff)
. "$PSScriptRoot\common.ps1"
Start-Log 'phone-perf'
$folder = '/sdcard/Music/MunMusicTest'
$songs = @{ 'MMT Offload 1' = 40; 'MMT Offload 2' = 300 }
$volume = $null
$pushed = $false

# MP3 im lặng 128 kbit/s: thẻ tên bài, rồi các khung toàn số 0. Không có dữ liệu gapless nên được phép offload.
function New-SilentMp3([string]$Path, [string]$Title, [int]$Seconds) {
    $text = [byte[]]@(0) + [Text.Encoding]::ASCII.GetBytes($Title)
    $tag = [Text.Encoding]::ASCII.GetBytes('TIT2') + [byte[]](0, 0, 0, $text.Length, 0, 0) + $text
    $file = [IO.File]::Create($Path)
    try {
        $header = [Text.Encoding]::ASCII.GetBytes('ID3') + [byte[]](3, 0, 0, 0, 0, 0, $tag.Length) + $tag
        $file.Write($header, 0, $header.Length)
        $frame = New-Object byte[] 417
        $frame[0] = 0xFF; $frame[1] = 0xFB; $frame[2] = 0x90
        foreach ($n in 1..[int]($Seconds * 44100 / 1152)) { $file.Write($frame, 0, $frame.Length) }
    } finally { $file.Close() }
}

# Trạng thái phát của Mun Music và luồng âm thanh mà nó đang dùng.
function Get-Playing {
    $session = (Invoke-Phone "dumpsys media_session | grep -A14 '$App/' | grep -E 'state=PlaybackState|description='") -join ' '
    $id = "$(Invoke-Phone "pidof $App")".Trim()
    $thread = ''
    foreach ($line in Invoke-Phone 'dumpsys media.audio_flinger') {
        if ($line -match '^Output thread.*\((\w+)\):') { $current = $Matches[1] }
        elseif ($id -and $line -match "\byes\s+$id/") { $thread = $current }
    }
    [pscustomobject]@{
        Playing = $session -match 'state=PLAYING'
        Title = [regex]::Match($session, 'description=(MMT Offload \d)').Groups[1].Value
        Thread = $thread
    }
}

try {
    Connect-Phone
    Assert-PhoneFree
    $about = (Invoke-Phone "getprop ro.product.model; getprop ro.build.version.release; dumpsys package $App | grep -E 'versionName|pkgFlags'; wm size | tail -1") -join ' '
    if ($about -notmatch 'pkgFlags') { throw 'Mun Music is not installed.' }
    $build = if ($about -match 'DEBUGGABLE') { 'DEBUG build, numbers are not representative' } else { 'release build' }
    Write-Info "$(($about -split ' versionName')[0].Trim()), $build"

    $times = @(foreach ($n in 1..6) {
        Assert-PhoneFree
        [regex]::Match(((Invoke-Phone "am force-stop $App; sleep 1; am start -W -n $App/.MainActivity; sleep 1") -join "`n"), 'TotalTime: (\d+)').Groups[1].Value
    })
    # Lần đầu còn phải đọc app từ bộ nhớ máy.
    $median = [int](($times | Select-Object -Skip 1 | Sort-Object { [int]$_ })[2])
    Write-Check 'cold start' ($median -gt 0 -and $median -lt 1000) "median $median ms (all: $($times -join ', '))"

    # Vừa mở lại thì app ở tab Songs. Điện thoại tự kiểm tra app còn ở trước trước mỗi lần vuốt.
    $size = [regex]::Match($about, '(\d+)x(\d+)')
    $x = [int]$size.Groups[1].Value / 2
    $low = [int]([int]$size.Groups[2].Value * 0.8)
    $high = [int]([int]$size.Groups[2].Value * 0.25)
    $swipes = "sleep 2; dumpsys gfxinfo $App reset > /dev/null; i=0; while [ `$i -lt 16 ]; do dumpsys window | grep mCurrentFocus | grep -q $App/ || { echo LOST; break; }; " +
        "if [ `$((i % 4)) -lt 2 ]; then input swipe $x $low $x $high 120; else input swipe $x $high $x $low 120; fi; sleep 0.6; i=`$((i+1)); done; dumpsys gfxinfo $App; dumpsys meminfo $App | grep 'TOTAL PSS'"
    $frames = (Invoke-Phone $swipes) -join "`n"
    if ($frames -match 'LOST') { throw 'Mun Music is no longer in front.' }
    $total = [int][regex]::Match($frames, 'Total frames rendered: (\d+)').Groups[1].Value
    $janky = [regex]::Match($frames, 'Janky frames: (\d+)').Groups[1].Value
    $slowest = [regex]::Match($frames, '99th percentile: (\d+)ms').Groups[1].Value
    Write-Check 'scrolling' ($total -gt 200 -and [int]$janky -le $total * 0.02) "$janky of $total frames janky, 99th percentile $slowest ms"
    Write-Info ('memory: {0:N0} MB PSS' -f ([int][regex]::Match($frames, 'TOTAL PSS:\s+(\d+)').Groups[1].Value / 1024))

    if ($Playback -or $ScreenOff) {
        Assert-PhoneFree
        if (Invoke-Phone "ls -d $folder 2>/dev/null") { throw "$folder already exists; not touching it." }
        $volume = Get-Volume
        Set-Volume 0
        $pushed = $true
        Invoke-Phone "mkdir $folder" | Out-Null
        foreach ($name in $songs.Keys) {
            $local = Join-Path $env:TEMP "$name.mp3"
            New-SilentMp3 $local $name $songs[$name]
            Invoke-Adb push -q $local "$folder/$name.mp3" | Out-Null
            Remove-Item $local
            Invoke-Phone "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file://$folder/$($name -replace ' ', '%20').mp3'" | Out-Null
        }
        Start-Sleep 3
        Assert-AppInFront
        Invoke-Phone "am start -W -a android.media.action.MEDIA_PLAY_FROM_SEARCH -n $App/.MainActivity --es query 'MMT Offload'" | Out-Null
        Start-Sleep 5
        $now = Get-Playing
        Write-Check 'playback' ($now.Playing -and $now.Title -eq 'MMT Offload 1') $now.Title
        Write-Check 'audio offload, screen on' ($now.Thread -eq 'OFFLOAD') "thread: $($now.Thread)"

        if ($ScreenOff) {
            Assert-AppInFront
            Invoke-Phone 'input keyevent 223' | Out-Null
            Start-Sleep 60
            $asleep = (Invoke-Phone 'dumpsys power | grep mWakefulness=') -notmatch 'Awake'
            $now = Get-Playing
            Write-Check 'next song with the screen off' ([bool]$asleep -and $now.Playing -and $now.Title -eq 'MMT Offload 2') $now.Title
            Write-Check 'audio offload, screen off' ($now.Thread -eq 'OFFLOAD') "thread: $($now.Thread)"
        }
    }
    $script:Done = $true
} catch { Write-Check 'script' $false $_ } finally {
    if ($pushed) {
        try {
            if ((Get-Playing).Playing) { Invoke-Phone 'cmd media_session dispatch pause' | Out-Null }
            foreach ($name in $songs.Keys) {
                Invoke-Media delete "relative_path='Music/MunMusicTest/' and _display_name='$name.mp3'" | Out-Null
                Invoke-Phone "rm -f '$folder/$name.mp3'" | Out-Null
            }
            $left = @(Invoke-Phone "rmdir $folder; ls -d $folder 2>/dev/null") + @(Invoke-Media query "relative_path='Music/MunMusicTest/'") | Where-Object { $_ }
            Write-Check 'test files removed' (-not $left)
        } catch { $left = $_; Write-Check 'test files removed' $false $_ }
        if ($left) { Write-Info 'Remove by hand on the phone: the folder Music/MunMusicTest' }
    }
    if ($null -ne $volume) {
        try { Set-Volume $volume; Write-Info "media volume back to $volume" } catch {
            Write-Check 'restore volume' $false $_
            Write-Info "Restore by hand: adb shell cmd audio set-volume 3 $volume"
        }
    }
}
Complete-Script
