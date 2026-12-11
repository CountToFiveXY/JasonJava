package jasonjava.handler;

import jasonjava.execution.ScriptExecutor;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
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

    private final Object activeLock = new Object();
    private Thread activeTask;
    private Instant activeSince;
    private boolean stopRequested;

    public static final class TaskCancelled extends Exception {}

    public void stopActiveTask(Instant requestedAt) {
        synchronized (activeLock) {
            if (activeTask != null && !stopRequested && !requestedAt.isBefore(activeSince)) {
                stopRequested = true;
                activeTask.interrupt();
            }
        }
    }

    public TaskHandler(Map<TaskType, Path> scripts, Duration timeout, ScriptExecutor executor) {
        this.scripts = scripts;
        this.timeout = timeout;
        this.executor = executor;
    }

    public void handle(TaskCommand task) throws Exception {
        handle(task, null, () -> {});
    }

    void handle(TaskCommand task, String runId, Runnable onStart) throws Exception {
        if (task.type() == TaskType.GAME_MODE) {
            synchronized (gameModeLock) {
                onStart.run();
                execute(task, runId);
            }
            return;
        }
        synchronized (gameCommandsLock) {
            synchronized (activeLock) {
                activeTask = Thread.currentThread();
                activeSince = Instant.now();
                stopRequested = false;
            }
            try {
                onStart.run();
                if (Thread.interrupted()) throw new InterruptedException();
                execute(task, runId);
            } catch (InterruptedException exception) {
                throw new TaskCancelled();
            } finally {
                synchronized (activeLock) {
                    activeTask = null;
                    if (Thread.interrupted()) {
                        throw new TaskCancelled();
                    }
                }
            }
        }
    }

    private void execute(TaskCommand task, String runId) throws Exception {
        Path script = scripts.get(task.type());
        if (script == null) {
            throw new IllegalArgumentException("No script configured for task " + task.type());
        }
        List<String> arguments = task.type() == TaskType.REFILL_ADS || task.type() == TaskType.EVENT
                ? List.of("-Repeat", Integer.toString(task.repeat()))
                : List.of();
        String logPrefix = runId == null ? "" : "[" + runId + "] ";
        LOGGER.info(() -> logPrefix + "Running script " + script + " for event " + task.type()
                + " with arguments " + arguments);
        executor.execute(script, arguments, timeout, runId);
        LOGGER.info(() -> logPrefix + "Completed script " + script + " for event " + task.type());
    }
}
