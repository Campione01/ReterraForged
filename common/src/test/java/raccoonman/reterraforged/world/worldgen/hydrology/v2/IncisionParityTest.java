package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The banded capacity and the lazily loaded rock columns against the serial passes of de176f75. */
class IncisionParityTest {
    private static final int W = 150, H = 238, CHUNKS = 7;
    private static final Lattice GRID = new Lattice(W, H, 8);
    private static final ErosionParameters P = ErosionParameters.builder().build();

    private static final class Fixture {
        final ErosionState st;
        final FlowRouting flow = new FlowRouting(GRID);
        final LakeEvolution lakes = new LakeEvolution(GRID);
        final StreamPowerIncision.Geology geology;
        int joints;

        // A random tree draining west in seven separate strips. Receivers always lie one column further west.
        Fixture(long seed, boolean layered) {
            var random = new Random(seed);
            int n = GRID.size;
            float[] base = new float[n], ones = new float[n], rock = new float[n];
            byte[] owned = new byte[n];
            Arrays.fill(ones, 1);
            Arrays.fill(rock, 1);
            Arrays.fill(owned, (byte) 1);
            int[] stack = new int[n];
            int size = 0;
            var receiver = flow.receiver;
            Arrays.fill(receiver, -1);
            Arrays.fill(flow.direction, (byte) -1);
            int rows = H / CHUNKS;
            for (int c = 0; c < CHUNKS; c++) {
                flow.chunkStart[c] = size;
                for (int x = 0; x < W; x++) {
                    for (int row = c * rows; row < (c + 1) * rows; row++) {
                        int i = row * W + x;
                        stack[size++] = i;
                        if (x == 0) {
                            base[i] = 60 + random.nextFloat();
                            continue;
                        }
                        if (GRID.onBorder(i)) {
                            base[i] = 100 + 2 * x;
                            continue;
                        }
                        // A shared phase bundles neighbouring rows into channels.
                        int bend = (row + (int) Math.round(3 * Math.sin(x * 0.2 + c))) % 5;
                        int dir = 4 + (random.nextInt(4) == 0 ? random.nextInt(3) - 1 : bend == 2 ? 0 : bend < 2 ? -1 : 1);
                        int next = row + Lattice.DZ[dir];
                        if (next < c * rows || next >= (c + 1) * rows) dir = 4;
                        flow.direction[i] = (byte) dir;
                        receiver[i] = i + GRID.offset[dir];
                        float rise = random.nextFloat();
                        base[i] = base[receiver[i]] + 0.01f + 14 * rise * rise * rise;
                    }
                }
            }
            flow.chunkCount = CHUNKS;
            flow.chunkStart[CHUNKS] = flow.stackSize = size;
            System.arraycopy(stack, 0, flow.stack, 0, size);
            st = new ErosionState(GRID, base, owned, rock, ones, 62);
            st.initSlopeLimits(P);
            st.epochOwned = owned;
            st.epochRead = new ReadParameters();
            st.supply = new SparseColumn(n, 0f);
            st.alluvium = new float[n];
            st.deposited = new SparseColumn(n, 0f);
            st.minElevation = new SparseColumn(n, Float.NEGATIVE_INFINITY);
            st.floorRecord = new FloorRecord(n, 30);
            st.corridor = new byte[n];
            st.epochWriteMask = new EpochWriteMask(n);
            int[] basins = new int[n];
            for (int i = 0; i < n; i++) basins[i] = 1 + i / W / rows;
            st.epochWriteMask.finish(basins);
            for (int q = size - 1; q >= 0; q--) {
                int i = stack[q];
                flow.area[i] += 64 * 25;
                if (receiver[i] >= 0) flow.area[receiver[i]] += flow.area[i];
            }
            for (int q = 0; q < size; q++) {
                int i = stack[q], r = receiver[i];
                rock[i] = 0.3f + 2.7f * random.nextFloat();
                if (!st.active(i) || r < 0) continue;
                if (random.nextInt(50) != 0) st.epochWriteMask.land().set(i);
                st.z[i] = Math.max(Math.nextUp(st.z[r]), base[i] - (flow.area[i] >= P.channelHeadArea ? 25 : 3) * random.nextFloat());
                if (random.nextInt(3) == 0) st.alluvium[i] = 4 * random.nextFloat();
                st.deposited.set(i, 0.5f * st.alluvium[i]);
                switch (random.nextInt(300)) {
                    case 0 -> { st.lakeId.set(i, 0); st.flags[i] |= NodeFlags.LAKE; }
                    case 1 -> st.flags[i] |= NodeFlags.FILLED;
                    case 2 -> { st.flags[i] |= NodeFlags.LAKE_OUTLET; st.minElevation.set(i, base[i] - 2); }
                    case 3 -> st.corridor[i] = 1;
                    case 4 -> st.flags[i] |= NodeFlags.CHANNEL;
                    case 5, 6, 7, 8, 9 -> st.floorRecord.put(i, st.z[i], random.nextBoolean() ? r : i + 1, 2);
                    case 10 -> st.epochOwned[i] = 0;
                    default -> { }
                }
            }
            geology = layered ? StreamPowerIncision.Geology.create(14, base) : null;
        }

        // Peaks without donors, so high that the sum of the cuts rounds differently in every order.
        Fixture peaks() {
            for (int i = 0; i < GRID.size; i++) {
                if (i % 50 == 0 && st.active(i) && flow.area[i] == 64 * 25 && st.flags[i] == 0) st.z[i] = 1e11f;
            }
            return this;
        }

        // With several workers the second stack is built from the great basins of the first.
        Fixture route(RowParallel workers) {
            for (int round = 0; round < 2; round++) {
                flow.buildStack(st, workers);
                int[] subtree = new int[GRID.size];
                for (int q = flow.stackSize - 1; q >= 0; q--) {
                    int i = flow.stack[q];
                    if (st.active(i)) subtree[i]++;
                    if (flow.receiver[i] >= 0) subtree[flow.receiver[i]] += subtree[i];
                }
                if (round == 0 && workers.threads() > 1) flow.cuts.choose(st, flow, subtree);
            }
            return this;
        }

        int cutBasins() {
            int cut = 0;
            for (int c = 0; c < flow.chunkCount; c++) if (flow.cuts.met(flow.cuts.first(c), c)) cut++;
            return cut;
        }

        BankCapacity prepare(RowParallel workers) {
            return BankCapacity.prepare(st, flow, P, st.z0, lakes.scratchHeights(), lakes.scratchNodes(), SolveControl.NONE,
                false, geology, workers);
        }
    }

    @Test
    void capacityAndIncisionMatchTheSerialPasses() {
        int joints = 0, raised = 0, cut = 0;
        int[] parts = new int[2];
        for (String ground : new String[]{"layered", "uniform", "peaks"}) {
            boolean layered = ground.equals("layered"), exact = !ground.equals("peaks");
            for (long seed = 1; seed <= 4; seed++) {
                Fixture old = new Fixture(seed, layered);
                if (!exact) old.peaks();
                try (var one = new RowParallel(1)) { old.route(one); }
                float[] minimum = new Serial(old).capacity();
                joints += old.joints;
                var expected = new StreamPowerIncision.Report();
                incise(old, minimum, expected);
                for (int count : new int[]{1, 16}) {
                    String at = ground + " seed=" + seed + " workers=" + count;
                    var now = new Fixture(seed, layered);
                    if (!exact) now.peaks();
                    var report = new StreamPowerIncision.Report();
                    try (var workers = new RowParallel(count)) {
                        now.route(workers);
                        parts[exact ? 0 : 1] += now.cutBasins();
                        if (count == 1) assertEquals(0, now.cutBasins(), at);
                        var capacity = now.prepare(workers);
                        assertEquals(exact, capacity.exactSums(), at);
                        for (int q = 0; q < now.flow.stackSize; q++) {
                            int i = now.flow.stack[q];
                            assertEquals(Float.floatToRawIntBits(minimum[i]), Float.floatToRawIntBits(capacity.minimum(i)),
                                at + " node=" + i);
                            if (count == 1 && minimum[i] > Float.NEGATIVE_INFINITY && minimum[i] < now.st.z[i]) raised++;
                        }
                        StreamPowerIncision.apply(now.st, now.flow, P, report, workers, now.lakes, capacity, now.geology);
                    }
                    assertArrayEquals(old.st.z, now.st.z, at);
                    assertArrayEquals(SparseColumns.plain(old.st.lastDrop), SparseColumns.plain(now.st.lastDrop), at);
                    assertArrayEquals(SparseColumns.plain(old.st.supply), SparseColumns.plain(now.st.supply), at);
                    assertArrayEquals(old.st.alluvium, now.st.alluvium, at);
                    assertArrayEquals(SparseColumns.plain(old.st.deposited), SparseColumns.plain(now.st.deposited), at);
                    assertEquals(expected.limitedNodes, report.limitedNodes, at);
                    assertEquals(expected.maxDrop, report.maxDrop, at);
                    assertEquals(expected.incisedVolume, report.incisedVolume, at);
                }
                cut += expected.limitedNodes;
            }
        }
        // The fixture has to reach the confluence rule, open capacity, the slope limit and basins in parts.
        assertTrue(joints > 100 && raised > 1000 && cut > 100 && parts[0] > 0 && parts[1] > 0,
            joints + " " + raised + " " + cut + " " + Arrays.toString(parts));
    }

    @Test
    void sideFailuresMatchTheSerialRetreat() {
        int contacts = 0, failures = 0, spread = 0;
        for (long seed = 1; seed <= 3; seed++) {
            var first = new Fixture(seed, true);
            first.st.epochWriteMask.begin(GRID.size);
            double moved = 0;
            try (var one = new RowParallel(1)) {
                int passages = StreamPowerIncision.apply(first.st, first.flow, P, new StreamPowerIncision.Report(), one,
                    first.lakes, first.prepare(one), first.geology);
                var serial = new Serial(first);
                serial.retreat(first.lakes.scratchNodes(), passages);
                contacts += serial.contacts;
                failures += serial.failures;
                spread += serial.spread;
            }
            for (int count : new int[]{1, 16}) {
                var now = new Fixture(seed, true);
                now.st.epochWriteMask.begin(GRID.size);
                float[] before;
                try (var workers = new RowParallel(count)) {
                    var capacity = now.prepare(workers);
                    int passages = StreamPowerIncision.apply(now.st, now.flow, P, new StreamPowerIncision.Report(), workers,
                        now.lakes, capacity, now.geology);
                    before = now.st.z.clone();
                    capacity.retreat(now.lakes, passages, SolveControl.NONE, 1);
                }
                assertArrayEquals(new byte[GRID.size], now.lakes.scratchMarks());
                for (int i = 0; i < before.length; i++) moved += before[i] - now.st.z[i];
                assertTrue(moved > 0);
                assertArrayEquals(first.st.z, now.st.z);
                assertArrayEquals(SparseColumns.plain(first.st.supply), SparseColumns.plain(now.st.supply));
                assertArrayEquals(first.st.alluvium, now.st.alluvium);
                for (int i = 0; i < before.length; i++) {
                    assertEquals(first.st.epochWriteMask.nextCollapse(i), now.st.epochWriteMask.nextCollapse(i));
                }
            }
        }
        // The fixture has to reach undercut banks, unstable faces and scarps that reach further banks.
        assertTrue(contacts > 100 && failures > 100 && spread > 100, contacts + " " + failures + " " + spread);
    }

    // One sum per chunk, added up in the order of the chunks.
    private static void incise(Fixture f, float[] minimum, StreamPowerIncision.Report report) {
        double volume = 0;
        for (int c = 0; c < f.flow.chunkCount; c++) volume += incise(f, minimum, report, f.flow.chunkStart[c], f.flow.chunkStart[c + 1]);
        report.incisedVolume += volume * GRID.cellArea();
    }

    // StreamPowerIncision.applyRange as it was, with a column loaded for every node. Returns the sum of the cuts in blocks.
    private static double incise(Fixture f, float[] minimum, StreamPowerIncision.Report report, int from, int to) {
        var st = f.st;
        var rock = new StreamPowerIncision.Profile();
        double volume = 0;
        for (int q = from; q < to; q++) {
            int i = f.flow.stack[q], r = f.flow.receiver[i];
            if (NodeFlags.fixed(st.flags[i])) continue;
            if (!st.epochLandAllowed(i)) {
                st.lastDrop.set(i, 0);
                continue;
            }
            double d = GRID.distance[f.flow.direction[i]], zr = st.z[r], zi = st.z[i], sqrtA = Math.sqrt(f.flow.area[i]);
            double ks = P.streamPowerThreshold;
            double floor = zr + (P.thresholdRockExponent == 0 ? ks : P.thresholdRockExponent == 1 ? ks / st.kRock[i]
                : ks / Math.sqrt(st.kRock[i])) * d / sqrtA;
            double next = zi, h = st.alluvium[i], kdt = P.incisionPerStep();
            boolean erodes = zi > floor && f.flow.area[i] >= P.channelHeadArea;
            if (f.geology != null) {
                rock.load(f.geology, st, i);
                if (erodes) next = rock.cut(P, st.z0[i], zi, zr, st.kRock[i], sqrtA, d, h, P.coverRatio, kdt, null);
            } else if (erodes) {
                double k = kdt * st.kRock[i] * sqrtA / d;
                if (P.softIncisionCap) k *= Math.max(0.0, 1.0 - (st.z0[i] - zi) / P.maxIncision);
                next = (zi + k * floor) / (1.0 + k);
                if (h > 0) {
                    double fs = k * P.coverRatio, zs = (zi + fs * floor) / (1.0 + fs);
                    double rest = k * (1.0 - h / (zi - zs));
                    next = zi - zs <= h ? zs : (zi - h + rest * floor) / (1.0 + rest);
                }
            }
            next = Math.max(next, Math.min(zi, st.z0[i] - P.maxIncision));
            float z = st.floorAt(i, (float) next, (float) zi), before = z;
            if (f.geology != null) {
                z = rock.limit(st.z0[i], z, zr, d, StreamPowerIncision.Geology.inherited(st, P, i, r, d));
            } else {
                double wall = zr + st.slopeLimit(i, r, d, P) * d;
                if (z > wall) z = (float) wall;
            }
            if (z < before) report.limitedNodes++;
            if (z <= zr) z = (float) Math.min(zi, zr + P.epsilon);
            z = Math.max(z, minimum[i]);
            double drop = zi - z;
            st.lastDrop.set(i, (float) drop);
            report.maxDrop = Math.max(report.maxDrop, drop);
            volume += drop;
            st.z[i] = z;
            if (drop > 0) st.supply.add(i, (float) drop);
            st.takeAlluvium(i, drop);
        }
        return volume;
    }

    // BankCapacity.compute as it was: one walk down the stack and one back.
    private static final class Serial {
        private static final int HELD = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED;
        private final Fixture f;
        private final ErosionState st;
        private final FlowRouting flow;
        private final float[] raw, minimum = new float[GRID.size];
        private final StreamPowerIncision.Profile rock = new StreamPowerIncision.Profile();
        private final BankCapacity.Side left = new BankCapacity.Side(), right = new BankCapacity.Side();

        Serial(Fixture f) {
            this.f = f;
            st = f.st;
            flow = f.flow;
            raw = st.z0;
        }

        float[] capacity() {
            for (int at = 0; at < flow.stackSize; at++) {
                int i = flow.stack[at];
                minimum[i] = st.z[i];
                if (NodeFlags.fixed(st.flags[i]) || !st.epochLandAllowed(i) || flow.receiver[i] < 0) continue;
                if (!stream(i)) {
                    minimum[i] = Float.NEGATIVE_INFINITY;
                    continue;
                }
                double most = Math.min(P.maxIncision, Math.max(0, raw[i] - st.seaLevel));
                double work = most * Math.max(GRID.spacing, P.channelWidth(flow.area[i]));
                int dir = (flow.direction[i] + 2) & 7;
                bank(i, dir, most, work, left);
                bank(i, dir ^ 4, most, work, right);
                require(i, st.z0[i] - Math.min(left.depth, right.depth));
            }
            for (int at = flow.stackSize - 1; at >= 0; at--) {
                int i = flow.stack[at], r = flow.receiver[i];
                if (r < 0 || !stream(i) || !stream(r) || !st.epochLandAllowed(i) || !st.epochLandAllowed(r)
                    || NodeFlags.fixed(st.flags[i]) || NodeFlags.fixed(st.flags[r]) || !st.sameEpochBasin(i, r)) continue;
                double d = GRID.distance[flow.direction[i]], floor;
                if (f.geology == null) {
                    floor = minimum[i] - st.slopeLimit(i, r, d, P) * d;
                } else {
                    rock.load(f.geology, st, i);
                    rock.at((double) st.z0[i] - minimum[i]);
                    floor = minimum[i] - Math.max(rock.slope, StreamPowerIncision.Geology.inherited(st, P, i, r, d)) * d;
                }
                if (floor > minimum[r]) require(r, floor);
            }
            return minimum;
        }

        private void require(int i, double height) {
            float value = (float) height;
            if (value < height) value = Math.nextUp(value);
            minimum[i] = Math.min(value, st.z[i]);
        }

        private boolean stream(int i) {
            return flow.area[i] >= P.channelHeadArea || (st.flags[i] & NodeFlags.CHANNEL) != 0;
        }

        private boolean open(int i, int j) { return open(i, j, HELD); }

        private boolean open(int i, int j, int held) {
            return st.active(j) && st.epochOwned[j] != 0 && st.sameEpochBasin(i, j) && (st.flags[j] & held) == 0
                && st.lakeId.get(j) < 0 && !Float.isFinite(st.minElevation.get(j)) && st.corridor[j] == 0;
        }

        private boolean bed(int i, int j, double distance, boolean planed) {
            if (Math.abs((double) st.z[j] - st.z[i]) > P.reachHeight) return false;
            if (distance <= 0.5 * P.channelWidth(flow.area[i])) return true;
            if (!planed) return false;
            int source = st.floorRecord.source(j);
            return source == i || source == flow.receiver[i] || source >= 0 && flow.receiver[source] == i;
        }

        private void bank(int i, int dir, double most, double work, BankCapacity.Side side) {
            side.reset();
            double length = GRID.distance[dir];
            int previous = i;
            double reserve = DryBankCut.MODE != DryBankCut.SECTION || flow.area[i] < P.areaChannel ? 0
                : BankCapacity.occupiedRun(0.5 * P.channelWidth(flow.area[i]), GRID.spacing);
            while (side.depth < most) {
                int j = previous + GRID.offset[dir];
                if (!open(i, j) || (dir & 1) != 0 && (!open(i, previous + GRID.offset[dir - 1])
                    || !open(i, previous + GRID.offset[(dir + 1) & 7]))) break;
                double rise = (double) raw[j] - raw[previous];
                if (Math.abs(rise) > P.cliffSlope * length || rise < 0 && raw[previous] > raw[i]) break;
                int r = flow.receiver[i];
                if (stream(j)) {
                    if (side.width == 0 && (flow.receiver[j] == i || flow.receiver[j] == r) && st.active(r)
                        && st.epochLandAllowed(r) && stream(r) && st.sameEpochBasin(i, r)) {
                        side.depth = Math.max(0, st.z0[r] - minimum[r]);
                        f.joints++;
                    }
                    break;
                }
                if (flow.receiver[j] < 0 || !st.sameEpochBasin(i, flow.receiver[j])) break;
                if (side.width == 0 && bed(i, j, side.toe + length, st.floorRecord.step(j) != 0)) {
                    side.toe += length;
                    reserve = Math.max(0.0, reserve - length);
                    previous = j;
                    continue;
                }
                if (f.geology == null) {
                    side.section(length, Math.max(Math.min(st.criticalSlopeAt(previous), st.criticalSlopeAt(j)), rise / length),
                        false, work * 0.5);
                } else {
                    double remaining = length - Math.min(reserve, length);
                    reserve = Math.max(0.0, reserve - length);
                    if (remaining == 0) {
                        side.toe += length;
                        previous = j;
                        continue;
                    }
                    rock.load(f.geology, st, j);
                    while (remaining > 0) {
                        rock.at(side.depth);
                        double slope = Math.max(rock.slope, rise / length), span = (rock.bottom - side.depth) / slope;
                        side.section(Math.min(span, remaining), slope, rock.hard, work * 0.5);
                        if (span >= remaining) break;
                        side.depth = rock.bottom;
                        remaining -= span;
                    }
                }
                side.relief = Math.max(side.relief, (double) raw[j] - raw[i]);
                previous = j;
            }
            side.depth = Math.min(most, Math.min(side.depth, side.relief + side.affordable));
        }

        // BankCapacity.retreat as it was: contacts, scarps and debits each in one walk. The queue starts with count sites.
        private int contacts, failures, spread, tail;
        private int[] queue;
        private final byte[] marks = new byte[GRID.size];
        private final Map<Integer, Float> waiting = new HashMap<>();

        void retreat(int[] sites, int count) {
            queue = sites;
            tail = count;
            var need = new double[8];
            for (int k = 0; k < count; k++) {
                int i = queue[k];
                if (flow.area[i] < P.areaChannel || flow.receiver[i] < 0 || !st.epochLandAllowed(i) || !open(i, i)
                    || !(st.lastDrop.get(i) > 0)) continue;
                double allowance = 0.5 * st.lastDrop.get(i) * Math.min(1, P.channelWidth(flow.area[i]) / GRID.spacing);
                for (int side = 2; side <= 6; side += 4) {
                    int normal = (flow.direction[i] + side) & 7;
                    double sum = 0;
                    for (int a = -1; a <= 1; a++) {
                        int dir = (normal + a) & 7;
                        need[dir] = demand(i, dir);
                        sum += need[dir];
                    }
                    if (!(sum > 0)) continue;
                    double scale = Math.min(1, allowance / sum);
                    for (int a = -1; a <= 1; a++) {
                        int dir = (normal + a) & 7;
                        if (need[dir] <= 0) continue;
                        int j = i + GRID.offset[dir];
                        float target = up(st.z[j] - scale * need[dir]);
                        contacts++;
                        if (marks[j] == 0) {
                            marks[j] = 1;
                            queue[tail++] = j;
                            minimum[j] = target;
                        } else {
                            minimum[j] = Math.min(minimum[j], target);
                        }
                    }
                }
            }
            scarps();
            for (int k = count; k < tail; k++) {
                int i = queue[k];
                double drop = (double) st.z[i] - minimum[i];
                if (!(drop > 0)) continue;
                st.epochWriteMask.admitCollapse(i);
                st.z[i] = minimum[i];
                st.takeAlluvium(i, drop);
                st.supply.add(i, (float) drop);
                if (marks[i] == 3) spread++;
            }
        }

        private void scarps() {
            var land = st.epochWriteMask.land();
            for (int i = land.nextSetBit(0); i >= 0; i = land.nextSetBit(i + 1)) {
                if (st.z[i] >= st.z0[i] || flow.receiver[i] < 0 || NodeFlags.fixed(st.flags[i]) || st.lakeId.get(i) >= 0) continue;
                double radius = wetRadius(i);
                int dir = (flow.direction[i] + 2) & 7;
                double rise = st.epochRead.sideWallSlope * Math.max(GRID.distance[dir] - radius, st.epochRead.sideReach);
                if (!face(i, i + GRID.offset[dir], rise) && !face(i, i - GRID.offset[dir], rise)) continue;
                failures++;
                spread(i, st.z[i], radius);
            }
            boolean again = failures > 0;
            while (again) {
                again = false;
                for (int k = 0; k < tail; k++) {
                    int i = queue[k];
                    if (marks[i] != 2) continue;
                    marks[i] = 3;
                    spread(i, minimum[i], 0);
                    again = true;
                }
            }
        }

        private void spread(int i, double toe, double radius) {
            for (int dir = 0; dir < 8; dir++) {
                int j = i + GRID.offset[dir];
                Float blocked = waiting.get(j);
                if (flow.receiver[j] == i && blocked != null) settle(j, blocked);
                if (!yields(i, j) || stream(j) || flow.receiver[j] < 0 || !st.sameEpochBasin(i, flow.receiver[j])
                    || st.floorRecord.step(j) != 0) continue;
                if ((dir & 1) != 0 && (!yields(i, i + GRID.offset[dir - 1]) || !yields(i, i + GRID.offset[(dir + 1) & 7]))) continue;
                double length = GRID.distance[dir], rise = (double) raw[j] - raw[i];
                if (Math.abs(rise) > P.cliffSlope * length) continue;
                rise = Math.max(rise, st.epochRead.sideWallSlope * Math.max(0, length - radius));
                float geometric = up(Math.max(st.seaLevel, toe + rise));
                if (geometric >= (marks[j] == 0 ? st.z[j] : minimum[j])) continue;
                blocked = waiting.get(j);
                if (blocked != null && blocked <= geometric) continue;
                settle(j, geometric);
            }
        }

        private void settle(int j, float geometric) {
            int r = flow.receiver[j];
            double exit = marks[r] == 0 ? st.z[r] : minimum[r];
            float stored = Math.max(geometric, up(exit + P.epsilon));
            if (stored > geometric) waiting.put(j, geometric);
            else waiting.remove(j);
            if (!(stored < st.z[j]) || marks[j] != 0 && stored >= minimum[j]) return;
            if (marks[j] == 0) queue[tail++] = j;
            marks[j] = 2;
            minimum[j] = stored;
        }

        private double demand(int i, int dir) {
            int j = i + GRID.offset[dir];
            if (!open(i, j) || stream(j) || flow.receiver[j] < 0 || !st.sameEpochBasin(i, flow.receiver[j])
                || st.floorRecord.step(j) != 0) return 0;
            if ((dir & 1) != 0 && (!open(i, i + GRID.offset[dir - 1]) || !open(i, i + GRID.offset[(dir + 1) & 7]))) return 0;
            double length = GRID.distance[dir], nativeRise = (double) raw[j] - raw[i];
            if (Math.abs(nativeRise) > P.cliffSlope * length) return 0;
            double run = Math.max(0, length - wetRadius(i)), anchor = st.z[i], high = st.z[j];
            double stone = Math.min(P.criticalSlopeSoft, Math.min(P.criticalSlope, P.criticalSlopeHard));
            double gentlest = Math.min(StreamPowerIncision.Geology.LOOSE_SLOPE, Math.min(stone, (float) stone));
            if (high <= anchor + Math.max(nativeRise, run * gentlest)) return 0;
            rock.load(f.geology, st, j);
            double floor = Math.max(anchor + Math.max(nativeRise, rock.bankRise(st.z0[j] - anchor, run)),
                (double) st.z[flow.receiver[j]] + P.epsilon);
            return Math.max(0, high - Math.max(st.seaLevel, floor));
        }

        private double wetRadius(int i) { return flow.area[i] < P.areaChannel ? 0 : 0.5 * P.channelWidth(flow.area[i]); }

        private boolean face(int i, int j, double rise) {
            return st.active(j) && (double) st.z[j] - st.z[i] - Math.max(0, (double) st.z0[j] - st.z0[i]) > rise;
        }

        // Filled ground gives way like the bank around it unless it borders a lake.
        private boolean yields(int i, int j) {
            if (!open(i, j, HELD & ~NodeFlags.FILLED)) return false;
            if ((st.flags[j] & NodeFlags.FILLED) == 0) return true;
            if (GRID.onBorder(j)) return false;
            for (int offset : GRID.offset) if (st.lakeId.get(j + offset) >= 0) return false;
            return true;
        }

        private static float up(double value) {
            float stored = (float) value;
            return stored < value ? Math.nextUp(stored) : stored;
        }
    }
}
