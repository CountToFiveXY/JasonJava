package jasonjava.handler;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskHandlerTest {
    @Test
    void gameModeRunsDuringEventWhileResetWaits() throws Exception {
        Path event = Path.of("event.ps1");
        Path reset = Path.of("reset.ps1");
        Path gameMode = Path.of("mute.ps1");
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
}
