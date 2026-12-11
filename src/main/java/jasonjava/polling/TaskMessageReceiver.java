package jasonjava.polling;

import com.google.cloud.pubsub.v1.AckReplyConsumer;
import com.google.cloud.pubsub.v1.MessageReceiver;
import com.google.pubsub.v1.PubsubMessage;
import jasonjava.handler.TaskCommand;
import jasonjava.handler.TaskHandler;
import jasonjava.handler.TaskType;
import jasonjava.handler.RefillTracker;

import java.io.IOException;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class TaskMessageReceiver implements MessageReceiver {
    private static final Logger LOGGER = Logger.getLogger(TaskMessageReceiver.class.getName());

    private final TaskMessageParser parser;
    private final TaskHandler handler;
    private final RefillTracker refillTracker;

    public TaskMessageReceiver(TaskMessageParser parser, TaskHandler handler) {
        this(parser, handler, null);
    }

    public TaskMessageReceiver(TaskMessageParser parser, TaskHandler handler, RefillTracker refillTracker) {
        this.parser = parser;
        this.handler = handler;
        this.refillTracker = refillTracker;
    }

    @Override
    public void receiveMessage(PubsubMessage message, AckReplyConsumer consumer) {
        final TaskCommand task;
        final UUID taskId;
        try {
            task = parser.parse(message.getData().toByteArray());
            String id = message.getAttributesMap().get("task_id");
            boolean tracked = switch (task.type()) {
                case REFILL_ADS, EVENT, PACKS, START_GAME, WINDOW, RESET, CLOSE_GAME -> true;
                default -> false;
            };
            taskId = tracked && id != null ? UUID.fromString(id) : null;
        } catch (IOException | RuntimeException exception) {
            LOGGER.log(
                    Level.WARNING,
                    "Discarding invalid Pub/Sub message " + message.getMessageId(),
                    exception
            );
            consumer.ack();
            return;
        }

        try {
            LOGGER.info(() -> "Received event " + task.type() + " from message " + message.getMessageId());
            if (task.type() == TaskType.STOP) {
                var published = message.getPublishTime();
                handler.stopActiveTask(java.time.Instant.ofEpochSecond(published.getSeconds(), published.getNanos()));
            } else if (taskId == null) {
                handler.handle(task);
                LOGGER.info(() -> "Completed " + task.type() + " from message " + message.getMessageId());
            } else {
                if (refillTracker == null) {
                    throw new IllegalStateException("Tracked task requires a result publisher");
                }
                refillTracker.run(taskId, task, handler);
                LOGGER.info(() -> "Published " + task.type() + " result for " + taskId);
            }
            consumer.ack();
        } catch (TaskHandler.TaskCancelled exception) {
            LOGGER.info(() -> "Cancelled " + task.type() + " from message " + message.getMessageId());
            consumer.ack();
        } catch (Exception exception) {
            LOGGER.log(
                    Level.SEVERE,
                    "Task " + task.type() + " failed; Pub/Sub may redeliver message " + message.getMessageId(),
                    exception
            );
            consumer.nack();
        }
    }
}
