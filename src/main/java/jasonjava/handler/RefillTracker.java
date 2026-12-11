package jasonjava.handler;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class RefillTracker {
    private static final Logger LOGGER = Logger.getLogger(RefillTracker.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();

    public record Result(String task_id, String status, String error) {}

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
        Files.createDirectories(directory);
        String id = taskId.toString();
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
            try {
                publisher.publish(new Result(id, "RUNNING", null));
            } catch (Exception exception) {
                LOGGER.log(Level.WARNING, "Could not publish " + task.type() + " start for " + id, exception);
            }
            try {
                handler.handle(task);
                result = new Result(id, "SUCCEEDED", null);
            } catch (TaskHandler.TaskCancelled exception) {
                result = new Result(id, "CANCELLED", null);
            } catch (Exception exception) {
                LOGGER.log(Level.WARNING, task.type() + " failed for " + id, exception);
                result = new Result(id, "FAILED", "The task script failed. See the Windows worker log.");
            }
        } else {
            result = new Result(id, "UNKNOWN", "The worker stopped before saving the task outcome.");
        }

        Path temporary = Files.createTempFile(directory, id, ".tmp");
        try {
            Files.writeString(temporary, JSON.writeValueAsString(result), StandardOpenOption.SYNC);
            Files.move(temporary, saved, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
        publisher.publish(result);
    }
}
