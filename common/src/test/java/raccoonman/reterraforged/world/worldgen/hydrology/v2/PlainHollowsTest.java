package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlainHollowsTest {
    private static final Lattice GRID = new Lattice(41, 41, 12);
    private static final int MIDDLE = 20;

    private final float[] base = new float[GRID.size];
    private final byte[] kind = new byte[GRID.size];
    private ErosionState state;

    /** A basin of 21 by 21 nodes filled up to 150, its floor at 140, in a plateau of 160. Rows of the river's plain on both sides of the middle. */
    private ChannelNetwork basin(int plainRows) {
        byte[] land = new byte[GRID.size];
        float[] ones = new float[GRID.size];
        Arrays.fill(land, (byte) 1);
        Arrays.fill(kind, HydrologyInput.LAND);
        Arrays.fill(ones, 1);
        for (int i = 0; i < GRID.size; i++) base[i] = inside(i) ? 140 : 160;
        state = new ErosionState(GRID, base, land, ones, ones, 62);
        state.z0 = base.clone();
        state.epochWriteMask = new EpochWriteMask(GRID.size);
        for (int i = 0; i < GRID.size; i++) if (inside(i)) {
            state.z[i] = 150;
            state.flags[i] |= NodeFlags.FILLED;
            if (Math.abs(i / GRID.width - MIDDLE) <= plainRows) state.flags[i] |= NodeFlags.FLOODPLAIN;
        }
        var net = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var river = new ChannelNetwork.Stream();
        river.x = new double[GRID.width - 2];
        river.z = new double[river.x.length];
        for (int q = 0; q < river.x.length; q++) {
            river.x[q] = (q + 1) * 12;
            river.z[q] = MIDDLE * 12;
        }
        river.mouthVertex = river.x.length - 1;
        net.streams.add(river);
        return net;
    }

    private static boolean inside(int node) {
        return Math.abs(node % GRID.width - MIDDLE) <= 10 && Math.abs(node / GRID.width - MIDDLE) <= 10;
    }

    private static int node(int x, int z) { return (MIDDLE + z) * GRID.width + MIDDLE + x; }

    private int mark(ChannelNetwork net, BitSet dry) {
        return mark(net, dry, SolveControl.NONE);
    }

    private int mark(ChannelNetwork net, BitSet dry, SolveControl control) {
        var in = new HydrologyInput(0, 0, GRID.spacing, GRID.width, GRID.height, 62, base, kind, new byte[GRID.size], base, base,
            ErosionParameters.builder().build(), new ChannelNetwork.Parameters(), new ReadParameters(), control);
        return PlainHollows.mark(in, state, net, dry == null ? null : new BitSet[] {dry});
    }

    /** Three by three nodes in the plain without its mark. */
    private void hole() {
        for (int z = 2; z <= 4; z++) for (int x = -1; x <= 1; x++) state.flags[node(x, z)] &= ~NodeFlags.FLOODPLAIN;
    }

    @Test void aHollowInsideTheRiversPlainIsPlain() {
        var net = basin(6);
        hole();
        float[] ground = state.z.clone();
        assertEquals(9, mark(net, null));
        for (int z = 2; z <= 4; z++) for (int x = -1; x <= 1; x++) {
            assertEquals(NodeFlags.FILLED | NodeFlags.FLOODPLAIN, state.flags[node(x, z)] & (NodeFlags.FILLED | NodeFlags.FLOODPLAIN));
        }
        assertArrayEquals(ground, state.z);
        assertEquals(0, mark(net, null));
    }

    @Test void nothingIsMarkedWhereEveryFillIsLaidAtFullHeight() {
        var net = basin(6);
        hole();
        state.epochWriteMask = null;
        var before = state.flags.clone();
        assertEquals(0, mark(net, null));
        assertArrayEquals(before, state.flags);
    }

    @Test void theFloorBesideThePlainStaysAHollow() {
        // Two strips between the plain and the foot of the basin: 21 of the 54 nodes round each are plain.
        var net = basin(6);
        var before = state.flags.clone();
        assertEquals(0, mark(net, null));
        assertArrayEquals(before, state.flags);
    }

    @Test void growingTheBasinQueueHoldsBothArraysDuringTheCopy() {
        var net = basin(6);
        hole();
        class Account implements SolveControl, BlockCompositionAssembly.Lease {
            long held, peak;
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public BlockCompositionAssembly.Lease riverLease() { return this; }
            @Override public void reserveRequired(String part, long bytes) {
                held += bytes;
                peak = Math.max(peak, held);
            }
        }
        var account = new Account();
        assertEquals(9, mark(net, null, account));
        long masks = 4 * BlockCompositionAssembly.Lease.array(8L * Math.ceilDiv(GRID.size, 64));
        assertTrue(account.peak >= masks + (256 + 512) * 4L, "peak " + account.peak);
        assertEquals(0, account.held);
    }

    @Test void aDryLastSegmentDoesNotWetItsTerminalVertex() {
        var net = basin(6);
        hole();
        var river = net.streams.getFirst();
        river.mouthVertex = MIDDLE - 1;
        var dry = new BitSet();
        dry.set(0, river.mouthVertex);
        assertEquals(0, mark(net, dry));
        dry.clear(river.mouthVertex - 1);
        assertEquals(9, mark(net, dry));
    }

    @Test void noHollowIsFilledForARiverThatIsDryOrElsewhere() {
        var net = basin(6);
        hole();
        var all = new BitSet();
        all.set(0, net.streams.getFirst().x.length);
        assertEquals(0, mark(net, all));
        Arrays.fill(net.streams.getFirst().z, 24);
        assertEquals(0, mark(net, null));
    }
}
