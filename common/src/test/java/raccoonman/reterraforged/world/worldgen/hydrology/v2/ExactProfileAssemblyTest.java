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

    /** The certified shore at z=31 makes both 32-block tiles along the channel FULL. */
    public static StoredForm shoreChannel() {
        var plain = river(2);
        var v = plain.vectors;
        var vectors = ChannelVectors.of(v.start, new float[]{100, 100, 100}, new float[]{8, 31, 54},
            v.water, v.depth, new float[]{3, 3, 3}, v.order, v.receiving, v.end, new float[]{76}, new int[]{1},
            v.indexOriginX, v.indexOriginZ, v.cellsX, v.cellsZ, v.cellStart, v.cellSegment);
        var shore = new LakeShoreRefinement(List.of(new LakeShoreRefinement.WetColumn(112, 31, 75, 74, 76, 0)));
        var form = new StoredForm(plain.header, plain.tiles, vectors).withLandformFacts(plain.landformFacts())
            .withAdaptiveFacts(shore, List.of()).withRiverTable(RiverTable.neutral(vectors, plain.header.read.freeboard));
        form.header.read.riverSurface = true;
        return form;
    }

    public static void measureShoreChannel(StoredForm form, PublicationSurvey survey) {
        try (var columns = compile(form, survey, SolveControl.NONE).columns()) {
            for (int z : new int[]{16, 48}) {
                for (int x = 99; x <= 101; x++) assertTrue(columns.containsKey(BlockWindow.key(x, z)));
                assertFalse(columns.containsKey(BlockWindow.key(102, z)));
                var section = columns.get(columns.search(BlockWindow.key(101, z))).section();
                assertEquals(2.0, section.leftExtent());
                assertEquals(2.0, section.rightExtent());
            }
        }
    }

    public static BlockFacts isolatedEdit(PublicationSurvey survey, int x, int z) {
        try (var rows = new BlockCompositionAssembly.Rows(new ExactProfileAssembly.Active(), BlockCompositionAssembly.Lease.none())) {
            rows.put(BlockWindow.key(x, z), new BlockFacts.Column(x, z, 80, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
                Round6Contracts.Material.BASE, 0, Round6Contracts.NO_KEY, false, Round6Contracts.NO_KEY, null, List.of()));
            return GeometryRows.pack(rows, survey, SolveControl.NONE);
        }
    }

    @Test
    void crossingASegmentBoundaryRestoresItsAxisBeforeTheOrderedRewalk() {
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
    void originalIdsKeepEmptySlots() {
        try (var table = new ExactProfileAssembly.Stations(8192, BlockCompositionAssembly.Lease.none(), false)) {
            int s = table.intern(7400, 0, 0);
            assertEquals(0, s);
            assertEquals(1, table.intern(3, 0, 0));
            assertEquals(-1, table.slot(4));
            assertEquals(s, table.slot(7400));
            assertEquals(s, table.intern(7400, 0, 0));
            assertEquals(128 + 32 + 8192 * 4 + 32 + 4 * 8 + 48 + 2 * 32 + 2048 * 92, table.bytes());
            assertEquals(table.bytes(), ExactProfileAssembly.Stations.bytes(8192, 2));
            assertEquals(44_249_072L, ExactProfileAssembly.stationBytes(32_089, 454, 456_615, 456_615));
            assertEquals(52_471_616L, ExactProfileAssembly.stationBytes(30_416, 509, 542_421, 542_421));
        }
    }

    @Test
    void joinedStationsMatchTheOriginalStationRowsAndAreRefusedOneByOne() {
        for (boolean forward : new boolean[]{false, true}) {
            var form = confluence(forward);
            for (boolean missing : new boolean[]{false, true}) {
                AdaptiveLakeShore.OwnedBase raw = (x, z) -> missing && x == 0 && z == -7 ? Double.NaN : 96;
                var actual = compile(form, raw, SolveControl.NONE);
                assertEquals(10, actual.surveyedColumns());
                assertTrue(missing == actual.columns().size() < 10);
                assertEquals(originalConfluence(form, raw), actual.columns());
            }
        }
    }

    @Test
    void slopingStationsMatchTheOriginalRowsAndFallBackIndependently() {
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
        int kept = 0;
        for (int bank : new int[]{96, 82, 80}) {
            AdaptiveLakeShore.OwnedBase raw = (x, z) -> x == -3 && z == 1 ? bank : 96;
            var expected = originalSlopes(form, raw);
            var actual = compile(form, raw, SolveControl.NONE);
            try (var columns = actual.columns()) {
                assertEquals(15, actual.surveyedColumns());
                assertEquals(expected, columns);
                if (bank == 96) kept = columns.size();
                else assertTrue(columns.size() < kept, "the bank of one column refuses its station");
            }
        }
    }

    private record Point(int x, int z, int bed, int water, int segment, int station) {}

    private static final class OriginalStation {
        int high = Integer.MIN_VALUE, floor = Integer.MAX_VALUE, bank = Integer.MAX_VALUE;
        double left, right;
    }

    // The object rows of 4762d9fa for straight arms, without its solver. Use the terrain reader only for the measured inputs.
    private static List<ExactProfileAssembly.Column> originalSlopes(StoredForm form, AdaptiveLakeShore.OwnedBase raw) {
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
                row.floor = Math.min(row.floor, p.bed);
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
        var result = new ArrayList<ExactProfileAssembly.Column>();
        for (var p : points) {
            var row = rows[p.station];
            if (row.high >= row.bank) continue;
            var section = new BlockFacts.Section(row.bank, row.floor, row.left, row.right);
            result.add(new ExactProfileAssembly.Column(p.x, p.z, p.bed, p.water, p.segment, section, p.station, null));
        }
        return result;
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

    // Object-per-station reference for two straight arms.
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
                    if (!refused[station]) result.add(new ExactProfileAssembly.Column(x, z, 76, 80, q,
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
        assertTrue(expected.columns().size() > 2048);
        assertEquals(0, expected.columns().stream().filter(c -> c.x() == 0 && c.z() == 0)
            .findFirst().orElseThrow().geometrySource(), "the first equal-distance segment owns the joint");

        var plan = candidates();
        int split = ordinary.size() - plan.size();
        assertIterableEquals(plan, ordinary.subList(split, ordinary.size()));
        for (int allowed : new int[] {Integer.MAX_VALUE, 0, 1}) {
            var publication = new Probe(allowed);
            var result = compile(form, publication, SolveControl.NONE);
            assertEquals(List.of("PLAN", "MEASURE", "REPLAY", "RESOLVE", "COMPOSE"), publication.stages);
            assertEquals(publication.releases, publication.releasedBeforeRays, "the transects may need the credit of the recording");
            assertIterableEquals(plan, publication.requests);
            assertEquals(expected.surveyedColumns(), result.surveyedColumns());
            assertIterableEquals(expected.columns(), result.columns());
            assertEquals(publication.bytes / 20_992, publication.attached);
            assertEquals(allowed == Integer.MAX_VALUE ? 0 : 1, publication.walks);
            assertEquals(allowed == 0 ? 0 : 1, publication.releases);
            if (allowed == Integer.MAX_VALUE) {
                assertTrue(publication.pages > 1);
                assertTrue(publication.bytes >= 5L * Integer.BYTES * result.surveyedColumns());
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
        class SortProbe extends Probe implements BlockCompositionAssembly.Lease, SolveControl {
            long scratch;
            int checks;

            SortProbe() { super(Integer.MAX_VALUE); }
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
        assertEquals("REPLAY", source.stages.getLast());
        assertEquals(0, source.scratch);
    }

    @Test
    void profileMemoryIsReturnedOnFailedAllocation() {
        for (String part : List.of("profile-columns", "profile-sort")) {
            class Account extends Probe implements BlockCompositionAssembly.Lease {
                long pending, live;

                Account() { super(Integer.MAX_VALUE); }
                @Override public void reserveRequired(String name, long bytes) { if (name.startsWith("profile-")) pending += bytes; }
                @Override public void allocated(String name, long bytes) {
                    if (name.equals(part)) throw new IllegalStateException(part);
                    if (!name.startsWith("profile-")) return;
                    assertTrue(pending >= bytes);
                    pending -= bytes;
                    live += bytes;
                }
                @Override public void retire(String name, long bytes) { if (name.startsWith("profile-")) live -= bytes; }
            }
            var account = new Account();
            assertEquals(part, assertThrows(IllegalStateException.class, () -> compile(river(), account, SolveControl.NONE)).getMessage());
            assertEquals(0, account.pending);
            assertEquals(0, account.live);
            assertEquals(1, account.releases);
        }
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

    @Test
    void aBankLevelWithTheWaterHoldsARiverOfANaturalCourse() {
        for (int low = 79; low <= 81; low++) for (boolean natural : new boolean[] {false, true}) {
            int bank = low;
            var base = new Probe(Integer.MAX_VALUE) {
                @Override public double height(int x, int z) { return Math.min(super.height(x, z), x >= 8 && x < 12 ? bank : 96); }
                @Override public boolean levelBanks() { return natural; }
            };
            var columns = compile(river(), base, SolveControl.NONE).columns();
            assertTrue(columns.get(columns.search(BlockWindow.key(4, 0))).section().bankY() > 80);
            int at = columns.search(BlockWindow.key(10, 0));
            assertEquals(bank > 80 || natural && bank == 80, at >= 0, "a bank at " + bank + ", natural " + natural);
            if (at < 0) continue;
            assertEquals(bank, columns.get(at).section().bankY());
            assertEquals(80, columns.block(at).waterTopY());
        }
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
        int pages, attached, releases, releasedBeforeRays, walks;
        long bytes;

        @Override public void replayAllocated(long payload) {
            assertEquals(20_480, payload);
            assertEquals(++attached * 20_992L, bytes);
        }

        @Override public void releaseReplay() { releases++; }
        @Override public void replayWalk() { walks++; }

        Probe(int allowed) { this.allowed = allowed; }

        @Override public void stage(String name) {
            stages.add(name);
            if (name.equals("RESOLVE")) releasedBeforeRays = releases;
        }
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

    /** Two wet rows in tiles -8 through 8. */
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
            public int solidTopY(double ground) { return (int) Math.floor(ground); }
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
