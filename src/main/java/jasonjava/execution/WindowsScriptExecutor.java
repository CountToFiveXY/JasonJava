package jasonjava.execution;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class WindowsScriptExecutor implements ScriptExecutor {
    private static final Logger LOGGER = Logger.getLogger(WindowsScriptExecutor.class.getName());

    @Override
    public void execute(
            Path script,
            List<String> arguments,
            Duration timeout
    ) throws IOException, InterruptedException {
        execute(script, arguments, timeout, null);
    }

    @Override
    public void execute(Path script, List<String> arguments, Duration timeout, String runId)
            throws IOException, InterruptedException {
        String logPrefix = runId == null ? "" : "[" + runId + "] ";
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        List<String> command = commandFor(script, arguments);
        ProcessBuilder builder = new ProcessBuilder(command).directory(script.getParent().toFile());
        Process process = (runId == null ? builder.inheritIO() : builder.redirectErrorStream(true)).start();

        Thread output = null;
        if (runId != null) {
            output = new Thread(() -> {
                try (var reader = process.inputReader()) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        LOGGER.info(logPrefix + script.getFileName() + ": " + line);
                    }
                } catch (IOException exception) {
                    LOGGER.log(Level.WARNING, logPrefix + "Could not read output from " + script.getFileName(), exception);
                }
            }, "script-output");
            output.setDaemon(true);
            output.start();
        }

        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroy();
                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
                throw new IOException("Script timed out after " + timeout.toSeconds() + " seconds");
            }
            if (output != null) output.join(1000);
            if (process.exitValue() != 0) {
                throw new IOException("Script exited with code " + process.exitValue());
            }
        } catch (InterruptedException exception) {
            if (process.isAlive()) {
                // Kill the Windows script tree, including the macro executable it launched.
                try {
                    Process killer = new ProcessBuilder("taskkill.exe", "/PID", Long.toString(process.pid()),
                            "/T", "/F").redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                    if (!killer.waitFor(5, TimeUnit.SECONDS)) {
                        killer.destroyForcibly();
                    }
                } finally {
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                }
            }
            throw exception;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    public static List<String> commandFor(Path script) {
        return commandFor(script, List.of());
    }

    public static List<String> commandFor(Path script, List<String> arguments) {
        String file = script.toString();
        String lowerName = script.getFileName().toString().toLowerCase(Locale.ROOT);
        List<String> command = new ArrayList<>();
        if (lowerName.endsWith(".ps1")) {
            command.addAll(List.of(
                    "powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive",
                    "-ExecutionPolicy", "Bypass", "-File", file
            ));
        } else if (lowerName.endsWith(".bat") || lowerName.endsWith(".cmd")) {
            command.addAll(List.of("cmd.exe", "/d", "/s", "/c", "\"" + file + "\""));
        } else if (lowerName.endsWith(".exe")) {
            command.add(file);
        } else {
            throw new IllegalArgumentException(
                    "Unsupported script type for " + script + "; use .ps1, .bat, .cmd, or .exe"
            );
        }
        command.addAll(arguments);
        return List.copyOf(command);
    }
}
