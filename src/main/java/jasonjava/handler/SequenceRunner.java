package jasonjava.handler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class SequenceRunner implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(SequenceRunner.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();

    public record Result(String task_id, String status, String error, int sequence_revision,
                         int completed_steps, String current_step, String wait_until) {}

    @FunctionalInterface
    public interface ResultPublisher {
        void publish(Result result) throws Exception;
    }

    public record Step(TaskType task, int seconds) {
        String label() {
            return task == null ? "Wait " + seconds + "s" : task.name();
        }
    }

    private record Job(UUID id, List<Step> steps, int cursor, int revision, long acceptedAt, String status,
                       boolean executing, long waitUntil, String error) {
        boolean pending() {
            return "SUBMITTED".equals(status) || "RUNNING".equals(status);
        }

        Job update(int cursor, String status, boolean executing, long waitUntil, String error) {
            return new Job(id, steps, cursor, revision + 1, acceptedAt, status, executing, waitUntil, error);
        }

        Result result() {
            return new Result(id.toString(), status, error, revision, cursor,
                    cursor < steps.size() ? steps.get(cursor).label() : null,
                    waitUntil > 0 ? Instant.ofEpochMilli(waitUntil).toString() : null);
        }
    }

    private final Path directory;
    private final TaskHandler handler;
    private final ResultPublisher publisher;
    private final Map<UUID, Job> jobs = new LinkedHashMap<>();
    private final Map<UUID, Integer> reported = new LinkedHashMap<>();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
    private final ScheduledExecutorService reporter = Executors.newSingleThreadScheduledExecutor();
    private Thread activeThread;
    private Instant activeSince;
    private boolean stopRequested;
    private volatile boolean closing;

    public SequenceRunner(Path directory, TaskHandler handler, ResultPublisher publisher) throws IOException {
        this.directory = directory;
        this.handler = handler;
        this.publisher = publisher;
        Files.createDirectories(directory);
        try (var paths = Files.list(directory)) {
            for (Path path : paths.filter(file -> file.toString().endsWith(".json")).sorted().toList()) {
                Job job = JSON.readValue(path.toFile(), Job.class);
                jobs.put(job.id(), job);
            }
        }
    }

    public void start() {
        executor.scheduleWithFixedDelay(this::runNext, 0, 1, TimeUnit.SECONDS);
        reporter.scheduleWithFixedDelay(this::report, 0, 2, TimeUnit.SECONDS);
    }

    public static List<Step> parse(byte[] payload) throws IOException {
        JsonNode root = JSON.readTree(payload);
        if (root == null || !"JOB".equals(root.path("type").asText())) {
            throw new IOException("Expected JOB");
        }
        JsonNode entries = root.path("steps");
        if (!entries.isArray() || entries.isEmpty() || entries.size() > 1000) {
            throw new IOException("Expected 1 to 1000 sequence steps");
        }
        List<Step> steps = new ArrayList<>();
        long totalWait = 0;
        for (JsonNode entry : entries) {
            if (entry.isTextual()) {
                TaskType task = TaskType.valueOf(entry.asText());
                if (task == TaskType.STOP) throw new IOException("STOP is not a sequence step");
                steps.add(new Step(task, 0));
            } else if (entry.isIntegralNumber() && entry.canConvertToInt() && entry.asInt() > 0) {
                totalWait += entry.asInt();
                if (totalWait > 86400) throw new IOException("Sequence waits exceed 24 hours");
                steps.add(new Step(null, entry.asInt()));
            } else {
                throw new IOException("Expected a task name or a positive wait duration");
            }
        }
        return List.copyOf(steps);
    }

    public synchronized void accept(UUID id, List<Step> steps) throws IOException {
        Job existing = jobs.get(id);
        if (existing != null) {
            if (!existing.steps().equals(steps)) throw new IOException("Sequence ID has different steps");
            return;
        }
        save(new Job(id, steps, 0, 1, System.currentTimeMillis(), "SUBMITTED", false, 0, null));
    }

    public synchronized boolean stopActive(Instant requestedAt) {
        if (activeThread == null || requestedAt.isBefore(activeSince)) return false;
        stopRequested = true;
        activeThread.interrupt();
        return true;
    }

    private synchronized void save(Job job) throws IOException {
        Path path = directory.resolve(job.id() + ".json");
        Path temp = Files.createTempFile(directory, "sequence-", ".tmp");
        try {
            Files.write(temp, JSON.writeValueAsBytes(job), StandardOpenOption.SYNC);
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            jobs.put(job.id(), job);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    void runNext() {
        Job job;
        synchronized (this) {
            if (closing || activeThread != null) return;
            job = jobs.values().stream().filter(Job::pending)
                    .min(Comparator.comparingLong(Job::acceptedAt)).orElse(null);
            if (job == null) return;
            activeThread = Thread.currentThread();
            activeSince = Instant.now();
            stopRequested = false;
        }

        try {
            if (job.executing()) {
                save(job.update(job.cursor(), "UNKNOWN", false, 0,
                        "Windows restarted during this action. Its outcome needs review."));
                return;
            }

            while (job.pending()) {
                Step step = job.steps().get(job.cursor());
                synchronized (this) {
                    if (closing) return;
                    if (stopRequested) {
                        Thread.interrupted();
                        save(job.update(job.cursor(), "CANCELLED", false, 0, null));
                        return;
                    }
                    long deadline = job.waitUntil();
                    if (step.task() == null && deadline == 0) {
                        deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(step.seconds());
                    }
                    job = job.update(job.cursor(), "RUNNING", step.task() != null, deadline, null);
                    save(job);
                }

                try {
                    if (step.task() == null) {
                        Thread.sleep(Math.max(0, job.waitUntil() - System.currentTimeMillis()));
                    } else {
                        handler.handle(new TaskCommand(step.task(), 1));
                    }
                } catch (Exception failure) {
                    synchronized (this) {
                        if (closing && !stopRequested) return;
                        Thread.interrupted();
                        boolean cancelled = stopRequested || failure instanceof TaskHandler.TaskCancelled;
                        String error = cancelled ? null : failure.getMessage();
                        if (!cancelled && (error == null || error.isBlank())) error = failure.getClass().getSimpleName();
                        if (error != null && error.length() > 500) error = error.substring(0, 500);
                        save(job.update(job.cursor(), cancelled ? "CANCELLED" : "FAILED", false, 0, error));
                    }
                    return;
                }

                synchronized (this) {
                    if (stopRequested) Thread.interrupted();
                    int cursor = job.cursor() + 1;
                    String status = cursor == job.steps().size() ? "SUCCEEDED"
                            : stopRequested ? "CANCELLED" : "RUNNING";
                    job = job.update(cursor, status, false, 0, null);
                    save(job);
                }
            }
        } catch (IOException failure) {
            LOGGER.log(Level.SEVERE, "Could not checkpoint sequence " + job.id(), failure);
        } finally {
            synchronized (this) {
                activeThread = null;
                Thread.interrupted();
            }
        }
    }

    void report() {
        List<Job> snapshot;
        synchronized (this) {
            snapshot = List.copyOf(jobs.values());
        }
        for (Job job : snapshot) {
            if (reported.getOrDefault(job.id(), 0) >= job.revision()) continue;
            try {
                publisher.publish(job.result());
                reported.put(job.id(), job.revision());
            } catch (Exception failure) {
                LOGGER.log(Level.WARNING, "Could not publish sequence " + job.id() + "; will retry", failure);
                return;
            }
        }
    }

    @Override
    public void close() {
        closing = true;
        executor.shutdownNow();
        reporter.shutdownNow();
    }
}
