package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class HeapRegionsTest {
    private static final int MIB = 1 << 20;

    /** The sizes are what G1 of JDK 21 added to its old generation for one array of bytes. */
    @Test void anArrayOfMoreThanHalfARegionTakesWholeOnes() {
        var small = new HeapRegions(2 * MIB);
        assertEquals(0, small.end(MIB - 16), "half a region with its header");
        assertEquals(2 * MIB, 16 + small.bytes(MIB - 8));
        assertEquals(0, small.end(2 * MIB - 16));
        assertEquals(4 * MIB, 16 + small.bytes(2 * MIB), "the header needs another region");
        assertEquals(35_651_584, 16 + small.bytes(34_000_000));
        var large = new HeapRegions(32 * MIB);
        assertEquals(0, large.end(16 * MIB - 16));
        // The size of an array is a multiple of eight.
        assertEquals(64 * MIB, 16 + 4 + large.bytes(38_416_644));
        assertEquals(28_692_200, large.end(38_416_644));
        assertEquals(0, large.end(0));
        assertEquals(0, HeapRegions.NONE.end(Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> new HeapRegions(-1));
    }

    /** At 8.5 million nodes and 32 MiB, near the worst case, four bytes a node take twice their size. */
    @Test void theColumnsOfASolveCountTheirEnds() {
        int nodes = 8_500_000;
        long region = 32 * MIB, end = 2 * region - 34_000_016;
        var regions = new HeapRegions(region);
        assertEquals(14L * nodes + 3 * end, SolverColumns.input(nodes, regions));
        assertEquals(18L * nodes + 4 * end, SolverColumns.settled(nodes, regions));
        assertEquals(13L * nodes + 3 * end, SolverColumns.published(nodes, regions));
        // Two bytes a node are 17 MB, one is 8.5 MB.
        var network = NetworkWorkspace.bound(3400, 2500, 0, 1000, regions);
        var bare = NetworkWorkspace.bound(3400, 2500, 0, 1000, HeapRegions.NONE);
        long directions = region - 17_000_016;
        assertEquals(bare.scratch() + 2 * end, network.scratch());
        assertEquals(bare.extraction() + 3 * end, network.extraction(), "the lookups and one column of the network");
        assertEquals(bare.packing() + 2 * end + directions, network.packing());
        assertEquals(bare.joins(), network.joins());
        assertEquals(bare.heritage() + end, network.heritage());
        // The heap of a pit check has room for 4 x 2^20 nodes, and with the header each of its columns is more than half a region.
        assertEquals(PitCheck.workspace(nodes, 4_000_000, HeapRegions.NONE) + end + 2 * (16 * MIB - 16), PitCheck.workspace(nodes, 4_000_000, regions));
    }
}
