package jasonjava.handler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RefillTrackerTest {
    @TempDir Path directory;

    @Test
    void retriesReportingWithoutExecutingRefillAgain() throws Exception {
        UUID id = UUID.randomUUID();
        TaskCommand refill = new TaskCommand(TaskType.REFILL_ADS, 8);
        AtomicInteger executions = new AtomicInteger();
        TaskHandler handler = handler(executions);
        List<RefillTracker.Result> saved = new ArrayList<>();
        RefillTracker offline = new RefillTracker(directory, result -> {
            if ("SUCCEEDED".equals(result.status())) {
                saved.add(result);
                throw new IOException("Publish failed");
            }
        });
        assertThrows(IOException.class, () -> offline.run(id, refill, handler));

        List<RefillTracker.Result> published = new ArrayList<>();
        new RefillTracker(directory, published::add).run(id, refill, handler);

        assertEquals(1, executions.get());
        assertEquals(saved, published);
    }

    @Test
    void interruptedRefillReportsUnknownWithoutRepeatingIt() throws Exception {
        UUID id = UUID.randomUUID();
        Files.createFile(directory.resolve(id + ".started"));
        AtomicInteger executions = new AtomicInteger();
        List<RefillTracker.Result> published = new ArrayList<>();
        new RefillTracker(directory, published::add).run(
                id, new TaskCommand(TaskType.REFILL_ADS, 8), handler(executions));
        assertEquals(0, executions.get());
        assertEquals("UNKNOWN", published.get(0).status());
    }

    @Test
    void separateRunIdsExecuteOnceEachEvenWhenRedelivered() throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        TaskCommand refill = new TaskCommand(TaskType.REFILL_ADS, 1);
        AtomicInteger executions = new AtomicInteger();
        TaskHandler handler = handler(executions);
        List<RefillTracker.Result> published = new ArrayList<>();
        RefillTracker tracker = new RefillTracker(directory, published::add);

        tracker.run(first, refill, handler);
        tracker.run(first, refill, handler);
        tracker.run(second, refill, handler);

        assertEquals(2, executions.get());
        assertEquals(List.of(first.toString(), first.toString(), second.toString()), published.stream()
                .filter(result -> "SUCCEEDED".equals(result.status()))
                .map(RefillTracker.Result::task_id)
                .toList());
    }

    private TaskHandler handler(AtomicInteger executions) {
        return new TaskHandler(Map.of(TaskType.REFILL_ADS, Path.of("refill.ps1")),
                Duration.ofMinutes(10), (script, arguments, timeout) -> executions.incrementAndGet());
    }
}
