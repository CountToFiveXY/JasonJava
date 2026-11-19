$ErrorActionPreference = 'Stop'
$executable = Join-Path $PSScriptRoot 'exe\window.exe'

try {
    if (-not (Test-Path -LiteralPath $executable -PathType Leaf)) {
        throw "WINDOW executable was not found: $executable"
    }

    Write-Output "Running WINDOW executable: $executable"
    $process = Start-Process `
        -FilePath $executable `
        -WorkingDirectory (Split-Path $executable) `
        -WindowStyle Hidden `
        -Wait `
        -PassThru
    if ($process.ExitCode -ne 0) {
        throw "window.exe failed with exit code $($process.ExitCode)"
    }
    Write-Output 'WINDOW executable completed.'
} catch {
    Write-Error $_ -ErrorAction Continue
    exit 1
}
