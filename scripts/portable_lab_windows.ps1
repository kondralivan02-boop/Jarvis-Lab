#requires -Version 5.1
<#
Portable Jarvis Lab Windows Android SDK / APK builder.
Only explicit local installation and builds; never invokes GitHub Actions or modifies app sources.
Run in PowerShell from the repository root, with the workspace and repository on D:.
#>
[CmdletBinding()]
param(
    [ValidateSet('Check','InstallSdk','Build')][string]$Mode = 'Check',
    [string]$Workspace = 'D:\JarvisBuild',
    [string]$ToolsZip = 'D:\Downloads\commandlinetools-win-15859902_latest.zip',
    [string]$JavaHome = 'D:\Tools\JDK17',
    [string]$PythonExe = '',
    [string]$ExpectedCommit = '',
    [string]$PreviousLabApk = ''
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$expectedToolsSha256 = '90ae805d20434428bffcb699c290860f19bb5f66a67e6b330067e3de801fb04a'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$workspaceFull = [System.IO.Path]::GetFullPath($Workspace)
$repoFull = [System.IO.Path]::GetFullPath($repo)
if (-not ($workspaceFull.StartsWith('D:\', [StringComparison]::OrdinalIgnoreCase) -and
          $repoFull.StartsWith('D:\', [StringComparison]::OrdinalIgnoreCase))) {
    throw 'D_DRIVE_ONLY: both the workspace and Jarvis-Lab repository must be on D: on the shared Windows computer'
}
$sdk = Join-Path $workspaceFull 'android-sdk'
$gradleHome = Join-Path $workspaceFull 'gradle-cache'
$androidHome = Join-Path $workspaceFull 'android-home'
$temp = Join-Path $workspaceFull 'temp'
$localHome = Join-Path $workspaceFull 'home'
$artifactDir = Join-Path $workspaceFull 'artifacts'
foreach ($dir in @($workspaceFull, $gradleHome, $androidHome, $temp, $localHome, $artifactDir)) {
    New-Item -Path $dir -ItemType Directory -Force | Out-Null
}
# Environment changes affect only this PowerShell process and its children.
$env:ANDROID_SDK_ROOT = $sdk
$env:ANDROID_HOME = $sdk
$env:ANDROID_USER_HOME = $androidHome
$env:GRADLE_USER_HOME = $gradleHome
$env:TMP = $temp
$env:TEMP = $temp
$env:HOME = $localHome
$env:JAVA_TOOL_OPTIONS = '-Duser.home=' + $localHome
$env:PYTHONDONTWRITEBYTECODE = '1'
$env:PYTHONUTF8 = '1'
$env:PYTHONIOENCODING = 'utf-8'
# The enrollment-only test must never inherit owner hashes from another shell.
foreach ($key in @('JARVIS_OWNER_DEVICE_SHA256','JARVIS_OWNER_ACCOUNT_SHA256',
    'JARVIS_LAB_OWNER_DEVICE_SHA256','JARVIS_LAB_OWNER_ACCOUNT_SHA256')) {
    [Environment]::SetEnvironmentVariable($key, $null, 'Process')
}
$env:JARVIS_LAB_TASK_FLOW_ENABLED = 'false'
$env:JARVIS_LAB_LOCAL_BRAIN_SHADOW_ENABLED = 'false'

function Run-Checked([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "COMMAND_FAILED ($LASTEXITCODE): $Executable $($Arguments -join ' ')"
    }
}
function Find-Exe([string[]]$Candidates) {
    foreach ($c in $Candidates) {
        if ([System.IO.File]::Exists($c)) { return $c }
        $resolved = Get-Command $c -ErrorAction SilentlyContinue
        if ($null -ne $resolved -and $resolved.CommandType -eq 'Application') { return $resolved.Source }
    }
    return $null
}
if (-not (Test-Path (Join-Path $JavaHome 'bin\java.exe') -PathType Leaf)) {
    throw "JDK17_MISSING: unpack a Windows x64 JDK 17 to $JavaHome (bin\java.exe must exist)"
}
$env:JAVA_HOME = [System.IO.Path]::GetFullPath($JavaHome)
$env:PATH = (Join-Path $env:JAVA_HOME 'bin') + ';' + $env:PATH
# Git Bash is required by validate_build_doctor.py for bash -n syntax checks.
# The validator runs under Windows Python, so its subprocess needs bash on PATH.
$gitBash = 'D:\Tools\Git\bin\bash.exe'
if (-not (Test-Path $gitBash -PathType Leaf)) {
    throw 'GIT_BASH_MISSING: expected D:\Tools\Git\bin\bash.exe; required by validate_build_doctor.py'
}
$env:PATH = (Split-Path -Parent $gitBash) + ';' + $env:PATH
# Kotlin host tests use kotlinc when available. An installed compiler
# outside PATH must not be incorrectly reported as absent.
$kotlinBin = 'D:\Tools\Kotlin\kotlinc\bin'
if (Test-Path (Join-Path $kotlinBin 'kotlinc.bat') -PathType Leaf) {
    $env:PATH = $kotlinBin + ';' + $env:PATH
}
# java -version writes to stderr; Windows PowerShell 5.1 can treat
# redirected native stderr as an error under ErrorActionPreference=Stop.
$previousErrorAction = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
try {
    $javaVersion = (& (Join-Path $env:JAVA_HOME 'bin\java.exe') -version 2>&1 | Out-String)
} finally {
    $ErrorActionPreference = $previousErrorAction
}
if ($javaVersion -notmatch '(?:openjdk|java) version "17(?:\.|")') {
    throw "JDK17_REQUIRED: found a different version at $JavaHome"
}
Write-Host "JDK17: $JavaHome"

$sdkManager = Join-Path $sdk 'cmdline-tools\latest\bin\sdkmanager.bat'
$signer = Join-Path $sdk 'build-tools\36.0.0\apksigner.bat'
$analyzer = Join-Path $sdk 'cmdline-tools\latest\bin\apkanalyzer.bat'
$androidJar = Join-Path $sdk 'platforms\android-37.0\android.jar'
$adb = Join-Path $sdk 'platform-tools\adb.exe'

if ($Mode -eq 'InstallSdk') {
    if (-not (Test-Path $sdkManager -PathType Leaf)) {
        if (-not (Test-Path $ToolsZip -PathType Leaf)) {
            throw "TOOLS_ZIP_MISSING: download commandlinetools-win-15859902_latest.zip from developer.android.com/studio and save it to $ToolsZip"
        }
        $actual = (Get-FileHash -LiteralPath $ToolsZip -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actual -ne $expectedToolsSha256) {
            throw "TOOLS_ZIP_SHA256_MISMATCH: expected $expectedToolsSha256, got $actual"
        }
        $unpack = Join-Path $temp 'cmdline-tools-unpack'
        if (Test-Path $unpack) { Remove-Item -LiteralPath $unpack -Force -Recurse }
        New-Item -Path $unpack -ItemType Directory | Out-Null
        Expand-Archive -LiteralPath $ToolsZip -DestinationPath $unpack
        $inner = Join-Path $unpack 'cmdline-tools'
        if (-not (Test-Path (Join-Path $inner 'bin\sdkmanager.bat'))) {
            throw 'SDK_TOOLS_ARCHIVE_LAYOUT_INVALID'
        }
        $parent = Join-Path $sdk 'cmdline-tools'
        New-Item -Path $parent -ItemType Directory -Force | Out-Null
        if (Test-Path (Join-Path $parent 'latest')) {
            throw 'SDK_TOOLS_LATEST_ALREADY_EXISTS: refusing to overwrite existing SDK tools'
        }
        Move-Item -LiteralPath $inner -Destination (Join-Path $parent 'latest')
        Remove-Item -LiteralPath $unpack -Force -Recurse
        Write-Host 'Official command-line tools extracted; SHA-256 PASS.'
    }
    Write-Host 'Android licenses require your own acceptance. Follow the sdkmanager prompts.'
    Run-Checked $sdkManager @("--sdk_root=$sdk", '--licenses')
    Run-Checked $sdkManager @("--sdk_root=$sdk", 'platforms;android-37.0', 'build-tools;36.0.0', 'platform-tools')
}

foreach ($required in @($sdkManager, $androidJar, $signer, $analyzer, $adb)) {
    if (-not (Test-Path $required -PathType Leaf)) {
        throw "SDK_INCOMPLETE: $required (run -Mode InstallSdk with working access to dl.google.com)"
    }
}
Write-Host "ANDROID SDK READY: $sdk (Android API 37.0, Build Tools 36.0.0)"
if ($Mode -eq 'Check' -or $Mode -eq 'InstallSdk') {
    Write-Host 'PREFLIGHT PASS. The SDK is installed; no APK has been built.'
    exit 0
}

if ($ExpectedCommit -notmatch '^[a-fA-F0-9]{40}$') {
    throw 'EXPECTED_COMMIT_REQUIRED: pass -ExpectedCommit with the exact 40-character SHA from the handoff'
}
$git = Find-Exe @('D:\Tools\Git\cmd\git.exe', 'git.exe')
if (-not $git) { throw 'GIT_MISSING: Git for Windows must be installed' }
$head = (& $git -C $repo rev-parse HEAD).Trim()
if ($LASTEXITCODE -ne 0 -or $head -ne $ExpectedCommit.ToLowerInvariant()) {
    throw "HEAD_MISMATCH: expected $ExpectedCommit; actual $head"
}
# An isolated worktree can intentionally be pinned at the exact requested SHA
# with detached HEAD. Keep the exact-SHA and clean-tree gates above/below.
# Out-String avoids calling .Trim() on $null when Git prints no branch name.
$branch = (& $git -C $repo branch --show-current | Out-String).Trim()
if ($LASTEXITCODE -ne 0) { throw 'BRANCH_QUERY_FAILED' }
$detached = [string]::IsNullOrWhiteSpace($branch)
if (-not $detached -and $branch -notin @('experiment/lab-cognitive-e3-1b-android-sampler-20261019',
                                      'codex/lab-workspace-ui-20261019')) {
    throw "WRONG_BRANCH: $branch"
}
$dirty = (& $git -C $repo status --porcelain)
if ($LASTEXITCODE -ne 0 -or $dirty) {
    throw 'DIRTY_WORKTREE: do not build with uncommitted changes'
}
# Gradle project/user properties have precedence over our empty enrollment env.
# Refuse unknown owner-bound configuration without printing its values.
foreach ($propertiesFile in @((Join-Path $repo 'gradle.properties'),
                            (Join-Path $gradleHome 'gradle.properties'))) {
    if (Test-Path $propertiesFile -PathType Leaf) {
        $propertiesText = Get-Content -LiteralPath $propertiesFile -Raw
        if ($propertiesText -match '(?m)^\s*JARVIS_(?:LAB_)?OWNER_(?:DEVICE|ACCOUNT)_SHA256\s*[=:]') {
            throw 'OWNER_PROPERTY_PRESENT: enrollment-only builder refuses owner fingerprints in Gradle properties'
        }
    }
}
if ($detached) { Write-Host "SOURCE VERIFIED: detached HEAD @ $head; working tree clean" }
else { Write-Host "SOURCE VERIFIED: $branch @ $head; working tree clean" }

$python = $PythonExe
if (-not $python) { $python = Find-Exe @('D:\Tools\Python\python.exe', 'python.exe') }
if (-not $python -or -not (Test-Path $python -PathType Leaf)) {
    throw 'PYTHON_MISSING: install Python 3.11+ on D: and pass -PythonExe D:\Tools\Python\python.exe'
}
# WindowsApps/python.exe can be a Microsoft Store execution alias.
if ($python -match '(?i)[\\/]Microsoft[\\/]WindowsApps[\\/]python(?:\.exe)?$') {
    throw 'PYTHON_MISSING: WindowsApps python.exe is a Microsoft Store alias. Install Python 3.11+ on D: and pass -PythonExe D:\Tools\Python\python.exe'
}
$previousErrorAction = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
try {
    # Windows PowerShell 5.1 can strip embedded double quotes from
    # native -c arguments. --version has no quoting/argument escaping.
    $pyOutput = (& $python --version 2>&1 | Out-String)
    $pyExitCode = $LASTEXITCODE
} finally {
    $ErrorActionPreference = $previousErrorAction
}
$pyOutput = $pyOutput.Trim()
if ($pyExitCode -ne 0 -or $pyOutput -notmatch '^Python (\d+\.\d+)(?:\.\d+)?$') {
    throw "PYTHON_NOT_RUNNABLE: $python (exit=$pyExitCode). Install Python 3.11+ on D: and pass -PythonExe"
}
$pyVersion = $Matches[1]
if ([version]$pyVersion -lt [version]'3.11') {
    throw "PYTHON_3_11_REQUIRED: $pyVersion"
}
# Pass the interpreter already verified here to Gradle's hearing-model Exec
# task. Windows python3 can otherwise resolve to a Microsoft Store alias.
$env:JARVIS_BUILD_PYTHON = [System.IO.Path]::GetFullPath($python)
$gradlew = Join-Path $repo 'gradlew.bat'
if (-not (Test-Path $gradlew -PathType Leaf)) { throw 'GRADLE_WRAPPER_MISSING' }

# Read the current script's validator list instead of maintaining a second
# hard-coded set which silently drifts out of sync.
$labBuildScript = Get-Content -LiteralPath (Join-Path $repo 'scripts\build_lab.sh') -Raw
$validators = [regex]::Matches($labBuildScript, '(?m)^python3 (scripts/validate_[a-zA-Z0-9_]+\.py)\s*$')
if ($validators.Count -lt 15) { throw "VALIDATOR_LIST_INCOMPLETE: only $($validators.Count) found" }
Push-Location $repo
try {
    foreach ($match in $validators) {
        $path = $match.Groups[1].Value
        Write-Host "VALIDATOR: $path"
        Run-Checked $python @($path)
    }
    Run-Checked $python @('scripts/test_voice_cancellation.py')

    $bash = Find-Exe @('D:\Tools\Git\bin\bash.exe', 'bash.exe')
    $kotlinc = Find-Exe @('kotlinc.bat', 'kotlinc')
    if ($bash -and $kotlinc) {
        # Run every Lab host suite listed in the current build_lab.sh.
        $hostBlock = [regex]::Match($labBuildScript, '(?s)if command -v kotlinc.*?then(.*?)\nelse').Groups[1].Value
        $hostCommands = [regex]::Matches($hostBlock, '(?m)^\s+(bash|python3) (scripts/test_[a-zA-Z0-9_]+\.(?:sh|py))\s*$')
        if ($hostCommands.Count -lt 12) { throw 'HOST_JVM_TEST_LIST_INCOMPLETE' }
        foreach ($match in $hostCommands) {
            $path = $match.Groups[2].Value
            Write-Host "HOST TEST: $path"
            if ($match.Groups[1].Value -eq 'python3') {
                Run-Checked $python @($path)
            } else {
                Run-Checked $bash @($path)
            }
        }
    } else {
        Write-Warning 'HOST JVM SUITES SKIPPED: Git Bash or kotlinc missing. Android Gradle build still required.'
    }

    $env:JARVIS_BUILD_REF = $head
    Write-Host 'ANDROID BUILD: :app:assembleDebug'
    Run-Checked $gradlew @('--no-daemon', '--stacktrace', ':app:assembleDebug')
    $apk = Join-Path $repo 'app\build\outputs\apk\debug\app-debug.apk'
    if (-not (Test-Path $apk -PathType Leaf)) { throw "APK_MISSING_AFTER_BUILD: $apk" }

    Run-Checked $signer @('verify', '--verbose', '--print-certs', $apk)
    $package = (& $analyzer 'manifest' 'application-id' $apk | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $package -ne 'io.jarvis.mobile.lab') {
        throw "WRONG_APPLICATION_ID: $package"
    }
    if ($PreviousLabApk) {
        if (-not (Test-Path $PreviousLabApk -PathType Leaf)) { throw 'PREVIOUS_LAB_APK_NOT_FOUND' }
        $certificate = { param([string]$file)
            $output = (& $signer 'verify' '--verbose' '--print-certs' $file | Out-String)
            if ($LASTEXITCODE -ne 0 -or $output -notmatch 'Signer #1 certificate SHA-256 digest:\s*([0-9a-fA-F]{64})') {
                throw 'APK_SIGNER_CERTIFICATE_NOT_FOUND'
            }
            return $Matches[1].ToLowerInvariant()
        }
        $previousId = (& $analyzer 'manifest' 'application-id' $PreviousLabApk | Out-String).Trim()
        if ($LASTEXITCODE -ne 0 -or $previousId -ne 'io.jarvis.mobile.lab') {
            throw 'PREVIOUS_APK_NOT_LAB'
        }
        if ((& $certificate $PreviousLabApk) -ne (& $certificate $apk)) {
            throw 'SIGNER_CHANGED: refusing unsafe Lab upgrade'
        }
    } else {
        Write-Warning 'No -PreviousLabApk: signature compatibility with an installed Lab was NOT verified; do not upgrade in place.'
    }
    $digest = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
    $dest = Join-Path $artifactDir ("JarvisLab-$($head.Substring(0,8)).apk")
    if (Test-Path $dest) {
        $existing = (Get-FileHash -LiteralPath $dest -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($existing -ne $digest) { throw "ARTIFACT_EXISTS_DIFFERENT_HASH: $dest" }
    } else { Copy-Item -LiteralPath $apk -Destination $dest }
    Write-Host "APK BUILD PASS; PACKAGE=$package"
    Write-Host "APK=$dest"
    Write-Host "SHA256=$digest"
    Write-Host "SHA=$head"
    Write-Host 'APK WAS NOT INSTALLED OR PUBLISHED.'
} finally {
    Pop-Location
}
