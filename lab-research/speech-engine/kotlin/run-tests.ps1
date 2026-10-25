param([string]$Kotlinc = 'kotlinc', [string]$Java = 'java')
$ErrorActionPreference = 'Stop'
$testJar = Join-Path $PSScriptRoot 'speech-coordinator-tests.jar'
$sources = @(Get-ChildItem (Join-Path $PSScriptRoot 'src') -Filter '*.kt' | ForEach-Object { $_.FullName })
$sources += Join-Path $PSScriptRoot 'tests/SpeechCoordinatorJvmTest.kt'
$sources += Join-Path $PSScriptRoot 'tests/SpeechAdapterJvmTest.kt'
& $Kotlinc @sources -jvm-target 17 -include-runtime -d $testJar
if ($LASTEXITCODE -ne 0) { throw "Kotlin compilation failed: $LASTEXITCODE" }
foreach ($main in @('SpeechCoordinatorJvmTestKt', 'SpeechAdapterJvmTestKt')) {
  & $Java -cp $testJar "io.jarvis.mobile.lab.speech.$main"
  if ($LASTEXITCODE -ne 0) { throw "JVM tests failed: $LASTEXITCODE" }
}
