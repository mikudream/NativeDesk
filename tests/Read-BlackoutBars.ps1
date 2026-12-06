# Read only: check actual phone display state and phone bar windows before/after blackout.
param([Parameter(Mandatory)][string]$Serial,[Parameter(Mandatory)][string]$ExpectedHardwareSerial,[string]$Adb='adb')
$ErrorActionPreference='Stop'
function Shell { $value=& $Adb -s $Serial shell @args; if($LASTEXITCODE){throw 'ADB failed'}; return $value }
if((Shell getprop ro.serialno).Trim() -ne $ExpectedHardwareSerial){throw 'Unexpected handset'}
$blocks=((Shell dumpsys window windows)-join "`n") -split '(?m)(?=^  Window #\d+ Window\{)'
foreach($block in $blocks){
 if($block -match '^  Window #\d+ Window\{[^\n]+ u\d+ (StatusBar|NavigationBar0|NativeDesk handset blackout)\}:' -and $block -match '(?m)^\s*mDisplayId=0\b'){
   $block -split "`n" | Select-String '^  Window #|^\s*mDisplayId=|^\s*mViewVisibility=|^\s*Surface: shown=|^\s*isVisible=' | ForEach-Object {$_.Line.Trim()}
 }
}
