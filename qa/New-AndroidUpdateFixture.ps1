[CmdletBinding()]
param([Parameter(Mandatory)][string]$Directory)
$ErrorActionPreference='Stop'
$root=(Get-Item -LiteralPath $PSScriptRoot).Parent.FullName
$source=Join-Path $root 'android-phone'
$out=(New-Item -ItemType Directory -Path $Directory -ErrorAction Stop).FullName
$null=New-Item -ItemType Directory -Path (Join-Path $out 'app')
foreach($f in 'build.gradle.kts','settings.gradle.kts','gradle.properties'){
    Copy-Item -LiteralPath (Join-Path $source $f) -Destination $out
}
Copy-Item -LiteralPath "$source/app/src" -Destination "$out/app/src" -Recurse
function Replace-FixtureText([string]$path,[string]$old,[string]$new) {
    $text=[IO.File]::ReadAllText($path)
    if (!$text.Contains($old)) {throw "Fixture source changed: $path"}
    [IO.File]::WriteAllText($path,$text.Replace($old,$new))
}
Copy-Item -LiteralPath "$source/app/build.gradle.kts" -Destination "$out/app"
$signing=(Join-Path $root '.signing').Replace('\','/')
Replace-FixtureText "$out/app/build.gradle.kts" 'rootProject.file("../.signing")' ('rootProject.file("'+$signing+'")')
Replace-FixtureText "$out/app/src/main/AndroidManifest.xml" 'usesCleartextTraffic="false"' 'usesCleartextTraffic="true"'
$feed="$out/app/src/main/java/app/wispel/phone/update/GitHubUpdates.kt"
Replace-FixtureText $feed 'read(UPDATE_FEED,' 'read("http://127.0.0.1:17551/latest",'
Replace-FixtureText $feed 'read(it.checksumsUrl, 16 * 1024)!!) }' 'read("http://127.0.0.1:17551/checksums", 16 * 1024)!!) }.copy(apkUrl = "http://127.0.0.1:17551/app.apk")'
$text=[IO.File]::ReadAllText($feed)
$pattern='(?s)require\(uri\.scheme == "https".*?\{ "공식 다운로드 주소가 아니에요\." \}'
if ([regex]::Matches($text,$pattern).Count -ne 1) { throw 'Unexpected production feed policy.' }
[IO.File]::WriteAllText($feed,[regex]::Replace($text,$pattern,'require(uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port == 17551)'))
& "$source/gradlew.bat" -p $out assembleRelease '-PwispelVersionName=0.9.9' '-PwispelVersionCode=1'
exit $LASTEXITCODE
