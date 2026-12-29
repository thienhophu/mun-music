# Ra một bản mới: kiểm tra trên máy này rồi đẩy tag v<version>. GitHub thấy tag thì tự build và đưa APK lên trang Releases.
#   powershell -ExecutionPolicy RemoteSigned -File scripts\release.ps1             chỉ kiểm tra, không đẩy gì
#   powershell -ExecutionPolicy RemoteSigned -File scripts\release.ps1 -Publish    ĐẨY TAG; repo công khai thì ai cũng tải được APK
# Version lấy từ app\build.gradle.kts; bản sau phải tăng cả versionName lẫn versionCode. Cần gh đã đăng nhập.
param([switch]$Publish)
. "$PSScriptRoot\common.ps1"
Start-Log 'release'

function Invoke-Tool([string]$Name) {
    $output = & $Name @args | ForEach-Object { "$_" }
    Write-Log "> $Name $args"
    Write-Log $output
    if ($LASTEXITCODE) { throw "$Name $($args[0]) failed." }
    $output
}

try {
    Set-Location $Root
    $gradle = Get-Content 'app\build.gradle.kts' -Raw -Encoding utf8
    $version = [regex]::Match($gradle, 'versionName = "([\d.]+)"').Groups[1].Value
    $code = [regex]::Match($gradle, 'versionCode = (\d+)').Groups[1].Value
    if (-not $version -or -not $code) { throw 'No version in app\build.gradle.kts.' }
    $tag = "v$version"
    $notes = "release-notes\$version.md"
    if (-not (Test-Path $notes) -or -not (Get-Content $notes -Raw)) { throw "Write what changed in $notes. It is shown on the Releases page." }

    if (Invoke-Tool git status --porcelain) { throw 'There are uncommitted changes.' }
    $commit = Invoke-Tool git rev-parse HEAD
    Invoke-Tool git fetch --quiet --tags origin | Out-Null
    if (-not (Invoke-Tool git branch --remotes --contains $commit)) { throw 'This commit is not on GitHub. Push it first.' }
    if (Invoke-Tool git ls-remote --tags origin "refs/tags/$tag") { throw "$tag is already released. Raise versionName and versionCode." }
    $last = Invoke-Tool git tag --list 'v*' --sort=-version:refname | Select-Object -First 1
    if ($last) {
        $lastCode = [regex]::Match(((Invoke-Tool git show "${last}:app/build.gradle.kts") -join "`n"), 'versionCode = (\d+)').Groups[1].Value
        if ([int]$code -le [int]$lastCode) { throw "versionCode must be above $lastCode, the one in $last." }
    }
    # Chỗ đúng của khóa là environment "release". Khóa còn ở cấp repo thì vẫn phát hành được, nhưng nhánh nào cũng đọc được nó.
    $environments = Invoke-Tool gh api 'repos/{owner}/{repo}/environments' --jq '.environments[].name'
    if (-not ($environments -contains 'release' -and (Invoke-Tool gh secret list --env release) -match '^SIGNING_KEY\s')) {
        if (-not ((Invoke-Tool gh secret list) -match '^SIGNING_KEY\s')) { throw 'The secret SIGNING_KEY is not on GitHub yet. See knowledge\06 - Release\6.3.' }
        Write-Info 'SIGNING_KEY is still a repository secret, readable from any branch. See knowledge\06 - Release\6.3.'
    }
    Write-Check 'version' $true "$tag (code $code), commit $($commit.Substring(0, 7))"

    & powershell -NoProfile -ExecutionPolicy RemoteSigned -File "$PSScriptRoot\check.ps1" | ForEach-Object { Write-Info $_ }
    if ($LASTEXITCODE) { throw 'check.ps1 failed.' }

    if ($Publish) {
        Invoke-Tool git push --quiet origin "${commit}:refs/tags/$tag" | Out-Null
        Write-Check 'tag pushed' $true $tag
        Write-Info 'GitHub is building it now: https://github.com/thienhophu/mun-music/actions'
    } else { Write-Info 'No tag was pushed. Add -Publish to release it.' }
    $script:Done = $true
} catch { Write-Check 'script' $false $_.Exception.Message }
Complete-Script
