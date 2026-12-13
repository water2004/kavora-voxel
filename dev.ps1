# Use an isolated Gradle home, local natives and JVM temporary files for this checkout.
$ErrorActionPreference = 'Stop'
$env:GRADLE_USER_HOME = Join-Path $PSScriptRoot '.dev/gradle'
$env:TEMP = $env:TMP = Join-Path $PSScriptRoot '.dev/tmp'
New-Item -ItemType Directory -Force $env:TEMP | Out-Null
& "$PSScriptRoot/gradlew.bat" -p $PSScriptRoot @args
exit $LASTEXITCODE
