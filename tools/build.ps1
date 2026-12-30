# Windows: runs build.sh from PowerShell, finding the Android SDK, the JDK and Git Bash by itself.
# Set ANDROID_HOME or JAVA_HOME to choose others. Arguments go to build.sh (e.g. --generic).
$ErrorActionPreference = 'Stop'

if (-not $env:ANDROID_HOME) {
    $places = @("$env:LOCALAPPDATA\Android\Sdk") + (Get-PSDrive -PSProvider FileSystem | ForEach-Object { "$($_.Root)android-sdk" })
    $env:ANDROID_HOME = $places | Where-Object { Test-Path "$_\build-tools" } | Select-Object -First 1
}
if (-not $env:JAVA_HOME) {
    $env:JAVA_HOME = Get-ChildItem "$env:ProgramFiles\*\jdk*" -Directory -ErrorAction SilentlyContinue |
        Sort-Object { [int]($_.Name -replace '^\D*(\d+).*', '$1') } | Select-Object -Last 1 -ExpandProperty FullName
}
# Git's own bash: the "bash" on PATH can be WSL's, which sees neither.
$bash = Join-Path (Split-Path (Split-Path (Get-Command git).Source)) 'bin\bash.exe'
if (-not (Test-Path $bash)) { throw 'Git Bash not found: install Git for Windows.' }

& $bash "$PSScriptRoot/../build.sh" @args
exit $LASTEXITCODE
