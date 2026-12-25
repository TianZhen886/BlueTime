#requires -Version 5.1
# Only reads USB device metadata and Bluetooth service diagnostics. No log is saved.
[CmdletBinding(DefaultParameterSetName='Usb')]
param(
    [Parameter(ParameterSetName='Usb')][string]$AdbPath = 'adb.exe',
    [Parameter(ParameterSetName='File',Mandatory)][string]$InputPath,
    [Parameter(ParameterSetName='File',Mandatory)][string]$CapturedAt,
    [string]$TimeZoneId,
    [ValidateNotNullOrEmpty()][string]$DeviceName = 'Technics EAH-AZ80',
    [string]$OutputPath = ('BlueTime-{0:yyyyMMdd-HHmmss}.json' -f (Get-Date))
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$culture = [Globalization.CultureInfo]::InvariantCulture
$utf8 = [Text.UTF8Encoding]::new($false)
if ($DeviceName.Trim() -cne $DeviceName -or !$DeviceName.Trim()) { throw 'Invalid device name.' }

function Read-UsbData([string[]]$Command) {
    $result = & $AdbPath -d shell @Command
    if ($LASTEXITCODE -ne 0) { throw 'ADB query failed. Check USB debugging and authorization.' }
    return $result
}

if ($PSCmdlet.ParameterSetName -eq 'Usb') {
    $encoding = [Console]::OutputEncoding
    try {
        [Console]::OutputEncoding = $utf8
        if (!$TimeZoneId) {
            $TimeZoneId = Read-UsbData @('getprop','persist.sys.timezone')
            if (!$TimeZoneId) { throw 'Specify the phone time zone with -TimeZoneId.' }
        }
        $lines = @(Read-UsbData @('dumpsys','bluetooth_manager'))
        $CapturedAt = Read-UsbData @('date','+%Y-%m-%dT%H:%M:%S%z')
    } finally {
        [Console]::OutputEncoding = $encoding
    }
} else {
    $lines = @(Get-Content -LiteralPath $InputPath -Encoding UTF8)
}
$stamp = $CapturedAt.Trim() -replace '([+-]\d{2})(\d{2})$', '$1:$2'
$captured = [DateTimeOffset]::ParseExact($stamp, 'yyyy-MM-ddTHH:mm:sszzz', $culture)
$zone = $null
if ($TimeZoneId) {
    # Windows PowerShell 5.1 does not generally resolve Android's IANA identifiers.
    if ($TimeZoneId -eq 'Asia/Shanghai') { $TimeZoneId = 'China Standard Time' }
    if ($TimeZoneId -in 'Etc/UTC','Etc/GMT') { $TimeZoneId = 'UTC' }
    try { $zone = [TimeZoneInfo]::FindSystemTimeZoneById($TimeZoneId) }
    catch { throw 'Unknown time zone. Use -TimeZoneId with the matching Windows time zone name.' }
    if ($zone.GetUtcOffset($captured) -ne $captured.Offset) { throw 'Time zone and capture offset differ.' }
}

# These event stamps omit the year. Refuse ambiguous DST times and never
# infer a previous year unless the stamp falls inside the recent window.
function Get-EventTime([string]$Stamp) {
    foreach ($year in @($captured.Year, ($captured.Year - 1))) {
        $time = [DateTime]::MinValue
        if (![DateTime]::TryParseExact("$year-$Stamp",'yyyy-MM-dd HH:mm:ss.fff',
                $culture, [Globalization.DateTimeStyles]::None, [ref]$time)) { continue }
        $offset = $captured.Offset
        if ($zone) {
            if ($zone.IsAmbiguousTime($time) -or $zone.IsInvalidTime($time)) { continue }
            $offset = $zone.GetUtcOffset($time)
        }
        $instant = [DateTimeOffset]::new($time,$offset)
        if ($instant -lt $captured.AddSeconds(1) -and $instant -ge $captured.AddDays(-30)) {
            return $instant.ToUnixTimeMilliseconds()
        }
    }
}

# Compare visible bytes. A masked identifier must have at least two
# full visible bytes in common with one device in a complete bonded list.
$address = '(?:[0-9A-FX*?]{2}:){5}[0-9A-FX*?]{2}'
function Get-AddressMatch([string]$A,[string]$B) {
    $visible = 0
    for ($n=0; $n -lt $A.Length; $n+=3) {
        $x = $A.Substring($n,2)
        $y = $B.Substring($n,2)
        if ($x -match '^[0-9A-F]{2}$' -and $y -match '^[0-9A-F]{2}$') {
            if ($x -ne $y) { return -1 }
            $visible++
        }
    }
    return $visible
}

$rows = @()
$expected = -1
$readingBonds = $false
$deviceIndent = $null
$eventsStart = -1
for ($n=0; $n -lt $lines.Count; $n++) {
    $line = $lines[$n]
    if ($line -match '^\s*Bonded devices:\s*(\d+)\s*$') {
        $expected = [int]$Matches[1]
        $readingBonds = $true
        continue
    }
    if ($line -match '^\s*Connection Events:\s*$') { $eventsStart = $n+1; continue }
    if ($readingBonds -and $rows.Count -lt $expected) {
        # Android 17 can include BR/EDR and LE UUID lists and wrapped
        # continuation lines indented below an individual device.
        $indent = $line.Length - $line.TrimStart().Length
        if ($null -ne $deviceIndent -and ($indent -gt $deviceIndent -or
            $line -match '^\s*\[(?:BR/EDR|LE) UUIDs\]\s*:')) { continue }
        # The Android encryption metadata may end EncryptionStatus{... with
        # a literal ']' before the LE field. Normalize that specific token.
        $line = $line -replace '(EncryptionStatus\{[^\]}]*)\](?=\s+LE:|\s*\])', '$1}'
        if ($line -match "^\s*($address)(?:\s*\([^)]*\))?(?:\s*=>\s*($address)(?:\s*\([^)]*\))?)?\s+(?:\[[^\]]*\]\s*)*(.*)$") {
            $deviceIndent = $indent
            $keys = @($Matches[1])
            if ($Matches[2]) { $keys += $Matches[2] }
            $rows += [pscustomobject]@{ Keys=$keys; Name=$Matches[3].Trim() }
        } elseif ($line.Trim()) { $readingBonds = $false }
    }
}
if ($eventsStart -lt 0) { throw 'Connection Events section unavailable.' }
if ($rows.Count -ne $expected) { throw 'Cannot verify the complete bonded device list.' }
$targets = @($rows | Where-Object { $_.Name -ceq $DeviceName })
if ($targets.Count -ne 1) { throw 'Expected exactly one bonded device with that exact name.' }

function Test-TargetAddress([string]$Key) {
    $targetMatch = -1
    $otherMatch = -1
    foreach ($row in $rows) {
        foreach ($candidate in $row.Keys) {
            $score = Get-AddressMatch $Key $candidate
            if ($row.Name -ceq $DeviceName) { $targetMatch = [Math]::Max($score,$targetMatch) }
            else { $otherMatch = [Math]::Max($score,$otherMatch) }
        }
    }
    if ($targetMatch -lt 0) { return $false }
    if ($targetMatch -lt 2 -or $otherMatch -ge 0) { throw 'Ambiguous Bluetooth identifier. No export.' }
    return $true
}

$eventPattern = "^(?<stamp>\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})\s+CLASSICAL-(?<event>CONNECTED|DISCONNECTED)\s+(?<key>$address)\s+(?<name>.*?)\s*status\s*=\s*(?<status>.+)$"
$events = @()
for ($n=$eventsStart; $n -lt $lines.Count; $n++) {
    $line = $lines[$n].Trim()
    if ($line -notmatch '^\d\d-\d\d\s') { break }
    if ($line -notmatch '\sCLASSICAL-(?:CONNECTED|DISCONNECTED)\s') { continue }
    if ($line -notmatch $eventPattern) { throw 'Unsupported connection event syntax.' }
    $fields = $Matches
    if (!(Test-TargetAddress $fields.key)) { continue }
    $name = $fields.name.Trim()
    if (!$name -or !$DeviceName.StartsWith($name,[StringComparison]::Ordinal)) {
        throw 'Device name conflict in connection history.'
    }
    $time = Get-EventTime $fields.stamp
    if ($null -eq $time) { throw 'Timestamp outside the 30-day window or ambiguous local time.' }
    $kind = 'reset'
    if ($fields.event -eq 'CONNECTED' -and $fields.status -eq 'Success') { $kind = 'start' }
    if ($fields.event -eq 'DISCONNECTED' -and $fields.status -match '^(Success|Local Terminated Connection|Connection Terminated By Local Host|Remote User Terminated Connection|Remote Device Terminated Connection (due to|because of) .+|Connection Timeout)$') {
        $kind = 'end'
    }
    $events += [pscustomobject]@{ Millis=$time; Kind=$kind }
}

# Collapse duplicate reports. Incomplete sessions never reach the file.
$sessions = @()
$begin = $null
foreach ($group in ($events | Sort-Object Millis | Group-Object Millis)) {
    $kinds = @($group.Group.Kind | Select-Object -Unique)
    $when = $group.Group[0].Millis
    if ($kinds.Count -ne 1) { $begin = $null; continue }
    if ($kinds[0] -eq 'start') { $begin = $when; continue }
    if ($kinds[0] -eq 'end' -and $null -ne $begin -and $when -gt $begin) {
        $sessions += [ordered]@{start=$begin;end=$when}
    }
    $begin = $null
}
$data = [ordered]@{format='bluetime-1';device=$DeviceName;sessions=$sessions}
$json = $data | ConvertTo-Json -Depth 4
$path = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputPath)
if ([IO.Path]::GetExtension($path) -ine '.json') { throw 'Choose a .json destination.' }
$file = [IO.File]::Open($path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write)
try {
    $bytes = $utf8.GetBytes($json)
    $file.Write($bytes,0,$bytes.Length)
} finally { $file.Dispose() }
Write-Output "Exported $($sessions.Count) complete session(s) to $path"
