package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverWorkTest {
    @Test void aLongRiverRunsFirstButTheEarliestInputErrorWins() {
        int[] sequence = new int[3];
        int[] next = {0};
        try (var workers = new RowParallel(1)) {
            var first = new IllegalArgumentException("first");
            assertSame(first, assertThrows(IllegalArgumentException.class, () ->
                RiverWork.longest(workers, 1, 3, i -> i == 0 ? 1 : 2, (lane, i) -> {
                    sequence[next[0]++] = i;
                    if (i == 0) throw first;
                    if (i == 2) throw new IllegalStateException("later");
                })));
        }
        assertArrayEquals(new int[] {1, 2, 0}, sequence);
    }
}
