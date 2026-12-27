# Đưa một bản lên trang Releases của GitHub: kiểm tra, build, rồi tải file APK lên với nhãn v<version>.
#   powershell -ExecutionPolicy RemoteSigned -File scripts\release.ps1             chỉ kiểm tra và build, không đưa gì lên
#   powershell -ExecutionPolicy RemoteSigned -File scripts\release.ps1 -Publish    ĐƯA LÊN GITHUB; repo công khai thì ai cũng tải được
# Version lấy từ app\build.gradle.kts; bản sau phải tăng cả versionName lẫn versionCode. Cần gh đã đăng nhập.
param([switch]$Publish)
. "$PSScriptRoot\common.ps1"
Start-Log 'release'

# Khóa của các bản đã phát hành. APK ký bằng khóa khác thì không cài đè được lên bản đang dùng.
$Signer = '461bb64c6e4726a728202c55e7c8328b0ea99cc735b0938db0feceaf00e912c6'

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

    # Nhãn phải chỉ đúng commit đã tạo ra APK, và commit đó phải có trên GitHub.
    if (Invoke-Tool git status --porcelain) { throw 'There are uncommitted changes.' }
    $commit = Invoke-Tool git rev-parse HEAD
    Invoke-Tool git fetch --quiet origin | Out-Null
    if (-not (Invoke-Tool git branch --remotes --contains $commit)) { throw 'This commit is not on GitHub. Push it first.' }
    if (Invoke-Tool git ls-remote --tags origin "refs/tags/$tag") { throw "$tag is already released. Raise versionName and versionCode." }
    Write-Check 'version' $true "$tag (code $code), commit $($commit.Substring(0, 7))"

    & powershell -NoProfile -ExecutionPolicy RemoteSigned -File "$PSScriptRoot\check.ps1" | ForEach-Object { Write-Info $_ }
    if ($LASTEXITCODE) { throw 'check.ps1 failed.' }

    $built = "$Root\app\build\outputs\apk\release"
    $about = (Get-Content "$built\output-metadata.json" -Raw | ConvertFrom-Json).elements[0]
    if ($about.versionName -ne $version -or "$($about.versionCode)" -ne $code) { throw 'The APK has another version.' }

    $sdk = (Select-String "$Root\local.properties" -Pattern '^sdk\.dir=(.+)$').Matches[0].Groups[1].Value -replace '\\(.)', '$1'
    $tools = Get-ChildItem "$sdk\build-tools" -Directory | Sort-Object { [version]($_.Name -replace '-.*') } | Select-Object -Last 1
    if (-not $env:JAVA_HOME) { $env:JAVA_HOME = Get-ChildItem 'C:\Program Files\*\jdk-21*' -Directory | Select-Object -First 1 -ExpandProperty FullName }
    $certificate = (Invoke-Tool "$($tools.FullName)\apksigner.bat" verify --print-certs "$built\app-release.apk") -join "`n"
    $sameKey = $certificate -match "SHA-256 digest: $Signer"
    Write-Check 'signing key' $sameKey 'same as the earlier releases'
    if (-not $sameKey) { throw 'Signed with another key: phones could not update to it.' }

    $folder = "$Root\build\release"
    New-Item -ItemType Directory -Force $folder | Out-Null
    $apk = "$folder\mun-music-$version.apk"
    Copy-Item "$built\app-release.apk" $apk -Force
    $hash = (Get-FileHash $apk -Algorithm SHA256).Hash.ToLower()
    # Để đọc được stack trace của đúng bản này về sau.
    Copy-Item "$Root\app\build\outputs\mapping\release\mapping.txt" "$folder\mapping-$version.txt" -Force
    Write-Check 'apk' $true "mun-music-$version.apk, $('{0:N1} MB' -f ((Get-Item $apk).Length / 1MB))"

    if ($Publish) {
        $notes = "$folder\notes-$version.md"
        $text = "Android 10 or later. Download ``mun-music-$version.apk`` on the phone and open it to install or update. " +
            "Do not uninstall the old version first: that deletes playlists and favorites.`n`nSHA-256: ``$hash``"
        [IO.File]::WriteAllText($notes, $text)
        $url = Invoke-Tool gh release create $tag $apk --target $commit --title "Mun Music $version" --notes-file $notes --generate-notes
        Write-Check 'published' $true $url
    } else { Write-Info 'Nothing was uploaded. Add -Publish to release it.' }
    $script:Done = $true
} catch { Write-Check 'script' $false $_.Exception.Message }
Complete-Script
