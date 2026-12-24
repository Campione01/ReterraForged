package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.StringWriter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

class SeamDemandTest {
    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void failedTraceAllocationClosesWriterAndReleasesReservation() {
        var failure = new IllegalStateException("allocation rejected");
        var closeFailure = new IOException("trace close failed");
        class Owner implements DrainageJoins.ProofOwner, BlockCompositionAssembly.Lease {
            long reserved;
            int closes;

            @Override public BlockCompositionAssembly.Lease proofLease() { return this; }
            @Override public void reserveRequired(String part, long bytes) { reserved += bytes; }
            @Override public void allocated(String part, long bytes) {
                assertTrue(bytes > 0);
                assertEquals(bytes, reserved);
                throw failure;
            }

            @Override public BufferedWriter openSeamTrace() {
                return new BufferedWriter(new StringWriter()) {
                    @Override public void close() throws IOException {
                        closes++;
                        super.close();
                        throw closeFailure;
                    }
                };
            }
        }
        var owner = new Owner();
        var grid = new RegionalSpill.Grid(0, 0, 4, 1, 1);
        String bench = "bench.t2Features", metrics = "rtf.fluvial.publicationMetrics";
        String oldBench = System.getProperty(bench), oldMetrics = System.getProperty(metrics);
        try {
            System.setProperty(bench, "true");
            System.setProperty(metrics, "true");
            assertSame(failure, assertThrows(IllegalStateException.class, () -> SeamDemand.open(grid, owner)));
            assertEquals(1, owner.closes);
            assertEquals(0, owner.reserved);
            assertArrayEquals(new Throwable[]{closeFailure}, failure.getSuppressed());
        } finally {
            if (oldBench == null) System.clearProperty(bench);
            else System.setProperty(bench, oldBench);
            if (oldMetrics == null) System.clearProperty(metrics);
            else System.setProperty(metrics, oldMetrics);
        }
    }

    @Test
    void routeLoadsCountEachRawFrameOnlyWithABlockBase() {
        var grid = new RegionalSpill.Grid(0, 0, 4, 1, 1);
        var terrain = new SpillCases.Terrain(grid, 10f);
        terrain.wet(0, 4f, 5f);
        var surface = RegionalSpill.Surface.of(terrain);
        try (var pool = new RowParallel(1, null, SolveControl.NONE)) {
            for (boolean withBase : new boolean[]{true, false}) {
                var metrics = new SeamMetrics();
                TerraceDrainage.HeightSource base = withBase ? (x, z) -> 10f : null;
                var workers = new RegionalSpill.Workers(pool, base, SolveControl.NONE, null, null, metrics, null);
                var spill = RegionalSpill.measure(grid, surface, surface, null, workers);
                assertEquals(withBase ? 1 : 0, metrics.frames);
                var panel = spill.panel();
                spill.load(0, 0, panel);
                spill.load(0, 0, panel);
                spill.release(panel);
                assertEquals(withBase ? 3 : 0, metrics.frames);
            }
        }
    }

    @Test
    void cacheHitsKeepReasonsWithoutChargingTheirGenerationTwice() {
        var grid = new RegionalSpill.Grid(-2, -1, 2, 2, 1);
        var out = new StringWriter();
        try (var demand = new SeamDemand(grid, 1, BlockCompositionAssembly.Lease.none(), 0, new BufferedWriter(out))) {
            demand.selection(new boolean[]{true, false});
            float[] samples = new float[9];
            samples[8] = Float.NaN;
            var cost = new SeamDemand.Frame();
            cost.add(77);
            demand.reason(SeamDemand.Reason.SELECTED);
            demand.frame(-2, -1, 3, samples, false, false, cost);
            demand.reason(SeamDemand.Reason.FILL);
            demand.frame(-2, -1, 3, samples, true, false, new SeamDemand.Frame());
            demand.reason(SeamDemand.Reason.DRY_RIM);
            demand.frame(0, -1, 3, samples, false, false, new SeamDemand.Frame());
        }
        var lines = out.toString().lines().toList();
        assertEquals("REQUEST\t0\t-2\t-1\t3\tSELECTED\t0\t8\t0\t8\t8\t77", lines.getFirst());
        assertTrue(lines.get(1).endsWith("FILL\t1\t8\t0\t0\t0\t0"));
        assertTrue(lines.get(2).endsWith("DRY_RIM\t0\t8\t5\t8\t6\t0"));
        assertTrue(lines.get(3).contains("SELECTED|FILL"));
        assertEquals(77, lines.stream().map(s -> s.split("\\t")).mapToLong(r -> Long.parseLong(r[11])).sum());
    }
}
