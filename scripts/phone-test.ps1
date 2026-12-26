# Test trên điện thoại thật bằng bản debug, rồi cài lại bản release. Playlist và yêu thích được giữ nguyên.
#   powershell -ExecutionPolicy RemoteSigned -File scripts\phone-test.ps1 [-Speed]
# -Speed đo thêm tốc độ server, và một kết nối thuần từ máy tính tới điện thoại qua WiFi (không cần PIN, không lưu gì).
param([switch]$Speed, [int]$SavedMb = 300, [int]$DiscardedMb = 1000)
. "$PSScriptRoot\common.ps1"
Start-Log 'phone-test'
$runner = "$App.test/$App.PlainAppRunner"
$installed = $false
$sender = $null
try {
    if (-not (Invoke-Gradle ':app:assembleDebug', ':app:assembleDebugAndroidTest', ':app:assembleRelease')) { throw 'The build failed.' }
    Connect-Phone
    Assert-PhoneFree
    $free = [long]((Invoke-Phone 'df -k /data | tail -1') -split '\s+')[3] / 1024
    if ($free -lt $SavedMb + 400) { throw "Only $([int]$free) MB free on the phone." }

    $installed = $true
    Install-Apk 'debug\app-debug.apk'
    Install-Apk 'androidTest\debug\app-debug-androidTest.apk'
    $options = if ($Speed) { "-e savedMb $SavedMb -e discardedMb $DiscardedMb" }
    $output = Invoke-Phone "am instrument -w $options $runner"
    $ok = [regex]::Match(($output -join "`n"), 'OK \((\d+) tests?\)')
    Write-Check 'device tests' $ok.Success $(if ($ok.Success) { "$($ok.Groups[1].Value) run" })
    if (-not $ok.Success) { $output | Where-Object { $_ -match '^\d+\) |Error|Exception|crash' } | Select-Object -First 15 | ForEach-Object { Write-Info $_ } }

    if ($Speed) {
        $output | Where-Object { $_ -match 'speed=(.+)' } | ForEach-Object { Write-Info "debug build, $($_ -replace '.*speed=')" }
        $address = [regex]::Match(((& $Adb -s $Device shell 'ip -4 -o addr show wlan0') -join ' '), 'inet ([\d.]+)').Groups[1].Value
        if (-not $address) { throw 'The phone is not on WiFi.' }
        $result = Join-Path $env:TEMP 'mun-music-wifi.txt'
        $sender = Start-Process $Adb "-s $Device shell am instrument -w -e wifiAddress $address -e class $App.transfer.TransferOnDeviceTest#plainSocketOverWifi $runner" -NoNewWindow -PassThru -RedirectStandardOutput $result
        $block = New-Object byte[] 65536
        (New-Object Random 3).NextBytes($block)
        foreach ($round in 1..3) {
            $client = $null
            foreach ($try in 1..60) {
                $client = New-Object Net.Sockets.TcpClient
                try { $client.Connect($address, 8099); break } catch { $client.Close(); $client = $null; Start-Sleep -Milliseconds 250 }
            }
            if (-not $client) { throw 'Could not reach the phone over WiFi.' }
            try {
                $stream = $client.GetStream()
                foreach ($n in 1..[int]($DiscardedMb * 1e6 / $block.Length)) { $stream.Write($block, 0, $block.Length) }
                $client.Client.Shutdown('Send')
                [void]$stream.Read($block, 0, 1)
            } finally { $client.Close() }
        }
        $sender.WaitForExit(20000) | Out-Null
        $lines = Get-Content $result
        Remove-Item $result
        Write-Check 'plain socket over WiFi' ([bool]($lines -match '^OK \(1 test\)'))
        $lines | Where-Object { $_ -match 'speed=' } | ForEach-Object { Write-Info ($_ -replace '.*speed=') }
    }
    $script:Done = $true
} catch { Write-Check 'script' $false $_ } finally {
    if ($sender -and -not $sender.HasExited) { $sender.Kill() }
    if ($installed) {
        $clean = $false
        try {
            Invoke-Adb uninstall "$App.test" | Out-Null
            Install-Apk 'release\app-release.apk'
            $state = (@(Invoke-Phone "dumpsys package $App | grep pkgFlags; pm list packages --user 0 $App") + @(Invoke-Media query "relative_path like 'Music/MunMusic/zz-mun-instrumented-test/%'")) -join "`n"
            $clean = $state -match 'pkgFlags' -and $state -notmatch 'DEBUGGABLE|\.test\b|Row:|Error'
            Write-Check 'phone left clean' $clean 'release installed, .test removed, no test songs'
        } catch { Write-Check 'phone left clean' $false $_ }
        if (-not $clean) {
            Write-Info 'Connect the phone again, then run these two commands (they keep the playlists):'
            Write-Info "  & '$Adb' uninstall $App.test"
            Write-Info "  & '$Adb' install -r '$Root\app\build\outputs\apk\release\app-release.apk'"
            Write-Info 'and delete the folder Music/MunMusic/zz-mun-instrumented-test if it is there.'
        }
    }
}
Complete-Script
