[CmdletBinding()]
param(
    [string]$ChapterId = "event-80639",
    [string]$Version = "",
    [string]$Node = "",
    [string]$Output = "",
    [string]$BaseUrl = "https://cdn.fgogotran.com",
    [string]$MinimumAppVersion = "",
    [string]$S3Uri = "",
    [string]$AwsCli = "aws",
    [string]$CloudFrontDistributionId = "",
    [switch]$SkipVerify,
    [switch]$SkipBuild,
    # Verify existing files only. Publishing after review must not repackage the version.
    [switch]$UseStaged,
    # Explicitly regenerate the catalog and the owner-managed announcement board.
    [switch]$CatalogOnly,
    # Only update the selected chapter's labels in the shared catalog.
    [switch]$CatalogMetadataOnly,
    # Local releases are retained. S3 cleanup requires a verified full publish.
    [switch]$KeepOldReleases,
    [switch]$PruneOldReleases
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$Packager = Join-Path $RepoRoot "story_builder\package-story-release.mjs"
$NoCacheControl = "no-cache, no-store, must-revalidate, max-age=0, s-maxage=0"
$CatalogPath = "story/latest/catalog.json"
$FullRelease = -not ($CatalogOnly -or $CatalogMetadataOnly)

if ($CatalogMetadataOnly -and (-not $PSBoundParameters.ContainsKey('ChapterId') -or $CatalogOnly)) {
    throw "Use -CatalogMetadataOnly with an explicit -ChapterId and without -CatalogOnly."
}
if (-not $FullRelease -and ($Version -or $SkipBuild)) {
    throw "Only full chapter releases accept -Version or -SkipBuild."
}
if ($UseStaged -and ($SkipBuild -or $MinimumAppVersion -or
    ($FullRelease -and (-not $PSBoundParameters.ContainsKey('ChapterId') -or $Version -notmatch '^\d{4}\.\d{2}\.\d{2}\.\d+$')))) {
    throw "-UseStaged requires explicit -ChapterId and -Version for a full pack, without -SkipBuild or -MinimumAppVersion."
}
if ($PruneOldReleases -and (-not $FullRelease -or -not $S3Uri -or $KeepOldReleases -or $SkipVerify)) {
    throw "-PruneOldReleases requires a verified full upload without -KeepOldReleases."
}
if ($ChapterId -cnotmatch '^[a-z0-9][a-z0-9-]*$') { throw "Invalid chapter ID." }
if ($S3Uri) {
    if ($S3Uri -notmatch '^s3://[^/\s]+') { throw "S3Uri must start with s3://your-bucket" }
    if (-not (Get-Command $AwsCli -ErrorAction SilentlyContinue)) { throw "AWS CLI not found: $AwsCli" }
}
if (-not $Node) { $Node = (Get-Command node -CommandType Application | Select-Object -First 1).Source }
if (-not $Output) { $Output = Join-Path $RepoRoot "release\cdn" }

function Assert-ExitCode {
    param([string]$Step)
    if ($LASTEXITCODE -ne 0) { throw "$Step failed with exit code $LASTEXITCODE." }
}

function Get-StoryFileHash {
    param([string]$Path)
    $Sha = [Security.Cryptography.SHA256]::Create()
    $InputStream = [IO.File]::OpenRead((Resolve-Path -LiteralPath $Path).Path)
    try { return [BitConverter]::ToString($Sha.ComputeHash($InputStream)).Replace('-', '') }
    finally { $InputStream.Dispose(); $Sha.Dispose() }
}

function Get-StoryCdnText {
    param([string]$Path)
    $Url = "$($BaseUrl.TrimEnd('/'))/$($Path)?verify=$([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds())"
    $Response = Invoke-WebRequest -Uri $Url -TimeoutSec 30 -UseBasicParsing -Headers @{
        "Cache-Control" = $NoCacheControl
        "Pragma" = "no-cache"
    }
    # Windows PowerShell 5 can misdecode JSON with non-ASCII labels if no charset is advertised.
    return [Text.Encoding]::UTF8.GetString($Response.RawContentStream.ToArray())
}

function Get-StoryIndex {
    param($Document)
    if ($Document.schemaVersion -ne 1 -or $Document.chapters -isnot [array]) {
        throw "Missing or unsupported catalog schema."
    }
    $Index = @{}
    foreach ($Row in $Document.chapters) {
        if (-not $Row.chapterId -or $Index.ContainsKey($Row.chapterId)) {
            throw "Missing or duplicate chapter ID in catalog."
        }
        $Index[$Row.chapterId] = $Row
    }
    return $Index
}

function Get-StoryFields {
    param($Row, [string[]]$Ignore)
    $Fields = [ordered]@{}
    foreach ($Name in ($Row.PSObject.Properties.Name | Sort-Object)) {
        if ($Name -notin $Ignore) { $Fields[$Name] = $Row.$Name }
    }
    return ConvertTo-Json -InputObject $Fields -Depth 20 -Compress
}

function Assert-StoryBaseline {
    param([string]$Before, [string]$Candidate, [string]$PackedVersion)
    $Live = $Before | ConvertFrom-Json
    $New = $Candidate | ConvertFrom-Json
    $OldRows = Get-StoryIndex $Live
    $NewRows = Get-StoryIndex $New
    if ($CatalogMetadataOnly -and ((Get-StoryFields $Live @('generatedAt', 'chapters')) -cne
        (Get-StoryFields $New @('generatedAt', 'chapters')))) {
        throw "Metadata update changed catalog headers."
    }
    if (-not $CatalogOnly -and -not $NewRows[$ChapterId].available) {
        throw "No available release for $ChapterId."
    }
    if ($FullRelease -and ($NewRows[$ChapterId].contentVersion -cne $PackedVersion)) {
        throw "Packaged version differs from catalog."
    }

    foreach ($Id in $OldRows.Keys) {
        if (-not $NewRows.ContainsKey($Id)) { throw "Catalog would remove $Id." }
        $Old = $OldRows[$Id]
        $Next = $NewRows[$Id]
        if ($FullRelease -and $Id -ceq $ChapterId) {
            if ($Old.available -and [version]$PackedVersion -le [version]$Old.contentVersion) {
                throw "Refusing to overwrite or roll back live version for $Id."
            }
            continue
        }
        # This command never uploads the other chapters' DBs.
        if ($Next.contentVersion -cne $Old.contentVersion) { throw "Unpublished version change for $Id." }
        if ($Next.dbSha256 -cne $Old.dbSha256) { throw "SHA-256 conflict for $Id." }
        $Ignore = @()
        if ($CatalogOnly -or ($CatalogMetadataOnly -and $Id -ceq $ChapterId)) {
            $Ignore = @('titles', 'latest', 'translatedThrough')
        }
        if ((Get-StoryFields $Old $Ignore) -cne (Get-StoryFields $Next $Ignore)) {
            throw "Unexpected catalog change for $Id."
        }
    }
    foreach ($Id in $NewRows.Keys) {
        if (-not $OldRows.ContainsKey($Id) -and -not ($FullRelease -and $Id -ceq $ChapterId)) {
            throw "No live chapter for $Id."
        }
    }
}

function Update-StoryCdnInvalidation {
    param([string[]]$Paths)
    if (-not $CloudFrontDistributionId) {
        Write-Warning "No distribution ID supplied. Edge caches may still serve old files."
        return
    }
    $InvalidationId = & $AwsCli cloudfront create-invalidation --distribution-id $CloudFrontDistributionId --paths @Paths --query "Invalidation.Id" --output text
    Assert-ExitCode "Create CloudFront invalidation"
    if ($InvalidationId) {
        & $AwsCli cloudfront wait invalidation-completed --distribution-id $CloudFrontDistributionId --id $InvalidationId
        Assert-ExitCode "Wait for CloudFront invalidation"
    }
}

function Remove-OldStoryReleases {
    param([string]$ContentVersion)
    $Prefix = "$($S3Uri.TrimEnd('/'))/story/$ChapterId/releases/"
    $Listing = & $AwsCli s3 ls $Prefix
    Assert-ExitCode "List story release prefixes"
    foreach ($Line in @($Listing)) {
        if ($Line -match 'PRE\s+(\d{4}\.\d{2}\.\d{2}\.\d+)/\s*$') {
            $Previous = $Matches[1]
            if ([version]$Previous -ge [version]$ContentVersion) { continue }
            & $AwsCli s3 rm "$Prefix$Previous/" --recursive
            Assert-ExitCode "Remove old story release $Previous"
        }
    }
}

Push-Location $RepoRoot
try {
    $PackageArgs = @('--out', $Output, '--base-url', $BaseUrl)
    if ($MinimumAppVersion) { $PackageArgs += @('--minimum-app-version', $MinimumAppVersion) }
    if ($CatalogOnly) {
        $PackageArgs += '--catalog-only'
    } elseif ($CatalogMetadataOnly) {
        $PackageArgs += @($ChapterId, '--catalog-metadata-only')
    } else {
        if (-not $SkipBuild -and -not $UseStaged) {
            & $Node (Join-Path $RepoRoot "story_builder\build-story-db.mjs") $ChapterId
            Assert-ExitCode "build-story-db"
        }
        $PackageArgs += @($ChapterId, '--keep-old-releases')
        if ($Version) { $PackageArgs += @('--version', $Version) }
    }

    $PackedVersion = $Version
    if (-not $UseStaged) {
        $Report = & $Node $Packager @PackageArgs
        Assert-ExitCode "Package story release"
        $Result = ($Report | Out-String) | ConvertFrom-Json
        if (-not $Result.ok) { throw "Packaging failed." }
        if ($FullRelease) { $PackedVersion = $Result.version }
    }
    & $Node $Packager @PackageArgs --check
    Assert-ExitCode "Check story release"

    $Uploads = [ordered]@{}
    $JsonType = 'application/json; charset=utf-8'
    if ($FullRelease) {
        if ($PackedVersion -notmatch '^\d{4}\.\d{2}\.\d{2}\.\d+$') { throw "Invalid packed version." }
        $Prefix = "story/$ChapterId/releases/$PackedVersion"
        $Uploads["$Prefix/story.db"] = 'application/octet-stream'
        $Uploads["$Prefix/story.db.gz"] = 'application/gzip'
        $Uploads["$Prefix/story.db.sha256"] = 'text/plain; charset=utf-8'
        $Uploads["story/$ChapterId/latest.json"] = $JsonType
    } elseif ($CatalogOnly) {
        $Uploads['story/latest/announcements.json'] = $JsonType
    }
    $Uploads[$CatalogPath] = $JsonType

    $Hashes = @{}
    Write-Host "Verified local files under $Output in upload order:"
    foreach ($Path in $Uploads.Keys) {
        if (-not (Test-Path -LiteralPath (Join-Path $Output $Path) -PathType Leaf)) { throw "Missing file: $Path" }
        $Hashes[$Path] = Get-StoryFileHash (Join-Path $Output $Path)
        Write-Host "  $Path  $($Hashes[$Path])"
    }
    if (-not $S3Uri) { return }

    $Catalog = [IO.File]::ReadAllText((Resolve-Path -LiteralPath (Join-Path $Output $CatalogPath)).Path)
    $Baseline = Get-StoryCdnText $CatalogPath
    Assert-StoryBaseline $Baseline $Catalog $PackedVersion

    $Mutable = @()
    foreach ($Path in $Uploads.Keys) {
        if ($Path.EndsWith('.json')) {
            $Mutable += "/$Path"
            if ($Uploads.Count -gt 1 -and (Get-StoryCdnText $CatalogPath) -cne $Baseline) {
                throw "Live catalog changed during upload. Stopping before $Path."
            }
        }
        if ((Get-StoryFileHash (Join-Path $Output $Path)) -cne $Hashes[$Path]) {
            throw "Staged file changed during publication: $Path"
        }
        & $AwsCli s3 cp (Join-Path $Output $Path) "$($S3Uri.TrimEnd('/'))/$Path" --content-type $Uploads[$Path] --cache-control $NoCacheControl
        Assert-ExitCode "Upload $Path"
    }

    Update-StoryCdnInvalidation $Mutable
    if ($SkipVerify) { Write-Warning "Live verification skipped."; return }

    # Match the entire published JSON, including every chapter, version, hash and localized label.
    foreach ($Path in $Mutable) {
        $Relative = $Path.TrimStart('/')
        $Expected = [IO.File]::ReadAllText((Resolve-Path -LiteralPath (Join-Path $Output $Relative)).Path)
        if ((Get-StoryCdnText $Relative) -cne $Expected) { throw "Live JSON mismatch for $Relative." }
        Write-Host "Verified live $Relative"
    }
    if ($PruneOldReleases) { Remove-OldStoryReleases $PackedVersion }
}
finally {
    Pop-Location
}
