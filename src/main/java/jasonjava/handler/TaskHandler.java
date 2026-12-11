package jasonjava.handler;

import jasonjava.execution.ScriptExecutor;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

public final class TaskHandler {
    private static final Logger LOGGER = Logger.getLogger(TaskHandler.class.getName());

    private final Map<TaskType, Path> scripts;
    private final Duration timeout;
    private final ScriptExecutor executor;
    private final Object gameModeLock = new Object();
    private final Object gameCommandsLock = new Object();

    public TaskHandler(Map<TaskType, Path> scripts, Duration timeout, ScriptExecutor executor) {
        this.scripts = scripts;
        this.timeout = timeout;
        this.executor = executor;
    }

    public void handle(TaskCommand task) throws Exception {
        // Old publishers can still leave Game Mode messages on the general subscription.
        Object lock = task.type() == TaskType.GAME_MODE ? gameModeLock : gameCommandsLock;
        synchronized (lock) {
            execute(task);
        }
    }

    private void execute(TaskCommand task) throws Exception {
        Path script = scripts.get(task.type());
        if (script == null) {
            throw new IllegalArgumentException("No script configured for task " + task.type());
        }
        List<String> arguments = task.type() == TaskType.REFILL_ADS || task.type() == TaskType.EVENT
                ? List.of("-Repeat", Integer.toString(task.repeat()))
                : List.of();
        LOGGER.info(() -> "Running script " + script + " for event " + task.type()
                + " with arguments " + arguments);
        executor.execute(script, arguments, timeout);
        LOGGER.info(() -> "Completed script " + script + " for event " + task.type());
    }
}
