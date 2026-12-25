#Requires -Version 7.0

param(
    [Parameter(Mandatory = $true)]
    [string]$Version,

    [switch]$WhatIf,

    [switch]$VerifyOnly,

    [switch]$DraftOnly,

    [switch]$Publish,

    [string]$ApkPath = '',

    [int]$ExpectedVersionCode = 0,

    [string]$ExpectedAppId = 'cafe.miafetta.hikari',

    [string]$TrustedCertSha256 = '',

    [string]$BuildSha = '',

    [string]$ReleaseId = '',

    [string]$Repo = 'Miafetta/hikari-android',

    [string]$PrevTag = '',

    [string]$RepoRoot = '',

    [string]$OutputRoot = '',

    [string]$GitPath = 'git',

    [string]$GhPath = 'gh',

    [string]$VerifyScriptPath = '',

    [string]$AndroidSdkRoot = '',

    [string]$ApksignerPath = '',

    [string]$ZipalignPath = '',

    [string]$Aapt2Path = '',

    [string]$AaptPath = '',

    [string[]]$VerifiedChecks = @()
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

function Invoke-ExternalCommand {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Executable,

        [string[]]$Arguments = @()
    )

    $stderrFile = Join-Path ([System.IO.Path]::GetTempPath()) ("hikari-stderr-" + [guid]::NewGuid().ToString('N') + '.tmp')
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        if ($Executable.EndsWith('.ps1', [System.StringComparison]::OrdinalIgnoreCase)) {
            $pwshExe = Get-PwshExecutable
            $runArgs = @('-NoProfile', '-NonInteractive', '-File', $Executable) + @($Arguments)
            $stdoutRaw = & $pwshExe @runArgs 2>$stderrFile
        } else {
            $stdoutRaw = & $Executable @Arguments 2>$stderrFile
        }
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
            if ($null -ne $entry) {
                [string]$entry
            }
        }
    )

    return [pscustomobject]@{
        ExitCode    = $exitCode
        StdoutLines = $stdoutLines
        Stdout      = ($stdoutLines -join "`n")
        Stderr      = $stderrText
    }
}

function Write-Utf8NoBomFile {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Path,

        [Parameter(Mandatory = $true)]
        [string]$Content
    )

    $normalized = ($Content -replace "`r`n", "`n").TrimEnd("`n") + "`n"
    [System.IO.File]::WriteAllText($Path, $normalized, [System.Text.UTF8Encoding]::new($false))
}

function Invoke-VerifyReleaseScript {
    param(
        [Parameter(Mandatory = $true)]
        [string]$ScriptPath,

        [Parameter(Mandatory = $true)]
        [string]$CandidateApk,

        [Parameter(Mandatory = $true)]
        [string]$VersionName,

        [Parameter(Mandatory = $true)]
        [int]$VersionCode,

        [Parameter(Mandatory = $true)]
        [string]$AppId,

        [Parameter(Mandatory = $true)]
        [string]$TrustedCert,

        [Parameter(Mandatory = $true)]
        [string]$CommitSha,

        [string[]]$AliasFiles = @()
    )

    $aliasListTemp = ''
    try {
        $args = [System.Collections.Generic.List[string]]::new()
        $args.Add('-ApkPath'); $args.Add($CandidateApk)
        $args.Add('-ExpectedVersion'); $args.Add($VersionName)
        $args.Add('-ExpectedVersionCode'); $args.Add([string]$VersionCode)
        $args.Add('-ExpectedAppId'); $args.Add($AppId)
        $args.Add('-TrustedCertSha256'); $args.Add($TrustedCert)
        $args.Add('-BuildSha'); $args.Add($CommitSha)
        $args.Add('-AsJson')

        if (-not [string]::IsNullOrWhiteSpace($AndroidSdkRoot)) {
            $args.Add('-AndroidSdkRoot'); $args.Add($AndroidSdkRoot)
        }
        if (-not [string]::IsNullOrWhiteSpace($ApksignerPath)) {
            $args.Add('-ApksignerPath'); $args.Add($ApksignerPath)
        }
        if (-not [string]::IsNullOrWhiteSpace($ZipalignPath)) {
            $args.Add('-ZipalignPath'); $args.Add($ZipalignPath)
        }
        if (-not [string]::IsNullOrWhiteSpace($Aapt2Path)) {
            $args.Add('-Aapt2Path'); $args.Add($Aapt2Path)
        }
        if (-not [string]::IsNullOrWhiteSpace($AaptPath)) {
            $args.Add('-AaptPath'); $args.Add($AaptPath)
        }
        if (@($AliasFiles).Count -gt 0) {
            $aliasListTemp = Join-Path ([System.IO.Path]::GetTempPath()) ("hikari-aliases-" + [guid]::NewGuid().ToString('N') + '.txt')
            Write-Utf8NoBomFile -Path $aliasListTemp -Content (@($AliasFiles) -join "`n")
            $args.Add('-AliasListFile'); $args.Add($aliasListTemp)
        }

        $res = Invoke-ExternalCommand -Executable $ScriptPath -Arguments @($args)
        if ($res.ExitCode -ne 0) {
            $detail = if (-not [string]::IsNullOrWhiteSpace($res.Stderr)) { $res.Stderr } else { $res.Stdout }
            throw "Verify-Release.ps1 failed (exit $($res.ExitCode)): $detail"
        }

        return ($res.Stdout | ConvertFrom-Json)
    } finally {
        if (-not [string]::IsNullOrWhiteSpace($aliasListTemp)) {
            Remove-Item -LiteralPath $aliasListTemp -Force -ErrorAction SilentlyContinue
        }
    }
}

function Assert-RemoteTagMatchesCommit {
    param(
        [string]$GitExecutable,
        [string]$RepositoryRoot,
        [string]$Tag,
        [string]$ExpectedSha
    )

    $lsRes = Invoke-ExternalCommand -Executable $GitExecutable -Arguments @(
        '-C', $RepositoryRoot, 'ls-remote', 'origin', "refs/tags/$Tag", "refs/tags/$Tag^{}"
    )
    if ($lsRes.ExitCode -ne 0) {
        throw "git ls-remote failed for tag '$Tag' (exit $($lsRes.ExitCode)): $($lsRes.Stderr)"
    }

    $peeledSha = $null
    $directSha = $null
    foreach ($line in @($lsRes.StdoutLines)) {
        if ($line -match '^([0-9a-fA-F]{40})\s+(.+)$') {
            $sha = $Matches[1].ToLowerInvariant()
            $ref = $Matches[2].Trim()
            if ($ref -ceq "refs/tags/$Tag^{}") {
                $peeledSha = $sha
            } elseif ($ref -ceq "refs/tags/$Tag") {
                $directSha = $sha
            }
        }
    }

    $resolvedRemoteSha = if ($null -ne $peeledSha) { $peeledSha } else { $directSha }
    if ([string]::IsNullOrWhiteSpace($resolvedRemoteSha)) {
        throw "Remote tag 'refs/tags/$Tag' does not exist on origin. Push commit and tag externally first (e.g. git push --atomic origin main refs/tags/$Tag)."
    }
    if ($resolvedRemoteSha -cne $ExpectedSha) {
        throw "Remote tag 'refs/tags/$Tag' points to '$resolvedRemoteSha', expected HEAD commit '$ExpectedSha'."
    }
}

function Assert-ReleaseAssetsVerified {
    param(
        [object[]]$Assets,
        [string[]]$ExpectedFileNames,
        [long]$ExpectedSizeBytes,
        [string]$ExpectedSha256,
        [string]$GhExecutable,
        [string]$Tag,
        [string]$Repository
    )

    $assetList = @($Assets)
    if ($assetList.Count -ne $ExpectedFileNames.Count) {
        throw "Release asset count mismatch: expected $($ExpectedFileNames.Count), got $($assetList.Count)."
    }

    $actualNames = @($assetList | ForEach-Object { [string]$_.name } | Sort-Object)
    $sortedExpected = @($ExpectedFileNames | Sort-Object)
    $diff = @(Compare-Object -ReferenceObject $sortedExpected -DifferenceObject $actualNames -CaseSensitive)
    if ($diff.Count -gt 0) {
        throw "Release asset filenames mismatch. Expected: $($sortedExpected -join ', '); Actual: $($actualNames -join ', ')"
    }

    foreach ($asset in $assetList) {
        $assetName = [string]$asset.name
        $assetSize = [long]$asset.size
        if ($assetSize -ne $ExpectedSizeBytes) {
            throw "Remote asset '$assetName' size mismatch: expected $ExpectedSizeBytes bytes, got $assetSize bytes."
        }

        $digestProp = $asset.PSObject.Properties['digest']
        $digestValue = if ($null -ne $digestProp -and $null -ne $digestProp.Value) { [string]$digestProp.Value } else { '' }
        if (-not [string]::IsNullOrWhiteSpace($digestValue)) {
            if ($digestValue -notmatch '^sha256:([0-9a-fA-F]{64})$') {
                throw "Remote asset '$assetName' has unexpected digest format: '$digestValue'"
            }
            $remoteSha = $Matches[1].ToLowerInvariant()
            if ($remoteSha -cne $ExpectedSha256) {
                throw "Remote asset '$assetName' SHA-256 digest mismatch: expected '$ExpectedSha256', got '$remoteSha'"
            }
        } else {
            $tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("hikari-dl-" + [guid]::NewGuid().ToString('N'))
            New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
            try {
                $dlRes = Invoke-ExternalCommand -Executable $GhExecutable -Arguments @(
                    'release', 'download', $Tag, '--repo', $Repository, '--pattern', $assetName, '--dir', $tempDir
                )
                if ($dlRes.ExitCode -ne 0) {
                    throw "Failed to download asset '$assetName' for digest verification (exit $($dlRes.ExitCode)): $($dlRes.Stderr)"
                }
                $downloadedFile = Join-Path $tempDir $assetName
                if (-not (Test-Path -LiteralPath $downloadedFile -PathType Leaf)) {
                    throw "Downloaded asset file not found after gh release download: '$assetName'"
                }
                $downloadedItem = Get-Item -LiteralPath $downloadedFile
                if ([long]$downloadedItem.Length -ne $ExpectedSizeBytes) {
                    throw "Downloaded asset '$assetName' size mismatch: expected $ExpectedSizeBytes, got $($downloadedItem.Length)"
                }
                $downloadedSha = (Get-FileHash -Algorithm SHA256 -LiteralPath $downloadedFile).Hash.ToLowerInvariant()
                if ($downloadedSha -cne $ExpectedSha256) {
                    throw "Downloaded asset '$assetName' SHA-256 mismatch: expected '$ExpectedSha256', got '$downloadedSha'"
                }
            } finally {
                Remove-Item -LiteralPath $tempDir -Recurse -Force -ErrorAction SilentlyContinue
            }
        }
    }
}

function Build-ReleaseNotesMarkdown {
    param(
        [string]$VersionName,
        [int]$VersionCode,
        [string]$AppId,
        [string]$Tag,
        [string]$ApkSha256,
        [long]$ApkSizeBytes,
        [string]$SigningCertSha256,
        [string]$CommitSha,
        [string]$PreviousTag,
        [string[]]$CommitLines,
        [string[]]$ExecutedChecks
    )

    $versionedFile = "hikari-android-v$VersionName.apk"
    $changelogUrl = "https://github.com/Miafetta/hikari-android/blob/$Tag/CHANGELOG.md"

    $commitBullets = if (@($CommitLines).Count -gt 0) {
        @($CommitLines | ForEach-Object { "- $_" }) -join "`n"
    } else {
        "- $CommitSha Release build for Hikari $VersionName"
    }

    $verifiedSection = if (@($ExecutedChecks).Count -gt 0) {
        @($ExecutedChecks | ForEach-Object { "- $_" }) -join "`n"
    } else {
        @(
            "- 已完成 Release APK 签名校验（apksigner）、4 字节对齐检查（zipalign）与包元数据校验（aapt2/aapt） / Verified release APK signature, 4-byte alignment, and manifest metadata."
            "- 已校验三份发布 APK 副本字节完全一致且与信任签名证书 SHA-256 匹配 / Verified all three release APK filenames are byte-identical and signed by the trusted certificate."
        ) -join "`n"
    }

    $rangeLabel = if (-not [string]::IsNullOrWhiteSpace($PreviousTag)) {
        "$PreviousTag..$Tag"
    } else {
        $Tag
    }

    return @"
# Hikari $VersionName

> 自托管 Android 状态同步客户端发布说明（中文为主，附英文摘要）。
> Self-hosted Android status sync client release notes (Chinese primary with English summary).

## 下载说明 / Downloads

本次发布提供以下三份**字节完全一致**的正式签名 APK（相同 SHA-256，按习惯任选其一下载即可）：

| 文件名 / File | 说明 / Purpose | 大小 / Size (Bytes) |
| --- | --- | ---: |
| ``$versionedFile`` | 带版本号的正式安装包（推荐归档）/ Versioned release APK | $ApkSizeBytes |
| ``app-release.apk`` | 固定文件名正式安装包（便于脚本拉取）/ Fixed-name release APK | $ApkSizeBytes |
| ``Hikari.apk`` | 固定别名安装包，便于长期下载 / Permanent alias APK for long-term downloads | $ApkSizeBytes |

## 系统要求 / System Requirements

- Android 12+（API 31+）
- CPU 架构：``arm64-v8a``
- 依赖 [Shizuku](https://shizuku.rikka.app/) 运行并授予权限以读取本地设备状态
- Android 13+（API 33+）开启自动前台同步时需要授予通知权限（``POST_NOTIFICATIONS``）

## 升级与迁移说明 / Upgrade & Migration Notes

- **包名与覆盖安装**：本版本包名为 ``$AppId``，支持直接覆盖安装同签名 ``v2.x`` 版本；若设备仍安装旧包名 ``v1.x``，不会覆盖原应用，请单独迁移配置后卸载旧版。
- **凭据安全迁移**：连接地址与上传密钥已拆分至排除云备份与换机迁移的私有存储（``hikari_connection``），上传密钥优先使用 Android Keystore AES-256-GCM 加密；若密钥不可读将采用 fail-closed 机制阻止匿名上传，请在“设置”中重新保存。
- **后端兼容性提示**：本客户端按自托管上报 JSON 契约发送字段；不同自托管服务端实现的兼容性未由本发布脚本验证，升级前请确认服务端版本兼容。

## 变更摘要（$rangeLabel）/ User-Visible Changes

$commitBullets

### 隐私与数据影响 / Privacy Impact

- 仍仅向用户自行配置的服务器地址上报状态，不引入第三方统计、遥测或额外目标地址。
- 开启“不公开展示”模式时跳过 Shizuku 采集命令并直接上报 7 个 ``none`` 字段；未检测到前台应用时继续省略对应 JSON 键。

## 验证状态 / Verification Status

### 已验证项 / Verified

$verifiedSection

### 未验证项 / Not Verified

- 真机 Shizuku 授权流程、真实 Android Keystore 硬件加解密与真机 ``v2.0.2 -> $VersionName`` 覆盖安装需由发布者在目标真机上手动确认 / Real-device Shizuku flow, hardware Android Keystore round-trip, and on-device in-place upgrade require manual verification.
- 自托管后端实际联调与长期后台保活表现未包含在离线发布脚本校验中 / Live self-hosted backend interoperability and long-running background keep-alive are outside offline release-tool verification.

## 完整性与构建元数据 / Integrity & Build Metadata

- **Application ID**: ``$AppId``
- **Version Name**: ``$VersionName``
- **Version Code**: ``$VersionCode``
- **APK SHA-256**: ``$ApkSha256``
- **Signing Certificate SHA-256**: ``$SigningCertSha256``
- **Build Commit SHA**: ``$CommitSha``
- **Changelog**: [$Tag CHANGELOG.md]($changelogUrl)
"@
}

function Build-VerificationChecklistMarkdown {
    param(
        [string]$VersionName,
        [int]$VersionCode,
        [string]$AppId,
        [string]$Tag,
        [string]$ApkSha256,
        [long]$ApkSizeBytes,
        [string]$SigningCertSha256,
        [string]$CommitSha
    )

    return @"
# Release Verification Checklist ($Tag)

- [x] Application ID verified: ``$AppId``
- [x] Version verified: ``$VersionName`` (``versionCode = $VersionCode``)
- [x] APK debuggable flag absent, zipalign 4-byte aligned, apksigner valid
- [x] Signing Certificate SHA-256 matched trusted certificate: ``$SigningCertSha256``
- [x] Candidate and 3 staged APK aliases byte-identical (``$ApkSizeBytes`` bytes, SHA-256 ``$ApkSha256``)
- [x] Build Commit SHA pinned: ``$CommitSha``
- [ ] Manual real-device checks completed (Shizuku authorization, Keystore encryption, in-place upgrade)
- [ ] Atomic push of commit + annotated tag completed externally: ``git push --atomic origin main refs/tags/$Tag``
- [ ] Draft release created via ``Publish-Release.ps1 -Version $VersionName -DraftOnly`` and reviewed on GitHub
- [ ] Draft promoted via ``Publish-Release.ps1 -Version $VersionName -Publish -ReleaseId <DraftId>``
"@
}

try {
    if ($Version -notmatch '^\d+\.\d+\.\d+([.-][0-9A-Za-z.-]+)?$') {
        throw "Invalid Version format: '$Version'"
    }
    if ([string]::IsNullOrWhiteSpace($ExpectedAppId)) {
        throw 'ExpectedAppId must not be empty.'
    }
    if ($Repo -cne 'Miafetta/hikari-android') {
        throw "Unsupported target repository '$Repo'. Expected exact repository 'Miafetta/hikari-android'."
    }

    $tagName = "v$Version"

    $modeFlags = @(
        if ($WhatIf) { 'WhatIf' }
        if ($VerifyOnly) { 'VerifyOnly' }
        if ($DraftOnly) { 'DraftOnly' }
        if ($Publish) { 'Publish' }
    )
    if ($modeFlags.Count -gt 1) {
        throw "Conflicting mode switches specified ($($modeFlags -join ', ')). Specify at most one of -WhatIf, -VerifyOnly, -DraftOnly, or -Publish."
    }
    $effectiveMode = if ($modeFlags.Count -eq 1) { $modeFlags[0] } else { 'WhatIf' }
    $defaultedToWhatIf = ($modeFlags.Count -eq 0)

    if ($effectiveMode -ne 'Publish' -and -not [string]::IsNullOrWhiteSpace($ReleaseId)) {
        throw "-ReleaseId is only supported with -Publish (current mode: $effectiveMode)."
    }
    if ($effectiveMode -eq 'Publish' -and $ReleaseId -notmatch '^\d+$') {
        throw "-Publish requires a numeric -ReleaseId from a verified draft release."
    }

    $resolvedRepoRoot = if (-not [string]::IsNullOrWhiteSpace($RepoRoot)) {
        (Resolve-Path -LiteralPath $RepoRoot).ProviderPath
    } else {
        (Resolve-Path -LiteralPath (Split-Path -Parent $PSScriptRoot)).ProviderPath
    }

    $resolvedOutputRoot = if (-not [string]::IsNullOrWhiteSpace($OutputRoot)) {
        $OutputRoot
    } else {
        Join-Path $resolvedRepoRoot 'release-artifacts'
    }

    $resolvedVerifyScript = if (-not [string]::IsNullOrWhiteSpace($VerifyScriptPath)) {
        (Resolve-Path -LiteralPath $VerifyScriptPath).ProviderPath
    } else {
        (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot 'Verify-Release.ps1')).ProviderPath
    }

    $resolvedApkCandidate = if (-not [string]::IsNullOrWhiteSpace($ApkPath)) {
        $ApkPath
    } else {
        Join-Path $resolvedRepoRoot 'app\build\outputs\apk\release\app-release.apk'
    }

    # Read-only parse versionCode from app/build.gradle.kts if not supplied
    $resolvedVersionCode = $ExpectedVersionCode
    if ($resolvedVersionCode -le 0) {
        $gradlePath = Join-Path $resolvedRepoRoot 'app\build.gradle.kts'
        if (Test-Path -LiteralPath $gradlePath -PathType Leaf) {
            $gradleText = [System.IO.File]::ReadAllText($gradlePath, [System.Text.Encoding]::UTF8)
            $vcMatch = [regex]::Match($gradleText, '(?m)^\s*versionCode\s*=\s*(\d+)\b')
            if ($vcMatch.Success) {
                $resolvedVersionCode = [int]$vcMatch.Groups[1].Value
            }
        }
    }

    # Read-only Git checks
    $originRes = Invoke-ExternalCommand -Executable $GitPath -Arguments @('-C', $resolvedRepoRoot, 'remote', 'get-url', 'origin')
    if ($originRes.ExitCode -ne 0) {
        throw "Failed to read git origin remote URL (exit $($originRes.ExitCode)): $($originRes.Stderr)"
    }
    $originUrlRaw = $originRes.Stdout.Trim()
    $sanitizedOriginUrl = $originUrlRaw -replace '(https?://)[^/@\s]+@', '$1***@'
    if ($originUrlRaw -notmatch '(?i)github\.com[:/]Miafetta/hikari-android(\.git)?$') {
        throw "Git origin remote URL does not match github.com/Miafetta/hikari-android: '$sanitizedOriginUrl'"
    }

    $headRes = Invoke-ExternalCommand -Executable $GitPath -Arguments @('-C', $resolvedRepoRoot, 'rev-parse', 'HEAD')
    if ($headRes.ExitCode -ne 0) {
        throw "Failed to resolve git HEAD SHA (exit $($headRes.ExitCode)): $($headRes.Stderr)"
    }
    $headSha = $headRes.Stdout.Trim().ToLowerInvariant()
    if ($headSha -notmatch '^[0-9a-f]{40}$') {
        throw "Unexpected git HEAD SHA format: '$headSha'"
    }

    if (-not [string]::IsNullOrWhiteSpace($BuildSha)) {
        $normalizedBuildSha = $BuildSha.Trim().ToLowerInvariant()
        if ($normalizedBuildSha -notmatch '^[0-9a-f]{40}$') {
            throw "BuildSha must be a full 40-character hex SHA: '$BuildSha'"
        }
        if ($normalizedBuildSha -cne $headSha) {
            throw "Provided BuildSha '$normalizedBuildSha' does not match repository HEAD '$headSha'."
        }
    }
    $resolvedBuildSha = $headSha

    $headTsRes = Invoke-ExternalCommand -Executable $GitPath -Arguments @('-C', $resolvedRepoRoot, 'show', '-s', '--format=%ct', 'HEAD')
    if ($headTsRes.ExitCode -ne 0) {
        throw "Failed to read HEAD commit timestamp (exit $($headTsRes.ExitCode)): $($headTsRes.Stderr)"
    }
    $headCommitTimestamp = [long]$headTsRes.Stdout.Trim()

    if ($effectiveMode -in @('DraftOnly', 'Publish')) {
        $statusRes = Invoke-ExternalCommand -Executable $GitPath -Arguments @('-C', $resolvedRepoRoot, 'status', '--porcelain')
        if ($statusRes.ExitCode -ne 0) {
            throw "Failed to check git working tree status (exit $($statusRes.ExitCode)): $($statusRes.Stderr)"
        }
        if (-not [string]::IsNullOrWhiteSpace($statusRes.Stdout)) {
            throw 'Git working tree is not clean. Commit or stash changes before running -DraftOnly or -Publish.'
        }
    }

    $resolvedPrevTag = $PrevTag.Trim()
    if ([string]::IsNullOrWhiteSpace($resolvedPrevTag)) {
        $tagsRes = Invoke-ExternalCommand -Executable $GitPath -Arguments @('-C', $resolvedRepoRoot, 'tag', '--merged', 'HEAD', '--list', 'v*', '--sort=-v:refname')
        if ($tagsRes.ExitCode -eq 0) {
            foreach ($candidateTag in @($tagsRes.StdoutLines)) {
                $trimmedTag = $candidateTag.Trim()
                if (-not [string]::IsNullOrWhiteSpace($trimmedTag) -and $trimmedTag -cne $tagName) {
                    $resolvedPrevTag = $trimmedTag
                    break
                }
            }
        }
    }

    $expectedAssetNames = @(
        "hikari-android-v$Version.apk",
        'app-release.apk',
        'Hikari.apk'
    )
    $stageDirName = "$tagName-" + $resolvedBuildSha.Substring(0, 8)
    $stageDir = Join-Path $resolvedOutputRoot $stageDirName

    # Strictly read-only -WhatIf mode
    if ($effectiveMode -eq 'WhatIf') {
        if ($defaultedToWhatIf) {
            Write-Output 'Notice: No execution mode switch specified; defaulting to read-only -WhatIf dry-run.'
        }
        $apkExists = Test-Path -LiteralPath $resolvedApkCandidate -PathType Leaf
        $apkFreshness = if ($apkExists) {
            $item = Get-Item -LiteralPath $resolvedApkCandidate
            $mtime = [DateTimeOffset]::new($item.LastWriteTimeUtc).ToUnixTimeSeconds()
            if ($mtime -ge $headCommitTimestamp) { 'present (fresh relative to HEAD)' } else { 'present (STALE: older than HEAD commit)' }
        } else {
            'missing'
        }

        Write-Output '=== Publish-Release Dry-Run Plan (Read-Only) ==='
        Write-Output "  Repository       : $Repo"
        Write-Output "  Origin Remote    : $sanitizedOriginUrl"
        Write-Output "  Target Tag       : $tagName"
        Write-Output "  Build Commit SHA : $resolvedBuildSha"
        Write-Output "  Previous Tag     : $(if ($resolvedPrevTag) { $resolvedPrevTag } else { '(none)' })"
        Write-Output "  Version Code     : $(if ($resolvedVersionCode -gt 0) { $resolvedVersionCode } else { '(not resolved)' })"
        Write-Output "  Candidate APK    : $apkFreshness"
        Write-Output "  Staging Dir      : $stageDirName"
        Write-Output "  Whitelisted APKs : $($expectedAssetNames -join ', ')"
        Write-Output ''
        Write-Output 'Prerequisite external push command (never executed by this script):'
        Write-Output "  git push --atomic origin main refs/tags/$tagName"
        Write-Output ''
        Write-Output 'Planned commands for future authorized execution:'
        Write-Output "  1) Verify & stage locally : Verify-Release.ps1 + stage $($expectedAssetNames -join ', ')"
        Write-Output "  2) Create draft release   : gh release create $tagName <3 whitelisted APKs> --repo $Repo --draft --verify-tag --title `"Hikari $Version`" --notes-file release-notes.md"
        Write-Output "  3) Promote verified draft : gh release edit $tagName --repo $Repo --draft=false --latest"
        exit 0
    }

    # All non-WhatIf modes require trusted cert, positive versionCode, and fresh candidate APK
    if ([string]::IsNullOrWhiteSpace($TrustedCertSha256)) {
        throw 'TrustedCertSha256 is required for -VerifyOnly, -DraftOnly, and -Publish.'
    }
    if ($resolvedVersionCode -le 0) {
        throw 'ExpectedVersionCode must be > 0 (pass -ExpectedVersionCode or ensure app/build.gradle.kts defines versionCode).'
    }
    if (-not (Test-Path -LiteralPath $resolvedApkCandidate -PathType Leaf)) {
        throw "Candidate APK does not exist: $resolvedApkCandidate"
    }
    $resolvedApkFullPath = (Resolve-Path -LiteralPath $resolvedApkCandidate).ProviderPath
    $apkFileInfo = Get-Item -LiteralPath $resolvedApkFullPath
    $apkMtimeUnix = [DateTimeOffset]::new($apkFileInfo.LastWriteTimeUtc).ToUnixTimeSeconds()
    if ($apkMtimeUnix -lt $headCommitTimestamp) {
        throw "Candidate APK is stale (modified at $apkMtimeUnix < HEAD commit timestamp $headCommitTimestamp). Rebuild release APK from HEAD before continuing."
    }

    # Verify candidate APK read-only via Verify-Release.ps1
    $candidateVerification = Invoke-VerifyReleaseScript `
        -ScriptPath $resolvedVerifyScript `
        -CandidateApk $resolvedApkFullPath `
        -VersionName $Version `
        -VersionCode $resolvedVersionCode `
        -AppId $ExpectedAppId `
        -TrustedCert $TrustedCertSha256 `
        -CommitSha $resolvedBuildSha

    $expectedApkSizeBytes = [long]$candidateVerification.ApkSizeBytes
    $expectedApkSha256 = [string]$candidateVerification.ApkSha256
    $verifiedCertSha256 = [string]$candidateVerification.SigningCertSha256

    if ($effectiveMode -in @('VerifyOnly', 'DraftOnly')) {
        New-Item -ItemType Directory -Path $stageDir -Force | Out-Null

        $versionedPath = Join-Path $stageDir $expectedAssetNames[0]
        $fixedPath = Join-Path $stageDir $expectedAssetNames[1]
        $aliasPath = Join-Path $stageDir $expectedAssetNames[2]

        Copy-Item -LiteralPath $resolvedApkFullPath -Destination $versionedPath -Force
        Copy-Item -LiteralPath $resolvedApkFullPath -Destination $fixedPath -Force
        Copy-Item -LiteralPath $resolvedApkFullPath -Destination $aliasPath -Force

        # Re-verify candidate + all 3 staged copies byte-identically
        $null = Invoke-VerifyReleaseScript `
            -ScriptPath $resolvedVerifyScript `
            -CandidateApk $resolvedApkFullPath `
            -VersionName $Version `
            -VersionCode $resolvedVersionCode `
            -AppId $ExpectedAppId `
            -TrustedCert $TrustedCertSha256 `
            -CommitSha $resolvedBuildSha `
            -AliasFiles @($versionedPath, $fixedPath, $aliasPath)

        # Generate checksums.sha256
        $checksumLines = @(
            foreach ($name in $expectedAssetNames) {
                "$expectedApkSha256  $name"
            }
        )
        $checksumsPath = Join-Path $stageDir 'checksums.sha256'
        Write-Utf8NoBomFile -Path $checksumsPath -Content ($checksumLines -join "`n")

        # Read real git log commits for release notes
        $logRange = if (-not [string]::IsNullOrWhiteSpace($resolvedPrevTag)) {
            "$resolvedPrevTag..$resolvedBuildSha"
        } else {
            $resolvedBuildSha
        }
        $logRes = Invoke-ExternalCommand -Executable $GitPath -Arguments @(
            '-C', $resolvedRepoRoot, 'log', '--no-merges', '--pretty=format:%h %s', $logRange
        )
        if ($logRes.ExitCode -ne 0) {
            throw "Failed to collect git commit log for '$logRange' (exit $($logRes.ExitCode)): $($logRes.Stderr)"
        }
        $commitLines = @($logRes.StdoutLines | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })

        $notesContent = Build-ReleaseNotesMarkdown `
            -VersionName $Version `
            -VersionCode $resolvedVersionCode `
            -AppId $ExpectedAppId `
            -Tag $tagName `
            -ApkSha256 $expectedApkSha256 `
            -ApkSizeBytes $expectedApkSizeBytes `
            -SigningCertSha256 $verifiedCertSha256 `
            -CommitSha $resolvedBuildSha `
            -PreviousTag $resolvedPrevTag `
            -CommitLines $commitLines `
            -ExecutedChecks $VerifiedChecks

        $notesPath = Join-Path $stageDir 'release-notes.md'
        Write-Utf8NoBomFile -Path $notesPath -Content $notesContent

        $checklistContent = Build-VerificationChecklistMarkdown `
            -VersionName $Version `
            -VersionCode $resolvedVersionCode `
            -AppId $ExpectedAppId `
            -Tag $tagName `
            -ApkSha256 $expectedApkSha256 `
            -ApkSizeBytes $expectedApkSizeBytes `
            -SigningCertSha256 $verifiedCertSha256 `
            -CommitSha $resolvedBuildSha

        $checklistPath = Join-Path $stageDir 'verification-checklist.md'
        Write-Utf8NoBomFile -Path $checklistPath -Content $checklistContent

        if ($effectiveMode -eq 'VerifyOnly') {
            Write-Output 'VerifyOnly PASSED (zero remote actions performed)'
            Write-Output "  Output Directory          : $stageDir"
            Write-Output "  Version                   : $Version ($resolvedVersionCode)"
            Write-Output "  APK SHA-256               : $expectedApkSha256"
            Write-Output "  Signing Certificate SHA256: $verifiedCertSha256"
            Write-Output "  Build Commit SHA          : $resolvedBuildSha"
            Write-Output "  Staged APKs               : $($expectedAssetNames -join ', ')"
            exit 0
        }

        # DraftOnly mode
        Assert-RemoteTagMatchesCommit -GitExecutable $GitPath -RepositoryRoot $resolvedRepoRoot -Tag $tagName -ExpectedSha $resolvedBuildSha

        $listBeforeRes = Invoke-ExternalCommand -Executable $GhPath -Arguments @('api', "repos/$Repo/releases?per_page=100")
        if ($listBeforeRes.ExitCode -ne 0) {
            throw "Failed to list existing GitHub releases (exit $($listBeforeRes.ExitCode)): $($listBeforeRes.Stderr)"
        }
        $existingReleases = @(
            if (-not [string]::IsNullOrWhiteSpace($listBeforeRes.Stdout)) {
                $parsed = $listBeforeRes.Stdout | ConvertFrom-Json
                if ($null -ne $parsed) { $parsed }
            }
        )
        $conflicting = @($existingReleases | Where-Object { [string]$_.tag_name -ceq $tagName })
        if ($conflicting.Count -gt 0) {
            $firstConflict = $conflicting[0]
            $kind = if ([bool]$firstConflict.draft) { 'draft' } else { 'published release' }
            throw "A GitHub $kind already exists for tag '$tagName' (id=$($firstConflict.id)). Refusing to duplicate or overwrite."
        }

        $createRes = Invoke-ExternalCommand -Executable $GhPath -Arguments @(
            'release', 'create', $tagName,
            $versionedPath, $fixedPath, $aliasPath,
            '--repo', $Repo,
            '--draft',
            '--verify-tag',
            '--title', "Hikari $Version",
            '--notes-file', $notesPath
        )
        if ($createRes.ExitCode -ne 0) {
            throw "gh release create failed (exit $($createRes.ExitCode)): $($createRes.Stderr)"
        }

        $listAfterRes = Invoke-ExternalCommand -Executable $GhPath -Arguments @('api', "repos/$Repo/releases?per_page=100")
        if ($listAfterRes.ExitCode -ne 0) {
            throw "Failed to re-query GitHub releases after draft creation (exit $($listAfterRes.ExitCode)): $($listAfterRes.Stderr)"
        }
        $releasesAfter = @(
            if (-not [string]::IsNullOrWhiteSpace($listAfterRes.Stdout)) {
                $parsed = $listAfterRes.Stdout | ConvertFrom-Json
                if ($null -ne $parsed) { $parsed }
            }
        )
        $matchingDrafts = @($releasesAfter | Where-Object { [string]$_.tag_name -ceq $tagName -and [bool]$_.draft })
        if ($matchingDrafts.Count -ne 1) {
            throw "Expected exactly 1 draft release for tag '$tagName' after creation, found $($matchingDrafts.Count)."
        }

        $createdDraft = $matchingDrafts[0]
        $draftId = [string]$createdDraft.id
        if ($draftId -notmatch '^\d+$') {
            throw "Invalid draft release ID returned by GitHub API: '$draftId'"
        }

        Assert-ReleaseAssetsVerified `
            -Assets @($createdDraft.assets) `
            -ExpectedFileNames $expectedAssetNames `
            -ExpectedSizeBytes $expectedApkSizeBytes `
            -ExpectedSha256 $expectedApkSha256 `
            -GhExecutable $GhPath `
            -Tag $tagName `
            -Repository $Repo

        Write-Output 'DraftOnly PASSED'
        Write-Output "  Draft Release ID          : $draftId"
        Write-Output "  Tag                       : $tagName"
        Write-Output "  APK SHA-256               : $expectedApkSha256"
        Write-Output "  Signing Certificate SHA256: $verifiedCertSha256"
        Write-Output "  Build Commit SHA          : $resolvedBuildSha"
        Write-Output "  Resume Publish Command    : pwsh -File tools/Publish-Release.ps1 -Version $Version -Publish -ReleaseId $draftId -TrustedCertSha256 <trusted-cert-sha256>"
        exit 0
    }

    # Publish mode
    Assert-RemoteTagMatchesCommit -GitExecutable $GitPath -RepositoryRoot $resolvedRepoRoot -Tag $tagName -ExpectedSha $resolvedBuildSha

    $targetRes = Invoke-ExternalCommand -Executable $GhPath -Arguments @('api', "repos/$Repo/releases/$ReleaseId")
    if ($targetRes.ExitCode -ne 0) {
        throw "Failed to fetch release ID '$ReleaseId' (exit $($targetRes.ExitCode)): $($targetRes.Stderr)"
    }
    $targetRelease = $targetRes.Stdout | ConvertFrom-Json
    if ([string]$targetRelease.id -cne $ReleaseId) {
        throw "Fetched release ID mismatch: expected '$ReleaseId', got '$($targetRelease.id)'."
    }
    if ([string]$targetRelease.tag_name -cne $tagName) {
        throw "Release ID '$ReleaseId' targets tag '$($targetRelease.tag_name)', expected '$tagName'."
    }
    if (-not [bool]$targetRelease.draft) {
        throw "Release ID '$ReleaseId' for tag '$tagName' is already published (draft=false). Refusing duplicate publish."
    }

    $allRelRes = Invoke-ExternalCommand -Executable $GhPath -Arguments @('api', "repos/$Repo/releases?per_page=100")
    if ($allRelRes.ExitCode -ne 0) {
        throw "Failed to list releases before publish (exit $($allRelRes.ExitCode)): $($allRelRes.Stderr)"
    }
    $allReleases = @(
        if (-not [string]::IsNullOrWhiteSpace($allRelRes.Stdout)) {
            $parsed = $allRelRes.Stdout | ConvertFrom-Json
            if ($null -ne $parsed) { $parsed }
        }
    )
    $otherSameTagReleases = @(
        $allReleases | Where-Object {
            [string]$_.tag_name -ceq $tagName -and ([string]$_.id -cne $ReleaseId)
        }
    )
    if ($otherSameTagReleases.Count -gt 0) {
        $otherKind = if ([bool]$otherSameTagReleases[0].draft) { 'draft' } else { 'published release' }
        throw "Another GitHub $otherKind already exists for tag '$tagName' (id=$($otherSameTagReleases[0].id)). Refusing ambiguous publish."
    }

    # Pre-publish asset verification
    Assert-ReleaseAssetsVerified `
        -Assets @($targetRelease.assets) `
        -ExpectedFileNames $expectedAssetNames `
        -ExpectedSizeBytes $expectedApkSizeBytes `
        -ExpectedSha256 $expectedApkSha256 `
        -GhExecutable $GhPath `
        -Tag $tagName `
        -Repository $Repo

    $editRes = Invoke-ExternalCommand -Executable $GhPath -Arguments @(
        'release', 'edit', $tagName,
        '--repo', $Repo,
        '--draft=false',
        '--latest'
    )
    if ($editRes.ExitCode -ne 0) {
        throw "gh release edit failed while publishing '$tagName' (exit $($editRes.ExitCode)): $($editRes.Stderr)"
    }

    # Post-publish verification
    $publishedRes = Invoke-ExternalCommand -Executable $GhPath -Arguments @('api', "repos/$Repo/releases/$ReleaseId")
    if ($publishedRes.ExitCode -ne 0) {
        throw "Failed to verify published release '$ReleaseId' (exit $($publishedRes.ExitCode)): $($publishedRes.Stderr)"
    }
    $publishedRelease = $publishedRes.Stdout | ConvertFrom-Json
    if ([bool]$publishedRelease.draft) {
        throw "Release '$ReleaseId' is still marked as draft after publish."
    }
    if ([string]$publishedRelease.tag_name -cne $tagName) {
        throw "Published release tag mismatch: expected '$tagName', got '$($publishedRelease.tag_name)'."
    }
    $htmlUrlProp = $publishedRelease.PSObject.Properties['html_url']
    $htmlUrl = if ($null -ne $htmlUrlProp -and $null -ne $htmlUrlProp.Value) { [string]$htmlUrlProp.Value } else { '' }
    if ([string]::IsNullOrWhiteSpace($htmlUrl)) {
        throw "Published release '$ReleaseId' returned empty html_url."
    }

    Assert-ReleaseAssetsVerified `
        -Assets @($publishedRelease.assets) `
        -ExpectedFileNames $expectedAssetNames `
        -ExpectedSizeBytes $expectedApkSizeBytes `
        -ExpectedSha256 $expectedApkSha256 `
        -GhExecutable $GhPath `
        -Tag $tagName `
        -Repository $Repo

    $latestRes = Invoke-ExternalCommand -Executable $GhPath -Arguments @('api', "repos/$Repo/releases/latest")
    if ($latestRes.ExitCode -ne 0) {
        throw "Failed to verify /releases/latest after publish (exit $($latestRes.ExitCode)): $($latestRes.Stderr)"
    }
    $latestRelease = $latestRes.Stdout | ConvertFrom-Json
    if ([string]$latestRelease.id -cne $ReleaseId -or [string]$latestRelease.tag_name -cne $tagName) {
        throw "Latest release mismatch after publish: expected id=$ReleaseId tag=$tagName, got id=$($latestRelease.id) tag=$($latestRelease.tag_name)."
    }

    Write-Output 'Publish PASSED'
    Write-Output "  Release URL               : $htmlUrl"
    Write-Output "  Release ID                : $ReleaseId"
    Write-Output "  Tag                       : $tagName"
    Write-Output "  APK SHA-256               : $expectedApkSha256"
    Write-Output "  Signing Certificate SHA256: $verifiedCertSha256"
    Write-Output "  Build Commit SHA          : $resolvedBuildSha"
    Write-Output "  Verified Assets           : $($expectedAssetNames -join ', ')"
    exit 0
} catch {
    [Console]::Error.WriteLine("Publish-Release FAILED: $($_.Exception.Message)")
    exit 1
}
