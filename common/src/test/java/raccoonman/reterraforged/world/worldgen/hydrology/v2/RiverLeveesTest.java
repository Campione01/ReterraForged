package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;

class RiverLeveesTest {
    private static final int WIDTH = 181, MID = 48, JOIN = 82, LAST = 165, STEP = 8;
    private final Lattice grid = new Lattice(WIDTH, 2 * MID + 1, STEP);
    private final FlowRouting flow = new FlowRouting(grid);
    private final ErosionState state;
    private final HydrologyInput in;
    private final ChannelNetwork net;
    private final ChannelNetwork.Stream main;

    RiverLeveesTest() {
        float[] height = new float[grid.size], one = new float[grid.size];
        byte[] land = new byte[grid.size];
        Arrays.fill(land, HydrologyInput.LAND);
        Arrays.fill(height, 101);
        Arrays.fill(one, 1);
        Arrays.fill(flow.receiver, -1);
        Arrays.fill(flow.direction, (byte) -1);
        // The two low strips drain east. At the last bend they already turn back into the channel.
        for (int i = 0; i < grid.size; i++) {
            int x = i % WIDTH, dz = i / WIDTH - MID, d = Math.abs(dz);
            if (d <= 1) height[i] = 100;
            else if (x >= LAST - 2) height[i] = 100 + 0.01f * d;
            else if (d == 3 && Math.abs(x - JOIN) > 1) height[i] = 103;
            if (grid.onBorder(i)) continue;
            int across = Integer.signum(dz) * WIDTH;
            int to = d == 0 ? i + 1 : d <= 3 || d > 10 || x >= LAST - 2 ? i - across
                : d == 10 ? i + 1 : i + across;
            GorgeTrace.direct(grid, flow, i, to);
        }
        state = new ErosionState(grid, height, land, one, one, 63);
        stack();
        var params = new ChannelNetwork.Parameters();
        params.naturalCourses = true;
        var erosion = ErosionParameters.builder().set("threads", "2").set("beltPlaneMax", "4").build();
        in = new HydrologyInput(0, 0, STEP, WIDTH, grid.height, 63, height, land, land.clone(), one, one,
            erosion, params, new ReadParameters(), SolveControl.NONE);
        net = ChannelNetwork.extract(state, flow, params, 0, 0);
        main = river(15, MID, 1, 0, LAST - 14, 24, RiverTypes.MEANDERING);
    }

    private int node(int x, int z) { return z * WIDTH + x; }

    private void stack() {
        try (var rows = new RowParallel(1)) {
            flow.buildStack(state, rows);
        }
    }

    private ChannelNetwork.Stream river(int x, int z, int dx, int dz, int count, int width, int kind) {
        var s = new ChannelNetwork.Stream();
        s.order = 1;
        s.reaches = new int[]{net.reaches.size()};
        var reach = new ChannelNetwork.Reach();
        reach.oceanMouth = true;
        net.reaches.add(reach);
        s.mouthVertex = count - 1;
        s.x = new double[count];
        s.z = new double[count];
        s.param = new double[count];
        s.width = new double[count];
        s.water = new double[count];
        s.bed = new double[count];
        s.nodes = new int[count - 1];
        byte[] types = new byte[count];
        Arrays.fill(types, (byte) kind);
        for (int i = 0; i < count; i++) {
            s.x[i] = (x + i * dx) * STEP;
            s.z[i] = (z + i * dz) * STEP;
            s.param[i] = i;
            s.width[i] = width;
            s.water[i] = 100;
            s.bed[i] = 97;
            if (i < count - 1) s.nodes[i] = node(x + i * dx, z + i * dz);
        }
        s.baseWidth = s.width.clone();
        s.length = (count - 1) * STEP;
        s.kinds = new RiverKinds(s.param, ChannelNetwork.arc(new double[][]{s.x, s.z}), s.width,
            types, new byte[count], types);
        net.streams.add(s);
        return s;
    }

    private void shape(float[] surface) {
        RiverLevees.lay(in, state, flow, net, surface, null, null, true);
    }

    @Test void clippedStripsKeepTheOriginalProjectionBitsAndTies() throws ReflectiveOperationException {
        Arrays.fill(state.z0, 112);
        Arrays.fill(main.width, 16);
        Arrays.fill(main.width, 55, 100, 64);
        main.width[44] = Math.nextDown(8.0);
        main.x[26] = main.x[25];
        main.x[65] = main.x[64];
        main.z[65] += 12;
        main.x[66] -= 11.75;
        main.z[66] += 6.125;
        main.z[75] -= 17.25;
        main.water[75] = Math.nextUp(99.75);
        in.owned[node(43, MID + 4)] = 0;
        state.flags[node(48, MID - 3)] = NodeFlags.LAKE;
        state.z[node(40, MID + 6)] = 99;
        state.z[node(41, MID + 6)] = 106;
        var run = new RiverLevees(in, state, flow, net, true, true);
        var bank = new LeveeBank(run, 0);
        bank.draw(null);
        var arc = ChannelNetwork.arc(new double[][]{main.x, main.z});
        var tread = (double[]) field(bank, "tread");
        assertTrue(bank.count > 0);
        for (int k = 0; k < bank.count; k++) assertNotEquals(25, bank.strips[k].i());
        int side = LeveeTiles.SIDE;
        for (int z = 0; z < grid.height; z += side) for (int x = 0; x < WIDTH; x += side) {
            var actual = new LeveeTiles.Tile(WIDTH, run.lengths.intervals());
            var expected = new LeveeTiles.Tile(WIDTH, run.lengths.intervals());
            actual.project(x, z, bank.strips, 0, bank.count);
            expected.project(x, z, bank.strips, 0, 0);
            var lengths = (LeveeLength) field(expected, "lengths");
            for (int k = 0; k < bank.count; k++) projectAll(run, bank.strips[k], expected, lengths, arc, tread);
            assertArrayEquals((byte[]) field(lengths, "stage"), (byte[]) field(field(actual, "lengths"), "stage"));
            assertArrayEquals((byte[]) field(expected, "shapes"), (byte[]) field(actual, "shapes"));
            for (String name : new String[]{"owners", "stations"}) {
                assertArrayEquals((int[]) field(expected, name), (int[]) field(actual, name));
            }
            for (String name : new String[]{"distances", "heights", "levels"}) {
                float[] a = (float[]) field(expected, name), b = (float[]) field(actual, name);
                for (int i = 0; i < a.length; i++) assertEquals(Float.floatToRawIntBits(a[i]), Float.floatToRawIntBits(b[i]));
            }
            if (x == 0 && z == 0) {
                float[] distances = (float[]) field(actual, "distances");
                assertEquals(Float.POSITIVE_INFINITY, distances[(MID + 1) * side + 32]);
                assertEquals(8f, distances[(MID + 2) * side + 32]);
            }
        }
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    // Evaluate every point in the original strip box, including the tie at either end of a segment.
    private void projectAll(RiverLevees run, LeveeBank.Strip strip, LeveeTiles.Tile tile, LeveeLength lengths,
                            double[] arc, double[] tread) {
        int i = strip.i(), j = i + 1, side = strip.side();
        double dx = main.x[j] - main.x[i], dz = main.z[j] - main.z[i];
        for (int z = Math.max(strip.z0(), tile.z); z <= strip.z1() && z < tile.z + LeveeTiles.SIDE; z++) {
            for (int x = Math.max(strip.x0(), tile.x); x <= strip.x1() && x < tile.x + LeveeTiles.SIDE; x++) {
                double u = x * STEP - main.x[i], v = z * STEP - main.z[i];
                if ((v * dx - u * dz) * side <= 0) continue;
                double t = (u * dx + v * dz) / (dx * dx + dz * dz);
                if (t < 0) {
                    if (i == 0 || u * (main.x[i] - main.x[i - 1]) + v * (main.z[i] - main.z[i - 1]) <= 0) continue;
                    t = 0;
                }
                if (t > 1) continue;
                int key = node(x, z);
                double d = Math.hypot(u - t * dx, v - t * dz);
                double w = main.width[i] + t * (main.width[j] - main.width[i]);
                if (d <= 0.5 * w || w < 8 || !run.land(key)) continue;
                double at = arc[i] + t * (arc[j] - arc[i]);
                double water = main.water[i] + t * (main.water[j] - main.water[i]);
                double bench = side * (tread[i] + t * (tread[j] - tread[i]));
                int interval = 2 * run.interval(0, at) + (side > 0 ? 1 : 0);
                double prior = run.patch.ground(key);
                if (prior - water < -0.5 || !run.room(key)) continue;
                strip.bank().profile(key, interval, d - w * 0.5, water, w, strip.plain(), strip.head() + (at - arc[i]),
                    strip.tail() + (arc[j] - at), strip.outlet(), bench, prior, tile, lengths);
            }
        }
    }

    @Test void aChangeOfBankDoesNotCutAnOutletAtEachInflection() {
        for (int i = 0; i < main.x.length; i++) main.z[i] += 10 * StrictMath.sin(i * 0.25);
        shape(null);
        int crowned = 0;
        for (int i = 0; i < main.x.length; i++) {
            int row = (int) Math.round(main.z[i] / STEP);
            float left = state.z[node(15 + i, row - 3)];
            float right = state.z[node(15 + i, row + 3)];
            if (Math.max(left, right) >= 101.95) crowned++;
        }
        assertTrue(crowned * 2 >= main.x.length);
        assertFalse(state.levees.wet.isEmpty());
    }

    @Test void oneHighProbeTapersOnlyItsOwnCrestOverThreeSteps() {
        state.z[node(100, MID + 4)] = 105;
        shape(null);
        assertEquals(101, state.z[node(100, MID + 2)]);
        assertTrue(state.z[node(100, MID - 2)] >= 102);
        for (int sign : new int[]{-1, 1}) {
            float prior = 101;
            for (int d = 1; d <= 3; d++) {
                float y = state.z[node(100 + sign * d, MID + 2)];
                assertTrue(y > prior, "Crest step " + sign * d);
                if (d == 1) assertTrue(y < 102);
                prior = y;
            }
            assertTrue(state.z[node(100 + sign * 4, MID + 2)] >= 102);
        }
    }

    @Test void aLongCliffOnlyEndsItsOwnCrest() {
        for (int x = 68; x <= 100; x++) state.z[node(x, MID + 5)] = 106;
        shape(null);
        for (int x = 68; x <= 100; x++) {
            assertEquals(101, state.z[node(x, MID + 2)]);
            int opposite = node(x, MID - 2);
            // The three level donors at the join drain across this bank at 101.
            if (Math.abs(x - JOIN) <= 1) {
                assertEquals(opposite, flow.receiver[node(x, MID - 3)]);
                assertEquals(101, state.z[opposite]);
            } else assertTrue(state.z[opposite] >= 102, "opposite crest at " + x);
        }
        assertTrue(state.z[node(63, MID + 2)] >= 102);
        assertTrue(state.z[node(105, MID + 2)] >= 102);
    }

    @Test void countOnlyFittedCreekCrossingsAndExposeAnyBlockedCrest() {
        var gaps = new LeveeGaps(4);
        for (int q : new int[]{12, 8, 9, 7}) gaps.add(node(q, MID));
        gaps.sort();
        gaps.tributary(node(7, MID));
        gaps.raised(node(8, MID));
        var plan = RillPlan.of(java.util.List.of(new RillPlan.Column(8 * STEP, MID * STEP, 99, 100),
            new RillPlan.Column(9 * STEP, MID * STEP, 99, 100), new RillPlan.Column(9 * STEP + 1, MID * STEP, 99, 100)));
        assertEquals(new LeveeGaps.Count(1, 1, 2, 1), gaps.count(in, plan));
    }

    @Test void eachMarginHasThreeOrMoreStepsOfContinuousFall() {
        double first = LeveeEdge.nodes(42, 220, -92, STEP);
        double last = LeveeEdge.nodes(42, 236, -92, STEP);
        assertTrue(first >= 3 && last >= 3);
        assertNotEquals(first, last);
        assertEquals(0, LeveeEdge.weight(0, first));
        assertTrue(LeveeEdge.weight(1, first) > 0);
        assertTrue(LeveeEdge.weight(2, first) < 1);
        assertEquals(1, LeveeEdge.weight(first, first));
    }

    @Test void gapScanStopsAtTheRowLimitEvenWhenTheNextWordHasProposals() {
        var patch = new LeveePatch(state, flow, in.control);
        int start = Math.ceilDiv(node(0, MID), Long.SIZE) * Long.SIZE;
        int far = start + 2 * Long.SIZE;
        assertEquals(far, patch.next(start, far));
        patch.sweep(far, 0, 99);
        patch.sweep(start - 1, 0, 99);
        patch.sweep(start, 0, 99);
        assertEquals(start - 2, patch.next(start - 3, start - 2));
        assertEquals(start - 1, patch.next(start - 2, far + 1));
        assertEquals(start, patch.next(start, far + 1));
        assertEquals(far - 1, patch.next(start + 1, far - 1));
        assertEquals(far, patch.next(start + 1, far + 1));
        assertEquals(far + 1, patch.next(far + 1, far + 1));
        assertEquals(-1, patch.at(grid.size + WIDTH));
    }

    @Test void roundedBeltCutAndBankRiseLeaveNoProposal() {
        Arrays.fill(main.water, 100.66);
        Arrays.fill(main.baseWidth, 12);
        int swept = node(66, MID + 2), edge = node(66, MID + 5);
        net.sweptNodes = new int[][]{{swept}};
        state.z[swept] = 103;
        state.z[edge] = 102;
        state.z[flow.receiver[edge]] = 95;
        var patch = new LeveePatch(state, flow, in.control);
        BeltPlaning.swept(state, flow, net, in, patch);
        assertTrue(patch.at(swept) >= 0);
        assertEquals(-1, patch.at(edge));
        patch.offer(edge, 0, 0, 34, 100.66, Math.nextUp(102.0), LeveePatch.EDGE);
        assertEquals(-1, patch.at(edge));
        patch.beginGaps();
        patch.drain(null, null, new BeltPlaning.Report(), null);
        assertEquals(102, state.z[edge]);
    }

    @Test void groundKeepsTheDrawnNetworkAndTheOriginalDrainage() {
        var branch = river(JOIN, 8, 0, 1, MID - 7, 8, RiverTypes.POOL_RIFFLE);
        branch.endNode = node(JOIN, MID);
        branch.receivingStream = 0;
        branch.joinStation = JOIN - 15;
        branch.x[17] += 13.625;
        main.z[12] -= 7.25;
        net.reaches.getLast().oceanMouth = false;
        for (var s : net.streams) for (int key : s.nodes) net.nodeOrder[key] = 1;
        int swept = node(66, MID + 3);
        net.sweptNodes = new int[][]{{swept}, null};
        var before = ChannelVectors.build(net, state, in.read, 0, 0);
        int[] receiver = flow.receiver.clone(), order = flow.stack.clone();
        byte[] direction = flow.direction.clone();
        var book = new BeltPlaning.Report();
        RiverLevees.lay(in, state, flow, net, null, book, null, true);
        assertTrue(book.lowered > 0);
        var after = ChannelVectors.build(net, state, in.read, 0, 0);
        assertArrayEquals(before.start, after.start);
        assertArrayEquals(before.x, after.x);
        assertArrayEquals(before.z, after.z);
        assertArrayEquals(before.width, after.width);
        assertArrayEquals(before.depth, after.depth);
        assertArrayEquals(before.water, after.water);
        assertArrayEquals(before.receiving, after.receiving);
        assertArrayEquals(receiver, flow.receiver);
        assertArrayEquals(direction, flow.direction);
        assertArrayEquals(order, flow.stack);
        for (int i = 0; i < grid.size; i++) {
            if (receiver[i] < 0) continue;
            assertTrue(state.z[i] >= state.z[receiver[i]], "Rising link at " + i);
            assertTrue(state.z[i] >= 100);
        }
    }

    @Test void aWadiCrossesSixHundredBlocksOfPlainDryUntilAWetJoin() {
        Arrays.fill(main.width, 12);
        Arrays.fill(main.baseWidth, 12);
        byte[] types = new byte[main.x.length];
        Arrays.fill(types, 0, 25, (byte) RiverTypes.WADI);
        Arrays.fill(types, 25, types.length, (byte) RiverTypes.MEANDERING);
        main.kinds = new RiverKinds(main.param, ChannelNetwork.arc(new double[][]{main.x, main.z}),
            main.width, types, new byte[types.length], types);
        var arm = river(57, MID, 1, 0, 16, 8, RiverTypes.MEANDERING);
        arm.receivingStream = 0;
        arm.forkStation = 57 - 15;
        arm.joinStation = 72 - 15;
        net.reaches.getLast().oceanMouth = false;
        for (int i = 1; i < arm.mouthVertex; i++) arm.z[i] -= 40 * StrictMath.sin(Math.PI * i / arm.mouthVertex);
        var wet = river(115, 8, 0, 1, MID - 7, 8, RiverTypes.POOL_RIFFLE);
        wet.receivingStream = 0;
        wet.joinStation = 115 - 15;
        net.reaches.getLast().oceanMouth = false;
        String mouths = "rtf.fluvial." + RiverPieces.MOUTHS.key(), kinds = "rtf.fluvial." + RiverPieces.TYPES.key();
        String oldMouths = System.setProperty(mouths, "true"), oldKinds = System.setProperty(kinds, "true");
        try {
            var dry = LeveeDry.segments(in, state, net);
            assertEquals(arm.mouthVertex, dry[1].cardinality());
            assertTrue(dry[0].get(114 - 15));
            assertFalse(dry[0].get(115 - 15));
            shape(null);
            assertEquals(101, state.z[node(78, MID + 2)]);
            assertTrue(state.z[node(135, MID + 2)] >= 102);
        } finally {
            if (oldMouths == null) System.clearProperty(mouths);
            else System.setProperty(mouths, oldMouths);
            if (oldKinds == null) System.clearProperty(kinds);
            else System.setProperty(kinds, oldKinds);
        }
    }

    @Test void aLowDonorKeepsItsGapEvenOnTheCrest() {
        int low = node(66, MID + 3), crest = node(66, MID + 2);
        state.z[low] = 101.25f;
        shape(null);
        assertTrue(state.z[crest] < 101.25f);
        assertTrue(state.z[crest] >= state.z[flow.receiver[crest]]);
        assertTrue(state.z[node(65, MID + 2)] >= 102);
    }

    @Test void theWaterAndBothLinksLimitTheSameWrite() {
        int key = node(50, MID + 2), out = flow.receiver[key], in = node(50, MID + 3);
        assertEquals(Math.nextUp(state.z[out]), LeveeDrainage.fit(state, flow, key, 84, 99));
        assertEquals(100.75f, LeveeDrainage.fit(state, flow, key, 84, 100.75f));
        assertEquals(Math.nextDown(state.z[in]), LeveeDrainage.fit(state, flow, key, 107, 100));
        assertEquals(state.z[key], LeveeDrainage.fit(state, flow, key, 105, 104));
    }

    @Test void tributaryPassesThroughTheCrest() {
        var branch = river(JOIN, 8, 0, 1, MID - 7, 8, RiverTypes.POOL_RIFFLE);
        branch.receivingStream = 0;
        var surface = state.finalElevation();
        var original = surface.clone();
        shape(surface);
        for (int row = MID - 9; row < MID; row++) {
            assertEquals(original[node(JOIN, row)], surface[node(JOIN, row)]);
            assertEquals(original[node(JOIN + 1, row)], surface[node(JOIN + 1, row)]);
        }
        for (int d = 2; d <= 4; d++) {
            assertTrue(surface[node(JOIN - 10, MID - d)] >= 102);
            assertTrue(surface[node(JOIN - 10, MID - d)] <= 103);
        }
        assertArrayEquals(state.z, surface);
        assertFalse(state.levees.wet.isEmpty());
        int wet = state.levees.wet.nextSetBit(0);
        assertTrue(new RiverPoolsGround(in, state).wet((wet % WIDTH) * STEP, (wet / WIDTH) * STEP, 100));
    }

    private RiverLevees link(int from, int to, int side, float saddle, float receiver) {
        var run = new RiverLevees(in, state, flow, net, true, true);
        for (int x = from; x <= to; x++) {
            state.z[node(x, MID + 9)] = saddle;
            state.z[node(x, MID + 10)] = receiver;
        }
        run.patch.offer(node(from, MID + 9), 0, 2 * from + 1, 65, 100, 100.25, LeveePatch.SWAMP);
        run.patch.offer(node(to, MID + 9), 0, 2 * to + side, 65, 100, 100.25, LeveePatch.SWAMP);
        run.patch.connect(run);
        run.patch.beginGaps();
        run.patch.drain(run, null, null, null);
        return run;
    }

    @Test void wetPatchesJoinAcrossFortyEightBlocksAndStayAboveTheReceiver() {
        var run = link(50, 56, 1, 101, 100.375f);
        assertEquals(5, run.patch.linked);
        for (int x = 50; x <= 56; x++) {
            int key = node(x, MID + 9);
            assertTrue(run.marks.wet.get(key));
            assertTrue(state.z[key] > state.z[flow.receiver[key]]);
            assertTrue(state.z[key] >= 100 && state.z[key] <= 100.5);
            assertTrue(state.z[node(x, MID + 8)] >= state.z[key]);
        }
    }

    @Test void neitherHighSaddlesNorOtherBanksNorDistantPatchesExtendTheWetland() {
        assertEquals(0, link(35, 40, 1, 101.5f, 100).patch.linked);
        assertEquals(0, link(60, 65, 0, 101, 100).patch.linked);
        assertEquals(0, link(90, 97, 1, 101, 100).patch.linked);
        assertEquals(0, link(110, 115, 1, 101, 100.75f).patch.linked);
        assertEquals(101, state.z[node(113, MID + 9)]);
    }

    @Test void allWetGroundCanDrainToTheRiverThroughTheLowerEnd() {
        shape(null);
        BitSet wet = state.levees.wet, seen = new BitSet(grid.size);
        int[] queue = new int[grid.size];
        int used = 0;
        // Seed only the downstream outlet. An isolated hollow at the right height must still fail.
        for (int x = LAST - 2; x <= LAST; x++) for (int z : new int[]{MID - 2, MID + 2}) {
            int n = node(x, z);
            assertTrue(state.z[n] >= 100 && state.z[n] < 100.5);
            seen.set(n);
            queue[used++] = n;
        }
        for (int at = 0; at < used; at++) {
            int i = queue[at];
            if (grid.onBorder(i)) continue;
            for (int delta : grid.offset) {
                int j = i + delta;
                if (seen.get(j) || state.z[j] < state.z[i] || state.z[j] > 100.5) continue;
                seen.set(j);
                queue[used++] = j;
            }
        }
        assertTrue(wet.cardinality() > 100);
        for (int i = wet.nextSetBit(0); i >= 0; i = wet.nextSetBit(i + 1)) {
            assertTrue(state.z[i] >= 100 && state.z[i] <= 100.5);
            assertTrue(seen.get(i), "Closed low ground at " + i);
        }
    }

    @Test void packedMarksIgnoreTheChoiceOfReferenceHeader() throws ReflectiveOperationException {
        shape(null);
        var reference = pack(false);
        var published = pack(true);
        int marked = 0;
        for (int i = 0; i < reference.tiles.length; i++) {
            var a = reference.tiles[i];
            var b = published.tiles[i];
            assertArrayEquals(a.dz, b.dz);
            assertArrayEquals(a.zFinal, b.zFinal);
            assertArrayEquals(a.flags, b.flags);
            assertArrayEquals(a.flags2, b.flags2);
            if (b.flags2 == null) continue;
            for (int q = 0; q < b.flags2.length; q++) if ((b.flags2[q] & StoredForm.CORRIDOR) != 0) {
                assertNotEquals(0, b.flags[q] & StoredForm.FLOODPLAIN);
                marked++;
            }
        }
        assertTrue(marked > 0);
    }

    private StoredForm pack(boolean table) throws ReflectiveOperationException {
        var read = new ReadParameters();
        if (!table) read.cliffBands = 0;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, STEP, WIDTH, grid.height, 63, read);
        var solved = new ErosionSolver.Result();
        solved.state = state;
        solved.routing = flow;
        var pack = HydrologySolver.class.getDeclaredMethod("pack", HydrologyInput.class, StoredForm.Header.class,
            ErosionState.class, ErosionSolver.Result.class, ChannelNetwork.class, byte[].class, BitSet.class, byte[].class,
            ReadParameters.class, boolean.class, boolean.class, BeltRestoration.class, boolean.class, boolean.class);
        pack.setAccessible(true);
        Object packed = pack.invoke(null, in, header, state, solved, net, in.nodeKind, new BitSet(), new byte[grid.size],
            read, false, false, null, false, !table);
        var stored = packed.getClass().getDeclaredMethod("stored");
        stored.setAccessible(true);
        var result = (StoredForm) stored.invoke(packed);
        return table ? result.withRiverTable(RiverTable.neutral(result.vectors, read.freeboard)) : result;
    }

    @Test void quickReturnsTheEmptyMasksBeforeEitherShorePath() {
        class Account implements SolveControl, BlockCompositionAssembly.Lease {
            long kept, returned;
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public BlockCompositionAssembly.Lease riverLease() { return this; }
            @Override public void allocated(String part, long bytes) {
                if (RiverLevees.PART.equals(part)) kept += bytes;
            }
            @Override public void retire(String part, long bytes) {
                if (RiverLevees.PART.equals(part)) returned += bytes;
            }
        }
        in.network.naturalCourses = false;
        main.kinds = null;
        String key = "rtf.fluvial." + RiverPieces.LEVEES.key();
        String old = System.setProperty(key, "true");
        try {
            for (var fans : new RiverFans.Report[]{null, new RiverFans.Report()}) {
                state.fans = fans;
                var account = new Account();
                var input = new HydrologyInput(0, 0, STEP, WIDTH, grid.height, 63, in.baseElevation,
                    in.nodeKind, in.owned, in.erodibility, in.rain, in.erosion, in.network, in.read, account);
                RiverLevees.quick(input, state, flow, net, state.finalElevation());
                assertNull(state.levees);
                assertEquals(LeveeMarks.bytes(grid.size, true), account.kept);
                assertEquals(account.kept, account.returned);
            }
        } finally {
            if (old == null) System.clearProperty(key);
            else System.setProperty(key, old);
        }
    }

    @Test void quickLeavesBrokenTreadsOnOneSideAndAvoidsTheGorge() {
        Arrays.fill(state.z0, 112);
        for (int k = 0; k < grid.size; k++) {
            if (Math.abs(k / WIDTH - MID) >= 10) state.z[k] = k / WIDTH > MID ? 106 : 110;
            if (k / WIDTH > MID) state.z0[k] = 120;
            if (k / WIDTH > MID + 1) {
                if (k / WIDTH < MID + 10) state.z[k] = Math.min(state.z[k], 101);
                if (!grid.onBorder(k)) GorgeTrace.direct(grid, flow, k, k - WIDTH);
            }
        }
        stack();
        int n = main.x.length;
        byte[] type = new byte[n], gorge = new byte[n];
        Arrays.fill(type, (byte) RiverTypes.POOL_RIFFLE);
        Arrays.fill(gorge, 0, 30, (byte) 1);
        main.kinds = new RiverKinds(main.param, main.x, main.width, type, gorge, type);
        shape(state.finalElevation());
        var flags = new byte[grid.size];
        Arrays.fill(flags, (byte) StoredForm.FLOODPLAIN);
        byte[] marks = RiverLevees.details(in, state, flags, null);
        assertNotNull(marks);
        int count = 0;
        for (int i = 0; i < marks.length; i++) if ((marks[i] & StoredForm.TERRACE_MASK) != 0) {
            assertTrue(i / WIDTH > MID);
            assertTrue(i % WIDTH >= 45);
            assertTrue(state.z[i] >= 103);
            count++;
        }
        assertTrue(count > 0);
    }
}
