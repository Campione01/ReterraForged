package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DeltaBatchesTest {
    private static final int SPACING = 24;

    /** The account cannot give even one optional byte. */
    private static final class Required implements RiverDeltas.Account {
        long held;

        @Override public boolean takeIfFree(long bytes) { return false; }
        @Override public void take(long bytes) { held = bytes; }
    }

    private static List<DeltaMouths.Mouth> mouths(double... reaches) {
        return IntStream.range(0, reaches.length)
            .mapToObj(i -> new DeltaMouths.Mouth(i, 0, 0, 0, 0, 0, reaches[i])).toList();
    }

    @Test void unbuiltColumnsCanPayForTwoLargeWindowsThenThreeSmallOnes() {
        var found = mouths(480, 480, 390, 466, 473, 480, 480, 480, 480, 480, 120, 120, 120, 120, 120, 120, 120, 120);
        long nodes = found.stream().mapToLong(m -> DeltaSea.nodeBytes(SPACING, m.reach())).sum();
        long columns = found.stream().mapToLong(m -> RiverDeltas.columnBytes(m.reach())).sum();
        var account = new Required();
        var batches = DeltaBatches.reserve(account, found, 10, SPACING, 0L);
        var calls = new AtomicIntegerArray(found.size());
        try (var rows = new RowParallel(16)) {
            batches.run(rows, 10, i -> found.get(i).reach(), (planes, i) -> calls.incrementAndGet(i));
            assertEquals(2, batches.sideBySide());
            batches.run(rows, 8, i -> found.get(i + 10).reach(), (planes, i) -> calls.incrementAndGet(i + 10));
            assertEquals(3, batches.sideBySide());
        }
        assertEquals(nodes + 2 * columns, account.held);
        for (int i = 0; i < found.size(); i++) assertEquals(1, calls.get(i));
    }

    @Test void aLongerMouthStartingFirstCannotMoveAnErrorAheadOfTheFirstGroup() {
        var found = mouths(120, 260, 480);
        var batches = DeltaBatches.reserve(new Required(), found, 3, SPACING, 0L);
        var first = new IllegalStateException();
        var later = new IllegalStateException();
        try (var rows = new RowParallel(2)) {
            assertSame(first, assertThrows(IllegalStateException.class, () -> batches.run(rows, 3,
                i -> found.get(i).reach(), (planes, i) -> { throw i == 0 ? first : later; })));
        }
    }
}
