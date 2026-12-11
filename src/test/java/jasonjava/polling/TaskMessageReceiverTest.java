package jasonjava.polling;

import com.google.cloud.pubsub.v1.AckReplyConsumer;
import com.google.protobuf.ByteString;
import com.google.pubsub.v1.PubsubMessage;
import jasonjava.execution.ScriptExecutor;
import jasonjava.handler.TaskHandler;
import jasonjava.handler.TaskType;
import jasonjava.handler.RefillTracker;
import jasonjava.handler.SequenceRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskMessageReceiverTest {
    @Test
    void acknowledgesSequenceOnDurableAcceptanceWithoutWaitingForExecution(@TempDir Path directory)
            throws IOException {
        UUID id = UUID.randomUUID();
        RecordingConsumer consumer = new RecordingConsumer();
        PubsubMessage request = message("{\"type\":\"SEQUENCE\",\"steps\":[\"EVENT\",90]}").toBuilder()
                .putAttributes("job_kind", "sequence")
                .putAttributes("task_id", id.toString())
                .build();
        try (var runner = new SequenceRunner(directory, null, result -> {})) {
            var receiver = new TaskMessageReceiver(new TaskMessageParser(), null, null, runner);
            receiver.receiveMessage(request, consumer);
            assertTrue(Files.isRegularFile(directory.resolve(id + ".json")));
            assertEquals(1, consumer.acks);
            assertEquals(0, consumer.nacks);
        }
    }

    @Test
    void acknowledgesOnlyAfterSuccessfulExecution() {
        RecordingExecutor executor = new RecordingExecutor(false);
        RecordingConsumer consumer = new RecordingConsumer();

        receiver(executor).receiveMessage(message("{\"type\":\"RESET\"}"), consumer);

        assertEquals(Path.of("reset.ps1"), executor.executed);
        assertEquals(List.of(), executor.arguments);
        assertEquals(1, executor.executionCount);
        assertEquals(1, consumer.acks);
        assertEquals(0, consumer.nacks);
    }

    @Test
    void passesRefillRepeatToOneScriptProcess() {
        RecordingExecutor executor = new RecordingExecutor(false);
        RecordingConsumer consumer = new RecordingConsumer();

        receiver(executor).receiveMessage(
                message("{\"type\":\"REFILL_ADS\",\"repeat\":12}"),
                consumer
        );

        assertEquals(Path.of("refill.ps1"), executor.executed);
        assertEquals(List.of("-Repeat", "12"), executor.arguments);
        assertEquals(1, executor.executionCount);
        assertEquals(1, consumer.acks);
    }

    @Test
    void runsStartGameScriptOnceWithoutArguments() {
        RecordingExecutor executor = new RecordingExecutor(false);
        RecordingConsumer consumer = new RecordingConsumer();

        receiver(executor).receiveMessage(message("{\"type\":\"START_GAME\"}"), consumer);

        assertEquals(Path.of("start-game.ps1"), executor.executed);
        assertEquals(List.of(), executor.arguments);
        assertEquals(1, executor.executionCount);
        assertEquals(1, consumer.acks);
    }

    @Test
    void runsCloseGameScriptOnceWithoutArguments() {
        RecordingExecutor executor = new RecordingExecutor(false);
        RecordingConsumer consumer = new RecordingConsumer();

        receiver(executor).receiveMessage(message("{\"type\":\"CLOSE_GAME\"}"), consumer);

        assertEquals(Path.of("close-game.ps1"), executor.executed);
        assertEquals(List.of(), executor.arguments);
        assertEquals(1, executor.executionCount);
        assertEquals(1, consumer.acks);
    }

    @Test
    void runsWindowScriptOnceWithoutArguments() {
        RecordingExecutor executor = new RecordingExecutor(false);
        RecordingConsumer consumer = new RecordingConsumer();

        receiver(executor).receiveMessage(message("{\"type\":\"WINDOW\"}"), consumer);

        assertEquals(Path.of("window.ps1"), executor.executed);
        assertEquals(List.of(), executor.arguments);
        assertEquals(1, executor.executionCount);
        assertEquals(1, consumer.acks);
    }

    @Test
    void runsMuteScriptOnceWithoutArguments() {
        RecordingExecutor executor = new RecordingExecutor(false);
        RecordingConsumer consumer = new RecordingConsumer();

        receiver(executor).receiveMessage(message("{\"type\":\"GAME_MODE\"}"), consumer);

        assertEquals(Path.of("game-mode.ps1"), executor.executed);
        assertEquals(List.of(), executor.arguments);
        assertEquals(1, executor.executionCount);
        assertEquals(1, consumer.acks);
    }

    @Test
    void negativelyAcknowledgesScriptFailure() {
        RecordingExecutor executor = new RecordingExecutor(true);
        RecordingConsumer consumer = new RecordingConsumer();

        receiver(executor).receiveMessage(message("{\"type\":\"RESET\"}"), consumer);

        assertEquals(0, consumer.acks);
        assertEquals(1, consumer.nacks);
    }

    @Test
    void discardsInvalidMessagesWithoutExecutingThem() {
        RecordingExecutor executor = new RecordingExecutor(false);
        RecordingConsumer consumer = new RecordingConsumer();

        receiver(executor).receiveMessage(message("{\"type\":\"NOT_ALLOWED\"}"), consumer);

        assertNull(executor.executed);
        assertEquals(1, consumer.acks);
        assertEquals(0, consumer.nacks);
    }

    @Test
    void usesReadableRunIdForExecutionAndResults(@TempDir Path journal) {
        var results = new ArrayList<RefillTracker.Result>();
        var executor = new RecordingExecutor(false);
        var receiver = receiver(executor, new RefillTracker(journal, results::add));
        String parent = UUID.randomUUID().toString();
        String runId = parent + "-r3";
        var request = message("{\"type\":\"REFILL_ADS\",\"repeat\":1}").toBuilder()
                .putAttributes("task_id", runId).build();
        var consumer = new RecordingConsumer();

        receiver.receiveMessage(request, consumer);
        receiver.receiveMessage(request, consumer);

        assertEquals(1, executor.executionCount);
        assertEquals(2, consumer.acks);
        assertTrue(Files.exists(journal.resolve(runId + ".json")));
        assertEquals(List.of(parent, parent, parent), results.stream().map(RefillTracker.Result::task_id).toList());
        assertEquals(List.of(runId, runId, runId), results.stream().map(RefillTracker.Result::run_id).toList());
    }

    @Test
    void reportsResultsForTrackedCommands(@TempDir Path journal) {
        var results = new ArrayList<RefillTracker.Result>();
        var executor = new RecordingExecutor(false);
        var receiver = receiver(executor, new RefillTracker(journal, results::add));
        for (var type : List.of(TaskType.START_GAME, TaskType.WINDOW, TaskType.RESET, TaskType.CLOSE_GAME, TaskType.ROUTE)) {
            results.clear();
            String id = UUID.randomUUID().toString();
            var command = message("{\"type\":\"" + type.name() + "\"}").toBuilder()
                    .putAttributes("task_id", id).build();
            var consumer = new RecordingConsumer();
            receiver.receiveMessage(command, consumer);
            assertEquals(1, consumer.acks);
            assertEquals(List.of("RUNNING", "SUCCEEDED"), results.stream().map(RefillTracker.Result::status).toList());
            assertEquals(List.of(id, id), results.stream().map(RefillTracker.Result::task_id).toList());
            var started = results.get(0);
            var finished = results.get(1);
            assertEquals(started.start_time(), finished.start_time());
            assertNull(started.finish_time());
            assertTrue(!Instant.parse(finished.finish_time()).isBefore(Instant.parse(started.start_time())));
        }
        results.clear();
        var consumer = new RecordingConsumer();
        receiver.receiveMessage(message("{\"type\":\"RESET\"}"), consumer);
        assertEquals(1, consumer.acks);
        assertEquals(List.of(), results);
        assertEquals(6, executor.executionCount);
    }

    private TaskMessageReceiver receiver(RecordingExecutor executor) {
        return receiver(executor, null);
    }

    private TaskMessageReceiver receiver(RecordingExecutor executor, RefillTracker tracker) {
        TaskHandler handler = new TaskHandler(
                Map.of(
                        TaskType.RESET, Path.of("reset.ps1"),
                        TaskType.REFILL_ADS, Path.of("refill.ps1"),
                        TaskType.START_GAME, Path.of("start-game.ps1"),
                        TaskType.CLOSE_GAME, Path.of("close-game.ps1"),
                        TaskType.ROUTE, Path.of("route.ps1"),
                        TaskType.WINDOW, Path.of("window.ps1"),
                        TaskType.GAME_MODE, Path.of("game-mode.ps1")
                ),
                Duration.ofSeconds(30),
                executor
        );
        return new TaskMessageReceiver(new TaskMessageParser(), handler, tracker);
    }

    private PubsubMessage message(String json) {
        return PubsubMessage.newBuilder()
                .setMessageId("test-message")
                .setData(ByteString.copyFromUtf8(json))
                .build();
    }

    private static final class RecordingExecutor implements ScriptExecutor {
        private final boolean fail;
        private Path executed;
        private List<String> arguments;
        private int executionCount;

        private RecordingExecutor(boolean fail) {
            this.fail = fail;
        }

        @Override
        public void execute(Path script, List<String> arguments, Duration timeout) throws IOException {
            executed = script;
            this.arguments = arguments;
            executionCount++;
            if (fail) {
                throw new IOException("test failure");
            }
        }
    }

    private static final class RecordingConsumer implements AckReplyConsumer {
        private int acks;
        private int nacks;

        @Override
        public void ack() {
            acks++;
        }

        @Override
        public void nack() {
            nacks++;
        }
    }
}
