package jasonjava;

import com.google.api.gax.batching.FlowControlSettings;
import com.google.api.gax.batching.FlowController;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.cloud.pubsub.v1.Publisher;
import com.google.cloud.pubsub.v1.Subscriber;
import com.google.protobuf.ByteString;
import com.google.pubsub.v1.PubsubMessage;
import com.google.pubsub.v1.TopicName;
import jasonjava.config.WorkerConfig;
import jasonjava.execution.WindowsScriptExecutor;
import jasonjava.handler.RefillTracker;
import jasonjava.handler.TaskHandler;
import jasonjava.polling.TaskMessageParser;
import jasonjava.polling.TaskMessageReceiver;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class JasonJavaApplication {
    private static final Logger LOGGER = Logger.getLogger(JasonJavaApplication.class.getName());

    private JasonJavaApplication() {}

    public static void main(String[] args) {
        Publisher publisher = null;
        try {
            if ("1".equals(System.getenv("JASON_CLOUD_LOGGING"))) {
                CloudLogHandler.install();
            }
            WorkerConfig config = WorkerConfig.windowsDefaults();
            config.scripts().values().forEach(WindowsScriptExecutor::commandFor);
            TaskHandler handler = new TaskHandler(
                    config.scripts(),
                    config.scriptTimeout(),
                    new WindowsScriptExecutor()
            );
            publisher = Publisher.newBuilder(TopicName.of(
                    config.subscription().getProject(), "asphalt_task_results"
            )).build();
            Publisher resultPublisher = publisher;
            ObjectMapper json = new ObjectMapper();
            RefillTracker tracker = new RefillTracker(
                    Path.of(System.getProperty("user.home"), ".jasonjava", "refills"),
                    result -> resultPublisher.publish(PubsubMessage.newBuilder()
                            .setData(ByteString.copyFrom(json.writeValueAsBytes(result)))
                            .build()).get(10, TimeUnit.SECONDS)
            );
            TaskMessageReceiver receiver = new TaskMessageReceiver(new TaskMessageParser(), handler, tracker);
            FlowControlSettings flowControl = FlowControlSettings.newBuilder()
                    .setMaxOutstandingElementCount(1L)
                    .setLimitExceededBehavior(FlowController.LimitExceededBehavior.Block)
                    .build();
            Subscriber subscriber = Subscriber.newBuilder(config.subscription(), receiver)
                    .setFlowControlSettings(flowControl)
                    .setParallelPullCount(1)
                    .build();

            Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(subscriber), "shutdown"));
            subscriber.startAsync().awaitRunning();
            LOGGER.info(() -> "JasonJava is listening on " + config.subscription());
            subscriber.awaitTerminated();
        } catch (Exception exception) {
            LOGGER.log(Level.SEVERE, "JasonJava stopped", exception);
            if (publisher != null) publisher.shutdown();
            System.exit(1);
        } finally {
            if (publisher != null) publisher.shutdown();
        }
    }

    private static void stop(Subscriber subscriber) {
        LOGGER.info("Stopping JasonJava");
        subscriber.stopAsync();
        try {
            subscriber.awaitTerminated(30, TimeUnit.SECONDS);
        } catch (Exception exception) {
            LOGGER.log(Level.WARNING, "Subscriber did not stop cleanly", exception);
        }
    }
}
