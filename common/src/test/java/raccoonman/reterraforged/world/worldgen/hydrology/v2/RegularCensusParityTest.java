package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.SolveBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

class RegularCensusParityTest {
    @Test void rowRunsGiveTheCellByCellCensusAndCoast() {
        int routed = 0, refused = 0, wide = 0;
        for (int seed = 0; seed < 48; seed++) {
            String at = "seed " + seed;
            var cells = new Island(seed, false);
            RegularGrid expected;
            String refusal = null;
            try (var rows = new RowParallel(1)) {
                expected = cells.grid(rows);
            } catch (Refusal failure) {
                expected = null;
                refusal = failure.getMessage();
            }
            for (int workers : new int[] {0, 1, 16}) {
                var island = new Island(seed, true);
                try (var rows = workers == 0 ? null : new RowParallel(workers, null, SolveControl.NONE)) {
                    if (expected == null) {
                        assertEquals(refusal, assertThrows(Refusal.class, () -> island.grid(rows)).getMessage(), at);
                        continue;
                    }
                    var actual = island.grid(rows);
                    assertEquals(expected.coverage, actual.coverage, at);
                    assertEquals(expected.coastalColumns, actual.coastalColumns, at);
                    assertEquals(expected.capacity, actual.capacity, at);
                    assertEquals(expected.payload(), actual.payload(), at);
                    for (int p = 0; p < expected.cells; p++) {
                        assertEquals(expected.pins.get(p), actual.pins.get(p), at);
                        var count = island.coverage(expected.cell(p));
                        assertEquals(count.owned(), actual.census.land(p), at);
                        assertEquals(count.sea(), actual.census.water(p), at);
                        assertEquals(count.foreign(), actual.census.other(p), at);
                        assertEquals(expected.census.land(p), actual.census.land(p), at);
                        assertEquals(expected.census.water(p), actual.census.water(p), at);
                        assertEquals(expected.census.other(p), actual.census.other(p), at);
                    }
                    if (expected.coastalColumns == 0) continue;
                    var reference = ReferenceCoast.attach(expected, 0);
                    var coast = RegularCoast.attach(actual, 0, rows);
                    assertArrayEquals(reference.destinations(), coast.destinations(), at);
                    assertArrayEquals(reference.area(), coast.area(), at);
                    for (int k = 0; k < reference.weight().length; k++) {
                        assertEquals(Double.doubleToRawLongBits(reference.weight()[k]), Double.doubleToRawLongBits(coast.weight()[k]), at);
                    }
                    if (reference.destinations().length > 0) routed++;
                }
            }
            if (expected == null) refused++;
            else if (cells.spacing > 31) wide++;
        }
        assertTrue(routed > 20 && refused > 0 && wide > 0, routed + " routed, " + refused + " refused, " + wide + " wide");
    }

    @Test void workersAgreeOnTheRoutedFlowAndItsDigest() {
        int saddles = 0, coasts = 0, crossings = 0;
        for (int seed = 1; seed < 12; seed++) {
            // The last islands are large enough for several strips of rows.
            var island = new Island(seed, true, seed < 9 ? 1 : 8);
            for (int epoch : new int[] {0, 30}) {
                String reference = null, at = "seed " + seed + ", epoch " + epoch;
                for (int workers : new int[] {1, 16}) {
                    try (var rows = new RowParallel(workers, null, SolveControl.NONE)) {
                        var engine = new RegularDrainage(island.input, 0, island.state,
                            new EpochDrainage(island.state, new FlowRouting(island.state.lattice)), island.state.z0, rows, SolveControl.NONE);
                        var flow = (RegularFlow) engine.solveBase(new EpochKey("island", 30, epoch), rows, 0);
                        String merged = new RegularFlowDigest(flow, rows, SolveControl.NONE, 3, Long.MAX_VALUE).digest();
                        String inPlace = new RegularFlowDigest(flow, rows, SolveControl.NONE, 1, 0).digest();
                        String digest = flow.fingerprint(SolveControl.NONE);
                        assertEquals(digest, merged, at);
                        assertEquals(digest, inPlace, at);
                        assertEquals(digest, engine.baseFingerprint(flow, rows, SolveControl.NONE), at);
                        saddles += flow.saddleCount();
                        if (reference == null) crossings += crossings(flow, island.input.channelArea(), at);
                        if (flow.strips.length > 2 && island.grid(rows).coastalColumns > 0) coasts++;
                        if (reference == null) reference = digest;
                        assertEquals(reference, digest, at);
                    } catch (Refusal failure) {
                        if (reference == null) reference = failure.getMessage();
                        assertEquals(reference, failure.getMessage(), at);
                    }
                }
            }
        }
        assertTrue(saddles > 100 && coasts > 1, saddles + " saddles, " + coasts + " coasts over several strips");
        assertTrue(crossings > 1000, crossings + " crossings of channels that overflow the pool of the corridor index");
    }

    /** An index that knows its channels beforehand answers like one that fills its pool until it overflows. */
    private static int crossings(RegularFlow flow, double area, String at) {
        if (flow.channels(area) <= flow.n >>> 5) return 0;
        var direct = new EpochPlanformCorridor.Index(flow, area, SolveControl.NONE, null);
        // The flow keeps no list for this threshold.
        assertEquals(0, flow.channels(Math.nextDown(area)));
        var pooled = new EpochPlanformCorridor.Index(flow, Math.nextDown(area), SolveControl.NONE, null);
        var random = new Random(flow.n);
        int crossings = 0;
        for (int i = 0; i < flow.n; i++) {
            double x = flow.x(i) + 40 * random.nextDouble() - 20, z = flow.z(i) + 40 * random.nextDouble() - 20;
            var segment = new EpochPlanformCorridor.Segment(x, z, x + 60 * random.nextDouble() - 30, z + 60 * random.nextDouble() - 30,
                Round6Contracts.NO_KEY, Round6Contracts.NO_KEY);
            boolean crosses = pooled.intersects(i, segment);
            assertEquals(crosses, direct.intersects(i, segment), at);
            if (crosses) crossings++;
        }
        return crossings;
    }

    /** The whole path from the census to the digest through the batches of a real solve, which pause and get more and fewer workers. */
    @Test void pausesAndAChangingAllowanceLeaveTheRoutedFlowAlone() {
        int pauses = 0, routed = 0;
        for (int seed = 1; seed < 9; seed++) {
            String reference = null;
            for (boolean solve : new boolean[] {false, true}) {
                var island = new Island(seed, true);
                var restless = new Restless();
                String outcome;
                SolveControl control = solve ? restless : SolveControl.NONE;
                try (var rows = new RowParallel(solve ? 16 : 1, solve ? SolveBatches.of(restless) : null, control)) {
                    var engine = new RegularDrainage(island.input, 0, island.state,
                        new EpochDrainage(island.state, new FlowRouting(island.state.lattice)), island.state.z0, rows, control);
                    var flow = (RegularFlow) engine.solveBase(new EpochKey("island", 30, 0), rows, 0);
                    outcome = new RegularFlowDigest(flow, rows, control, 3, Long.MAX_VALUE).digest();
                    assertEquals(outcome, new RegularFlowDigest(flow, rows, control, 1, 0).digest(), "seed " + seed);
                    routed++;
                } catch (Refusal failure) {
                    outcome = failure.getMessage();
                }
                if (reference == null) reference = outcome;
                assertEquals(reference, outcome, "seed " + seed);
                pauses += restless.pauses;
            }
        }
        assertTrue(pauses > 20 && routed > 8, pauses + " pauses, " + routed + " routed");
    }

    /** Another allowance at every probe and now and then a pause, which ends when the coordinator waits for it. */
    static final class Restless implements LiveSolveControl {
        private final AtomicInteger probes = new AtomicInteger();
        private final Thread coordinator = Thread.currentThread();
        private volatile boolean paused;
        int pauses;

        @Override public int checkpoint(boolean await) {
            if (await) {
                assertEquals(coordinator, Thread.currentThread(), "only the coordinator waits");
                if (paused) pauses++;
                paused = false;
                return 1;
            }
            int probe = probes.incrementAndGet();
            if (probe % 61 == 0) paused = true;
            return paused ? 0 : 1 + probe % 5;
        }

        @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
        @Override public boolean cancelled() { return false; }
        @Override public void progress(String stage, double fraction) {}
    }

    @Test void supportsDeriveTheirAnchorHeightAndRunoff() {
        int[] shapes = new int[3];
        int moved = 0, coarseOutlets = 0, refused = 0;
        // The last islands are large enough to hold supports of four by four cells inside.
        for (int seed = 0; seed < 30; seed++) {
            int scale = seed < 24 ? 1 : 3;
            String[] reference = new String[7];
            String refusal = "";
            for (int workers : new int[] {1, 16}) {
                var island = new Island(seed, true, scale);
                String outcome = "";
                try (var rows = new RowParallel(workers, null, SolveControl.NONE)) {
                    var topology = new EpochDrainage(island.state, new FlowRouting(island.state.lattice));
                    var engine = new RegularDrainage(island.input, 0, island.state, topology, island.state.z0, rows, SolveControl.NONE);
                    var grid = island.grid(rows);
                    // The coarse epoch after a fine one needs the roots that the fine one has released.
                    int step = 0;
                    for (int epoch : new int[] {0, 15, 30, 5, 20, 21, 9}) {
                        String at = "seed " + seed + ", workers " + workers + ", epoch " + epoch;
                        var key = new EpochKey("island", 30, epoch);
                        var flow = (RegularFlow) (step < 3 ? engine.solveBase(key, rows, 0) : engine.solve(key, null, rows, 0));
                        for (int i = 0; i < flow.n; i++) {
                            boolean owned = checkSupport(flow, i, island.state, grid, at);
                            int span = flow.mesh.span(i);
                            shapes[span >> 1]++;
                            if (span > 1 && flow.mesh.anchor(i) != grid.controlAt(flow.mesh.origin[i])) moved++;
                            if (span > 1 && !owned) coarseOutlets++;
                        }
                        String digest = flow.fingerprint(SolveControl.NONE);
                        if (reference[step] == null) reference[step] = digest;
                        assertEquals(reference[step++], digest, at);
                    }
                } catch (Refusal failure) {
                    outcome = failure.getMessage();
                    refused++;
                }
                if (workers == 1) refusal = outcome;
                assertEquals(refusal, outcome, "seed " + seed);
            }
        }
        assertTrue(shapes[0] > 1000 && shapes[1] > 100 && shapes[2] > 100 && moved > 100 && coarseOutlets > 0, java.util.Arrays.toString(shapes)
            + ", " + moved + " moved, " + coarseOutlets + " coarse outlets, " + refused + " refused");
    }

    /** The columns that a layout used to store for each support, from their definition. */
    private static boolean checkSupport(RegularFlow flow, int i, ErosionState state, RegularGrid grid, String at) {
        var mesh = flow.mesh;
        int span = mesh.span(i), x = mesh.origin[i] % mesh.width, z = mesh.origin[i] / mesh.width, pitch = state.lattice.width;
        int anchor = -1, pin = -1, active = 0;
        double sum = 0;
        for (int row = z; row < Math.min(mesh.depth, z + span); row++) {
            for (int col = x; col < Math.min(mesh.width, x + span); col++) {
                int p = row * mesh.width + col, node = row * pitch + col;
                assertEquals(i, mesh.owners[p], at);
                if (grid.pins.get(p)) {
                    assertEquals(-1, pin, at);
                    pin = node;
                }
                if (!state.active(node)) continue;
                active++;
                sum += state.runoff[node];
                if (anchor < 0 || state.z0[node] < state.z0[anchor]) anchor = node;
            }
        }
        boolean owned = active > 0;
        if (!owned) anchor = pin;
        assertEquals(anchor, mesh.anchor(i), at);
        var site = flow.leaf(i).site();
        assertEquals(owned, flow.owned(i), at);
        assertEquals(state.terminal(anchor), flow.terminal(i), at);
        assertEquals(owned ? Round6Contracts.NO_KEY : anchor, site.outletId(), at);
        assertEquals(new Sample(state.z0[anchor], owned ? sum / (span * span) : 0), site.base(), at);
        assertEquals(grid.ox + anchor % pitch * grid.s, site.x(), at);
        assertEquals(grid.oz + anchor / pitch * grid.s, site.z(), at);
        return owned;
    }

    /** Native columns from a smooth random field, so supports hold several pieces, holes and clipped edges. */
    private static class Island implements AdaptiveDrainage.Source, AdaptiveDrainage.AllocationAdmission {
        final int spacing, width, height;
        final Bounds frame;
        final Kind[] kinds;
        final ErosionState state;
        final AdaptiveEpochInput input;

        Island(int seed, boolean runs) { this(seed, runs, 1); }

        /** A larger scale draws the same kind of island with more cells. */
        Island(int seed, boolean runs, int scale) {
            var random = new Random(seed);
            spacing = seed % 12 == 5 ? 33 : seed % 3 == 0 ? 8 : 12;
            width = scale * (19 + seed % 4);
            height = scale * (17 + seed % 9);
            int x0 = -37 + seed, z0 = 5 - 3 * seed;
            frame = new Bounds(x0, z0, x0 + width * spacing - seed % spacing, z0 + height * spacing - (seed / 2) % spacing);
            int across = frame.x1() - x0, down = frame.z1() - z0;
            kinds = new Kind[across * down];
            var waves = new double[14][4];
            // Radians a column. Waves far shorter than a cell leave specks of land without an outlet beside them.
            double steepest = Math.min(0.25, 3.0 / spacing) / scale;
            for (var wave : waves) {
                wave[0] = (2 * random.nextDouble() - 1) * steepest;
                wave[1] = (2 * random.nextDouble() - 1) * steepest;
                wave[2] = random.nextDouble() * 7;
                wave[3] = random.nextDouble();
            }
            double cut = seed % 5 * 0.3;
            for (int k = 0; k < kinds.length; k++) {
                int x = k % across, z = k / across;
                double value = 2.5 - 9.0 * Math.max(Math.abs(x - across / 2.0) / across, Math.abs(z - down / 2.0) / down);
                for (var wave : waves) value += wave[3] * Math.sin(wave[0] * x + wave[1] * z + wave[2]);
                kinds[k] = value > cut ? Kind.OWNED : seed % 4 == 0 && z > down * 0.7 ? Kind.FOREIGN
                    : seed % 6 == 1 && x < across / 5 ? Kind.GUARD : Kind.SEA;
            }
            var lattice = new Lattice(width + 1 + seed % 2, height + 1, spacing);
            var land = new byte[lattice.size];
            var ground = new float[lattice.size];
            var rain = new float[lattice.size];
            for (int i = 0; i < lattice.size; i++) {
                int col = i % lattice.width, row = i / lattice.width;
                rain[i] = 0.5f + random.nextInt(9) / 8f;
                ground[i] = 1 + random.nextInt(60);
                if (col < width && row < height && kinds[row * spacing * across + col * spacing] == Kind.OWNED) land[i] = 1;
            }
            state = new ErosionState(lattice, ground, land, rain, rain, 0);
            var nodes = new byte[lattice.size];
            state.bandBase = new boolean[lattice.size];
            // Coastal land needs an outlet beside it: many walls leave some piece without one, and the island is refused. The
            // largest islands have so many pieces that a few walls are enough.
            int nodesPerWall = scale > 3 ? Integer.MAX_VALUE : seed % 5 == 4 ? 6 : 200;
            for (int i = 0; i < lattice.size; i++) {
                int col = i % lattice.width, row = i / lattice.width;
                var kind = col < width && row < height ? kinds[row * spacing * across + col * spacing] : null;
                nodes[i] = switch (kind) {
                    case null -> HydrologyInput.OUTSIDE;
                    // A guard column is land of the frozen band.
                    case OWNED, GUARD -> HydrologyInput.LAND;
                    case SEA -> HydrologyInput.OCEAN;
                    case FOREIGN -> HydrologyInput.FOREIGN_LAND;
                };
                if (state.active(i) && seed % 3 == 1 && random.nextInt(30) == 0) state.makeFixedOutlet(i, ground[i]);
                if (state.active(i)) continue;
                state.bandBase[i] = kind != null && kind != Kind.SEA;
                if (random.nextInt(nodesPerWall) == 0) state.makeWall(i);
            }
            state.configureEpoch(new HydrologyInput(x0, z0, spacing, lattice.width, lattice.height, 0, ground, nodes, new byte[lattice.size],
                rain, rain, null, null, null, SolveControl.NONE), nodes);
            var domain = new AdaptiveDrainage.Domain(frame, new AdaptiveDrainage.Profile(128, 32, 4),
                runs ? new Runs(this) : this, 1 << 20, this);
            input = new AdaptiveEpochInput("island", domain, (s, f) -> leaf -> leaf.site().base(), null, 16);
        }

        RegularGrid grid(RowParallel rows) {
            return new RegularGrid(state, new EpochDrainage(state, new FlowRouting(state.lattice)), input, SolveControl.NONE,
                state.z0, 0, rows);
        }

        Kind kind(int x, int z) { return kinds[(z - frame.z0()) * (frame.x1() - frame.x0()) + x - frame.x0()]; }

        @Override public Coverage coverage(Bounds box) {
            long[] counts = new long[4];
            for (int z = box.z0(); z < box.z1(); z++) for (int x = box.x0(); x < box.x1(); x++) counts[kind(x, z).ordinal()]++;
            return new Coverage(counts[Kind.OWNED.ordinal()], counts[Kind.SEA.ordinal()], counts[Kind.FOREIGN.ordinal()],
                counts[Kind.GUARD.ordinal()]);
        }

        @Override public Site exactSample(int x, int z) {
            var kind = kind(x, z);
            if (kind == Kind.OWNED) return new Site(x, z, new Sample(3, (x * 31 + z & 15) / 8f), kind, Terminal.NONE, Round6Contracts.NO_KEY);
            int slot = (z - frame.z0()) / spacing * state.lattice.width + (x - frame.x0()) / spacing;
            var terminal = state.terminal(slot);
            // A control of another kind is no outlet for this column.
            boolean outlet = terminal == switch (kind) {
                case SEA -> Terminal.SEA;
                case FOREIGN -> Terminal.FOREIGN_FIXED;
                default -> Terminal.AUTHORIZED_PARTITION;
            };
            return new Site(x, z, new Sample(0, 0), kind, outlet ? terminal : Terminal.NONE, outlet ? slot : Round6Contracts.NO_KEY);
        }

        @Override public AdaptiveDrainage.Crossing crossing(AdaptiveDrainage.Leaf from, AdaptiveDrainage.Leaf to) {
            throw new AssertionError("regular routing requested a native pass");
        }

        @Override public void request(long total, long resident, long material, AdaptiveDrainage.Allocation phase) {
            assertTrue(total >= resident);
        }
    }

    private record Runs(Island island) implements AdaptiveDrainage.Source, AdaptiveSamplingRows {
        @Override public Coverage coverage(Bounds box) {
            assertEquals(island.frame, box, "the census asks for the whole frame only");
            return island.coverage(box);
        }

        @Override public Site exactSample(int x, int z) { return island.exactSample(x, z); }
        @Override public AdaptiveDrainage.Crossing crossing(AdaptiveDrainage.Leaf from, AdaptiveDrainage.Leaf to) { return island.crossing(from, to); }
        @Override public RowParallel samplingRows() { throw new AssertionError("the solve owns the workers"); }

        @Override public void samplingRuns(Bounds box, RunVisitor visitor) {
            for (int z = box.z0(); z < box.z1(); z++) {
                for (int x = box.x0(); x < box.x1(); ) {
                    int end = x + 1;
                    while (end < box.x1() && island.kind(end, z) == island.kind(x, z)) end++;
                    visitor.accept(z, x, end, island.kind(x, z));
                    x = end;
                }
            }
        }
    }
}
