package jasonjava.polling;

import com.google.cloud.pubsub.v1.AckReplyConsumer;
import com.google.cloud.pubsub.v1.MessageReceiver;
import com.google.pubsub.v1.PubsubMessage;
import jasonjava.handler.TaskCommand;
import jasonjava.handler.TaskHandler;
import jasonjava.handler.TaskType;
import jasonjava.handler.RefillTracker;
import jasonjava.handler.SequenceRunner;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class TaskMessageReceiver implements MessageReceiver {
    private static final Logger LOGGER = Logger.getLogger(TaskMessageReceiver.class.getName());

    private static final Pattern RUN_ID = Pattern.compile(
            "([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})-r([1-9][0-9]?)");

    private final TaskMessageParser parser;
    private final TaskHandler handler;
    private final RefillTracker refillTracker;
    private final SequenceRunner sequences;

    public TaskMessageReceiver(TaskMessageParser parser, TaskHandler handler) {
        this(parser, handler, null);
    }

    public TaskMessageReceiver(TaskMessageParser parser, TaskHandler handler, RefillTracker refillTracker) {
        this(parser, handler, refillTracker, null);
    }

    public TaskMessageReceiver(TaskMessageParser parser, TaskHandler handler, RefillTracker refillTracker,
                               SequenceRunner sequences) {
        this.parser = parser;
        this.handler = handler;
        this.refillTracker = refillTracker;
        this.sequences = sequences;
    }

    @Override
    public void receiveMessage(PubsubMessage message, AckReplyConsumer consumer) {
        if ("sequence".equals(message.getAttributesMap().get("job_kind")) && sequences != null) {
            receiveSequence(message, consumer);
            return;
        }
        final TaskCommand task;
        final UUID taskId;
        final String runId;
        try {
            task = parser.parse(message.getData().toByteArray());
            String id = message.getAttributesMap().get("task_id");
            boolean tracked = switch (task.type()) {
                case REFILL_ADS, EVENT, PACKS, START_GAME, WINDOW, RESET, CLOSE_GAME, ROUTE -> true;
                default -> false;
            };
            var match = RUN_ID.matcher(id == null ? "" : id);
            if (match.matches()) {
                if ((task.type() != TaskType.EVENT && task.type() != TaskType.REFILL_ADS) || task.repeat() != 1) {
                    throw new IOException("Run IDs require a single Event or Refill run");
                }
                taskId = UUID.fromString(match.group(1));
                runId = id;
            } else {
                taskId = tracked && id != null ? UUID.fromString(id) : null;
                runId = null;
            }
        } catch (IOException | RuntimeException exception) {
            LOGGER.log(
                    Level.WARNING,
                    "Discarding invalid Pub/Sub message " + message.getMessageId(),
                    exception
            );
            consumer.ack();
            return;
        }

        String reference = runId == null ? message.getMessageId() : runId;
        try {
            LOGGER.info(() -> "Received event " + task.type() + " " + reference);
            if (task.type() == TaskType.STOP) {
                var published = message.getPublishTime();
                var requestedAt = java.time.Instant.ofEpochSecond(published.getSeconds(), published.getNanos());
                if (sequences == null || !sequences.stopActive(requestedAt)) handler.stopActiveTask(requestedAt);
            } else if (taskId == null) {
                handler.handle(task);
                LOGGER.info(() -> "Completed " + task.type() + " from message " + message.getMessageId());
            } else {
                if (refillTracker == null) {
                    throw new IllegalStateException("Tracked task requires a result publisher");
                }
                refillTracker.run(taskId, runId, task, handler);
                LOGGER.info(() -> "Published " + task.type() + " result for " + (runId == null ? taskId : runId));
            }
            consumer.ack();
        } catch (TaskHandler.TaskCancelled exception) {
            LOGGER.info(() -> "Cancelled " + task.type() + " from message " + message.getMessageId());
            consumer.ack();
        } catch (Exception exception) {
            LOGGER.log(
                    Level.SEVERE,
                    "Task " + task.type() + " " + reference + " failed; Pub/Sub may redeliver message " + message.getMessageId(),
                    exception
            );
            consumer.nack();
        }
    }
    private void receiveSequence(PubsubMessage message, AckReplyConsumer consumer) {
        final UUID id;
        final java.util.List<SequenceRunner.Step> steps;
        try {
            id = UUID.fromString(message.getAttributesMap().get("task_id"));
            steps = SequenceRunner.parse(message.getData().toByteArray());
        } catch (IOException | RuntimeException failure) {
            LOGGER.log(Level.WARNING, "Discarding invalid sequence " + message.getMessageId(), failure);
            consumer.ack();
            return;
        }
        try {
            sequences.accept(id, steps);
            consumer.ack();
        } catch (IOException failure) {
            LOGGER.log(Level.WARNING, "Could not save sequence " + id, failure);
            consumer.nack();
        }
    }
}
