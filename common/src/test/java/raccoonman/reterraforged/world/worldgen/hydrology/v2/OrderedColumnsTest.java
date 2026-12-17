package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.TreeMap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Ordered;

class OrderedColumnsTest {
    @Test
    void signedExtremaOverwritesAndRollbackMatchTreeMap() {
        var expected = new TreeMap<Long, Long>();
        try (var actual = new Ordered(Lease.none(), "rows")) {
            assertEquals(-1, actual.first());
            assertEquals(-1L, actual.remove(Long.MIN_VALUE));
            assertEquals(42L, actual.get(-1L, 42L));
            long[] keys = {Long.MAX_VALUE, -1, Long.MIN_VALUE, 0, 1, Long.MIN_VALUE + 1,
                BlockWindow.key(-4, -1), BlockWindow.key(7, -1), BlockWindow.key(-7, 2)};
            for (long key : keys) put(expected, actual, key, key);
            assertTrue(actual.contains(-1));
            assertEquals(-1L, actual.get(-1L, 42L));
            assertSameRows(expected, actual);

            var original = new TreeMap<>(expected);
            for (int i = 0; i < 4096; i++) {
                long key = (i * 2039 & 4095) - 2048;
                put(expected, actual, key, Long.reverse(key));
            }
            for (long key : keys) put(expected, actual, key, ~key);
            assertSameRows(expected, actual);
            for (int i = 0; i < 4096; i++) {
                long key = (i * 1237 & 4095) - 2048;
                if (!original.containsKey(key)) {
                    assertEquals(expected.remove(key).longValue(), actual.remove(key));
                    assertFalse(actual.contains(key));
                }
            }
            original.forEach((key, value) -> put(expected, actual, key, value));
            assertSameRows(original, actual);
        }
    }

    @Test
    void removalPreservesLiveCursorsAndReinsertionReusesAllPages() {
        var ledger = new Ledger();
        try (var actual = new Ordered(ledger, "rows")) {
            var expected = new TreeMap<Long, Long>();
            int[] cursors = new int[4096];
            for (int i = 0; i < cursors.length; i++) put(expected, actual, i, -i);
            for (int c = actual.first(); c >= 0; c = actual.next(c)) cursors[(int) actual.key(c)] = c;
            assertSameRows(expected, actual);
            // 10 pages, 4096 slots, and a 16-reference directory.
            long bytes = 96L + 160L + 10 * 272L + 4096 * 29L;
            assertEquals(bytes, actual.bytes());
            assertEquals(bytes, ledger.live);
            assertEquals(11, ledger.allocations);
            for (int i = 0; i < 2048; i++) {
                long key = i * 4051 & 4095;
                assertEquals(expected.remove(key).longValue(), actual.remove(key));
                assertEquals(-1, actual.remove(key));
            }
            assertSameRows(expected, actual);
            for (int c = actual.first(); c >= 0; c = actual.next(c)) {
                assertEquals(cursors[(int) actual.key(c)], c);
                assertEquals(-actual.key(c), actual.remove(actual.key(c)));
            }
            assertEquals(0, actual.size());
            assertEquals(-1, actual.first());
            expected.clear();
            for (int i = 4095; i >= 0; i--) put(expected, actual, i, Long.MAX_VALUE - i);
            assertSameRows(expected, actual);
            assertEquals(11, ledger.allocations);
            assertEquals(bytes, ledger.live);
        }
        assertEquals(0, ledger.live);
    }

    @Test
    void expansionIncludesBothDirectoriesAndRefusalLeavesOriginalRowsIntact() {
        var ledger = new Ledger();
        var actual = new Ordered(ledger, "rows");
        try (actual) {
            assertEquals(96, actual.bytes());
            var expected = new TreeMap<Long, Long>();
            put(expected, actual, 0, -1);
            assertEquals(96 + 64 + 272 + 16 * 29, actual.bytes());
            for (int i = 1; i < 128; i++) put(expected, actual, i, i);
            long original = 96L + 64L + 4 * 272L + 128 * 29L;
            long overlap = original + 96L + 272L + 128 * 29L;
            assertEquals(original, actual.bytes());
            ledger.limit = overlap - 1;
            assertThrows(IllegalStateException.class, () -> actual.put(128, Long.MIN_VALUE));
            assertEquals(original, ledger.live);
            assertEquals(original, actual.bytes());
            assertSameRows(expected, actual);
            assertFalse(actual.contains(128));
            ledger.limit = overlap;
            put(expected, actual, 128, Long.MIN_VALUE);
            assertEquals(overlap, ledger.peak);
            assertEquals(overlap - 64, ledger.live);
            assertEquals(ledger.live, actual.bytes());
            assertSameRows(expected, actual);
        }
        actual.close();
        assertEquals(0, actual.bytes());
        assertEquals(0, ledger.live);
        assertEquals(2, ledger.retirements);
        assertThrows(IllegalStateException.class, () -> actual.put(1, 2));
    }

    private static void put(TreeMap<Long, Long> expected, Ordered actual, long key, long value) {
        Long old = expected.put(key, value);
        assertEquals(old == null ? -1L : old.longValue(), actual.put(key, value));
    }

    private static void assertSameRows(TreeMap<Long, Long> expected, Ordered actual) {
        assertEquals(expected.size(), actual.size());
        int cursor = actual.first();
        for (var entry : expected.entrySet()) {
            assertTrue(cursor >= 0);
            long key = entry.getKey(), value = entry.getValue();
            assertEquals(key, actual.key(cursor));
            assertEquals(value, actual.value(cursor));
            assertTrue(actual.contains(key));
            assertEquals(value, actual.get(key, ~value));
            cursor = actual.next(cursor);
        }
        assertEquals(-1, cursor);
    }

    private static final class Ledger implements Lease {
        long pending, live, peak, limit = Long.MAX_VALUE;
        int allocations, retirements;

        @Override
        public void reserveRequired(String part, long bytes) {
            assertEquals("rows", part);
            assertEquals(0, pending);
            if (Math.addExact(live, bytes) > limit) throw new IllegalStateException("Insufficient directory overlap");
            pending = bytes;
        }

        @Override
        public void allocated(String part, long bytes) {
            assertEquals("rows", part);
            assertEquals(pending, bytes);
            pending = 0;
            live = Math.addExact(live, bytes);
            peak = Math.max(peak, live);
            allocations++;
        }

        @Override
        public void retire(String part, long bytes) {
            assertEquals("rows", part);
            assertEquals(0, pending);
            live = Math.subtractExact(live, bytes);
            assertTrue(live >= 0);
            retirements++;
        }
    }
}
