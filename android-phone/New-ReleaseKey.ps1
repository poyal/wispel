[CmdletBinding()]
param([string]$Keytool = 'keytool')
$ErrorActionPreference = 'Stop'
$project = (Get-Item -LiteralPath $PSScriptRoot).Parent.FullName
$dest = Join-Path $project '.signing'
if (Test-Path -LiteralPath $dest) { throw 'Signing directory already exists. Use the existing key.' }
if (Test-Path -LiteralPath (Join-Path $PSScriptRoot 'release-certificate.sha256')) { throw 'This app already has a release certificate. Restore the original .signing backup.' }
$null = Get-Command $Keytool -ErrorAction Stop
$stage = Join-Path $project ('.signing-' + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $stage
try {
    $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    & icacls.exe $stage /inheritance:r /grant:r ("*"+$sid+':(OI)(CI)F') '*S-1-5-18:(OI)(CI)F' | Out-Null
    if ($LASTEXITCODE) { throw 'Cannot secure signing directory' }
    $random = [byte[]]::new(36)
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($random) } finally { $rng.Dispose() }
    $pass = Join-Path $stage 'password'
    [IO.File]::WriteAllText($pass, [Convert]::ToBase64String($random))
    & $Keytool -genkeypair -storetype PKCS12 -keystore (Join-Path $stage 'wispel-release.p12') -storepass:file $pass -keypass:file $pass -alias wispel -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=Wispel Android Release'
    if ($LASTEXITCODE) { throw 'Key generation failed' }
    [IO.Directory]::Move($stage, $dest)
} finally {
    if ([IO.Directory]::Exists($stage)) {
        foreach ($file in 'password','wispel-release.p12') { [IO.File]::Delete((Join-Path $stage $file)) }
        [IO.Directory]::Delete($stage)
    }
}
