[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$Version,
    [Parameter(Mandatory)][string]$Apk,
    [Parameter(Mandatory)][string]$ServerPublish,
    [Parameter(Mandatory)][string]$OutputDirectory,
    [Parameter(Mandatory)][string]$AndroidBuildTools,
    [string]$Java='java'
)
$ErrorActionPreference='Stop'
$apkPath=(Get-Item -LiteralPath $Apk).FullName
$server=(Get-Item -LiteralPath $ServerPublish).FullName
$tools=(Get-Item -LiteralPath $AndroidBuildTools).FullName
$expected=(Get-Content -LiteralPath "$PSScriptRoot/../android-phone/release-certificate.sha256" -Raw).Trim()
$certs=& $Java -jar "$tools/lib/apksigner.jar" verify --print-certs $apkPath
if ($LASTEXITCODE -or @($certs -match '^Signer #\d+ certificate SHA-256 digest:').Count -ne 1 -or $certs -notcontains "Signer #1 certificate SHA-256 digest: $expected") { throw 'Unexpected APK signing certificate.' }
$metadata=& "$tools/aapt2.exe" dump badging $apkPath
if ($LASTEXITCODE -or $metadata -contains 'application-debuggable' -or $metadata[0] -notmatch ("^package: name='app\.wispel\.phone' versionCode='[1-9]\d*' versionName='"+[regex]::Escape($Version)+"'")) { throw 'Unexpected APK package, build mode, or version.' }
$serverVersion=(Get-Item -LiteralPath "$server/Wispel.dll").VersionInfo.ProductVersion.Split('+')[0]
if ($serverVersion -ne $Version -or !(Test-Path -LiteralPath "$server/Update-Wispel.ps1")) { throw 'Server package/version mismatch.' }
$forbidden=Get-ChildItem -LiteralPath $server -Recurse -Force | Where-Object { $_.Extension -in '.pfx','.p12','.p8','.jks' -or $_.Name -match '^(server\.json|wispel\.db.*)$' -or $_.Attributes -band [IO.FileAttributes]::ReparsePoint }
if ($forbidden) {throw 'Publish directory contains private data or a linked file.'}
$target=[IO.Path]::GetFullPath($OutputDirectory)
if (Test-Path -LiteralPath $target) { throw 'Use a new output directory. Existing release files are immutable.' }
$stage=Join-Path ([IO.Directory]::GetParent($target).FullName) ('.wispel-pack-'+[guid]::NewGuid().ToString('N'))
$null=New-Item -ItemType Directory -Path $stage -ErrorAction Stop
try {
    $apkName="wispel-$Version.apk"
    $zipName="wispel-$Version-windows-x64.zip"
    Copy-Item -LiteralPath $apkPath -Destination (Join-Path $stage $apkName)
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [IO.Compression.ZipFile]::CreateFromDirectory($server,(Join-Path $stage $zipName))
    $lines=foreach ($name in $apkName,$zipName) { (Get-FileHash -LiteralPath (Join-Path $stage $name)).Hash.ToLowerInvariant()+'  '+$name }
    [IO.File]::WriteAllLines((Join-Path $stage "wispel-$Version.sha256"),[string[]]$lines,[Text.UTF8Encoding]::new($false))
    [IO.Directory]::Move($stage,$target)
} finally {
    if ([IO.Directory]::Exists($stage)) {
        foreach ($name in $apkName,$zipName,"wispel-$Version.sha256") { if($name){ [IO.File]::Delete((Join-Path $stage $name)) } }
        [IO.Directory]::Delete($stage)
    }
}
