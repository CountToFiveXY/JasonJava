package jasonjava.handler;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskHandlerTest {
    @Test
    void gameModeRunsDuringEventWhileResetWaits() throws Exception {
        Path event = Path.of("event.ps1");
        Path reset = Path.of("reset.ps1");
        Path gameMode = Path.of("game-mode.ps1");
        CountDownLatch eventStarted = new CountDownLatch(1);
        CountDownLatch releaseEvent = new CountDownLatch(1);
        CountDownLatch resetSubmitted = new CountDownLatch(1);
        CountDownLatch resetStarted = new CountDownLatch(1);

        TaskHandler handler = new TaskHandler(
                Map.of(TaskType.EVENT, event, TaskType.RESET, reset, TaskType.GAME_MODE, gameMode),
                Duration.ofSeconds(5),
                (script, arguments, timeout) -> {
                    if (script.equals(event)) {
                        eventStarted.countDown();
                        assertTrue(releaseEvent.await(5, TimeUnit.SECONDS));
                    }
                    if (script.equals(reset)) resetStarted.countDown();
                }
        );

        var threads = Executors.newFixedThreadPool(3);
        try {
            var runningEvent = threads.submit(() -> {
                handler.handle(new TaskCommand(TaskType.EVENT, 1));
                return null;
            });
            assertTrue(eventStarted.await(2, TimeUnit.SECONDS));
            var waitingReset = threads.submit(() -> {
                resetSubmitted.countDown();
                handler.handle(TaskCommand.reset());
                return null;
            });
            assertTrue(resetSubmitted.await(2, TimeUnit.SECONDS));
            threads.submit(() -> {
                handler.handle(TaskCommand.gameMode());
                return null;
            }).get(2, TimeUnit.SECONDS);
            assertFalse(resetStarted.await(100, TimeUnit.MILLISECONDS));

            releaseEvent.countDown();
            runningEvent.get(2, TimeUnit.SECONDS);
            waitingReset.get(2, TimeUnit.SECONDS);
            assertTrue(resetStarted.await(2, TimeUnit.SECONDS));
        } finally {
            releaseEvent.countDown();
            threads.shutdownNow();
        }
    }

    @Test
    void stopInterruptsAnActiveEventAndLeavesWorkerAvailable() throws Exception {
        var started = new CountDownLatch(1);
        var waitForStop = new CountDownLatch(1);
        var handler = new TaskHandler(
                Map.of(TaskType.EVENT, Path.of("event.ps1"), TaskType.RESET, Path.of("reset.ps1")),
                Duration.ofSeconds(5),
                (script, arguments, timeout) -> {
                    if (script.equals(Path.of("event.ps1"))) {
                        started.countDown();
                        waitForStop.await();
                    }
                }
        );
        var thread = Executors.newSingleThreadExecutor();
        try {
            var event = thread.submit(() -> {
                handler.handle(new TaskCommand(TaskType.EVENT, 8));
                return null;
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            handler.stopActiveTask(Instant.now());
            var error = assertThrows(ExecutionException.class, () -> event.get(2, TimeUnit.SECONDS));
            assertInstanceOf(TaskHandler.TaskCancelled.class, error.getCause());
            handler.handle(TaskCommand.reset());
        } finally {
            waitForStop.countDown();
            thread.shutdownNow();
        }
    }
}
