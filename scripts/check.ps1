# Kiểm tra không cần điện thoại: test, lint và mọi bản build, không dùng mạng.
#   powershell -ExecutionPolicy RemoteSigned -File scripts\check.ps1
. "$PSScriptRoot\common.ps1"
Start-Log 'check'
$start = Get-Date
try {
    $ok = Invoke-Gradle ':app:testDebugUnitTest', ':app:lintDebug', ':app:assembleDebug', ':app:assembleDebugAndroidTest', ':app:assembleRelease'
    Write-Check 'gradle' $ok

    # Build hỏng thì file của lần chạy trước còn nằm lại; chỉ tính file vừa được ghi.
    $isCurrent = { $ok -or $_.LastWriteTime -ge $start }
    $suites = @(Get-ChildItem "$Root\app\build\test-results\testDebugUnitTest\*.xml" -ErrorAction SilentlyContinue | Where-Object $isCurrent | ForEach-Object { ([xml](Get-Content $_.FullName -Raw -Encoding UTF8)).testsuite })
    $sum = { param($name) ($suites | ForEach-Object { [int]$_.$name } | Measure-Object -Sum).Sum }
    $bad = (& $sum 'failures') + (& $sum 'errors')
    Write-Check 'unit tests' ($suites.Count -gt 0 -and $bad -eq 0) "$(& $sum 'tests') run, $bad failed, $(& $sum 'skipped') skipped"
    $suites | ForEach-Object { $_.testcase } | Where-Object { $_.failure } | Select-Object -First 15 |
        ForEach-Object { Write-Info "$($_.classname).$($_.name): $(@($_.failure)[0].message)" }

    $lint = Get-Item "$Root\app\build\reports\lint-results-debug.xml" -ErrorAction SilentlyContinue | Where-Object $isCurrent
    $issues = @(if ($lint) { ([xml](Get-Content $lint.FullName -Raw -Encoding UTF8)).issues.issue })
    $errors = @($issues | Where-Object { $_.severity -in 'Error', 'Fatal' })
    Write-Check 'lint' ($lint -and $errors.Count -eq 0) $(if ($lint) { "$($errors.Count) errors, $($issues.Count - $errors.Count) warnings" } else { 'no result from this run' })
    $errors | Select-Object -First 10 | ForEach-Object { Write-Info "$($_.id): $(@($_.location)[0].file):$(@($_.location)[0].line)" }

    $apk = Get-Item "$Root\app\build\outputs\apk\release\app-release.apk" -ErrorAction SilentlyContinue | Where-Object $isCurrent
    Write-Check 'release apk' ([bool]$apk) $(if ($apk) { '{0:N1} MB' -f ($apk.Length / 1MB) } else { 'no result from this run' })
    $script:Done = $true
} catch { Write-Check 'script' $false $_ }
Complete-Script
