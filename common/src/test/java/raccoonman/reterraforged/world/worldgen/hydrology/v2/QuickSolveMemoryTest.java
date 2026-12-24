package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastRealistic;

/** What a quick solve holds against the bytes a node that its account sets aside. */
public class QuickSolveMemoryTest {
    /** Land with rivers to the sea around it and with hollows, most of which keep a lake. */
    public static HydrologyInput hollows(int side, boolean sediment, int workers, SolveControl control) {
        int nodes = side * side;
        float[] base = new float[nodes], rock = new float[nodes], rain = new float[nodes];
        byte[] kind = new byte[nodes], owned = new byte[nodes];
        Arrays.fill(rock, 1f);
        Arrays.fill(rain, 1f);
        for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) {
            int i = z * side + x;
            int shore = Math.min(Math.min(x, z), Math.min(side - 1 - x, side - 1 - z));
            if (shore < 8) {
                base[i] = 40f;
                continue;
            }
            kind[i] = HydrologyInput.LAND;
            owned[i] = 1;
            base[i] = (float) (66.0 + 0.6 * shore + 0.8 * Math.min(shore, 40) * (Math.sin(x / 7.0) * Math.sin(z / 8.0) + 0.02 * Math.sin(x * 1.7 + z)));
        }
        var erosion = ErosionParameters.builder().set("seaLevel", "63").set("threads", Integer.toString(workers))
            .set("sediment", Boolean.toString(sediment)).set("breachMaxDepth", "4").build();
        return new HydrologyInput(0, 0, 8, side, side, 63, base, kind, owned, rock, rain, erosion,
            new ChannelNetwork.Parameters(), new ReadParameters(), control, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
    }

    private static Object[] given(HydrologyInput input) {
        return new Object[] {input.baseElevation, input.nodeKind, input.owned, input.erodibility, input.rain};
    }

    /** Bytes of the arrays that a solve holds while it draws its rivers. The three marks of its boundary, a byte a node each, are in no result. */
    public static long heldAtTheCourses(HydrologyInput input, FastRealistic.Result solved) {
        int nodes = solved.terrain().lattice.size;
        var held = new HeldArrays().from(given(input)).from(solved.terrain(), solved.network(), solved.network().streams.toArray(),
            solved.surface(), solved.rock());
        return held.bytes() + 3L * nodes + FlowRouting.columnBytes(nodes, HeapRegions.NONE);
    }

    @Test
    void theArraysOfASolveFitTheBytesANodeThatItsAccountSetsAside() {
        int side = 420, nodes = side * side;
        var input = hollows(side, true, 4, SolveControl.NONE);
        var solved = FastRealistic.solve(input);
        var prepared = FastPreparation.solveDetailed(input);
        assertTrue(solved.terrain().lakeCount > 0 && prepared.result().stored.vectors.streamCount > 0);
        var given = given(input);
        long routing = FlowRouting.columnBytes(nodes, HeapRegions.NONE);
        // The climate has a grant of its own and gives the solve a runoff column.
        long runoff = (long) Float.BYTES * nodes;

        var packing = new HeldArrays().from(given).from(solved.terrain(), solved.network(), solved.network().streams.toArray(), solved.surface(),
            solved.correction(), solved.flags(), solved.lakes(), solved.rock(), prepared.result().stored);
        // The tiles have copied the marks of sediment at the sea, a byte a node, when the packing ends.
        long marks = nodes, most = packing.bytes() + routing + runoff + marks, aside = (long) FastPreparation.BYTES_PER_NODE * nodes;
        assertTrue(most <= aside && most > aside * 4 / 5, () -> "packing holds " + most + " of " + aside + ": " + packing);

        var kept = new HeldArrays().from(given).from(prepared.terrain(), prepared.network(), prepared.network().streams.toArray(), prepared.result().stored);
        long behind = kept.bytes() + routing + runoff;
        assertTrue(behind <= (long) FastPreparation.KEPT_BYTES_PER_NODE * nodes, () -> "the rills find " + behind + ": " + kept);

        var regions = new HeapRegions(8L * nodes);
        long ends = packing.ends(regions, nodes) + 3 * regions.end((long) Integer.BYTES * nodes) + regions.end(nodes) + regions.end(runoff)
            + regions.end(marks);
        assertTrue(ends <= FastPreparation.endBytes(nodes, regions), () -> "the columns leave " + ends + " bytes empty");
    }
}
