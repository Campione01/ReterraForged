package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ValleyAccountingTest {
    @Test void optionalQueuesShareTheJointMemoBudget() {
        // Space for three profiles or two cold panels, excluding the header and relief.
        var book = new ValleyReceipts(1024 + ValleyReceipts.RELIEF + 576);
        for (int i = 0; i < 6; i++) book.deferProfile(i, 2, 0, false, false);
        assertEquals(ValleyReceipts.RELIEF, book.spare());
        book.deferCold(1, 48, false, 0);
        assertEquals(ValleyReceipts.RELIEF + 96, book.spare());
        book.deferCold(2, 48, false, 0);
        assertEquals(ValleyReceipts.RELIEF, book.spare());

        // A group displaces both panels. The remaining 280 bytes still fit a profile.
        assertNotNull(book.saveGroup(new int[]{1, 2}, new int[32], 1, 1));
        assertEquals(ValleyReceipts.RELIEF + 280, book.spare());
        book.deferCold(3, 48, false, 0);
        assertEquals(ValleyReceipts.RELIEF + 280, book.spare());
        book.deferProfile(3, 1, 0, false, false);
        assertEquals(ValleyReceipts.RELIEF + 88, book.spare());
    }

    @Test void coldPanelsKeepPriorityWhenTheirPagesConsumeTheLastSpace() {
        var in = channel(1, SolveControl.NONE);
        int i = in.flow().stack[0];
        var probe = new ValleyReceipts(ValleyReceipts.RELIEF + (1L << 20));
        probe.savePanel(in, new ValleyReceipts.Panel(i, 48, false, 0, false, ValleyHollows.none(), null, null), null);
        assertNotNull(probe.panel(in, i, false));

        var book = new ValleyReceipts(ValleyReceipts.RELIEF + probe.bytes());
        book.deferProfile(i, 2, 0, false, false);
        book.deferCold(i, 48, false, 0);
        book.saveDeferred(in);
        assertNotNull(book.panel(in, i, false));
        assertNull(book.profile(in, i));
        assertEquals(ValleyReceipts.RELIEF, book.spare());
    }

    @Test void jointScratchReturnsToTheCallerMark() {
        var in = channel(1, SolveControl.NONE);
        var read = new ReadParameters();
        var stats = new ValleyGradeProjection.Counts();
        stats.capture = new ValleyGradeProjection.Memo(null, in.state(), in.flow(), read);
        long[] reserved = {0};
        stats.workspace = new ValleyGradeProjection.Workspace(new BlockCompositionAssembly.Lease() {
            @Override public void reserveRequired(String name, long bytes) { reserved[0] += bytes; }
        });
        stats.workspace.claim(32768);
        apply(in, read, stats);
        assertEquals(1, stats.groupMiss);
        assertTrue(stats.prefilled > 0);
        assertTrue(stats.lows.isEmpty());
        assertTrue(stats.wide.isEmpty());
        assertSame(in.dz(), stats.inputs.dz());
        assertEquals(32768, stats.workspace.used());

        // Relief can reuse the whole high-water reservation without another page.
        long peak = reserved[0];
        assertTrue(peak > 1L << 20);
        stats.workspace.claim(peak - 32768);
        assertEquals(peak, reserved[0]);
        stats.workspace.close();
        assertEquals(0, reserved[0]);
    }

    @Test void outletWalkChecksCancellationBeyondTheFirstHop() {
        // One stack check and one before the site, then the first and second polls within that one outlet walk.
        var in = channel(4100, cancelAt(4));
        var stats = new ValleyGradeProjection.Counts();
        stats.workspace.claim(32768);
        assertThrows(CancellationException.class, () -> apply(in, new ReadParameters(), stats));
        assertEquals(1, stats.profiles);
        assertEquals(0, stats.actual);
        assertEquals(32768, stats.workspace.used());
    }

    @Test void receiptWalkChecksCancellationBeyondTheFirstHop() {
        var in = channel(4100, cancelAt(2));
        var book = new ValleyReceipts(ValleyReceipts.RELIEF + (1L << 20));
        int i = in.flow().stack[0];
        var profile = new ValleyReceipts.Profile(i, 1, 0, false, false, null);
        assertThrows(CancellationException.class, () -> book.saveProfile(in, profile));
        assertTrue(book.pageCount() > 4);
        assertNull(book.profile(in, i));
    }

    private static SolveControl cancelAt(int poll) {
        return new SolveControl() {
            private int checks;
            @Override public boolean cancelled() { return ++checks == poll; }
            @Override public void progress(String stage, double fraction) {}
        };
    }

    private static void apply(ValleyGradeProjection.Inputs in, ReadParameters read, ValleyGradeProjection.Counts stats) {
        stats.sections = true;
        ValleyGradeProjection.apply(in.state(), in.flow(), read, in.dz(), in.floor(), in.flags(), in.extra(),
            in.control(), in.blocked(), (x, z) -> 140, 0, 0, stats);
    }

    private static ValleyGradeProjection.Inputs channel(int hops, SolveControl control) {
        var grid = new Lattice(Math.max(37, 20 + hops), 33, 4);
        int anchor = 16 * grid.width + 18, outlet = anchor + hops;
        float[] terrain = new float[grid.size], cut = new float[grid.size];
        byte[] flags = new byte[grid.size], extra = new byte[grid.size];
        Arrays.fill(terrain, 140);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
        var state = new ErosionState(grid, terrain, flags.clone(), terrain, terrain, 62);
        var flow = new FlowRouting(grid);
        Arrays.fill(flow.receiver, -1);
        flow.stack[flow.stackSize++] = anchor;
        for (int i = anchor; i < outlet; i++) flow.receiver[i] = i + 1;
        Arrays.fill(state.z, anchor, outlet, 100);
        state.makeFixedOutlet(outlet, 80);
        flags[anchor] |= StoredForm.WALL;
        cut[anchor] = -40;
        var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
        mask.begin(grid.size);
        mask.land().set(anchor);
        mask.commit();
        int[] basins = new int[grid.size];
        Arrays.fill(basins, anchor, outlet, outlet);
        mask.finish(basins);
        return new ValleyGradeProjection.Inputs(state, flow, cut, state.finalElevation(), flags, extra, control, new BitSet());
    }
}
