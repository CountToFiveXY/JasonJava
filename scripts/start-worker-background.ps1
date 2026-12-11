$ErrorActionPreference = 'Stop'

try {
    $repo = Split-Path $PSScriptRoot -Parent
    $java = (Get-Command javaw.exe -CommandType Application -ErrorAction Stop).Source
    $arguments = '-Xms16m -Xmx128m'
    $output = @{}
    if (-not (Test-Path Env:JASON_LOG_STORAGE_BUCKET)) {
        $env:JASON_LOG_STORAGE_BUCKET = 'jasonapp_logs'
    }
    $logDestination = 'Google Cloud Storage (jasonjava hourly objects)'
    if ([string]::IsNullOrWhiteSpace($env:JASON_LOG_STORAGE_BUCKET)) {
        $logs = Join-Path $env:USERPROFILE 'Documents\JasonApp\Logs'
        New-Item -ItemType Directory -Path $logs -Force | Out-Null
        $arguments += ' -Djava.util.logging.config.file=config\logging.properties'
        $output.RedirectStandardOutput = Join-Path $logs 'worker-stdout.log'
        $output.RedirectStandardError = Join-Path $logs 'worker-stderr.log'
        $logDestination = $logs
    }
    $arguments += ' -jar target\jasonjava-1.0.0-SNAPSHOT.jar'
    $worker = Start-Process -FilePath $java -WorkingDirectory $repo -WindowStyle Hidden -PassThru `
        -ArgumentList $arguments @output
    if ($worker.WaitForExit(3000)) {
        throw "Worker exited during startup (code $($worker.ExitCode)). Check $logDestination."
    }
    Write-Output "JasonJava started in the background (PID $($worker.Id)). Logs: $logDestination"
} catch {
    Write-Error $_ -ErrorAction Continue
    exit 1
}
