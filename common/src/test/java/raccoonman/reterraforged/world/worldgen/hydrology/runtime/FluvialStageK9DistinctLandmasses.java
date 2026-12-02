package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.management.MBeanServer;
import javax.management.ObjectName;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;

/** Manual 8 GiB, serial scheduled-preparation/live-set probe. Never a game resident-cache acceptance test. */
public final class FluvialStageK9DistinctLandmasses {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final String CSV_HASH = "4a4b494ccec0453eecd15ae78b25eab75291cffedb9364c67187fca20aae4e8b";
    private static final String OWNER_HASH = "2a5fe3a820d61702724ca81d0b15b7b67155315bc6f38fe63971ed3fd4c75556";
    private static final String HEADER = "preset,seed,quality,outcome,ready_islands,manifest_key,domain_ids,stored_form_hashes,input_content_hashes,lattice_geometry,owned_boxes,river_map_counts,land_nodes,excluded_nodes,owned_nodes,growth_steps,units_per_normalized,sea_level_blocks,border_x,border_z,required_mib,available_mib,recommended_quality,detail,retained_store_bytes";
    private static final Set<String> COLUMNS = Set.of(HEADER.split(","));
    private static final Pattern HISTOGRAM_TOTAL = Pattern.compile("(?m)^Total\\s+(\\d+)\\s+(\\d+)\\s*$");
    private static final int POLL_MILLIS = 25;

    private FluvialStageK9DistinctLandmasses() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Usage: FluvialStageK9DistinctLandmasses <sealed-manifest.json> <fresh-output-root>; launch with -Xmx8g");
        require(Runtime.getRuntime().maxMemory() == 8L << 30, "Exactly 8 GiB JVM heap is required");
        LandmassScheduler.State.valueOf("WAITING_FOR_GC"); // Refuse an old scheduler that lacks the actual retry path.
        byte[] manifestBytes = Files.readAllBytes(Path.of(args[0]));
        JsonObject manifest = JsonParser.parseString(new String(manifestBytes, StandardCharsets.UTF_8)).getAsJsonObject();
        require(manifest.get("schema").getAsInt() == 1, "Unsupported manifest schema");
        Path csv = Path.of(manifest.get("sourceCsv").getAsString()).toRealPath();
        require(manifest.get("sourceCsvSha256").getAsString().equalsIgnoreCase(CSV_HASH) && sha(Files.readAllBytes(csv)).equals(CSV_HASH), "Source census seal differs");
        Path ownerFile = Path.of(manifest.get("ownerPreset").getAsString()).toRealPath();
        byte[] ownerBytes = Files.readAllBytes(ownerFile);
        require(manifest.get("ownerPresetSha256").getAsString().equalsIgnoreCase(OWNER_HASH) && sha(ownerBytes).equals(OWNER_HASH), "Owner preset seal differs");
        List<Case> cases = cases(manifest.getAsJsonArray("cases"));
        Path requested = Path.of(args[1]).toAbsolutePath().normalize();
        require(requested.getParent() != null, "Use a fresh task-owned directory, not a drive root");
        Path root = Files.createDirectory(requested.getParent().toRealPath().resolve(requested.getFileName()));
        Files.createDirectory(root.resolve("stores"));
        var totals = new Totals();
        MBeanServer mbeans = ManagementFactory.getPlatformMBeanServer();
        ObjectName diagnostic = new ObjectName("com.sun.management:type=DiagnosticCommand");
        require(mbeans.isRegistered(diagnostic), "Local HotSpot diagnostic MBean unavailable");
        var scheduler = new LandmassScheduler("RTF-K9-Scheduler", 1, 16, 16, 16);
        try (var trace = new Trace(root, totals)) {
            try {
                JsonObject meta = new JsonObject(); meta.addProperty("manifestSha256", sha(manifestBytes)); meta.addProperty("sourceCsv", csv.toString()); meta.addProperty("sourceCsvSha256", CSV_HASH);
                meta.addProperty("ownerPreset", ownerFile.toString()); meta.addProperty("ownerPresetSha256", OWNER_HASH); meta.addProperty("pid", ProcessHandle.current().pid());
                meta.addProperty("maxHeapBytes", Runtime.getRuntime().maxMemory()); meta.addProperty("javaVersion", System.getProperty("java.version")); meta.addProperty("workers", 16); meta.addProperty("samplePeriodMillis", POLL_MILLIS);
                meta.add("schedulerClass", classOrigin(LandmassScheduler.class)); meta.add("preparationClass", classOrigin(FluvialPreparationService.class)); meta.add("cases", manifest.getAsJsonArray("cases"));
                meta.addProperty("scope", "Twenty distinct census fixtures, one JVM, one persistent scheduler, fresh request/context/service/store per attempt. Results are not retained in a game/world resident cache.");
                meta.addProperty("measurement", "Case peak is simultaneous total MXBean used heap sampled every25ms and at phase boundaries from case start through terminal scheduler state, including retry waits; it may miss short peaks and is not allocated bytes. Full GC is requested only afterward. Live bytes come from the post-Full-GC histogram Total row, confirmed by an old-collector increment; immediate MXBean used heap is also recorded and includes diagnostic allocations.");
                meta.addProperty("limitations", "No performance or natural-uncollected-sequence claim. Explicit collection after each terminal case affects later cases. Stores remain on disk for parent cleanup; only scalar summaries/pins are retained. Waiting/retry policy belongs to the scheduler; no local budget override, substitute fixture or manual retry.");
                write(root.resolve("metadata.json"), meta);
                TestContexts.bootstrapMinecraft();
                Preset owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(new String(ownerBytes, StandardCharsets.UTF_8))).getOrThrow();
                Set<String> readyDomains = new HashSet<>();
                for (Case fixture : cases) {
                    totals.submittedCases.incrementAndGet();
                    State state = new State(fixture);
                    JsonObject outcome;
                    long peakBytes, samples;
                    trace.snapshot(state, "case-start");
                    try (var meter = new PeakSampler(trace, state)) {
                        meter.start();
                        outcome = scheduled(scheduler, owner, root, state, trace);
                        state.phase = "SCHEDULER_TERMINAL";
                        trace.snapshot(state, "scheduler-terminal");
                        meter.finish(); peakBytes = meter.peak.get(); samples = meter.samples.get();
                    }
                    state.measurePeak = false;
                    // scheduled() has returned: no service/result/request/job stack locals are kept across collection.
                    require(scheduler.running() == 0 && scheduler.queued() == 0, "No collection is allowed while work/retry is pending");
                    outcome.addProperty("sampledPeakUsedHeapBytes", peakBytes); outcome.addProperty("heapSamples", samples);
                    if (outcome.get("status").getAsString().equals("READY")) {
                        require(readyDomains.add(outcome.getAsJsonObject("actual").get("domain_ids").getAsString()), "Repeated successful domain ID");
                        totals.readyCases.incrementAndGet();
                    } else totals.refusedCases.incrementAndGet();
                    state.phase = "POST_TERMINAL_FULL_GC";
                    JsonObject live = fullGc(trace, state, scheduler, mbeans, diagnostic);
                    if (live.get("fullGcVerified").getAsBoolean()) totals.verifiedCollections.incrementAndGet();
                    outcome.add("postFullGc", live); outcome.add("counts", totals.json());
                    trace.event(state, "case-result", outcome); write(root.resolve(String.format(Locale.ROOT, "case-%02d.json", fixture.index())), outcome);
                    require(live.get("fullGcVerified").getAsBoolean(), "Post-collection live bytes are unverified; no live-set acceptance");
                    System.out.printf(Locale.ROOT, "K9_CASE index=%d key=%s status=%s attempts=%d refusals=%d peak=%d live=%s%n", fixture.index(), fixture.key(), outcome.get("status").getAsString(), state.attempts.get(), state.refusals.get(), peakBytes, live.get("postFullGcLiveBytes"));
                    System.out.flush();
                }
                require(totals.attemptedCases.get() == 20 && totals.readyCases.get() + totals.refusedCases.get() == 20 && totals.verifiedCollections.get() == 20, "Incomplete twenty-case execution");
                JsonObject summary = totals.json(); summary.addProperty("status", totals.refusedCases.get() == 0 ? "complete-all-ready-and-pinned" : "complete-with-typed-refusals");
                summary.addProperty("declaredDistinctDomainIds", 20); summary.addProperty("verifiedReadyDistinctDomainIds", readyDomains.size()); summary.addProperty("allTwentyReadyAndPinned", totals.readyCases.get() == 20);
                summary.addProperty("residentCacheAcceptance", false); summary.addProperty("performanceAcceptance", false); write(root.resolve("summary.json"), summary);
            } catch (Exception | Error failure) {
                JsonObject partial = totals.json(); partial.addProperty("status", "failed-incomplete"); partial.addProperty("failure", failure.toString());
                try { trace.event(null, "unexpected-failure", partial); write(root.resolve("failure.json"), partial); }
                catch (Exception reporting) { failure.addSuppressed(reporting); }
                throw failure;
            } finally {
                scheduler.close();
                require(scheduler.awaitQuiet(60_000), "Probe scheduler did not become quiet on close");
            }
        }
    }

    private static JsonObject scheduled(LandmassScheduler scheduler, Preset owner, Path root, State state, Trace trace) throws Exception {
        CompletableFuture<JsonObject> terminal = new CompletableFuture<>();
        LandmassScheduler.Job job = scheduler.submit(LandmassPriority.BLOCKING, run -> {
            int attempt = state.attempts.incrementAndGet(); trace.totals.attempts.incrementAndGet(); if (attempt == 1) trace.totals.attemptedCases.incrementAndGet();
            state.phase = "ATTEMPT_START"; trace.snapshot(state, "attempt-start");
            try {
                JsonObject ready = prepare(owner, root, state, run, attempt, trace);
                state.phase = "ATTEMPT_READY"; trace.event(state, "attempt-ready", ready);
                terminal.complete(ready); // Only scalar JSON escapes the preparation helper.
            } catch (Exception | Error failure) {
                FluvialPreparationRefusedException refusal = typed(failure);
                if (refusal != null) { state.refusals.incrementAndGet(); trace.totals.refusedAttempts.incrementAndGet(); state.phase = "ATTEMPT_REFUSED"; trace.event(state, "attempt-refused", refusal(refusal, failure)); }
                else { state.phase = "ATTEMPT_ERROR"; JsonObject error = new JsonObject(); error.addProperty("failure", failure.toString()); trace.event(state, "attempt-error", error); }
                throw failure; // The scheduler, not this probe, decides whether/when to retry.
            }
        }, failure -> {
            try {
                FluvialPreparationRefusedException refusal = typed(failure);
                if (refusal == null) terminal.completeExceptionally(failure);
                else { JsonObject result = refusal(refusal, failure); result.addProperty("status", "REFUSED"); result.addProperty("matchesExpectedOutcome", false); terminal.complete(result); }
            } catch (Throwable reporting) { reporting.addSuppressed(failure); terminal.completeExceptionally(reporting); }
        });
        state.job = job;
        try {
            JsonObject result;
            try { result = terminal.get(); }
            catch (ExecutionException failed) { if (failed.getCause() instanceof Exception e) throw e; if (failed.getCause() instanceof Error e) throw e; throw failed; }
            require(scheduler.awaitQuiet(60_000) && job.state() == LandmassScheduler.State.DONE && scheduler.running() == 0 && scheduler.queued() == 0, "A terminal job with no pending retry is required before Full GC");
            require(job.runs() == state.attempts.get(), "Scheduler/body attempt counts disagree");
            result.addProperty("attempts", state.attempts.get()); result.addProperty("refusedAttempts", state.refusals.get()); result.addProperty("schedulerRuns", job.runs()); result.addProperty("terminalSchedulerState", job.state().name());
            result.addProperty("caseIndex", state.fixture.index()); result.addProperty("sourceKey", state.fixture.key()); result.add("expected", state.fixture.pins()); return result;
        } finally { state.job = null; }
    }

    private static JsonObject prepare(Preset owner, Path root, State state, LandmassScheduler.Run run, int attempt, Trace trace) throws Exception {
        require(run.workers() == 16, "BLOCKING job must receive16 workers");
        Case fixture = state.fixture;
        Path directory = Files.createDirectories(root.resolve("stores").resolve(String.format(Locale.ROOT, "case-%02d", fixture.index())));
        Path store = Files.createDirectory(directory.resolve(String.format(Locale.ROOT, "attempt-%02d", attempt)));
        Preset preset = fixture.preset().equals("default") ? Presets.makeRTFDefault() : owner.copy();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC; preset.fluvialErosion().quality = FluvialQuality.valueOf(fixture.quality());
        require(preset.fluvialErosion().effectiveMaximumComputedIslands(preset.world().continent.continentType) == 1, "The sealed one-island fixture changed");
        var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), fixture.seed());
        var service = new FluvialPreparationService(store, run.workers());
        FluvialPreparationResult ready = service.prepare(request, run::cancelled, event -> {
            String phase = event.stage().name();
            if (!phase.equals(state.phase)) { state.phase = phase; state.endedPhase = null; trace.snapshot(state, "phase-start"); }
            if (event.stageProgress() == 1.0 && !phase.equals(state.endedPhase)) { state.endedPhase = phase; trace.snapshot(state, "phase-end"); }
            run.progress(phase, event.stageProgress());
        });
        require(!service.isRunning(), "Preparation service has not joined its work");
        Map<String, String> actual = readyRow(fixture, ready, store);
        for (String field : COLUMNS) require(actual.get(field).equals(fixture.pins().get(field).getAsString()), "Pin mismatch " + fixture.key() + "/" + field + ": expected " + fixture.pins().get(field) + ", actual " + actual.get(field));
        JsonObject result = new JsonObject(); result.addProperty("status", "READY"); result.addProperty("matchesExpectedOutcome", true); result.addProperty("storeRoot", store.toString()); result.add("actual", JSON.toJsonTree(actual)); return result;
    }

    private static Map<String, String> readyRow(Case fixture, FluvialPreparationResult ready, Path store) throws IOException {
        require(ready.worldSeed() == fixture.seed() && ready.islands().size() == 1 && ready.manifest().islandCount() == 1, "READY request/report/manifest disagree");
        var r = ready.islands().getFirst(); var e = ready.manifest().island(0); var l = r.lattice();
        require(e.domainId().equals(r.domainId()) && e.storedFormHash().equals(r.storedFormHash()) && e.originX() == l.originX() && e.originZ() == l.originZ() && e.spacing() == l.spacing() && e.width() == l.width() && e.height() == l.height() && e.enclosed() == l.enclosed(), "READY entry/report geometry differs");
        var values = new LinkedHashMap<String, String>(); for (String field : HEADER.split(",")) values.put(field, "");
        values.put("preset", fixture.preset()); values.put("seed", Integer.toString(fixture.seed())); values.put("quality", fixture.quality()); values.put("outcome", "READY"); values.put("ready_islands", "1");
        values.put("manifest_key", ready.manifestKey().fingerprint().value()); values.put("domain_ids", r.domainId()); values.put("stored_form_hashes", r.storedFormHash().value()); values.put("input_content_hashes", r.inputContentHash().value());
        values.put("lattice_geometry", l.originX() + ":" + l.originZ() + ":" + l.spacing() + ":" + l.width() + ":" + l.height() + ":" + l.enclosed());
        values.put("owned_boxes", e.ownedMinX() + ":" + e.ownedMinZ() + ":" + e.ownedMaxX() + ":" + e.ownedMaxZ()); values.put("river_map_counts", Integer.toString(e.riverContinents().length));
        values.put("land_nodes", Integer.toString(r.landNodes())); values.put("excluded_nodes", Integer.toString(r.excludedNodes())); values.put("owned_nodes", Integer.toString(r.ownedNodes())); values.put("growth_steps", Integer.toString(r.growthSteps()));
        values.put("units_per_normalized", Integer.toString(r.unitsPerNormalized())); values.put("sea_level_blocks", Double.toString(r.seaLevel()));
        values.put("detail", ready.skippedCandidates().stream().map(skip -> skip.reason() + "@" + skip.x() + ':' + skip.z()).collect(Collectors.joining(";")));
        long bytes = 0; try (var walk = Files.walk(store)) { var iterator = walk.iterator(); while (iterator.hasNext()) { Path path = iterator.next(); if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) bytes = Math.addExact(bytes, Files.size(path)); } }
        require(bytes > 0, "READY store is empty"); values.put("retained_store_bytes", Long.toString(bytes)); return values;
    }

    private static FluvialPreparationRefusedException typed(Throwable failure) {
        var refusal = FluvialPreparationRefusedException.find(failure);
        if (refusal == null) return null;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) if (cause.getSuppressed().length != 0) return null;
        return refusal;
    }
    private static JsonObject refusal(FluvialPreparationRefusedException refusal, Throwable failure) {
        var json = new JsonObject(); json.addProperty("kind", refusal.kind().name()); json.addProperty("scope", refusal.scope().name()); json.addProperty("failure", failure.toString());
        json.add("memory", JSON.toJsonTree(refusal.memory())); json.add("border", JSON.toJsonTree(refusal.border())); return json;
    }

    private static JsonObject fullGc(Trace trace, State state, LandmassScheduler scheduler, MBeanServer server, ObjectName bean) throws Exception {
        require(state.job == null && scheduler.running() == 0 && scheduler.queued() == 0, "Full GC prohibited with a pending job/retry");
        JsonObject before = trace.snapshot(state, "before-full-gc");
        String stdout = (String) server.invoke(bean, "gcClassHistogram", new Object[] {new String[] {"-parallel=1"}}, new String[] {String[].class.getName()});
        JsonObject after = trace.snapshot(state, "after-full-gc-before-histogram-write");
        Path file = trace.root.resolve(String.format(Locale.ROOT, "histogram-case-%02d-live.txt", state.fixture.index()));
        Files.writeString(file, stdout, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        var match = HISTOGRAM_TOTAL.matcher(stdout); require(match.find(), "Missing histogram Total row");
        long objects = Long.parseLong(match.group(1)), bytes = Long.parseLong(match.group(2)); require(!match.find(), "Duplicate histogram Total row");
        long oldBefore = oldCount(before), oldAfter = oldCount(after); boolean verified = oldBefore >= 0 && oldAfter > oldBefore;
        var json = new JsonObject(); json.addProperty("fullGcVerified", verified); json.addProperty("oldGcBefore", oldBefore); json.addProperty("oldGcAfter", oldAfter);
        json.addProperty("histogramObjects", objects); json.addProperty("histogramTotalBytes", bytes); json.addProperty("postFullGcLiveBytes", verified ? bytes : null);
        json.addProperty("mxUsedAfterBytes", after.get("mxUsedBytes").getAsLong()); json.addProperty("histogramFile", file.toString()); json.addProperty("histogramSha256", sha(stdout.getBytes(StandardCharsets.UTF_8)));
        trace.event(state, "full-gc-result", json); return json;
    }
    private static long oldCount(JsonObject row) { return row.get("oldGcCount").isJsonNull() ? -1 : row.get("oldGcCount").getAsLong(); }

    private static List<Case> cases(JsonArray input) {
        require(input.size() == 20, "Exactly20 source rows are required"); var result = new ArrayList<Case>(); Set<String> domains = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            JsonObject row = input.get(i).getAsJsonObject(); require(row.keySet().equals(COLUMNS), "Manifest row must contain exactly the25 census columns");
            for (String key : COLUMNS) require(row.get(key).isJsonPrimitive() && row.get(key).getAsJsonPrimitive().isString(), "CSV field must remain a string: " + key);
            String preset = i < 10 ? "default" : "owner", quality = i % 10 < 5 ? "DRAFT" : "FAST"; int seed = i % 10;
            require(row.get("preset").getAsString().equals(preset) && row.get("quality").getAsString().equals(quality) && row.get("seed").getAsString().equals(Integer.toString(seed)), "Wrong predeclared case order");
            require(row.get("outcome").getAsString().equals("READY") && row.get("ready_islands").getAsString().equals("1"), "Sealed cases must be one-island READY rows");
            String domain = row.get("domain_ids").getAsString(); require(domain.matches("[0-9a-f]{32}") && domains.add(domain), "Twenty unique source domain IDs required");
            result.add(new Case(i + 1, preset, seed, quality, row.deepCopy()));
        }
        return List.copyOf(result);
    }
    private record Case(int index, String preset, int seed, String quality, JsonObject pins) { String key() { return preset + '/' + seed + '/' + quality; } }
    private static final class State {
        final Case fixture; final AtomicInteger attempts = new AtomicInteger(), refusals = new AtomicInteger(); final AtomicLong observedPeak = new AtomicLong();
        volatile String phase = "CASE_START", endedPhase; volatile boolean measurePeak = true; volatile LandmassScheduler.Job job;
        State(Case fixture) { this.fixture = fixture; }
    }
    private static final class Totals {
        final AtomicInteger submittedCases = new AtomicInteger(), attemptedCases = new AtomicInteger(), attempts = new AtomicInteger(), refusedAttempts = new AtomicInteger(), readyCases = new AtomicInteger(), refusedCases = new AtomicInteger(), verifiedCollections = new AtomicInteger();
        JsonObject json() { var j = new JsonObject(); j.addProperty("submittedCases", submittedCases.get()); j.addProperty("attemptedCases", attemptedCases.get()); j.addProperty("attempts", attempts.get()); j.addProperty("refusedAttempts", refusedAttempts.get()); j.addProperty("readyCases", readyCases.get()); j.addProperty("terminalRefusedCases", refusedCases.get()); j.addProperty("verifiedFullGcCases", verifiedCollections.get()); return j; }
    }
    private static final class PeakSampler implements AutoCloseable {
        final AtomicLong peak, samples = new AtomicLong(); final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Trace trace; final State state; final Thread thread; boolean finished;
        PeakSampler(Trace trace, State state) { this.trace = trace; this.state = state; peak = state.observedPeak; thread = new Thread(() -> { try { while (true) { sample(); Thread.sleep(POLL_MILLIS); } } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); } catch (Throwable failed) { failure.set(failed); } }, "RTF-K9-Peak-" + state.fixture.index()); }
        void start() { thread.setDaemon(true); thread.setPriority(Thread.NORM_PRIORITY - 1); thread.start(); }
        void sample() { MemoryUsage heap = trace.heap.getHeapMemoryUsage(); peak.accumulateAndGet(heap.getUsed(), Math::max); samples.incrementAndGet(); trace.heapSample(state, heap); }
        void finish() throws InterruptedException { if (finished) return; thread.interrupt(); thread.join(); finished = true; sample(); if (failure.get() != null) throw new IllegalStateException("Heap sampling failed", failure.get()); }
        @Override public void close() throws InterruptedException { finish(); }
    }
    private static final class Trace implements AutoCloseable {
        final Path root; final Totals totals; final BufferedWriter events, samples; final MemoryMXBean heap = ManagementFactory.getMemoryMXBean(); final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans(); long sequence;
        Trace(Path root, Totals totals) throws IOException { this.root = root; this.totals = totals; events = Files.newBufferedWriter(root.resolve("observations.jsonl"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE); samples = Files.newBufferedWriter(root.resolve("heap-samples.csv"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE); samples.write("caseIndex,attempt,phase,schedulerState,utcMillis,monotonicNanos,usedBytes,committedBytes,maxBytes\n"); samples.flush(); }
        synchronized void event(State state, String label, JsonObject detail) {
            JsonObject row = new JsonObject(); row.addProperty("seq", ++sequence); row.addProperty("utc", Instant.now().toString()); row.addProperty("monotonicNanos", System.nanoTime()); row.addProperty("event", label);
            if (state != null) { row.addProperty("caseIndex", state.fixture.index()); row.addProperty("sourceKey", state.fixture.key()); row.addProperty("phase", state.phase); row.addProperty("attempts", state.attempts.get()); row.addProperty("refusedAttempts", state.refusals.get()); }
            row.add("counts", totals.json()); row.add("detail", detail); try { events.write(JSON.toJson(row)); events.newLine(); events.flush(); } catch (IOException failed) { throw new java.io.UncheckedIOException(failed); }
        }
        JsonObject snapshot(State state, String label) {
            MemoryUsage usage = heap.getHeapMemoryUsage(); if (state.measurePeak) state.observedPeak.accumulateAndGet(usage.getUsed(), Math::max);
            JsonObject row = new JsonObject(); row.addProperty("mxUsedBytes", usage.getUsed()); row.addProperty("mxCommittedBytes", usage.getCommitted()); row.addProperty("mxMaxBytes", usage.getMax());
            JsonArray gc = new JsonArray(); long old = 0; boolean known = false, supported = true;
            for (var bean : collectors) { long count = bean.getCollectionCount(); JsonObject value = new JsonObject(); value.addProperty("name", bean.getName()); value.addProperty("count", count); value.addProperty("timeMillis", bean.getCollectionTime()); gc.add(value); if (bean.getName().toLowerCase(Locale.ROOT).contains("old")) { known = true; supported &= count >= 0; if (count >= 0) old += count; } }
            row.add("gc", gc); row.addProperty("oldGcCount", known && supported ? old : null); event(state, label, row); return row;
        }
        synchronized void heapSample(State state, MemoryUsage usage) {
            LandmassScheduler.Job job = state.job; String scheduled = job == null ? "NONE" : job.state().name();
            try { samples.write(state.fixture.index() + "," + state.attempts.get() + "," + state.phase + "," + scheduled + "," + System.currentTimeMillis() + "," + System.nanoTime() + "," + usage.getUsed() + "," + usage.getCommitted() + "," + usage.getMax()); samples.newLine(); samples.flush(); }
            catch (IOException failed) { throw new java.io.UncheckedIOException(failed); }
        }
        @Override public void close() throws IOException { try { samples.close(); } finally { events.close(); } }
    }
    private static JsonObject classOrigin(Class<?> type) throws Exception { var url = type.getResource("/" + type.getName().replace('.', '/') + ".class"); require(url != null, "Missing class resource"); var json = new JsonObject(); json.addProperty("class", type.getName()); json.addProperty("resource", url.toString()); try (var stream = url.openStream()) { json.addProperty("sha256", sha(stream.readAllBytes())); } return json; }
    private static String sha(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    private static void write(Path path, JsonObject value) throws IOException { Files.writeString(path, JSON.toJson(value) + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE); }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
}
