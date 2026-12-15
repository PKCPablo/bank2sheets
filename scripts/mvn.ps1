# scripts/mvn.ps1
# Maven wrapper: ensure a JDK 25+ is active (the machine default JAVA_HOME is JDK 8),
# then delegate to the repository Maven Wrapper (mvnw.cmd) with the same arguments.

. (Join-Path $PSScriptRoot 'jdk.ps1')

$jdkHome = Find-Jdk25Home

if (-not $jdkHome) {
    Write-Error "No JDK 25+ found under '$script:JdkRoot'. Install JDK 25+ or set JAVA_HOME to a JDK 25+ installation."
    exit 1
}

$env:JAVA_HOME = $jdkHome

& (Join-Path (Split-Path $PSScriptRoot -Parent) 'mvnw.cmd') @args
exit $LASTEXITCODE
