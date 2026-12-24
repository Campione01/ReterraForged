package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongPredicate;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

import static org.junit.jupiter.api.Assertions.*;

/** The epoch steps that no longer run on the coordinator alone, each against its serial path. */
class SerialStepParityTest {
    private static final int SIDE = 256, SPACING = 4;
    private static final double CHANNEL = 30_000;
    private static final int[] WORKERS = {1, 16};

    /** Counts its exact samples. Ponds of one column lie where diagonal links cross between supports. */
    private static final class World implements AdaptiveDrainage.Source {
        final boolean refuses;
        int samples;

        World(boolean refuses) { this.refuses = refuses; }

        private static boolean pond(int x, int z) { return x % 32 == 30 && z % 8 == 2; }

        // Numbers below end that leave this rest.
        private static long hits(int end, int step, int rest) { return Math.floorDiv(end - 1 - rest, step) + 1; }

        @Override public Coverage coverage(Bounds box) {
            int far = SPACING * (SIDE - 1);
            int x0 = Math.max(SPACING, box.x0()), x1 = Math.max(x0, Math.min(far, box.x1()));
            int z0 = Math.max(SPACING, box.z0()), z1 = Math.max(z0, Math.min(far, box.z1()));
            long inside = (long) (x1 - x0) * (z1 - z0);
            long ponds = (hits(x1, 32, 30) - hits(x0, 32, 30)) * (hits(z1, 8, 2) - hits(z0, 8, 2));
            return new Coverage(inside - ponds, ponds, 0, box.area() - inside);
        }

        @Override public Site exactSample(int x, int z) {
            samples++;
            if (pond(x, z) && refuses) throw new IllegalStateException("refused " + x + "," + z);
            return new Site(x, z, new Sample(1, 1), pond(x, z) ? Kind.SEA : Kind.OWNED, Terminal.NONE, -1);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) { throw new AssertionError(); }
    }

    /** The world with its rows and probes. A column in thirty-two is left to the exact sample, and so are ponds that refuse. */
    private record Probed(World world, AtomicInteger settled) implements AdaptiveDrainage.Source, AdaptiveSamplingRows, CoverageProbes {
        @Override public Coverage coverage(Bounds box) { return world.coverage(box); }
        @Override public Site exactSample(int x, int z) { return world.exactSample(x, z); }
        @Override public Crossing crossing(Leaf from, Leaf to) { return world.crossing(from, to); }
        @Override public RowParallel samplingRows() { throw new AssertionError("the solve owns the workers"); }

        @Override public void samplingRuns(Bounds box, RunVisitor visitor) {
            for (int z = box.z0(); z < box.z1(); z++) for (int x = box.x0(); x < box.x1(); x++) visitor.accept(z, x, x + 1, kind(x, z));
        }

        private static Kind kind(int x, int z) {
            int far = SPACING * (SIDE - 1);
            return x < SPACING || z < SPACING || x >= far || z >= far ? Kind.GUARD : World.pond(x, z) ? Kind.SEA : Kind.OWNED;
        }

        @Override public long probeBytes() { return 0; }
        @Override public int workers() { return 16; }
        @Override public void published(int leaves) { throw new AssertionError(); }

        @Override public Probe open() {
            return (x, z, kind) -> {
                assertEquals(kind(x, z), kind);
                boolean plain = kind == Kind.OWNED ? x % 32 != 5 : kind == Kind.SEA && !world.refuses && z % 16 == 2;
                if (plain) settled.incrementAndGet();
                return plain;
            };
        }
    }

    /** The same answers under another identity, for which no link is remembered. */
    private record Other(World world) implements AdaptiveDrainage.Source {
        @Override public Coverage coverage(Bounds box) { return world.coverage(box); }
        @Override public Site exactSample(int x, int z) { return world.exactSample(x, z); }
        @Override public Crossing crossing(Leaf from, Leaf to) { return world.crossing(from, to); }
    }

    private static final class Island {
        final ErosionState state;
        final FlowRouting flow;
        final EpochDrainage topology;
        final World world;
        final AdaptiveDrainage.Source source;
        final AdaptiveEpochInput input;
        final RegularDrainage engine;
        RegularFlow regular;

        Island(int seed, boolean refuses, RowParallel rows) { this(seed, refuses, null, rows); }

        /** Counts the columns that workers settle, null leaves the world without rows and probes. */
        Island(int seed, boolean refuses, AtomicInteger settled, RowParallel rows) {
            var lattice = new Lattice(SIDE, SIDE, SPACING);
            var random = new Random(seed);
            byte[] land = new byte[lattice.size];
            float[] height = new float[lattice.size], rain = new float[lattice.size];
            for (int i = 0; i < lattice.size; i++) {
                rain[i] = 1 + random.nextFloat();
                if (lattice.onBorder(i)) continue;
                int x = i % SIDE, z = i / SIDE;
                land[i] = 1;
                double h = 40 + 0.05 * Math.min(x, z) + 6 * Math.sin(x / 41.0 + seed) * Math.cos(z / 57.0) + 2 * random.nextDouble();
                // Steps leave flats, noise leaves pits.
                height[i] = Math.round(2 * h) / 2f;
            }
            state = new ErosionState(lattice, height, land, rain, rain, -64);
            for (int i = 0; i < lattice.size; i++) {
                if (lattice.onBorder(i) && (i % SIDE + i / SIDE) % 131 > 2) state.makeWall(i);
            }
            state.regularEvolution = true;
            state.joinWetFringe = true;
            state.supply = new SparseColumn(lattice.size, 0f);
            state.alluvium = new float[lattice.size];
            state.deposited = new SparseColumn(lattice.size, 0f);
            for (int i = 0; i < lattice.size; i++) if (state.active(i)) state.alluvium[i] = 1 + i % 3;
            flow = new FlowRouting(lattice);
            flow.exitScratch = new int[lattice.size];
            topology = new EpochDrainage(state, flow);
            world = new World(refuses);
            var probed = settled == null ? null : new Probed(world, settled);
            source = probed == null ? world : probed;
            var domain = new AdaptiveDrainage.Domain(new Bounds(0, 0, SIDE * SPACING, SIDE * SPACING),
                new AdaptiveDrainage.Profile(128, 32, 4), source, 2 * lattice.size);
            input = new AdaptiveEpochInput("serial", domain, (st, topology) -> leaf -> leaf.site().base(), null, CHANNEL)
                .withCoverage(probed);
            engine = new RegularDrainage(input, 0, state, topology, height, rows, SolveControl.NONE);
        }

        void epoch(int number, boolean remember, RowParallel rows) {
            var key = new EpochKey("serial", 30, number);
            topology.rebuild(key, rows, SolveControl.NONE, new StageTimer(), 1);
            regular = (RegularFlow) engine.solve(key, input.surface().bind(state, topology), rows, 0);
            topology.applyAdaptive(regular, remember ? source : new Other(world), rows, SolveControl.NONE, new StageTimer());
        }

        List<Object> material() {
            int[] stack = Arrays.copyOf(flow.stack, flow.stackSize);
            var ports = flow.materialPorts;
            return List.of(ports.changed(), ports.fallback(), ports.transfers().stream().map(Object::toString).toList(),
                topology.changedReceivers(), text(stack), text(flow.receiver), Arrays.toString(flow.area),
                Arrays.stream(stack).mapToLong(topology::basinKey).boxed().toList());
        }

        private static String text(int[] values) { return Arrays.toString(values); }
    }

    @Test void rememberedLinksProjectTheSamePortsAndRefuseAtTheSameColumn() {
        for (boolean refuses : new boolean[]{false, true}) {
            for (int workers : WORKERS) {
                try (var rows = new RowParallel(workers)) {
                    String at = "refuses " + refuses + " workers " + workers;
                    Island old = new Island(3, refuses, rows), now = new Island(3, refuses, rows);
                    for (int epoch = 1; epoch <= 4; epoch++) {
                        old.world.samples = now.world.samples = 0;
                        // The third epoch meets other terrain, the fourth the same once more.
                        if (epoch == 3) for (var island : List.of(old, now)) {
                            for (int i = 0; i < SIDE * SIDE; i += 5) if (island.state.active(i)) island.state.z[i] += 0.5f;
                        }
                        int number = epoch;
                        if (refuses) {
                            var expected = assertThrows(IllegalStateException.class, () -> old.epoch(number, false, rows));
                            var actual = assertThrows(IllegalStateException.class, () -> now.epoch(number, true, rows));
                            assertTrue(expected.getMessage().startsWith("refused "), at);
                            assertEquals(expected.getMessage(), actual.getMessage(), at);
                        } else {
                            old.epoch(epoch, false, rows);
                            now.epoch(epoch, true, rows);
                            assertTrue(old.flow.materialPorts.changed() > 0, at);
                            assertEquals(old.material(), now.material(), at + " epoch " + epoch);
                        }
                        assertTrue(old.world.samples > 0, at);
                        assertTrue(now.world.samples <= old.world.samples, at);
                        if (epoch % 2 == 0 && !refuses) assertTrue(2 * now.world.samples < old.world.samples,
                            at + " epoch " + epoch + " sampled " + now.world.samples + " of " + old.world.samples);
                    }
                }
            }
        }
    }

    @Test void portsThatWorkersSettleAreThoseOfTheExactSource() {
        for (boolean refuses : new boolean[]{false, true}) {
            for (int workers : WORKERS) {
                try (var rows = new RowParallel(workers)) {
                    String at = "refuses " + refuses + " workers " + workers;
                    var settled = new AtomicInteger();
                    Island old = new Island(3, refuses, rows), now = new Island(3, refuses, settled, rows);
                    for (int epoch = 1; epoch <= 2; epoch++) {
                        old.world.samples = now.world.samples = 0;
                        settled.set(0);
                        int number = epoch;
                        if (refuses) {
                            var expected = assertThrows(IllegalStateException.class, () -> old.epoch(number, false, rows));
                            var actual = assertThrows(IllegalStateException.class, () -> now.epoch(number, true, rows));
                            assertEquals(expected.getMessage(), actual.getMessage(), at);
                        } else {
                            old.epoch(epoch, false, rows);
                            now.epoch(epoch, true, rows);
                            assertEquals(old.material(), now.material(), at + " epoch " + epoch);
                        }
                        at += " epoch " + epoch + " settled " + settled + ", sampled " + now.world.samples + " of " + old.world.samples;
                        if (workers == 1) assertEquals(0, settled.get(), at);
                        else if (epoch == 1) assertTrue(settled.get() > 0 && now.world.samples > 0, at);
                        if (workers > 1 && !refuses) assertTrue(2 * now.world.samples < old.world.samples, at);
                    }
                }
            }
        }
    }

    @Test void portLabelsAndRefundRanksAreTheSameForAnyWorkerCount() {
        List<Object> expected = null;
        for (int workers : WORKERS) {
            try (var rows = new RowParallel(workers)) {
                var island = new Island(5, false, rows);
                island.epoch(1, true, rows);
                assertTrue(island.flow.materialPorts.changed() > 0 && island.flow.chunkCount > 1);
                if (expected == null) expected = island.material();
                else assertEquals(expected, island.material());
                int[] stack = island.flow.stack;
                assertTrue(LakeEvolution.bands(island.flow.stackSize) > 1);
                var serial = island.topology.refundRanks();
                for (int q = 0; q < island.flow.stackSize; q++) assertEquals(q, serial.applyAsInt(stack[q]));
                // Another epoch overwrites the ranks, so the parallel pass has to write each of them.
                island.epoch(2, true, rows);
                var ranks = island.topology.refundRanks(rows);
                for (int q = 0; q < island.flow.stackSize; q++) assertEquals(q, ranks.applyAsInt(stack[q]));
            }
        }
    }

    @Test void dryGradesAreThoseOfTheWalkOverTheWholeStack() {
        for (int seed : new int[]{3, 5}) {
            for (int workers : WORKERS) {
                try (var rows = new RowParallel(workers)) {
                    var island = new Island(seed, false, rows);
                    island.epoch(1, true, rows);
                    var p = ErosionParameters.builder().set("epochFlow", "true").build();
                    var expected = DryRouteGrade.plan(island.state, p, island.topology, island.flow, SolveControl.NONE);
                    Arrays.fill(island.flow.exitScratch, 7);
                    var actual = DryRouteGrade.plan(island.state, p, island.topology, island.flow, SolveControl.NONE, rows);
                    assertTrue(expected.entries().size() > 10 && expected.cuts().size() > 10,
                        expected.entries().size() + " " + expected.cuts().size());
                    assertEquals(expected, actual);
                }
            }
        }
    }

    @Test void pitReportIsThatOfTheFlood() {
        for (int workers : WORKERS) {
            try (var rows = new RowParallel(workers)) {
                var island = new Island(5, false, rows);
                assertTrue(samePits(island.state, rows) > 0);
                ErosionSolver.unpit(island.state, ErosionParameters.builder().build(), rows, new boolean[SIDE * SIDE]);
                assertEquals(0, samePits(island.state, rows));
                // One closed cell and a pair that is only closed together.
                int node = 100 * SIDE + 100;
                island.state.z[node] = -10;
                assertEquals(1, samePits(island.state, rows));
                island.state.z[node + 1] = -10;
                assertEquals(2, samePits(island.state, rows));
            }
        }
    }

    private static int samePits(ErosionState state, RowParallel rows) {
        var expected = PitCheck.check(state, SolveControl.NONE);
        for (var workers : new RowParallel[]{null, rows}) {
            var actual = PitCheck.check(state, SolveControl.NONE, workers);
            assertEquals(expected.localPits, actual.localPits);
            assertEquals(expected.floodRaised, actual.floodRaised);
            assertEquals(expected.maxFloodRaise, actual.maxFloodRaise);
        }
        return expected.localPits;
    }

    @Test void channelListVisitsTheSourcesOfTheFullScan() {
        for (int workers : WORKERS) {
            try (var rows = new RowParallel(workers)) {
                var island = new Island(3, false, rows);
                island.epoch(1, true, rows);
                var flow = island.regular;
                var reaches = new HashSet<Long>();
                for (int i = 0; i < flow.nodeCount(); i += 37) reaches.add(flow.nodeKey(i));
                reaches.add(-5L);
                reaches.add(Long.MAX_VALUE);
                for (double threshold : new double[]{CHANNEL, CHANNEL / 2}) {
                    for (Set<Long> inherited : List.of(Set.<Long>of(), reaches)) {
                        List<Integer> expected = new ArrayList<>(), actual = new ArrayList<>();
                        for (int i = 0; i < flow.nodeCount(); i++) {
                            if (flow.receiver(i) >= 0 && (flow.weightedArea(i) >= threshold || inherited.contains(flow.nodeKey(i)))) {
                                expected.add(i);
                                expected.add(flow.receiver(i));
                            }
                        }
                        assertTrue(expected.size() > 40);
                        // The second visit borrows the column again.
                        for (int visit = 0; visit < 2; visit++) {
                            actual.clear();
                            flow.corridorSources(threshold, inherited, SolveControl.NONE, (from, to) -> {
                                actual.add(from);
                                actual.add(to);
                            });
                            assertEquals(expected, actual, "threshold " + threshold);
                        }
                    }
                }
                survey(island, reaches);
            }
        }
    }

    // The preparation must also ask for support in the same order, since the first refusal ends it.
    private static void survey(Island island, Set<Long> reaches) {
        var state = island.state;
        state.epochDrivers = new Round6Contracts.DriverFields() {
            @Override public float erodibility(int node) { return 1; }
            @Override public float runoff(int node) { return 1; }
            @Override public float bankResistance(int node) { return 0.1f * (node % 5); }
            @Override public float sedimentSupply(int node) { return 0; }
            @Override public Round6Contracts.ReliefHistory baseLevelHistory() { return new Round6Contracts.ReliefHistory(1, 0, false); }
            @Override public double upliftRate() { return 0; }
            @Override public double climatePulse() { return 1; }
        };
        var field = new FineCorridor.Field() {
            @Override public double ground(double x, double z) { return 0; }
            @Override public boolean legal(long basin, double ax, double az, double aw, double bx, double bz, double bw) { return true; }
            @Override public double ownedArea(int from, double first, double last) { return 1; }
        };
        var profile = new ChannelNetwork.Parameters();
        profile.areaChannel = CHANNEL;
        var asked = new ArrayList<Integer>();
        var preparation = new AdaptiveCorridorPreparation(profile, (flow, st, from, to) -> {
            asked.add(from);
            return from % 7 == 0 ? null : field;
        }, 64, SolveControl.NONE);
        for (Set<Long> inherited : List.of(Set.<Long>of(), reaches)) {
            asked.clear();
            var expected = preparation.select(island.regular, state, (LongPredicate) inherited::contains);
            var order = List.copyOf(asked);
            asked.clear();
            var actual = preparation.select(island.regular, state, inherited);
            assertTrue(expected.size() > 5, "only " + expected.size() + " candidates");
            assertEquals(order, asked);
            assertEquals(expected.stream().map(AdaptiveEpochInput.Candidate::reach).toList(),
                actual.stream().map(AdaptiveEpochInput.Candidate::reach).toList());
        }
    }

    @Test void markedKnobsAreTheKnobsOfTheSerialSearch() {
        var p = ErosionParameters.builder().set("areaFloodplain", "20000").set("alluvialSlope", "1").build();
        Object[] expected = null;
        for (int workers : WORKERS) {
            try (var rows = new RowParallel(workers)) {
                var island = new Island(5, false, rows);
                island.epoch(1, true, rows);
                var state = island.state;
                state.floorRecord = new FloorRecord(state.lattice.size, 30);
                var planation = new LateralPlanation(state.lattice, true);
                var result = new ArrayList<>();
                for (int step = 1; step <= 3; step++) {
                    var report = planation.apply(state, island.flow, p, new LateralPlanation.Report(), rows, step);
                    // Only from the second step on is the drop column long enough for the marks.
                    assertTrue(report.reached > 2048 && report.knobsFilled > 20, report.reached + " " + report.knobsFilled);
                    result.addAll(List.of(report.sources, report.reached, report.lowered, report.knobsFilled, report.loweredVolume,
                        planation.retainedOutputBytes()));
                    // New bumps for the next step.
                    for (int i = 0; i < state.z.length; i += 11) if (state.active(i)) state.z[i] += 9;
                }
                assertEquals(workers > 1, planation.markedKnobPasses > 0, "the marks need workers");
                float[] heights = new float[state.floorRecord.size()];
                int[] sources = new int[heights.length];
                for (int i = 0; i < heights.length; i++) {
                    heights[i] = state.floorRecord.height(i);
                    sources[i] = state.floorRecord.source(i);
                }
                Object[] actual = {result, state.z, state.flags, SparseColumns.plain(state.supply), state.alluvium,
                    SparseColumns.plain(state.deposited), heights, sources};
                if (expected == null) expected = actual;
                else for (int i = 0; i < expected.length; i++) assertArrayEquals(new Object[]{expected[i]}, new Object[]{actual[i]});
            }
        }
    }

    @Test void saddlePagesRankTheSameCapturesAsOneScan() throws IllegalAccessException {
        List<Object> expected = null;
        for (int workers : WORKERS) {
            var actual = captures(workers);
            if (expected == null) expected = actual;
            else assertEquals(expected, actual);
        }
    }

    // Rows of isolated strips. Each has one saddle, many have equal scores.
    private static List<Object> captures(int workers) throws IllegalAccessException {
        int width = 6 * 100 + 1, height = 2 * 90 + 1;
        var grid = new Lattice(width, height, 8);
        var random = new Random(9);
        float[] base = new float[grid.size], driver = new float[grid.size];
        byte[] land = new byte[grid.size];
        Arrays.fill(driver, 1f);
        float[] profile = {19, 20, 21, 14, 4};
        for (int row = 1; row < height; row += 2) {
            for (int strip = 0; strip < 100; strip++) {
                for (int k = 0; k < 5; k++) {
                    int node = row * width + 6 * strip + 1 + k;
                    land[node] = HydrologyInput.LAND;
                    base[node] = profile[k] + 0.25f * random.nextInt(4);
                }
            }
        }
        var parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15").set("captureBudget", "1")
            .set("captureVictimArea", "64").set("captureHeadArea", "128").set("captureReach", "8").set("streamPowerThreshold", "1").build();
        var input = new HydrologyInput(0, 0, grid.spacing, width, height, 0, base, land, land, driver, driver, parameters,
            new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE);
        var state = new ErosionState(grid, base, land, driver, driver, 0);
        state.configureEpoch(input, land);
        for (int i = 0; i < grid.size; i++) if (i / width % 2 == 0) state.makeWall(i);
        state.alluvium = new float[grid.size];
        state.deposited = new SparseColumn(grid.size, 0f);
        state.supply = new SparseColumn(grid.size, 0f);
        state.epochWriteMask = new EpochWriteMask();
        var routing = new FlowRouting(grid);
        var topology = new EpochDrainage(state, routing);
        var touched = new boolean[grid.size];
        try (var rows = new RowParallel(workers)) {
            topology.rebuild(new EpochKey("capture", 15, 0), rows, SolveControl.NONE, new StageTimer(), 1.0);
            var proposal = new EpochTransaction(state, topology, parameters, SolveControl.NONE, touched);
            var next = new EpochKey("capture", 15, 1);
            proposal.begin(next, new SedimentTransport.Report(), false);
            state.epochWriteMask.prepare(state, topology, routing, parameters, SolveControl.NONE);
            proposal.stage(Stage.FLOW);
            topology.rebuild(next, rows, SolveControl.NONE, new StageTimer(), 1.0);
            proposal.stage(Stage.CAPTURE);
            assertTrue(topology.residentSaddlePages() > 1);
            var trials = new ArrayList<Object>();
            var result = new RiverCapture(grid).applyEpoch(state, routing, topology, parameters, 1, touched, rows,
                SolveControl.NONE, new StageTimer(), () -> true, receipt -> {
                    trials.add(receipt.victim() + " " + receipt.debits());
                    return false;
                });
            var count = result.count();
            assertEquals(8, trials.size());
            assertTrue(count.feasible > 1000 && count.rejectedCut > 1000, count.feasible + " " + count.rejectedCut);
            for (var field : RiverCapture.StepCount.class.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.getName().equals("seconds")) {
                    trials.add(field.getName() + "=" + field.get(count));
                }
            }
            return trials;
        } finally {
            topology.releaseSaddles();
        }
    }
}
