package jasonjava.handler;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class RefillTracker {
    private static final Logger LOGGER = Logger.getLogger(RefillTracker.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();

    public record Result(String task_id, String status, String error, String start_time, String finish_time, String run_id) {
        public Result(String taskId, String status, String error) {
            this(taskId, status, error, null, null, null);
        }
    }

    @FunctionalInterface
    public interface ResultPublisher {
        void publish(Result result) throws Exception;
    }

    private final Path directory;
    private final ResultPublisher publisher;

    public RefillTracker(Path directory, ResultPublisher publisher) {
        this.directory = directory;
        this.publisher = publisher;
    }

    public synchronized void run(UUID taskId, TaskCommand task, TaskHandler handler) throws Exception {
        run(taskId, null, task, handler);
    }

    public synchronized void run(UUID taskId, String runId, TaskCommand task, TaskHandler handler) throws Exception {
        Files.createDirectories(directory);
        String taskKey = taskId.toString();
        String id = runId == null ? taskKey : runId;
        Path claim = directory.resolve(id + ".started");
        Path saved = directory.resolve(id + ".json");

        // Keep the claim even when the script or the process fails partway through.
        boolean claimed = false;
        try {
            Files.createFile(claim);
            claimed = true;
        } catch (FileAlreadyExistsException ignored) {
            // On redelivery, only resend a result.
        }
        if (!claimed && Files.exists(saved)) {
            publisher.publish(JSON.readValue(saved.toFile(), Result.class));
            return;
        }

        Result result;
        if (claimed) {
            var startTime = new AtomicReference<String>();
            try {
                handler.handle(task, runId, () -> {
                    startTime.set(Instant.now().toString());
                    LOGGER.info(() -> "Started " + task.type() + " " + id);
                    try {
                        publisher.publish(new Result(taskKey, "RUNNING", null, startTime.get(), null, runId));
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                    } catch (Exception exception) {
                        LOGGER.log(Level.WARNING, "Could not publish " + task.type() + " start for " + id, exception);
                    }
                });
                result = new Result(taskKey, "SUCCEEDED", null, startTime.get(), Instant.now().toString(), runId);
            } catch (TaskHandler.TaskCancelled exception) {
                result = new Result(taskKey, "CANCELLED", null, startTime.get(), Instant.now().toString(), runId);
            } catch (Exception exception) {
                String finishTime = Instant.now().toString();
                LOGGER.log(Level.WARNING, task.type() + " failed for " + id, exception);
                result = new Result(taskKey, "FAILED", "The task script failed. See the Windows worker log.",
                        startTime.get(), finishTime, runId);
            }
        } else {
            result = new Result(taskKey, "UNKNOWN", "The worker stopped before saving the task outcome.",
                    null, null, runId);
        }

        Path temporary = Files.createTempFile(directory, id, ".tmp");
        try {
            Files.writeString(temporary, JSON.writeValueAsString(result), StandardOpenOption.SYNC);
            Files.move(temporary, saved, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
        publisher.publish(result);
        LOGGER.info("Finished " + task.type() + " " + id + " with status " + result.status());
    }
}
