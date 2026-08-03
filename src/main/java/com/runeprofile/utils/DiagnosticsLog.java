package com.runeprofile.utils;

import lombok.extern.slf4j.Slf4j;
import net.runelite.client.RuneLite;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Development-only plain text log of what the loot and collection log tracking
 * actually did during a play session, written to
 * {@code .runelite/runeprofile/diagnostics.txt}.
 * <p>
 * Active only in a development client (see {@link DevMode}), never in a released
 * build, so it cannot ship switched on. Every call is a no-op otherwise, so
 * nothing is formatted or queued.
 * <p>
 * Kept deliberately small even when active: one line per loot event rather than
 * per item, counters instead of lines for anything high frequency, a rolled up
 * summary every 30 minutes, and a single 1 MB rotation.
 */
@Slf4j
@Singleton
public class DiagnosticsLog {
    private static final String DIRECTORY_NAME = "runeprofile";
    private static final String FILE_NAME = "diagnostics.txt";
    private static final String ROTATED_FILE_NAME = "diagnostics.prev.txt";

    private static final long MAX_FILE_BYTES = 1024 * 1024;
    private static final int MAX_QUEUED_LINES = 2000;
    private static final int FLUSH_SECONDS = 5;
    private static final int SUMMARY_MINUTES = 30;

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final boolean ENABLED = DevMode.ENABLED;

    @Inject
    private ScheduledExecutorService scheduledExecutorService;

    private final Queue<String> pending = new ConcurrentLinkedQueue<>();
    private final AtomicInteger pendingCount = new AtomicInteger();
    private final AtomicInteger droppedLines = new AtomicInteger();
    private final Map<String, AtomicInteger> counters = new ConcurrentHashMap<>();

    private ScheduledFuture<?> flushFuture;
    private ScheduledFuture<?> summaryFuture;

    public boolean isEnabled() {
        return ENABLED;
    }

    public void startUp() {
        if (!ENABLED) {
            return;
        }

        flushFuture = scheduledExecutorService.scheduleWithFixedDelay(
                this::flush, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS);
        summaryFuture = scheduledExecutorService.scheduleWithFixedDelay(
                () -> summary("periodic"), SUMMARY_MINUTES, SUMMARY_MINUTES, TimeUnit.MINUTES);
    }

    public void shutDown() {
        if (flushFuture != null) {
            flushFuture.cancel(false);
            flushFuture = null;
        }
        if (summaryFuture != null) {
            summaryFuture.cancel(false);
            summaryFuture = null;
        }
        summary("shutdown");
        flush();
    }

    /**
     * Writes one line. Categories are short and uppercase (LOOT, CLOG, DROP,
     * SYNC, WARN) so the file can be filtered with a plain text search.
     */
    public void write(String category, String message) {
        if (!isEnabled()) {
            return;
        }

        if (pendingCount.get() >= MAX_QUEUED_LINES) {
            droppedLines.incrementAndGet();
            return;
        }

        pending.add(LocalDateTime.now().format(TIME) + "  " + category + "  " + message);
        pendingCount.incrementAndGet();
    }

    /**
     * Counts an occurrence without writing a line. Use for anything that would
     * otherwise repeat hundreds of times a session; the totals appear in the
     * summary.
     */
    public void count(String key) {
        if (!isEnabled()) {
            return;
        }
        counters.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
    }

    public void sessionStart() {
        if (!isEnabled()) {
            return;
        }
        write("SESSION", "start " + LocalDateTime.now().format(DATE_TIME) + " plugin=" + pluginVersion());
    }

    /**
     * The jar manifest carries the version for a built plugin; a dev client run
     * from Gradle has no manifest to read and gets it as a system property.
     */
    private static String pluginVersion() {
        String property = System.getProperty("runeprofile.version");
        if (property != null && !property.isEmpty()) {
            return property;
        }

        String manifestVersion = DiagnosticsLog.class.getPackage().getImplementationVersion();
        return manifestVersion != null && !manifestVersion.isEmpty() ? manifestVersion : "unknown";
    }

    /**
     * Appends the running totals. Written periodically as well as on shutdown so
     * a crashed client still leaves an overview behind.
     */
    public void summary(String reason) {
        if (!isEnabled() || counters.isEmpty()) {
            return;
        }

        StringBuilder builder = new StringBuilder("(" + reason + ")");
        for (Map.Entry<String, AtomicInteger> entry : new TreeMap<>(counters).entrySet()) {
            builder.append(' ').append(entry.getKey()).append('=').append(entry.getValue().get());
        }

        int dropped = droppedLines.get();
        if (dropped > 0) {
            builder.append(" lines_dropped=").append(dropped);
        }

        write("SUMMARY", builder.toString());
    }

    private void flush() {
        if (pending.isEmpty()) {
            return;
        }

        List<String> lines = new ArrayList<>();
        String line;
        while ((line = pending.poll()) != null) {
            pendingCount.decrementAndGet();
            lines.add(line);
        }

        try {
            File file = resolveFile();
            if (file == null) {
                return;
            }

            if (file.length() > MAX_FILE_BYTES) {
                rotate(file);
            }

            try (Writer writer = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(file, true), StandardCharsets.UTF_8))) {
                for (String pendingLine : lines) {
                    writer.write(pendingLine);
                    writer.write(System.lineSeparator());
                }
            }
        } catch (Exception e) {
            // Diagnostics must never break the plugin; drop the batch and move on.
            log.debug("Failed writing diagnostics log", e);
        }
    }

    private File resolveFile() {
        File directory = new File(RuneLite.RUNELITE_DIR, DIRECTORY_NAME);
        if (!directory.exists() && !directory.mkdirs()) {
            log.debug("Could not create diagnostics directory {}", directory);
            return null;
        }
        return new File(directory, FILE_NAME);
    }

    private void rotate(File file) {
        File rotated = new File(file.getParentFile(), ROTATED_FILE_NAME);
        if (rotated.exists() && !rotated.delete()) {
            log.debug("Could not delete rotated diagnostics log");
            return;
        }
        if (!file.renameTo(rotated)) {
            log.debug("Could not rotate diagnostics log");
        }
    }
}
