package jasonjava;

import com.google.cloud.MonitoredResource;
import com.google.cloud.logging.LogEntry;
import com.google.cloud.logging.LoggingHandler;
import com.google.cloud.logging.LoggingOptions;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

final class CloudLogHandler extends LoggingHandler {
    private static final Logger LOGGER = Logger.getLogger("jasonjava");
    private static final String PROJECT = "jasonapp-xm0830";
    private static final DateTimeFormatter HOUR = DateTimeFormatter
            .ofPattern("uuuu-MM-dd-HH", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    private CloudLogHandler() {
        super("jasonjava", LoggingOptions.newBuilder().setProjectId(PROJECT).build(),
                MonitoredResource.newBuilder("global").addLabel("project_id", PROJECT).build());
    }

    static void install() {
        CloudLogHandler handler = new CloudLogHandler();
        LOGGER.addHandler(handler);
        LOGGER.setUseParentHandlers(false);
        Runtime.getRuntime().addShutdownHook(new Thread(handler::close, "flush-cloud-logs"));
    }

    @Override
    protected LogEntry.Builder logEntryFor(LogRecord record) {
        return super.logEntryFor(record).setLogName("jasonjava-" + HOUR.format(record.getInstant()));
    }
}
