package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.io.InputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.management.RuntimeMXBean;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import javax.management.ListenerNotFoundException;
import javax.management.Notification;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.sun.management.GarbageCollectionNotificationInfo;
import com.sun.management.GcInfo;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.K9HeapAdmissionFixture;

/**
 * Manual matched A/B witness. Run in separate G1 JVMs with -Xms512m -Xmx512m (or 256m for both arms).
 * No game bootstrap, forced collection, fabricated GC event, threshold override, or terrain-speed measurement.
 * This class intentionally has no dependency on the candidate notification adapter, so the sealed old scheduler can run it.
 */
public final class FluvialStageK9GcPressure {
    private static final Gson JSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    private static final RuntimeMXBean VM = ManagementFactory.getRuntimeMXBean();
    private static final long MIB = 1L << 20;
    private static final long LIVE_MARGIN = 8L * MIB;
    private static final long ALLOCATION_RESERVE = 32L * MIB;
    private static final int STREAM_BLOCK = 256 * 1024;
    private static final long SETTLE_MILLIS = 1_000L;
    private static final long STREAM_MILLIS = 3_000L;
    private static final long MAX_RETRY_LATENCY_MILLIS = 2_000L;
    private static final String THREAD_PREFIX = "RTF-K9-GcPressure";
    private static volatile byte[] transientSink;
    private static volatile int checksum;

    private FluvialStageK9GcPressure() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !(args[0].equals("baseline") || args[0].equals("candidate"))) {
            throw new IllegalArgumentException("FluvialStageK9GcPressure <baseline|candidate>; use matched -Xms512m -Xmx512m -XX:+UseG1GC");
        }
        String mode = args[0];
        long required = K9HeapAdmissionFixture.requiredBytes();
        HeapSnapshot initial = heap();
        require(initial.maximumBytes() == 256L * MIB || initial.maximumBytes() == 512L * MIB, "Use a bounded 256m or 512m heap");
        List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
        require(collectors.stream().anyMatch(bean -> bean.getName().contains("G1")), "This witness requires G1");
        require(collectors.stream().allMatch(bean -> bean.getCollectionCount() >= 0), "GC completion counters are unavailable");
        log("protocol", "mode", mode, "protocol", "k9-humongous-pressure-v2-collector-counts", "heap", initial, "requiredBytes", required,
            "liveMarginBytes", LIVE_MARGIN, "allocationReserveBytes", ALLOCATION_RESERVE, "streamBlockBytes", STREAM_BLOCK,
            "streamMillis", STREAM_MILLIS, "settleMillis", SETTLE_MILLIS, "maxRetryLatencyMillis", MAX_RETRY_LATENCY_MILLIS,
            "completionClock", "per-collector completed count and notification id; native GC times are audit-only",
            "collectors", collectors.stream().map(GarbageCollectorMXBean::getName).toList(),
            "schedulerClass", classIdentity(LandmassScheduler.class), "fixtureClass", classIdentity(K9HeapAdmissionFixture.class),
            "preflightClass", classIdentity(FluvialPreparationService.class));

        GcAudit audit = new GcAudit(collectors);
        LandmassScheduler scheduler;
        try {
            scheduler = new LandmassScheduler(THREAD_PREFIX, 1, 1, 1, 1);
        } catch (RuntimeException | Error failure) {
            audit.close();
            throw failure;
        }
        Pressure pressure = null;
        try {
            long payloadBytes = initial.maximumBytes() - required + LIVE_MARGIN;
            HeapSnapshot beforeAllocation = heap();
            require(payloadBytes > 0 && payloadBytes <= Integer.MAX_VALUE - 16L, "Pressure payload is outside the bounded protocol");
            require(beforeAllocation.availableBytes() - payloadBytes >= ALLOCATION_RESERVE,
                "Fresh JVM does not have the reserve for this protocol; do not reduce the real preflight cutoff");
            pressure = new Pressure((int) payloadBytes);
            log("pressure_held", "payloadBytes", payloadBytes, "heap", heap());
            // Drain startup notification delivery while the payload remains strongly reachable in both arms.
            Thread.sleep(SETTLE_MILLIS);
            pressure.requireHeld();
            require(heap().availableBytes() < required, "The retained payload did not create a real admission refusal");

            Pressure held = pressure;
            AtomicInteger attempts = new AtomicInteger();
            AtomicInteger successes = new AtomicInteger();
            AtomicReference<FluvialPreparationRefusedException> firstRefusal = new AtomicReference<>();
            AtomicReference<Throwable> terminalFailure = new AtomicReference<>();
            ConcurrentLinkedQueue<Attempt> history = new ConcurrentLinkedQueue<>();
            CountDownLatch firstFinished = new CountDownLatch(1);
            CountDownLatch terminal = new CountDownLatch(1);
            LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
                int number = attempts.incrementAndGet();
                if (run.cancelled()) throw new CancellationException("pressure witness cancelled");
                if (number == 1) held.requireHeld();
                Map<String, Long> countsAtEntry = completedCounts(collectors);
                HeapSnapshot measured = heap();
                try {
                    K9HeapAdmissionFixture.check(measured.availableBytes());
                    Attempt result = new Attempt(number, measured, countsAtEntry, required, measured.availableBytes() - required, "ADMITTED", uptime());
                    history.add(result);
                    log("attempt", "value", result);
                    require(number != 1, "The first job attempt unexpectedly passed preflight");
                    successes.incrementAndGet();
                    terminal.countDown();
                } catch (FluvialPreparationRefusedException refusal) {
                    Attempt result = new Attempt(number, measured, countsAtEntry, required, measured.availableBytes() - required, refusal.kind().name(), uptime());
                    history.add(result);
                    if (number == 1) firstRefusal.set(refusal);
                    log("attempt", "value", result, "refusal", refusal.toString());
                    throw refusal;
                } finally {
                    if (number == 1) firstFinished.countDown();
                }
            }, failure -> {
                terminalFailure.set(failure);
                log("terminal_failure", "failure", failure.toString(), "sameFirstRefusal", failure == firstRefusal.get(), "heap", heap());
                terminal.countDown();
            });

            require(firstFinished.await(2, TimeUnit.SECONDS), "First attempt did not finish promptly");
            require(firstRefusal.get() != null && firstRefusal.get().kind() == FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY,
                "The first attempt was not the real typed memory refusal");
            waitForParkOrFinish(job);
            long parkedAt = uptime();
            log("first_attempt_parked_or_finished", "state", job.state().name(), "runs", job.runs(), "heap", heap());
            while (uptime() <= parkedAt) Thread.sleep(1);
            Map<String, Long> countsAtRelease = completedCounts(collectors);
            require(!countsAtRelease.isEmpty(), "No completed-collection counters were available before release");
            long releasedAt = uptime();
            pressure.release();
            log("pressure_released", "releasedAtMillis", releasedAt, "parkedAtMillis", parkedAt, "payloadBytes", payloadBytes,
                "countsAtRelease", countsAtRelease, "heap", heap());

            long streamed = allocateUntilCollected(collectors, countsAtRelease, initial.maximumBytes(), required);
            transientSink = null;
            log("allocation_stream_stopped", "allocatedBytes", streamed, "completedCounts", completedCounts(collectors), "heap", heap());
            require(terminal.await(6, TimeUnit.SECONDS), "Scheduler did not reach a terminal outcome");
            require(scheduler.awaitQuiet(2_000), "Scheduler still has a running body");
            awaitAudit(audit, countsAtRelease, required, initial.maximumBytes());
            HeapSnapshot afterGc = heap();
            // An explicit observation outside the scheduled body; it does not requeue or complete the baseline job.
            K9HeapAdmissionFixture.check(afterGc.availableBytes());
            log("post_gc_headroom_check", "heap", afterGc, "requiredBytes", required, "marginBytes", afterGc.availableBytes() - required);

            List<Attempt> seen = List.copyOf(history);
            require(!seen.isEmpty() && seen.getFirst().marginBytes() < 0, "Missing the negative measured first margin");
            require(audit.errors.get() == 0, "The independent GC observer lost a notification");
            List<GcEvent> qualifying = audit.events.stream().filter(event -> event.natural()
                && newerThan(event, countsAtRelease)
                && initial.maximumBytes() - event.heapAfterBytes() >= required).toList();
            require(!qualifying.isEmpty(), "No completed natural GC with enough headroom followed release");

            Long observerToRetryMillis = null;
            Long releaseToRetryMillis = null;
            GcEvent trigger = null;
            if (mode.equals("baseline")) {
                require(attempts.get() == 1 && job.runs() == 1 && successes.get() == 0, "Old scheduler unexpectedly retried");
                require(terminalFailure.get() == firstRefusal.get(), "Old scheduler did not return the same first typed refusal");
            } else {
                require(attempts.get() == 2 && job.runs() == 2 && successes.get() == 1 && terminalFailure.get() == null,
                    "Candidate did not make exactly one successful retry: " + seen);
                Attempt retry = seen.get(1);
                require(retry.marginBytes() >= 0, "Retry passed without real measured headroom");
                trigger = qualifying.stream().filter(event -> retry.completedCounts().getOrDefault(event.collector(), -1L) >= event.id())
                    .min(Comparator.comparingLong(GcEvent::observedSequence))
                    .orElseThrow(() -> new AssertionError("Retry had not observed a qualifying collector completion count"));
                observerToRetryMillis = retry.heap().uptimeMillis() - trigger.notifiedAtMillis();
                releaseToRetryMillis = retry.heap().uptimeMillis() - releasedAt;
                require(releaseToRetryMillis >= 0L, "Retry preceded pressure release");
                require(observerToRetryMillis <= MAX_RETRY_LATENCY_MILLIS,
                    "Observer-to-retry latency exceeded the witness bound: " + observerToRetryMillis);
            }
            require(job.state().name().equals("DONE"), "Job is not terminal");
            log("result", "status", "PASS", "mode", mode, "attempts", seen, "jobRuns", job.runs(), "state", job.state().name(),
                "qualifyingNaturalCollections", qualifying.size(), "trigger", trigger, "countsAtRelease", countsAtRelease,
                "observerToRetryMillis", observerToRetryMillis, "releaseToRetryMillis", releaseToRetryMillis,
                "observerOrdering", "Signed observer lag may be negative when the scheduler listener runs before this independent observer; completion order is proved by collector counts",
                "measurement", "GC-trigger latency and admission only; not terrain throughput");
        } catch (Throwable failure) {
            log("result", "status", "FAIL", "mode", mode, "failure", failure.toString(), "heap", heap());
            throw failure;
        } finally {
            if (pressure != null) pressure.release();
            transientSink = null;
            scheduler.close();
            boolean quiet = scheduler.awaitQuiet(2_000);
            audit.close();
            List<String> left = awaitOwnedThreads();
            log("termination", "mode", mode, "schedulerQuiet", quiet, "ownedThreadsRemaining", left,
                "auditRemovalErrors", audit.removalErrors.get());
            require(quiet && left.isEmpty() && audit.removalErrors.get() == 0, "Witness cleanup did not finish");
        }
    }

    private static long allocateUntilCollected(List<GarbageCollectorMXBean> collectors, Map<String, Long> before, long maximum, long required) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STREAM_MILLIS);
        long limit = maximum * 4;
        long allocated = 0;
        while (allocated < limit && System.nanoTime() < deadline) {
            if (hasNewCollection(collectors, before) && heap().availableBytes() >= required) return allocated;
            byte[] block = new byte[STREAM_BLOCK];
            block[0] = (byte) allocated;
            block[block.length - 1] = (byte) (allocated >>> 20);
            transientSink = block;
            checksum ^= block[0] + block[block.length - 1];
            allocated += block.length;
        }
        require(hasNewCollection(collectors, before) && heap().availableBytes() >= required,
            "Bounded allocation pressure did not produce sufficient natural reclamation");
        return allocated;
    }

    private static void waitForParkOrFinish(LandmassScheduler.Job job) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            String state = job.state().name();
            if (state.equals("WAITING_FOR_GC") || state.equals("DONE")) return;
            Thread.sleep(1);
        }
        throw new AssertionError("First attempt did not park or finish: " + job.state().name());
    }

    private static void awaitAudit(GcAudit audit, Map<String, Long> countsAtRelease, long required, long maximum) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            if (audit.events.stream().anyMatch(event -> event.natural() && newerThan(event, countsAtRelease)
                && maximum - event.heapAfterBytes() >= required)) return;
            Thread.sleep(1);
        }
    }

    private static List<String> awaitOwnedThreads() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        List<String> names;
        do {
            names = Thread.getAllStackTraces().keySet().stream().filter(thread -> thread.isAlive() && thread.getName().startsWith(THREAD_PREFIX))
                .map(Thread::getName).sorted().toList();
            if (names.isEmpty()) return names;
            Thread.sleep(1);
        } while (System.nanoTime() < deadline);
        return names;
    }

    private static Map<String, Long> completedCounts(List<GarbageCollectorMXBean> collectors) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (GarbageCollectorMXBean collector : collectors) {
            try {
                String name = collector.getName();
                long count = collector.getCollectionCount();
                if (name != null && count >= 0L) counts.put(name, count);
            } catch (RuntimeException | LinkageError unavailable) {
                // Missing evidence cannot stand in for a zero count.
            }
        }
        return Map.copyOf(counts);
    }

    private static boolean hasNewCollection(List<GarbageCollectorMXBean> collectors, Map<String, Long> before) {
        for (GarbageCollectorMXBean collector : collectors) {
            try {
                Long previous = before.get(collector.getName());
                if (previous != null && collector.getCollectionCount() > previous) return true;
            } catch (RuntimeException | LinkageError unavailable) {
                // Keep waiting for a supported collector rather than inventing progress.
            }
        }
        return false;
    }

    private static boolean newerThan(GcEvent event, Map<String, Long> before) {
        Long previous = before.get(event.collector());
        return previous != null && event.id() > previous;
    }

    private static HeapSnapshot heap() {
        Runtime runtime = Runtime.getRuntime();
        long maximum = runtime.maxMemory(), total = runtime.totalMemory(), free = runtime.freeMemory();
        return new HeapSnapshot(uptime(), maximum, total, free, maximum - (total - free));
    }

    private static long uptime() {
        return VM.getUptime();
    }

    private static Map<String, String> classIdentity(Class<?> type) throws Exception {
        String name = type.getSimpleName() + ".class";
        try (InputStream input = type.getResourceAsStream(name)) {
            require(input != null, "Missing class bytes for " + type.getName());
            return Map.of("class", type.getName(), "resource", String.valueOf(type.getResource(name)),
                "owner", String.valueOf(type.getProtectionDomain().getCodeSource().getLocation()),
                "sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.readAllBytes())));
        }
    }

    private static synchronized void log(String event, Object... fields) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("event", event);
        value.put("uptimeMillis", uptime());
        for (int i = 0; i < fields.length; i += 2) value.put((String) fields[i], fields[i + 1]);
        System.out.println("K9_GC_PRESSURE " + JSON.toJson(value));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class Pressure {
        private volatile byte[] retained;

        private Pressure(int bytes) {
            this.retained = new byte[bytes];
            this.retained[0] = 17;
            this.retained[bytes - 1] = 31;
        }

        private void requireHeld() {
            byte[] value = this.retained;
            require(value != null && value.length > 0, "Artificial pressure was released before the first refusal");
            checksum ^= value[0] + value[value.length - 1];
        }

        private void release() {
            this.retained = null;
        }
    }

    /** Independent JDK observer, present in both arms; it never calls or supplies events to the scheduler. */
    private static final class GcAudit implements AutoCloseable, NotificationListener {
        private final List<NotificationEmitter> emitters = new ArrayList<>();
        private final Set<String> heapPools = ManagementFactory.getMemoryPoolMXBeans().stream()
            .filter(pool -> pool.getType() == MemoryType.HEAP).map(pool -> pool.getName()).collect(Collectors.toSet());
        private final ConcurrentLinkedQueue<GcEvent> events = new ConcurrentLinkedQueue<>();
        private final AtomicInteger errors = new AtomicInteger();
        private final AtomicInteger removalErrors = new AtomicInteger();
        private final AtomicLong observedSequence = new AtomicLong();
        private volatile boolean closed;

        private GcAudit(List<GarbageCollectorMXBean> collectors) {
            try {
                for (GarbageCollectorMXBean bean : collectors) {
                    if (!(bean instanceof NotificationEmitter emitter)) continue;
                    this.emitters.add(emitter);
                    emitter.addNotificationListener(this,
                        event -> GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(event.getType()), null);
                }
                require(!this.emitters.isEmpty(), "No real GC notification emitter is available");
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        @Override
        public void handleNotification(Notification event, Object handback) {
            if (this.closed) return;
            try {
                GarbageCollectionNotificationInfo notification = GarbageCollectionNotificationInfo.from((CompositeData) event.getUserData());
                GcInfo info = notification.getGcInfo();
                GcEvent observed = new GcEvent(this.observedSequence.incrementAndGet(), info.getId(), notification.getGcName(), notification.getGcCause(), info.getStartTime(),
                    info.getEndTime(), uptime(), heapUsed(info.getMemoryUsageBeforeGc()), heapUsed(info.getMemoryUsageAfterGc()),
                    natural(notification.getGcCause()));
                this.events.add(observed);
                log("gc_completed", "value", observed, "heapAtDelivery", heap());
            } catch (RuntimeException failure) {
                this.errors.incrementAndGet();
                log("gc_observer_error", "failure", failure.toString());
            }
        }

        private long heapUsed(Map<String, MemoryUsage> usage) {
            long used = 0;
            for (String pool : this.heapPools) {
                MemoryUsage value = usage.get(pool);
                if (value != null) used += value.getUsed();
            }
            return used;
        }

        private static boolean natural(String cause) {
            if (cause == null) return false;
            String value = cause.trim().toLowerCase(Locale.ROOT);
            return !value.isEmpty() && !value.equals("no gc") && !value.contains("unknown")
                && !value.contains("system.gc") && !value.contains("diagnostic command")
                && !value.contains("heap inspection") && !value.contains("heap dump")
                && !value.contains("jvmti") && !value.contains("whitebox") && !value.contains("profiler")
                && !value.equals("fullgcalot") && !value.equals("scavengealot");
        }

        @Override
        public void close() {
            this.closed = true;
            for (NotificationEmitter emitter : this.emitters) {
                try {
                    emitter.removeNotificationListener(this);
                } catch (ListenerNotFoundException ignored) {
                } catch (RuntimeException failure) {
                    this.removalErrors.incrementAndGet();
                }
            }
            this.emitters.clear();
        }
    }

    private record HeapSnapshot(long uptimeMillis, long maximumBytes, long totalBytes, long freeBytes, long availableBytes) {}
    private record Attempt(int number, HeapSnapshot heap, Map<String, Long> completedCounts, long requiredBytes, long marginBytes,
        String result, long finishedAtMillis) {}
    private record GcEvent(long observedSequence, long id, String collector, String cause, long startMillis, long endMillis, long notifiedAtMillis,
        long heapBeforeBytes, long heapAfterBytes, boolean natural) {}
}
