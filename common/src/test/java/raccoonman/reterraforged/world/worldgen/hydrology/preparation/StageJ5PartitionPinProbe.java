package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Manual, one-case J5 probe: replay revision-4 legacy pins before the graph and partition counterfactuals. */
public final class StageJ5PartitionPinProbe {
    private static final String BASE = "27e13014d96a443117e9ec11dc43854eabc3804b";
    private static final String DEFAULT_PIN = "671371f3864bb15c85fb3fed4de20fd23671e90c8193207350c2f22dbe355d7d";
    private static final String OWNER_PIN = "86c9844b0ee81df19e290b639755a4edb94689485a2d487ecd76a4dec619b8bc";
    private static final String DEFAULT_INPUT = "ded5f3b23a990187237474f0c5bd4571752539098abb1e36ca4719e129890b0a";
    private static final String OWNER_INPUT = "18fe3329bd8e3a8cd73a2e794c46f89f06cc727e1992bc3b3f9cf1c981ce62c4";
    private static final int WORKERS = 16;

    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !List.of("default", "owner").contains(args[0])) {
            throw new IllegalArgumentException("StageJ5PartitionPinProbe <default|owner> <owner-json|-> <fresh-output-directory>");
        }
        String configuredRoot = System.getProperty("rtf.probe.workRoot");
        if (configuredRoot == null || configuredRoot.isBlank()) {
            System.err.println("StageJ5PartitionPinProbe skipped: set -Drtf.probe.workRoot to the directory its output must stay below; there is no default.");
            return;
        }
        Path requested = Path.of(args[2]).toAbsolutePath().normalize();
        Path parent = requested.getParent().toRealPath();
        Path work = Path.of(configuredRoot).toRealPath();
        if (!parent.startsWith(work)) throw new IllegalArgumentException("Probe output must be below " + work);
        Path root = Files.createDirectory(parent.resolve(requested.getFileName()));
        if (Files.getFileStore(root).getUsableSpace() < (3L << 30)) throw new IOException("Below 3 GiB disk floor");
        try {
            run(args[0], args[1], root);
        } catch (Exception | AssertionError failure) {
            try {
                write(root.resolve("failure.json"), Map.of("type", failure.getClass().getName(), "message", String.valueOf(failure.getMessage())));
            } catch (IOException reporting) {
                failure.addSuppressed(reporting);
            }
            throw failure;
        }
    }

    private static void run(String name, String ownerJson, Path root) throws Exception {
        TestContexts.bootstrapMinecraft();
        boolean owner = name.equals("owner");
        Preset preset;
        if (owner) {
            try (var reader = Files.newBufferedReader(Path.of(ownerJson))) {
                preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
            }
        } else preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        preset.fluvialErosion().quality = FluvialQuality.BALANCED;
        long seed = owner ? 42 : 0;
        int x = owner ? 21760 : 2304, z = owner ? 17920 : 1536;
        String expectedStored = owner ? OWNER_PIN : DEFAULT_PIN;
        String expectedInput = owner ? OWNER_INPUT : DEFAULT_INPUT;
        int budget = FluvialQuality.BALANCED.nodeBudget();
        int solverSeed = FluvialInputFingerprint.solverSeed(seed, preset.fluvialErosion().evolutionSeed);
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), (int) seed, 3, 0, 2, null);
        var scheduler = new HydrologyScheduler(new HydrologyScheduler.Config("RTF-J5-pin", 1, WORKERS, 4, 4));
        try {
            var terrain = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
            var request = IslandDomainResolver.Request.create(seed, IslandDomainFingerprint.from(preset), x, z, terrain);
            var before = new IslandDomainResolver(IslandDomainResolver.Config.production(budget)).resolve(request);
            var report = new LinkedHashMap<String, Object>();
            report.put("case", name);
            report.put("baselineCommit", BASE);
            report.put("workers", WORKERS);
            report.put("declaredHeap", Runtime.getRuntime().maxMemory());
            report.put("expectedBaselineInput", expectedInput);
            report.put("expectedBaselineStored", expectedStored);
            write(root.resolve("request.json"), report);

            LatticeSampler.SampledLattice baseline = sample(context, scheduler, before, budget, false, 0);
            Map<String, Object> baselineInput = describe(baseline);
            write(root.resolve("baseline-input.json"), baselineInput);
            if (!expectedInput.equals(baselineInput.get("sampledHash"))) {
                throw new AssertionError("J5_BASELINE_INPUT_STOP: " + baselineInput.get("sampledHash") + " expected " + expectedInput);
            }
            Map<String, Object> baselineResult = solve("baseline", baseline, preset, solverSeed, expectedStored, root);
            report.put("baselineInput", baselineInput);
            report.put("baseline", baselineResult);
            if (!expectedStored.equals(baselineResult.get("storedHash"))) {
                throw new AssertionError("J5_BASELINE_STORED_STOP: " + baselineResult.get("storedHash") + " expected " + expectedStored);
            }

            var after = new CanonicalLandmassResolver().resolveContaining(request).orElseThrow();
            var domains = new LinkedHashMap<String, Object>();
            domains.put("before", describe(before));
            domains.put("after", describe(after));
            domains.put("removedCoarse", difference(before, after));
            domains.put("addedCoarse", difference(after, before));
            write(root.resolve("domain.json"), domains);
            report.put("domains", domains);

            LatticeSampler.SampledLattice graph = sample(context, scheduler, after, budget, false, baseline.lattice().nodes());
            Map<String, Object> graphInput = describe(graph);
            Map<String, Object> graphChanges = changes(baseline, graph, root.resolve("rules1to3-all-changes.csv"));
            baseline = null;
            write(root.resolve("graph-only-input.json"), graphInput);
            write(root.resolve("rules1to3.json"), graphChanges);
            requireUnchangedDrivers("rules1to3", graphChanges);
            Map<String, Object> graphResult = solve("graph-only", graph, preset, solverSeed, expectedStored, root);
            report.put("graphOnlyInput", graphInput);
            report.put("graphOnly", graphResult);
            report.put("rules1to3Changes", graphChanges);

            LatticeSampler.SampledLattice canonical = sample(context, scheduler, after, budget, true, graph.lattice().nodes());
            Map<String, Object> canonicalInput = describe(canonical);
            Map<String, Object> partitionChanges = changes(graph, canonical, root.resolve("rules4to5-all-changes.csv"));
            graph = null;
            write(root.resolve("canonical-input.json"), canonicalInput);
            write(root.resolve("rules4to5.json"), partitionChanges);
            requireUnchangedDrivers("rules4to5", partitionChanges);
            Map<String, Object> canonicalResult = solve("canonical", canonical, preset, solverSeed, expectedStored, root);
            report.put("canonicalInput", canonicalInput);
            report.put("canonical", canonicalResult);
            report.put("rules4to5Changes", partitionChanges);
            report.put("seaOwnershipReasons", seaReasons(canonical, after, terrain));
            report.put("pinPolicy", "legacy baseline is a hard gate; graph/full identity changes are explained, not rejected");
            report.put("readerSeam", Map.of(
                "joinBoundary", "NOT_MEASURED: requires both stored forms for every discovered ownership boundary",
                "entireTwoNodeFrozenBand", "NOT_MEASURED: outer spline support can include active nodes; zero is not assumed",
                "scope", "this probe checks pins, rule differences and ownership diagnostics, not paired reader acceptance"));
            write(root.resolve("result.json"), report);
            Map<?, ?> ownership = (Map<?, ?>) canonicalResult.get("outputOwnership");
            Map<?, ?> partition = (Map<?, ?>) canonicalResult.get("partition");
            long lost = ((Number) ownership.get("inputOwnedLandWithoutOutputOwned")).longValue();
            long excludedOwned = ((Number) partition.get("ownedLandExcludedNodes")).longValue();
            long edgeEndings = ((Number) partition.get("edgeEndingChannelCount")).longValue();
            System.out.printf("J5_PIN %s baseline=%s graph=%s canonical=%s ownedLost=%d foreignChannels=%s edgeChannels=%d%n", name,
                baselineResult.get("storedHash"), graphResult.get("storedHash"), canonicalResult.get("storedHash"), lost,
                partition.get("foreignEndingChannelCount"), edgeEndings);
            if (lost != 0 || excludedOwned != 0) {
                throw new AssertionError("J5_OWNED_EXCLUSION_STOP: lost output OWNED=" + lost + ", core owned exclusions=" + excludedOwned);
            }
            if (edgeEndings != 0) throw new AssertionError("J5_EDGE_CHANNEL_STOP: " + edgeEndings);
        } finally {
            try { scheduler.closeAndAwait(); } finally { context.close(); }
        }
    }

    private static LatticeSampler.SampledLattice sample(GeneratorContext context, HydrologyScheduler scheduler,
                                                        HydrologyDomainDescriptor descriptor, int budget, boolean canonical,
                                                        int retainedNodes) throws Exception {
        var lattice = PreparationLattice.plan(descriptor.samplingBounds(), descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), budget);
        if (!lattice.enclosed()) throw new AssertionError("The fixed reference became a cut");
        requireHeap(lattice.nodes(), retainedNodes);
        LatticeSampler.GrowthPreflight preflight = (old, next, reclaimable, added) -> requireHeap(next.nodes(), retainedNodes);
        return canonical ? LatticeSampler.sampleCanonicalGrowing(context, lattice, descriptor, scheduler, () -> false, ignored -> {}, budget, preflight)
            : LatticeSampler.sampleGrowing(context, lattice, descriptor.coarseLandMask(), descriptor.coarseSpacing(), descriptor.canonicalAnchorX(),
                descriptor.canonicalAnchorZ(), scheduler, () -> false, ignored -> {}, ignored -> false, budget, preflight);
    }

    private static void requireHeap(int nodes, int retainedNodes) {
        long required = FluvialPreparationService.requiredHeap(nodes) + 14L * retainedNodes;
        if (required > Runtime.getRuntime().maxMemory()) {
            throw new IllegalStateException("Diagnostic lattice plus retained comparison input needs " + required + " declared heap bytes");
        }
    }

    private static Map<String, Object> solve(String phase, LatticeSampler.SampledLattice sample, Preset preset,
                                            int solverSeed, String pin, Path root) throws Exception {
        requireHeap(sample.lattice().nodes(), 0);
        List<Thread> threads = new ArrayList<>();
        try {
            var input = SolveBackends.input(sample.lattice(), sample.sampled(), preset.fluvialErosion(), solverSeed, WORKERS,
                SolveControl.NONE, task -> {
                    Thread thread = new Thread(task, "RTF-J5-" + phase);
                    thread.setPriority(4);
                    thread.setDaemon(true);
                    threads.add(thread);
                    return thread;
                });
            var solved = HydrologySolver.solve(input);
            var result = new LinkedHashMap<String, Object>();
            result.put("storedHash", solved.contentHash);
            result.put("matchesBaselinePin", pin.equals(solved.contentHash));
            result.put("empty", solved.empty);
            result.put("excludedNodes", solved.excludedNodes);
            result.put("outputOwnership", outputOwnership(sample, solved.stored, root.resolve(phase + "-all-lost-owned.csv")));
            Object partition = solved.statistics.get("12_partition");
            result.put("partition", partition == null ? Map.of("present", false, "reason", "no explicit foreign-land input") : partition);
            write(root.resolve(phase + "-result.json"), result);
            System.out.printf("J5_PHASE %s hash=%s excluded=%d empty=%s%n", phase, solved.contentHash, solved.excludedNodes, solved.empty);
            return result;
        } finally {
            for (Thread thread : threads) thread.join();
        }
    }

    private static Map<String, Object> describe(HydrologyDomainDescriptor domain) {
        return Map.of("id", domain.id().value(), "content", Long.toUnsignedString(domain.contentHash(), 16),
            "canonicalX", domain.canonicalAnchorX(), "canonicalZ", domain.canonicalAnchorZ(),
            "coarseSpacing", domain.coarseSpacing(), "coarseNodes", domain.coarseLandMask().length,
            "landBounds", domain.landBounds(), "samplingBounds", domain.samplingBounds(), "algorithmVersion", domain.algorithmVersion());
    }

    private static Map<String, Object> describe(LatticeSampler.SampledLattice sample) throws Exception {
        var data = sample.sampled();
        var out = new LinkedHashMap<String, Object>();
        out.put("lattice", sample.lattice());
        out.put("growthSteps", sample.growthSteps());
        out.put("landNodes", data.landNodes());
        out.put("boundaryMode", data.boundaryMode().name());
        out.put("sampledFingerprintVersion", data.boundaryMode() == HydrologyInput.BoundaryMode.OWNED_DIVIDE ? 2 : 1);
        out.put("sampledHash", SampledInputFingerprint.of(sample.lattice(), data, () -> false).value());
        out.put("elevationHash", hash(data.baseElevation()));
        out.put("kindsHash", hash(data.nodeKind()));
        out.put("ownedHash", hash(data.owned()));
        out.put("erodibilityHash", hash(data.erodibility()));
        out.put("rainHash", hash(data.rain()));
        long[] kindCounts = new long[4], ownedCounts = new long[4];
        for (int n = 0; n < data.nodeKind().length; n++) {
            int kind = data.nodeKind()[n];
            kindCounts[kind]++;
            if (data.owned()[n] != 0) ownedCounts[kind]++;
        }
        Map<String, Long> kinds = new LinkedHashMap<>(), ownedKinds = new LinkedHashMap<>();
        for (byte k = 0; k < kindCounts.length; k++) {
            kinds.put(kind(k), kindCounts[k]);
            ownedKinds.put(kind(k), ownedCounts[k]);
        }
        out.put("kindCounts", kinds);
        out.put("ownedKindCounts", ownedKinds);
        return out;
    }

    private static List<Map<String, Long>> difference(HydrologyDomainDescriptor left, HydrologyDomainDescriptor right) {
        if (left.coarseSpacing() != right.coarseSpacing()) throw new AssertionError("Coarse identity resolution changed");
        List<Map<String, Long>> out = new ArrayList<>();
        long[] other = right.coarseLandMask();
        for (long node : left.coarseLandMask()) {
            if (Arrays.binarySearch(other, node) >= 0) continue;
            long x = HydrologyDomainDescriptor.unpackX(node), z = HydrologyDomainDescriptor.unpackZ(node);
            out.add(Map.of("gridX", x, "gridZ", z, "blockX", x * left.coarseSpacing(), "blockZ", z * left.coarseSpacing()));
        }
        return out;
    }

    private static Map<String, Object> changes(LatticeSampler.SampledLattice before, LatticeSampler.SampledLattice after,
                                               Path csv) throws IOException {
        var old = before.lattice(); var next = after.lattice();
        var left = before.sampled(); var right = after.sampled();
        long matched = 0, added = 0, removed = 0, heights = 0, rocks = 0, rain = 0, kinds = 0, legacyKinds = 0;
        long owned = 0, landGained = 0, landLost = 0, ownedGained = 0, ownedLost = 0;
        long[] transitionCounts = new long[16];
        try (BufferedWriter writer = Files.newBufferedWriter(csv, StandardOpenOption.CREATE_NEW)) {
            writer.write("x,z,beforePresent,afterPresent,beforeKind,afterKind,beforeOwned,afterOwned,beforeBaseBits,afterBaseBits,beforeRockBits,afterRockBits,beforeRainBits,afterRainBits\n");
            for (int b = 0; b < next.nodes(); b++) {
                int x = next.blockX(b % next.width()), z = next.blockZ(b / next.width());
                int a = index(old, x, z);
                if (a < 0) { added++; row(writer, x, z, left, -1, right, b); continue; }
                matched++;
                boolean h = raw(left.baseElevation()[a]) != raw(right.baseElevation()[b]);
                boolean k = raw(left.erodibility()[a]) != raw(right.erodibility()[b]);
                boolean r = raw(left.rain()[a]) != raw(right.rain()[b]);
                boolean node = left.nodeKind()[a] != right.nodeKind()[b];
                boolean own = left.owned()[a] != right.owned()[b];
                if (h) heights++;
                if (k) rocks++;
                if (r) rain++;
                if (node) {
                    kinds++;
                    transitionCounts[left.nodeKind()[a] * 4 + right.nodeKind()[b]]++;
                }
                if (legacyKind(left.nodeKind()[a]) != legacyKind(right.nodeKind()[b])) legacyKinds++;
                if (own) owned++;
                if (left.nodeKind()[a] != HydrologyInput.LAND && right.nodeKind()[b] == HydrologyInput.LAND) landGained++;
                if (left.nodeKind()[a] == HydrologyInput.LAND && right.nodeKind()[b] != HydrologyInput.LAND) landLost++;
                if (left.owned()[a] == 0 && right.owned()[b] != 0) ownedGained++;
                if (left.owned()[a] != 0 && right.owned()[b] == 0) ownedLost++;
                if (h || k || r || node || own) row(writer, x, z, left, a, right, b);
            }
            for (int a = 0; a < old.nodes(); a++) {
                int x = old.blockX(a % old.width()), z = old.blockZ(a / old.width());
                if (index(next, x, z) < 0) { removed++; row(writer, x, z, left, a, right, -1); }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sameLattice", old.equals(next));
        out.put("commonCoordinates", matched);
        out.put("addedCoordinates", added);
        out.put("removedCoordinates", removed);
        out.put("heightChanges", heights);
        out.put("erodibilityChanges", rocks);
        out.put("rainChanges", rain);
        out.put("rawKindChanges", kinds);
        out.put("identityKindChangesForeignNormalizedToOutside", legacyKinds);
        out.put("explicitForeignTagChangesOnly", kinds - legacyKinds);
        Map<String, Long> transitions = new LinkedHashMap<>();
        for (byte a = 0; a < 4; a++) {
            for (byte b = 0; b < 4; b++) {
                if (transitionCounts[a * 4 + b] != 0) transitions.put(kind(a) + "->" + kind(b), transitionCounts[a * 4 + b]);
            }
        }
        out.put("rawKindTransitions", transitions);
        out.put("ownedFlagChanges", owned);
        out.put("landGainedAtCommonCoordinates", landGained);
        out.put("landLostAtCommonCoordinates", landLost);
        out.put("ownedGainedAtCommonCoordinates", ownedGained);
        out.put("ownedLostAtCommonCoordinates", ownedLost);
        out.put("allChangedCoordinatesCsv", csv.getFileName().toString());
        return out;
    }

    private static void requireUnchangedDrivers(String phase, Map<String, Object> changes) {
        for (String key : List.of("heightChanges", "erodibilityChanges", "rainChanges")) {
            if (((Number) changes.get(key)).longValue() != 0) {
                throw new AssertionError("J5_NON_IDENTITY_INPUT_STOP: " + phase + " " + key + "=" + changes.get(key));
            }
        }
    }

    private static int index(PreparationLattice lattice, int x, int z) {
        long col = (long) x - lattice.originX(), row = (long) z - lattice.originZ();
        if (col < 0 || row < 0 || col % lattice.spacing() != 0 || row % lattice.spacing() != 0) return -1;
        col /= lattice.spacing(); row /= lattice.spacing();
        if (col >= lattice.width() || row >= lattice.height()) return -1;
        return (int) row * lattice.width() + (int) col;
    }

    private static void row(BufferedWriter out, int x, int z, LatticeSampler.Sampled left, int a, LatticeSampler.Sampled right, int b)
        throws IOException {
        out.write(x + "," + z + "," + (a >= 0 ? 1 : 0) + "," + (b >= 0 ? 1 : 0) + ","
            + (a < 0 ? "" : left.nodeKind()[a]) + "," + (b < 0 ? "" : right.nodeKind()[b]) + ","
            + (a < 0 ? "" : left.owned()[a]) + "," + (b < 0 ? "" : right.owned()[b]) + ","
            + (a < 0 ? "" : bits(left.baseElevation()[a])) + "," + (b < 0 ? "" : bits(right.baseElevation()[b])) + ","
            + (a < 0 ? "" : bits(left.erodibility()[a])) + "," + (b < 0 ? "" : bits(right.erodibility()[b])) + ","
            + (a < 0 ? "" : bits(left.rain()[a])) + "," + (b < 0 ? "" : bits(right.rain()[b])) + "\n");
    }

    private static Map<String, Integer> seaReasons(LatticeSampler.SampledLattice sample, HydrologyDomainDescriptor descriptor,
                                                   TerrainSurfaceSampler terrain) {
        var lattice = sample.lattice(); var data = sample.sampled();
        byte[] ring = InputRules.ownership(data.nodeKind(), lattice.width(), lattice.height(), NodeKindBuilder.ringNodes(lattice.spacing()));
        var geometry = new LandmassOwnership(descriptor, terrain, () -> false);
        int other = 0, far = 0;
        for (int n = 0; n < ring.length; n++) {
            if (ring[n] == 0 || data.owned()[n] != 0 || data.nodeKind()[n] != HydrologyInput.OCEAN) continue;
            if (geometry.siteRegionOwns(lattice.blockX(n % lattice.width()), lattice.blockZ(n / lattice.width()))) far++; else other++;
        }
        return Map.of("clearedByOtherNearestCoarse", other, "clearedBy768Limit", far);
    }

    private static Map<String, Object> outputOwnership(LatticeSampler.SampledLattice sample, StoredForm stored, Path csv)
        throws IOException {
        var lattice = sample.lattice(); var data = sample.sampled();
        long lost = 0, outside = 0, ownedOutside = 0, total = 0;
        try (BufferedWriter writer = Files.newBufferedWriter(csv, StandardOpenOption.CREATE_NEW)) {
            writer.write("x,z,inputKind,inputOwned,outputFlags\n");
            for (int n = 0; n < data.owned().length; n++) {
                if (data.nodeKind()[n] != HydrologyInput.LAND || data.owned()[n] == 0) continue;
                total++;
                int x = n % lattice.width(), z = n / lattice.width();
                var tile = stored.tiles[(z / StoredForm.TILE) * stored.header.tilesX + x / StoredForm.TILE];
                int flags = tile == null ? 0 : tile.flags[(z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE
                    + x % StoredForm.TILE + StoredForm.APRON_LO] & 255;
                boolean frozenFlag = (flags & StoredForm.OUTSIDE) != 0;
                if (frozenFlag) outside++;
                if ((flags & StoredForm.OWNED) != 0) {
                    if (frozenFlag) ownedOutside++;
                } else {
                    lost++;
                    writer.write(lattice.blockX(x) + "," + lattice.blockZ(z) + "," + data.nodeKind()[n] + "," + data.owned()[n] + "," + flags + "\n");
                }
            }
        }
        return Map.of("inputOwnedLandNodes", total, "inputOwnedLandWithoutOutputOwned", lost,
            "inputOwnedLandWithOutputOutside", outside, "inputOwnedLandWithOutputOwnedAndOutside", ownedOutside,
            "allLostOwnedCsv", csv.getFileName().toString());
    }

    private static String kind(byte value) {
        return switch (value) {
            case HydrologyInput.OCEAN -> "OCEAN";
            case HydrologyInput.LAND -> "LAND";
            case HydrologyInput.OUTSIDE -> "OUTSIDE";
            case HydrologyInput.FOREIGN_LAND -> "FOREIGN_LAND";
            default -> throw new IllegalArgumentException("Unknown node kind " + value);
        };
    }

    private static byte legacyKind(byte kind) { return kind == HydrologyInput.FOREIGN_LAND ? HydrologyInput.OUTSIDE : kind; }
    private static int raw(float value) { return Float.floatToRawIntBits(value); }
    private static String bits(float value) { return Integer.toUnsignedString(raw(value), 16); }

    private static String hash(float[] values) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        var buffer = ByteBuffer.allocate(65536);
        buffer.putInt(values.length);
        for (float value : values) {
            if (buffer.remaining() < 4) { digest.update(buffer.array(), 0, buffer.position()); buffer.clear(); }
            buffer.putInt(raw(value));
        }
        digest.update(buffer.array(), 0, buffer.position());
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String hash(byte[] values) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        digest.update(ByteBuffer.allocate(4).putInt(values.length).array());
        digest.update(values);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void write(Path path, Object value) throws IOException {
        try (var writer = Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW)) {
            new GsonBuilder().setPrettyPrinting().create().toJson(value, writer);
        }
    }
}
