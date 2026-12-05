# Read-only baseline and panel-off/on verification. Does not tap, wake, lock or unlock.
param([Parameter(Mandatory)][string]$Serial,[Parameter(Mandatory)][string]$ExpectedHardwareSerial,[string]$Adb='adb')
$ErrorActionPreference='Stop'
function Shell { $value=& $Adb -s $Serial shell @args; if($LASTEXITCODE){throw 'ADB failed'}; return $value }
if((Shell getprop ro.serialno).Trim() -ne $ExpectedHardwareSerial){throw 'Unexpected handset'}
Shell dumpsys power | Select-String '^  mWakefulness=' | Select-Object -First 1 | ForEach-Object { $_.Line.Trim() }
Shell dumpsys window policy | Select-String '^\s+(showing|inputRestricted)=' | Select-Object -First 2 | ForEach-Object { $_.Line.Trim() }
$device=''; foreach($line in (Shell dumpsys display)){
 if ($line -match '^\s*DisplayDeviceInfo\{"([^"\r\n]+)".*?uniqueId="([^"]+)"'){ $device="$($Matches[1]) $($Matches[2])" }
 if ($line -match '^\s+mCommittedState=(\w+)$'){ "Panel $device committedState=$($Matches[1])"; $device='' }
}
