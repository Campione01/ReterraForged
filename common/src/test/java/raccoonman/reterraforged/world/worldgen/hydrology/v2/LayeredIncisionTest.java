package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LayeredIncisionTest {
    private final ErosionParameters p = ErosionParameters.builder().build();
    private final StreamPowerIncision.Profile profile = new StreamPowerIncision.Profile();
    private final ErosionState state;
    private final StreamPowerIncision.Geology nativeRock;
    private final int contact;

    LayeredIncisionTest() {
        var grid = new Lattice(3, 3, 8);
        float[] base = new float[9], ones = new float[9];
        byte[] owned = new byte[9];
        Arrays.fill(base, 200);
        Arrays.fill(ones, 1);
        Arrays.fill(owned, (byte) 1);
        state = new ErosionState(grid, base, owned, ones, ones, 62);
        state.initSlopeLimits(p);
        nativeRock = StreamPowerIncision.Geology.create(14L, base.clone());
        // Find a real loose-to-hard contact followed by a thick hard layer.
        for (int x = -4096; x <= 4096; x += 64) {
            state.epochOriginX = x - 8;
            profile.load(nativeRock, state, 4);
            profile.at(0);
            int depth = (int) profile.bottom;
            if (depth > 25) continue;
            profile.at(depth);
            if (profile.slope >= 3 && profile.bottom - depth >= 10) {
                contact = depth;
                return;
            }
        }
        throw new AssertionError("missing native test contact");
    }

    @Test
    void thresholdChangesAtTheRockInterfaceAndMovesWithTheDatum() {
        for (int top : new int[]{200, 170}) {
            state.z0[4] = top;
            profile.load(nativeRock, state, 4);
            double b = top - contact;
            assertEquals(b, profile.cut(p, top, b + 0.5, b - 1, 1, 200, 8, 0, 2), 1e-8);
            assertEquals(b, profile.cut(p, top, b, b - 1, 1, 200, 8, 0, 2), 1e-8);
        }
    }

    @Test
    void crossingConsumesOnlyTheTimeToReachTheInterface() {
        double b = 200 - contact;
        double k = StreamPowerIncision.Geology.HARD_RATE;
        double soft = 1 - (contact - 1) / 96.0;
        double t = 1 - 1 / (2.5 * soft * (8 - 0.6));
        double f = 2.5 * k * (1 - contact / 96.0) * t;
        double expected = b - (8 - 0.6 / k) * f / (1 + f);
        assertEquals(expected, profile.cut(p, 200, b + 1, b - 8, 1, 200, 8, 0, 2), 1e-8);
        assertEquals(1, profile.crossings);
    }

    @Test
    void stableRockArrestsCollapseAndTheLedgerPaysOnce() {
        var flow = new FlowRouting(state.lattice);
        flow.stack[0] = 4;
        flow.chunkStart[1] = 1;
        flow.chunkCount = 1;
        flow.receiver[4] = 5;
        flow.direction[4] = 0;
        flow.area[4] = 1;
        state.z[4] = 201 - contact;
        // This is an incised interior receiver. BASE would inherit the full outlet cliff.
        state.flags[5] = 0;
        state.z[5] = 184 - contact;
        state.supply = new SparseColumn(9, 0f);
        state.alluvium = new float[9];
        state.deposited = new SparseColumn(9, 0f);
        state.alluvium[4] = 0.25f;
        try (var workers = new RowParallel(1)) {
            var report = StreamPowerIncision.apply(state, flow, p, new StreamPowerIncision.Report(),
                workers, null, nativeRock);
            assertEquals(1, report.limitedNodes);
            assertEquals(64, report.incisedVolume, 1e-8);
        }
        assertEquals(200 - contact, state.z[4]);
        assertEquals(1, state.supply.get(4));
        assertEquals(0, state.alluvium[4]);
        assertEquals(1, state.lastDrop.get(4));
    }

    @Test
    void coverUsesOriginalFractionBeforeRockAndNativeReliefSurvives() {
        double b = 200 - contact;
        double k = StreamPowerIncision.Geology.HARD_RATE;
        double f = 2.5 * k * (1 - contact / 96.0);
        double goal = b - 8 + 0.6 / k;
        double proposed = (b + 2 * f * goal) / (1 + 2 * f);
        double remaining = f * (1 - 0.25 / (b - proposed));
        assertEquals((b - 0.25 + remaining * goal) / (1 + remaining),
            profile.cut(p, 200, b, b - 8, 1, 200, 8, 0.25, 2), 1e-8);
        assertEquals(200f, profile.limit(200, 200, 152, 8, 6));
    }

    @Test
    void oneLargeBasinCancelsMidChunkAndRollsBack() {
        var grid = new Lattice(514, 514, 8);
        var flow = new FlowRouting(grid);
        int n = grid.size;
        float[] base = new float[n], ones = new float[n];
        byte[] owned = new byte[n];
        Arrays.fill(ones, 1);
        Arrays.fill(owned, (byte) 1);
        Arrays.setAll(flow.receiver, i -> -1);
        for (int i = 0; i < n; i++) {
            int x = i % grid.width, row = i / grid.width;
            base[i] = 100 + (x + row) * 0.25f;
            if (grid.onBorder(i)) continue;
            flow.stack[flow.stackSize++] = i;
            flow.direction[i] = (byte) (x == 1 ? 6 : 4);
            flow.receiver[i] = i + grid.offset[flow.direction[i]];
            flow.area[i] = 1_000_000;
        }
        flow.chunkCount = 1;
        flow.chunkStart[1] = flow.stackSize;
        var s = new ErosionState(grid, base, owned, ones, ones, 62);
        s.epochWriteMask = new EpochWriteMask(n);
        s.supply = new SparseColumn(n, 0f);
        s.alluvium = new float[n];
        var owner = Thread.currentThread();
        var control = new SolveControl() {
            @Override public void progress(String stage, double fraction) {}
            @Override public boolean cancelled() {
                assertSame(owner, Thread.currentThread());
                return s.lastDrop.get(flow.stack[0]) > 0;
            }
        };
        var geo = StreamPowerIncision.Geology.create(14L, base);
        var tx = new EpochTransaction(s, new EpochDrainage(s, flow), p, control, new boolean[n]);
        tx.begin(new Round6Contracts.EpochKey("incision", 15, 1), new SedimentTransport.Report(), false);
        s.epochWriteMask.land().set(0, n);
        var report = new StreamPowerIncision.Report();
        try (var rows = new RowParallel(1, null, control)) {
            var failure = assertThrows(java.util.concurrent.CancellationException.class, () ->
                StreamPowerIncision.apply(s, flow, p, report, rows, null, geo));
            assertTrue(s.lastDrop.get(flow.stack[0]) > 0);
            assertEquals(0f, s.lastDrop.get(flow.stack[4096]));
            assertEquals(0.0, report.incisedVolume);
            tx.abort(failure);
            assertEquals(0, failure.getSuppressed().length);
        }
        assertArrayEquals(base, s.z);
        assertArrayEquals(new float[n], SparseColumns.plain(s.lastDrop));
        assertArrayEquals(new float[n], SparseColumns.plain(s.supply));
    }

    @Test
    void coveredRockChargesImplicitContactTimeBeforeSwitchingLayers() {
        var rules = ErosionParameters.builder().set("streamPowerThreshold", "0")
            .set("softIncisionCap", "false").build();
        double boundary = 200 - contact;
        double bare = profile.cut(rules, 200, boundary + 2, boundary - 8, 1, 8, 8, 0, 1, 1, null);
        for (double rate : new double[]{1, 2}) {
            var receipt = new CutReceipt();
            double end = profile.cut(rules, 200, boundary + 2, boundary - 8, 1, 8, 8, 4, rate, 1, receipt);
            var first = receipt.layers.getFirst();
            assertEquals(CutReceipt.Exit.CONTACT, first.reason());
            assertEquals(boundary, first.exit());
            assertEquals(0.25 / rate, first.end(), 1e-12);
            assertEquals(first.end(), receipt.layers.get(1).start());
            if (rate == 1) assertEquals(bare, end, 1e-12);
        }
        var exhausted = new CutReceipt();
        double end = profile.cut(rules, 200, boundary + 2, boundary - 8, 1, 8, 8, 2, 1, 1, exhausted);
        assertEquals(bare, end, 1e-12);
        assertEquals(0.25, exhausted.layers.getFirst().end());
        assertFalse(exhausted.layers.get(1).mobile());
    }

    @Test
    void aStoredContactUsesTheUnderlyingSlopeInTheSamePass() {
        for (int x = -4096; x <= 4096; x += 64) {
            state.epochOriginX = x - 8;
            profile.load(nativeRock, state, 4);
            for (double depth = 0; depth < 96; ) {
                profile.at(depth);
                boolean hard = profile.hard;
                depth = profile.bottom;
                if (!hard || depth >= 96) continue;
                profile.at(depth);
                if (profile.hard) continue;
                float b = (float) (200 - depth);
                for (double shift : new double[]{0, Math.ulp(b) * 0.25}) {
                    double receiver = b - 32.0 + shift;
                    float stable = profile.limit(200, b + 1, receiver, 8, 0);
                    assertTrue(stable < b);
                    assertEquals(stable, profile.limit(200, stable, receiver, 8, 0));
                }
                float above = Math.nextUp(b);
                assertEquals(above, profile.limit(200, b + 1, above - 32.0, 8, 0));
                return;
            }
        }
        fail("missing hard-to-soft transition");
    }
}
