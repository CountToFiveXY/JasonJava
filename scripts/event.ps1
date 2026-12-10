param(
    [ValidateRange(1, 99)]
    [int]$Repeat = 8
)

$ErrorActionPreference = 'Stop'
$executable = Join-Path $PSScriptRoot 'exe\event.exe'

try {
    if (-not (Test-Path -LiteralPath $executable -PathType Leaf)) {
        Write-Output "Event placeholder invoked for $Repeat runs. Add the executable at $executable."
        exit 0
    }

    for ($run = 1; $run -le $Repeat; $run++) {
        $process = Start-Process -FilePath $executable -WorkingDirectory (Split-Path $executable) -Wait -PassThru
        if ($process.ExitCode -ne 0) {
            throw "Event executable failed with exit code $($process.ExitCode)"
        }
    }
} catch {
    Write-Error $_ -ErrorAction Continue
    exit 1
}
