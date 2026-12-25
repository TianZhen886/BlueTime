#requires -Version 7
[CmdletBinding()]
param([string]$Jdk=$env:JAVA_HOME,[string]$Sdk=$env:ANDROID_HOME,[string]$Tools,[string]$Platform)
$ErrorActionPreference="Stop"
$kit=Join-Path (Split-Path $PSScriptRoot) '.android-tools'
if(!$Jdk){$Jdk=(Get-ChildItem "$kit\jdk" -Directory | Select-Object -First 1).FullName}
if(!$Tools){$Tools=if($Sdk){"$Sdk\build-tools\36.0.0"}else{"$kit\build-tools\android-16"}}
if(!$Platform){$Platform=if($Sdk){"$Sdk\platforms\android-36"}else{"$kit\platforms\android-36"}}
$android="$Platform\android.jar"
function Invoke-BuildTool([string]$Program,[string[]]$Arguments) {
    & $Program @Arguments
    if($LASTEXITCODE -ne 0){throw "$Program returned code $LASTEXITCODE"}
}
$src=Join-Path $PSScriptRoot 'app\src\main'
$out=Join-Path $PSScriptRoot 'build'
$tmp=Join-Path $out ([guid]::NewGuid().ToString('N'))
$apk=Join-Path $out 'BlueTime-0.1.1.apk'
New-Item -Type Directory -Path "$tmp\classes","$tmp\gen" -Force | Out-Null
Invoke-BuildTool "$Tools\aapt2.exe" @('compile','--dir',"$src\res",'-o',"$tmp\res.zip")
$manifest=(Get-Content -Raw "$src\AndroidManifest.xml").Replace('<manifest ', '<manifest package="app.bluetime" ')
Set-Content -LiteralPath "$tmp\AndroidManifest.xml" -Value $manifest -Encoding utf8NoBOM
Invoke-BuildTool "$Tools\aapt2.exe" @('link','--manifest',"$tmp\AndroidManifest.xml",'-I',$android,'-A',"$src\assets",'--java',"$tmp\gen",'--min-sdk-version','26','--target-sdk-version','36','--version-code','2','--version-name','0.1.1','-o',"$tmp\base.apk","$tmp\res.zip")
$sources=(Get-ChildItem "$src\java","$tmp\gen" -File -Recurse -Filter '*.java').FullName
Invoke-BuildTool "$Jdk\bin\javac.exe" (@('-encoding','UTF-8','-source','8','-target','8','-Xlint:-options','-classpath',$android,'-d',"$tmp\classes")+$sources)
Invoke-BuildTool "$Jdk\bin\jar.exe" @('cf',"$tmp\app.jar",'-C',"$tmp\classes",'.')
Invoke-BuildTool "$Jdk\bin\java.exe" @('-cp',"$Tools\lib\d8.jar",'com.android.tools.r8.D8','--lib',$android,'--min-api','26','--output',$tmp,"$tmp\app.jar")
$archive=[IO.Compression.ZipFile]::Open("$tmp\base.apk",'Update')
try{[IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,"$tmp\classes.dex",'classes.dex') | Out-Null}
finally{$archive.Dispose()}
Invoke-BuildTool "$Tools\zipalign.exe" @('-f','4',"$tmp\base.apk","$tmp\aligned.apk")
$keystore="$out\dev.jks"
if(!(Test-Path $keystore)){
    Invoke-BuildTool "$Jdk\bin\keytool.exe" @('-genkeypair','-keystore',$keystore,'-storepass','android','-keypass','android','-alias','bluetime','-keyalg','RSA','-keysize','3072','-validity','3650','-dname','CN=BlueTime Local Development')
}
Invoke-BuildTool "$Jdk\bin\java.exe" @('-jar',"$Tools\lib\apksigner.jar",'sign','--ks',$keystore,'--ks-pass','pass:android','--v4-signing-enabled','false','--out',$apk,"$tmp\aligned.apk")
Invoke-BuildTool "$Jdk\bin\java.exe" @('-jar',"$Tools\lib\apksigner.jar",'verify','--verbose',$apk)
Get-Item $apk | Select-Object FullName,Length

