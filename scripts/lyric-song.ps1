# Mở nhanh một bài chắc chắn có lyric, để thử lyric mà không phải lướt qua các bài không có.
#   powershell -ExecutionPolicy RemoteSigned -File scripts\lyric-song.ps1                      phát bài kế tiếp trong danh sách; CÓ PHÁT RA TIẾNG
#   powershell -ExecutionPolicy RemoteSigned -File scripts\lyric-song.ps1 -Add 'Ten bai'       ghi thêm một bài vừa thấy có lyric
# Danh sách ở build\test-logs\lyric-songs.txt, mỗi dòng một bài. Nó chứa tên nhạc của người dùng nên không được commit.
param([string]$Add)
. "$PSScriptRoot\common.ps1"
Start-Log 'lyric-song'
$list = Join-Path $Root 'build\test-logs\lyric-songs.txt'

try {
    $songs = @(if (Test-Path $list) { Get-Content $list -Encoding utf8 | Where-Object { $_.Trim() } })
    if ($Add) {
        if ($songs -notcontains $Add) { $songs += $Add }
        $songs | Out-File $list -Encoding utf8
        Write-Check 'song saved' $true "$($songs.Count) in the list"
    } else {
        if (-not $songs.Count) { throw 'The list is empty. Add a song with -Add.' }
        Connect-Phone
        # Bài vừa phát chuyển xuống cuối danh sách. Gọi adb trực tiếp để tên bài không vào log.
        $song = $songs[0]
        $quoted = "'" + $song.Replace("'", "'\''") + "'"
        $answer = & $script:Adb -s $script:Device shell "am start -a android.media.action.MEDIA_PLAY_FROM_SEARCH -n $App/.MainActivity --es query $quoted" 2>&1 | ForEach-Object { "$_" }
        $ok = -not ($answer -match 'Error')
        Write-Check 'song started' $ok "$($songs.Count) in the list"
        if ($ok) { @($songs | Select-Object -Skip 1) + $song | Out-File $list -Encoding utf8 }
    }
    $script:Done = $true
} catch { Write-Check 'script' $false $_.Exception.Message }
Complete-Script
