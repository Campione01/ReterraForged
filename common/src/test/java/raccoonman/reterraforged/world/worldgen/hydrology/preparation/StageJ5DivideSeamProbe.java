package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Manual two-sided reader measurement. Nonzero differences are evidence, not an automatic seam verdict. */
public final class StageJ5DivideSeamProbe {
    private static final int WORKERS = 16;
    private static final int BAND = HydrologySolver.FROZEN_BAND;
    private static final String SAMPLE_HEADER = "x,z,geometricJoin,ownershipTransition,strictOwnerSwap,primaryFrozen,neighborFrozen,base,"
        + "primaryHeight,neighborHeight,heightDifference,primaryCorrection,neighborCorrection,ownedCount,ownershipSignature,primaryOwned,neighborOwned,"
        + "primaryLandform,neighborLandform,primaryAbsolute,neighborAbsolute,primaryWater,neighborWater,primaryStream,neighborStream,"
        + "primaryLake,neighborLake,primaryFloor,neighborFloor,primaryRelative,neighborRelative,primaryNearestNode,neighborNearestNode,"
        + "primaryStoredFlags,neighborStoredFlags\n";
    private static final String[] EDGE_REGIONS = {"physicalEdge", "joinEdgeAndOneInside", "entireTwoNodeGeometricBand",
        "outerFrozenNodeCell", "outermostBandLine", "outsideBaseGuard", "storedOwnedFrozenBand", "storedOwnedFrozenOuterCell"};

    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !List.of("default", "owner").contains(args[0])) {
            throw new IllegalArgumentException("StageJ5DivideSeamProbe <default|owner> <owner-json|-> <fresh-output-directory>");
        }
        String configuredRoot = System.getProperty("rtf.probe.workRoot");
        if (configuredRoot == null || configuredRoot.isBlank()) {
            System.err.println("StageJ5DivideSeamProbe skipped: set -Drtf.probe.workRoot to the directory its output must stay below; there is no default.");
            return;
        }
        Path requested = Path.of(args[2]).toAbsolutePath().normalize();
        Path parent = requested.getParent().toRealPath();
        Path work = Path.of(configuredRoot).toRealPath();
        if (!parent.startsWith(work)) throw new IllegalArgumentException("Output must be below " + work);
        Path root = Files.createDirectory(parent.resolve(requested.getFileName()));
        if (Files.getFileStore(root).getUsableSpace() < (3L << 30)) throw new IOException("Below 3 GiB disk floor");
        try {
            run(args[0], args[1], root);
        } catch (Exception | AssertionError failure) {
            try {
                write(root.resolve("failure.json"), Map.of("type", failure.getClass().getName(), "message", String.valueOf(failure.getMessage()),
                    "coverage", "INCOMPLETE; completed per-neighbor files remain evidence, not whole-case acceptance"));
            } catch (IOException reporting) { failure.addSuppressed(reporting); }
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
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), (int) seed, 3, 0, 2, null);
        var scheduler = new HydrologyScheduler(new HydrologyScheduler.Config("RTF-J5-seams", 1, WORKERS, 4, 4));
        try {
            var terrain = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
            var request = IslandDomainResolver.Request.create(seed, IslandDomainFingerprint.from(preset), x, z, terrain);
            var descriptor = new CanonicalLandmassResolver().resolveContaining(request).orElseThrow();
            var run = new Run(preset, seed, context, scheduler, terrain);
            var report = new LinkedHashMap<String, Object>();
            report.put("case", name);
            report.put("workers", WORKERS);
            report.put("quality", "BALANCED");
            report.put("declaredHeap", Runtime.getRuntime().maxMemory());
            report.put("coverageDefinition", definitions());
            report.put("primaryDescriptor", describe(descriptor));
            write(root.resolve("request.json"), report);
            Side primary = solve(run, descriptor, "primary", 0);
            report.put("primary", describe(primary));
            write(root.resolve("primary-result.json"), report.get("primary"));
            Map<String, Object> edge;
            try (BufferedWriter writer = Files.newBufferedWriter(root.resolve("primary-edge-to-base-nonzero.csv"), StandardOpenOption.CREATE_NEW)) {
                edge = edgeAudit(context, primary.lattice, primary.result.stored, writer);
            }
            edge.put("allNonzeroCsv", "primary-edge-to-base-nonzero.csv");
            write(root.resolve("primary-edge-to-base.json"), edge);
            report.put("primaryEdgeToBase", edge);
            Owners owners = new Owners(run, descriptor);
            Scan primaryScan = scan(primary, owners, true, root.resolve("primary-boundary-pairs.csv"));
            report.put("primaryBoundaryCoverage", describe(primaryScan));
            write(root.resolve("primary-frozen-nodes.json"), writeFrozenNodes(primary, primaryScan.frozen,
                root.resolve("primary-frozen-nodes.csv")));
            if (primaryScan.self != null) primaryScan.self.band.write(root.resolve("self-assigned-foreign-band-spans.csv"));
            List<Map<String, Object>> discovered = new ArrayList<>();
            for (Boundary boundary : primaryScan.boundaries.values()) {
                discovered.add(Map.of("descriptor", describe(boundary.neighbor), "primarySide", describe(boundary)));
            }
            report.put("discoveredNeighbors", discovered);
            write(root.resolve("discovery.json"), report);
            long retained = retainedBytes(primary);
            List<Map<String, Object>> measured = new ArrayList<>();
            int sequence = 0;
            for (Boundary boundary : primaryScan.boundaries.values()) {
                Path directory = Files.createDirectory(root.resolve(String.format("neighbor-%04d", ++sequence)));
                // Each call returns numbers and paths only; no neighbor solver state or stored form escapes it.
                measured.add(measureNeighbor(run, primary, boundary, owners, directory, retained));
            }
            report.put("neighbors", measured);
            report.put("status", "MEASURED; no automatic height-seam or ownership acceptance verdict");
            report.put("selfAssignedForeign", primaryScan.self == null ? Map.of("pairs", 0)
                : Map.of("coverage", describe(primaryScan.self), "pairedReader", "NOT_MEASURED: exact nearest coarse belongs to the primary itself"));
            report.put("unmeasured", List.of(
                "Interfaces absent from the primary input lattice are not claimed discovered; reverse scans cover every discovered neighbor-primary pair.",
                "Neighbor interfaces to third landmasses are enumerated but not solved or height-compared.",
                "No client/world generation, other quality, filtered runtime base terrain, or automatic correction of nonzero measurements."));
            write(root.resolve("result.json"), report);
            System.out.printf("J5_SEAMS %s neighbors=%d supportPairs=%d primaryFrozenNodes=%d selfPairs=%d%n", name,
                measured.size(), primaryScan.supportPairs, primaryScan.frozen.size(), primaryScan.self == null ? 0 : primaryScan.self.supportPairs);
        } finally {
            try { scheduler.closeAndAwait(); } finally { context.close(); }
        }
    }

    private record Run(Preset preset, long seed, GeneratorContext context, HydrologyScheduler scheduler, TerrainSurfaceSampler terrain) {}
    private record Side(HydrologyDomainDescriptor descriptor, PreparationLattice lattice, byte[] kinds, byte[] owned, HydrologyResult result) {}

    /**
     * Test-only edge-to-base audit of the fixed grid. The optional writer receives a header and every nonzero/anomalous
     * observation; this method does not flush or close it. Outside the physical plan box no reader method is invoked.
     */
    public static Map<String, Object> edgeAudit(GeneratorContext context, PreparationLattice lattice, StoredForm stored,
                                               BufferedWriter nonzeroWriter) throws IOException {
        if (stored.header.originX != lattice.originX() || stored.header.originZ != lattice.originZ()
            || stored.header.spacing != lattice.spacing() || stored.header.width != lattice.width() || stored.header.height != lattice.height()) {
            throw new IllegalArgumentException("Edge audit needs the stored form's exact fixed lattice");
        }
        int minX = lattice.originX(), minZ = lattice.originZ();
        int maxX = lattice.maxX(), maxZ = lattice.maxZ();
        long expectedPerimeterVisits = 2L * ((long) maxX - minX + 1 + (long) maxZ - minZ + 1);
        EdgeMetric[] total = edgeMetrics();
        Map<String, Object> sides = new LinkedHashMap<>();
        FluvialReader reader = new FluvialReader(stored.header, stored.source(), stored.vectors);
        BlockSample sample = new BlockSample();
        var heightmap = context.generator.getHeightmap();
        int units = heightmap.levels().worldHeight;
        if (nonzeroWriter != null) {
            nonzeroWriter.write("side,x,z,inwardBlocks,physicalEdge,joinRegion,inGeometricBand,outerFrozenNodeCell,outermostBandLine,"
                + "insidePlan,readerCalled,appliedOwned,baseHeight,appliedHeight,samePointHeightDifference,appliedCorrection,appliedRealisticWater,"
                + "rawReaderOwned,rawReaderHeight,rawReaderCorrection,rawReaderWater,rawReaderLandform,rawReaderAbsolute,rawReaderStream,rawReaderLake,"
                + "nearestNode,storedFlags\n");
        }
        String[] names = {"WEST", "EAST", "NORTH", "SOUTH"};
        try (var resource = Cell.getResource()) {
            Cell cell = resource.get();
            for (int side = 0; side < names.length; side++) {
                boolean vertical = side < 2;
                int tangentMin = vertical ? minZ : minX, tangentMax = vertical ? maxZ : maxX;
                int[] outer = edgeOuterCell(lattice, side);
                EdgeMetric[] local = edgeMetrics();
                for (int inward = -1; inward <= outer[1]; inward++) {
                    for (long tangent = tangentMin; tangent <= tangentMax; tangent++) {
                        int x = vertical ? Math.toIntExact(side == 0 ? (long) minX + inward : (long) maxX - inward) : (int) tangent;
                        int z = vertical ? (int) tangent : Math.toIntExact(side == 2 ? (long) minZ + inward : (long) maxZ - inward);
                        boolean inside = x >= minX && x <= maxX && z >= minZ && z <= maxZ;
                        heightmap.applyTerrain(cell.reset(), x, z);
                        float base = cell.height * units;
                        boolean appliedOwned = false;
                        double appliedHeight = base, correction = 0.0, water = Double.NaN;
                        int nearest = -1, flags = 0;
                        if (inside) {
                            reader.sample(x, z, base, sample);
                            nearest = nearestNode(lattice, x, z);
                            flags = storedFlags(lattice, stored, nearest);
                            appliedOwned = sample.owned;
                            if (appliedOwned) {
                                appliedHeight = sample.height;
                                correction = sample.correction;
                                water = sample.water;
                            }
                        }
                        boolean join = inward == 0 || inward == 1;
                        boolean outerCell = inward >= outer[0] && inward <= outer[1];
                        boolean frozenOwned = inside && (flags & (StoredForm.OWNED | StoredForm.OUTSIDE)) == (StoredForm.OWNED | StoredForm.OUTSIDE);
                        int mask = inward < 0 ? 1 << 5 : 1 << 2;
                        if (inward == 0) mask |= 1;
                        if (join) mask |= 1 << 1;
                        if (outerCell) mask |= 1 << 3;
                        if (inward == outer[1]) mask |= 1 << 4;
                        if (frozenOwned && inward >= 0) mask |= 1 << 6;
                        if (frozenOwned && outerCell) mask |= 1 << 7;
                        for (int remaining = mask; remaining != 0; remaining &= remaining - 1) {
                            int category = Integer.numberOfTrailingZeros(remaining);
                            total[category].add(x, z, inside, appliedOwned, base, appliedHeight, correction, water, flags, sample, stored.header.seaLevel);
                            local[category].add(x, z, inside, appliedOwned, base, appliedHeight, correction, water, flags, sample, stored.header.seaLevel);
                        }
                        boolean rawDrift = inside && !sample.owned && (sample.height != base || sample.correction != 0.0 || !Double.isNaN(sample.water));
                        boolean nonzero = appliedHeight != base || correction != 0.0 || !Double.isNaN(water)
                            || !Double.isFinite(appliedHeight) || !Double.isFinite(correction) || rawDrift
                            || appliedOwned && (sample.absolute || sample.landform != BlockSample.NONE);
                        if (nonzeroWriter != null && nonzero) {
                            nonzeroWriter.write(names[side] + "," + x + "," + z + "," + inward + "," + (inward == 0) + "," + join + ","
                                + (inward >= 0) + "," + outerCell + "," + (inward == outer[1]) + "," + inside + "," + inside + ","
                                + appliedOwned + "," + base + "," + appliedHeight + "," + (appliedHeight - base) + "," + correction + "," + water + ","
                                + (inside ? sample.owned : "") + "," + (inside ? sample.height : "") + "," + (inside ? sample.correction : "") + ","
                                + (inside ? sample.water : "") + "," + (inside ? sample.landform : "") + "," + (inside ? sample.absolute : "") + ","
                                + (inside ? sample.stream : "") + "," + (inside ? sample.lake : "") + "," + nearest + "," + flags + "\n");
                        }
                    }
                }
                long tangentBlocks = (long) tangentMax - tangentMin + 1;
                if (local[0].visits != tangentBlocks || local[1].visits != 2 * tangentBlocks
                    || local[2].visits != (outer[1] + 1L) * tangentBlocks || local[5].visits != tangentBlocks) {
                    throw new AssertionError("Incomplete integer-block edge coverage on " + names[side]);
                }
                sides.put(names[side], Map.of("tangentMin", tangentMin, "tangentMax", tangentMax, "tangentIntegerBlocks", tangentBlocks,
                    "outerFrozenNodeCellInwardMin", outer[0], "outerFrozenNodeCellInwardMax", outer[1], "regions", edgeMetrics(local)));
            }
        }
        if (total[0].visits != expectedPerimeterVisits || total[0].readerCalls != expectedPerimeterVisits
            || total[2].readerCalls != total[2].visits || total[5].visits != expectedPerimeterVisits
            || total[5].readerCalls != 0 || total[5].owned != 0 || total[5].water != 0) {
            throw new AssertionError("Physical perimeter or outside-base guard coverage mismatch");
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("planBoxInclusive", Map.of("minX", minX, "maxX", maxX, "minZ", minZ, "maxZ", maxZ));
        report.put("uniquePhysicalPerimeterBlocks", 2L * ((long) maxX - minX + (long) maxZ - minZ));
        report.put("expectedPhysicalPerimeterSideVisits", expectedPerimeterVisits);
        report.put("measuredPhysicalPerimeterSideVisits", total[0].visits);
        report.put("outsideReaderCalls", total[5].readerCalls);
        report.put("finiteMeasurements", total[2].nonfinite == 0 && total[5].nonfinite == 0);
        report.put("storedPresentTiles", stored.presentTiles());
        report.put("regions", edgeMetrics(total));
        report.put("sides", sides);
        report.put("nonzeroWriterSupplied", nonzeroWriter != null);
        report.put("coverageComplete", true);
        report.put("interpretation", Map.of(
            "comparison", "Applied height minus raw RTF base at the SAME integer coordinate; no adjacent-base height subtraction.",
            "join", "Every physical edge block and every block one unit inward, on all four sides without LAND/OWNED filtering.",
            "band", "All inward blocks through the complete nearest-node cell of the second inward lattice node; the outer cell and its last block line are separate.",
            "frozenSubset", "Stored OWNED|OUTSIDE within the geometric strip is separately counted; the strip itself is not falsely assumed frozen, and this marker does not distinguish foreign overlap.",
            "outside", "One block outward along each complete side uses base only, with no reader call. Apron ownership is not real plan coverage.",
            "duplicates", "Counts are side-point visits: corners and intersecting strips may appear under two sides. Unique physical perimeter is separately reported.",
            "water", "Water fields describe REALISTIC application only. Outside/no-owner base fallback does not mean absence of natural RTF water.",
            "nonzeroCsv", "No cap: every nonzero height/correction, REALISTIC water or nontrivial public branch, nonfinite result, or raw unowned-reader drift.",
            "scope", "Raw applyTerrain base, not runtime-filtered terrain; caller supplies the canonical OWNED_DIVIDE stored form. No automatic gate verdict."));
        return report;
    }

    private static int[] edgeOuterCell(PreparationLattice lattice, int side) {
        int x = lattice.width() / 2, z = lattice.height() / 2;
        if (side == 0) x = Math.min(BAND, lattice.width() - 1);
        if (side == 1) x = Math.max(0, lattice.width() - 1 - BAND);
        if (side == 2) z = Math.min(BAND, lattice.height() - 1);
        if (side == 3) z = Math.max(0, lattice.height() - 1 - BAND);
        CellBounds cell = cellBounds(lattice, z * lattice.width() + x);
        int lastX = lattice.maxX(), lastZ = lattice.maxZ();
        long min, max, extent;
        if (side == 0) { min = (long) cell.minX - lattice.originX(); max = (long) cell.maxX - lattice.originX(); extent = (long) lastX - lattice.originX(); }
        else if (side == 1) { min = (long) lastX - cell.maxX; max = (long) lastX - cell.minX; extent = (long) lastX - lattice.originX(); }
        else if (side == 2) { min = (long) cell.minZ - lattice.originZ(); max = (long) cell.maxZ - lattice.originZ(); extent = (long) lastZ - lattice.originZ(); }
        else { min = (long) lastZ - cell.maxZ; max = (long) lastZ - cell.minZ; extent = (long) lastZ - lattice.originZ(); }
        return new int[] {Math.toIntExact(Math.max(0, min)), Math.toIntExact(Math.min(extent, max))};
    }

    private static int storedFlags(PreparationLattice lattice, StoredForm stored, int node) {
        if (node < 0) return 0;
        int x = node % lattice.width(), z = node / lattice.width();
        StoredForm.Tile tile = stored.tiles[(z / StoredForm.TILE) * stored.header.tilesX + x / StoredForm.TILE];
        return tile == null ? 0 : tile.flags[(z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE
            + x % StoredForm.TILE + StoredForm.APRON_LO] & 255;
    }

    private static EdgeMetric[] edgeMetrics() {
        EdgeMetric[] result = new EdgeMetric[EDGE_REGIONS.length];
        for (int i = 0; i < result.length; i++) result[i] = new EdgeMetric();
        return result;
    }

    private static Map<String, Object> edgeMetrics(EdgeMetric[] metrics) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < metrics.length; i++) result.put(EDGE_REGIONS[i], metrics[i].describe());
        return result;
    }

    private static final class EdgeMetric {
        long visits, readerCalls, outsideBase, owned, unownedBase, water, absolute, nonzeroHeight, nonzeroCorrection, nonfinite;
        long storedOcean, frozenOwned, ownedLandFlags, baseAtOrBelowSea, rawUnownedReaderDrift;
        double maxHeight, maxCorrection;
        int maxX, maxZ;

        void add(int x, int z, boolean inside, boolean appliedOwned, float base, double height, double correction,
                 double realisticWater, int flags, BlockSample raw, double sea) {
            visits++;
            if (inside) readerCalls++; else outsideBase++;
            if (appliedOwned) owned++; else if (inside) unownedBase++;
            if (!Double.isNaN(realisticWater)) water++;
            if (appliedOwned && raw.absolute) absolute++;
            if ((flags & StoredForm.OCEAN) != 0) storedOcean++;
            if ((flags & (StoredForm.OWNED | StoredForm.OUTSIDE)) == (StoredForm.OWNED | StoredForm.OUTSIDE)) frozenOwned++;
            if ((flags & (StoredForm.OWNED | StoredForm.OCEAN)) == StoredForm.OWNED) ownedLandFlags++;
            if (base <= sea) baseAtOrBelowSea++;
            if (inside && !raw.owned && (raw.height != base || raw.correction != 0.0 || !Double.isNaN(raw.water))) rawUnownedReaderDrift++;
            if (height != base) nonzeroHeight++;
            if (correction != 0.0) nonzeroCorrection++;
            if (!Float.isFinite(base) || !Double.isFinite(height) || !Double.isFinite(correction)
                || !Double.isNaN(realisticWater) && !Double.isFinite(realisticWater)) { nonfinite++; return; }
            double delta = Math.abs(height - base);
            if (delta > maxHeight) { maxHeight = delta; maxX = x; maxZ = z; }
            maxCorrection = Math.max(maxCorrection, Math.abs(correction));
        }

        Map<String, Object> describe() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("sidePointVisits", visits); out.put("readerCalls", readerCalls); out.put("outsideBaseFallback", outsideBase);
            out.put("appliedOwned", owned); out.put("insideUnownedBaseFallback", unownedBase);
            out.put("realisticWaterSamples", water); out.put("absoluteSamples", absolute);
            out.put("nonzeroSamePointHeightDifference", nonzeroHeight); out.put("maxAbsSamePointHeightDifference", maxHeight);
            out.put("maxHeightDifferenceCoordinate", maxHeight == 0.0 ? List.of() : List.of(maxX, maxZ));
            out.put("nonzeroCorrection", nonzeroCorrection); out.put("maxAbsCorrection", maxCorrection);
            out.put("storedOceanFlagSamples", storedOcean); out.put("storedOwnedFrozenFlagSamples", frozenOwned);
            out.put("storedOwnedNonOceanFlagSamples", ownedLandFlags); out.put("baseAtOrBelowSeaSamples", baseAtOrBelowSea);
            out.put("rawUnownedReaderDrift", rawUnownedReaderDrift); out.put("nonfiniteSamples", nonfinite);
            return out;
        }
    }

    private static Side solve(Run run, HydrologyDomainDescriptor descriptor, String label, long retained) throws Exception {
        int budget = FluvialQuality.BALANCED.nodeBudget();
        var lattice = PreparationLattice.plan(descriptor.samplingBounds(), descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), budget);
        if (!lattice.enclosed()) throw new AssertionError("A seam neighbor became a cut: " + descriptor.id().value());
        requireHeap(lattice.nodes(), retained);
        LatticeSampler.GrowthPreflight preflight = (old, next, reclaimable, added) -> requireHeap(next.nodes(), retained);
        var sampled = LatticeSampler.sampleCanonicalGrowing(run.context, lattice, descriptor, run.scheduler, () -> false, ignored -> {}, budget, preflight);
        requireHeap(sampled.lattice().nodes(), retained);
        int solverSeed = FluvialInputFingerprint.solverSeed(run.seed, run.preset.fluvialErosion().evolutionSeed);
        List<Thread> threads = new ArrayList<>();
        try {
            var input = SolveBackends.input(sampled.lattice(), sampled.sampled(), run.preset.fluvialErosion(), solverSeed, WORKERS,
                SolveControl.NONE, task -> {
                    Thread thread = new Thread(task, "RTF-J5-seam-" + label);
                    thread.setPriority(4);
                    thread.setDaemon(true);
                    threads.add(thread);
                    return thread;
                });
            HydrologyResult result = HydrologySolver.solve(input);
            System.out.printf("J5_SEAM_SOLVE %s id=%s spacing=%d nodes=%d hash=%s%n", label, descriptor.id().value(),
                sampled.lattice().spacing(), sampled.lattice().nodes(), result.contentHash);
            return new Side(descriptor, sampled.lattice(), sampled.sampled().nodeKind(), sampled.sampled().owned(), result);
        } finally {
            for (Thread thread : threads) thread.join();
        }
    }

    private static void requireHeap(int nodes, long retained) {
        long needed = Math.addExact(FluvialPreparationService.requiredHeap(nodes), retained);
        if (needed > Runtime.getRuntime().maxMemory()) throw new IllegalStateException("Neighbor solve plus primary retention needs " + needed + " declared heap bytes");
    }

    private static long retainedBytes(Side side) {
        long bytes = 2L * side.kinds.length + 128L * 1024 * 1024;
        for (StoredForm.Tile tile : side.result.stored.tiles) {
            if (tile == null) continue;
            bytes += 2L * tile.dz.length + tile.flags.length + 128;
            if (tile.zFinal != null) bytes += 2L * tile.zFinal.length;
            if (tile.lake != null) bytes += 2L * tile.lake.length;
        }
        var v = side.result.stored.vectors;
        bytes += 64L * v.x.length + 32L * v.streamCount + 4L * (v.cellStart.length + (long) v.cellSegment.length + v.lakeNodes.length + v.lakeLevel.length);
        return bytes;
    }

    private static final class Owners {
        final Run run;
        final HydrologyDomainDescriptor primary;
        final long witness;
        final NearestCoarseLand nearest;
        final Long2ObjectOpenHashMap<HydrologyDomainDescriptor> byCoarse = new Long2ObjectOpenHashMap<>();

        Owners(Run run, HydrologyDomainDescriptor primary) {
            this.run = run;
            this.primary = primary;
            long[] nodes = primary.coarseLandMask();
            this.witness = nodes[nodes.length / 2];
            this.nearest = new NearestCoarseLand(primary.coarseSpacing(), run.terrain, () -> false);
            remember(primary);
        }

        void remember(HydrologyDomainDescriptor domain) {
            for (long node : domain.coarseLandMask()) {
                HydrologyDomainDescriptor previous = byCoarse.put(node, domain);
                if (previous != null && !previous.id().equals(domain.id())) throw new AssertionError("Resolved coarse components overlap");
            }
        }

        HydrologyDomainDescriptor resolve(long coarse) {
            HydrologyDomainDescriptor known = byCoarse.get(coarse);
            if (known != null) return known;
            int x = Math.toIntExact((long) HydrologyDomainDescriptor.unpackX(coarse) * primary.coarseSpacing());
            int z = Math.toIntExact((long) HydrologyDomainDescriptor.unpackZ(coarse) * primary.coarseSpacing());
            var request = IslandDomainResolver.Request.create(run.seed, IslandDomainFingerprint.from(run.preset), x, z, run.terrain);
            HydrologyDomainDescriptor found = new CanonicalLandmassResolver().resolveContaining(request)
                .orElseThrow(() -> new AssertionError("Exact nearest coarse LAND witness did not resolve at " + x + "," + z));
            remember(found);
            if (!byCoarse.containsKey(coarse)) throw new AssertionError("Resolved component omits its exact nearest-coarse witness");
            return found;
        }
    }

    private static final class Boundary {
        final HydrologyDomainDescriptor neighbor;
        final IntOpenHashSet frozen = new IntOpenHashSet();
        final IntOpenHashSet adjacent = new IntOpenHashSet();
        final Region band = new Region();
        final Region join = new Region();
        long supportPairs, facePairs, diagonalPairs, distanceTwoPairs, foreignNodes;

        Boundary(HydrologyDomainDescriptor neighbor) { this.neighbor = neighbor; }

        void add(Side side, int own, int foreign) {
            PreparationLattice lat = side.lattice;
            int x = own % lat.width(), z = own / lat.width();
            int dx = foreign % lat.width() - x, dz = foreign / lat.width() - z;
            CellBounds cell = cellBounds(lat, own);
            if (frozen.add(own)) band.rectangle(cell.minX, cell.minZ, cell.maxX, cell.maxZ);
            supportPairs++;
            int distance = Math.max(Math.abs(dx), Math.abs(dz));
            if (distance == 1) {
                adjacent.add(own);
                int minX = cell.minX, minZ = cell.minZ, maxX = cell.maxX, maxZ = cell.maxZ;
                int edgeX = dx < 0 ? minX : maxX + 1, edgeZ = dz < 0 ? minZ : maxZ + 1;
                if (dx == 0) { facePairs++; join.rectangle(minX, edgeZ - 1, maxX, edgeZ); }
                else if (dz == 0) { facePairs++; join.rectangle(edgeX - 1, minZ, edgeX, maxZ); }
                else { diagonalPairs++; join.rectangle(edgeX - 1, edgeZ - 1, edgeX, edgeZ); }
            } else distanceTwoPairs++;
        }
    }

    private static final class Scan {
        final Map<String, Boundary> boundaries = new TreeMap<>();
        final IntOpenHashSet frozen = new IntOpenHashSet();
        final IntOpenHashSet adjacent = new IntOpenHashSet();
        Boundary self;
        long foreignNodes, touchingForeignNodes, supportPairs, nonTargetPairs;
    }

    private static Scan scan(Side side, Owners owners, boolean discover, Path csv) throws IOException {
        Scan out = new Scan();
        PreparationLattice lat = side.lattice;
        int[] ownNeighbors = new int[(2 * BAND + 1) * (2 * BAND + 1) - 1];
        try (BufferedWriter writer = Files.newBufferedWriter(csv, StandardOpenOption.CREATE_NEW)) {
            writer.write("sideId,ownNode,ownX,ownZ,foreignNode,foreignX,foreignZ,dx,dz,chebyshev,nearestCoarseX,nearestCoarseZ,neighborId,relation\n");
            for (int foreign = 0; foreign < side.kinds.length; foreign++) {
                if (side.kinds[foreign] != HydrologyInput.FOREIGN_LAND) continue;
                out.foreignNodes++;
                int fx = foreign % lat.width(), fz = foreign / lat.width(), count = 0;
                for (int dz = -BAND; dz <= BAND; dz++) {
                    for (int dx = -BAND; dx <= BAND; dx++) {
                        int x = fx + dx, z = fz + dz;
                        if (x < 0 || z < 0 || x >= lat.width() || z >= lat.height()) continue;
                        int own = z * lat.width() + x;
                        if (side.kinds[own] == HydrologyInput.LAND && side.owned[own] != 0) ownNeighbors[count++] = own;
                    }
                }
                if (count == 0) continue;
                out.touchingForeignNodes++;
                long closest = owners.nearest.nearest(lat.blockX(fx), lat.blockZ(fz), owners.witness);
                HydrologyDomainDescriptor neighbor = discover ? owners.resolve(closest) : owners.byCoarse.get(closest);
                String id = neighbor == null ? "UNRESOLVED_NONPRIMARY" : neighbor.id().value();
                boolean self = id.equals(side.descriptor.id().value());
                boolean target = discover ? !self : id.equals(owners.primary.id().value());
                String relation = self ? "SELF_ASSIGNED_FOREIGN" : target ? "PAIRED_NEIGHBOR" : "NONPRIMARY_NOT_MEASURED";
                Boundary boundary = null;
                if (self) {
                    if (out.self == null) out.self = new Boundary(side.descriptor);
                    boundary = out.self;
                } else if (target) {
                    HydrologyDomainDescriptor resolved = neighbor;
                    boundary = out.boundaries.computeIfAbsent(id, ignored -> new Boundary(resolved));
                }
                if (boundary != null) boundary.foreignNodes++;
                for (int q = 0; q < count; q++) {
                    int own = ownNeighbors[q], ox = own % lat.width(), oz = own / lat.width();
                    int dx = fx - ox, dz = fz - oz, distance = Math.max(Math.abs(dx), Math.abs(dz));
                    out.supportPairs++;
                    out.frozen.add(own);
                    if (distance == 1) out.adjacent.add(own);
                    if (boundary != null) boundary.add(side, own, foreign);
                    if (!discover && !target) out.nonTargetPairs++;
                    writer.write(side.descriptor.id().value() + "," + own + "," + lat.blockX(ox) + "," + lat.blockZ(oz) + ","
                        + foreign + "," + lat.blockX(fx) + "," + lat.blockZ(fz) + "," + dx + "," + dz + "," + distance + ","
                        + HydrologyDomainDescriptor.unpackX(closest) + "," + HydrologyDomainDescriptor.unpackZ(closest) + "," + id + "," + relation + "\n");
                }
            }
        }
        return out;
    }

    private static Map<String, Object> measureNeighbor(Run run, Side primary, Boundary forward, Owners owners, Path root, long retained)
        throws Exception {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("neighborDescriptor", describe(forward.neighbor));
        report.put("primarySide", describe(forward));
        write(root.resolve("request.json"), report);
        Side neighbor = solve(run, forward.neighbor, root.getFileName().toString(), retained);
        report.put("neighbor", describe(neighbor));
        write(root.resolve("neighbor-result.json"), report.get("neighbor"));
        Scan reverseScan = scan(neighbor, owners, false, root.resolve("reverse-boundary-pairs.csv"));
        report.put("reverseAllBoundaryCoverage", describe(reverseScan));
        report.put("reverseAllFrozenNodes", writeFrozenNodes(neighbor, reverseScan.frozen, root.resolve("neighbor-all-frozen-nodes.csv")));
        Boundary reverse = reverseScan.boundaries.get(primary.descriptor.id().value());
        if (reverse == null) reverse = new Boundary(primary.descriptor);
        report.put("neighborSideTowardPrimary", describe(reverse));
        report.put("primaryPairedFrozenNodes", writeFrozenNodes(primary, forward.frozen, root.resolve("primary-paired-frozen-nodes.csv")));
        report.put("neighborPairedFrozenNodes", writeFrozenNodes(neighbor, reverse.frozen, root.resolve("neighbor-paired-frozen-nodes.csv")));
        Region fullBand = Region.union(forward.band, reverse.band);
        Region join = Region.union(forward.join, reverse.join);
        Region measured = Region.union(fullBand.expand(1), join);
        forward.band.write(root.resolve("primary-frozen-footprint-spans.csv"));
        reverse.band.write(root.resolve("neighbor-frozen-footprint-spans.csv"));
        join.write(root.resolve("geometric-join-spans.csv"));
        measured.write(root.resolve("all-measured-spans.csv"));
        report.put("primaryLattice", primary.lattice);
        report.put("neighborLattice", neighbor.lattice);
        report.put("wholeFrozenBandGeometry", fullBand.describe());
        report.put("geometricJoinGeometry", join.describe());
        report.put("measuredGeometry", measured.describe());
        report.put("measurements", measure(run, primary, neighbor, forward.band, reverse.band, join, measured, root));
        report.put("status", "MEASURED; ownership overlap/gap and reader-height differences are independent columns");
        report.put("directory", root.getFileName().toString());
        write(root.resolve("result.json"), report);
        return report;
    }

    private static Map<String, Object> measure(Run run, Side primary, Side neighbor, Region primaryBand, Region neighborBand,
                                               Region join, Region region, Path root) throws IOException {
        String[] categories = {"allMeasured", "geometricJoin", "readerOwnershipTransition", "joinOrOwnerTransition",
            "primaryFrozenFootprint", "neighborFrozenFootprint", "entireFrozenBand", "haloOnly"};
        Map<String, Metric> metrics = new LinkedHashMap<>();
        for (String category : categories) metrics.put(category, new Metric());
        FluvialReader aReader = primary.result.reader(), bReader = neighbor.result.reader();
        BlockSample a = new BlockSample(), b = new BlockSample();
        var heightmap = run.context.generator.getHeightmap();
        int units = heightmap.levels().worldHeight;
        try (BufferedWriter all = Files.newBufferedWriter(root.resolve("all-samples.csv"), StandardOpenOption.CREATE_NEW);
             BufferedWriter nonzero = Files.newBufferedWriter(root.resolve("all-nonzero-samples.csv"), StandardOpenOption.CREATE_NEW);
             BufferedWriter ownership = Files.newBufferedWriter(root.resolve("all-ownership-anomalies.csv"), StandardOpenOption.CREATE_NEW);
             var resource = Cell.getResource()) {
            all.write(SAMPLE_HEADER); nonzero.write(SAMPLE_HEADER); ownership.write(SAMPLE_HEADER);
            Cell cell = resource.get();
            region.normalize();
            for (var row : region.rows.entrySet()) {
                int z = row.getKey();
                for (Span span : row.getValue()) {
                    for (long xx = span.min; xx <= span.max; xx++) {
                        int x = (int) xx;
                        heightmap.applyTerrain(cell.reset(), x, z);
                        float base = cell.height * units;
                        aReader.sample(x, z, base, a);
                        bReader.sample(x, z, base, b);
                        int signature = (a.owned ? 1 : 0) | (b.owned ? 2 : 0);
                        boolean transition = false, swap = false;
                        for (int direction = 0; direction < 4; direction++) {
                            int nx = Math.addExact(x, direction == 0 ? -1 : direction == 1 ? 1 : 0);
                            int nz = Math.addExact(z, direction == 2 ? -1 : direction == 3 ? 1 : 0);
                            int other = signature(aReader, bReader, nx, nz);
                            transition |= other != signature;
                            swap |= signature == 1 && other == 2 || signature == 2 && other == 1;
                        }
                        boolean pa = primaryBand.contains(x, z), pb = neighborBand.contains(x, z), joining = join.contains(x, z);
                        boolean[] include = {true, joining, transition, joining || transition, pa, pb, pa || pb, !pa && !pb};
                        int ai = nearestNode(primary.lattice, x, z), bi = nearestNode(neighbor.lattice, x, z);
                        for (int i = 0; i < categories.length; i++) if (include[i]) metrics.get(categories[i]).add(x, z, a, b, ai, bi, swap);
                        String line = sampleRow(x, z, joining, transition, swap, pa, pb, base, a, b, signature, ai, bi,
                            flags(primary, ai), flags(neighbor, bi));
                        all.write(line);
                        if (a.height != b.height || a.correction != 0.0 || b.correction != 0.0
                            || !Double.isFinite(a.height) || !Double.isFinite(b.height)) nonzero.write(line);
                        if (signature == 0 || signature == 3) ownership.write(line);
                    }
                }
            }
        }
        if (metrics.get("allMeasured").samples != region.blocks()) throw new AssertionError("Integer-block coverage count mismatch");
        Map<String, Object> out = new LinkedHashMap<>();
        metrics.forEach((name, value) -> out.put(name, value.describe()));
        return out;
    }

    private static int signature(FluvialReader a, FluvialReader b, int x, int z) {
        return (a.owned(x, z) ? 1 : 0) | (b.owned(x, z) ? 2 : 0);
    }

    private static String sampleRow(int x, int z, boolean join, boolean transition, boolean swap, boolean primaryBand, boolean neighborBand,
                                     float base, BlockSample a, BlockSample b, int signature, int ai, int bi, int af, int bf) {
        return x + "," + z + "," + join + "," + transition + "," + swap + "," + primaryBand + "," + neighborBand + "," + base + ","
            + a.height + "," + b.height + "," + (a.height - b.height) + "," + a.correction + "," + b.correction + ","
            + Integer.bitCount(signature) + "," + signature + "," + a.owned + "," + b.owned + "," + a.landform + "," + b.landform + "," + a.absolute + "," + b.absolute + ","
            + a.water + "," + b.water + "," + a.stream + "," + b.stream + "," + a.lake + "," + b.lake + ","
            + a.floor + "," + b.floor + "," + a.relative + "," + b.relative + "," + ai + "," + bi + "," + af + "," + bf + "\n";
    }

    private static final class Metric {
        long samples, noOwner, oneOwner, twoOwners, nonzeroHeight, oneOwnerNonzeroHeight, overlapNonzeroHeight, gapNonzeroHeight;
        long nonzeroPrimaryCorrection, nonzeroNeighborCorrection, nonFinite, waterDifferent, branchDifferent, strictOwnerSwap;
        long outsidePrimaryLattice, outsideNeighborLattice;
        double maxHeight, maxPrimaryCorrection, maxNeighborCorrection, sumHeight;
        int maxX, maxZ;

        void add(int x, int z, BlockSample a, BlockSample b, int ai, int bi, boolean swap) {
            samples++;
            int owned = (a.owned ? 1 : 0) + (b.owned ? 1 : 0);
            if (owned == 0) noOwner++; else if (owned == 1) oneOwner++; else twoOwners++;
            if (ai < 0) outsidePrimaryLattice++;
            if (bi < 0) outsideNeighborLattice++;
            if (swap) strictOwnerSwap++;
            if (Double.compare(a.water, b.water) != 0) waterDifferent++;
            if (a.landform != b.landform || a.absolute != b.absolute || (a.stream >= 0) != (b.stream >= 0)
                || (a.lake >= 0) != (b.lake >= 0)) branchDifferent++;
            if (a.correction != 0.0) nonzeroPrimaryCorrection++;
            if (b.correction != 0.0) nonzeroNeighborCorrection++;
            if (!Double.isFinite(a.height) || !Double.isFinite(b.height) || !Double.isFinite(a.correction) || !Double.isFinite(b.correction)) {
                nonFinite++;
                return;
            }
            double difference = Math.abs(a.height - b.height);
            if (difference != 0.0) {
                nonzeroHeight++;
                if (owned == 0) gapNonzeroHeight++; else if (owned == 1) oneOwnerNonzeroHeight++; else overlapNonzeroHeight++;
            }
            sumHeight += difference;
            if (difference > maxHeight) { maxHeight = difference; maxX = x; maxZ = z; }
            maxPrimaryCorrection = Math.max(maxPrimaryCorrection, Math.abs(a.correction));
            maxNeighborCorrection = Math.max(maxNeighborCorrection, Math.abs(b.correction));
        }

        Map<String, Object> describe() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("integerBlocks", samples);
            out.put("ownedByNeither", noOwner); out.put("ownedByExactlyOne", oneOwner); out.put("ownedByBoth", twoOwners);
            out.put("rawHeightDifferenceNonzero", nonzeroHeight);
            out.put("singleOwnerHeightDifferenceNonzero", oneOwnerNonzeroHeight);
            out.put("overlapHeightDifferenceNonzero", overlapNonzeroHeight); out.put("gapHeightDifferenceNonzero", gapNonzeroHeight);
            out.put("maxAbsHeightDifference", maxHeight);
            out.put("maxHeightDifferenceCoordinate", maxHeight == 0.0 ? List.of() : List.of(maxX, maxZ));
            out.put("meanAbsHeightDifferenceFinite", samples == nonFinite ? 0.0 : sumHeight / (samples - nonFinite));
            out.put("primaryCorrectionNonzero", nonzeroPrimaryCorrection); out.put("neighborCorrectionNonzero", nonzeroNeighborCorrection);
            out.put("maxAbsPrimaryCorrection", maxPrimaryCorrection); out.put("maxAbsNeighborCorrection", maxNeighborCorrection);
            out.put("waterDifferent", waterDifferent); out.put("publicBranchStateDifferent", branchDifferent);
            out.put("strictOwnerSwapBlocks", strictOwnerSwap); out.put("nonFiniteSamples", nonFinite);
            out.put("outsidePrimaryLattice", outsidePrimaryLattice); out.put("outsideNeighborLattice", outsideNeighborLattice);
            return out;
        }
    }

    private record Span(int min, int max) {}
    private record CellBounds(int minX, int minZ, int maxX, int maxZ) {}

    private static CellBounds cellBounds(PreparationLattice lat, int node) {
        int x = node % lat.width(), z = node / lat.width(), spacing = lat.spacing();
        int minX = lat.blockX(x) - spacing / 2, minZ = lat.blockZ(z) - spacing / 2;
        int maxX = minX + spacing - 1, maxZ = minZ + spacing - 1;
        // Match the reader's multiply-by-inverse arithmetic, including ties at integer block coordinates.
        while (nearestAxis(lat.originX(), spacing, minX) < x) minX++;
        while (nearestAxis(lat.originX(), spacing, Math.subtractExact(minX, 1)) == x) minX--;
        while (nearestAxis(lat.originX(), spacing, maxX) > x) maxX--;
        while (nearestAxis(lat.originX(), spacing, Math.addExact(maxX, 1)) == x) maxX++;
        while (nearestAxis(lat.originZ(), spacing, minZ) < z) minZ++;
        while (nearestAxis(lat.originZ(), spacing, Math.subtractExact(minZ, 1)) == z) minZ--;
        while (nearestAxis(lat.originZ(), spacing, maxZ) > z) maxZ--;
        while (nearestAxis(lat.originZ(), spacing, Math.addExact(maxZ, 1)) == z) maxZ++;
        return new CellBounds(minX, minZ, maxX, maxZ);
    }

    private static int nearestAxis(int origin, int spacing, int block) {
        return (int) Math.floor(((double) block - origin) * (1.0 / spacing) + 0.5);
    }

    private static final class Region {
        final TreeMap<Integer, List<Span>> rows = new TreeMap<>();
        boolean normalized;

        void rectangle(int minX, int minZ, int maxX, int maxZ) {
            for (long z = minZ; z <= maxZ; z++) rows.computeIfAbsent((int) z, ignored -> new ArrayList<>()).add(new Span(minX, maxX));
            normalized = false;
        }

        void normalize() {
            if (normalized) return;
            for (var row : rows.entrySet()) {
                List<Span> spans = row.getValue();
                spans.sort(Comparator.comparingInt(Span::min));
                List<Span> merged = new ArrayList<>();
                for (Span span : spans) {
                    if (merged.isEmpty() || (long) span.min > (long) merged.get(merged.size() - 1).max + 1) merged.add(span);
                    else {
                        Span last = merged.remove(merged.size() - 1);
                        merged.add(new Span(last.min, Math.max(last.max, span.max)));
                    }
                }
                row.setValue(merged);
            }
            normalized = true;
        }

        boolean contains(int x, int z) {
            normalize();
            List<Span> spans = rows.get(z);
            if (spans == null) return false;
            int low = 0, high = spans.size() - 1;
            while (low <= high) {
                int middle = (low + high) >>> 1;
                Span span = spans.get(middle);
                if (x < span.min) high = middle - 1;
                else if (x > span.max) low = middle + 1;
                else return true;
            }
            return false;
        }

        static Region union(Region a, Region b) {
            Region out = new Region();
            for (Region input : List.of(a, b)) {
                input.normalize();
                input.rows.forEach((z, spans) -> out.rows.computeIfAbsent(z, ignored -> new ArrayList<>()).addAll(spans));
            }
            out.normalize();
            return out;
        }

        Region expand(int blocks) {
            normalize();
            Region out = new Region();
            rows.forEach((z, spans) -> {
                for (Span span : spans) out.rectangle(Math.subtractExact(span.min, blocks), Math.subtractExact(z, blocks),
                    Math.addExact(span.max, blocks), Math.addExact(z, blocks));
            });
            out.normalize();
            return out;
        }

        long blocks() {
            normalize();
            long count = 0;
            for (List<Span> spans : rows.values()) for (Span span : spans) count += (long) span.max - span.min + 1;
            return count;
        }

        Map<String, Object> describe() { return Map.of("rows", rows.size(), "integerBlocks", blocks()); }

        void write(Path path) throws IOException {
            normalize();
            try (BufferedWriter writer = Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW)) {
                writer.write("z,minX,maxX,integerBlocks\n");
                for (var row : rows.entrySet()) for (Span span : row.getValue()) {
                    writer.write(row.getKey() + "," + span.min + "," + span.max + "," + ((long) span.max - span.min + 1) + "\n");
                }
            }
        }
    }

    private static Map<String, Object> writeFrozenNodes(Side side, IntOpenHashSet nodes, Path path) throws IOException {
        int[] ordered = nodes.toIntArray();
        Arrays.sort(ordered);
        long missingOwned = 0, nonzero = 0;
        double max = 0.0;
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW)) {
            writer.write("node,x,z,cellMinX,cellMaxX,cellMinZ,cellMaxZ,inputKind,inputOwned,storedFlags,rawDz,correctionBlocks\n");
            for (int node : ordered) {
                int x = side.lattice.blockX(node % side.lattice.width()), z = side.lattice.blockZ(node / side.lattice.width());
                CellBounds cell = cellBounds(side.lattice, node);
                int flags = flags(side, node), dz = dz(side, node);
                if ((flags & StoredForm.OWNED) == 0) missingOwned++;
                if (dz != 0) nonzero++;
                max = Math.max(max, Math.abs(dz * StoredForm.DZ_QUANTUM));
                writer.write(node + "," + x + "," + z + "," + cell.minX + "," + cell.maxX + "," + cell.minZ + ","
                    + cell.maxZ + "," + side.kinds[node] + "," + side.owned[node] + "," + flags + "," + dz + ","
                    + (dz * StoredForm.DZ_QUANTUM) + "\n");
            }
        }
        return Map.of("nodes", ordered.length, "missingOutputOwned", missingOwned, "nonzeroNodeDz", nonzero,
            "maxAbsNodeDz", max, "allNodesCsv", path.getFileName().toString());
    }

    private static int nearestNode(PreparationLattice lat, int x, int z) {
        double inverse = 1.0 / lat.spacing();
        double u = ((double) x - lat.originX()) * inverse, v = ((double) z - lat.originZ()) * inverse;
        int floorX = (int) Math.floor(u), floorZ = (int) Math.floor(v);
        if (floorX < 0 || floorZ < 0 || floorX >= lat.width() || floorZ >= lat.height()) return -1;
        int i = (int) Math.floor(u + 0.5), j = (int) Math.floor(v + 0.5);
        return i < 0 || j < 0 || i >= lat.width() || j >= lat.height() ? -1 : j * lat.width() + i;
    }

    private static StoredForm.Tile tile(Side side, int node) {
        if (node < 0) return null;
        int x = node % side.lattice.width(), z = node / side.lattice.width();
        return side.result.stored.tiles[(z / StoredForm.TILE) * side.result.stored.header.tilesX + x / StoredForm.TILE];
    }

    private static int tileIndex(Side side, int node) {
        int x = node % side.lattice.width(), z = node / side.lattice.width();
        return (z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO;
    }

    private static int flags(Side side, int node) {
        StoredForm.Tile tile = tile(side, node);
        return tile == null ? 0 : tile.flags[tileIndex(side, node)] & 255;
    }

    private static int dz(Side side, int node) {
        StoredForm.Tile tile = tile(side, node);
        return tile == null ? 0 : tile.dz[tileIndex(side, node)];
    }

    private static Map<String, Object> describe(Side side) {
        long[] kinds = new long[4];
        long ownedLand = 0, lost = 0;
        for (int n = 0; n < side.kinds.length; n++) {
            kinds[side.kinds[n]]++;
            if (side.kinds[n] == HydrologyInput.LAND && side.owned[n] != 0) {
                ownedLand++;
                if ((flags(side, n) & StoredForm.OWNED) == 0) lost++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("descriptor", describe(side.descriptor));
        out.put("lattice", side.lattice);
        out.put("storedHash", side.result.contentHash);
        out.put("empty", side.result.empty);
        out.put("excludedNodes", side.result.excludedNodes);
        out.put("inputKindCounts", Map.of("OCEAN", kinds[0], "LAND", kinds[1], "OUTSIDE", kinds[2], "FOREIGN_LAND", kinds[3]));
        out.put("inputOwnedLandNodes", ownedLand);
        out.put("inputOwnedLandWithoutOutputOwned", lost);
        Object partition = side.result.statistics.get("12_partition");
        out.put("partition", partition == null ? Map.of("present", false) : partition);
        out.put("conservativeRetentionAllowanceBytes", retainedBytes(side));
        return out;
    }

    private static Map<String, Object> describe(HydrologyDomainDescriptor domain) {
        return Map.of("id", domain.id().value(), "coarseSpacing", domain.coarseSpacing(), "coarseNodes", domain.coarseLandMask().length,
            "anchorX", domain.canonicalAnchorX(), "anchorZ", domain.canonicalAnchorZ(), "landBounds", domain.landBounds(),
            "samplingBounds", domain.samplingBounds(), "algorithmVersion", domain.algorithmVersion(), "content", Long.toUnsignedString(domain.contentHash(), 16));
    }

    private static Map<String, Object> describe(Boundary boundary) {
        return Map.of("neighborId", boundary.neighbor.id().value(), "supportNodePairs", boundary.supportPairs,
            "faceAdjacentPairs", boundary.facePairs, "diagonalAdjacentPairs", boundary.diagonalPairs, "distanceTwoPairs", boundary.distanceTwoPairs,
            "uniqueOwnedFrozenNodes", boundary.frozen.size(), "uniqueOwnedAdjacentNodes", boundary.adjacent.size(),
            "uniqueForeignNodes", boundary.foreignNodes, "frozenBlockFootprint", boundary.band.describe(), "geometricJoin", boundary.join.describe());
    }

    private static Map<String, Object> describe(Scan scan) {
        return Map.of("inputForeignNodes", scan.foreignNodes, "foreignNodesTouchingOwnedSupport", scan.touchingForeignNodes,
            "allSupportNodePairs", scan.supportPairs, "allUniqueOwnedFrozenNodes", scan.frozen.size(),
            "allUniqueOwnedAdjacentNodes", scan.adjacent.size(), "pairedDomains", scan.boundaries.size(),
            "selfAssignedForeignPairs", scan.self == null ? 0 : scan.self.supportPairs, "nonPrimaryReversePairsNotMeasured", scan.nonTargetPairs);
    }

    private static Map<String, Object> definitions() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("supportNodes", "Every input FOREIGN_LAND with input LAND/owned within Chebyshev distance 2; every own/foreign pair is recorded.");
        out.put("neighborIdentity", "Exact NearestCoarseLand query with a valid primary coarse witness; resolve the connected component at that exact coarse node.");
        out.put("entireFrozenBand", "Union of both sides' nearest-node integer-block cells for owned LAND in the radius-2 support of this pair; match reader inverse-spacing arithmetic, with no assumed shared spacing.");
        out.put("geometricJoin", "All face-adjacent contact edges: one integer-block row on each side; all diagonal contacts: the four corner blocks. Union both lattices.");
        out.put("readerOwnershipTransition", "Every measured block whose two-reader ownership signature differs from a cardinal neighbor; measured region is full band plus one block halo and geometric join.");
        out.put("strictOwnerSwap", "A cardinal adjacency directly changes primary-only to neighbor-only, or the reverse; transitions involving gap/overlap remain separate raw ownership evidence.");
        out.put("sameBase", "Both readers receive the same float heightmap.applyTerrain(cell.reset(),x,z).height * worldHeight at each actual integer block.");
        out.put("nonzeroCsv", "All nonzero raw reader-height differences OR either nonzero correction, plus nonfinite heights; no row cap. all-samples.csv also retains every zero and branch/ownership change.");
        out.put("branchMarkers", "Public BlockSample landform/absolute/water/stream/lake/floor/relative, not instrumentation of private reader branches. Stream/lake IDs are local to each stored form.");
        out.put("landformCodes", Map.of("NONE", 0, "WALL", 1, "FLOODPLAIN", 2, "FILLED", 3, "BANK", 4, "CHANNEL", 5, "LAKE", 6, "SEA", 7));
        out.put("ownershipSignatures", Map.of("NEITHER", 0, "PRIMARY_ONLY", 1, "NEIGHBOR_ONLY", 2, "BOTH", 3));
        out.put("interpretation", "Raw ownership overlap/gap is not automatically a height seam. Outer frozen-band spline contributions are measured, never hidden by widening the band.");
        return out;
    }

    private static void write(Path path, Object value) throws IOException {
        try (var writer = Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW)) {
            new GsonBuilder().setPrettyPrinting().create().toJson(value, writer);
        }
    }
}
