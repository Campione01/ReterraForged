package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

class IndexedSpillQueueTest {
    @Test
    void fullHeapDecreasesAcrossPagesAndReusesStorageInWorldOrder() {
        var grid = new RegionalSpill.Grid(-300, -250, 512, 4, 4);
        int n = grid.portCount();
        assertTrue(n > SpillQueuePages.SIZE && n % SpillQueuePages.SIZE != 0);
        long charge = SpillQueuePages.bytes(n);
        class Owner implements Lease {
            long reserved, live;
            @Override public void reserveRequired(String part, long bytes) {
                reserved += bytes;
                assertTrue(reserved <= charge, "only one heap is funded");
            }
            @Override public void allocated(String part, long bytes) { live += bytes; }
            @Override public void retire(String part, long bytes) { live -= bytes; reserved -= bytes; }
        }
        var owner = new Owner();
        try (var heap = new IndexedSpillQueue(grid, owner)) {
            assertEquals(charge, owner.live);
            assertThrows(IllegalArgumentException.class, () -> heap.begin(new float[1]));
            float[] earlier = new float[n], formed = new float[n];
            earlier[0] = Float.NaN;
            assertThrows(IllegalArgumentException.class, () -> heap.begin(earlier));
            Arrays.fill(earlier, 100);
            heap.begin(earlier);
            assertThrows(IllegalStateException.class, () -> heap.begin(formed));
            assertThrows(IllegalArgumentException.class, () -> heap.lower(0, Float.NaN));
            for (int v = 99; v >= -1; v--) {
                assertTrue(heap.lower(n - 1, v));
                assertFalse(heap.lower(n - 1, v));
            }
            assertEquals(n, heap.size());
            assertEquals(n, heap.peak());
            assertEquals(101, heap.decreases());
            assertFalse(heap.settled(n - 1));
            assertEquals(n - 1, heap.pop());
            assertTrue(heap.settled(n - 1));
            assertThrows(IllegalStateException.class, () -> heap.lower(n - 1, -2));
            while (heap.size() > 0) heap.pop();
            Arrays.fill(formed, Float.POSITIVE_INFINITY);
            heap.begin(formed);
            for (int i = n - 1; i >= 0; i--) heap.lower(i, i % 2 == 0 ? -0f : 0f);
            long previous = Long.MIN_VALUE;
            while (heap.size() != 0) {
                int id = heap.pop();
                long key = SpillColumnOrder.key(grid.x0() + grid.portX(id), grid.z0() + grid.portZ(id));
                assertTrue(key > previous);
                previous = key;
                assertEquals(id % 2 == 0 ? Integer.MIN_VALUE : 0, Float.floatToRawIntBits(formed[id]));
            }
            assertEquals(-1f, earlier[n - 1]);
            assertEquals(0, heap.decreases());
        }
        assertEquals(0, owner.live);
        assertEquals(0, owner.reserved);
    }

    @Test
    void failedAllocationReturnsOnlyUncommittedCapacity() {
        class Refusing implements Lease {
            long grant;
            @Override public void reserveRequired(String part, long bytes) { grant += bytes; }
            @Override public void allocated(String part, long bytes) { throw new IllegalStateException("denied"); }
        }
        var owner = new Refusing();
        assertThrows(IllegalStateException.class,
            () -> new IndexedSpillQueue(new RegionalSpill.Grid(0, 0, 4, 1, 1), owner));
        assertEquals(0, owner.grant);
    }
}
