[CmdletBinding()]
param([Parameter(Mandatory)][string]$OldPublish,[Parameter(Mandatory)][string]$NewPublish,
      [Parameter(Mandatory)][string]$RunDirectory,[Parameter(Mandatory)][string]$ResultFile,
      [int]$Port=17451,[switch]$AsService)
$ErrorActionPreference='Stop'
$run = (New-Item -ItemType Directory -Path $RunDirectory -ErrorAction Stop).FullName
$bin = Join-Path $run 'bin'
$data = Join-Path $run 'data'
$exe = Join-Path $bin 'Wispel.exe'
$updater = (Resolve-Path "$PSScriptRoot/../windows-server/Update-Wispel.ps1").Path
$result = [ordered]@{}
$ownedService=$false
function Assert-True($flag,[string]$message) { if (!$flag) { throw $message } }
function Status { (& $exe status --home $data | Out-String | ConvertFrom-Json) }
function Send-Json($url,$body,$token) {
    $opts=@{Uri=$url;Method='Post';Body=($body | ConvertTo-Json -Compress);ContentType='application/json';SkipCertificateCheck=$true}
    if ($token) { $opts.Headers=@{Authorization="Bearer $token"} }
    Invoke-RestMethod @opts
}
function Stop-Fixture {
    Get-CimInstance Win32_Process -Filter "Name='Wispel.exe'" | Where-Object { $_.ExecutablePath -eq $exe -and $_.CommandLine.Contains($data) } |
        ForEach-Object { $process=Get-Process -Id $_.ProcessId; $process.Kill(); $null=$process.WaitForExit(10000) }
}
try {
    if ($AsService -and (Get-Service WispelQA -ErrorAction SilentlyContinue)) {throw 'WispelQA already exists.'}
    Copy-Item -LiteralPath $OldPublish -Destination $bin -Recurse
    & $exe init 127.0.0.1 $Port --home $data
    Assert-True ($LASTEXITCODE -eq 0) 'Initialize failed'
    if ($AsService) {
        & sc.exe create WispelQA binPath= ('"'+$exe+'" serve --home "'+$data+'"') start= demand obj= 'NT AUTHORITY\LocalService' | Out-Null
        Assert-True ($LASTEXITCODE -eq 0) 'Cannot create isolated service'
        $ownedService=$true
        & sc.exe sidtype WispelQA unrestricted | Out-Null
        Assert-True ($LASTEXITCODE -eq 0) 'Cannot configure service SID'
        & icacls.exe $run /grant 'NT SERVICE\WispelQA:(OI)(CI)RX' | Out-Null
        Assert-True ($LASTEXITCODE -eq 0) 'Cannot grant fixture access'
        & icacls.exe $data /grant 'NT SERVICE\WispelQA:(OI)(CI)M' | Out-Null
        Assert-True ($LASTEXITCODE -eq 0) 'Cannot grant data access'
        Start-Service WispelQA
    } else {Start-Process -FilePath $exe -ArgumentList @('serve','--home',('"'+$data+'"')) -WindowStyle Hidden}
    Start-Sleep -Seconds 1
    $url="https://127.0.0.1:$Port"
    $invite=[uri](& $exe pair send --home $data)
    $code=[System.Web.HttpUtility]::ParseQueryString($invite.Query)['code']
    $sender=Send-Json "$url/v1/pair" @{code=$code;platform='ios';name='upgrade-qa'} $null
    $receiveInvite=[uri](& $exe pair receive --home $data)
    $receiveCode=[System.Web.HttpUtility]::ParseQueryString($receiveInvite.Query)['code']
    $receiver=Send-Json "$url/v1/pair" @{code=$receiveCode;platform='android';name='upgrade-receiver'} $null
    $event=@{eventId=[guid]::NewGuid().ToString();sourceId=$sender.id;kind='sms';occurredAt=[DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()}
    $null=Send-Json "$url/v1/events" $event $sender.token
    $cert=(Get-FileHash -LiteralPath "$data/server.pfx").Hash
    $cfg=(Get-FileHash -LiteralPath "$data/server.json").Hash
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip=Join-Path $run 'new.zip'
    [IO.Compression.ZipFile]::CreateFromDirectory((Resolve-Path $NewPublish).Path,$zip)
    $options=@{InstallDirectory=$bin;DataDirectory=$data;Archive=$zip;ExpectedSha256=(Get-FileHash $zip).Hash}
    if($AsService){$options.ServiceName='WispelQA'}
    $originalVersion=(Get-Item "$bin/Wispel.dll").VersionInfo.ProductVersion
    $wrongHash=$options.Clone();$wrongHash.ExpectedSha256='0'*64
    try { $null=& $updater @wrongHash; throw 'Expected checksum rejection' } catch {
        if($_.Exception.Message -notmatch 'ZIP checksum mismatch'){throw}
    }
    $result.badHashRejected=$true
    # Reproduce an interruption immediately after the old executable directory was moved.
    $orphan=Join-Path $run ('.wispel-update-'+[guid]::NewGuid().ToString('N'))
    $null=New-Item -ItemType Directory -Path $orphan
    $hash=[Security.Cryptography.SHA256]::Create()
    try {$key=[BitConverter]::ToString($hash.ComputeHash([Text.Encoding]::UTF8.GetBytes($bin.ToUpperInvariant()))).Replace('-','')} finally {$hash.Dispose()}
    $journal=Join-Path $run ('.wispel-transaction-'+$key+'.json')
    [IO.File]::WriteAllText($journal,(@{bin=$bin;data=$data;work=$orphan;portable=!$AsService;running=$true} | ConvertTo-Json))
    if($AsService){Stop-Service WispelQA}else{Stop-Fixture}
    [IO.Directory]::Move($bin,(Join-Path $orphan 'previous'))
    $null=& $updater @options -CheckOnly
    Assert-True ((Status).events.eventId -contains $event.eventId) 'Interrupted upgrade was not recovered'
    $result.interruptedSwapRecovered=$true
    $bad=Join-Path $run 'bad.zip'
    Copy-Item -LiteralPath $zip -Destination $bad
    $archive=[IO.Compression.ZipFile]::Open($bad,'Update')
    try {
        $archive.GetEntry('Wispel.runtimeconfig.json').Delete()
        $entry=$archive.CreateEntry('Wispel.runtimeconfig.json')
        $writer=[IO.StreamWriter]::new($entry.Open())
        try {$writer.Write('invalid-configuration')} finally {$writer.Dispose()}
    } finally {$archive.Dispose()}
    $badOptions=$options.Clone(); $badOptions.Archive=$bad; $badOptions.ExpectedSha256=(Get-FileHash $bad).Hash
    try { $null=& $updater @badOptions; throw 'Expected rejection' } catch {
        if($_.Exception.Message -eq 'Expected rejection'){throw}
        $result.rollbackCause=$_.Exception.Message
    }
    Assert-True ((Get-Item "$bin/Wispel.dll").VersionInfo.ProductVersion -eq $originalVersion) 'Previous binary was not restored'
    Assert-True ((Status).events.eventId -contains $event.eventId) 'Queue lost after rollback'
    $result.rollback=$true
    [IO.File]::WriteAllText((Join-Path $bin 'operator-note.txt'),'preserve')
    $check=& $updater @options -CheckOnly
    Assert-True $check.UpdateAvailable 'Expected newer build'
    $installed=& $updater @options
    $result.previous=$installed.Previous.ToString();$result.installed=$installed.Installed.ToString()
    $after=Status
    Assert-True ($after.devices.id -contains $sender.id) 'Registration lost'
    Assert-True ($after.devices.id -contains $receiver.id) 'Receiver lost'
    Assert-True (@($after.events | Where-Object eventId -eq $event.eventId).Count -eq 1) 'Event absent or duplicated'
    if ($installed.Installed -ge [version]'1.2.0') {
        try { $null=Send-Json "$url/v1/events" $event $sender.token; throw 'Plaintext was accepted' }
        catch { if ([int]$_.Exception.Response.StatusCode -ne 426) { throw } }
        $result.plaintextRejected=$true
        Assert-True (Test-Path -LiteralPath (Join-Path $data 'wispel.db.dpapi')) 'Missing protected database key'
    } else { $null=Send-Json "$url/v1/events" $event $sender.token }
    Assert-True (@((Status).events | Where-Object eventId -eq $event.eventId).Count -eq 1) 'Duplicate retry'
    Assert-True ((Get-FileHash -LiteralPath "$data/server.pfx").Hash -eq $cert -and (Get-FileHash -LiteralPath "$data/server.json").Hash -eq $cfg) 'TLS or configuration changed'
    $result.registrationAndQueuePreserved=$true
    Assert-True ([IO.File]::ReadAllText((Join-Path $bin 'operator-note.txt')) -eq 'preserve') 'Local file lost'
    $result.localFilePreserved=$true
    $again=& $updater @options
    Assert-True (!$again.UpdateAvailable) 'Already installed version reapplied'
    $result.repeatIsNoOp=$true
    $result.mode=if($AsService){'Windows service'}else{'portable'}
    $result.passed=$true
} finally {
    if ($ownedService) {
        Stop-Service WispelQA -ErrorAction SilentlyContinue
        & sc.exe delete WispelQA | Out-Null
        Assert-True ($LASTEXITCODE -eq 0) 'Cannot remove isolated service'
    }
    Stop-Fixture
    $result | ConvertTo-Json | Set-Content -LiteralPath $ResultFile -Encoding utf8
}
