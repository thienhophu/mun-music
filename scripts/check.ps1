# Kiểm tra không cần điện thoại: test, lint và mọi bản build, không dùng mạng.
#   powershell -ExecutionPolicy RemoteSigned -File scripts\check.ps1
. "$PSScriptRoot\common.ps1"
Start-Log 'check'
try {
    $ok = Invoke-Gradle ':app:testDebugUnitTest', ':app:lintDebug', ':app:assembleDebug', ':app:assembleDebugAndroidTest', ':app:assembleRelease'
    Write-Check 'gradle' $ok

    $suites = @(Get-ChildItem "$Root\app\build\test-results\testDebugUnitTest\*.xml" -ErrorAction SilentlyContinue | ForEach-Object { ([xml](Get-Content $_ -Raw -Encoding UTF8)).testsuite })
    $sum = { param($name) ($suites | ForEach-Object { [int]$_.$name } | Measure-Object -Sum).Sum }
    $bad = (& $sum 'failures') + (& $sum 'errors')
    Write-Check 'unit tests' ($suites.Count -gt 0 -and $bad -eq 0) "$(& $sum 'tests') run, $bad failed, $(& $sum 'skipped') skipped"
    $suites | ForEach-Object { $_.testcase } | Where-Object { $_.failure } | Select-Object -First 15 |
        ForEach-Object { Write-Info "$($_.classname).$($_.name): $(@($_.failure)[0].message)" }

    $lint = "$Root\app\build\reports\lint-results-debug.xml"
    $issues = @(if (Test-Path $lint) { ([xml](Get-Content $lint -Raw -Encoding UTF8)).issues.issue })
    $errors = @($issues | Where-Object { $_.severity -in 'Error', 'Fatal' })
    Write-Check 'lint' ((Test-Path $lint) -and $errors.Count -eq 0) "$($errors.Count) errors, $($issues.Count - $errors.Count) warnings"
    $errors | Select-Object -First 10 | ForEach-Object { Write-Info "$($_.id): $(@($_.location)[0].file):$(@($_.location)[0].line)" }

    $apk = Get-Item "$Root\app\build\outputs\apk\release\app-release.apk" -ErrorAction SilentlyContinue
    Write-Check 'release apk' ([bool]$apk) $(if ($apk) { '{0:N1} MB' -f ($apk.Length / 1MB) })
    $script:Done = $true
} catch { Write-Check 'script' $false $_ }
Complete-Script
