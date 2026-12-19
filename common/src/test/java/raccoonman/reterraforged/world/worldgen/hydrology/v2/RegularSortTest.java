package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

class RegularSortTest {
    @Test void coordinatorPollsInsideBothHeapPassesAndCompactionAndPreservesOrder() {
        int n = 65536;
        long[] keys = new long[n];
        int[] slots = new int[n];

        // The first sift on ascending input moves the last leaf. The root is built last.
        Arrays.setAll(keys, i -> i);
        assertThrows(CancellationException.class, () ->
            RegularSort.anchors(keys, slots, cancelWhen(() -> keys[n - 1] != n - 1)));
        assertEquals(0L, keys[0]);

        // Descending input is already a heap. The maximum reaches the tail on first extraction.
        Arrays.setAll(keys, i -> n - i);
        assertThrows(CancellationException.class, () ->
            RegularSort.anchors(keys, slots, cancelWhen(() -> keys[n - 1] == n)));
        assertTrue(keys[0] >= n - 16384, "extraction ran past the cancellation interval");

        assertThrows(CancellationException.class, () ->
            RegularSort.anchors(keys, slots, cancelWhen(() -> slots[0] == -1)));
        assertEquals(0, slots[16384], "compaction ran past the cancellation interval");

        Arrays.setAll(keys, i -> (i * 37L) % 20011);
        long[] expected = Arrays.stream(keys).sorted().distinct().toArray();
        int count = RegularSort.anchors(keys, slots, SolveControl.NONE);
        assertArrayEquals(expected, Arrays.copyOf(keys, count));
        for (int i = 0; i < count; i++) assertEquals(-1, slots[i]);

        var first = span(9, 1);
        var second = span(9, 2);
        var earlier = span(4, 3);
        var mapped = new ArrayList<>(List.of(first, earlier, second));
        RegularSort.spans(mapped, slots, SolveControl.NONE);
        assertEquals(List.of(earlier, first, second), mapped);
    }

    private static SolveControl cancelWhen(BooleanSupplier pending) {
        return new SolveControl() {
            @Override public boolean cancelled() { return pending.getAsBoolean(); }
            @Override public void progress(String stage, double fraction) {}
        };
    }

    private static FineCorridor.Span span(long reach, int from) {
        return FineCorridor.Span.restore(reach, from, from + 1, 0,
            new double[]{0, 0, 2, 1, 1, 0, 1, 0, 2, 1, 1, 1}, new double[]{1});
    }
}
