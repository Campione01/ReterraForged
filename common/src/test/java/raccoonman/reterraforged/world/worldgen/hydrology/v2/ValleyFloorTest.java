package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.*;

class ValleyFloorTest {
    private static final int W = 16, MID = W * 8 + 8;
    private final ReadParameters read = new ReadParameters();
    private final float[] dz = new float[W * W], floor = new float[W * W];
    private final byte[] flags = new byte[W * W], extra = new byte[W * W];

    ValleyFloorTest() {
        read.confinedTerrainWrites = true;
        read.c4Hydraulics = true;
        Arrays.fill(dz, -8);
        Arrays.fill(floor, 350);
        Arrays.fill(flags, (byte) OWNED);
        Arrays.fill(extra, (byte) WRITE_SUPPORT);
        for (int i = 0; i < W; i++) {
            flags[i * W + 8] |= FLOODPLAIN;
            floor[i * W + 9] = 380;
        }
    }

    private ErosionState state(int h) {
        var grid = new Lattice(W, W, h);
        var nativeBase = new float[grid.size];
        var owned = new byte[grid.size];
        Arrays.fill(nativeBase, 358);
        Arrays.fill(owned, (byte) 1);
        return new ErosionState(grid, nativeBase, owned, nativeBase, nativeBase, 63);
    }

    private FluvialReader reader(int h) {
        var header = new Header(VERSION, -64, -64, h, W, W, 63, read);
        int side = Math.ceilDiv(W * h, ChannelVectors.INDEX_CELL) + 1;
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0],
            new float[0], new float[0], new int[0], new int[0], new byte[0], new float[0],
            new int[0], -64, -64, side, side, new int[side * side + 1], new int[0]);
        var tiles = StoredForm.buildTiles(header, dz, floor, flags, new short[dz.length], new byte[dz.length], null, extra);
        return new FluvialReader(new StoredForm(header, tiles, vectors));
    }

    private void compare(int h) {
        var sampler = new ValleySection(state(h), -64, -64, dz, floor, flags, extra, read);
        var result = new BlockSample();
        try (var actual = reader(h)) {
            for (int z = 6 * h; z < 10 * h; z++) {
                for (int x = 6 * h; x < 10 * h; x++) {
                    for (float base : new float[]{343.125f, 358, 371.75f, 409.25f}) {
                        actual.sample(x - 64, z - 64, base, result);
                        double predicted = sampler.sample(x, z, (a, b) -> base);
                        assertEquals(Double.doubleToRawLongBits(result.height), Double.doubleToRawLongBits(predicted),
                            () -> "reader " + result.height + " projection " + predicted + " base " + base);
                    }
                }
            }
        }
    }

    @Test void mixedFloorReadsTheSameBitsForLiftsAndCuts() {
        for (int h : new int[]{8, 12, 16}) compare(h);
    }

    @Test void filledCellsAndFadedDepositsRetainTheirSeparateRoles() {
        for (int j = 0; j < dz.length; j++) {
            dz[j] -= (j % 17) * 0.03125f;
            floor[j] += (j % 5) * 0.0625f;
            if (j % 5 == 1) flags[j] |= FILLED;
            if (j % 7 == 2) extra[j] |= DEPOSIT;
            if (j % 9 == 0) extra[j] &= ~WRITE_SUPPORT;
        }
        compare(12);
        read.c4Hydraulics = false;
        compare(12);
    }

    @Test void eachTapMatchesThePairedQuantizedDisplacement() {
        int h = 12;
        var sampler = new ValleySection(state(h), -64, -64, dz, floor, flags, extra, read);
        for (float base : new float[]{340, 405}) {
            for (int node : new int[]{MID, MID + 1}) {
                double before = sampler.sample(8 * h, 8 * h, (x, z) -> base);
                double response = sampler.tap(8 * h, 8 * h, node);
                dz[node] += (float) Z_QUANTUM;
                floor[node] += (float) Z_QUANTUM;
                double after = sampler.sample(8 * h, 8 * h, (x, z) -> base);
                assertEquals(response, (after - before) / Z_QUANTUM, 1e-10);
                dz[node] -= (float) Z_QUANTUM;
                floor[node] -= (float) Z_QUANTUM;
            }
        }
    }

    @Test void switchingTheFloorReferenceInvalidatesTheHandoff() {
        var s = state(12);
        var flow = new FlowRouting(s.lattice);
        var memo = new ValleyGradeProjection.Memo(null, s, flow, read);
        assertTrue(memo.matches(null, s, flow, read));
        read.c4Hydraulics = false;
        assertFalse(memo.matches(null, s, flow, read));
    }
}
