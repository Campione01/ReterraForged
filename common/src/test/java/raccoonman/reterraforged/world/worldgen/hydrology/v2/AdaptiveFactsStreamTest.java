package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

public class AdaptiveFactsStreamTest {
    /** A real ownership payload crossing the storage adapter's page boundary. */
    public static AdaptiveFacts ownership(int count) {
        return AdaptiveFacts.EMPTY.withBlockFacts(BlockFacts.EMPTY.withUnattachedRuns(count, sink -> {
            for (int z = 0; z < count; z++) sink.add(z, -z, z + 1);
        }));
    }

    /** Ordered runs pack to very little. The random ones behind them keep about three quarters of their size. */
    public static AdaptiveFacts runs(int ordered, int random) {
        var source = new Random(random);
        return AdaptiveFacts.EMPTY.withBlockFacts(BlockFacts.EMPTY.withUnattachedRuns(ordered + random, sink -> {
            for (int z = 0; z < ordered; z++) sink.add(z, -z, z + 1);
            for (int i = 0; i < random; i++) {
                sink.add(ordered + i, -1 - source.nextInt(Integer.MAX_VALUE), source.nextInt(Integer.MAX_VALUE));
            }
        }));
    }

    /** On so many lines, eight strips of pages, lie the block rows of everySection. */
    private static final int LINES = 256;

    /** Every section of the payload: so many wet columns, two corridors, a coast, two events, so many block rows and as many runs. */
    public static AdaptiveFacts everySection(int wet, int rows) {
        var profile = new Profile(128, 32, 4);
        var flow = new AdaptiveDrainage(new Domain(new Bounds(0, 0, 256, 128), profile, new Coast(), 2), SolveControl.NONE)
            .solveBase(new Round6Contracts.EpochKey("coast", 15, 0));
        var shore = new java.util.ArrayList<LakeShoreRefinement.WetColumn>(wet);
        for (int i = 0; i < wet; i++) shore.add(new LakeShoreRefinement.WetColumn(i, i % 7, 1, -0.0, 2, i % 5));
        var key = new Round6Contracts.EpochKey("河", 15, 1);
        var capture = new Round6Contracts.EventReceipt(key, 0, Round6Contracts.EventKind.CAPTURE, 1, 1, 2, 3, 4, 19, 7);
        var cutoff = new Round6Contracts.EventReceipt(key, 1, Round6Contracts.EventKind.CUTOFF, 2, 1, 1, 1, 1, 7, 19);
        BlockFacts columns;
        try (var table = new BlockFacts.Packer(rows, BlockCompositionAssembly.Lease.none(), "block-material")) {
            int line = Math.ceilDiv(rows, LINES);
            for (int i = 0; i < rows; i++) table.add(row(4 * (i % line), i / line - LINES / 2, i % 3 != 0));
            columns = table.finish();
        }
        return AdaptiveFacts.of(new LakeShoreRefinement(shore), List.of(corridor(1), corridor(2)), flow)
            .withEpochHistory(new EpochHistoryFacts(List.of(new EpochHistoryFacts.Event(capture, corridor(1), corridor(2)),
                new EpochHistoryFacts.Event(cutoff, corridor(2), corridor(1)))))
            .withLandformFacts(captureTerrain(capture))
            .withBlockFacts(columns.withUnattachedRuns(rows, sink -> {
                for (int z = 0; z < rows; z++) sink.add(z, -z, z + 1);
            }));
    }

    /** What a file has behind the block rows of a landmass without runs: so many wet columns and the other sections of everySection. */
    public static AdaptiveFacts withoutBlocks(int wet) {
        return everySection(wet, 2).withBlockFacts(BlockFacts.EMPTY);
    }

    /** Holds the block rows of rivers and of unlike. */
    public static final StoredForm.Header RIVER_LATTICE = BlockPagesTest.LATTICE;

    /** Block rows as rivers leave them, in more than two frames of a stored file, a few runs, and two wet columns, corridors and events. */
    public static AdaptiveFacts rivers() {
        return everySection(2, 2).withBlockFacts(BlockFacts.of(BlockPagesTest.landmass()).withUnattachedRuns(2, runs -> {
            runs.add(-9, -10, -3);
            runs.add(4, 2, 8);
        }));
    }

    /** So many block rows of which no two have the same section or sources. */
    public static AdaptiveFacts unlike(int rows) {
        var random = new Random(rows);
        var gravel = Round6Contracts.Material.BED_GRAVEL;
        try (var table = new BlockFacts.Packer(rows, BlockCompositionAssembly.Lease.none(), "block-material")) {
            for (int i = 0; i < rows; i++) {
                int bed = 60 + random.nextInt(8);
                long material = random.nextLong(Long.MAX_VALUE), geometry = random.nextLong(Long.MAX_VALUE);
                table.add(new BlockFacts.Column(i % 2048, i / 2048, bed, bed + 2, Round6Contracts.WetKind.RIVER, gravel, 1, material, false, geometry,
                    new BlockFacts.Section(bed + 5, bed - 3, random.nextDouble(), random.nextDouble()), List.of(),
                    List.of(new BlockFacts.Layer(gravel, material, bed, bed)), true));
            }
            return AdaptiveFacts.EMPTY.withBlockFacts(table.finish());
        }
    }

    /** Land in the west of x = 128, sea in the east. */
    private static final class Coast implements Source {
        private GraphSize graph;

        @Override public void graphReady(GraphSize size) { graph = size; }

        @Override public Coverage coverage(Bounds box) {
            long sea = (long) Math.max(0, box.x1() - Math.max(128, box.x0())) * (box.z1() - box.z0());
            return new Coverage(box.area() - sea, sea, 0, 0);
        }

        @Override public Site exactSample(int x, int z) {
            if (x >= 128) return new Site(x, z, new Sample(0, 0), Kind.SEA, Round6Contracts.Terminal.SEA, 7);
            return new Site(x, z, new Sample(1, 1), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            if (from.site().x() > to.site().x()) return null;
            return new Crossing(127, 63, 128, 63, 1, true);
        }
    }

    /** Every later pass over the facts fails when it reaches this run. Nothing else of a finished form can fail. */
    public static void breakAt(AdaptiveFacts facts, int run) {
        try {
            var runs = BlockFacts.class.getDeclaredField("runs");
            runs.setAccessible(true);
            Object rows = runs.get(facts.blockFacts());
            var pages = rows.getClass().getDeclaredField("pages");
            pages.setAccessible(true);
            var ints = (int[][]) pages.get(rows);
            ints[3 * run / ints[0].length] = null;
        } catch (ReflectiveOperationException changed) {
            throw new AssertionError(changed);
        }
    }

    @Test
    void nativeRetainedBoundsSeparateSharedCoverageFromFinalBlocks() {
        var coast = new Coast();
        var profile = new Profile(128, 32, 4);
        var domain = new Domain(new Bounds(0, 0, 256, 128), profile, coast, 2);
        var drainage = new AdaptiveDrainage(domain, SolveControl.NONE);
        var graph = coast.graph;
        assertEquals(2, graph.leaves());
        assertEquals(1, graph.ownedLeaves());
        long directory = 64 + arrayBytes(16);
        long shell = 80 + 176 + directory;
        long corridors = 32 + 96 + arrayBytes(48 * 65) + arrayBytes(8 * 64);
        long shore = 32 + 32 + arrayBytes(8 * 16384) + 64 * 16384 + arrayBytes(6 * 16384);
        assertEquals(shell + corridors + shore, AdaptiveFacts.aprioriBaseBytes(graph, profile, 32768, true));
        long upper = AdaptiveFacts.aprioriRetainedBytes(graph, true);
        assertEquals(shell + 192 + 136 + (1L << 18) + 2048 + 5L * (Integer.MAX_VALUE - 16 - AdaptiveCoverage.encodedBytes(2)), upper);
        assertEquals(2 * arrayBytes(8192), AdaptiveFacts.aprioriRetainedBytes(graph, false) - upper);

        var flow = drainage.solveBase(new Round6Contracts.EpochKey("coast", 15, 0));
        var lake = new LakeShoreRefinement(List.of(new LakeShoreRefinement.WetColumn(0, 0, 1, 0, 2, 0)));
        var base = AdaptiveFacts.of(lake, List.of(), flow);
        var facts = base.withBlockFacts(ownership(5462).blockFacts());
        long whileLive = AdaptiveFacts.actualRetainedBytes(facts, true);
        long after = AdaptiveFacts.actualRetainedBytes(facts, false);
        assertEquals(shell + LakeShoreRefinement.actualShoreBytes(lake), AdaptiveFacts.actualBaseBytes(facts, true));
        assertEquals(base.additionalBytes() + AdaptiveFacts.actualBlockBytes(facts.blockFacts()), whileLive);
        assertEquals(facts.coverage().bytes() - facts.coverage().additionalBytes(), after - whileLive);
        assertTrue(whileLive <= upper);
        assertEquals(facts.additionalBytes(), whileLive);
        assertEquals(facts.bytes(), after);
        assertSlices(facts);
        var decoded = AdaptiveFacts.decode(facts.encode());
        assertEquals(decoded.bytes(), AdaptiveFacts.actualRetainedBytes(decoded, true));
        assertSlices(decoded);
        // Small enough for every position, so that both ends of a range cut each leaf everywhere.
        assertSlices(base);
        assertSlices(AdaptiveFacts.decode(base.encode()));
        assertThrows(IllegalArgumentException.class, () -> AdaptiveFacts.aprioriBlockBytes(Integer.MAX_VALUE));
    }

    @Test
    void historyBoundsIncludeCoarseCapturePathsAndLateTraces() {
        var profile = new Profile(256, 64, 8);
        long upper = EpochHistoryFacts.aprioriHistoryBytes(1, profile, 500, 15, "河");
        long shorter = EpochHistoryFacts.aprioriHistoryBytes(1, profile, 499, 15, "河");
        assertEquals(5 * 2 * 32, upper - shorter);
        long narrower = EpochHistoryFacts.aprioriHistoryBytes(1, new Profile(128, 32, 4), 500, 15, "河");
        assertEquals((64 * 15 + 15) * 2 * 32 * 64, upper - narrower);
        var key = new Round6Contracts.EpochKey("河", 15, 1);
        var capture = new Round6Contracts.EventReceipt(key, 0, Round6Contracts.EventKind.CAPTURE, 1, 1, 2, 3, 4, 19, 7);
        var cutoff = new Round6Contracts.EventReceipt(key, 1, Round6Contracts.EventKind.CUTOFF, 2, 1, 1, 1, 1, 7, 19);
        var history = new EpochHistoryFacts(List.of(new EpochHistoryFacts.Event(capture, corridor(1), corridor(2)),
            new EpochHistoryFacts.Event(cutoff, corridor(2), corridor(1))));
        var before = ownership(1).withEpochHistory(history);
        var after = before.withLandformFacts(captureTerrain(capture));
        long archived = EpochHistoryFacts.actualHistoryBytes(history);
        long features = LandformFacts.actualLandformBytes(after.landformFacts(), history);
        assertTrue(archived <= upper);
        assertTrue(features <= LandformFacts.aprioriLandformBytes());
        assertEquals(archived + features + AdaptiveFacts.actualBlockBytes(after.blockFacts()) + 80,
            AdaptiveFacts.actualRetainedBytes(after, false));
        assertEquals(features, after.bytes() - before.bytes());
        assertSlices(after);
        assertEquals(after.encode().length, AdaptiveFacts.actualEncodedBytes(after));
        assertTrue(AdaptiveFacts.actualEncodedBytes(after) > AdaptiveFacts.actualEncodedBytes(before));
        assertTrue(AdaptiveFacts.actualEncodedBytes(after) <= AdaptiveFacts.aprioriEncodedBytes());
        assertEquals(0, AdaptiveFacts.actualRetainedBytes(AdaptiveFacts.EMPTY, false));
        assertThrows(IllegalArgumentException.class, () -> FineCorridor.aprioriCorridorBytes(-1, profile));
        assertThrows(IllegalArgumentException.class, () -> LakeShoreRefinement.aprioriShoreBytes(1, 0));
    }

    @Test
    void shoreIndexPreservesSignedOrderCollisionsAndCanonicalSpans() {
        var rows = List.of(
            new LakeShoreRefinement.WetColumn(Integer.MIN_VALUE, Integer.MIN_VALUE, 1, 0, 2, 0),
            new LakeShoreRefinement.WetColumn(-1, 1, 1, 0, 2, 0),
            new LakeShoreRefinement.WetColumn(0, 0, -0.0, -1, 2, 0),
            new LakeShoreRefinement.WetColumn(0, 9, 1, 0, 2, 0),
            new LakeShoreRefinement.WetColumn(0, 18, 1, 0, 2, 0),
            new LakeShoreRefinement.WetColumn(Integer.MAX_VALUE, Integer.MAX_VALUE, 1, 0, 2, 0));
        var shore = new LakeShoreRefinement(rows);
        var first = corridor(1);
        var second = corridor(2);
        var facts = AdaptiveFacts.of(shore, List.of(second, first), null);
        byte[] expected = AdaptiveFacts.of(shore, List.of(first, second), null).encode();
        long index = 32 + 32 + arrayBytes(8L * rows.size()) + 64L * rows.size() + arrayBytes(9L * Integer.BYTES);
        long spans = 32 + 2 * (96 + arrayBytes(12L * Double.BYTES) + arrayBytes(Double.BYTES));
        for (var product : List.of(facts, AdaptiveFacts.decode(expected))) {
            var lake = product.lakeShore();
            for (var row : rows) assertEquals(row, lake.at(row.x(), row.z()));
            assertNull(lake.at(0, 27));
            assertNull(lake.at(0, 0, 0.0));
            assertEquals(rows.get(2), lake.at(0, 0, -0.0));
            assertEquals(rows.get(2), lake.nearest(0, 0, 0, 9, 0, 4.5));
            assertEquals(rows, lake.columns());
            assertEquals(80 + index + spans, product.bytes());
            assertEquals(product.bytes(), product.additionalBytes());
            assertArrayEquals(expected, product.encode());
            assertSlices(product);
        }
        assertNull(new LakeShoreRefinement(List.of()).at(0, 0));
        assertThrows(IllegalArgumentException.class, () -> new LakeShoreRefinement(List.of(rows.get(0), rows.get(0))));
    }

    /** Every range is the same slice of the single pass, wherever it cuts a header, a row or an inserted run. */
    private static void assertSlices(AdaptiveFacts facts) {
        assertTrue(facts.addressable());
        byte[] all = facts.encode();
        assertEquals(all.length, facts.encodedBytes());
        for (int step : new int[]{1, 7, 4093, all.length}) {
            if (all.length / step > 5000) continue;
            var joined = new ByteArrayOutputStream(all.length);
            for (int from = 0; from < all.length; from += step) joined.writeBytes(slice(facts, from, Math.min(all.length, from + step)));
            assertArrayEquals(all, joined.toByteArray(), "step " + step);
        }
        var random = new Random(all.length);
        for (int i = 0; i < 400; i++) {
            int from = random.nextInt(all.length + 1), to = from + random.nextInt(1 + Math.min(all.length - from, 1 << random.nextInt(16)));
            assertArrayEquals(Arrays.copyOfRange(all, from, to), slice(facts, from, to), from + ".." + to);
        }
        assertThrows(IndexOutOfBoundsException.class, () -> facts.writeRange(new ByteArrayOutputStream(), 0, all.length + 1L));
    }

    private static byte[] slice(AdaptiveFacts facts, int from, int to) {
        var part = new ByteArrayOutputStream(to - from);
        try {
            facts.writeRange(part, from, to);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return part.toByteArray();
    }

    @Test
    void mergedRowsHaveTheirOwnAddresses() {
        int rows = 9000;
        var lease = BlockCompositionAssembly.Lease.none();
        BlockFacts input, merged;
        try (var source = new BlockFacts.Packer(rows, lease, "block-material")) {
            for (int i = 0; i < rows; i++) source.add(row(4 * i, i % 3 != 0));
            input = source.finish();
        }
        // Whole insertion words, runs across a word, promotions next to insertions and long untouched stretches.
        try (var output = new PageMerge(input, rows + 200 + rows / 9, lease)) {
            for (int i = 0; i < 200; i++) output.insert(row(4 * i - 4 * 200, false));
            int added = 200;
            for (int i = 0; i < rows; i++) {
                output.keep(i, i % 3 != 0 && (i < 3000 || i % 97 == 0));
                if (i > 4000 && i % 5 == 0 && added < 200 + rows / 9) {
                    output.insert(row(4 * i + 1, false));
                    added++;
                }
            }
            for (int i = 0; added < 200 + rows / 9; i++, added++) output.insert(row(4 * rows + i, false));
            merged = output.finish();
        }
        assertSlices(AdaptiveFacts.EMPTY.withBlockFacts(input));
        assertSlices(AdaptiveFacts.EMPTY.withBlockFacts(merged));
        assertSlices(AdaptiveFacts.EMPTY.withBlockFacts(merged.withUnattachedRuns(777, sink -> {
            for (int z = 0; z < 777; z++) sink.add(z, -z, z + 1);
        })));
    }

    private static BlockFacts.Column row(int x, boolean survey) { return row(x, -1, survey); }

    private static BlockFacts.Column row(int x, int z, boolean survey) {
        var layers = List.of(new BlockFacts.Layer(Round6Contracts.Material.BED_GRAVEL, 6, 80, 80));
        return survey ? new BlockFacts.Column(x, z, 80, 83, Round6Contracts.WetKind.RIVER, Round6Contracts.Material.BED_GRAVEL, 1, 6,
                false, 6, new BlockFacts.Section(90, 81, -0.0, 1.5), List.of(), layers, true)
            : new BlockFacts.Column(x, z, 90, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY, Round6Contracts.Material.BASE, 0,
                Round6Contracts.NO_KEY, false, Round6Contracts.NO_KEY, null, List.of());
    }

    private static FineCorridor.Span corridor(int reach) {
        return FineCorridor.Span.restore(reach, reach, reach + 1, 0,
            new double[]{reach, -0.0, 2, 1, 1, 0, reach + 1, 0, 2, 1, 1, 1}, new double[]{1});
    }

    @Test
    void pendingHistoryKeepsRolledBackSpanGapsAndTheLiveCutoff() {
        var key = new Round6Contracts.EpochKey("河", 30, 1);
        var old = new CaptureEvidence.Path(
            new double[]{0, -0.0, 2, Double.NaN, 1, 0, 1, Double.NaN, 2, 0, 0, 1}, 1, 1);
        var live = new CaptureEvidence.Path(
            new double[]{0, -0.0, 2, Double.NaN, 0, 1, 1, Double.NaN, 0, 2, 0, 1}, 2, 0);
        var routes = new CaptureEvidence.Result(1, 2, old, live, 64, 64, 256, 256, 64, 64, 1, 0);
        var trial = new CaptureTerrainTrial.Receipt(0, routes, List.of(), 0, 0, 1);
        var history = new EpochEventHistory(1);
        history.begin(key);
        assertTrue(history.stageCapture(trial));
        history.rollback();
        assertNull(history.geometry(0));
        assertEquals(0, history.committedCaptures());

        history.begin(key);
        assertTrue(history.stageCapture(trial));
        assertFalse(history.room(Round6Contracts.EventKind.CAPTURE));
        history.eligibleLength(3500);
        var bend = new Planform.EpochReach(4, 8, new double[]{0, 1, 1, 2, 3}, new double[]{0, 0, 1, 1, 1},
            new double[5], new double[5], new double[]{1, 1, 1, 1, 1}, new double[5], new double[5], new long[5]);
        var former = bend.formerBend(1, 3);
        var current = bend.withoutBend(1, 3);
        assertTrue(history.stageCutoff(key, 4, 8, former, current));
        assertEquals(1, history.committedCaptures());
        history.publish();
        assertSame(current, history.geometry(5));
        assertNotNull(history.captureSite(0));
        var capture = new Round6Contracts.EventReceipt(key, 0, Round6Contracts.EventKind.CAPTURE, 0, 1, 2, 1, 2, 2, 3);
        var cutoff = new Round6Contracts.EventReceipt(key, 1, Round6Contracts.EventKind.CUTOFF, 4, 8, 8, 8, 8, 4, 5);
        var expected = new EpochHistoryFacts(List.of(new EpochHistoryFacts.Event(capture, old, live),
            new EpochHistoryFacts.Event(cutoff, former, current)));
        var stored = history.stored();
        assertArrayEquals(AdaptiveFacts.EMPTY.withEpochHistory(expected).encode(),
            AdaptiveFacts.EMPTY.withEpochHistory(stored).encode());
        float[] empty = new float[0];
        int[] none = new int[0];
        var vectors = ChannelVectors.of(new int[]{0}, empty, empty, empty, empty, empty, none, none,
            new byte[0], empty, none, 0, 0, 1, 1, new int[2], none);
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, 2, 3, 63, new ReadParameters());
        var form = new StoredForm(header, new StoredForm.Tile[]{null}, vectors);
        assertEquals(ContentHash.of(form.withEpochHistory(expected)), ContentHash.of(form.withEpochHistory(stored)));
        assertEquals(3 * (48 + 4 * arrayBytes(24)) + 112 + 9 * arrayBytes(32),
            EpochEventHistory.actualEventGeometryBytes(stored));
        assertEquals(256 + 2 * arrayBytes(12) + 2 * arrayBytes(8),
            EpochEventHistory.actualCaptureArchiveScratchBytes(3, 3, 1));
        assertEquals(2 * (96 + 32), EpochEventHistory.actualEventDirectoryBytes(2, 1, 2, false)
            - EpochEventHistory.actualEventDirectoryBytes(2, 1, 2, true));
        assertEquals(1_535_968, EpochEventHistory.aprioriEventDirectoryBytes(30, 5, false));
        assertEquals(1_629_933_920,
            EpochEventHistory.aprioriEventGeometryBytes(new Profile(256, 64, 8), 5_034_017, 30, 5));
        assertEquals(40_901_936, EpochEventHistory.aprioriCaptureArchiveScratchBytes(5_034_017));
        assertEquals(322_177_312, EpochEventHistory.aprioriCapturePathBytes(5_034_017, false));
        assertEquals(335_763_200, EpochEventHistory.aprioriCapturePathBytes(3_149_144, true));
        assertEquals(arrayBytes(128L * 32), EpochEventHistory.actualCapturePathBytes(64, 65, true)
            - EpochEventHistory.actualCapturePathBytes(64, 65, false));
        assertEquals(48 + arrayBytes(65L * 32) + arrayBytes(128L * 32),
            EpochEventHistory.actualCapturePathBytes(65, 2, true));
        assertThrows(IllegalArgumentException.class,
            () -> EpochEventHistory.actualCapturePathBytes(2, (1 << 28) + 1, true));
        assertThrows(IllegalArgumentException.class,
            () -> EpochEventHistory.actualEventDirectoryBytes(65, 0, 65, false));
        assertThrows(IllegalArgumentException.class, () -> EpochEventHistory.actualCaptureArchiveScratchBytes(3, 3, 2));
    }

    @Test
    void captureProposalReleasesTheBaselineButKeepsPendingDebits() {
        // First classification, thirty split/update pairs and 32 final updates.
        long proposal = EpochEventHistory.aprioriCaptureProposalBytes(513, 20, 30, 32);
        assertEquals(EpochEventHistory.actualCaptureProposalBytes(513, 20, 93 * 513), proposal);
        assertEquals(arrayBytes(4L * 93 * 513) - arrayBytes(4L * 32),
            proposal - EpochEventHistory.actualCaptureProposalBytes(513, 20, 32));
        long ledger = EpochEventHistory.aprioriCaptureLedgerBytes(30, 5);
        long published = EpochEventHistory.actualCaptureLedgerBytes(30, 5, 254, 0);
        assertEquals(254 * 64 + arrayBytes(8 * 254) - arrayBytes(0), ledger - published);
        assertEquals(ledger, EpochEventHistory.actualCaptureLedgerBytes(30, 5, 254, 254));
        assertThrows(IllegalArgumentException.class, () -> EpochEventHistory.actualCaptureLedgerBytes(1, 1, 3, 4));
    }

    @Test
    void historyIdentityScratchCoversAliasesAndOverlappingDirectories() {
        var one = new Round6Contracts.EpochKey("河", 15, 1);
        var two = new Round6Contracts.EpochKey(one.domain(), 15, 2);
        var distinct = new Round6Contracts.EpochKey(new String(one.domain()), 15, 1);
        var cutoff = new Round6Contracts.EventReceipt(one, 0, Round6Contracts.EventKind.CUTOFF, 1, 1, 1, 1, 1, 0, 1);
        var event = new EpochHistoryFacts.Event(cutoff, corridor(1), corridor(2));
        var history = new EpochHistoryFacts(List.of(event));
        int count = 3; // The bound sees 22 references, but these rows share all but seven identities.
        var phases = new java.util.ArrayList<EpochHistoryFacts.Phase>(count);
        for (int i = count; i > 0; i--) {
            phases.add(new EpochHistoryFacts.Phase(i, 1, i == count ? distinct : one, event.former(), 1,
                two, event.current(), 2, 1, 1));
        }
        var phased = history.withPhases(phases);
        long extraKeys = 2 * 32 + 32 + arrayBytes(2);
        assertEquals(history.bytes() + extraKeys + 96L * count + 32 + arrayBytes(8L * count), phased.bytes());
        assertEquals(0, EpochHistoryFacts.actualHistoryIdentityBytes(EpochHistoryFacts.EMPTY));
        assertEquals(80 + arrayBytes(8L * 64), EpochHistoryFacts.actualHistoryIdentityBytes(history));
        assertEquals(80 + arrayBytes(8L * 128) + arrayBytes(8L * 64), EpochHistoryFacts.actualHistoryIdentityBytes(phased));
        assertEquals(393_360, EpochHistoryFacts.aprioriHistoryIdentityBytes(0, 30));
        assertEquals(12_884_902_032L, EpochHistoryFacts.aprioriHistoryIdentityBytes(Integer.MAX_VALUE, 60));
        assertThrows(IllegalArgumentException.class, () -> EpochHistoryFacts.aprioriHistoryIdentityBytes(1, 0));
    }

    @Test
    void historyScanGrowsAtTwentyTwoDistinctIdentities() {
        var phases = new java.util.ArrayList<EpochHistoryFacts.Phase>();
        for (int i = 1; i <= 3; i++) {
            phases.add(new EpochHistoryFacts.Phase(i, 1, freshKey(1), corridor(1), 1,
                freshKey(2), corridor(1), 2, 1, 1));
        }
        // Seven keys with equal but unshared domain strings, six phase spans and one or two event spans.
        long rows = 64 + arrayBytes(3) + 3 * 32 + arrayBytes(3 * 8) + 48 + 96 + 3 * 96;
        long keys = 7 * (32 + 32 + arrayBytes(2));
        for (int spans = 1; spans <= 2; spans++) {
            var receipt = new Round6Contracts.EventReceipt(freshKey(1), 0, Round6Contracts.EventKind.CUTOFF,
                1, 1, 1, 1, 1, 0, spans - 1);
            var event = new EpochHistoryFacts.Event(receipt, corridor(1), corridor(1));
            var history = new EpochHistoryFacts(List.of(event)).withPhases(phases);
            var stored = history.events().getFirst();
            assertEquals(spans == 1, stored.former() == stored.current());
            assertEquals(rows + keys + (6 + spans) * (32 + arrayBytes(64)), EpochHistoryFacts.actualHistoryBytes(history));
            long scratch = 80 + arrayBytes(64 * 8) + (spans == 1 ? 0 : arrayBytes(128 * 8));
            assertEquals(scratch, EpochHistoryFacts.actualHistoryIdentityBytes(history));
        }
    }

    private static Round6Contracts.EpochKey freshKey(int epoch) {
        return new Round6Contracts.EpochKey(new String(new char[]{'河'}), 15, epoch);
    }

    @Test
    void repeatedGeometryKeysAndBorrowedCaptureKeepFirstReferenceOrder() {
        var one = new Round6Contracts.EpochKey("河", 15, 1);
        var two = new Round6Contracts.EpochKey(one.domain(), 15, 2);
        var capture = new Round6Contracts.EventReceipt(one, 0, Round6Contracts.EventKind.CAPTURE, 1, 1, 2, 3, 4, 19, 7);
        var cutoff = new Round6Contracts.EventReceipt(two, 1, Round6Contracts.EventKind.CUTOFF, 2, 1, 1, 1, 1, 7, 19);
        var initial = new EpochHistoryFacts.Event(capture, corridor(1), corridor(2));
        var repeated = new EpochHistoryFacts.Event(cutoff, corridor(2), corridor(1));
        var history = new EpochHistoryFacts(List.of(initial, repeated));
        var phase = new EpochHistoryFacts.Phase(1, 1, one, initial.former(), 1, two, initial.current(), 2, 1, 1);
        var phased = history.withPhases(List.of(phase));
        var facts = AdaptiveFacts.EMPTY.withEpochHistory(phased);
        long span = 32 + arrayBytes(8L * Double.BYTES);
        long events = 64 + arrayBytes(3) + 2 * 32 + 2 * (48 + 96 + 32) + 32 + arrayBytes(2) + 2 * span;
        assertEquals(80 + events + 32 + 96, facts.bytes());
        var terrain = captureTerrain(capture);
        var product = facts.withLandformFacts(terrain);
        long three = 32 + arrayBytes(3L * Long.BYTES);
        long traces = 32 + arrayBytes(8) + 32 + three + 3 * 48;
        long pieces = (32 + 64) + (32 + 2 * 48 + 32 + 64) + (32 + 80) + (32 + 96) + (32 + 64 + three + 3 * 32);
        assertEquals(64 + traces + pieces, product.bytes() - facts.bytes());
        byte[] expected = product.encode();
        var decoded = AdaptiveFacts.decode(expected);
        // Each decoded phase owns two separate spans and keys, even when the geometry equals the event.
        assertEquals(product.bytes() + 2 * (span + 32), decoded.bytes());
        for (var result : List.of(product, decoded)) {
            var archive = result.epochHistory().events();
            assertSame(archive.get(0).former(), archive.get(1).current());
            assertSame(archive.get(0).current(), archive.get(1).former());
            assertSame(archive.get(0).receipt(), result.landformFacts().captures().getFirst().event());
            assertEquals(1.0, archive.get(0).former().x(0));
            assertEquals(2.0, archive.get(0).current().x(0));
            assertEquals(-0.0, archive.get(1).former().z(0));
            assertArrayEquals(expected, result.encode());
        }
        var conflict = new EpochHistoryFacts.Event(cutoff, corridor(1), corridor(1));
        assertThrows(IllegalArgumentException.class, () -> new EpochHistoryFacts(List.of(initial, conflict)));
    }

    private static LandformFacts captureTerrain(Round6Contracts.EventReceipt capture) {
        var receipt = new CaptureTraceCompiler.Receipt(capture, List.of(
            new CaptureTraceCompiler.Trace(CaptureTraceCompiler.Kind.EVENT, 7, 0, 0),
            new CaptureTraceCompiler.Trace(CaptureTraceCompiler.Kind.ACCEPTED_PASS, 7, 0, 1),
            new CaptureTraceCompiler.Trace(CaptureTraceCompiler.Kind.FORMER_DRAINAGE, 19, 0, 1)));
        var valley = new LandformFacts.ValleyRun(0, 1, 1, 0, 1, Round6Contracts.Valley.CANYON);
        var box = new PointMembershipIndex.Entry(Round6Contracts.Membership.BASIN, 1, 1,
            new PointMembershipIndex.Rectangle(-1, 0, 0, 1));
        var band = new PointMembershipIndex.Entry(Round6Contracts.Membership.ACTIVE, 1, 0,
            new PointMembershipIndex.Band(0, 0, 1, 0, 1, 1));
        var active = new LandformFacts.ActivePiece(1, 1, 1, 0, 0, 0, 1, 0, 1);
        var relict = new LandformFacts.Relict(1, 1, 7, 0, 1, 1, 2, 1, RelictCompiler.Kind.OXBOW, -0.0, 0);
        var tread = new LandformFacts.Tread(3, 1, 1, -1, 2, 1, List.of(
            new LandformFacts.TreadStation(3, 0, 2), new LandformFacts.TreadStation(4, 1, 3),
            new LandformFacts.TreadStation(9, 2, 4)));
        return LandformFacts.of(List.of(receipt), List.of(valley), List.of(box, band), List.of(active))
            .withHistoryFeatures(List.of(relict), List.of(tread));
    }

    @Test
    void retainedColumnsIncludeNestedListsAndLastOwnershipPage() {
        assertEquals(0, AdaptiveFacts.EMPTY.bytes());
        var runs = ownership(5462);
        long pages = 112 + arrayBytes(16) + arrayBytes(65536) + arrayBytes(8);
        assertEquals(80 + 64 + pages, runs.bytes());
        assertEquals(arrayBytes(8), runs.bytes() - ownership(5461).bytes());
        var gravel = Round6Contracts.Material.BED_GRAVEL;
        var row = new BlockFacts.Column(1, 1, 6, 7, Round6Contracts.WetKind.RIVER, gravel, 3, 2, false, 1,
            new BlockFacts.Section(8, 6, 1, 2), List.of(new BlockFacts.Face(0, 4, 5, gravel, 2)),
            List.of(new BlockFacts.Layer(gravel, 2, 4, 4), new BlockFacts.Layer(gravel, 2, 5, 5),
                new BlockFacts.Layer(gravel, 2, 6, 6)));
        var facts = runs.withBlockFacts(runs.blockFacts().withColumns(List.of(row)));
        // The 140-byte row outgrows the first 128-byte page, even before the second column.
        long packed = 464 + 5 * arrayBytes(8) + 96 + arrayBytes(1 << 18);
        assertEquals(80 + packed + pages, facts.bytes());
        byte[] wire = facts.encode();
        var restored = AdaptiveFacts.decode(wire);
        assertEquals(facts.bytes(), restored.bytes());
        assertArrayEquals(wire, restored.encode());
    }

    @Test
    void fragmentedInputKeepsCanonicalBytesAndLeavesTheNextFrameUnread() throws Exception {
        var shore = new LakeShoreRefinement(List.of(new LakeShoreRefinement.WetColumn(1, 2, 1, -0.0, 2, 0)));
        var span = FineCorridor.Span.restore(1, 0, 1, 0, new double[]{0, 0, 2, 1, 1, 0, 1, 0, 2, 1, 1, 1}, new double[]{1});
        var base = AdaptiveFacts.of(shore, List.of(span), null);
        var key = new Round6Contracts.EpochKey("delta-河", 15, 1);
        var receipt = new Round6Contracts.EventReceipt(key, 0, Round6Contracts.EventKind.CUTOFF, 1, 1, 1, 1, 1, 0, 1);
        var history = base.withEpochHistory(new EpochHistoryFacts(List.of(new EpochHistoryFacts.Event(receipt, span, span))));
        var valley = new LandformFacts.ValleyRun(0, 1, 1, 0, 1, Round6Contracts.Valley.CANYON);
        var terrain = history.withLandformFacts(LandformFacts.of(List.of(), List.of(valley), List.of()));
        var blocks = BlockFacts.EMPTY.withUnattachedRuns(12000, sink -> {
            for (int z = 0; z < 12000; z++) sink.add(z, -z, z + 1);
        });
        for (var original : List.of(base, history, terrain, terrain.withBlockFacts(blocks))) {
            byte[] expected = original.encode();
            assertEquals(expected.length, original.encodedBytes());
            var output = new ByteArrayOutputStream();
            original.writeTo(output);
            assertArrayEquals(expected, output.toByteArray());
            output.write(71);
            var input = new ByteArrayInputStream(output.toByteArray()) {
                @Override public int read(byte[] bytes, int offset, int length) {
                    return super.read(bytes, offset, Math.min(length, 3));
                }
            };
            var restored = AdaptiveFacts.readFrom(input, expected.length);
            assertEquals(71, input.read());
            assertArrayEquals(expected, restored.encode());
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update((byte) 'K');
            byte[] hash = digest.digest(expected);
            restored.hash(digest, AdaptiveFacts::digestPayload);
            assertArrayEquals(hash, digest.digest());
            if (!restored.blockFacts().isEmpty()) {
                assertTrue(restored.blockFacts().unattachedAt(-5461, 5461));
                assertFalse(restored.blockFacts().unattachedAt(5462, 5461));
                assertTrue(restored.blockFacts().touchesUnattached(11999, 11999, 12000, 12000));
            }
        }

        byte[] trailing = terrain.encode();
        ByteBuffer.wrap(trailing).putInt(4 * Integer.BYTES, Math.toIntExact(history.epochHistory().encodedBytes()) + 1);
        var error = assertThrows(IllegalArgumentException.class, () -> AdaptiveFacts.decode(trailing));
        assertEquals("trailing epoch history data", error.getMessage());

        byte[] malformed = history.encode();
        int domainStart = malformed.length - Math.toIntExact(history.epochHistory().encodedBytes()) + 4 * Integer.BYTES;
        malformed[domainStart] = (byte) 0xff;
        var invalid = assertThrows(IllegalArgumentException.class, () -> AdaptiveFacts.decode(malformed));
        assertEquals("invalid event history domain", invalid.getMessage());
    }

    @Test
    void rejectsTruncationInvalidLengthsAndExcessiveCounts() {
        var runs = BlockFacts.EMPTY.withUnattachedRuns(1, sink -> sink.add(0, 1, 2));
        byte[] payload = AdaptiveFacts.EMPTY.withBlockFacts(runs).encode();
        var shortInput = new ByteArrayInputStream(Arrays.copyOf(payload, payload.length - 1));
        assertThrows(EOFException.class, () -> AdaptiveFacts.readFrom(shortInput, payload.length));
        assertThrows(IllegalArgumentException.class, () -> AdaptiveFacts.readFrom(new ByteArrayInputStream(payload), -1));
        assertThrows(IllegalArgumentException.class,
            () -> AdaptiveFacts.readFrom(new ByteArrayInputStream(payload), 1L + Integer.MAX_VALUE));
        ByteBuffer.wrap(payload).putInt(3 * Integer.BYTES, Integer.MAX_VALUE);
        assertThrows(IllegalArgumentException.class, () -> AdaptiveFacts.decode(payload));
    }
}
