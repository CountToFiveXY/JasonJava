$ErrorActionPreference = 'Stop'
$executable = Join-Path $PSScriptRoot 'exe\open_packs.exe'

try {
    if (-not (Test-Path -LiteralPath $executable -PathType Leaf)) {
        throw "Packs executable was not found: $executable"
    }

    $process = Start-Process -FilePath $executable -WorkingDirectory (Split-Path $executable) -Wait -PassThru
    if ($process.ExitCode -ne 0) {
        throw "Packs executable failed with exit code $($process.ExitCode)"
    }
} catch {
    Write-Error $_ -ErrorAction Continue
    exit 1
}
