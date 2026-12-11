package jasonjava;

import com.google.api.core.ApiService;
import com.google.api.gax.batching.FlowControlSettings;
import com.google.api.gax.batching.FlowController;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.cloud.pubsub.v1.Publisher;
import com.google.cloud.pubsub.v1.Subscriber;
import com.google.protobuf.ByteString;
import com.google.pubsub.v1.ProjectSubscriptionName;
import com.google.pubsub.v1.PubsubMessage;
import com.google.pubsub.v1.TopicName;
import jasonjava.config.WorkerConfig;
import jasonjava.execution.WindowsScriptExecutor;
import jasonjava.handler.RefillTracker;
import jasonjava.handler.SequenceRunner;
import jasonjava.handler.TaskHandler;
import jasonjava.polling.TaskMessageParser;
import jasonjava.polling.TaskMessageReceiver;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class JasonJavaApplication {
    private static final Logger LOGGER = Logger.getLogger(JasonJavaApplication.class.getName());

    private JasonJavaApplication() {}

    public static void main(String[] args) {
        Publisher publisher = null;
        try {
            CloudLogHandler.install();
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
            try (SequenceRunner sequences = new SequenceRunner(
                    Path.of(System.getProperty("user.home"), ".jasonjava", "sequences"),
                    handler,
                    result -> resultPublisher.publish(PubsubMessage.newBuilder()
                            .setData(ByteString.copyFrom(json.writeValueAsBytes(result)))
                            .build()).get(10, TimeUnit.SECONDS))) {
                sequences.start();
                listen(config, new TaskMessageReceiver(new TaskMessageParser(), handler, tracker, sequences));
            }
        } catch (Exception exception) {
            LOGGER.log(Level.SEVERE, "JasonJava stopped", exception);
            if (publisher != null) publisher.shutdown();
            System.exit(1);
        } finally {
            if (publisher != null) publisher.shutdown();
        }
    }

    private static void listen(WorkerConfig config, TaskMessageReceiver receiver) throws Exception {
        List<Subscriber> subscribers = List.of(
                subscriberFor(config.subscription(), receiver),
                subscriberFor(config.windowsOperationsSubscription(), receiver)
        );
        CompletableFuture<Void> stopped = new CompletableFuture<>();
        ApiService.Listener listener = new ApiService.Listener() {
            @Override
            public void failed(ApiService.State from, Throwable failure) {
                stopped.completeExceptionally(failure);
            }

            @Override
            public void terminated(ApiService.State from) {
                stopped.complete(null);
            }
        };
        subscribers.forEach(subscriber -> subscriber.addListener(listener, Runnable::run));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(subscribers), "shutdown"));
        try {
            subscribers.forEach(Subscriber::startAsync);
            subscribers.forEach(Subscriber::awaitRunning);
            LOGGER.info(() -> "JasonJava is listening on " + config.subscription()
                    + " and " + config.windowsOperationsSubscription());
            stopped.get();
        } finally {
            subscribers.forEach(Subscriber::stopAsync);
        }
    }

    private static Subscriber subscriberFor(ProjectSubscriptionName subscription, TaskMessageReceiver receiver) {
        FlowControlSettings flowControl = FlowControlSettings.newBuilder()
                .setMaxOutstandingElementCount(1L)
                .setLimitExceededBehavior(FlowController.LimitExceededBehavior.Block)
                .build();
        return Subscriber.newBuilder(subscription, receiver)
                .setFlowControlSettings(flowControl)
                .setParallelPullCount(1)
                .build();
    }

    private static void stop(List<Subscriber> subscribers) {
        LOGGER.info("Stopping JasonJava");
        subscribers.forEach(Subscriber::stopAsync);
        for (Subscriber subscriber : subscribers) {
            try {
                subscriber.awaitTerminated(30, TimeUnit.SECONDS);
            } catch (Exception exception) {
                LOGGER.log(Level.WARNING, "Subscriber did not stop cleanly", exception);
            }
        }
    }
}
