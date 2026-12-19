package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

public class ExactProfileAssemblyTest {
    /** Exercise a production survey against the complete canonical result, including the equidistant joint. */
    public static void compareNativeWalk(PublicationSurvey publication) {
        var form = river();
        var expected = compile(form, ExactProfileAssemblyTest::raw, SolveControl.NONE);
        assertTrue(expected.surveyedColumns() > 2048);
        assertEquals(expected, compile(form, publication, SolveControl.NONE));
    }

    @Test
    void crossingASegmentBoundaryRestoresItsAxisBeforeTheGlobalSolveAndOrderedRewalk() {
        var form = river();
        form.vectors.z[2] = 20;
        var order = new ArrayList<Long>();
        var expected = compile(form, (x, z) -> {
            order.add(BlockWindow.key(x, z));
            return raw(x, z);
        }, SolveControl.NONE);
        var batches = new Probe(1) {
            int packets;
            @Override public boolean batchProfiles() { return true; }
            @Override public void materialBatch(int[] xy, int used, Runnable read) {
                assertTrue(used > 0 && used <= 2 * PROFILE_BATCH);
                packets++;
                read.run();
            }
        };
        assertFalse(expected.columns().isEmpty());
        assertEquals(expected, compile(form, batches, SolveControl.NONE));
        assertEquals(2, batches.pages);
        assertEquals(2 * Math.ceilDiv(batches.requests.size(), PublicationSurvey.PROFILE_BATCH), batches.packets);
        assertIterableEquals(order, batches.reads);
    }

    @Test
    void originalIdsKeepEmptySlotsAndTheSixtyThreeStepBoundary() {
        try (var table = new ExactProfileAssembly.Stations(8192, BlockCompositionAssembly.Lease.none())) {
            int s = table.intern(7400, 0, 0);
            assertEquals(0, s);
            assertEquals(1, table.intern(3, 0, 0));
            assertEquals(-1, table.slot(4));
            assertEquals(s, table.slot(7400));
            assertEquals(s, table.intern(7400, 0, 0));
            table.contact(s, 63);
            table.contact(s, 64);
            assertTrue(table.connects(s, 63, true));
            assertFalse(table.connects(s, 64, true));
            assertFalse(table.connects(s, 0, false));
            table.joined(s);
            assertTrue(table.connects(s, 0, false));
            assertFalse(table.connects(s, 0, true));
            assertEquals(128 + 32 + 8192 * 4 + 32 + 4 * 8 + 48 + 3 * 32 + 2048 * 128, table.bytes());
            assertEquals(table.bytes(), ExactProfileAssembly.Stations.bytes(8192, 2));
            assertEquals(80_791_536L, BlockCompositionAssembly.stationBytes(32_089, 454, 456_615, 456_615, 456_615, 0));
            assertEquals(95_880_672L, BlockCompositionAssembly.stationBytes(30_416, 509, 542_421, 542_421, 542_421, 0));
        }
    }

    @Test
    void joinedStationsMatchTheOriginalStationRowsAndRefuseAsOneTree() {
        for (boolean forward : new boolean[]{false, true}) {
            var form = confluence(forward);
            for (boolean missing : new boolean[]{false, true}) {
                AdaptiveLakeShore.OwnedBase raw = (x, z) -> missing && x == 0 && z == -7 ? Double.NaN : 96;
                var actual = compile(form, raw, SolveControl.NONE);
                assertEquals(missing ? 0 : 1, actual.certifiedTrees());
                assertEquals(missing ? 1 : 0, actual.refusedTrees());
                assertEquals(10, actual.surveyedColumns());
                assertEquals(originalConfluence(form, raw), actual.columns());
            }
        }
    }

    @Test
    void slopingTreesMatchTheOriginalSolveAndFallBackIndependently() {
        var form = confluence(true);
        var v = form.vectors;
        // Streams 0 and 2 meet at (0,0). Stream 1 has two equally close columns at every step.
        v.receiving[1] = -1;
        v.x[2] = v.x[3] = 8.5f;
        v.water[0] = v.water[4] = 83;
        v.water[2] = 82;
        v.water[3] = 79;
        v.depth[0] = v.depth[1] = 5;
        v.depth[2] = 10;
        v.depth[3] = 7;
        v.width[2] = 2;
        for (int bank : new int[]{82, 80}) {
            AdaptiveLakeShore.OwnedBase raw = (x, z) -> x == -3 && z == 1 ? bank : 96;
            var expected = originalSlopes(form, raw, bank == 82);
            var actual = compile(form, raw, SolveControl.NONE);
            try (var columns = actual.columns()) {
                assertEquals(15, actual.surveyedColumns());
                assertEquals(bank == 82 ? 2 : 1, actual.certifiedTrees());
                assertEquals(bank == 82 ? 0 : 1, actual.refusedTrees());
                assertEquals(expected, columns);
            }
        }
    }

    private record Point(int x, int z, int bed, int water, int segment, int station) {}

    private static final class OriginalStation {
        Point centre;
        int lowest, cut = Integer.MIN_VALUE, high = Integer.MIN_VALUE;
        int floor = Integer.MAX_VALUE, target = Integer.MAX_VALUE, bank = Integer.MAX_VALUE;
        int upper = Integer.MAX_VALUE, needed, bed, water;
        double left, right;
        boolean solved;
    }

    // The old object rows in 4762d9fa. On these straight arms all members tie for centre,
    // so the first z,x visit wins. Use the terrain reader only for the unsolved inputs.
    private static List<ExactProfileAssembly.Column> originalSlopes(StoredForm form, AdaptiveLakeShore.OwnedBase raw,
                                                                    boolean joinedFeasible) {
        var rows = new OriginalStation[9];
        Arrays.setAll(rows, i -> new OriginalStation());
        var points = new ArrayList<Point>();
        var reader = new FluvialReader(form);
        var sample = new BlockSample();
        sample.pointDetail = true;
        for (int z = -6; z <= 0; z++) {
            for (int x = -3; x <= 9; x++) {
                reader.sampleWithoutBlockOverrides(x, z, raw.height(x, z), sample);
                if (sample.landform != BlockSample.CHANNEL) continue;
                int q = sample.geometrySegment;
                double t = sample.geometryParameter;
                int id = 3 * (q / 2) + Math.min(2, (int) (3 * t));
                var p = new Point(x, z, (int) Math.floor(sample.height), (int) Math.floor(sample.water), q, id);
                points.add(p);
                var row = rows[id];
                double depth = form.vectors.depth[q] + t * (form.vectors.depth[q + 1] - form.vectors.depth[q]);
                int limit = Math.min(p.bed, (int) Math.floor(sample.water - depth));
                if (row.centre == null) {
                    row.centre = p;
                    row.lowest = limit;
                }
                row.cut = Math.max(row.cut, limit);
                row.floor = Math.min(row.floor, p.bed);
                row.target = Math.min(row.target, p.water);
                row.high = Math.max(row.high, p.water);
                for (int side = 0; side < 4; side++) {
                    int nx = x + (side == 1 ? -1 : side == 2 ? 1 : 0);
                    int nz = z + (side == 0 ? -1 : side == 3 ? 1 : 0);
                    reader.sampleWithoutBlockOverrides(nx, nz, raw.height(nx, nz), sample);
                    if (Double.isFinite(sample.water)) continue;
                    row.bank = Math.min(row.bank, (int) Math.floor(sample.height));
                    double offset = q == 0 ? nz : form.vectors.x[q] - nx;
                    row.left = Math.max(row.left, offset);
                    row.right = Math.max(row.right, -offset);
                }
            }
        }
        assertEquals(joinedFeasible, solveOriginal(rows, 0, 1, 6, 7, 8, 2));
        assertTrue(solveOriginal(rows, 3, 4, 5));
        var result = new ArrayList<ExactProfileAssembly.Column>();
        for (var p : points) {
            var row = rows[p.station];
            if (!row.solved && row.high >= row.bank) continue;
            int water = row.solved ? row.water : p.water;
            int bed = row.solved && row.centre == p ? row.bed : Math.min(p.bed, water - 1);
            int floor = row.solved ? Math.min(row.floor, row.bed) : row.floor;
            var section = new BlockFacts.Section(row.bank, floor, row.left, row.right);
            result.add(new ExactProfileAssembly.Column(p.x, p.z, p.bed, p.water, bed, water, p.segment, section, p.station, null));
        }
        return result;
    }

    // Original three passes with the fixture's topology supplied independently of packed station ranks.
    private static boolean solveOriginal(OriginalStation[] rows, int... order) {
        int[] receiver = {1, 2, -1, 4, 5, -1, 7, 8, 2};
        for (int i : order) {
            var row = rows[i];
            int r = receiver[i];
            row.upper = Math.min(row.upper, row.bank - 1);
            if (r < 0) row.upper = Math.min(row.upper, row.target);
            else rows[r].upper = Math.min(rows[r].upper, row.upper);
        }
        for (int k = order.length - 1; k >= 0; k--) {
            int i = order[k], r = receiver[i];
            var row = rows[i];
            row.needed = r < 0 ? row.lowest : Math.max(row.lowest, rows[r].needed);
            int lower = Math.max(Math.max(row.cut, row.needed) + 1, r < 0 ? row.target : rows[r].water);
            if (row.needed > row.centre.bed || lower > row.upper) return false;
            row.water = Math.max(lower, Math.min(row.upper, row.target));
            row.bed = Math.min(row.centre.bed, row.water - 1);
        }
        for (int i : order) {
            int r = receiver[i];
            if (r >= 0) rows[r].bed = Math.min(rows[r].bed, rows[i].bed);
            rows[i].solved = true;
        }
        return true;
    }

    private static StoredForm confluence(boolean forward) {
        var old = river();
        int[] index = new int[17], segments = new int[48];
        for (int i = 0; i < 16; i++) {
            index[i + 1] = 3 * (i + 1);
            segments[3 * i + 1] = 2;
            segments[3 * i + 2] = 4;
        }
        var vectors = ChannelVectors.of(new int[]{0, 2, 4, 6}, new float[]{-3, 0, 0, 0, 0, 0},
            forward ? new float[]{0, 0, -6, -3, -3, 0} : new float[]{0, 0, -3, 0, -6, -3},
            new float[]{80, 80, 80, 80, 80, 80}, new float[]{4, 4, 4, 4, 4, 4},
            new float[]{1, 1, 1, 1, 1, 1}, new int[]{2, 1, 1},
            forward ? new int[]{-1, 2, 0} : new int[]{-1, 0, 1},
            new byte[]{ChannelVectors.END_JOIN, ChannelVectors.END_JOIN, ChannelVectors.END_JOIN},
            new float[0], new int[0], -64, -64, 4, 4, index, segments);
        var pieces = new ArrayList<LandformFacts.ActivePiece>();
        for (int stream = 0; stream < 3; stream++) {
            pieces.add(new LandformFacts.ActivePiece(stream, 0, 0, stream, 2 * stream, 0, 1, 0, 3));
        }
        return new StoredForm(old.header, old.tiles, vectors)
            .withLandformFacts(LandformFacts.of(List.of(), List.of(), List.of(), pieces));
    }

    // Object-per-station reference for two straight arms. All centres are on the axis,
    // so the pinned 80 plane and its 76 bed also describe the untreated fallback.
    private static List<ExactProfileAssembly.Column> originalConfluence(StoredForm form, AdaptiveLakeShore.OwnedBase base) {
        var reader = new FluvialReader(form);
        var frontiers = new ActiveBankFrontier.SectionSurvey[9];
        boolean[] refused = new boolean[9];
        var result = new ArrayList<ExactProfileAssembly.Column>();
        var sample = new BlockSample();
        sample.pointDetail = true;
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < 10; i++) {
                int x = i < 6 ? 0 : i - 9, z = Math.min(0, i - 6);
                reader.sampleWithoutBlockOverrides(x, z, base.height(x, z), sample);
                int q = sample.geometrySegment;
                int station = q / 2 * 3 + Math.min(2, (int) (3 * sample.geometryParameter));
                if (pass == 1) {
                    if (!refused[station]) result.add(new ExactProfileAssembly.Column(x, z, 76, 80, 76, 80, q,
                        frontiers[station].section(76), station, null));
                    continue;
                }
                if (frontiers[station] == null) frontiers[station] = new ActiveBankFrontier.SectionSurvey();
                for (int side = 0; side < 4; side++) {
                    int nx = x + (side == 1 ? -1 : side == 2 ? 1 : 0);
                    int nz = z + (side == 0 ? -1 : side == 3 ? 1 : 0);
                    double raw = base.height(nx, nz);
                    if (!Double.isFinite(raw)) refused[station] = true;
                    else {
                        reader.sampleWithoutBlockOverrides(nx, nz, raw, sample);
                        if (!Double.isFinite(sample.water)) {
                            frontiers[station].dry((int) Math.floor(sample.height), q == 0 ? nz : -nx);
                        }
                    }
                }
            }
        }
        return result;
    }

    @Test
    void orderedReplayAndDeniedPagesMatchTheTwoWalks() {
        var form = river();
        var ordinary = new ArrayList<Long>();
        var expected = compile(form, (x, z) -> {
            ordinary.add(BlockWindow.key(x, z));
            return raw(x, z);
        }, SolveControl.NONE);
        assertEquals(1, expected.certifiedTrees());
        assertTrue(expected.columns().size() > 2048);
        assertEquals(0, expected.columns().stream().filter(c -> c.x() == 0 && c.z() == 0)
            .findFirst().orElseThrow().geometrySource(), "the first equal-distance segment owns the joint");

        var plan = candidates();
        int split = ordinary.size() - plan.size();
        assertIterableEquals(plan, ordinary.subList(split, ordinary.size()));
        for (int allowed : new int[] {Integer.MAX_VALUE, 0, 1}) {
            var publication = new Probe(allowed);
            var result = compile(form, publication, SolveControl.NONE);
            assertEquals(List.of("PLAN", "MEASURE", "RESOLVE", "REPLAY", "COMPOSE"), publication.stages);
            assertIterableEquals(plan, publication.requests);
            assertEquals(expected.surveyedColumns(), result.surveyedColumns());
            assertEquals(expected.certifiedTrees(), result.certifiedTrees());
            assertEquals(expected.refusedTrees(), result.refusedTrees());
            assertIterableEquals(expected.columns(), result.columns());
            assertEquals(publication.bytes / 25_088, publication.attached);
            assertEquals(allowed == 0 ? 0 : 1, publication.releases);
            if (allowed == Integer.MAX_VALUE) {
                assertTrue(publication.pages > 1);
                assertTrue(publication.bytes >= 6L * Integer.BYTES * result.surveyedColumns());
                assertIterableEquals(ordinary.subList(0, split), publication.reads);
            } else {
                assertEquals(allowed + 1, publication.pages, "stop recording at the first denied page");
                assertIterableEquals(ordinary, publication.reads);
            }
        }
    }

    @Test
    void dryBatchesLeaveTheWholeRiverSurveyAndReplayBudgetFirst() {
        var original = river();
        var tile = original.tiles[0];
        byte[] cover = new byte[tile.flags.length];
        Arrays.fill(cover, (byte) 8);
        var ground = new StoredForm.Tile(0, 0, tile.dz, null, tile.flags, null, null, cover, null);
        var form = new StoredForm(original.header, new StoredForm.Tile[]{ground}, original.vectors,
            original.captures, original.adaptiveFacts());
        var lattice = new Lattice(128, 128, 1);
        float[] heights = new float[lattice.size];
        Arrays.fill(heights, 96);
        byte[] land = new byte[lattice.size];
        Arrays.fill(land, (byte) 1);
        var state = new ErosionState(lattice, heights, land, heights, heights, 63);
        state.epochOriginX = state.epochOriginZ = -64;
        state.alluvium = new float[lattice.size];
        Arrays.fill(state.alluvium, 2);
        var slopes = new java.util.HashMap<Integer, ErosionState.SlopeCover>();
        for (int node = 128; node < 128 + 1100; node++) {
            slopes.put(node, new ErosionState.SlopeCover(Round6Contracts.Material.TALUS, 2, 96, 2));
        }
        state.finalSlopeCover = slopes;
        var quantizer = new Round6Contracts.Quantizer() {
            public int solidTopY(double ground) { return (int) Math.floor(ground); }
            public int waterTopY(double water) { return (int) Math.floor(water); }
        };
        var expected = BlockCompositionAssembly.compile(form, state, ExactProfileAssemblyTest::raw, quantizer, SolveControl.NONE);
        assertEquals(1100, expected.facts().columns().stream().filter(BlockFacts.Column::materialOnly).count());
        for (boolean grant : new boolean[]{true, false}) {
            var survey = new Probe(Integer.MAX_VALUE) {
                int reservations, batches;
                @Override public boolean reserve(long bytes) {
                    if (!stages.getLast().equals("DRY_MATERIAL")) return super.reserve(bytes);
                    assertTrue(pages > 0, "river replay has already received its pages");
                    assertEquals(8208, bytes);
                    reservations++;
                    return grant;
                }
                @Override public void materialBatch(int[] coordinates, int used, Runnable read) {
                    assertTrue(grant);
                    assertEquals(1, reservations);
                    assertEquals(2048, coordinates.length);
                    assertTrue(used > 0 && used <= coordinates.length);
                    batches++;
                    read.run();
                }
            };
            var result = BlockCompositionAssembly.compile(form, state, survey, quantizer, SolveControl.NONE);
            assertIterableEquals(candidates(), survey.requests, "only river candidates enter the initial plan");
            assertEquals(1, survey.reservations);
            assertEquals(grant ? 2 : 0, survey.batches);
            assertEquals(expected.facts().columns(), result.facts().columns());
        }
    }

    @Test
    void firstWetNeighbourRejectsBeforeTheNextPlannedCandidate() {
        firstWetNeighbour(false);
        firstWetNeighbour(true);
    }

    private static void firstWetNeighbour(boolean batched) {
        var source = new Probe(1) {
            @Override public boolean batchProfiles() { return batched; }
            @Override
            public double height(int x, int z) {
                double value = super.height(x, z);
                if (x == -37 && z == -16) throw new IllegalStateException("north neighbour");
                if (x == -36 && z == -15) throw new IllegalStateException("later candidate");
                return value;
            }
        };
        var failure = assertThrows(IllegalStateException.class, () -> compile(river(), source, SolveControl.NONE));
        assertEquals("north neighbour", failure.getMessage());
        assertTrue(source.requests.contains(BlockWindow.key(-36, -15)));
        assertFalse(source.requests.contains(BlockWindow.key(-37, -16)));
        assertEquals(List.of("PLAN", "MEASURE"), source.stages);
    }

    @Test
    void failedStationLinksReturnOnlyTheirReservation() {
        class Account implements AdaptiveLakeShore.OwnedBase, BlockCompositionAssembly.Lease {
            final OutOfMemoryError failure = new OutOfMemoryError("station links");
            long pending, live;

            @Override public double height(int x, int z) { return 96; }
            @Override public void reserveRequired(String part, long bytes) {
                if (part.equals("profile-columns")) pending += bytes;
            }
            @Override public void allocated(String part, long bytes) {
                if (!part.equals("profile-columns")) return;
                if (live != 0) throw failure;
                pending -= bytes;
                live += bytes;
            }
            @Override public void retire(String part, long bytes) {
                if (part.equals("profile-columns")) live -= bytes;
            }
        }
        var account = new Account();
        assertSame(account.failure, assertThrows(OutOfMemoryError.class, () -> RelictMouthTest.compileOpenBranch(account)));
        assertEquals(0, account.pending);
        assertEquals(0, account.live);
    }

    @Test
    void everyRadixPassChecksBothScansAndRetiresScratchOnCancellation() {
        for (boolean hybrid : new boolean[]{false, true}) {
            class SortProbe extends Probe implements BlockCompositionAssembly.Lease, SolveControl {
                long scratch;
                int checks;

                SortProbe() { super(Integer.MAX_VALUE); }
                @Override public boolean hybrid() { return hybrid; }
                @Override public void allocated(String part, long bytes) {
                    if (part.equals("profile-sort")) scratch += bytes;
                }
                @Override public void retire(String part, long bytes) {
                    if (part.equals("profile-sort")) scratch -= bytes;
                }
                // The river fits one polling interval and uses six count/scatter passes.
                @Override public boolean cancelled() { return scratch > 0 && ++checks == 12; }
                @Override public void progress(String phase, double fraction) {}
            }
            var source = new SortProbe();
            assertThrows(CancellationException.class, () -> compile(river(), source, source));
            assertEquals(hybrid ? "RESOLVE" : "REPLAY", source.stages.getLast());
            assertEquals(0, source.scratch);
        }
    }

    @Test
    void hybridContactChecksVisitATreeWithoutAnyAlignedRow() {
        var form = confluence(true);
        // Separate stream 1. Only the first tree owns raw row zero.
        form.vectors.receiving[1] = -1;
        form.vectors.x[2] = form.vectors.x[3] = 8;
        class ContactProbe extends Probe implements BlockCompositionAssembly.Lease, SolveControl {
            boolean gate, secondTree;
            int checks;

            ContactProbe() { super(Integer.MAX_VALUE); }
            @Override public boolean hybrid() {
                if (gate) secondTree = true;
                return true;
            }
            @Override public void allocated(String part, long bytes) {
                if (part.equals("profile-contacts") && stages.getLast().equals("RESOLVE")) gate = true;
            }
            @Override public void retire(String part, long bytes) {
                if (part.equals("profile-contacts")) gate = false;
            }
            // One bed walk and two graph walks. A raw-index check misses the bed walk.
            @Override public boolean cancelled() { return gate && secondTree && ++checks == 3; }
            @Override public void progress(String phase, double fraction) {}
        }
        var source = new ContactProbe();
        assertThrows(CancellationException.class, () -> compile(form, source, source));
        assertFalse(source.gate);
    }

    @Test
    void replayUnwindsBetweenGrantAndAllocationAndOnResolveOrEmitFailure() {
        var form = river();
        for (String point : List.of("GRANT", "RESOLVE", "REPLAY")) {
            var source = new Probe(Integer.MAX_VALUE);
            var control = new SolveControl() {
                @Override public boolean cancelled() {
                    if (point.equals("GRANT")) return source.pages == 1;
                    if (point.equals(source.stages.getLast())) throw new IllegalStateException(point);
                    return false;
                }
                @Override public void progress(String phase, double fraction) {}
            };
            if (point.equals("GRANT")) {
                assertThrows(CancellationException.class, () -> compile(form, source, control));
                assertEquals(0, source.attached);
            } else {
                assertEquals(point, assertThrows(IllegalStateException.class, () -> compile(form, source, control)).getMessage());
                assertTrue(source.attached > 1);
            }
            assertEquals(1, source.releases);
        }
    }

    @Test
    void planningAndReplayCanBeCancelledMidPhase() {
        var form = river();
        for (String stage : List.of("PLAN", "REPLAY")) {
            var source = new Probe(Integer.MAX_VALUE);
            var control = new SolveControl() {
                int checks;
                @Override public boolean cancelled() {
                    return stage.equals(source.stages.getLast()) && ++checks == 2;
                }
                @Override public void progress(String phase, double fraction) {}
            };
            assertThrows(CancellationException.class, () -> compile(form, source, control));
            assertEquals(stage, source.stages.getLast());
            if (stage.equals("PLAN")) {
                assertFalse(source.requests.isEmpty());
                assertFalse(source.prepared);
                assertTrue(source.reads.isEmpty());
            } else {
                assertTrue(source.pages > 1);
            }
        }
        var empty = new Probe(0);
        compile(form.withLandformFacts(LandformFacts.EMPTY), empty, SolveControl.NONE);
        assertEquals(List.of("COMPOSE"), empty.stages);
        assertTrue(empty.requests.isEmpty());
    }

    private static ExactProfileAssembly.Result compile(StoredForm form, AdaptiveLakeShore.OwnedBase base, SolveControl control) {
        return ExactProfileAssembly.compile(form, base, new Round6Contracts.Quantizer() {
            @Override public int solidTopY(double ground) { return (int) Math.floor(ground); }
            @Override public int waterTopY(double water) { return (int) Math.floor(water); }
        }, control);
    }

    public static double raw(int x, int z) {
        if (z == 1 && Math.abs(x) == 16) return x < 0 ? -0.0 : +0.0;
        return 96.0;
    }

    private static class Probe implements BlockCompositionAssembly.Replay {
        final List<String> stages = new ArrayList<>();
        final List<Long> requests = new ArrayList<>(), reads = new ArrayList<>();
        final int allowed;
        boolean prepared;
        int pages, attached, releases;
        long bytes;

        @Override public void replayAllocated(long payload) {
            assertEquals(24_576, payload);
            assertEquals(++attached * 25_088L, bytes);
        }

        @Override public void releaseReplay() { releases++; }

        Probe(int allowed) { this.allowed = allowed; }

        @Override public void stage(String name) { stages.add(name); }
        @Override public boolean reserve(long increment) {
            assertEquals("MEASURE", stages.getLast());
            assertTrue(increment > 0);
            if (++pages > allowed) return false;
            bytes += increment;
            return true;
        }
        @Override public void request(int x, int z) {
            assertFalse(prepared);
            requests.add(BlockWindow.key(x, z));
        }
        @Override public void prepare() {
            assertEquals("PLAN", stages.getLast());
            assertFalse(prepared);
            prepared = true;
        }
        @Override public double height(int x, int z) {
            assertTrue(prepared);
            reads.add(BlockWindow.key(x, z));
            return raw(x, z);
        }
    }

    /** The two horizontal segments have inclusive radius 16. Keep both visits at their overlapping caps. */
    private static List<Long> candidates() {
        var result = new ArrayList<Long>();
        for (int start : new int[] {-32, 0}) {
            for (int z = -16; z <= 16; z++) {
                for (int x = start - 16; x <= start + 48; x++) {
                    int dx = x - Math.clamp(x, start, start + 32);
                    if (dx * dx + z * z <= 16 * 16) result.add(BlockWindow.key(x, z));
                }
            }
        }
        return result;
    }

    /** Two wet rows in tiles -8 through 8. The low bank forces the initial 80 plane down to 79. */
    public static BlockCompositionAssembly.Result twoRows(AdaptiveLakeShore.OwnedBase base) {
        var form = river(2);
        var vectors = form.vectors;
        vectors.x[0] = -64;
        vectors.x[1] = 64;
        vectors.x[2] = 67;
        Arrays.fill(vectors.z, 1.5f);
        Arrays.fill(vectors.width, 1.5f);
        vectors.water[2] = 79;
        var lattice = new Lattice(128, 128, 1);
        float[] heights = new float[lattice.size];
        var state = new ErosionState(lattice, heights, new byte[lattice.size], heights, heights, 63);
        var quantizer = new Round6Contracts.Quantizer() {
            public int solidTopY(double ground) { return Math.min(80, (int) Math.floor(ground)); }
            public int waterTopY(double water) { return (int) Math.floor(water); }
        };
        return BlockCompositionAssembly.compile(form, state, base, quantizer, SolveControl.NONE);
    }

    private static StoredForm river() { return river(1); }

    private static StoredForm river(int spacing) {
        var read = new ReadParameters();
        read.c4Hydraulics = true;
        read.sideReach = 0;
        read.freeboard = 2;
        int origin = -64 * spacing;
        var header = new StoredForm.Header(StoredForm.VERSION, origin, origin, spacing, 128, 128, 63, read);
        var flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        int side = 4 * spacing, cells = side * side;
        int[] index = new int[cells + 1], segments = new int[2 * cells];
        for (int i = 0; i < cells; i++) {
            index[i + 1] = 2 * i + 2;
            segments[2 * i + 1] = 1;
        }
        var vectors = ChannelVectors.of(new int[] {0, 3}, new float[] {-32, -0f, 32}, new float[] {-0f, 0f, -0f},
            new float[] {80, 80, 80}, new float[] {4, 4, 4}, new float[] {32, 32, 32},
            new int[] {1}, new int[] {-1}, new byte[] {ChannelVectors.END_JOIN}, new float[0], new int[0],
            origin, origin, side, side, index, segments);
        var active = List.of(new LandformFacts.ActivePiece(0, 0, 0, 0, 0, 0, 1, 0, 32),
            new LandformFacts.ActivePiece(0, 0, 0, 0, 1, 0, 1, 32, 64));
        return new StoredForm(header, new StoredForm.Tile[] {tile}, vectors)
            .withLandformFacts(LandformFacts.of(List.of(), List.of(), List.of(), active));
    }
}
