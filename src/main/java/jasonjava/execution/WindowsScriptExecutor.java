package jasonjava.execution;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public final class WindowsScriptExecutor implements ScriptExecutor {
    @Override
    public void execute(
            Path script,
            List<String> arguments,
            Duration timeout
    ) throws IOException, InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        List<String> command = commandFor(script, arguments);
        Process process = new ProcessBuilder(command)
                .directory(script.getParent().toFile())
                .inheritIO()
                .start();

        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroy();
                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
                throw new IOException("Script timed out after " + timeout.toSeconds() + " seconds");
            }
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
