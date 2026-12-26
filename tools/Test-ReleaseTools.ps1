#Requires -Version 7.0
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$verifyScript = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot 'Verify-Release.ps1')).ProviderPath
$publishScript = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot 'Publish-Release.ps1')).ProviderPath
$pwshExe = (Get-Process -Id $PID).Path
if ([string]::IsNullOrWhiteSpace($pwshExe)) {
    $pwshExe = 'pwsh'
}

$tempRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("hikari-release-tools-test-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot -Force | Out-Null

$passedCount = 0
$failedCount = 0

function Invoke-ScriptSubprocess {
    param(
        [Parameter(Mandatory = $true)]
        [string]$ScriptPath,

        [string[]]$Arguments = @()
    )

    $stderrFile = Join-Path $tempRoot ("sub-err-" + [guid]::NewGuid().ToString('N') + '.tmp')
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $runArgs = @('-NoProfile', '-NonInteractive', '-File', $ScriptPath) + @($Arguments)
        $stdoutRaw = & $pwshExe @runArgs 2>$stderrFile
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevPref
    }

    $stderrText = ''
    if (Test-Path -LiteralPath $stderrFile -PathType Leaf) {
        try {
            $stderrText = [System.IO.File]::ReadAllText($stderrFile, [System.Text.Encoding]::UTF8).Trim()
        } finally {
            Remove-Item -LiteralPath $stderrFile -Force -ErrorAction SilentlyContinue
        }
    }

    $stdoutLines = @(
        foreach ($entry in @($stdoutRaw)) {
            if ($null -ne $entry) { [string]$entry }
        }
    )

    return [pscustomobject]@{
        ExitCode = $exitCode
        Stdout   = ($stdoutLines -join "`n")
        Stderr   = $stderrText
    }
}

function Write-Utf8NoBom {
    param([string]$Path, [string]$Content)
    [System.IO.File]::WriteAllText($Path, ($Content -replace "`r`n", "`n"), [System.Text.UTF8Encoding]::new($false))
}

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) {
        throw "Assertion failed: $Message"
    }
}

function Assert-Equal {
    param($Expected, $Actual, [string]$Message)
    if ($Expected -cne $Actual) {
        throw "Assertion failed ($Message): expected '$Expected', got '$Actual'"
    }
}

function Run-TestCase {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Name,

        [Parameter(Mandatory = $true)]
        [scriptblock]$Body
    )

    try {
        & $Body
        $script:passedCount++
        Write-Output "[PASS] $Name"
    } catch {
        $script:failedCount++
        Write-Output "[FAIL] $Name :: $($_.Exception.Message)"
    }
}

try {
    $mocksDir = Join-Path $tempRoot 'mocks'
    $fakeRepo = Join-Path $tempRoot 'fake-repo'
    New-Item -ItemType Directory -Path $mocksDir, (Join-Path $fakeRepo 'app') -Force | Out-Null

    Write-Utf8NoBom -Path (Join-Path $fakeRepo 'app\build.gradle.kts') -Content @"
android {
    defaultConfig {
        applicationId = "cafe.miafetta.hikari"
        versionCode = 9
        versionName = "2.1.0"
    }
}
"@

    $stateFile = Join-Path $tempRoot 'mock-state.json'
    $ghLogFile = Join-Path $tempRoot 'gh-calls.log'
    $gitLogFile = Join-Path $tempRoot 'git-calls.log'

    $trustedCertSha = 'a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90'
    $wrongCertSha   = 'ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff'
    $buildSha       = '0123456789abcdef0123456789abcdef01234567'
    $annotatedTagObjectSha = 'fedcba9876543210fedcba9876543210fedcba98'
    $testVersion    = '2.1.0'
    $testVersionCode = 9

    function New-MockApk([string]$Path, [string]$Revision) {
        $archive = [System.IO.Compression.ZipFile]::Open($Path, [System.IO.Compression.ZipArchiveMode]::Create)
        try {
            $stream = $archive.CreateEntry('assets/hikari-build-sha.txt').Open()
            try {
                $bytes = [System.Text.Encoding]::ASCII.GetBytes($Revision)
                $stream.Write($bytes, 0, $bytes.Length)
            } finally {
                $stream.Dispose()
            }
        } finally {
            $archive.Dispose()
        }
    }

    $apkDir = Join-Path $tempRoot 'apks'
    New-Item -ItemType Directory -Path $apkDir -Force | Out-Null
    $candidateApk = Join-Path $apkDir 'app-release.apk'
    New-MockApk $candidateApk $buildSha
    $candidateSha = (Get-FileHash -Algorithm SHA256 -LiteralPath $candidateApk).Hash.ToLowerInvariant()
    $candidateSize = [long](Get-Item -LiteralPath $candidateApk).Length

    # Ensure APK timestamp is strictly newer than mocked HEAD timestamp
    $headTimestamp = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds() - 120
    (Get-Item -LiteralPath $candidateApk).LastWriteTimeUtc = [DateTime]::UtcNow

    # Mock tools (.ps1 scripts invoked via Invoke-ExternalTool / Invoke-ExternalCommand)
    $mockAapt2 = Join-Path $mocksDir 'mock-aapt2.ps1'
    Write-Utf8NoBom -Path $mockAapt2 -Content @"
`$state = Get-Content -LiteralPath '$stateFile' -Raw | ConvertFrom-Json
if (`$state.aapt2ExitCode -ne 0) {
    [Console]::Error.WriteLine('mock aapt2 failure')
    exit [int]`$state.aapt2ExitCode
}
Write-Output ("package: name='{0}' versionCode='{1}' versionName='{2}'" -f `$state.apkAppId, `$state.apkVersionCode, `$state.apkVersionName)
if (`$state.apkDebuggable) {
    Write-Output 'application-debuggable'
}
exit 0
"@

    $mockZipalign = Join-Path $mocksDir 'mock-zipalign.ps1'
    Write-Utf8NoBom -Path $mockZipalign -Content @"
`$state = Get-Content -LiteralPath '$stateFile' -Raw | ConvertFrom-Json
if (`$state.zipalignExitCode -ne 0) {
    [Console]::Error.WriteLine('Verification FAILED')
    exit [int]`$state.zipalignExitCode
}
Write-Output 'Verification succesful'
exit 0
"@

    $mockApksigner = Join-Path $mocksDir 'mock-apksigner.ps1'
    Write-Utf8NoBom -Path $mockApksigner -Content @"
`$state = Get-Content -LiteralPath '$stateFile' -Raw | ConvertFrom-Json
if (`$state.apksignerExitCode -ne 0) {
    [Console]::Error.WriteLine('DOES NOT VERIFY')
    exit [int]`$state.apksignerExitCode
}
Write-Output 'Verifies'
Write-Output ("Signer #1 certificate SHA-256 digest: {0}" -f `$state.apkCertSha256)
exit 0
"@

    $mockGit = Join-Path $mocksDir 'mock-git.ps1'
    Write-Utf8NoBom -Path $mockGit -Content @"
`$rawArgs = @(`$args)
Add-Content -LiteralPath '$gitLogFile' -Value (`$rawArgs -join ' | ')
`$state = Get-Content -LiteralPath '$stateFile' -Raw | ConvertFrom-Json

`$idx = 0
if (`$rawArgs.Count -ge 2 -and `$rawArgs[0] -eq '-C') {
    `$idx = 2
}
`$cmd = if (`$idx -lt `$rawArgs.Count) { `$rawArgs[`$idx] } else { '' }
if (`$cmd -in @('push', 'commit', 'reset', 'checkout', 'switch')) {
    [Console]::Error.WriteLine("FORBIDDEN GIT WRITE COMMAND: `$cmd")
    exit 99
}

switch (`$cmd) {
    'remote' {
        Write-Output `$state.originUrl
        exit 0
    }
    'rev-parse' {
        Write-Output `$state.headSha
        exit 0
    }
    'show' {
        Write-Output ([string]`$state.headTimestamp)
        exit 0
    }
    'status' {
        if (-not [string]::IsNullOrWhiteSpace(`$state.gitStatus)) {
            Write-Output `$state.gitStatus
        }
        exit 0
    }
    'tag' {
        if (`$rawArgs -contains '--list') {
            foreach (`$t in @(`$state.localTags)) {
                Write-Output `$t
            }
            exit 0
        }
        [Console]::Error.WriteLine('FORBIDDEN GIT TAG WRITE')
        exit 99
    }
    'log' {
        foreach (`$line in @(`$state.gitLogLines)) {
            Write-Output `$line
        }
        exit 0
    }
    'ls-remote' {
        foreach (`$line in @(`$state.remoteTagLines)) {
            Write-Output `$line
        }
        exit 0
    }
    default {
        [Console]::Error.WriteLine("Unexpected mock git subcommand: `$cmd")
        exit 1
    }
}
"@

    $mockGh = Join-Path $mocksDir 'mock-gh.ps1'
    Write-Utf8NoBom -Path $mockGh -Content @"
`$rawArgs = @(`$args)
Add-Content -LiteralPath '$ghLogFile' -Value (`$rawArgs -join ' | ')
`$state = Get-Content -LiteralPath '$stateFile' -Raw | ConvertFrom-Json

if (`$state.ghForceFailExitCode -ne 0) {
    [Console]::Error.WriteLine('mock gh failure')
    exit [int]`$state.ghForceFailExitCode
}

if (`$rawArgs.Count -ge 2 -and `$rawArgs[0] -eq 'api') {
    `$endpoint = `$rawArgs[1]
    if (`$endpoint -like 'repos/*/releases?per_page=*') {
        if (`$rawArgs -notcontains '--paginate' -or `$rawArgs -notcontains '--slurp') { exit 2 }
        `$pages = [System.Collections.Generic.List[object]]::new()
        `$items = @(`$state.releases)
        for (`$offset = 0; `$offset -lt [Math]::Max(1, `$items.Count); `$offset += 100) {
            `$pages.Add(@(`$items | Select-Object -Skip `$offset -First 100))
        }
        Write-Output (ConvertTo-Json -InputObject `$pages -Depth 10)
        exit 0
    }
    if (`$endpoint -like 'repos/*/releases/latest') {
        `$latest = @(`$state.releases | Where-Object { -not `$_.draft -and `$_.isLatest }) | Select-Object -First 1
        if (`$null -eq `$latest) {
            [Console]::Error.WriteLine('HTTP 404 Not Found')
            exit 1
        }
        Write-Output (ConvertTo-Json -InputObject `$latest -Depth 10)
        exit 0
    }
    if (`$endpoint -match 'repos/.+/releases/(\d+)$') {
        `$targetId = `$Matches[1]
        `$found = @(`$state.releases | Where-Object { [string]`$_.id -eq `$targetId }) | Select-Object -First 1
        if (`$null -eq `$found) {
            [Console]::Error.WriteLine('HTTP 404 Not Found')
            exit 1
        }
        if (`$rawArgs -contains 'PATCH') {
            if (-not `$found.draft -or `$rawArgs -notcontains 'draft=false' -or `$rawArgs -notcontains 'make_latest=true') {
                exit 3
            }
            foreach (`$r in @(`$state.releases)) {
                `$r.isLatest = ([string]`$r.id -eq `$targetId)
            }
            `$found.draft = `$false
            [System.IO.File]::WriteAllText('$stateFile', (`$state | ConvertTo-Json -Depth 10))
            if (`$state.interruptAfterPatch) { exit 4 }
        }
        Write-Output (ConvertTo-Json -InputObject `$found -Depth 10)
        exit 0
    }
    [Console]::Error.WriteLine("Unexpected gh api endpoint: `$endpoint")
    exit 1
}

if (`$rawArgs.Count -ge 2 -and `$rawArgs[0] -eq 'release' -and `$rawArgs[1] -eq 'create') {
    `$tag = `$rawArgs[2]
    `$assetFiles = @()
    `$i = 3
    while (`$i -lt `$rawArgs.Count -and (-not `$rawArgs[`$i].StartsWith('--'))) {
        `$assetFiles += `$rawArgs[`$i]
        `$i++
    }
    `$assets = @()
    foreach (`$af in `$assetFiles) {
        if (-not (Test-Path -LiteralPath `$af -PathType Leaf)) {
            [Console]::Error.WriteLine("Missing upload file: `$af")
            exit 1
        }
        `$fi = Get-Item -LiteralPath `$af
        `$sha = (Get-FileHash -Algorithm SHA256 -LiteralPath `$af).Hash.ToLowerInvariant()
        `$assetObj = [ordered]@{
            name = `$fi.Name
            size = [long]`$fi.Length
            sourcePath = `$fi.FullName
        }
        if (-not `$state.omitServerDigests) {
            `$assetObj['digest'] = "sha256:`$sha"
        }
        `$assets += [pscustomobject]`$assetObj
    }
    `$newId = [int]`$state.nextReleaseId
    `$state.nextReleaseId = `$newId + 1
    `$newRel = [pscustomobject]@{
        id       = `$newId
        tag_name = `$tag
        draft    = (`$rawArgs -contains '--draft')
        isLatest = `$false
        html_url = "https://github.com/Miafetta/hikari-android/releases/tag/`$tag"
        assets   = `$assets
    }
    `$state.releases = @(`$state.releases) + @(`$newRel)
    [System.IO.File]::WriteAllText('$stateFile', (`$state | ConvertTo-Json -Depth 10), [System.Text.UTF8Encoding]::new(`$false))
    Write-Output `$newRel.html_url
    exit 0
}

if (`$rawArgs.Count -ge 2 -and `$rawArgs[0] -eq 'release' -and `$rawArgs[1] -eq 'download') {
    `$tag = `$rawArgs[2]
    `$pattern = ''
    `$dir = ''
    for (`$i = 3; `$i -lt `$rawArgs.Count; `$i++) {
        if (`$rawArgs[`$i] -eq '--pattern' -and (`$i + 1) -lt `$rawArgs.Count) { `$pattern = `$rawArgs[`$i + 1] }
        if (`$rawArgs[`$i] -eq '--dir' -and (`$i + 1) -lt `$rawArgs.Count) { `$dir = `$rawArgs[`$i + 1] }
    }
    `$rel = @(`$state.releases | Where-Object { [string]`$_.tag_name -eq `$tag }) | Select-Object -First 1
    if (`$null -eq `$rel) {
        [Console]::Error.WriteLine("Release not found for download: `$tag")
        exit 1
    }
    `$asset = @(`$rel.assets | Where-Object { [string]`$_.name -eq `$pattern }) | Select-Object -First 1
    if (`$null -eq `$asset) {
        [Console]::Error.WriteLine("Asset not found for download: `$pattern")
        exit 1
    }
    Copy-Item -LiteralPath `$asset.sourcePath -Destination (Join-Path `$dir `$asset.name) -Force
    exit 0
}

[Console]::Error.WriteLine("Unexpected gh command: `$(`$rawArgs -join ' ')")
exit 1
"@

    function Reset-MockState {
        param([hashtable]$Overrides = @{})

        Remove-Item -LiteralPath $ghLogFile, $gitLogFile -Force -ErrorAction SilentlyContinue
        $base = [ordered]@{
            apkAppId            = 'cafe.miafetta.hikari'
            apkVersionCode      = $testVersionCode
            apkVersionName      = $testVersion
            apkDebuggable       = $false
            apkCertSha256       = $trustedCertSha
            aapt2ExitCode       = 0
            zipalignExitCode    = 0
            apksignerExitCode   = 0
            originUrl           = 'https://github.com/Miafetta/hikari-android.git'
            headSha             = $buildSha
            headTimestamp       = $headTimestamp
            gitStatus           = ''
            localTags           = @('v2.0.2')
            gitLogLines         = @(
                '1111111 Fix foreground filter null handling',
                '2222222 Protect upload token with Android Keystore'
            )
            remoteTagLines      = @(
                "$annotatedTagObjectSha`trefs/tags/v$testVersion",
                "$buildSha`trefs/tags/v$testVersion^{}"
            )
            ghForceFailExitCode = 0
            omitServerDigests   = $false
            interruptAfterPatch = $false
            nextReleaseId       = 5001
            releases            = @()
        }
        foreach ($k in $Overrides.Keys) {
            $base[$k] = $Overrides[$k]
        }
        Write-Utf8NoBom -Path $stateFile -Content ($base | ConvertTo-Json -Depth 10)
    }

    function Get-BaseVerifyArgs {
        return @(
            '-ApkPath', $candidateApk,
            '-ExpectedVersion', $testVersion,
            '-ExpectedVersionCode', [string]$testVersionCode,
            '-ExpectedAppId', 'cafe.miafetta.hikari',
            '-TrustedCertSha256', $trustedCertSha,
            '-BuildSha', $buildSha,
            '-Aapt2Path', $mockAapt2,
            '-ZipalignPath', $mockZipalign,
            '-ApksignerPath', $mockApksigner
        )
    }

    function Get-BasePublishArgs {
        param([string]$OutDir)
        return @(
            '-Version', $testVersion,
            '-ApkPath', $candidateApk,
            '-ExpectedVersionCode', [string]$testVersionCode,
            '-TrustedCertSha256', $trustedCertSha,
            '-RepoRoot', $fakeRepo,
            '-OutputRoot', $OutDir,
            '-GitPath', $mockGit,
            '-GhPath', $mockGh,
            '-VerifyScriptPath', $verifyScript,
            '-Aapt2Path', $mockAapt2,
            '-ZipalignPath', $mockZipalign,
            '-ApksignerPath', $mockApksigner
        )
    }

    # Test 1: Verify-Release succeeds on valid candidate + 3 byte-identical aliases
    Run-TestCase '1. Verify-Release succeeds with distinct APK/Cert/Build SHAs and 3 valid aliases' {
        Reset-MockState
        $aliasDir = Join-Path $tempRoot 't1-aliases'
        New-Item -ItemType Directory -Path $aliasDir -Force | Out-Null
        $a1 = Join-Path $aliasDir "hikari-android-v$testVersion.apk"
        $a2 = Join-Path $aliasDir 'app-release.apk'
        $a3 = Join-Path $aliasDir 'Hikari.apk'
        Copy-Item -LiteralPath $candidateApk -Destination $a1 -Force
        Copy-Item -LiteralPath $candidateApk -Destination $a2 -Force
        Copy-Item -LiteralPath $candidateApk -Destination $a3 -Force
        $listFile = Join-Path $aliasDir 'aliases.txt'
        Write-Utf8NoBom -Path $listFile -Content (@($a1, $a2, $a3) -join "`n")

        $res = Invoke-ScriptSubprocess -ScriptPath $verifyScript -Arguments ((Get-BaseVerifyArgs) + @('-AliasListFile', $listFile, '-AsJson'))
        Assert-Equal 0 $res.ExitCode "Verify-Release failed: $($res.Stderr)"
        $json = $res.Stdout | ConvertFrom-Json
        Assert-Equal $candidateSha ([string]$json.ApkSha256) 'ApkSha256'
        Assert-Equal $trustedCertSha ([string]$json.SigningCertSha256) 'SigningCertSha256'
        Assert-Equal $buildSha ([string]$json.BuildSha) 'BuildSha'
        Assert-True ($json.ApkSha256 -cne $json.SigningCertSha256) 'APK SHA-256 must be distinct from SigningCertSha256'
        Assert-Equal 3 (@($json.VerifiedAliases).Count) 'VerifiedAliases count'
    }

    # Test 2: Verify-Release fails on wrong TrustedCertSha256
    Run-TestCase '2. Verify-Release fails non-zero on wrong TrustedCertSha256' {
        Reset-MockState -Overrides @{ apkCertSha256 = $wrongCertSha }
        $res = Invoke-ScriptSubprocess -ScriptPath $verifyScript -Arguments (Get-BaseVerifyArgs)
        Assert-True ($res.ExitCode -ne 0) 'Expected failure on wrong cert SHA-256'
    }

    # Test 3: Verify-Release fails on versionName/versionCode/appId mismatch and debuggable flag
    Run-TestCase '3. Verify-Release fails on versionName, versionCode, appId mismatch and debuggable' {
        foreach ($badCase in @(
            @{ apkVersionName = '2.0.9' },
            @{ apkVersionCode = 8 },
            @{ apkAppId = 'com.example.wrong' },
            @{ apkDebuggable = $true }
        )) {
            Reset-MockState -Overrides $badCase
            $res = Invoke-ScriptSubprocess -ScriptPath $verifyScript -Arguments (Get-BaseVerifyArgs)
            Assert-True ($res.ExitCode -ne 0) "Expected non-zero exit for bad metadata case: $($badCase | ConvertTo-Json -Compress)"
        }
    }

    # Test 4: Verify-Release fails when apksigner, zipalign, or aapt2 returns non-zero
    Run-TestCase '4. Verify-Release fails when apksigner, zipalign, or aapt2 exits non-zero' {
        foreach ($badTool in @(
            @{ apksignerExitCode = 1 },
            @{ zipalignExitCode = 1 },
            @{ aapt2ExitCode = 1 }
        )) {
            Reset-MockState -Overrides $badTool
            $res = Invoke-ScriptSubprocess -ScriptPath $verifyScript -Arguments (Get-BaseVerifyArgs)
            Assert-True ($res.ExitCode -ne 0) "Expected failure when tool exits non-zero: $($badTool | ConvertTo-Json -Compress)"
        }
    }

    # Test 5: Verify-Release fails on missing alias, non-whitelisted alias, or tampered alias
    Run-TestCase '5. Verify-Release fails on missing, non-whitelisted, or tampered alias' {
        Reset-MockState
        $aliasDir = Join-Path $tempRoot 't5-aliases'
        New-Item -ItemType Directory -Path $aliasDir -Force | Out-Null

        # Missing alias
        $missingPath = Join-Path $aliasDir 'Hikari.apk'
        $resMissing = Invoke-ScriptSubprocess -ScriptPath $verifyScript -Arguments ((Get-BaseVerifyArgs) + @('-AliasPaths', $missingPath))
        Assert-True ($resMissing.ExitCode -ne 0) 'Expected failure on missing alias'

        # Non-whitelisted alias name
        $badNamePath = Join-Path $aliasDir 'unexpected-name.apk'
        Copy-Item -LiteralPath $candidateApk -Destination $badNamePath -Force
        $resBadName = Invoke-ScriptSubprocess -ScriptPath $verifyScript -Arguments ((Get-BaseVerifyArgs) + @('-AliasPaths', $badNamePath))
        Assert-True ($resBadName.ExitCode -ne 0) 'Expected failure on non-whitelisted alias name'

        # Tampered alias (different content)
        $tamperedPath = Join-Path $aliasDir 'Hikari.apk'
        [System.IO.File]::WriteAllBytes($tamperedPath, [System.Text.Encoding]::UTF8.GetBytes("TAMPERED_APK_BYTES_SAME_OR_DIFF_LEN!"))
        $resTampered = Invoke-ScriptSubprocess -ScriptPath $verifyScript -Arguments ((Get-BaseVerifyArgs) + @('-AliasPaths', $tamperedPath))
        Assert-True ($resTampered.ExitCode -ne 0) 'Expected failure on tampered alias'
    }

    # Test 6: Publish-Release default and -WhatIf remain strictly read-only
    Run-TestCase '6. Publish-Release default and -WhatIf remain strictly read-only' {
        Reset-MockState
        $outDefault = Join-Path $tempRoot 't6-out-default'
        $resDefault = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments (Get-BasePublishArgs -OutDir $outDefault)
        Assert-Equal 0 $resDefault.ExitCode "Default dry-run failed: $($resDefault.Stderr)"
        Assert-True (-not (Test-Path -LiteralPath $outDefault)) 'Default dry-run must not create output directory'
        Assert-True (-not (Test-Path -LiteralPath $ghLogFile)) 'Default dry-run must not call gh'

        Reset-MockState
        $outWhatIf = Join-Path $tempRoot 't6-out-whatif'
        $resWhatIf = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outWhatIf) + @('-WhatIf'))
        Assert-Equal 0 $resWhatIf.ExitCode "-WhatIf failed: $($resWhatIf.Stderr)"
        Assert-True (-not (Test-Path -LiteralPath $outWhatIf)) '-WhatIf must not create output directory'
        Assert-True (-not (Test-Path -LiteralPath $ghLogFile)) '-WhatIf must not call gh'
        Assert-True ($resWhatIf.Stdout -match 'git push --atomic origin main refs/tags/v2\.1\.0') 'Dry-run must show prerequisite atomic push command'
    }

    # Test 7: Publish-Release fails on conflicting mode switches
    Run-TestCase '7. Publish-Release fails on conflicting mode switches' {
        Reset-MockState
        $outDir = Join-Path $tempRoot 't7-out'
        foreach ($pair in @(
            @('-DraftOnly', '-Publish'),
            @('-WhatIf', '-DraftOnly'),
            @('-VerifyOnly', '-Publish')
        )) {
            $res = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + $pair)
            Assert-True ($res.ExitCode -ne 0) "Expected failure for conflicting switches: $($pair -join ' ')"
        }
    }

    # Test 8: Publish-Release -VerifyOnly stages 3 APKs + checksums + release notes + checklist
    Run-TestCase '8. Publish-Release -VerifyOnly stages 3 APKs, checksums, release-notes, and checklist' {
        Reset-MockState
        $outDir = Join-Path $tempRoot 't8-out'
        $res = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-VerifyOnly'))
        Assert-Equal 0 $res.ExitCode "-VerifyOnly failed: $($res.Stderr)"
        Assert-True (-not (Test-Path -LiteralPath $ghLogFile)) '-VerifyOnly must make zero gh calls'

        $stageDir = Join-Path $outDir ("v$testVersion-" + $buildSha.Substring(0, 8))
        foreach ($file in @("hikari-android-v$testVersion.apk", 'app-release.apk', 'Hikari.apk', 'checksums.sha256', 'release-notes.md', 'verification-checklist.md')) {
            Assert-True (Test-Path -LiteralPath (Join-Path $stageDir $file) -PathType Leaf) "Expected staged file '$file'"
        }

        $notes = [System.IO.File]::ReadAllText((Join-Path $stageDir 'release-notes.md'), [System.Text.Encoding]::UTF8)
        Assert-True ($notes.Contains('Fix foreground filter null handling')) 'Notes must include real git log entry'
        Assert-True ($notes.Contains('Protect upload token with Android Keystore')) 'Notes must include second git log entry'
        Assert-True ($notes.Contains("https://github.com/Miafetta/hikari-android/blob/v$testVersion/CHANGELOG.md")) 'Notes must use tag-based CHANGELOG URL'
        Assert-True ($notes.Contains($candidateSha)) 'Notes must include APK SHA-256'
        Assert-True ($notes.Contains($trustedCertSha)) 'Notes must include Signing Cert SHA-256'
        Assert-True ($notes.Contains($buildSha)) 'Notes must include full Build Commit SHA'
        Assert-True ($notes.Contains('已验证项') -and $notes.Contains('未验证项')) 'Notes must separate Verified and Not Verified sections'
        Assert-True (-not ($notes -match '(?i)(TODO|TBD|C:\\|D:\\)')) 'Notes must contain no placeholders or local drive paths'
    }

    # Test 9: Publish-Release -DraftOnly succeeds with peeled annotated remote tag and explicit 3-file whitelist
    Run-TestCase '9. Publish-Release -DraftOnly uploads explicit 3-file whitelist and verifies draft' {
        Reset-MockState
        $outDir = Join-Path $tempRoot 't9-out'
        $res = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-DraftOnly'))
        Assert-Equal 0 $res.ExitCode "-DraftOnly failed: $($res.Stderr)"
        Assert-True ($res.Stdout -match 'Draft Release ID\s*:\s*5001') "Expected Draft Release ID 5001, got: $($res.Stdout)"

        $ghCalls = [System.IO.File]::ReadAllText($ghLogFile, [System.Text.Encoding]::UTF8)
        Assert-True ($ghCalls -match 'release \| create \| v2\.1\.0') 'Expected gh release create call'
        Assert-True ($ghCalls -match '--draft' -and $ghCalls -match '--verify-tag') 'Expected --draft and --verify-tag'
        Assert-True (-not ($ghCalls.Contains('*'))) 'gh release create must never use wildcard arguments'
        Assert-True ($ghCalls.Contains("hikari-android-v$testVersion.apk") -and $ghCalls.Contains('app-release.apk') -and $ghCalls.Contains('Hikari.apk')) 'Expected all 3 whitelisted files'
    }

    # Test 10: Publish-Release -DraftOnly fails on wrong repo, wrong origin, misaligned tag, stale APK, existing release/draft, gh error
    Run-TestCase '10. Publish-Release -DraftOnly rejects unsafe repo/origin/tag/stale-APK/duplicates/gh-failure' {
        $outDir = Join-Path $tempRoot 't10-out'

        # Wrong repo
        Reset-MockState
        $rWrongRepo = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-DraftOnly', '-Repo', 'OtherOwner/hikari-android'))
        Assert-True ($rWrongRepo.ExitCode -ne 0) 'Expected failure on wrong repo'

        # Wrong origin URL
        Reset-MockState -Overrides @{ originUrl = 'https://github.com/OtherOwner/hikari-android.git' }
        $rWrongOrigin = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-DraftOnly'))
        Assert-True ($rWrongOrigin.ExitCode -ne 0) 'Expected failure on wrong origin URL'

        # Misaligned remote tag
        Reset-MockState -Overrides @{ remoteTagLines = @("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa`trefs/tags/v$testVersion") }
        $rMisaligned = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-DraftOnly'))
        Assert-True ($rMisaligned.ExitCode -ne 0) 'Expected failure on misaligned remote tag'

        # Stale APK (older than HEAD commit timestamp)
        Reset-MockState -Overrides @{ headTimestamp = ([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() + 3600) }
        $rStale = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-DraftOnly'))
        Assert-True ($rStale.ExitCode -ne 0) 'Expected failure on stale APK'

        # Already published release
        Reset-MockState -Overrides @{
            releases = @(
                [pscustomobject]@{ id = 9001; tag_name = "v$testVersion"; draft = $false; isLatest = $true; html_url = 'https://example.invalid'; assets = @() }
            )
        }
        $rExistingPub = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-DraftOnly'))
        Assert-True ($rExistingPub.ExitCode -ne 0) 'Expected failure when published release already exists'

        # Duplicate existing draft
        Reset-MockState -Overrides @{
            releases = @(
                [pscustomobject]@{ id = 9002; tag_name = "v$testVersion"; draft = $true; isLatest = $false; html_url = 'https://example.invalid'; assets = @() }
            )
        }
        $rExistingDraft = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-DraftOnly'))
        Assert-True ($rExistingDraft.ExitCode -ne 0) 'Expected failure when draft release already exists'

        # gh non-zero exit
        Reset-MockState -Overrides @{ ghForceFailExitCode = 2 }
        $rGhFail = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-DraftOnly'))
        Assert-True ($rGhFail.ExitCode -ne 0) 'Expected failure when gh exits non-zero'
    }

    # Test 11: Publish-Release -Publish validation, fallback download hash check, promotion, and duplicate-publish refusal
    Run-TestCase '11. Publish-Release -Publish requires matching ReleaseId, hashes absent digest via download, promotes, and blocks re-publish' {
        Reset-MockState -Overrides @{ omitServerDigests = $true }
        $outDir = Join-Path $tempRoot 't11-out'

        # Missing -ReleaseId fails
        $rNoId = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-Publish'))
        Assert-True ($rNoId.ExitCode -ne 0) 'Expected failure when -Publish omits -ReleaseId'

        # Create draft (with server digests omitted so download+hash path is exercised!)
        $rDraft = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-DraftOnly'))
        Assert-Equal 0 $rDraft.ExitCode "Draft setup failed: $($rDraft.Stderr)"

        # Unknown ReleaseId fails
        $rUnknownId = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-Publish', '-ReleaseId', '99999'))
        Assert-True ($rUnknownId.ExitCode -ne 0) 'Expected failure on unknown -ReleaseId'

        # Promote matching verified draft 5001
        $rPub = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-Publish', '-ReleaseId', '5001'))
        Assert-Equal 0 $rPub.ExitCode "-Publish failed: $($rPub.Stderr)"
        Assert-True ($rPub.Stdout -match 'Publish PASSED') 'Expected Publish PASSED output'

        $ghCalls = [System.IO.File]::ReadAllText($ghLogFile, [System.Text.Encoding]::UTF8)
        Assert-True ($ghCalls -match 'release \| download \| v2\.1\.0') 'Expected fallback gh release download when server digest omitted'
        Assert-True ($ghCalls.Contains('api | repos/Miafetta/hikari-android/releases/5001 | --method | PATCH | --field | draft=false | --raw-field | make_latest=true')) 'Expected an ID-scoped publish'
        Assert-True (-not $ghCalls.Contains('release | edit')) 'Must not publish by tag'

        # Duplicate publish attempt on same ReleaseId must fail (no longer draft!)
        $rDupPub = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ((Get-BasePublishArgs -OutDir $outDir) + @('-Publish', '-ReleaseId', '5001'))
        Assert-True ($rDupPub.ExitCode -ne 0) 'Expected duplicate publish attempt to fail non-zero'
    }

    Run-TestCase '12. Same-version replacement from another commit is refused even with a fresh timestamp' {
        Reset-MockState
        foreach ($revision in @($annotatedTagObjectSha, 'unverified')) {
            $substitute = Join-Path $apkDir "other-$revision.apk"
            New-MockApk $substitute $revision
            $verifyArgs = Get-BaseVerifyArgs
            $verifyArgs[1] = $substitute
            $res = Invoke-ScriptSubprocess -ScriptPath $verifyScript -Arguments $verifyArgs
            Assert-True ($res.ExitCode -ne 0 -and $res.Stderr.Contains('build revision')) 'Unverified build revision must fail'
        }
    }

    Run-TestCase '13. A conflicting draft on page two prevents creation' {
        $releases = @(foreach ($i in 1..100) {
            [pscustomobject]@{ id = $i; tag_name = "other-$i"; draft = $false }
        })
        $releases += [pscustomobject]@{ id = 999; tag_name = "v$testVersion"; draft = $true }
        Reset-MockState -Overrides @{ releases = $releases }
        $params = Get-BasePublishArgs -OutDir (Join-Path $tempRoot 't13-out')
        $res = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ($params + @('-DraftOnly'))
        Assert-True ($res.ExitCode -ne 0 -and $res.Stderr.Contains('id=999')) 'Expected page-two conflict'
        Assert-True (-not [IO.File]::ReadAllText($ghLogFile).Contains('release | create')) 'Unexpected create'
    }

    Run-TestCase '14. A second draft blocks promotion and an interrupted PATCH is never repeated' {
        Reset-MockState -Overrides @{ interruptAfterPatch = $true }
        $params = Get-BasePublishArgs -OutDir (Join-Path $tempRoot 't14-out')
        $draft = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments ($params + @('-DraftOnly'))
        Assert-Equal 0 $draft.ExitCode "Draft setup failed: $($draft.Stderr)"
        $original = [IO.File]::ReadAllText($stateFile)
        $state = $original | ConvertFrom-Json
        $state.releases += [pscustomobject]@{ id = 5002; tag_name = "v$testVersion"; draft = $true }
        Write-Utf8NoBom $stateFile ($state | ConvertTo-Json -Depth 10)
        $promote = $params + @('-Publish', '-ReleaseId', '5001')
        $conflict = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments $promote
        Assert-True ($conflict.ExitCode -ne 0 -and $conflict.Stderr.Contains('ambiguous')) 'Expected same-tag conflict'
        Assert-True (-not [IO.File]::ReadAllText($ghLogFile).Contains('PATCH')) 'Unexpected publish'
        Write-Utf8NoBom $stateFile $original
        $interrupted = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments $promote
        Assert-True ($interrupted.ExitCode -ne 0 -and $interrupted.Stderr.Contains('uncertain')) 'Expected uncertain result'
        $again = Invoke-ScriptSubprocess -ScriptPath $publishScript -Arguments $promote
        Assert-True ($again.ExitCode -ne 0 -and $again.Stderr.Contains('already published')) 'Expected refusal after interruption'
        Assert-Equal 1 ([regex]::Matches([IO.File]::ReadAllText($ghLogFile), 'PATCH').Count) 'Publish attempts'
    }

    Write-Output ''
    Write-Output "Release tools test summary: $passedCount passed, $failedCount failed."
    if ($failedCount -gt 0) {
        exit 1
    }
    exit 0
} finally {
    Remove-Item -LiteralPath $tempRoot -Recurse -Force -ErrorAction SilentlyContinue
}
