param([string]$Kotlinc = 'kotlinc', [string]$Java = 'java')
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$src = Join-Path $root 'app/src/main/java/io/jarvis/mobile/hearing'
$testJar = Join-Path $PSScriptRoot 'hearing-release-probe.jar'
$sources = @('PcmRing.kt', 'PcmCapture.kt', 'EnergySegments.kt', 'NeuralSpeechSegments.kt', 'HearingEngine.kt') | ForEach-Object { Join-Path $src $_ }
$sources += Join-Path $PSScriptRoot 'tests/HearingReleaseProbe.kt'
$sources += Join-Path $PSScriptRoot 'tests/HearingTurnReleaseFenceTest.kt'
$sources += Join-Path $PSScriptRoot 'tests/HearingSpeechAdapterProbe.kt'
$sources += Join-Path $root 'app/src/lab/java/io/jarvis/mobile/lab/speech/HearingSpeechAsr.kt'
$sources += @(Get-ChildItem (Join-Path $PSScriptRoot 'src') -Filter '*.kt' | ForEach-Object { $_.FullName })
& $Kotlinc @sources -jvm-target 1.8 -include-runtime -d $testJar
if ($LASTEXITCODE -ne 0) { throw "Hearing probe compilation failed: $LASTEXITCODE" }
foreach ($scenario in @('normal', 'close', 'early')) {
  & $Java -cp $testJar io.jarvis.mobile.lab.speech.HearingReleaseProbeKt $scenario
  if ($LASTEXITCODE -ne 0) { throw "Hearing probe $scenario failed: $LASTEXITCODE" }
}
& $Java -cp $testJar io.jarvis.mobile.hearing.HearingTurnReleaseFenceTestKt
if ($LASTEXITCODE -ne 0) { throw "Hearing turn release fence test failed: $LASTEXITCODE" }
& $Java -cp $testJar io.jarvis.mobile.lab.speech.HearingSpeechAdapterProbeKt
if ($LASTEXITCODE -ne 0) { throw "Hearing speech adapter probe failed: $LASTEXITCODE" }
