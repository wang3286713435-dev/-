package com.zhuoyu.delivery.visualization.bimlw.preview;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * In-memory live progress tracker for local BIM lightweighting stages and COS uploads.
 * Supplements durable DB stage transitions with fine-grained percentage and sub-stage detail.
 */
@Component
public class BimLwLiveProgressTracker {

    private static final int MAX_ENTRIES = 256;
    private static final Duration ENTRY_TTL = Duration.ofMinutes(45);
    private static final ThreadLocal<BoundJob> CURRENT_JOB = new ThreadLocal<>();

    private final Clock clock;
    private final ConcurrentHashMap<Long, Entry> jobEntries = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Entry> publicationEntries = new ConcurrentHashMap<>();

    @Autowired
    public BimLwLiveProgressTracker() {
        this(Clock.systemUTC());
    }

    public BimLwLiveProgressTracker(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    public static Scope bindCurrentJob(long jobId, BimLwLiveProgressTracker tracker) {
        if (tracker == null || jobId <= 0L) {
            return () -> {};
        }
        BoundJob previous = CURRENT_JOB.get();
        CURRENT_JOB.set(new BoundJob(jobId, tracker));
        return () -> {
            if (previous == null) {
                CURRENT_JOB.remove();
            } else {
                CURRENT_JOB.set(previous);
            }
        };
    }

    public static void reportCurrentJobMaterializing(long downloadedBytes, long totalBytes) {
        BoundJob bound = CURRENT_JOB.get();
        if (bound == null || totalBytes <= 0L) {
            return;
        }
        long clamped = Math.max(0L, Math.min(totalBytes, downloadedBytes));
        int pct = 6 + (int) Math.round((clamped * 8.0) / totalBytes);
        String detail = String.format(
            "正在从 NAS 拉取源模型（%.1f / %.1f MB）…",
            clamped / (1024.0 * 1024.0),
            totalBytes / (1024.0 * 1024.0)
        );
        bound.tracker().recordJobFixed(bound.jobId(), "MATERIALIZING", pct, detail);
    }

    public static void reportCurrentJobTimedStage(
        String phase,
        int startPercent,
        int maxPercent,
        long expectedSeconds,
        String stageLabel
    ) {
        BoundJob bound = CURRENT_JOB.get();
        if (bound == null) {
            return;
        }
        bound.tracker().recordJobTimedStage(bound.jobId(), phase, startPercent, maxPercent, expectedSeconds, stageLabel);
    }

    public static void reportCurrentJobFixed(String phase, int percent, String message) {
        BoundJob bound = CURRENT_JOB.get();
        if (bound == null) {
            return;
        }
        bound.tracker().recordJobFixed(bound.jobId(), phase, percent, message);
    }

    public void recordJobFixed(long jobId, String phase, int percent, String message) {
        if (jobId <= 0L) {
            return;
        }
        Instant now = clock.instant();
        int clamped = clampPercent(percent);
        pruneIfNeeded(jobEntries, now);
        jobEntries.put(jobId, new Entry(phase, clamped, clamped, 0L, message, now, now));
    }

    public void recordJobTimedStage(
        long jobId,
        String phase,
        int startPercent,
        int maxPercent,
        long expectedSeconds,
        String stageLabel
    ) {
        if (jobId <= 0L) {
            return;
        }
        Instant now = clock.instant();
        int start = clampPercent(startPercent);
        int max = Math.max(start, clampPercent(maxPercent));
        pruneIfNeeded(jobEntries, now);
        jobEntries.put(jobId, new Entry(phase, start, max, Math.max(1L, expectedSeconds), stageLabel, now, now));
    }

    public Optional<Snapshot> getJobProgress(Long jobId) {
        if (jobId == null || jobId <= 0L) {
            return Optional.empty();
        }
        Entry entry = jobEntries.get(jobId);
        if (entry == null) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (Duration.between(entry.updatedAt(), now).compareTo(ENTRY_TTL) > 0) {
            jobEntries.remove(jobId, entry);
            return Optional.empty();
        }
        return Optional.of(evaluate(entry, now));
    }

    public void clearJob(Long jobId) {
        if (jobId != null) {
            jobEntries.remove(jobId);
        }
    }

    public void recordPublicationProgress(String publicationHandle, String phase, int percent, String message) {
        if (publicationHandle == null || publicationHandle.isBlank()) {
            return;
        }
        Instant now = clock.instant();
        int clamped = clampPercent(percent);
        pruneIfNeeded(publicationEntries, now);
        publicationEntries.put(publicationHandle, new Entry(phase, clamped, clamped, 0L, message, now, now));
    }

    public Optional<Snapshot> getPublicationProgress(String publicationHandle) {
        if (publicationHandle == null || publicationHandle.isBlank()) {
            return Optional.empty();
        }
        Entry entry = publicationEntries.get(publicationHandle);
        if (entry == null) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (Duration.between(entry.updatedAt(), now).compareTo(ENTRY_TTL) > 0) {
            publicationEntries.remove(publicationHandle, entry);
            return Optional.empty();
        }
        return Optional.of(evaluate(entry, now));
    }

    public void clearPublication(String publicationHandle) {
        if (publicationHandle != null) {
            publicationEntries.remove(publicationHandle);
        }
    }

    private Snapshot evaluate(Entry entry, Instant now) {
        if (entry.expectedSeconds() <= 0L || entry.maxPercent() <= entry.startPercent()) {
            return new Snapshot(entry.phase(), entry.startPercent(), entry.label(), entry.updatedAt());
        }
        long elapsedSeconds = Math.max(0L, Duration.between(entry.startedAt(), now).getSeconds());
        // Smooth asymptotic curve that approaches maxPercent - 1 without falsely reaching next stage early.
        double ratio = elapsedSeconds / (double) (elapsedSeconds + entry.expectedSeconds());
        int span = Math.max(0, entry.maxPercent() - entry.startPercent() - 1);
        int pct = Math.min(entry.maxPercent() - 1, entry.startPercent() + (int) Math.floor(span * ratio));
        String detail = elapsedSeconds >= 2L
            ? entry.label() + "（已耗时 " + formatElapsed(elapsedSeconds) + "）…"
            : entry.label() + "…";
        return new Snapshot(entry.phase(), pct, detail, now);
    }

    private static String formatElapsed(long seconds) {
        if (seconds < 60L) {
            return seconds + " 秒";
        }
        long minutes = seconds / 60L;
        long remain = seconds % 60L;
        return remain == 0L ? minutes + " 分" : minutes + " 分 " + remain + " 秒";
    }

    private static int clampPercent(int value) {
        return Math.max(0, Math.min(100, value));
    }

    private static <K> void pruneIfNeeded(ConcurrentHashMap<K, Entry> map, Instant now) {
        if (map.size() < MAX_ENTRIES) {
            return;
        }
        Iterator<Map.Entry<K, Entry>> iterator = map.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<K, Entry> item = iterator.next();
            if (Duration.between(item.getValue().updatedAt(), now).compareTo(ENTRY_TTL) > 0) {
                iterator.remove();
            }
        }
    }

    private record BoundJob(long jobId, BimLwLiveProgressTracker tracker) {
    }

    private record Entry(
        String phase,
        int startPercent,
        int maxPercent,
        long expectedSeconds,
        String label,
        Instant startedAt,
        Instant updatedAt
    ) {
    }

    public record Snapshot(
        String phase,
        int percent,
        String message,
        Instant updatedAt
    ) {
    }
}
