package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

@NativeEvolutionFixture
class AdaptiveBootstrapProgressTest {
    @Test
    void advancesInsideSamplingContactsPackedReadsAndBothOpeningSolves() {
        var run = new Strip();
        var result = run.solve();
        assertEquals(15, result.stepReport.size());
        assertEquals(16, run.erosionEvents);
        assertTrue(run.samplingEvents > 1);
        assertTrue(run.contactEvents > 1);
        assertTrue(run.indexEvents > 1);
        assertTrue(run.baseFloodEvents > 1);
        assertTrue(run.passEvents > 1);
        assertTrue(run.conditioningEvents <= 101);
    }

    @Test
    void batchedSamplingAndPassesReportBeforeOpeningFlowIsApplied() {
        try (var rows = new RowParallel(2)) {
            assertBatchProgress(new BatchStrip(rows));
            var stable = new StableStrip(rows);
            assertBatchProgress(stable);
            assertEquals(Strip.EDGES, stable.classifiedPasses);
        }
    }

    private static void assertBatchProgress(BatchStrip run) {
        assertThrows(CancellationException.class, run::solve);
        assertEquals(Strip.LEAVES, run.roots.get());
        assertTrue(run.samplingEvents > 1);
        assertEquals(Strip.EDGES, run.batchedPasses);
        assertTrue(run.passEvents > 1);
        assertTrue(run.baseFloodEvents > 1);
        assertTrue(run.openingFloodEvents > 1);
        assertEquals(0.98, run.conditioning);
        assertEquals(0, run.erosionEvents);
    }

    @Test
    void reusedBaseStillWaitsForOpeningFlow() {
        var run = new Strip();
        run.cached = true;
        assertEquals("cached", run.solve().adaptiveBaseFingerprint);
        assertEquals(16, run.erosionEvents);
        assertTrue(run.passEvents > 1);
    }

    @Test
    void cancellationDuringContactsNeverPublishesCompletion() {
        var run = new Strip();
        run.cancelDuringContacts = true;
        assertThrows(CancellationException.class, run::solve);
        assertTrue(run.contacts > 0 && run.contacts < Strip.EDGES);
        assertTrue(run.conditioning < 1);
        assertEquals(0, run.erosionEvents);
    }

    /** A column of single-root supports draining north. Both directions exist except out of the sea. */
    private static class Strip implements AdaptiveDrainage.Source, AdaptiveDrainage.Surface,
            AdaptiveDrainage.MaterialAdmission, SolveControl, ErosionSolver.BaseFlowReuse {
        static final int LEAVES = 8192, EDGES = 2 * LEAVES - 3;
        final Thread coordinator = Thread.currentThread();
        final AdaptiveIncidenceIndexTest.PackedStore packed = new AdaptiveIncidenceIndexTest.PackedStore(EDGES);
        boolean cached, cancelDuringContacts;
        int sampled, contacts, passes, handbacks;
        int samplingEvents, contactEvents, indexEvents, baseFloodEvents, openingFloodEvents;
        int passEvents, conditioningEvents, erosionEvents;
        double conditioning = -1;

        ErosionSolver.Result solve() {
            var domain = new AdaptiveDrainage.Domain(new Bounds(0, 0, 1, 128 * LEAVES),
                new AdaptiveDrainage.Profile(128, 32, 4), this, LEAVES, this);
            var adaptive = new AdaptiveEpochInput("strip", domain, (state, topology) -> this, null, 16);
            var lattice = new Lattice(9, 9, 8);
            float[] ground = new float[lattice.size], driver = new float[lattice.size];
            byte[] land = new byte[lattice.size];
            Arrays.fill(driver, 1f);
            land[40] = 1;
            ground[40] = 1;
            var state = new ErosionState(lattice, ground, land, driver, driver, 0);
            var parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15")
                .set("strength", "0").set("diffusion", "0").set("threads", "2")
                .set("sediment", "false").set("alluviumMax", "0").build();
            return ErosionSolver.run(state, parameters, null, this, null, false, 0, adaptive, null, false);
        }

        @Override public void progress(String stage, double fraction) {
            assertSame(coordinator, Thread.currentThread());
            if (stage.equals("erosion")) {
                assertEquals(1.0, conditioning);
                assertEquals(erosionEvents++ / 15.0, fraction);
                return;
            }
            assertEquals("conditioning", stage);
            assertEquals(0, erosionEvents);
            if (conditioningEvents++ == 0) assertEquals(0.0, fraction);
            assertTrue(fraction > conditioning && fraction <= 1.0);
            conditioning = fraction;
            if (sampled > 0 && sampled < LEAVES) samplingEvents++;
            if (contacts > 0 && contacts < EDGES) contactEvents++;
            if (packed.reads > 0 && handbacks == 0) indexEvents++;
            if (fraction > 0.65 && fraction < 0.72) baseFloodEvents++;
            if (fraction > 0.87 && fraction < 0.92) openingFloodEvents++;
            if (passes > 0 && passes < EDGES) passEvents++;
            if (fraction == 1.0) {
                assertEquals(cached ? 2 : 3, handbacks); // geometry, optional BaseFlow, opening flow
                assertEquals(EDGES, passes);
            }
        }

        @Override public boolean cancelled() { return cancelDuringContacts && contactEvents != 0; }
        @Override public String fingerprint(AdaptiveDrainage.Source source, Supplier<String> solve) {
            return cached ? "cached" : solve.get();
        }
        @Override public void admit(long graph, long resident, long material, boolean resume) {
            if (resume) handbacks++;
        }
        @Override public AdaptiveArcStorage arcStorage(int leaves, int pageSize) { return packed; }
        @Override public Coverage coverage(Bounds box) {
            long sea = Math.max(0, Math.min(128, box.z1()) - box.z0());
            return new Coverage(box.area() - sea, sea, 0, 0);
        }
        @Override public Site exactSample(int x, int z) {
            sampled++;
            if (z < 128) return new Site(x, z, new Sample(0, 0), Kind.SEA, Terminal.SEA, 0);
            return new Site(x, z, new Sample(z / 128, 1), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
        }
        @Override public Crossing crossing(Leaf from, Leaf to) {
            contacts++;
            int direction = Integer.compare(to.bounds().z0(), from.bounds().z0());
            int z = direction > 0 ? from.bounds().z1() - 1 : from.bounds().z0();
            return new Crossing(0, z, 0, z + direction, 0, false);
        }
        @Override public Crossing crossing(Leaf from, Leaf to, Crossing base) {
            passes++;
            return base;
        }
        @Override public Sample sample(Leaf leaf) { return leaf.site().base(); }
    }

    private static class BatchStrip extends Strip implements AdaptiveSamplingRows, AdaptiveSurfaceBatch {
        final RowParallel rows;
        final AtomicInteger roots = new AtomicInteger();
        int batchedPasses;

        BatchStrip(RowParallel rows) { this.rows = rows; }

        // With no packed route cache, both floods must traverse the strip even though the heights match.
        @Override public AdaptiveArcStorage arcStorage(int leaves, int pageSize) { return null; }
        // The third handback returns the opening graph. Its first material projection check must still see 98%.
        @Override public boolean cancelled() { return handbacks == 3; }
        @Override public RowParallel samplingRows() { return rows; }
        @Override public void samplingRuns(Bounds root, RunVisitor visitor) {
            for (int z = root.z0(); z < root.z1(); z++) {
                visitor.accept(z, root.x0(), root.x1(), z < 128 ? Kind.SEA : Kind.OWNED);
            }
            roots.incrementAndGet();
        }
        @Override public boolean supportsBatches() { return true; }
        @Override public long batchBytes(int count) { return 4096L * count; }
        @Override public void crossings(RowParallel rows, Leaf[] from, Leaf[] to, Crossing[] base, Crossing[] result,
                                        RuntimeException[] errors, int count) {
            System.arraycopy(base, 0, result, 0, count);
            batchedPasses += count;
            passes += count;
        }
        @Override public void samples(RowParallel rows, Leaf[] leaves, Sample[] result, RuntimeException[] errors, int count) {
            for (int i = 0; i < count; i++) result[i] = sample(leaves[i]);
        }
    }

    private static final class StableStrip extends BatchStrip implements AdaptiveSurfaceBatch.Stable {
        int classifiedPasses;

        StableStrip(RowParallel rows) { super(rows); }

        @Override public boolean changes(Bounds support) { return true; }
        @Override public float baselineElevation(float height) { return height; }
        @Override public Crossing classifiedCrossing(Leaf a, Leaf b, Crossing base, int mask) { return crossing(a, b, base); }
        @Override public Sample classifiedSample(Leaf leaf, int mask) { return sample(leaf); }
        @Override public void classifiedCrossings(RowParallel rows, Leaf[] from, Leaf[] to, Crossing[] base, Crossing[] result,
                                                  RuntimeException[] errors, int count, byte[] masks) {
            classifiedPasses += count;
            crossings(rows, from, to, base, result, errors, count);
        }
        @Override public void classifiedSamples(RowParallel rows, Leaf[] leaves, Sample[] result, RuntimeException[] errors,
                                                int count, byte[] masks) {
            samples(rows, leaves, result, errors, count);
        }
    }
}
