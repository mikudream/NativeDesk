# Read-only verification of both physical input frames after clicking Dock > Split on a device.
# Give the real display ID and resolution, not hard-coded task IDs. Requires adb on PATH or -Adb.
param([Parameter(Mandatory)][string]$Serial,[Parameter(Mandatory)][ValidateRange(1,2147483647)][int]$DisplayId,[Parameter(Mandatory)][int]$Width,[Parameter(Mandatory)][int]$Height,[Parameter(Mandatory)][string]$LeftPackage,[Parameter(Mandatory)][string]$RightPackage,[string]$Adb='adb')
$ErrorActionPreference='Stop'
function Dump([string]$service) { $v=& $Adb -s $Serial shell dumpsys $service; if($LASTEXITCODE){throw "Failed to read $service"}; return $v }
$info=Dump 'display'; $ext=$info|Where-Object { $_ -match "mBaseDisplayInfo=DisplayInfo\{.*?, displayId $DisplayId,.*?real $Width x $Height,.*?type EXTERNAL" }; if(!$ext){throw 'Specified connected physical monitor or resolution not found'}
if($Width -lt 2 -or $Height -lt 1 -or $LeftPackage -eq $RightPackage){throw 'Select two distinct packages and valid display dimensions for this test'}
$rows=Dump 'input'
$half=[int][Math]::Floor($Width/2)
foreach($test in @(@($LeftPackage,0,$half),@($RightPackage,$half,$Width))){
  $pkg=[regex]::Escape($test[0]); $x1=$test[1]; $x2=$test[2]
  $matchesForTask=$rows|Where-Object {$_ -match "name=[^,]+ $pkg/[^,]+, id=.*?displayId=$DisplayId,.*? frame=\[$x1,0\]\[$x2,$Height\],"}
  if(!$matchesForTask){throw "No input window for $($test[0]) with the expected half-screen frame; wait for animation and compare dumpsys input."}
  Write-Output "PASS $($test[0]): display $DisplayId [$x1,0][$x2,$Height]"
}
Write-Output 'This checks input window bounds, not touch hit priority at the divider, rounded corners or restoration.'
