package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
import java.util.Objects;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.HolderGetter;
import com.mojang.serialization.JsonOps;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationWork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Manual, read-only D10 evidence probe. It never changes a connectivity rule or an acceptance threshold. */
public final class StageJ10DivideProbe {
    private static final String REFERENCE_BASE = "a9de8118790d206c29509acd6f03d0d37444b260";
    private static final int COARSE = 256, FINE = 16, RADIUS = 768;
    private static final int NEAREST_SEARCH_BOUND = 8192;
    private static final int[][] FOUR = {{0, -1}, {-1, 0}, {1, 0}, {0, 1}};
    private static final Gson GSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();

    private StageJ10DivideProbe() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 3) throw new IllegalArgumentException(usage());
        boolean solve = false, larger = false;
        for (int i = 3; i < args.length; i++) {
            if (args[i].equals("--solve") && !solve) solve = true;
            else if (args[i].equals("--larger-windows") && !larger) larger = true;
            else throw new IllegalArgumentException(usage());
        }
        String configuredRoot = System.getProperty("rtf.probe.workRoot");
        if (configuredRoot == null || configuredRoot.isBlank()) {
            System.err.println("StageJ10DivideProbe skipped: set -Drtf.probe.workRoot to the directory its output must stay below; there is no default.");
            return;
        }
        Path input = Path.of(args[0]).toAbsolutePath().normalize();
        JsonObject row = readOneRow(input);
        List<Ending> endings = readEndings(row);
        Path requested = Path.of(args[2]).toAbsolutePath().normalize();
        Path parent = requested.getParent().toRealPath();
        if (!parent.startsWith(Path.of(configuredRoot).toRealPath())) throw new IllegalArgumentException("Output must be below the configured rtf.probe.workRoot");
        Path root = Files.createDirectory(parent.resolve(requested.getFileName()));
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("referenceBase", REFERENCE_BASE);
        report.put("input", input.toString());
        report.put("inputSha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(input))));
        report.put("caseId", row.get("caseId").getAsString());
        report.put("sourceForeignEndingCount", endings.size());
        report.put("referenceRule", Map.of("coarseNeighbors", 4, "localNeighbors", 4, "coarseSpacing", COARSE,
            "fineSpacing", FINE, "windowRadius", RADIUS, "diagonalRejectedBeforeLocalCheck", true,
            "diagonalStraightShortcut", "NEVER_USED_AS_A_FOUR_NEIGHBOUR_PROOF"));
        report.put("scope", "A9 rule is an explicit reference, not reflection of future private implementations. Fresh public classifications are reported separately.");
        write(root.resolve("request.json"), report);
        try {
            run(row, endings, args[1], root, solve, larger, report);
            write(root.resolve("summary.json"), report);
        } catch (Exception | AssertionError failure) {
            report.put("status", "INCOMPLETE");
            report.put("failure", Map.of("type", failure.getClass().getName(), "message", String.valueOf(failure.getMessage())));
            write(root.resolve("summary.json"), report);
            throw failure;
        }
    }

    private static String usage() {
        return "StageJ10DivideProbe <one-row-census.jsonl> <owner-preset.json|-> <fresh-outdir> [--solve] [--larger-windows]";
    }

    private static void run(JsonObject row, List<Ending> endings, String ownerJson, Path root, boolean solve, boolean larger,
                            Map<String, Object> report) throws Exception {
        TestContexts.bootstrapMinecraft();
        Preset preset;
        String presetName = row.get("preset").getAsString();
        if (presetName.equals("owner")) {
            try (var reader = Files.newBufferedReader(Path.of(ownerJson))) {
                preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
            }
        } else if (presetName.equals("default")) preset = TestContexts.preset();
        else throw new IllegalArgumentException("Unknown census preset " + presetName);
        long seed = row.get("seed").getAsBigDecimal().longValueExact();
        FluvialQuality quality = FluvialQuality.valueOf(row.get("quality").getAsString());
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        preset.fluvialErosion().quality = quality;
        HolderGetter<Noise> noises = TestContexts.noise(preset);
        var context = GeneratorContext.makeUncached(preset, noises, (int) seed, TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT, null);
        try {
            var sampler = new TerrainSampleMemo(TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()), IslandDomainResolver.DEFAULT_MEMO_CAPACITY);
            var request = IslandDomainResolver.Request.create(seed, IslandDomainFingerprint.from(preset), integer(row, "x"), integer(row, "z"), sampler);
            var scope = new CanonicalLandmassResolver().scope(request);
            var original = scope.resolveDetailed(integer(row, "x"), integer(row, "z"));
            if (!(original instanceof CanonicalLandmassResolver.Owned owned)) throw new IllegalStateException("Census origin no longer resolves owned: " + original);
            HydrologyDomainDescriptor primary = owned.descriptor();
            report.put("actualPrimary", describe(primary));
            requireEqual(row, "newDomainId", primary.id().value());
            requireEqual(row, "newDescriptorContentHash", HexFormat.of().toHexDigits(primary.contentHash()));
            if (row.has("newIdentityNodes") && integer(row, "newIdentityNodes") != primary.coarseLandMask().length) {
                throw new IllegalStateException("Primary identity node count differs from the census");
            }
            LandmassPreparation.Computed computed = null;
            if (solve) {
                if (!row.has("newStoredHash") || row.get("newStoredHash").isJsonNull()) {
                    throw new IllegalArgumentException("--solve requires the census newStoredHash for verification");
                }
                var preparation = new LandmassPreparation(preset, noises, seed);
                var planning = preparation.plan(primary, new LandmassPreparation.Named(quality));
                if (!(planning instanceof LandmassPreparation.Plan plan)) throw new IllegalStateException("Public planning did not succeed: " + planning);
                var outcome = preparation.compute(plan, PreparationWork.fixed(16, 4, () -> false));
                if (!(outcome instanceof LandmassPreparation.Computed result)) throw new IllegalStateException("Public compute did not succeed: " + outcome);
                computed = result;
                report.put("actualStoredHash", result.storedFormHash().value());
                report.put("actualInputHash", result.inputContentHash().value());
                requireEqual(row, "newStoredHash", result.storedFormHash().value());
                requireEqual(row, "newInputHash", result.inputContentHash().value());
                verifyEndings(endings, result);
                report.put("storedHashVerification", "MATCHED");
                report.put("publicGeometryStructure", "Computed.vectors() is ChannelVectors indexed by STREAM. Reach IDs occur in 12_partition only; no public reach-only vertex slice exists.");
            } else report.put("storedHashVerification", "NOT_RUN_WITHOUT_SOLVE");
            Geometry geometry = Geometry.parse(row.get("newGeometry").getAsString());
            Analyzer analyzer = new Analyzer(sampler, scope, primary, computed);
            List<Map<String, Object>> analyses = new ArrayList<>();
            for (Ending ending : endings) {
                Path directory = Files.createDirectory(root.resolve("reach-" + ending.reach));
                AvailablePath path = computed == null ? AvailablePath.terminalOnly() : streamPath(computed.vectors(), ending.stream, directory);
                analyses.add(analyze(analyzer, primary, ending, geometry, path, directory, larger));
            }
            report.put("endings", analyses);
            report.put("status", "EVIDENCE_COMPLETE_WITH_DECLARED_PATH_SCOPE; NO_RULE_OR_THRESHOLD_CHANGE");
            report.put("limitations", List.of(
                "Without --solve, only the census terminal routing link is known; the actual drawn river polyline is NOT_MEASURED.",
                "With --solve, the verified complete stored stream is used, not an invented reach-only polyline. Upstream stream portions may naturally lie outside a local connection window.",
                "The reported outlet may be owned frozen support. Distinct neighbors are sought only within its two solver-node band and the up/out fixed-16 corner samples.",
                "No path inside a bounded window does not prove global disconnection. Larger windows, when requested, are diagnostic only.",
                "Whole-islet assigned coarse sites and query-nearest coarse sites remain distinct; no automatic diagonal root-cause verdict is made."));
        } finally { context.close(); }
    }

    private static Map<String, Object> analyze(Analyzer analyzer, HydrologyDomainDescriptor primary, Ending ending, Geometry geometry,
                                               AvailablePath path, Path root, boolean larger) throws IOException {
        Observation upstream = analyzer.inspect(ending.upstreamX, ending.upstreamZ);
        Observation outlet = analyzer.inspect(ending.outletX, ending.outletZ);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("censusEnding", ending);
        report.put("upstream", upstream.describe());
        report.put("outlet", outlet.describe());
        report.put("pathSource", path.source);
        report.put("storedPolylineVertexCount", path.vertices.size());
        report.put("nearPathAnnotationDistanceBlocks", FINE);
        report.put("reportedPrimaryOwnsFreshUpstream", upstream.owner != null && upstream.owner.id().equals(primary.id()));
        report.put("reportedPrimaryOwnsFreshOutlet", outlet.owner != null && outlet.owner.id().equals(primary.id()));
        report.put("terminalLinkHasFreshOwnerChange", upstream.owner != null && outlet.owner != null && !upstream.owner.id().equals(outlet.owner.id()));
        var candidates = new LinkedHashMap<String, Observation>();
        HydrologyDomainDescriptor aOwner = upstream.owner == null ? primary : upstream.owner;
        report.put("aOwnerSource", upstream.owner == null ? "RECORDED_PRIMARY_NOT_UPSTREAM_CLASSIFICATION" : "ACTUAL_UPSTREAM_RESOLUTION");
        candidate(candidates, aOwner, outlet, ending);
        List<Long> corners = new ArrayList<>();
        Map<String, Long> fineSamples = new LinkedHashMap<>();
        if (upstream.fineSample != null) fineSamples.put("UPSTREAM_SELECTED_FINE", upstream.fineSample);
        if (outlet.fineSample != null) fineSamples.put("OUTLET_SELECTED_FINE", outlet.fineSample);
        try (BufferedWriter writer = Files.newBufferedWriter(root.resolve("up-out-corners.csv"), StandardOpenOption.CREATE_NEW)) {
            writer.write(pointHeader());
            for (Observation point : List.of(upstream, outlet)) {
                String role = point == upstream ? "UPSTREAM_CORNER" : "OUTLET_CORNER";
                int cornerIndex = 0;
                for (long corner : corners(point.x, point.z)) {
                    corners.add(corner);
                    fineSamples.put(role + "_" + cornerIndex++, corner);
                    Observation observed = analyzer.inspect(HydrologyDomainDescriptor.unpackX(corner), HydrologyDomainDescriptor.unpackZ(corner));
                    writer.write(pointRow(role, observed));
                    candidate(candidates, aOwner, observed, ending);
                }
            }
        }
        try (BufferedWriter writer = Files.newBufferedWriter(root.resolve("outlet-frozen-band-neighborhood.csv"), StandardOpenOption.CREATE_NEW)) {
            writer.write(pointHeader());
            for (int dz = -HydrologySolver.FROZEN_BAND; dz <= HydrologySolver.FROZEN_BAND; dz++) {
                for (int dx = -HydrologySolver.FROZEN_BAND; dx <= HydrologySolver.FROZEN_BAND; dx++) {
                    int x = Math.toIntExact((long) ending.outletX + (long) dx * geometry.spacing);
                    int z = Math.toIntExact((long) ending.outletZ + (long) dz * geometry.spacing);
                    Observation observed = analyzer.inspect(x, z);
                    writer.write(pointRow("OUTLET_SOLVER_NEIGHBORHOOD", observed));
                    candidate(candidates, aOwner, observed, ending);
                }
            }
        }
        if (upstream.assignedCoarse != null && outlet.assignedCoarse != null) {
            report.put("assignedTerminalPair", pair(analyzer, new Pair(upstream.assignedCoarse, outlet.assignedCoarse), ending, path, corners, fineSamples,
                Files.createDirectory(root.resolve("assigned-terminal-pair")), larger));
        } else report.put("assignedTerminalPair", Map.of("status", "NOT_APPLICABLE_WITHOUT_TWO_COARSE_ASSIGNMENTS"));
        List<Map<String, Object>> neighbors = new ArrayList<>();
        int ordinal = 0;
        for (Observation b : candidates.values()) {
            Map<String, Object> neighbor = new LinkedHashMap<>();
            neighbor.put("actualBPoint", b.describe());
            neighbor.put("aDescriptor", describe(aOwner));
            neighbor.put("bDescriptor", describe(b.owner));
            Path directory = Files.createDirectory(root.resolve("neighbor-" + (++ordinal)));
            Map<String, Long> neighborSamples = new LinkedHashMap<>(fineSamples);
            if (b.fineSample != null) neighborSamples.put("ACTUAL_B_POINT_SELECTED_FINE", b.fineSample);
            int cornerIndex = 0;
            for (long corner : corners(b.x, b.z)) neighborSamples.put("ACTUAL_B_POINT_CORNER_" + cornerIndex++, corner);
            Pair assigned = upstream.assignedCoarse != null && b.assignedCoarse != null ? new Pair(upstream.assignedCoarse, b.assignedCoarse) : null;
            if (assigned != null) neighbor.put("assignedPair", pair(analyzer, assigned, ending, path, corners, neighborSamples,
                Files.createDirectory(directory.resolve("assigned")), larger));
            if (aOwner.canonicalKind().orElseThrow() == LandmassKind.COARSE && b.owner.canonicalKind().orElseThrow() == LandmassKind.COARSE
                && (assigned == null || adjacency(assigned).equals("NEITHER"))) {
                Pair closest = nearestMaskPair(aOwner, b.owner, ending, directory, neighbor);
                if (closest != null) neighbor.put("nearestEightAdjacentMaskPair", pair(analyzer, closest, ending, path, corners, neighborSamples,
                    Files.createDirectory(directory.resolve("nearest-eight-adjacent")), larger));
            } else neighbor.put("maskPairSearch", "NOT_NEEDED_FOR_ADJACENT_ASSIGNMENTS_OR_NOT_APPLICABLE_TO_FINE_ONLY_IDENTITY");
            neighbors.add(neighbor);
        }
        report.put("distinctNeighborCandidates", neighbors);
        if (neighbors.isEmpty()) report.put("neighborStatus", "NO_DISTINCT_OWNER_IN_THE_BOUNDED_NEIGHBORHOOD_OR_CORNERS; DO_NOT_INVENT_A_DIAGONAL_CAUSE");
        report.put("rootCauseAssessment", "FACTS_ONLY: inspect whole-islet/fine-sample assignments as well as coarse adjacency and the independent local path");
        write(root.resolve("summary.json"), report);
        return report;
    }

    private static void candidate(Map<String, Observation> candidates, HydrologyDomainDescriptor a, Observation point, Ending ending) {
        if (point.owner == null || point.owner.id().equals(a.id())) return;
        String id = point.owner.id().value();
        Observation previous = candidates.get(id);
        if (previous == null || square(point.x - (double) ending.outletX, point.z - (double) ending.outletZ)
            < square(previous.x - (double) ending.outletX, previous.z - (double) ending.outletZ)) candidates.put(id, point);
    }

    private static Pair nearestMaskPair(HydrologyDomainDescriptor a, HydrologyDomainDescriptor b, Ending ending, Path root,
                                         Map<String, Object> report) throws IOException {
        var other = new LongOpenHashSet(b.coarseLandMask());
        Pair best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        long count = 0;
        double cx = (ending.upstreamX + (double) ending.outletX) / 2, cz = (ending.upstreamZ + (double) ending.outletZ) / 2;
        try (BufferedWriter writer = Files.newBufferedWriter(root.resolve("all-cross-owner-eight-adjacent-coarse-pairs.csv"), StandardOpenOption.CREATE_NEW)) {
            writer.write("aGridX,aGridZ,bGridX,bGridZ,adjacency,crossingToSegmentDistanceSquared\n");
            for (long node : a.coarseLandMask()) {
                int x = HydrologyDomainDescriptor.unpackX(node), z = HydrologyDomainDescriptor.unpackZ(node);
                for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                    if (dx == 0 && dz == 0) continue;
                    long xx = (long) x + dx, zz = (long) z + dz;
                    if (xx != (int) xx || zz != (int) zz) continue;
                    long next = HydrologyDomainDescriptor.pack((int) xx, (int) zz);
                    if (!other.contains(next)) continue;
                    Pair pair = new Pair(node, next);
                    double distance = segmentDistanceSquared(cx, cz, blockX(node), blockZ(node), blockX(next), blockZ(next));
                    writer.write(x + "," + z + "," + xx + "," + zz + "," + adjacency(pair) + "," + distance + "\n");
                    count++;
                    if (best == null || distance < bestDistance || distance == bestDistance && compare(pair, best) < 0) {
                        best = pair; bestDistance = distance;
                    }
                }
            }
        }
        report.put("maskPairSearch", Map.of("crossOwnerAdjacentPairs", count, "criterion", "minimum squared distance from terminal-link midpoint to coarse-center segment; signed (a.x,a.z,b.x,b.z) ties",
            "status", best == null ? "NO_EIGHT_ADJACENT_PAIR_EXISTS_BETWEEN_THESE_MASKS" : "FOUND"));
        return best;
    }

    private static Map<String, Object> pair(Analyzer analyzer, Pair pair, Ending ending, AvailablePath path, List<Long> corners, Map<String, Long> fineSamples,
                                            Path root, boolean larger) throws IOException {
        Map<String, Object> report = new LinkedHashMap<>();
        String adjacency = adjacency(pair);
        report.put("a", site(pair.a)); report.put("b", site(pair.b)); report.put("adjacency", adjacency);
        report.put("sameSite", pair.a == pair.b);
        Map<String, Object> baseline = window(analyzer, pair, ending, path, corners, fineSamples, RADIUS, root.resolve("radius-768"), null);
        report.put("originalWindow", baseline);
        report.put("referenceCoarseStep", adjacency.equals("FOUR") ? "ENUMERATED; ORTHOGONAL_SHORTCUT_THEN_FOUR_NEIGHBOUR_FLOOD"
            : adjacency.equals("DIAGONAL_EIGHT") ? "REJECTED_BEFORE_LOCAL_CHECK_BY_A9_FOUR_COARSE_NEIGHBORS" : "NOT_A_DIRECT_COARSE_NEIGHBOR_STEP");
        List<Map<String, Object>> additional = new ArrayList<>();
        if (larger && Boolean.FALSE.equals(baseline.get("bfsConnected"))) {
            Bounds original = bounds(pair, RADIUS);
            for (int radius : new int[] {1024, 1536}) additional.add(window(analyzer, pair, ending, path, corners, fineSamples, radius,
                root.resolve("diagnostic-radius-" + radius), original));
        }
        report.put("largerWindowsDiagnosticOnly", additional);
        report.put("largerWindowStatus", !larger ? "NOT_REQUESTED" : additional.isEmpty() ? "NOT_RUN_ORIGINAL_NOT_MEASURED_DISCONNECTED" : "MEASURED_NOT_AN_ACCEPTANCE_CHANGE");
        return report;
    }

    private static Map<String, Object> window(Analyzer analyzer, Pair pair, Ending ending, AvailablePath path, List<Long> corners, Map<String, Long> fineSamples,
                                              int radius, Path stem, Bounds original) throws IOException {
        Bounds bounds = bounds(pair, radius);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("radiusBlocks", radius); result.put("bounds", bounds); result.put("gridSpacing", FINE);
        result.put("rule", "intersection of the two radius squares, aligned to the world 16-grid; independent cardinal-only BFS");
        result.put("pathAnnotationSource", path.source);
        if (bounds.minX > bounds.maxX || bounds.minZ > bounds.maxZ) {
            result.put("status", "EMPTY_WINDOW"); result.put("bfsConnected", null); return result;
        }
        int width = (bounds.maxX - bounds.minX) / FINE + 1, height = (bounds.maxZ - bounds.minZ) / FINE + 1;
        Raw[] raw = new Raw[Math.multiplyExact(width, height)];
        for (int i = 0; i < raw.length; i++) raw[i] = analyzer.raw(bounds.minX + (i % width) * FINE, bounds.minZ + (i / width) * FINE);
        long startSite = NearestCoarseLand.compareSigned(pair.a, pair.b) <= 0 ? pair.a : pair.b;
        long targetSite = startSite == pair.a ? pair.b : pair.a;
        int start = index(bounds, width, blockX(startSite), blockZ(startSite));
        int target = index(bounds, width, blockX(targetSite), blockZ(targetSite));
        result.put("searchStart", site(startSite)); result.put("searchTarget", site(targetSite));
        boolean applicable = start >= 0 && target >= 0 && raw[start].land && raw[target].land;
        int[] parent = new int[raw.length], queue = new int[raw.length];
        Arrays.fill(parent, -1);
        boolean[] visited = new boolean[raw.length], onPath = new boolean[raw.length];
        int tail = 0;
        if (applicable) {
            visited[start] = true; queue[tail++] = start;
            for (int head = 0; head < tail; head++) {
                int node = queue[head], x = node % width, z = node / width;
                for (int[] step : FOUR) {
                    int nx = x + step[0], nz = z + step[1];
                    if (nx < 0 || nz < 0 || nx >= width || nz >= height) continue;
                    int next = nz * width + nx;
                    if (!visited[next] && raw[next].land) { visited[next] = true; parent[next] = node; queue[tail++] = next; }
                }
            }
        }
        boolean[] fromTarget = new boolean[raw.length];
        int targetTail = 0;
        if (applicable) {
            fromTarget[target] = true; queue[targetTail++] = target;
            for (int head = 0; head < targetTail; head++) {
                int node = queue[head], x = node % width, z = node / width;
                for (int[] step : FOUR) {
                    int nx = x + step[0], nz = z + step[1];
                    if (nx < 0 || nz < 0 || nx >= width || nz >= height) continue;
                    int next = nz * width + nx;
                    if (!fromTarget[next] && raw[next].land) { fromTarget[next] = true; queue[targetTail++] = next; }
                }
            }
        }
        boolean[] fromA = startSite == pair.a ? visited : fromTarget;
        boolean[] fromB = startSite == pair.a ? fromTarget : visited;
        boolean connected = applicable && visited[target];
        List<Integer> reversePath = new ArrayList<>();
        if (connected) for (int node = target; node >= 0; node = parent[node]) { reversePath.add(node); onPath[node] = true; }
        boolean reachedBoundary = false, pathBoundary = false, leavesOriginal = false, aBoundary = false, bBoundary = false;
        for (int i = 0; i < raw.length; i++) {
            boolean boundary = i % width == 0 || i % width == width - 1 || i < width || i >= raw.length - width;
            reachedBoundary |= visited[i] && boundary; pathBoundary |= onPath[i] && boundary;
            aBoundary |= fromA[i] && boundary; bBoundary |= fromB[i] && boundary;
            if (original != null && onPath[i] && !original.contains(bounds.minX + i % width * FINE, bounds.minZ + i / width * FINE)) leavesOriginal = true;
        }
        Integer firstFailedStep = null;
        Map<String, Object> firstFailed = null;
        if (adjacency(pair).equals("FOUR")) {
            int dx = Integer.signum(blockX(targetSite) - blockX(startSite)) * FINE;
            int dz = Integer.signum(blockZ(targetSite) - blockZ(startSite)) * FINE;
            for (int step = 1; step < COARSE / FINE; step++) {
                int x = blockX(startSite) + dx * step, z = blockZ(startSite) + dz * step;
                Raw point = analyzer.raw(x, z);
                if (!point.land) { firstFailedStep = step; firstFailed = point.describe(x, z); break; }
            }
            result.put("orthogonalShortcut", Map.of("allInteriorSamplesLand", firstFailedStep == null, "interiorSamples", COARSE / FINE - 1));
            result.put("orthogonalFirstFailedStep", firstFailedStep);
            result.put("orthogonalFirstFailedSample", firstFailed);
        } else result.put("orthogonalShortcut", Map.of("status", "NOT_APPLICABLE; diagonal straight sampling is not a four-neighbour proof"));
        Path samples = Path.of(stem + "-all-points.csv"), route = Path.of(stem + "-four-neighbor-path.csv");
        var cornerSet = new LongOpenHashSet();
        for (long point : corners) cornerSet.add(point);
        String[] markers = new String[raw.length];
        List<Map<String, Object>> markedSamples = new ArrayList<>();
        for (var entry : fineSamples.entrySet()) {
            int x = HydrologyDomainDescriptor.unpackX(entry.getValue()), z = HydrologyDomainDescriptor.unpackZ(entry.getValue());
            int node = index(bounds, width, x, z);
            Map<String, Object> marked = new LinkedHashMap<>();
            marked.put("role", entry.getKey()); marked.put("raw", analyzer.raw(x, z).describe(x, z)); marked.put("insideWindow", node >= 0);
            marked.put("reachableFromPairA", applicable && node >= 0 ? fromA[node] : null);
            marked.put("reachableFromPairB", applicable && node >= 0 ? fromB[node] : null);
            markedSamples.add(marked);
            if (node >= 0) markers[node] = markers[node] == null ? entry.getKey() : markers[node] + ";" + entry.getKey();
        }
        long nearPolylineLand = 0, nearPolylineSea = 0, nearLinkLand = 0, nearLinkSea = 0;
        try (BufferedWriter writer = Files.newBufferedWriter(samples, StandardOpenOption.CREATE_NEW)) {
            writer.write("x,z,land,continentEdge,height,shallowOcean,water,continentCellX,continentCellZ,reachableFromPairA,reachableFromPairB,onFourNeighborPath,upOrOutCorner,selectedFineSampleRoles,terminalLinkDistance,nearTerminalLink,storedPolylineDistance,nearStoredPolyline\n");
            for (int i = 0; i < raw.length; i++) {
                int x = bounds.minX + (i % width) * FINE, z = bounds.minZ + (i / width) * FINE;
                double link = Math.sqrt(segmentDistanceSquared(x, z, ending.upstreamX, ending.upstreamZ, ending.outletX, ending.outletZ));
                double polyline = path.distance(x, z);
                if (link <= FINE) { if (raw[i].land) nearLinkLand++; else nearLinkSea++; }
                if (!Double.isNaN(polyline) && polyline <= FINE) { if (raw[i].land) nearPolylineLand++; else nearPolylineSea++; }
                writer.write(x + "," + z + "," + raw[i].csv() + "," + (applicable ? fromA[i] : "") + "," + (applicable ? fromB[i] : "") + "," + onPath[i] + ","
                    + cornerSet.contains(HydrologyDomainDescriptor.pack(x, z)) + "," + csv(markers[i] == null ? "" : markers[i]) + "," + link + "," + (link <= FINE) + ","
                    + (Double.isNaN(polyline) ? "" : polyline) + "," + (Double.isNaN(polyline) ? "" : polyline <= FINE) + "\n");
            }
        }
        try (BufferedWriter writer = Files.newBufferedWriter(route, StandardOpenOption.CREATE_NEW)) {
            writer.write("step,x,z,onWindowBoundary,outsideOriginal768Window\n");
            for (int step = 0; step < reversePath.size(); step++) {
                int node = reversePath.get(reversePath.size() - 1 - step), x = bounds.minX + node % width * FINE, z = bounds.minZ + node / width * FINE;
                writer.write(step + "," + x + "," + z + "," + (x == bounds.minX || x == bounds.maxX || z == bounds.minZ || z == bounds.maxZ)
                    + "," + (original != null && !original.contains(x, z)) + "\n");
            }
        }
        result.put("status", applicable ? "MEASURED" : "NOT_RUN_ENDPOINT_OUTSIDE_WINDOW_OR_NOT_LAND");
        result.put("bfsConnected", applicable ? connected : null);
        result.put("sampledGridNodes", raw.length); result.put("reachableLandNodes", applicable ? tail : null);
        result.put("reachableFromPairANodes", applicable ? startSite == pair.a ? tail : targetTail : null);
        result.put("reachableFromPairBNodes", applicable ? startSite == pair.a ? targetTail : tail : null);
        result.put("reachablePairATouchesWindowBoundary", applicable ? aBoundary : null);
        result.put("reachablePairBTouchesWindowBoundary", applicable ? bBoundary : null);
        result.put("markedFineSamples", markedSamples);
        result.put("fullReachableComponentTouchesWindowBoundary", applicable ? reachedBoundary : null);
        result.put("selectedShortestPathTouchesWindowBoundary", connected ? pathBoundary : null);
        result.put("selectedPathNodes", connected ? reversePath.size() : null);
        result.put("largerPathLeavesOriginalWindow", original != null && connected ? leavesOriginal : null);
        result.put("nearTerminalLinkLandSamples", nearLinkLand); result.put("nearTerminalLinkSeaSamples", nearLinkSea);
        result.put("nearStoredPolylineLandSamples", path.vertices.isEmpty() ? null : nearPolylineLand);
        result.put("nearStoredPolylineSeaSamples", path.vertices.isEmpty() ? null : nearPolylineSea);
        result.put("allPointsCsv", samples.getFileName().toString()); result.put("fourNeighborPathCsv", route.getFileName().toString());
        result.put("reachabilityScope", "Full component reachable inside this window, not the old early-return traversal count; disconnection is window-bounded");
        return result;
    }

    private static final class Analyzer {
        final TerrainSurfaceSampler sampler;
        final CanonicalLandmassResolver.Scope scope;
        final NearestCoarseLand nearest;
        final Long witness;
        final LandmassPreparation.Computed computed;
        final Long2ObjectOpenHashMap<Observation> points = new Long2ObjectOpenHashMap<>();
        final TerrainSurfaceSampler.Sample scratch = new TerrainSurfaceSampler.Sample();

        Analyzer(TerrainSurfaceSampler sampler, CanonicalLandmassResolver.Scope scope, HydrologyDomainDescriptor primary,
                 LandmassPreparation.Computed computed) {
            this.sampler = sampler; this.scope = scope; this.computed = computed;
            this.nearest = new NearestCoarseLand(COARSE, sampler, () -> false);
            long[] mask = primary.coarseLandMask();
            this.witness = primary.canonicalKind().orElseThrow() == LandmassKind.COARSE ? mask[mask.length / 2] : null;
        }
        Raw raw(int x, int z) {
            sampler.sample(x, z, scratch);
            return new Raw(scratch.land(), scratch.continentEdge(), scratch.height(), scratch.shallowOcean(), scratch.water(),
                scratch.continentCellX(), scratch.continentCellZ());
        }
        Observation inspect(int x, int z) {
            long key = HydrologyDomainDescriptor.pack(x, z);
            Observation cached = points.get(key);
            if (cached != null) return cached;
            Raw raw = raw(x, z);
            Long fine = raw.land ? scope.fineSampleForKnownLand(x, z) : null;
            CanonicalLandmassResolver.Classification classification = raw.land ? scope.classifyKnownLand(x, z) : null;
            Long assigned = classification instanceof CanonicalLandmassResolver.CoarseOwned coarse ? coarse.coarseSite() : null;
            FineLandComponents.ClosedIslet closed = classification instanceof CanonicalLandmassResolver.CoarseOwned coarse ? coarse.attachedClosedIslet()
                : classification instanceof CanonicalLandmassResolver.FineOwned owned ? owned.closed()
                : classification instanceof CanonicalLandmassResolver.Unowned unowned ? unowned.closed() : null;
            HydrologyDomainDescriptor descriptor = null;
            String resolution;
            try {
                var resolved = scope.resolveDetailed(x, z);
                resolution = resolved.getClass().getSimpleName();
                if (resolved instanceof CanonicalLandmassResolver.Owned owned) descriptor = owned.descriptor();
                if (resolved instanceof CanonicalLandmassResolver.Incomplete incomplete) resolution += ":" + incomplete.reason();
            } catch (LandmassLimitException failure) { resolution = "WORLD_REFUSAL:" + failure.getMessage(); }
            Long queryNearest;
            if (witness != null) queryNearest = nearest.nearest(x, z, witness);
            else {
                var within = nearest.nearestWithin(x, z, NEAREST_SEARCH_BOUND);
                queryNearest = within.isPresent() ? within.getAsLong() : null;
            }
            String kind = classification == null ? "NOT_LAND" : classification instanceof CanonicalLandmassResolver.CoarseOwned
                ? closed != null ? "COARSE_WHOLE_ISLET" : fine == null ? "COARSE_SUB16_FALLBACK" : "COARSE_CONNECTED"
                : classification instanceof CanonicalLandmassResolver.FineOwned ? "FINE_ONLY"
                : classification instanceof CanonicalLandmassResolver.Unowned ? "UNOWNED"
                : "INCOMPLETE:" + ((CanonicalLandmassResolver.Incomplete) classification).reason();
            Observation result = new Observation(x, z, raw, kind, resolution, assigned, queryNearest, fine, closed, descriptor,
                computed == null ? null : storedFlags(computed, x, z));
            points.put(key, result);
            return result;
        }
    }

    private record Raw(boolean land, float continentEdge, float height, float shallowOcean, float water, int continentCellX, int continentCellZ) {
        String csv() { return land + "," + continentEdge + "," + height + "," + shallowOcean + "," + water + "," + continentCellX + "," + continentCellZ; }
        Map<String, Object> describe(int x, int z) {
            return Map.of("x", x, "z", z, "land", land, "continentEdge", continentEdge, "height", height, "shallowOcean", shallowOcean,
                "water", water, "continentCellX", continentCellX, "continentCellZ", continentCellZ);
        }
    }
    private record Observation(int x, int z, Raw raw, String classification, String resolution, Long assignedCoarse, Long queryNearest,
                               Long fineSample, FineLandComponents.ClosedIslet closed, HydrologyDomainDescriptor owner, Integer storedFlags) {
        Map<String, Object> describe() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("raw", raw.describe(x, z)); out.put("classification", classification); out.put("resolution", resolution);
            out.put("assignedCoarseSite", assignedCoarse == null ? null : site(assignedCoarse));
            out.put("exactQueryNearestCoarseSite", queryNearest == null ? null : site(queryNearest));
            out.put("queryNearestStatus", queryNearest == null ? "NO_COARSE_WITHIN_8192; GLOBAL_NEAREST_NOT_MEASURED" : "EXACT");
            out.put("assignmentDiffersFromQueryNearest", assignedCoarse != null && queryNearest != null ? !assignedCoarse.equals(queryNearest) : null);
            out.put("actualFineSample", fineSample == null ? null : Map.of("x", HydrologyDomainDescriptor.unpackX(fineSample), "z", HydrologyDomainDescriptor.unpackZ(fineSample)));
            out.put("closedIslet", closed == null ? null : closedSummary(closed));
            out.put("owner", owner == null ? null : StageJ10DivideProbe.describe(owner));
            out.put("storedFlags", storedFlags);
            out.put("storedFlagsStatus", storedFlags == null ? "NOT_MEASURED_WITHOUT_SOLVE"
                : storedFlags < 0 ? "NO_MATCHING_SOLVER_LATTICE_NODE" : "READ_FROM_HASH_VERIFIED_STORED_FORM");
            return out;
        }
    }
    private record Ending(int reach, int stream, int upstreamX, int upstreamZ, int outletX, int outletZ, double drainageArea) {}
    private record Pair(long a, long b) {}
    private record Vertex(double x, double z) {}
    private record AvailablePath(String source, List<Vertex> vertices) {
        static AvailablePath terminalOnly() { return new AvailablePath("CENSUS_TERMINAL_ROUTING_LINK_ONLY; DRAWN_POLYLINE_NOT_MEASURED", List.of()); }
        double distance(double x, double z) {
            if (vertices.isEmpty()) return Double.NaN;
            double best = Double.POSITIVE_INFINITY;
            for (int i = 1; i < vertices.size(); i++) {
                Vertex a = vertices.get(i - 1), b = vertices.get(i);
                best = Math.min(best, segmentDistanceSquared(x, z, a.x, a.z, b.x, b.z));
            }
            return Math.sqrt(best);
        }
    }
    private record Geometry(int originX, int originZ, int spacing, int width, int height) {
        static Geometry parse(String value) {
            String[] fields = value.split(":");
            if (fields.length != 6 || !fields[5].equals("true")) throw new IllegalArgumentException("Expected the final enclosed census lattice");
            Geometry result = new Geometry(Integer.parseInt(fields[0]), Integer.parseInt(fields[1]), Integer.parseInt(fields[2]), Integer.parseInt(fields[3]), Integer.parseInt(fields[4]));
            if (result.spacing <= 0 || result.width < 3 || result.height < 3) throw new IllegalArgumentException("Invalid census geometry");
            return result;
        }
    }
    private record Bounds(int minX, int minZ, int maxX, int maxZ) {
        boolean contains(int x, int z) { return x >= minX && x <= maxX && z >= minZ && z <= maxZ; }
    }

    private static Bounds bounds(Pair pair, int radius) {
        long lower = Math.ceilDiv((long) Integer.MIN_VALUE, FINE) * FINE;
        long upper = Math.floorDiv((long) Integer.MAX_VALUE, FINE) * FINE;
        return new Bounds(Math.toIntExact(Math.max(lower, Math.max(blockX(pair.a), blockX(pair.b)) - (long) radius)),
            Math.toIntExact(Math.max(lower, Math.max(blockZ(pair.a), blockZ(pair.b)) - (long) radius)),
            Math.toIntExact(Math.min(upper, Math.min(blockX(pair.a), blockX(pair.b)) + (long) radius)),
            Math.toIntExact(Math.min(upper, Math.min(blockZ(pair.a), blockZ(pair.b)) + (long) radius)));
    }
    private static int index(Bounds b, int width, int x, int z) { return b.contains(x, z) ? (z - b.minZ) / FINE * width + (x - b.minX) / FINE : -1; }
    private static String adjacency(Pair pair) {
        long dx = Math.abs((long) HydrologyDomainDescriptor.unpackX(pair.a) - HydrologyDomainDescriptor.unpackX(pair.b));
        long dz = Math.abs((long) HydrologyDomainDescriptor.unpackZ(pair.a) - HydrologyDomainDescriptor.unpackZ(pair.b));
        return dx + dz == 1 ? "FOUR" : dx == 1 && dz == 1 ? "DIAGONAL_EIGHT" : "NEITHER";
    }
    private static int compare(Pair a, Pair b) {
        int first = NearestCoarseLand.compareSigned(a.a, b.a);
        return first != 0 ? first : NearestCoarseLand.compareSigned(a.b, b.b);
    }
    private static int blockX(long site) { return Math.multiplyExact(HydrologyDomainDescriptor.unpackX(site), COARSE); }
    private static int blockZ(long site) { return Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(site), COARSE); }
    private static Map<String, Object> site(long site) {
        return Map.of("gridX", HydrologyDomainDescriptor.unpackX(site), "gridZ", HydrologyDomainDescriptor.unpackZ(site), "blockX", blockX(site), "blockZ", blockZ(site));
    }
    private static List<Long> corners(int x, int z) {
        long bx = Math.floorDiv((long) x, FINE) * FINE, bz = Math.floorDiv((long) z, FINE) * FINE;
        List<Long> out = new ArrayList<>(4);
        for (int dz : new int[] {0, FINE}) for (int dx : new int[] {0, FINE}) out.add(HydrologyDomainDescriptor.pack(Math.toIntExact(bx + dx), Math.toIntExact(bz + dz)));
        return out;
    }
    private static double square(double x, double z) { return x * x + z * z; }
    private static double segmentDistanceSquared(double x, double z, double ax, double az, double bx, double bz) {
        double dx = bx - ax, dz = bz - az, length = square(dx, dz);
        double t = length == 0 ? 0 : Math.clamp(((x - ax) * dx + (z - az) * dz) / length, 0, 1);
        return square(x - ax - t * dx, z - az - t * dz);
    }
    private static Map<String, Object> describe(HydrologyDomainDescriptor descriptor) {
        return Map.of("id", descriptor.id().value(), "kind", descriptor.canonicalKind().orElseThrow().name(), "identityVersion", descriptor.algorithmVersion(),
            "identitySpacing", descriptor.coarseSpacing(), "identityNodeCount", descriptor.coarseLandMask().length,
            "contentHash", HexFormat.of().toHexDigits(descriptor.contentHash()), "landBounds", descriptor.landBounds(), "samplingBounds", descriptor.samplingBounds());
    }
    private static Map<String, Object> closedSummary(FineLandComponents.ClosedIslet closed) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nodeCount", closed.nodeCount()); out.put("areaBlocksSquared", closed.areaBlocksSquared()); out.put("bounds", closed.bounds());
        out.put("canonicalX", closed.canonicalAnchorX()); out.put("canonicalZ", closed.canonicalAnchorZ()); out.put("disposition", closed.disposition());
        out.put("nearestComponentCoarseMatch", closed.nearestMatch().map(match -> Map.of("site", site(match.site()), "distanceSquared", match.distanceSquared())).orElse(null));
        return out;
    }
    private static String pointHeader() {
        return "role,x,z,land,continentEdge,height,shallowOcean,water,continentCellX,continentCellZ,classification,resolution,assignedCoarseGridX,assignedCoarseGridZ,queryNearestGridX,queryNearestGridZ,fineSampleX,fineSampleZ,ownerId,ownerKind,identityNodeCount,storedFlags\n";
    }
    private static String pointRow(String role, Observation point) {
        return role + "," + point.x + "," + point.z + "," + point.raw.csv() + "," + point.classification + "," + csv(point.resolution) + ","
            + (point.assignedCoarse == null ? "" : HydrologyDomainDescriptor.unpackX(point.assignedCoarse)) + "," + (point.assignedCoarse == null ? "" : HydrologyDomainDescriptor.unpackZ(point.assignedCoarse)) + ","
            + (point.queryNearest == null ? "" : HydrologyDomainDescriptor.unpackX(point.queryNearest)) + "," + (point.queryNearest == null ? "" : HydrologyDomainDescriptor.unpackZ(point.queryNearest)) + ","
            + (point.fineSample == null ? "" : HydrologyDomainDescriptor.unpackX(point.fineSample)) + "," + (point.fineSample == null ? "" : HydrologyDomainDescriptor.unpackZ(point.fineSample)) + ","
            + (point.owner == null ? "" : point.owner.id().value()) + "," + (point.owner == null ? "" : point.owner.canonicalKind().orElseThrow()) + ","
            + (point.owner == null ? "" : point.owner.coarseLandMask().length) + "," + (point.storedFlags == null ? "" : point.storedFlags) + "\n";
    }
    private static String csv(String value) { return '"' + value.replace("\"", "\"\"") + '"'; }

    private static AvailablePath streamPath(ChannelVectors vectors, int stream, Path root) throws IOException {
        if (stream < 0 || stream >= vectors.streamCount) throw new IllegalArgumentException("Missing stored stream " + stream);
        List<Vertex> points = new ArrayList<>();
        try (BufferedWriter writer = Files.newBufferedWriter(root.resolve("hash-verified-stored-stream-" + stream + ".csv"), StandardOpenOption.CREATE_NEW)) {
            writer.write("stream,vertex,x,z,water,width,depth,receivingStream,endType\n");
            for (int i = vectors.start[stream]; i < vectors.start[stream + 1]; i++) {
                points.add(new Vertex(vectors.x[i], vectors.z[i]));
                writer.write(stream + "," + i + "," + vectors.x[i] + "," + vectors.z[i] + "," + vectors.water[i] + "," + vectors.width[i]
                    + "," + vectors.depth[i] + "," + vectors.receiving[stream] + "," + vectors.end[stream] + "\n");
            }
        }
        if (points.size() < 2) throw new IllegalStateException("Stored stream has fewer than two vertices");
        return new AvailablePath("HASH_VERIFIED_COMPLETE_STORED_STREAM_NOT_REACH_ONLY", List.copyOf(points));
    }
    private static int storedFlags(LandmassPreparation.Computed computed, int x, int z) {
        var lat = computed.lattice();
        long dx = (long) x - lat.originX(), dz = (long) z - lat.originZ();
        if (dx < 0 || dz < 0 || dx % lat.spacing() != 0 || dz % lat.spacing() != 0 || dx / lat.spacing() >= lat.width() || dz / lat.spacing() >= lat.height()) return -1;
        int i = (int) (dx / lat.spacing()), j = (int) (dz / lat.spacing());
        var tile = computed.stored().tiles[(j / StoredForm.TILE) * computed.stored().header.tilesX + i / StoredForm.TILE];
        return tile == null ? 0 : tile.flags[(j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO] & 255;
    }
    private static void verifyEndings(List<Ending> expected, LandmassPreparation.Computed computed) {
        Object diagnostics = computed.coreResult().statistics.get("12_partition");
        if (!(diagnostics instanceof Map<?, ?> values) || !(values.get("foreignEndingChannels") instanceof List<?> actual)) throw new IllegalStateException("No actual foreign-ending reach mapping");
        List<Ending> parsed = actual.stream().map(value -> ending(GSON.toJsonTree(value).getAsJsonObject())).toList();
        for (Ending wanted : expected) if (!parsed.contains(wanted)) throw new IllegalStateException("Census reach mapping was not reproduced: " + wanted);
    }
    private static JsonObject readOneRow(Path input) throws IOException {
        JsonObject result = null;
        try (var reader = Files.newBufferedReader(input, StandardCharsets.UTF_8)) {
            for (String line; (line = reader.readLine()) != null;) {
                if (line.isBlank()) continue;
                if (result != null) throw new IllegalArgumentException("Use a one-row census JSONL, not an unselected multi-case file");
                result = JsonParser.parseString(line).getAsJsonObject();
            }
        }
        return Objects.requireNonNull(result, "Empty census input");
    }
    private static List<Ending> readEndings(JsonObject row) {
        var partition = row.getAsJsonObject("partition");
        List<Ending> result = new ArrayList<>();
        for (var item : partition.getAsJsonArray("foreignEndingChannels")) result.add(ending(item.getAsJsonObject()));
        if (result.isEmpty() || result.size() != integer(partition, "foreignEndingChannelCount")) throw new IllegalArgumentException("Need consistent, nonempty actual foreign endings");
        return List.copyOf(result);
    }
    private static Ending ending(JsonObject row) {
        return new Ending(integer(row, "reach"), integer(row, "stream"), integer(row, "upstreamX"), integer(row, "upstreamZ"),
            integer(row, "outletX"), integer(row, "outletZ"), row.get("drainageArea").getAsDouble());
    }
    private static int integer(JsonObject row, String key) { return row.get(key).getAsBigDecimal().intValueExact(); }
    private static void requireEqual(JsonObject row, String key, String actual) {
        if (row.has(key) && !row.get(key).isJsonNull() && !row.get(key).getAsString().equalsIgnoreCase(actual)) {
            throw new IllegalStateException(key + " differs from census: actual=" + actual + " expected=" + row.get(key).getAsString());
        }
    }
    private static void write(Path output, Object value) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(output, StandardOpenOption.CREATE_NEW)) { GSON.toJson(value, writer); }
    }
}
