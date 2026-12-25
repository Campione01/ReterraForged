package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.server.packs.resources.ResourceManager;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;

/**
 * Manual before/after lookup comparison through the real world factory. No server, client, save, substitute source or terrain
 * generation is part of the timed section. Each cold round reopens a committed store; its chunks may share a recalled landmass.
 * The hot pass uses that same session's resolved cells. This does not claim an operating-system cold file cache.
 *
 * <pre>
 * --mode functional --variant before --world &lt;before-store&gt; --out &lt;prepare-output&gt; --selection new
 * --mode timing --variant before --world &lt;before-store&gt; --out &lt;before-output&gt; --selection &lt;prepare-output/selection.csv&gt;
 * --mode timing --variant after --world &lt;after-store&gt; --out &lt;after-output&gt; --selection &lt;before-output/selection.csv&gt;
 * </pre>
 * Optional: --rounds 5 --warmup 1 --workers 4 --revision &lt;source-label&gt; --quiet &lt;QUIET.lock&gt;.
 * Required: -Drtf.probe.gameDir names the game installation that no path may enter; timing also needs --quiet or
 * -Drtf.probe.quietLock. Neither has a default: without them the benchmark skips.
 * Workers is the untimed setup's background allowance. The caller owns the sealed classpath, JDK 21, hidden process,
 * BelowNormal process priority, affinity 0xFFFF0000 and explicit 8 GiB heap. Class hashes are recorded independently of labels.
 */
public final class StageJ8LookupBenchmark {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long SEED = 0L;
    private static final int CENTER_X = 2304, CENTER_Z = 1536, CHUNKS = 9, CACHE_TILES = 32;
    /** Review B M3: open-ocean chunks with no coarse LAND within 1,024 blocks, 4,096 blocks apart, east of the mainland. */
    private static final int OCEAN_CHUNKS = 8, OCEAN_START_X = CENTER_X + 40_000, OCEAN_STEP = 4096, OCEAN_CLEARANCE = 1024;
    private static final String OWNER = "stage-j8-lookup-world.json";
    private static final String GAME_DIR = "rtf.probe.gameDir", QUIET_LOCK = "rtf.probe.quietLock";
    private static final String SELECTION_HEADER = "ordinal,chunk_x,chunk_z,coarse_x,coarse_z,base_input_sha256";
    private static final String CSV_HEADER = "variant,round,mode,ordinal,chunk_x,chunk_z,nanos,ready_before,ready_after,intersects,owned_points,"
        + "computed_landmasses_before,computed_landmasses_after,compute_peak,recalled_before,recalled_after,cells_resolved_delta,"
        + "locates_delta,output_sha256,status";

    private StageJ8LookupBenchmark() {
    }

    public static void main(String[] arguments) throws Exception {
        if (arguments.length == 1 && arguments[0].equals("--help")) {
            System.out.println("StageJ8LookupBenchmark --mode functional|timing --variant before|after --world <owned-temp-store> "
                + "--out <empty-output-directory> --selection new|<selection.csv> [--rounds 5 --warmup 1 --workers 4 "
                + "--revision <source-label> --quiet <QUIET.lock>]");
            return;
        }
        if (configured(GAME_DIR) == null) {
            System.err.println("StageJ8LookupBenchmark skipped: set -D" + GAME_DIR + " to the game installation it must never touch; there is no default.");
            return;
        }
        Options options = Options.parse(arguments);
        if (options.timing && options.quiet == null) {
            System.err.println("StageJ8LookupBenchmark skipped: timing needs --quiet or -D" + QUIET_LOCK + "; there is no default.");
            return;
        }
        Quiet quiet = options.timing ? Quiet.released(options.quiet) : null;
        emptyOutput(options.out);
        try {
            run(options, quiet);
        } catch (Exception | Error failure) {
            JsonObject report = new JsonObject();
            report.addProperty("status", "FAILED");
            report.addProperty("timing_valid", false);
            report.addProperty("variant", options.variant);
            report.addProperty("failure", failure.toString());
            report.addProperty("partial_csv_is_not_an_accepted_timing", true);
            try {
                writeJson(options.out.resolve("failure.json"), report);
            } catch (IOException reporting) {
                failure.addSuppressed(reporting);
            }
            throw failure;
        }
    }

    private static void run(Options options, Quiet quiet) throws Exception {
        TestContexts.bootstrapMinecraft();
        Preset preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        preset.fluvialErosion().quality = FluvialQuality.DRAFT;
        var noises = TestContexts.noise(preset);
        FluvialRepository.Identity identity = FluvialRepository.Identity.of(preset, SEED);
        List<Chunk> chunks, oceans;
        GeneratorContext context = GeneratorContext.makeUncached(preset, noises, (int) SEED, 3, 0, 2, null);
        try {
            require(context.fluvialOverlay() == null, "Base terrain preparation unexpectedly has an overlay");
            Heightmap heightmap = context.generator.getHeightmap();
            chunks = options.selection.equals("new") ? select(heightmap) : readSelection(Path.of(options.selection), heightmap);
            oceans = oceans(heightmap);
        } finally {
            context.close();
        }
        writeSelection(options.out.resolve("selection.csv"), chunks);
        String selectionHash = fileHash(options.out.resolve("selection.csv"));
        writeJson(options.out.resolve("environment.json"), environment(options, identity, selectionHash, quiet));
        verifyQuiet(quiet);

        claimWorld(options, identity, selectionHash);
        var request = new FluvialOverlayRequest(options.world, ResourceManager.Empty.INSTANCE, WorldFluvialBinding.DIMENSION_ID,
            SEED, preset, noises);
        JsonObject setup = new JsonObject();
        try (Log log = new Log(options.out.resolve("events.log"))) {
            LandmassStore store = openStore(options, identity, log);
            store.saveSettings(LandmassWorldSettings.defaults().withQuality(FluvialQuality.DRAFT).withPaused(false)
                .withStartAheadBlocks(0).withWorkers(options.workers, options.workers));
            try (ExploredLandscape landscape = ExploredLandscape.open(store, request, CACHE_TILES, log::info, log::warn)) {
                LazyFluvialOverlay overlay = landscape.overlay();
                for (Chunk chunk : chunks) {
                    overlay.request(chunk.x(), chunk.z(), chunk.x() + 15, chunk.z() + 15, LandmassPriority.PREGENERATION);
                    long deadline = System.nanoTime() + 1_200_000_000_000L;
                    while (!overlay.ready(chunk.x(), chunk.z(), chunk.x() + 15, chunk.z() + 15)) {
                        verifyQuiet(quiet);
                        require(System.nanoTime() < deadline, "Untimed setup did not become ready within twenty minutes");
                        require(overlay.stats().flights().stream().noneMatch(flight -> flight.result().startsWith("UNAVAILABLE")),
                            "Untimed setup failed: " + overlay.stats().flights());
                        Thread.sleep(25L);
                    }
                    Row prepared = lookup(overlay, chunk, false);
                    require(prepared.readyAfter && prepared.owned == 256, "Selection is not fully owned ordinary land: " + chunk.coordinates());
                    chunk.expected = prepared.checksum;
                }
                for (Chunk ocean : oceans) {
                    Row prepared = lookup(overlay, ocean, false);
                    require(prepared.readyAfter && prepared.owned == 0, "An open-ocean chunk is owned: " + ocean.coordinates());
                    ocean.expected = prepared.checksum;
                }
                setup.add("counters", counters(overlay).json());
                JsonArray committed = new JsonArray();
                for (LazyFluvialOverlay.Landmass landmass : overlay.landmasses()) {
                    if (landmass.kept() == null) continue;
                    LandmassStore.Lookup found = store.lookup(landmass.id());
                    require(found.state() == LandmassStore.State.COMMITTED && found.entry() != null,
                        "Setup did not commit " + landmass.id() + ": " + found.state());
                    require(!landmass.kept().damaged(), "Setup retained a damaged landmass " + landmass.id());
                    JsonObject entry = new JsonObject();
                    entry.addProperty("id", landmass.id());
                    entry.addProperty("status", found.entry().status().name());
                    entry.addProperty("coarse_nodes", landmass.coarseLand().size());
                    if (found.entry().ready()) entry.addProperty("stored_form_sha256", found.entry().storedForm().storedFormHash().value());
                    committed.add(entry);
                }
                require(committed.size() > 0, "Setup produced no committed landmass");
                setup.add("committed", committed);
            }
            log.flush();
            require(log.warnings == 0, "Setup emitted store or factory warnings; inspect events.log");
            verifyQuiet(quiet);
            setup.addProperty("status", "PREPARED");
            setup.addProperty("layout_version", LandmassStore.LAYOUT_VERSION);
            setup.addProperty("lookup_timed", false);
            setup.addProperty("cohort_output_sha256", cohortHash(chunks));
            writeJson(options.out.resolve("setup.json"), setup);

            if (!options.timing) {
                JsonObject result = new JsonObject();
                result.addProperty("status", "FUNCTIONAL_PREPARED");
                result.addProperty("timing_valid", false);
                result.addProperty("reason", "Functional mode prepares real committed data and records no lookup timings");
                result.addProperty("selection_sha256", selectionHash);
                writeJson(options.out.resolve("summary.json"), result);
                System.out.println("FUNCTIONAL_PREPARED " + options.out);
                return;
            }

            Map<String, List<Row>> measured = new LinkedHashMap<>();
            measured.put("cold_reopen", new ArrayList<>());
            measured.put("hot_resolved", new ArrayList<>());
            measured.put("cold_open_ocean", new ArrayList<>());
            try (BufferedWriter csv = writer(options.out.resolve("chunks.csv"))) {
                csv.write(CSV_HEADER + "\n");
                csv.flush();
                for (int round = -options.warmup; round < options.rounds; round++) {
                    verifyQuiet(quiet);
                    store = LandmassStore.open(options.world, identity, log::warn);
                    try (ExploredLandscape landscape = ExploredLandscape.open(store, request, CACHE_TILES, log::info, log::warn)) {
                        LazyFluvialOverlay overlay = landscape.overlay();
                        require(counters(overlay).computePeak == 0, "The public factory computed during reopen");
                        for (String mode : measured.keySet()) {
                            boolean ocean = mode.equals("cold_open_ocean");
                            for (Chunk chunk : ocean ? oceans : chunks) {
                                verifyQuiet(quiet);
                                if (mode.equals("hot_resolved")) {
                                    require(overlay.ready(chunk.x(), chunk.z(), chunk.x() + 15, chunk.z() + 15), "Hot cell is not resolved");
                                }
                                Counters before = counters(overlay);
                                require(before.computePeak == 0 && before.computed == 0, "Lookup session already performed a computation");
                                Row row = lookup(overlay, chunk, round >= 0);
                                Counters after = counters(overlay);
                                boolean lookupOnly = after.computePeak == 0 && after.computed == 0;
                                if (round >= 0) {
                                    csv.write(row.csv(options.variant, round, mode, before, after,
                                        lookupOnly ? "OK" : "COMPUTE_DURING_LOOKUP"));
                                    csv.flush();
                                }
                                verifyQuiet(quiet);
                                require(lookupOnly, "COMPUTE_DURING_LOOKUP: the full measured interval is invalid, not adjusted");
                                require(row.readyAfter && row.owned == (ocean ? 0 : 256), "Reopened lookup lost the committed ordinary land");
                                require(chunk.expected.equals(row.checksum), "Variant-local output changed at " + mode + " " + chunk.coordinates());
                                if (mode.equals("hot_resolved")) {
                                    require(after.cells == before.cells && after.locates == before.locates && after.recalled == before.recalled,
                                        "Hot pass resolved a cell or recalled another landmass");
                                }
                                if (round >= 0) measured.get(mode).add(row);
                            }
                        }
                        Counters finished = counters(overlay);
                        require(finished.computePeak == 0 && finished.computed == 0, "A lookup round performed hydrology work");
                        require(finished.recalled > 0, "Cold reopen did not recall any committed landmass");
                    }
                    log.flush();
                    require(log.warnings == 0, "Lookup emitted store or factory warnings; inspect events.log");
                    verifyQuiet(quiet);
                }
            }
            JsonObject result = summary(options, chunks, oceans, measured);
            result.addProperty("selection_sha256", selectionHash);
            verifyQuiet(quiet);
            writeJson(options.out.resolve("summary.json"), result);
            System.out.println("LOOKUP_ONLY_TIMING_COMPLETE " + options.out);
        }
    }

    private static Row lookup(LazyFluvialOverlay overlay, Chunk chunk, boolean timed) {
        Cell[] cells = new Cell[256];
        boolean[] owned = new boolean[256], changed = new boolean[256], suppressed = new boolean[256];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = new Cell();
            cells[i].copyFrom(chunk.base[i]);
        }
        Object scratch = overlay.newScratch();
        int x = chunk.x(), z = chunk.z();
        long start = timed ? System.nanoTime() : 0L;
        boolean readyBefore = overlay.ready(x, z, x + 15, z + 15);
        boolean intersects = overlay.intersects(x, z, x + 15, z + 15);
        for (int i = 0; i < cells.length; i++) {
            int px = x + i % 16, pz = z + i / 16;
            owned[i] = overlay.owns(px, pz);
            if (owned[i]) {
                overlay.mark(cells[i], px, pz, scratch);
                changed[i] = overlay.compose(cells[i], px, pz, scratch);
            } else {
                suppressed[i] = overlay.suppressesLegacyRivers(cells[i], px, pz);
            }
        }
        boolean readyAfter = overlay.ready(x, z, x + 15, z + 15);
        long nanos = timed ? System.nanoTime() - start : -1L;
        Digest digest = new Digest();
        digest.integer(chunk.chunkX);
        digest.integer(chunk.chunkZ);
        digest.bool(intersects);
        digest.bool(readyAfter);
        int ownedCount = 0;
        for (int i = 0; i < cells.length; i++) {
            digest.bool(owned[i]);
            digest.bool(changed[i]);
            digest.bool(suppressed[i]);
            digest.cell(cells[i]);
            if (owned[i]) ownedCount++;
        }
        return new Row(chunk.ordinal, chunk.chunkX, chunk.chunkZ, nanos, readyBefore, readyAfter, intersects, ownedCount, digest.finish());
    }

    private static Counters counters(LazyFluvialOverlay overlay) {
        long computed = 0, recalled = 0;
        for (LazyFluvialOverlay.Landmass landmass : overlay.landmasses()) {
            if (landmass.timing() != null) computed++;
            if (landmass.kept() != null && landmass.kept().recalled()) recalled++;
        }
        return new Counters(computed, recalled, overlay.stats().maxComputing(), overlay.stats().cellsResolved(), overlay.stats().located().size());
    }

    private record Counters(long computed, long recalled, int computePeak, long cells, long locates) {
        JsonObject json() {
            JsonObject object = new JsonObject();
            object.addProperty("computed_landmasses", computed);
            object.addProperty("recalled_landmasses", recalled);
            object.addProperty("max_concurrent_compute_attempts", computePeak);
            object.addProperty("cells_resolved", cells);
            object.addProperty("locate_calls", locates);
            return object;
        }
    }

    private record Row(int ordinal, int chunkX, int chunkZ, long nanos, boolean readyBefore, boolean readyAfter,
                       boolean intersects, int owned, String checksum) {
        String csv(String variant, int round, String mode, Counters before, Counters after, String status) {
            return String.format(Locale.ROOT, "%s,%d,%s,%d,%d,%d,%d,%s,%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%s,%s%n",
                variant, round, mode, ordinal, chunkX, chunkZ, nanos, readyBefore, readyAfter, intersects, owned,
                before.computed, after.computed, after.computePeak, before.recalled, after.recalled,
                after.cells - before.cells, after.locates - before.locates, checksum, status);
        }
    }

    private static List<Chunk> select(Heightmap heightmap) {
        List<Chunk> selected = new ArrayList<>();
        for (int radius = 0; radius <= 8 && selected.size() < CHUNKS; radius++) {
            for (int dz = -radius; dz <= radius && selected.size() < CHUNKS; dz++) {
                for (int dx = -radius; dx <= radius && selected.size() < CHUNKS; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    Chunk chunk = prepareChunk(selected.size(), CENTER_X / 16 + dx * 16, CENTER_Z / 16 + dz * 16, heightmap);
                    if (chunk != null) selected.add(chunk);
                }
            }
        }
        require(selected.size() == CHUNKS, "Could not select nine fully inland normal-coarse chunks around the fixed center");
        require(selected.getFirst().x() == CENTER_X && selected.getFirst().z() == CENTER_Z, "The fixed mainland center is no longer ordinary land");
        return List.copyOf(selected);
    }

    /** Fixed by the seed: the first open-ocean chunks eastwards, each far from any coarse LAND, in their own disk. */
    private static List<Chunk> oceans(Heightmap heightmap) {
        List<Chunk> found = new ArrayList<>();
        TerrainSurfaceSampler.Sample sample = new TerrainSurfaceSampler.Sample();
        Cell probe = new Cell();
        for (int attempt = 0; attempt < 200 && found.size() < OCEAN_CHUNKS; attempt++) {
            int x = OCEAN_START_X + attempt * OCEAN_STEP, z = CENTER_Z;
            boolean open = true;
            for (int dz = -OCEAN_CLEARANCE; dz <= OCEAN_CLEARANCE && open; dz += 256) {
                for (int dx = -OCEAN_CLEARANCE; dx <= OCEAN_CLEARANCE && open; dx += 256) {
                    heightmap.applyTerrain(probe, Math.floorDiv(x + dx, 256) * 256, Math.floorDiv(z + dz, 256) * 256);
                    sample.set(probe.continentEdge, probe.height, heightmap.controlPoints().shallowOcean, heightmap.levels().water,
                        probe.continentCellX, probe.continentCellZ);
                    open = !sample.land();
                }
            }
            if (!open) continue;
            Cell[] cells = new Cell[256];
            Digest digest = new Digest();
            for (int i = 0; i < cells.length; i++) {
                cells[i] = new Cell();
                heightmap.applyTerrain(cells[i], x + i % 16, z + i / 16);
                digest.cell(cells[i]);
            }
            found.add(new Chunk(found.size(), Math.floorDiv(x, 16), Math.floorDiv(z, 16), cells, digest.finish()));
        }
        require(found.size() == OCEAN_CHUNKS, "Could not find eight open-ocean chunks east of the mainland");
        return List.copyOf(found);
    }

    private static List<Chunk> readSelection(Path selection, Heightmap heightmap) throws IOException {
        safePath(selection);
        List<String> lines = Files.readAllLines(selection, StandardCharsets.UTF_8);
        require(lines.size() == CHUNKS + 1 && lines.getFirst().equals(SELECTION_HEADER), "Not a nine-chunk Stage J8 selection");
        List<Chunk> selected = new ArrayList<>();
        Set<String> unique = new HashSet<>();
        for (int i = 1; i < lines.size(); i++) {
            String[] fields = lines.get(i).split(",", -1);
            require(fields.length == 6 && Integer.parseInt(fields[0]) == i - 1, "Invalid selection row " + i);
            int x = Integer.parseInt(fields[1]), z = Integer.parseInt(fields[2]);
            require(x % 16 == 0 && z % 16 == 0 && unique.add(x + ":" + z), "Selection must contain unique coarse-aligned chunks");
            Chunk chunk = prepareChunk(i - 1, x, z, heightmap);
            require(chunk != null, "A reused selection chunk is no longer normal coarse land: " + lines.get(i));
            require(Integer.parseInt(fields[3]) == Math.floorDiv(chunk.x(), CoarseLandBitmap.SPACING)
                && Integer.parseInt(fields[4]) == Math.floorDiv(chunk.z(), CoarseLandBitmap.SPACING), "Selection coarse coordinates differ");
            require(fields[5].equals(chunk.inputHash), "Base terrain changed at " + chunk.coordinates() + "; not a like-for-like lookup comparison");
            selected.add(chunk);
        }
        require(selected.getFirst().x() == CENTER_X && selected.getFirst().z() == CENTER_Z, "Selection changed the fixed mainland center");
        return List.copyOf(selected);
    }

    private static Chunk prepareChunk(int ordinal, int chunkX, int chunkZ, Heightmap heightmap) {
        int x = Math.multiplyExact(chunkX, 16), z = Math.multiplyExact(chunkZ, 16);
        require(Math.abs((long) x - CENTER_X) <= 2048 && Math.abs((long) z - CENTER_Z) <= 2048, "Selection exceeds the bounded mainland window");
        Cell[] cells = new Cell[256];
        TerrainSurfaceSampler.Sample land = new TerrainSurfaceSampler.Sample();
        Digest digest = new Digest();
        for (int i = 0; i < cells.length; i++) {
            Cell cell = new Cell();
            heightmap.applyTerrain(cell, x + i % 16, z + i / 16);
            land.set(cell.continentEdge, cell.height, heightmap.controlPoints().shallowOcean, heightmap.levels().water,
                cell.continentCellX, cell.continentCellZ);
            if (!land.land()) return null;
            cells[i] = cell;
            digest.cell(cell);
        }
        return new Chunk(ordinal, chunkX, chunkZ, cells, digest.finish());
    }

    private static final class Chunk {
        final int ordinal, chunkX, chunkZ;
        final Cell[] base;
        final String inputHash;
        String expected;

        Chunk(int ordinal, int chunkX, int chunkZ, Cell[] base, String inputHash) {
            this.ordinal = ordinal;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.base = base;
            this.inputHash = inputHash;
        }

        int x() { return chunkX * 16; }
        int z() { return chunkZ * 16; }
        String coordinates() { return chunkX + "," + chunkZ; }
    }

    private static void writeSelection(Path path, List<Chunk> chunks) throws IOException {
        try (BufferedWriter out = writer(path)) {
            out.write(SELECTION_HEADER + "\n");
            for (Chunk chunk : chunks) {
                out.write(chunk.ordinal + "," + chunk.chunkX + "," + chunk.chunkZ + ","
                    + Math.floorDiv(chunk.x(), CoarseLandBitmap.SPACING) + "," + Math.floorDiv(chunk.z(), CoarseLandBitmap.SPACING)
                    + "," + chunk.inputHash + "\n");
            }
            out.flush();
        }
    }

    private static LandmassStore openStore(Options options, FluvialRepository.Identity identity, Log log) throws Exception {
        if (!Files.exists(LandmassStore.directory(options.world))) {
            LandmassStore.create(options.world, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
        }
        return LandmassStore.open(options.world, identity, log::warn);
    }

    private static void claimWorld(Options options, FluvialRepository.Identity identity, String selectionHash) throws IOException {
        JsonObject expected = new JsonObject();
        expected.addProperty("owner", StageJ8LookupBenchmark.class.getName());
        expected.addProperty("variant", options.variant);
        expected.addProperty("layout_version", LandmassStore.LAYOUT_VERSION);
        expected.addProperty("seed", SEED);
        expected.addProperty("quality", "DRAFT");
        expected.addProperty("input_fingerprint", identity.inputFingerprint().value());
        expected.addProperty("settings_fingerprint", identity.settingsFingerprint().value());
        expected.addProperty("selection_sha256", selectionHash);
        Path marker = options.world.resolve(OWNER);
        if (Files.exists(marker)) {
            JsonObject actual = JsonParser.parseString(Files.readString(marker, StandardCharsets.UTF_8)).getAsJsonObject();
            require(expected.equals(actual), "Store marker differs: before/after, layout and selection require separate stores");
        } else {
            if (Files.exists(options.world)) {
                try (var existing = Files.list(options.world)) {
                    require(existing.findAny().isEmpty(), "Refusing an existing unowned store directory " + options.world);
                }
            } else Files.createDirectories(options.world);
            writeJson(marker, expected);
        }
    }

    private static JsonObject environment(Options options, FluvialRepository.Identity identity, String selectionHash, Quiet quiet) throws Exception {
        JsonObject environment = new JsonObject();
        environment.addProperty("created_utc", Instant.now().toString());
        environment.addProperty("mode", options.timing ? "timing" : "functional");
        environment.addProperty("variant", options.variant);
        environment.addProperty("revision_label", options.revision);
        environment.addProperty("factory", "ExploredLandscape.open(store, request, cacheTiles, info, warn)");
        environment.addProperty("seed", SEED);
        environment.addProperty("preset", "TestContexts.preset(); REALISTIC; DRAFT");
        environment.addProperty("input_fingerprint", identity.inputFingerprint().value());
        environment.addProperty("settings_fingerprint", identity.settingsFingerprint().value());
        environment.addProperty("selection_sha256", selectionHash);
        environment.addProperty("world", options.world.toString());
        environment.addProperty("out", options.out.toString());
        environment.addProperty("selection_input", options.selection);
        environment.addProperty("store_layout", LandmassStore.LAYOUT_VERSION);
        environment.addProperty("java_version", System.getProperty("java.version"));
        environment.addProperty("java_vm", System.getProperty("java.vm.name"));
        environment.addProperty("os_name", System.getProperty("os.name"));
        environment.addProperty("os_version", System.getProperty("os.version"));
        environment.addProperty("os_arch", System.getProperty("os.arch"));
        environment.addProperty("pid", ProcessHandle.current().pid());
        environment.addProperty("available_processors", Runtime.getRuntime().availableProcessors());
        environment.addProperty("max_heap_bytes", Runtime.getRuntime().maxMemory());
        environment.add("jvm_arguments", JSON.toJsonTree(ManagementFactory.getRuntimeMXBean().getInputArguments()));
        environment.addProperty("setup_background_workers", options.workers);
        environment.addProperty("cache_tiles", CACHE_TILES);
        environment.addProperty("formal_rounds", options.rounds);
        environment.addProperty("warmup_rounds_not_reported_as_timings", options.warmup);
        environment.addProperty("cold_scope", "fresh public-factory session per round; chunks share that session; not OS-cold cache");
        environment.addProperty("timed_operations", "ready, intersects, 256 owns and owned mark/compose calls, final ready; fallback suppression if unowned");
        environment.addProperty("outside_clock", "bootstrap, store setup/solve, reopen, terrain generation, Cell copies, scratch allocation, counters, checksums, QUIET reads, CSV output");
        environment.addProperty("cold_locator_work", "Terrain probes intrinsic to the real cold locator remain included; no external chunk terrain generation is timed");
        environment.addProperty("caller_process_requirements", "JDK21, hidden, BelowNormal, affinity0xFFFF0000, -Xmx8g; OS settings are not attested by this Java driver");
        environment.addProperty("output_checksum_policy", "stable within each variant only; changed identities need not have equal before/after output hashes");
        environment.addProperty("store_retention", "retain this exact variant store for its named cold/hot comparison; remove after the paired report is accepted");
        if (quiet != null) environment.add("quiet", quiet.json());
        else environment.addProperty("quiet", "not required or attested in functional mode; no lookup timings are produced");
        JsonArray classes = new JsonArray();
        for (Class<?> type : List.of(StageJ8LookupBenchmark.class, ExploredLandscape.class, LazyFluvialOverlay.class,
            LandmassStore.class, LandmassSource.class, FluvialPreparationService.class, HydrologySolver.class)) {
            JsonObject origin = new JsonObject();
            origin.addProperty("class", type.getName());
            origin.addProperty("origin", String.valueOf(type.getProtectionDomain().getCodeSource().getLocation()));
            try (InputStream bytes = type.getResourceAsStream(type.getSimpleName() + ".class")) {
                require(bytes != null, "Cannot read runtime class bytes for " + type.getName());
                origin.addProperty("class_sha256", hash(bytes.readAllBytes()));
            }
            classes.add(origin);
        }
        environment.add("runtime_classes", classes);
        return environment;
    }

    private static JsonObject summary(Options options, List<Chunk> chunks, List<Chunk> oceans, Map<String, List<Row>> measured) {
        JsonObject result = new JsonObject();
        result.addProperty("status", "LOOKUP_ONLY_TIMING_COMPLETE");
        result.addProperty("timing_valid", true);
        result.addProperty("variant", options.variant);
        result.addProperty("rounds", options.rounds);
        result.addProperty("chunks_per_round", CHUNKS);
        result.addProperty("warmup_rounds_excluded", options.warmup);
        result.addProperty("cohort_output_sha256", cohortHash(chunks));
        result.addProperty("checksums_are_variant_local", true);
        JsonObject modes = new JsonObject();
        measured.forEach((mode, rows) -> {
            JsonObject group = new JsonObject();
            group.add("aggregate", statistics(rows));
            JsonArray perChunk = new JsonArray();
            for (Chunk chunk : mode.equals("cold_open_ocean") ? oceans : chunks) {
                JsonObject item = statistics(rows.stream().filter(row -> row.ordinal == chunk.ordinal).toList());
                item.addProperty("ordinal", chunk.ordinal);
                item.addProperty("chunk_x", chunk.chunkX);
                item.addProperty("chunk_z", chunk.chunkZ);
                item.addProperty("output_sha256", chunk.expected);
                perChunk.add(item);
            }
            group.add("per_chunk", perChunk);
            modes.add(mode, group);
        });
        result.add("modes", modes);
        return result;
    }

    private static JsonObject statistics(List<Row> rows) {
        long[] values = rows.stream().mapToLong(Row::nanos).sorted().toArray();
        require(values.length > 0 && values[0] >= 0L, "Missing formal lookup timings");
        JsonObject result = new JsonObject();
        result.addProperty("samples", values.length);
        double median = values.length % 2 == 1 ? values[values.length / 2]
            : values[values.length / 2 - 1] / 2.0 + values[values.length / 2] / 2.0;
        result.addProperty("median_ns", median);
        result.addProperty("p95_ns", values[(int) Math.ceil(values.length * 0.95) - 1]);
        result.addProperty("min_ns", values[0]);
        result.addProperty("max_ns", values[values.length - 1]);
        result.addProperty("p95_method", "nearest rank");
        return result;
    }

    private static String cohortHash(List<Chunk> chunks) {
        Digest digest = new Digest();
        for (Chunk chunk : chunks) {
            digest.integer(chunk.chunkX);
            digest.integer(chunk.chunkZ);
            digest.text(chunk.expected);
        }
        return digest.finish();
    }

    private static final class Digest {
        final MessageDigest digest;

        Digest() {
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new AssertionError(impossible);
            }
        }

        void integer(int value) {
            digest.update((byte) (value >>> 24));
            digest.update((byte) (value >>> 16));
            digest.update((byte) (value >>> 8));
            digest.update((byte) value);
        }

        void number(float value) { integer(Float.floatToRawIntBits(value)); }
        void bool(boolean value) { digest.update((byte) (value ? 1 : 0)); }

        void text(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            integer(bytes.length);
            digest.update(bytes);
        }

        void cell(Cell cell) {
            number(cell.height); number(cell.heightErosion); number(cell.sediment); number(cell.gradient);
            number(cell.regionMoisture); number(cell.regionTemperature); number(cell.continentId); number(cell.continentEdge);
            number(cell.continentDistance); number(cell.terrainRegionId); number(cell.terrainRegionEdge);
            number(cell.terrainRegionCenterX); number(cell.terrainRegionCenterZ); number(cell.biomeRegionId);
            number(cell.biomeRegionEdge); number(cell.macroBiomeId); number(cell.riverMask);
            integer(cell.continentX); integer(cell.continentZ); integer(cell.continentCellX); integer(cell.continentCellZ);
            bool(cell.erosionMask); text(cell.terrain.getName()); text(String.valueOf(cell.biome));
            number(cell.erosion); number(cell.weirdness); number(cell.temperature); number(cell.moisture);
            text(String.valueOf(cell.fakeWaterBiome)); number(cell.beachNoise);
            integer(cell.fluvialLandform); number(cell.fluvialWaterLevel); bool(cell.fluvialRiverClimate);
        }

        String finish() { return HexFormat.of().formatHex(digest.digest()); }
    }

    private static final class Log implements AutoCloseable {
        final ConcurrentLinkedQueue<String> lines = new ConcurrentLinkedQueue<>();
        final BufferedWriter events;
        volatile int warnings;

        Log(Path path) throws IOException { events = writer(path); }

        void info(String line) { lines.add("INFO " + line); }
        synchronized void warn(String line) { warnings++; lines.add("WARN " + line); }

        void flush() throws IOException {
            for (String line; (line = lines.poll()) != null;) events.write(line + "\n");
            events.flush();
        }

        @Override
        public void close() throws IOException {
            try {
                flush();
            } finally {
                events.close();
            }
        }
    }

    private record Quiet(Path path, byte[] bytes, long size, String modified, String created, String fileKey) {
        static Quiet released(Path path) throws IOException {
            BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class);
            byte[] bytes = Files.readAllBytes(path);
            BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class);
            require(Arrays.equals(new String[] { before.lastModifiedTime().toString(), before.creationTime().toString(), String.valueOf(before.fileKey()) },
                new String[] { after.lastModifiedTime().toString(), after.creationTime().toString(), String.valueOf(after.fileKey()) })
                && before.size() == after.size(), "QUIET changed while it was read");
            require(new String(bytes, StandardCharsets.UTF_8).lines().findFirst().orElse("").strip().equals("RELEASED"),
                "Timing refused: QUIET is not RELEASED: " + path);
            return new Quiet(path, bytes, after.size(), after.lastModifiedTime().toString(), after.creationTime().toString(), String.valueOf(after.fileKey()));
        }

        void verify() throws IOException {
            Quiet now = released(path);
            require(size == now.size && modified.equals(now.modified) && created.equals(now.created)
                && fileKey.equals(now.fileKey) && Arrays.equals(bytes, now.bytes), "Timing refused: QUIET changed during this run");
        }

        JsonObject json() {
            JsonObject result = new JsonObject();
            result.addProperty("path", path.toString());
            result.addProperty("sha256", hash(bytes));
            result.addProperty("size", size);
            result.addProperty("last_modified", modified);
            result.addProperty("created", created);
            result.addProperty("file_key", fileKey);
            result.addProperty("required_state", "RELEASED unchanged from process preflight through final measurement");
            return result;
        }
    }

    private record Options(boolean timing, String variant, Path world, Path out, String selection, Path quiet,
                           int rounds, int warmup, int workers, String revision) {
        static Options parse(String[] arguments) {
            Map<String, String> values = new HashMap<>();
            Set<String> known = Set.of("mode", "variant", "world", "out", "selection", "quiet", "rounds", "warmup", "workers", "revision");
            require(arguments.length % 2 == 0, "Arguments must be --name value pairs");
            for (int i = 0; i < arguments.length; i += 2) {
                require(arguments[i].startsWith("--"), "Expected an option: " + arguments[i]);
                String key = arguments[i].substring(2);
                require(known.contains(key) && values.putIfAbsent(key, arguments[i + 1]) == null, "Unknown or duplicate option " + key);
            }
            String mode = Objects.requireNonNull(values.get("mode"), "--mode is required");
            String variant = Objects.requireNonNull(values.get("variant"), "--variant is required");
            require(mode.equals("functional") || mode.equals("timing"), "Mode must be functional or timing");
            require(variant.equals("before") || variant.equals("after"), "Variant must be before or after");
            Path world = safePath(Path.of(Objects.requireNonNull(values.get("world"), "--world is required")));
            Path out = safePath(Path.of(Objects.requireNonNull(values.get("out"), "--out is required")));
            require(!world.startsWith(out) && !out.startsWith(world), "World and output must be separate directories, not nested");
            String selection = Objects.requireNonNull(values.get("selection"), "--selection is required");
            require(!variant.equals("after") || !selection.equals("new"), "After must reuse the before selection");
            if (!selection.equals("new")) selection = safePath(Path.of(selection)).toString();
            String quietLock = values.containsKey("quiet") ? values.get("quiet") : configured(QUIET_LOCK);
            Path quiet = quietLock == null ? null : safePath(Path.of(quietLock));
            int rounds = Integer.parseInt(values.getOrDefault("rounds", "5"));
            int warmup = Integer.parseInt(values.getOrDefault("warmup", "1"));
            int workers = Integer.parseInt(values.getOrDefault("workers", "4"));
            require(rounds >= 2 && rounds <= 100 && warmup >= 1 && warmup <= 20 && workers >= 1 && workers <= 64, "Out-of-range rounds, warmup or workers");
            return new Options(mode.equals("timing"), variant, world, out, selection, quiet, rounds, warmup, workers,
                values.getOrDefault("revision", "UNSUPPLIED; use recorded runtime class hashes"));
        }
    }

    private static Path safePath(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        require(absolute.getParent() != null && absolute.getNameCount() >= 2, "Refusing a root path " + absolute);
        String game = configured(GAME_DIR);
        require(game != null, "-D" + GAME_DIR + " is not set");
        String gamePrefix = Path.of(game).toAbsolutePath().normalize().toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        require(!absolute.toString().replace('\\', '/').toLowerCase(Locale.ROOT).startsWith(gamePrefix), "The game installation is out of scope");
        for (Path part : absolute) require(!part.toString().equalsIgnoreCase("saves"), "Save directories are out of scope");
        return absolute;
    }

    private static String configured(String property) {
        String value = System.getProperty(property);
        return value == null || value.isBlank() ? null : value;
    }

    private static void emptyOutput(Path out) throws IOException {
        if (Files.exists(out)) {
            try (var files = Files.list(out)) {
                require(files.findAny().isEmpty(), "Output directory must be empty; no benchmark output is overwritten");
            }
        } else Files.createDirectories(out);
    }

    private static BufferedWriter writer(Path path) throws IOException {
        return Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static void writeJson(Path path, JsonObject value) throws IOException {
        try (BufferedWriter out = writer(path)) {
            JSON.toJson(value, out);
            out.write('\n');
            out.flush();
        }
    }

    private static String fileHash(Path path) throws IOException { return hash(Files.readAllBytes(path)); }

    private static String hash(byte[] bytes) {
        Digest hash = new Digest();
        return HexFormat.of().formatHex(hash.digest.digest(bytes));
    }

    private static void verifyQuiet(Quiet quiet) throws IOException { if (quiet != null) quiet.verify(); }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
