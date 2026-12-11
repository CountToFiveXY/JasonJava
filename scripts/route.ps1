$ErrorActionPreference = 'Stop'
$executable = Join-Path $PSScriptRoot 'exe\route.exe'

try {
    if (-not (Test-Path -LiteralPath $executable -PathType Leaf)) {
        throw "Route executable was not found: $executable"
    }

    if ((Get-Item -LiteralPath $executable).Length -eq 0) {
        Write-Output "Route placeholder invoked. Replace $executable with your executable."
        exit 0
    }

    $process = Start-Process -FilePath $executable -WorkingDirectory (Split-Path $executable) -Wait -PassThru
    if ($process.ExitCode -ne 0) {
        throw "Route executable failed with exit code $($process.ExitCode)"
    }
} catch {
    Write-Error $_ -ErrorAction Continue
    exit 1
}
