package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EpochColumnsTest {
    @Test
    void theFlowKeepsItsThreeColumnsFromTheSolveToTheNextEpoch() {
        var columns = new EpochColumns(70, true);
        float[] heights = columns.heights();
        int[] ids = columns.ids();
        byte[] marks = columns.marks();
        columns.lend();
        assertThrows(IllegalStateException.class, columns::heights);
        assertThrows(IllegalStateException.class, columns::ids);
        assertThrows(IllegalStateException.class, columns::marks);
        assertEquals(70, columns.nodes().length);
        assertEquals(70, columns.shape().length);
        Arrays.fill(marks, (byte) 5);
        columns.lend(); // A second solve of the same epoch.
        columns.reclaim();
        assertSame(heights, columns.heights());
        assertSame(ids, columns.ids());
        assertSame(marks, columns.marks());
        assertArrayEquals(new byte[70], marks);
        assertNotSame(columns.heights(), columns.shape());
        assertNotSame(columns.ids(), columns.nodes());
    }

    @Test
    void theLastFlowKeepsItsColumnsForGood() {
        var columns = new EpochColumns(33, true);
        float[] heights = columns.heights(), shape = columns.shape();
        int[] ids = columns.ids(), nodes = columns.nodes();
        byte[] marks = columns.marks();
        columns.lend();
        Arrays.fill(marks, (byte) 2);
        columns.endEpochs();
        assertSame(shape, columns.heights());
        assertNotSame(heights, columns.shape());
        assertSame(nodes, columns.nodes());
        assertNotSame(ids, columns.ids());
        assertArrayEquals(new byte[33], columns.marks());
        assertEquals(2, marks[32], "the flow's own column stays as it is");
    }

    @Test
    void theStepsBehindTheEpochsGetEveryColumnOfTheEpochs() {
        var columns = new EpochColumns(33, true);
        float[] heights = columns.heights(), shape = columns.shape();
        int[] ids = columns.ids(), nodes = columns.nodes();
        byte[] marks = columns.marks();
        columns.lend();
        var next = new PackColumns(33);
        assertThrows(IllegalStateException.class, () -> columns.passOn(next), "the flow still holds three of them");
        columns.endEpochs();
        byte[] later = columns.marks();
        columns.passOn(next);
        // What the flow gives back fills the places that are left.
        next.take(heights);
        next.take(ids);
        next.take(marks);
        assertSame(shape, next.heights());
        assertSame(heights, next.changes());
        assertSame(nodes, next.streams());
        assertSame(ids, next.places());
        assertSame(later, next.flags());
        assertSame(marks, next.details());
        assertNotSame(shape, columns.heights(), "the steps have none of them any more");
        next.dropLookups();
        assertNotSame(nodes, next.streams());
        assertEquals(33, next.places().length);
    }

    @Test
    void aColumnOfAnotherSizeIsNotTaken() {
        var next = new PackColumns(33);
        next.take(new int[32]);
        next.take((float[]) null);
        assertEquals(33, next.streams().length);
        assertEquals(33, next.heights().length);
        float[] held = next.heights();
        next.take(new float[33]);
        assertSame(held, next.heights());
        assertNotSame(held, next.changes());
    }

    @Test
    void aSolveThatKeepsItsBaseFlowLendsNothing() {
        var columns = new EpochColumns(9, false);
        assertFalse(columns.lendsToFlow());
        columns.lend();
        assertEquals(9, columns.heights().length);
        columns.marks()[3] = 1;
        columns.reclaim();
        assertEquals(1, columns.marks()[3], "the marks of a step are not the flow's to clear");
        float[] heights = columns.heights();
        columns.endEpochs();
        assertSame(heights, columns.heights());
    }
}
