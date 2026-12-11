package jasonjava;

import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageException;
import com.google.cloud.storage.StorageOptions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.ErrorManager;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

final class CloudLogHandler extends Handler {
    private static final Logger LOGGER = Logger.getLogger("jasonjava");
    private static final DateTimeFormatter HOUR = DateTimeFormatter
            .ofPattern("uuuu-MM-dd-HH", Locale.ROOT).withZone(ZoneOffset.UTC);

    private final Path spool;
    private final String bucket;
    private Storage storage;
    private final ScheduledExecutorService uploader = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "upload-hourly-logs");
        thread.setDaemon(true);
        return thread;
    });

    private CloudLogHandler(String bucket) throws IOException {
        this.bucket = bucket;
        spool = Path.of(System.getProperty("user.home"), ".jasonjava", "hourly-logs");
        Files.createDirectories(spool);
        setFormatter(new SimpleFormatter());
    }

    static void install() throws IOException {
        String bucket = System.getenv().getOrDefault("JASON_LOG_STORAGE_BUCKET", "jasonapp_logs");
        if (bucket.isBlank()) return;

        CloudLogHandler handler = new CloudLogHandler(bucket);
        LOGGER.addHandler(handler);
        LOGGER.setUseParentHandlers(false);
        handler.uploader.scheduleWithFixedDelay(handler::flush, 0, 10, TimeUnit.SECONDS);
        Runtime.getRuntime().addShutdownHook(new Thread(handler::close, "stop-hourly-log-uploader"));
    }

    @Override
    public void publish(LogRecord record) {
        if (!isLoggable(record)) return;
        synchronized (this) {
            try {
                Path file = spool.resolve(HOUR.format(Instant.now()) + ".log");
                Files.writeString(file, getFormatter().format(record),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException exception) {
                reportError("Could not save hourly log line", exception, ErrorManager.WRITE_FAILURE);
            }
        }
    }

    @Override
    public void flush() {
        try {
            String hour = HOUR.format(Instant.now());
            var current = spool.resolve(hour + ".log");
            synchronized (this) {
                Files.writeString(current, "", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            try (var files = Files.list(spool)) {
                for (Path path : files.sorted().toList()) {
                    String name = path.getFileName().toString();
                    if (!name.endsWith(".log") || name.compareTo(hour + ".log") >= 0) continue;
                    if (storage == null) {
                        storage = StorageOptions.newBuilder().setProjectId("jasonapp-xm0830").build().getService();
                    }
                    BlobInfo blob = BlobInfo.newBuilder(bucket, "jasonjava-" + name)
                            .setContentType("text/plain; charset=utf-8").build();
                    try {
                        storage.createFrom(blob, path, Storage.BlobWriteOption.doesNotExist());
                    } catch (StorageException exception) {
                        if (exception.getCode() != 412) throw exception;
                    }
                    Files.deleteIfExists(path);
                }
            }
        } catch (IOException | RuntimeException exception) {
            reportError("Could not upload hourly logs", exception, ErrorManager.FLUSH_FAILURE);
        }
    }

    @Override
    public void close() {
        uploader.shutdown();
    }
}
