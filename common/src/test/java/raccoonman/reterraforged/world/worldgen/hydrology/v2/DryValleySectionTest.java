package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class DryValleySectionTest {
    private static final int WIDTH = 13, MID = 6 * WIDTH + 6;
    private final Lattice lattice = new Lattice(WIDTH, WIDTH, 12);
    private final byte[] flags = new byte[lattice.size], detail = new byte[lattice.size];
    private final float[] dz = new float[lattice.size];
    private final int[] basin = new int[lattice.size];
    private final FlowRouting flow = new FlowRouting(lattice);
    private final ErosionState state;

    DryValleySectionTest() {
        float[] base = new float[lattice.size], ones = new float[lattice.size];
        Arrays.fill(base, 160);
        Arrays.fill(ones, 1);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(detail, (byte) StoredForm.WRITE_SUPPORT);
        state = new ErosionState(lattice, base, flags.clone(), ones, ones, 62);
        Arrays.fill(state.criticalSlope, 1);
        var mask = state.epochWriteMask = new EpochWriteMask(lattice.size);
        mask.begin(lattice.size);
        mask.land().set(0, lattice.size);
        mask.land().clear(MID + 1);
        mask.commit();
        mask.admitRetreat(MID + 1, EpochWriteMask.Retreat.TRANSITION);
        mask.finish(basin);
        for (int z = 2; z < WIDTH - 2; z++) {
            int i = z * WIDTH + 6;
            dz[i] = -83;
            state.z[i] -= 83;
            flags[i] |= StoredForm.WALL;
        }
    }

    private void project() {
        DryValleySection.project(state, flow, ErosionParameters.builder().build(), dz, flags, detail, SolveControl.NONE);
    }

    @Test
    void narrowTroughKeepsRepresentableCliffDepthWithoutCreatingMaterial() {
        float[] original = state.z.clone();
        project();
        assertEquals(-48f, dz[MID]);
        assertEquals(0f, dz[MID + 1]);
        assertArrayEquals(original, state.z);
        float[] stable = dz.clone();
        project();
        assertArrayEquals(stable, dz);
    }

    @Test
    void aDivideDoesNotConstrainTheOtherValley() {
        state.z0[MID + 1] += 40;
        basin[MID + 1] = 7;
        project();
        assertEquals(-48f, dz[MID]);
    }

    @Test
    void wetOrHistoricControlsProtectTheWholeBasis() {
        flags[MID + 2 * WIDTH - 2] |= StoredForm.CHANNEL;
        detail[MID - 3 * WIDTH] |= StoredForm.ENTRENCHED;
        project();
        assertEquals(-83f, dz[MID]);
        assertEquals(-83f, dz[MID - WIDTH]);
    }

    @Test
    void nativeReliefConsumesOnlyItsOwnDirectionalAllowance() {
        state.z0[MID - 1] += 5;
        project();
        assertEquals(-43f, dz[MID]);
    }
    private void link(int from, int to) {
        flow.stackSize = 2;
        flow.stack[0] = to;
        flow.stack[1] = from;
        flow.receiver[to] = -1;
        flow.receiver[from] = to;
        flow.direction[from] = 2;
    }

    @Test
    void aProtectedDonorCannotDrainIntoANewDam() {
        detail[MID - WIDTH] |= StoredForm.RAISED;
        state.z[MID - WIDTH] += 2;
        dz[MID - WIDTH] += 2;
        link(MID - WIDTH, MID);
        project();
        assertEquals(-81f, dz[MID]);
    }

    @Test
    void approachToAFixedReachUsesWeakerRockSlope() {
        detail[MID + WIDTH] |= StoredForm.RAISED;
        state.criticalSlope[MID + WIDTH] = 0.75f;
        link(MID, MID + WIDTH);
        project();
        assertEquals(-74f, dz[MID]);
    }
}
