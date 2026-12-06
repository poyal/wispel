[CmdletBinding()]
param(
    [ValidateSet('Wispel','WispelQA')][string]$ServiceName = 'Wispel',
    [string]$InstallDirectory,
    [string]$DataDirectory,
    [string]$Archive,
    [ValidatePattern('^[0-9a-fA-F]{64}$')][string]$ExpectedSha256,
    [switch]$CheckOnly
)
$ErrorActionPreference = 'Stop'
$customPaths = $PSBoundParameters.ContainsKey('InstallDirectory')
$portable = $customPaths -and !$PSBoundParameters.ContainsKey('ServiceName')
if ($customPaths -ne $PSBoundParameters.ContainsKey('DataDirectory')) { throw 'Supply both installation and data directories.' }
if ([bool]$Archive -ne [bool]$ExpectedSha256) { throw 'A local ZIP requires its published SHA-256.' }
if (!$customPaths) {
    $InstallDirectory = Join-Path $env:ProgramFiles $ServiceName
    $DataDirectory = Join-Path $env:ProgramData $ServiceName
}
$bin = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($InstallDirectory).TrimEnd('\')
$data = (Get-Item -LiteralPath $DataDirectory).FullName
$exe = Join-Path $bin 'Wispel.exe'
$parent = [IO.Directory]::GetParent($bin).FullName
function Assert-PlainTree([string]$path) {
    $node = Get-Item -LiteralPath $path -Force
    if ($node.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Unexpected link: $path" }
    if ($node.PSIsContainer) {
        foreach ($child in (Get-ChildItem -LiteralPath $path -Force)) {
            if ($child.PSIsContainer -or ($child.Attributes -band [IO.FileAttributes]::ReparsePoint)) { Assert-PlainTree $child.FullName }
        }
    }
}
function Get-BuildVersion([string]$folder) {
    $file = Get-Item -LiteralPath (Join-Path $folder 'Wispel.dll')
    return [version]($file.VersionInfo.ProductVersion.Split('+')[0])
}
function Get-PortableProcess {
    @(Get-CimInstance Win32_Process -Filter "Name='Wispel.exe'" | Where-Object {
        $_.ExecutablePath -eq $exe -and $_.CommandLine -match ('(?i)\bserve\s+--home\s+"?' + [regex]::Escape($data) + '"?\s*$')
    })
}
function Stop-Relay {
    if (!$portable) { Stop-Service -Name $ServiceName -ErrorAction Stop; return }
    foreach ($proc in (Get-PortableProcess)) {
        $process = Get-Process -Id $proc.ProcessId
        $process.Kill()
        if (!$process.WaitForExit(15000)) { throw 'Server did not stop.' }
    }
}
function Start-Relay {
    if (!$portable) { Start-Service -Name $ServiceName; return }
    Start-Process -FilePath $exe -ArgumentList @('serve','--home',('"' + $data + '"')) -WindowStyle Hidden
}
function Is-RelayRunning {
    if ($portable) { return @(Get-PortableProcess).Count -gt 0 }
    return (Get-Service -Name $ServiceName).Status -eq 'Running'
}
function Remove-UpdateDirectory([string]$path) {
    if (![IO.Directory]::Exists($path)) { return }
    $entry=Get-Item -LiteralPath $path
    if ($entry.Parent.FullName -ne $parent -or $entry.Name -notmatch '^\.wispel-update-[0-9a-f]{32}$') { throw 'Unexpected staging directory.' }
    Assert-PlainTree $entry.FullName
    Remove-Item -LiteralPath $entry.FullName -Recurse -Force
}
function Save-LegacyDatabase([string]$workDir) {
    $dbFile=Join-Path $data 'wispel.db'
    if (!(Test-Path -LiteralPath $dbFile)) { return }
    Add-Type -AssemblyName System.Security
    $snapshot=Join-Path $workDir 'db-recovery'
    [IO.Directory]::CreateDirectory($snapshot) | Out-Null
    foreach ($name in @('wispel.db','wispel.db-wal','wispel.db-journal')) {
        $source=Join-Path $data $name
        if (!(Test-Path -LiteralPath $source)) { continue }
        Assert-PlainTree $source
        $plain=[IO.File]::ReadAllBytes($source)
        try {
            $wrapped=[Security.Cryptography.ProtectedData]::Protect($plain,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
            [IO.File]::WriteAllBytes((Join-Path $snapshot $name),$wrapped)
        } finally { [Array]::Clear($plain,0,$plain.Length) }
    }
    [IO.File]::WriteAllText((Join-Path $snapshot 'ready'),'ok')
}
function Restore-LegacyDatabase([string]$workDir) {
    $snapshot=Join-Path $workDir 'db-recovery'
    if (!(Test-Path -LiteralPath (Join-Path $snapshot 'ready'))) { return }
    Add-Type -AssemblyName System.Security
    foreach ($name in @('wispel.db','wispel.db-wal','wispel.db-shm','wispel.db-journal')) {
        $target=Join-Path $data $name
        $saved=Join-Path $snapshot $name
        if (Test-Path -LiteralPath $target) { Assert-PlainTree $target }
        if (Test-Path -LiteralPath $saved) {
            $plain=[Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($saved),$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
            try { [IO.File]::WriteAllBytes($target,$plain) } finally { [Array]::Clear($plain,0,$plain.Length) }
        } elseif (Test-Path -LiteralPath $target) { Remove-Item -LiteralPath $target -Force }
    }
}
function Restore-InterruptedUpdate([string]$journal) {
    if (!(Test-Path -LiteralPath $journal)) { return }
    $state=Get-Content -LiteralPath $journal -Raw | ConvertFrom-Json
    $dir=[IO.Path]::GetFullPath($state.work)
    if ($state.bin -ne $bin -or $state.data -ne $data -or $state.portable -ne $portable -or
        [IO.Path]::GetDirectoryName($dir) -ne $parent -or [IO.Path]::GetFileName($dir) -notmatch '^\.wispel-update-[0-9a-f]{32}$') { throw 'Recovery state does not match this installation.' }
    if ([IO.Directory]::Exists($dir)) { Assert-PlainTree $dir }
    $backup=Join-Path $dir 'previous'
    if ([IO.Directory]::Exists($backup) -and !(Test-Path -LiteralPath (Join-Path $dir 'healthy'))) {
        if ([IO.Directory]::Exists($bin)) {
            if (Is-RelayRunning) { Stop-Relay }
            [IO.Directory]::Move($bin,(Join-Path $dir 'failed'))
        }
        Restore-LegacyDatabase $dir
        [IO.Directory]::Move($backup,$bin)
    }
    if (!(Test-Path -LiteralPath $exe)) { throw 'Incomplete installation. Recovery files retained.' }
    if ($state.running -and !(Is-RelayRunning)) { Start-Relay; Assert-Healthy }
    Remove-UpdateDirectory $dir
    Remove-Item -LiteralPath $journal -Force
}
function Assert-Healthy {
    for ($attempt=0; $attempt -lt 6; $attempt++) {
        try {
            $raw = & $exe status --home $data 2>$null
            if ($LASTEXITCODE -eq 0 -and ($raw | ConvertFrom-Json).PSObject.Properties['devices']) { return }
        } catch { Write-Verbose $_.Exception.Message }
        Start-Sleep -Milliseconds 450
    }
    throw 'The updated server did not answer local status requests.'
}
if ($bin -eq $data -or $data.StartsWith($bin+'\',[StringComparison]::OrdinalIgnoreCase) -or $bin.StartsWith($data+'\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Separate installation and data directories are required.' }
if (!(Test-Path -LiteralPath (Join-Path $data 'server.json') -PathType Leaf)) { throw 'Existing Wispel data directory required.' }
$webRelease = $null
function Get-OnlineRelease {
    $api = 'https://api.github.com/repos/poyal/wispel/releases/latest'
    try { $release = Invoke-RestMethod -Uri $api -Headers @{'User-Agent'='Wispel-Updater'} -TimeoutSec 20 }
    catch { if ($_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq 404) { return }; throw }
    if ($release.draft -or $release.prerelease -or $release.tag_name -notmatch '^v(\d+\.\d+\.\d+)$') { throw 'Invalid release tag.' }
    $webRelease = [version]$Matches[1]
    $name = "wispel-$webRelease-windows-x64.zip"
    $base = "https://github.com/poyal/wispel/releases/download/v$webRelease"
    $assets = @($release.assets | Where-Object { $_.name -eq $name -and $_.state -eq 'uploaded' -and $_.browser_download_url -ceq "$base/$name" })
    if ($assets.Count -ne 1 -or $assets[0].digest -notmatch '^sha256:([0-9a-f]{64})$') { throw 'Missing release ZIP or GitHub digest.' }
    $ExpectedSha256 = $Matches[1]
    $sumName = "wispel-$webRelease.sha256"
    $sumAsset = @($release.assets | Where-Object { $_.name -eq $sumName -and $_.state -eq 'uploaded' -and $_.browser_download_url -ceq "$base/$sumName" })
    if ($sumAsset.Count -ne 1) { throw 'Missing release checksums.' }
    $sums = (Invoke-WebRequest -UseBasicParsing -Uri "$base/$sumName" -TimeoutSec 20).Content
    if ($sums -is [byte[]]) { $sums = [Text.Encoding]::UTF8.GetString($sums) }
    if (@($sums -split '\r?\n' | Where-Object { $_ -cmatch ('^'+$ExpectedSha256+' [ *]'+[regex]::Escape($name)+'$') }).Count -ne 1) { throw 'Release checksum mismatch.' }
    return [pscustomobject]@{Version=$webRelease;Url="$base/$name";Digest=$ExpectedSha256}
}
$lockHash = [Security.Cryptography.SHA256]::Create()
try { $key = [BitConverter]::ToString($lockHash.ComputeHash([Text.Encoding]::UTF8.GetBytes($bin.ToUpperInvariant()))).Replace('-','') } finally { $lockHash.Dispose() }
$mutex = [Threading.Mutex]::new($false, "Global\Wispel-Update-$key")
$journal = Join-Path $parent ('.wispel-transaction-'+$key+'.json')
$locked = $false
$work = Join-Path $parent ('.wispel-update-'+[guid]::NewGuid().ToString('N'))
$stage = Join-Path $work 'new'
$previous = Join-Path $work 'previous'
$stopped = $false
$switched = $false
$preserve = $false
$pushedLocation = $false
$oldCurrentDirectory = [Environment]::CurrentDirectory
try {
    try { $locked = $mutex.WaitOne(0) } catch [Threading.AbandonedMutexException] { $locked = $true }
    if (!$locked) { throw 'An update is already running.' }
    # Windows can hold the current directory open. Run the swap from its parent even
    # when the administrator invoked this script from the existing installation.
    if ($Archive) { $Archive = (Get-Item -LiteralPath $Archive).FullName }
    Push-Location -LiteralPath $parent
    $pushedLocation = $true
    [Environment]::CurrentDirectory = $parent
    Restore-InterruptedUpdate $journal
    $installed = Get-BuildVersion $bin
    if (!$Archive) {
        $online=Get-OnlineRelease
        $webRelease=if($online){$online.Version}
        if (!$online -or $CheckOnly -or $installed -ge $webRelease) { return [pscustomobject]@{Installed=$installed; Available=$webRelease; UpdateAvailable=($online -and $webRelease -gt $installed)} }
        $ExpectedSha256=$online.Digest
    }
    $null = New-Item -ItemType Directory -Path $work -ErrorAction Stop
    if (!$Archive) {
        $Archive = Join-Path $work 'release.zip'
        Invoke-WebRequest -UseBasicParsing -Uri $online.Url -OutFile $Archive -TimeoutSec 300
    }
    $archivePath = (Get-Item -LiteralPath $Archive).FullName
    $verifiedZip=[IO.File]::Open($archivePath,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
    try {
        if ((Get-FileHash -InputStream $verifiedZip -Algorithm SHA256).Hash -ne $ExpectedSha256) { throw 'ZIP checksum mismatch.' }
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        [IO.Compression.ZipFile]::ExtractToDirectory($archivePath, $stage)
    } finally { $verifiedZip.Dispose() }
    Assert-PlainTree $stage
    $candidate = Get-BuildVersion $stage
    if (!(Test-Path -LiteralPath (Join-Path $stage 'Wispel.exe') -PathType Leaf) -or ($webRelease -and $candidate -ne $webRelease)) { throw 'Invalid server package.' }
    $installed = Get-BuildVersion $bin
    if ($CheckOnly -or $candidate -le $installed) { return [pscustomobject]@{Installed=$installed; Available=$candidate; UpdateAvailable=($candidate -gt $installed)} }
    Assert-PlainTree $bin
    # Preserve files the administrator placed alongside the binaries. For legacy installs
    # without an inventory, preserve every old file that the new package does not supply.
    $inventoryName='.wispel-installed-files.json'
    $newFiles=@(Get-ChildItem -LiteralPath $stage -File -Recurse -Force | ForEach-Object { $_.FullName.Substring($stage.Length+1) })
    $oldFiles=@()
    if(Test-Path -LiteralPath (Join-Path $bin $inventoryName)){ $oldFiles=@(Get-Content -LiteralPath (Join-Path $bin $inventoryName) -Raw | ConvertFrom-Json) }
    foreach ($file in (Get-ChildItem -LiteralPath $bin -Recurse -File -Force)) {
        $rel=$file.FullName.Substring($bin.Length+1)
        if($rel -eq $inventoryName -or $rel -in $newFiles -or $rel -in $oldFiles){continue}
        $dest=Join-Path $stage $rel
        $null=[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($dest))
        [IO.File]::Copy($file.FullName,$dest)
    }
    [IO.File]::WriteAllText((Join-Path $stage $inventoryName),(ConvertTo-Json -InputObject $newFiles -Compress))
    if ($portable) { $wasRunning = @(Get-PortableProcess).Count -gt 0 }
    else {
        $svc = Get-CimInstance Win32_Service -Filter "Name='$ServiceName'"
        if (!$svc -or $svc.PathName -ne ('"'+$exe+'" serve --home "'+$data+'"')) { throw 'Unexpected service executable or data directory.' }
        $wasRunning = $svc.State -eq 'Running'
    }
    $state=@{bin=$bin;data=$data;portable=$portable;work=$work;running=$wasRunning}
    [IO.File]::WriteAllText((Join-Path $work 'transaction.json'),($state | ConvertTo-Json -Compress))
    [IO.File]::Move((Join-Path $work 'transaction.json'),$journal)
    if ($wasRunning) { Stop-Relay; $stopped = $true }
    if ($installed -lt [version]'1.2.0' -and $candidate -ge [version]'1.2.0') { Save-LegacyDatabase $work }
    [IO.Directory]::Move($bin,$previous)
    try {
        [IO.Directory]::Move($stage,$bin)
        $switched = $true
        if ($wasRunning) { Start-Relay; Assert-Healthy }
        [IO.File]::WriteAllText((Join-Path $work 'healthy'),'ok')
    } catch {
        $failure = $_
        $preserve = $true
        if ($switched) {
            if ($wasRunning) { Stop-Relay }
            [IO.Directory]::Move($bin,$stage)
        }
        Restore-LegacyDatabase $work
        [IO.Directory]::Move($previous,$bin)
        $preserve = $false
        throw $failure
    }
    $stopped = $false
    [pscustomobject]@{Previous=$installed; Installed=$candidate; Running=$wasRunning}
} finally {
    try {
        if ($stopped -and !$preserve) { Start-Relay; Assert-Healthy }
        if ($preserve) { Write-Warning "Recovery files retained in $work" }
        elseif ($locked -and [IO.Directory]::Exists($work)) {
            Remove-UpdateDirectory $work
            if(Test-Path -LiteralPath $journal){Remove-Item -LiteralPath $journal -Force}
        }
    } finally {
        if ($pushedLocation) {
            Pop-Location
            if ([IO.Directory]::Exists($oldCurrentDirectory)) { [Environment]::CurrentDirectory=$oldCurrentDirectory }
        }
        if ($locked) { $mutex.ReleaseMutex() }
        $mutex.Dispose()
    }
}
