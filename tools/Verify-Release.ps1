#Requires -Version 7.0

param(
    [Parameter(Mandatory = $true)]
    [string]$ApkPath,

    [Parameter(Mandatory = $true)]
    [string]$ExpectedVersion,

    [Parameter(Mandatory = $true)]
    [int]$ExpectedVersionCode,

    [string]$ExpectedAppId = 'cafe.miafetta.hikari',

    [Parameter(Mandatory = $true)]
    [string]$TrustedCertSha256,

    [Parameter(Mandatory = $true)]
    [string]$BuildSha,

    [string[]]$AliasPaths = @(),

    [string]$AliasListFile = '',

    [string]$AndroidSdkRoot = '',

    [string]$ApksignerPath = '',

    [string]$ZipalignPath = '',

    [string]$Aapt2Path = '',

    [string]$AaptPath = '',

    [switch]$AsJson
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Get-PwshExecutable {
    $current = (Get-Process -Id $PID).Path
    if (-not [string]::IsNullOrWhiteSpace($current)) {
        return $current
    }
    return 'pwsh'
}

function Invoke-ExternalTool {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Executable,

        [string[]]$Arguments = @()
    )

    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        if ($Executable.EndsWith('.ps1', [System.StringComparison]::OrdinalIgnoreCase)) {
            $pwshExe = Get-PwshExecutable
            $runArgs = @('-NoProfile', '-NonInteractive', '-File', $Executable) + @($Arguments)
            $raw = & $pwshExe @runArgs 2>&1
        } else {
            $raw = & $Executable @Arguments 2>&1
        }
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevPref
    }

    $lines = @(
        foreach ($entry in @($raw)) {
            if ($null -eq $entry) {
                continue
            }
            if ($entry -is [System.Management.Automation.ErrorRecord]) {
                $entry.ToString()
            } else {
                [string]$entry
            }
        }
    )

    return [pscustomobject]@{
        ExitCode = $exitCode
        Lines    = $lines
        Output   = ($lines -join "`n")
    }
}

function Get-BuildToolsDirs {
    param([string]$ExplicitSdkRoot)

    $roots = @(
        $ExplicitSdkRoot,
        $env:ANDROID_HOME,
        $env:ANDROID_SDK_ROOT
    )
    if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
        $roots += (Join-Path $env:LOCALAPPDATA 'Android\Sdk')
    }

    $dirs = [System.Collections.Generic.List[string]]::new()
    $seen = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)

    foreach ($root in $roots) {
        if ([string]::IsNullOrWhiteSpace($root)) {
            continue
        }
        $btRoot = Join-Path $root 'build-tools'
        if (-not (Test-Path -LiteralPath $btRoot -PathType Container)) {
            continue
        }
        $versionDirs = @(
            Get-ChildItem -LiteralPath $btRoot -Directory |
                Sort-Object -Descending -Property {
                    $parsed = $null
                    if ([version]::TryParse(($_.Name -replace '-.*$', ''), [ref]$parsed)) {
                        $parsed
                    } else {
                        [version]'0.0.0.0'
                    }
                }, Name
        )
        foreach ($dir in $versionDirs) {
            if ($seen.Add($dir.FullName)) {
                $dirs.Add($dir.FullName)
            }
        }
    }

    return @($dirs)
}

function Resolve-BuildTool {
    param(
        [string]$ExplicitPath,
        [string[]]$CandidateNames,
        [string[]]$BuildToolsDirs,
        [string]$DisplayName
    )

    if (-not [string]::IsNullOrWhiteSpace($ExplicitPath)) {
        if (-not (Test-Path -LiteralPath $ExplicitPath -PathType Leaf)) {
            throw "Specified $DisplayName path does not exist: $ExplicitPath"
        }
        return (Resolve-Path -LiteralPath $ExplicitPath).ProviderPath
    }

    foreach ($dir in $BuildToolsDirs) {
        foreach ($name in $CandidateNames) {
            $candidate = Join-Path $dir $name
            if (Test-Path -LiteralPath $candidate -PathType Leaf) {
                return $candidate
            }
        }
    }

    foreach ($name in $CandidateNames) {
        $cmd = Get-Command -Name $name -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($null -ne $cmd -and -not [string]::IsNullOrWhiteSpace($cmd.Source)) {
            return $cmd.Source
        }
    }

    return $null
}

try {
    if ($ExpectedVersion -notmatch '^\d+\.\d+\.\d+([.-][0-9A-Za-z.-]+)?$') {
        throw "Invalid ExpectedVersion format: '$ExpectedVersion'"
    }
    if ($ExpectedVersionCode -le 0) {
        throw "ExpectedVersionCode must be > 0, got: $ExpectedVersionCode"
    }
    if ([string]::IsNullOrWhiteSpace($ExpectedAppId)) {
        throw 'ExpectedAppId must not be empty.'
    }

    $normalizedTrustedCert = ($TrustedCertSha256 -replace '[:\s]', '').ToLowerInvariant()
    if ($normalizedTrustedCert -notmatch '^[0-9a-f]{64}$') {
        throw 'TrustedCertSha256 must be a valid 64-character hex SHA-256 digest.'
    }

    $normalizedBuildSha = $BuildSha.Trim().ToLowerInvariant()
    if ($normalizedBuildSha -notmatch '^[0-9a-f]{40}$') {
        throw 'BuildSha must be a valid full 40-character hex Git commit SHA.'
    }

    if (-not (Test-Path -LiteralPath $ApkPath -PathType Leaf)) {
        throw "Candidate APK not found: $ApkPath"
    }
    $resolvedApk = (Resolve-Path -LiteralPath $ApkPath).ProviderPath
    $apkItem = Get-Item -LiteralPath $resolvedApk
    if ($apkItem.Length -le 0) {
        throw "Candidate APK is empty (0 bytes): $resolvedApk"
    }
    if ($apkItem.Name -match '(?i)(debug|unsigned)') {
        throw "Candidate APK filename indicates a debug or unsigned artifact: $($apkItem.Name)"
    }
    $initialSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $resolvedApk).Hash

    $buildToolsDirs = Get-BuildToolsDirs -ExplicitSdkRoot $AndroidSdkRoot

    $aaptTool = $null
    if (-not [string]::IsNullOrWhiteSpace($Aapt2Path)) {
        $aaptTool = Resolve-BuildTool -ExplicitPath $Aapt2Path -CandidateNames @('aapt2.exe', 'aapt2') -BuildToolsDirs $buildToolsDirs -DisplayName 'aapt2'
    } elseif (-not [string]::IsNullOrWhiteSpace($AaptPath)) {
        $aaptTool = Resolve-BuildTool -ExplicitPath $AaptPath -CandidateNames @('aapt.exe', 'aapt') -BuildToolsDirs $buildToolsDirs -DisplayName 'aapt'
    } else {
        $aaptTool = Resolve-BuildTool -ExplicitPath '' -CandidateNames @('aapt2.exe', 'aapt2') -BuildToolsDirs $buildToolsDirs -DisplayName 'aapt2'
        if ($null -eq $aaptTool) {
            $aaptTool = Resolve-BuildTool -ExplicitPath '' -CandidateNames @('aapt.exe', 'aapt') -BuildToolsDirs $buildToolsDirs -DisplayName 'aapt'
        }
    }
    if ($null -eq $aaptTool) {
        throw 'Unable to locate aapt2 or aapt. Pass -Aapt2Path / -AaptPath or -AndroidSdkRoot.'
    }

    $zipalignTool = Resolve-BuildTool -ExplicitPath $ZipalignPath -CandidateNames @('zipalign.exe', 'zipalign') -BuildToolsDirs $buildToolsDirs -DisplayName 'zipalign'
    if ($null -eq $zipalignTool) {
        throw 'Unable to locate zipalign. Pass -ZipalignPath or -AndroidSdkRoot.'
    }

    $apksignerTool = Resolve-BuildTool -ExplicitPath $ApksignerPath -CandidateNames @('apksigner.bat', 'apksigner.exe', 'apksigner') -BuildToolsDirs $buildToolsDirs -DisplayName 'apksigner'
    if ($null -eq $apksignerTool) {
        throw 'Unable to locate apksigner. Pass -ApksignerPath or -AndroidSdkRoot.'
    }

    # 1. Inspect APK metadata via aapt2/aapt
    $badgingResult = Invoke-ExternalTool -Executable $aaptTool -Arguments @('dump', 'badging', $resolvedApk)
    if ($badgingResult.ExitCode -ne 0) {
        throw "aapt badging check failed (exit $($badgingResult.ExitCode)): $($badgingResult.Output)"
    }

    $pkgMatch = [regex]::Match(
        $badgingResult.Output,
        "package:\s+name='([^']+)'\s+versionCode='([^']+)'\s+versionName='([^']+)'"
    )
    if (-not $pkgMatch.Success) {
        throw "Failed to parse package metadata from aapt output: $($badgingResult.Output)"
    }

    $actualAppId = $pkgMatch.Groups[1].Value
    $actualVersionCodeRaw = $pkgMatch.Groups[2].Value
    $actualVersionName = $pkgMatch.Groups[3].Value

    $actualVersionCode = 0
    if (-not [int]::TryParse($actualVersionCodeRaw, [ref]$actualVersionCode)) {
        throw "Non-numeric versionCode in APK metadata: '$actualVersionCodeRaw'"
    }

    if ($actualAppId -cne $ExpectedAppId) {
        throw "Application ID mismatch: expected '$ExpectedAppId', got '$actualAppId'"
    }
    if ($actualVersionCode -ne $ExpectedVersionCode) {
        throw "versionCode mismatch: expected '$ExpectedVersionCode', got '$actualVersionCode'"
    }
    if ($actualVersionName -cne $ExpectedVersion) {
        throw "versionName mismatch: expected '$ExpectedVersion', got '$actualVersionName'"
    }
    if ($badgingResult.Output -match '(?i)\bapplication-debuggable\b') {
        throw 'Candidate APK is debuggable (application-debuggable flag detected).'
    }

    # 2. Verify 4-byte alignment via zipalign
    $zipalignResult = Invoke-ExternalTool -Executable $zipalignTool -Arguments @('-c', '-v', '4', $resolvedApk)
    if ($zipalignResult.ExitCode -ne 0) {
        throw "zipalign verification failed (exit $($zipalignResult.ExitCode)): $($zipalignResult.Output)"
    }

    # 3. Verify signature & trusted signing certificate via apksigner
    $signResult = Invoke-ExternalTool -Executable $apksignerTool -Arguments @('verify', '--verbose', '--print-certs', $resolvedApk)
    if ($signResult.ExitCode -ne 0) {
        throw "apksigner verification failed (exit $($signResult.ExitCode)): $($signResult.Output)"
    }

    $certMatches = [regex]::Matches(
        $signResult.Output,
        '(?im)Signer\s+#\d+\s+certificate\s+SHA-256\s+digest:\s*([0-9a-fA-F:]+)'
    )
    $allCertDigests = @(
        foreach ($m in $certMatches) {
            ($m.Groups[1].Value -replace '[:\s]', '').ToLowerInvariant()
        }
    )
    if (@($allCertDigests).Count -eq 0) {
        throw 'No signer certificate SHA-256 digest found in apksigner output.'
    }
    $uniqueCertDigests = @($allCertDigests | Sort-Object -Unique)
    if (@($uniqueCertDigests).Count -ne 1) {
        throw "Expected exactly one unique signing certificate, found $(@($uniqueCertDigests).Count)."
    }
    $actualCertSha256 = $uniqueCertDigests[0]
    if ($actualCertSha256 -cne $normalizedTrustedCert) {
        throw "Signing certificate SHA-256 mismatch: expected '$normalizedTrustedCert', got '$actualCertSha256'"
    }

    # 4. Read the revision covered by the APK signature, independently of the caller's HEAD.
    $archive = [System.IO.Compression.ZipFile]::OpenRead($resolvedApk)
    try {
        $entries = @($archive.Entries | Where-Object FullName -CEQ 'assets/hikari-build-sha.txt')
        if ($entries.Count -ne 1 -or $entries[0].Length -ne 40) {
            throw 'Missing, duplicate or unverified APK build revision. Rebuild from a clean Git checkout.'
        }
        $reader = [System.IO.StreamReader]::new($entries[0].Open())
        try {
            $embeddedSha = $reader.ReadToEnd()
        } finally {
            $reader.Dispose()
        }
        if ($embeddedSha -cne $normalizedBuildSha) {
            throw 'APK build revision does not match the expected Git commit.'
        }
    } finally {
        $archive.Dispose()
    }
    $apkSizeBytes = [long]$apkItem.Length
    $apkSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $resolvedApk).Hash.ToLowerInvariant()
    if ($apkSha256 -ne $initialSha256) {
        throw 'Candidate APK changed during verification.'
    }

    # 5. Verify optional explicit alias files
    $combinedAliases = [System.Collections.Generic.List[string]]::new()
    foreach ($p in @($AliasPaths)) {
        if (-not [string]::IsNullOrWhiteSpace($p)) {
            $combinedAliases.Add($p)
        }
    }
    if (-not [string]::IsNullOrWhiteSpace($AliasListFile)) {
        if (-not (Test-Path -LiteralPath $AliasListFile -PathType Leaf)) {
            throw "AliasListFile does not exist: $AliasListFile"
        }
        foreach ($line in @(Get-Content -LiteralPath $AliasListFile -Encoding utf8)) {
            if (-not [string]::IsNullOrWhiteSpace($line)) {
                $combinedAliases.Add($line.Trim())
            }
        }
    }

    $allowedAliasNames = @(
        "hikari-android-v$ExpectedVersion.apk",
        'app-release.apk',
        'Hikari.apk'
    )
    $verifiedAliases = [System.Collections.Generic.List[object]]::new()
    $seenAliasNames = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)

    foreach ($aliasPath in $combinedAliases) {
        if (-not (Test-Path -LiteralPath $aliasPath -PathType Leaf)) {
            throw "Alias APK file not found: $aliasPath"
        }
        $resolvedAlias = (Resolve-Path -LiteralPath $aliasPath).ProviderPath
        $aliasItem = Get-Item -LiteralPath $resolvedAlias
        $aliasName = $aliasItem.Name

        if (-not ($allowedAliasNames -ccontains $aliasName)) {
            throw "Alias filename '$aliasName' is not in the allowed whitelist: $($allowedAliasNames -join ', ')"
        }
        if (-not $seenAliasNames.Add($aliasName)) {
            throw "Duplicate alias filename detected: '$aliasName'"
        }
        if ([long]$aliasItem.Length -ne $apkSizeBytes) {
            throw "Alias '$aliasName' size mismatch: expected $apkSizeBytes bytes, got $($aliasItem.Length) bytes"
        }
        $aliasSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $resolvedAlias).Hash.ToLowerInvariant()
        if ($aliasSha256 -cne $apkSha256) {
            throw "Alias '$aliasName' SHA-256 mismatch: expected '$apkSha256', got '$aliasSha256'"
        }

        $verifiedAliases.Add([ordered]@{
            FileName  = $aliasName
            SizeBytes = [long]$aliasItem.Length
            Sha256    = $aliasSha256
        })
    }

    $result = [ordered]@{
        AppId             = $actualAppId
        VersionName       = $actualVersionName
        VersionCode       = $actualVersionCode
        ApkSizeBytes      = $apkSizeBytes
        ApkSha256         = $apkSha256
        SigningCertSha256 = $actualCertSha256
        BuildSha          = $embeddedSha
        VerifiedAliases   = @($verifiedAliases)
    }

    if ($AsJson) {
        Write-Output ($result | ConvertTo-Json -Depth 6)
    } else {
        Write-Output 'Release APK verification PASSED'
        Write-Output "  Application ID            : $($result.AppId)"
        Write-Output "  Version Name / Code       : $($result.VersionName) ($($result.VersionCode))"
        Write-Output "  APK Size (bytes)          : $($result.ApkSizeBytes)"
        Write-Output "  APK SHA-256               : $($result.ApkSha256)"
        Write-Output "  Signing Certificate SHA256: $($result.SigningCertSha256)"
        Write-Output "  Git Build SHA             : $($result.BuildSha)"
        if (@($verifiedAliases).Count -gt 0) {
            Write-Output "  Verified Aliases ($(@($verifiedAliases).Count))     : $(($verifiedAliases | ForEach-Object { $_.FileName }) -join ', ')"
        }
    }
    exit 0
} catch {
    [Console]::Error.WriteLine("Verify-Release FAILED: $($_.Exception.Message)")
    exit 1
}
