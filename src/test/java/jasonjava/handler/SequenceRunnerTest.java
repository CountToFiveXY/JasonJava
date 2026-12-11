package jasonjava.handler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SequenceRunnerTest {
    @TempDir Path directory;

    @Test
    void savedJobRunsInOrderWithReportingOfflineAndDoesNotRepeatAfterRestart() throws Exception {
        var steps = SequenceRunner.parse("""
                {"type":"JOB","steps":["EVENT","EVENT","REFILL_ADS","RESET","ROUTE"]}
                """.getBytes(StandardCharsets.UTF_8));
        UUID id = UUID.randomUUID();
        var executions = new ArrayList<String>();
        TaskHandler handler = new TaskHandler(Map.of(
                TaskType.EVENT, Path.of("event"), TaskType.REFILL_ADS, Path.of("ad"),
                TaskType.RESET, Path.of("reset"), TaskType.ROUTE, Path.of("route")),
                Duration.ofMinutes(10), (script, args, timeout) -> executions.add(script + args.toString()));

        try (var runner = new SequenceRunner(directory, handler, result -> { throw new IOException("offline"); })) {
            runner.accept(id, steps);
            runner.report();
        }
        try (var runner = new SequenceRunner(directory, handler, result -> { throw new IOException("offline"); })) {
            runner.runNext();
            runner.report();
        }

        List<SequenceRunner.Result> reports = new ArrayList<>();
        try (var runner = new SequenceRunner(directory, handler, reports::add)) {
            runner.accept(id, steps);
            runner.runNext();
            runner.report();
        }
        assertEquals(List.of("event[-Repeat, 1]", "event[-Repeat, 1]", "ad[-Repeat, 1]", "reset[]", "route[]"),
                executions);
        assertEquals(1, reports.size());
        assertEquals("SUCCEEDED", reports.get(0).status());
        assertEquals(5, reports.get(0).completed_steps());
    }

    @Test
    void interruptedActionIsReportedUnknownWithoutReplayingIt() throws Exception {
        UUID id = UUID.randomUUID();
        Files.writeString(directory.resolve(id + ".json"), """
                {"id":"%s","steps":[{"task":"EVENT","seconds":0}],"cursor":0,"revision":2,
                 "acceptedAt":1,"status":"RUNNING","executing":true,"waitUntil":0,"error":null}
                """.formatted(id));
        List<SequenceRunner.Result> reports = new ArrayList<>();
        try (var runner = new SequenceRunner(directory, null, reports::add)) {
            runner.runNext();
            runner.report();
        }
        assertEquals("UNKNOWN", reports.get(0).status());
        assertEquals("EVENT", reports.get(0).current_step());
        assertEquals(0, reports.get(0).completed_steps());
    }

    @Test
    void validatesWaitsAndDisallowsStopAsASequenceStep() {
        for (String steps : List.of("[\"STOP\"]", "[86400,1]", "[0]", "[]")) {
            byte[] payload = ("{\"type\":\"JOB\",\"steps\":" + steps + "}").getBytes(StandardCharsets.UTF_8);
            assertThrows(IOException.class, () -> SequenceRunner.parse(payload));
        }
    }

    @Test
    void rejectsRetiredSequenceMessageType() {
        byte[] payload = """
                {"type":"SEQUENCE","steps":["EVENT"]}
                """.getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> SequenceRunner.parse(payload));
    }

    @Test
    void reportsTheSavedDeadlineForWaitCountdowns() throws Exception {
        UUID id = UUID.randomUUID();
        Files.writeString(directory.resolve(id + ".json"), """
                {"id":"%s","steps":[{"task":null,"seconds":90}],"cursor":0,
                 "revision":2,"acceptedAt":1,"status":"RUNNING","executing":false,
                 "waitUntil":1760000090000,"error":null}
                """.formatted(id));
        List<SequenceRunner.Result> reports = new ArrayList<>();
        try (var runner = new SequenceRunner(directory, null, reports::add)) {
            runner.report();
        }
        assertEquals("Wait 90s", reports.get(0).current_step());
        assertEquals(java.time.Instant.ofEpochMilli(1760000090000L).toString(), reports.get(0).wait_until());
    }

    @Test
    void resumesAnExpiredWaitAndReportsTheExactFailedStep() throws Exception {
        UUID id = UUID.randomUUID();
        Files.writeString(directory.resolve(id + ".json"), """
                {"id":"%s","steps":[{"task":null,"seconds":90},{"task":"EVENT","seconds":0},
                 {"task":"EVENT","seconds":0}],"cursor":0,"revision":2,"acceptedAt":1,
                 "status":"RUNNING","executing":false,"waitUntil":1,"error":null}
                """.formatted(id));
        List<SequenceRunner.Result> reports = new ArrayList<>();
        var attempts = new ArrayList<Path>();
        TaskHandler handler = new TaskHandler(Map.of(TaskType.EVENT, Path.of("event")), Duration.ofMinutes(10),
                (path, args, timeout) -> {
                    attempts.add(path);
                    throw new IOException("Timed out");
                });
        try (var runner = new SequenceRunner(directory, handler, reports::add)) {
            runner.runNext();
            runner.report();
        }
        assertEquals(List.of(Path.of("event")), attempts);
        assertEquals("FAILED", reports.get(0).status());
        assertEquals("Timed out", reports.get(0).error());
        assertEquals(1, reports.get(0).completed_steps());
    }
}
