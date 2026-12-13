# Keep Gradle, extracted natives and temporary files inside this checkout.
$ErrorActionPreference = 'Stop'
$localJdk = Join-Path $PSScriptRoot '.dev/jdk-25'
$oldJava, $oldGradle, $oldTemp, $oldTmp = $env:JAVA_HOME, $env:GRADLE_USER_HOME, $env:TEMP, $env:TMP
try {
    if (Test-Path -LiteralPath "$localJdk/bin/javac.exe") { $env:JAVA_HOME = $localJdk }
    $env:GRADLE_USER_HOME = Join-Path $PSScriptRoot '.dev/gradle'
    $env:TEMP = $env:TMP = Join-Path $PSScriptRoot '.dev/tmp'
    New-Item -ItemType Directory -Force $env:TEMP | Out-Null
    & "$PSScriptRoot/gradlew.bat" -p $PSScriptRoot @args
    $result = $LASTEXITCODE
} finally {
    $env:JAVA_HOME, $env:GRADLE_USER_HOME, $env:TEMP, $env:TMP = $oldJava, $oldGradle, $oldTemp, $oldTmp
}
exit $result
