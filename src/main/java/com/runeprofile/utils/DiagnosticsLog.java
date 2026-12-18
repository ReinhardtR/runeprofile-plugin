package com.runeprofile.utils;

import lombok.extern.slf4j.Slf4j;
import net.runelite.client.RuneLite;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;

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
import java.util.Arrays;
import java.util.Collection;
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
 * Development-only plain text log of everything the loot and collection log
 * tracking saw and did during a play session. One file per client start, under
 * {@code .runelite/runeprofile/diagnostics/}.
 * <p>
 * Active only in a development client (see {@link DevMode}), never in a released
 * build, so it cannot ship switched on. Every call is a no-op otherwise, so
 * nothing is formatted or queued.
 * <p>
 * Every line carries the wall clock time and the game tick, so lines written by
 * different observers of the same moment can be lined up. See
 * docs/diagnostics.md for the line categories.
 */
@Slf4j
@Singleton
public class DiagnosticsLog {
    private static final String DIRECTORY_NAME = "runeprofile";
    private static final String SUBDIRECTORY_NAME = "diagnostics";

    // A session file is split once it passes this size, and the oldest files are
    // deleted once the directory holds more than MAX_FILES
    private static final long MAX_FILE_BYTES = 25L * 1024 * 1024;
    private static final int MAX_FILES = 30;
    private static final int MAX_QUEUED_LINES = 50_000;
    private static final int FLUSH_SECONDS = 2;
    private static final int SUMMARY_MINUTES = 15;

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static final boolean ENABLED = DevMode.ENABLED;

    @Inject
    private ScheduledExecutorService scheduledExecutorService;

    @Inject
    private ItemManager itemManager;

    private final Queue<String> pending = new ConcurrentLinkedQueue<>();
    private final AtomicInteger pendingCount = new AtomicInteger();
    private final AtomicInteger droppedLines = new AtomicInteger();
    private final Map<String, AtomicInteger> counters = new ConcurrentHashMap<>();

    private final String sessionStamp = LocalDateTime.now().format(FILE_STAMP);
    private int filePart = 1;

    private volatile int tick = -1;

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

    /** The game tick stamped on every following line. */
    public void setTick(int tick) {
        this.tick = tick;
    }

    /**
     * Writes one line. Categories are short and uppercase so the file can be
     * filtered with a plain text search.
     */
    public void write(String category, String message) {
        if (!isEnabled()) {
            return;
        }

        if (pendingCount.get() >= MAX_QUEUED_LINES) {
            droppedLines.incrementAndGet();
            return;
        }

        // One event per line, whatever the text held
        String singleLine = message.indexOf('\n') >= 0 || message.indexOf('\r') >= 0
                ? message.replace("\r", "").replace("\n", "\\n") : message;
        pending.add(LocalDateTime.now().format(TIME) + " t=" + tick + "  " + pad(category) + "  " + singleLine);
        pendingCount.incrementAndGet();
    }

    private static String pad(String category) {
        if (category.length() >= 9) {
            return category;
        }
        char[] padding = new char[9 - category.length()];
        Arrays.fill(padding, ' ');
        return category + new String(padding);
    }

    /**
     * Counts an occurrence without writing a line. The totals appear in the
     * summary lines.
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
        write("SESSION", "start " + LocalDateTime.now().format(DATE_TIME) + " plugin=" + pluginVersion()
                + " java=" + System.getProperty("java.version")
                + " os=" + System.getProperty("os.name"));
    }

    /** An item's name, for log lines. Client thread only. */
    public String itemName(int itemId) {
        try {
            return itemManager.getItemComposition(itemId).getName();
        } catch (Exception e) {
            return "?";
        }
    }

    /** {@code id name xN} for each stack, for log lines. Client thread only. */
    public String describeItems(Collection<ItemStack> items) {
        StringBuilder builder = new StringBuilder();
        for (ItemStack item : items) {
            builder.append(builder.length() > 0 ? ", " : "").append(item.getId()).append(' ')
                    .append(itemName(item.getId())).append(" x").append(item.getQuantity());
        }
        return builder.toString();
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

    private synchronized void flush() {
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
                filePart++;
                file = resolveFile();
                if (file == null) {
                    return;
                }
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
        File directory = new File(new File(RuneLite.RUNELITE_DIR, DIRECTORY_NAME), SUBDIRECTORY_NAME);
        if (!directory.exists() && !directory.mkdirs()) {
            log.debug("Could not create diagnostics directory {}", directory);
            return null;
        }

        String name = "session-" + sessionStamp + (filePart > 1 ? "-part" + filePart : "") + ".txt";
        File file = new File(directory, name);
        if (!file.exists()) {
            prune(directory);
        }
        return file;
    }

    /** Deletes the oldest session files, leaving room for a new one. */
    private void prune(File directory) {
        File[] files = directory.listFiles((dir, name) -> name.startsWith("session-") && name.endsWith(".txt"));
        if (files == null || files.length < MAX_FILES) {
            return;
        }

        // The timestamp in the name sorts chronologically
        Arrays.sort(files);
        for (int i = 0; i <= files.length - MAX_FILES; i++) {
            if (!files[i].delete()) {
                log.debug("Could not delete old diagnostics log {}", files[i]);
            }
        }
    }
}
