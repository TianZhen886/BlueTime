#requires -Version 5.1
# Offline tests. Every call selects the file parameter set; no ADB command runs.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$converter = Join-Path (Split-Path $PSScriptRoot) 'Export-BlueTimeHistory.ps1'
$fixture = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'fixture.txt') -Encoding UTF8 -Raw
$expected = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'expected.json') -Encoding UTF8 -Raw

function Test-Conversion {
    param(
        [string]$Source=$fixture,
        [string]$Device='Technics EAH-AZ80',
        [string]$Zone='Asia/Shanghai',
        [string]$Stamp='2026-01-02T17:00:00+08:00',
        [string]$ExpectedError
    )
    $id = [Guid]::NewGuid().ToString('N')
    $inFile = Join-Path $PSScriptRoot "$id.txt"
    $outFile = Join-Path $PSScriptRoot "$id.json"
    try {
        [IO.File]::WriteAllText($inFile, $Source, [Text.UTF8Encoding]::new($false))
        try {
            $null = & $converter -InputPath $inFile -OutputPath $outFile -DeviceName $Device -TimeZoneId $Zone -CapturedAt $Stamp
        } catch {
            if (!$ExpectedError -or $_.Exception.Message -notmatch $ExpectedError) { throw }
            if (Test-Path -LiteralPath $outFile) { throw 'Failed conversion left partial data.' }
            return
        }
        if ($ExpectedError) { throw "Expected failure: $ExpectedError" }
        $bytes = [IO.File]::ReadAllBytes($outFile)
        if ($bytes[0] -ne 123) { throw 'Expected a JSON object in UTF-8 without BOM.' }
        $json = [Text.UTF8Encoding]::new($false,$true).GetString($bytes)
        if ($json -match '(?:[0-9a-fX*]{2}:){5}[0-9a-fX*]{2}') { throw 'Unexpected address in output.' }
        return ($json | ConvertFrom-Json)
    } finally {
        foreach ($path in @($inFile,$outFile)) {
            if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path }
        }
    }
}
$sample = Test-Conversion
if (($sample | ConvertTo-Json -Depth 4 -Compress) -cne (($expected | ConvertFrom-Json) | ConvertTo-Json -Depth 4 -Compress)) {
    throw 'Incorrect cross-year timestamps, event selection, deduplication or JSON contract.'
}
$other = Test-Conversion -Device 'Technics EAH-AZ40'
if ($other.sessions.Count -ne 1 -or ($other.sessions[0].end - $other.sessions[0].start) -ne 1260420) { throw 'Other device was not selected correctly.' }
$empty = Test-Conversion -Source ($fixture.Replace('status = Success','status = Page Timeout'))
if ($empty.sessions.Count -ne 0) { throw 'Failure events should not open sessions.' }
$unmasked = Test-Conversion -Source ($fixture.Replace('XX:XX:XX:XX:','A1:B2:C3:D4:')) -Stamp '2026-01-02T17:00:00+0800'
if ($unmasked.sessions.Count -ne 2) { throw 'Full-address conversion failed.' }
$bothLinks = Test-Conversion -Source ($fixture.Replace('algorithm=1] LE: N/A]', 'algorithm=1] LE: EncryptionStatus{keySize=16, algorithm=1]]'))
if ($bothLinks.sessions.Count -ne 2) { throw 'Dual-link device metadata failed.' }
$noUuids = Test-Conversion -Source ($fixture -replace '(?m)^ {8}.*\r?\n','')
if ($noUuids.sessions.Count -ne 2) { throw 'Layout without metadata failed.' }
$cnName = [string][char]0x8033 + [char]0x673A
$unicode = Test-Conversion -Source ($fixture.Replace('Technics EAH-AZ80',"$cnName AZ80").Replace('Technics   status',"$cnName   status")) -Device "$cnName AZ80"
if ($unicode.sessions.Count -ne 2 -or $unicode.device -cne "$cnName AZ80") { throw 'Unicode name failed.' }
Test-Conversion -Source ($fixture.Replace('56:78','12:34')) -ExpectedError 'Ambiguous'
Test-Conversion -Source ($fixture.Replace('AZ40','AZ80')) -ExpectedError 'exactly one'
Test-Conversion -Source ($fixture.Replace('devices: 2','devices: 3')) -ExpectedError 'complete bonded'
Test-Conversion -Source ($fixture.Replace('Technics   status','Other   status')) -ExpectedError 'conflict'
Test-Conversion -Device Technics -ExpectedError 'exactly one'
Test-Conversion -Stamp '2026-01-02T17:00:00+07:00' -ExpectedError 'differ'
Test-Conversion -Stamp '2026-02-12T17:00:00+08:00' -ExpectedError 'window'
Write-Output 'BlueTime offline history tests passed.'
