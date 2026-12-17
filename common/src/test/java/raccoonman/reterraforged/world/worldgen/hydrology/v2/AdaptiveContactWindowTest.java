package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ScratchTestAdapter;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

class AdaptiveContactWindowTest {
    private static final int WIDTH = 256, NODES = WIDTH * WIDTH, PAGE = 32768;

    private static CompactAdaptiveGraph graph(AdaptiveLeaves leaves, AdaptiveArcStorage storage) {
        var builder = new CompactAdaptiveGraph.Builder(leaves, storage, ignored -> {}, 0, 0);
        for (int node = 0; node < NODES; node++) {
            builder.beginLeaf(node);
            if (node > 1 && node < 1100) continue; // The first anchor group includes a wide delta.
            int x = node % WIDTH, z = node / WIDTH;
            for (int dz = 0; dz <= 1; dz++) {
                for (int dx = dz == 0 ? 1 : -1; dx <= 1; dx++) {
                    int other = node + WIDTH * dz + dx;
                    if (x + dx < 0 || x + dx >= WIDTH || other >= NODES) continue;
                    float height = switch (node % 5) {
                        case 0 -> -0f;
                        case 1 -> +0f;
                        case 2 -> Float.MIN_VALUE;
                        default -> node + .25f;
                    };
                    var forward = new Crossing(x, z, x + dx, z + dz, height, node % 11 == 0);
                    var reverse = new Crossing(x + dx, z + dz, x, z, height, node % 23 == 0);
                    if (node % 7 != 2) builder.add(node, other, leaves.get(node), forward, node % 3 == 0);
                    if (node % 13 != 3) builder.add(other, node, leaves.get(other), reverse, false);
                }
            }
        }
        return builder.finish(SolveControl.NONE);
    }

    @Test
    void immutableReadersMatchPackedFloodAndCrossingBits(@TempDir Path dir) {
        var leaves = new AdaptiveLeaves(new Bounds(0, 0, WIDTH, WIDTH), new Profile(256, 64, 8), NODES);
        for (int i = 0; i < NODES; i++) {
            int x = i % WIDTH, z = i / WIDTH;
            leaves.append(3, new Bounds(x, z, x + 1, z + 1), new Coverage(1, 0, 0, 0),
                new Site(x, z, new Sample(0f, 1), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY), ignored -> {});
        }
        var reference = graph(leaves, new AdaptiveIncidenceIndexTest.PackedStore(8 * NODES));
        try (var backing = ScratchTestAdapter.arcs(dir, PAGE); var rows = new RowParallel(16)) {
            var actual = graph(leaves, backing);
            assertEquals(reference.edgeCount(), actual.edgeCount());
            assertTrue(actual.spilledPayloadBytes() > 0 && actual.residentContacts());
            assertTrue(actual.payloadBytes() < reference.payloadBytes());
            rows.forTasks(16, task -> {
                int[] geometry = new int[2], heights = new int[2];
                for (int edge = task; edge < actual.edgeCount(); edge += 16) {
                    assertEquals(reference.endpoints(edge), actual.endpoints(edge));
                    assertEquals(reference.adjacentPass(edge, -1), actual.adjacentPass(edge, -1));
                    assertEquals(reference.adjacentPass(edge, 0), actual.adjacentPass(edge, 0));
                    assertEquals(reference.crossingElevation(edge), actual.crossingElevation(edge));
                    assertEquals(reference.packedCrossing(edge), actual.packedCrossing(edge));
                    assertEquals(Float.floatToRawIntBits(reference.baseElevation(edge)), Float.floatToRawIntBits(actual.baseElevation(edge)));
                    assertEquals(reference.proofContact(edge, geometry, heights, 0), actual.proofContact(edge, geometry, heights, 1));
                    assertEquals(geometry[0], geometry[1]);
                    assertEquals(heights[0], heights[1]);
                    if (reference.residentContacts()) assertEquals(reference.repeatsMutableContact(edge), actual.repeatsMutableContact(edge));
                }
                var incoming = actual.new Incoming();
                for (int node = task; node < NODES; node += 16) {
                    incoming.reset(node);
                    for (int cursor = reference.firstIn(node); cursor != CompactAdaptiveGraph.END; cursor = reference.nextIn(node, cursor)) {
                        assertEquals(cursor, incoming.next());
                        int edge = reference.inEdge(cursor);
                        assertEquals(reference.from(edge), incoming.predecessor(edge, cursor));
                        assertEquals(Float.floatToRawIntBits(reference.baseElevation(edge)), incoming.passBits(edge));
                    }
                    assertEquals(CompactAdaptiveGraph.END, incoming.next());
                }
            });
        }
    }

    @Test
    void windowBudgetChargesMasksAndOwnersBeforeReading(@TempDir Path dir) {
        assertEquals(8192, AdaptiveContactWindow.payload(PAGE));
        assertEquals(10304, AdaptiveContactWindow.bytes(PAGE));
        assertTrue(2593 * AdaptiveContactWindow.bytes(PAGE) < 32L << 20);
        try (var backing = ScratchTestAdapter.arcs(dir, PAGE)) {
            int[] tags = new int[PAGE], words = new int[PAGE];
            float[] heights = new float[PAGE];
            for (int i = 0; i < PAGE; i++) {
                tags[i] = (i & 1) == 0 ? 9 : ~9;
                heights[i] = Float.intBitsToFloat((i & 3) == 0 ? 0x7fc00001 : 0x80000000);
            }
            for (int i = 0; i < 33; i++) assertTrue(backing.append(i * PAGE, tags, words, heights));
            for (int i : new int[]{0, 31, 32}) {
                var view = backing.verifiedWindow(i * PAGE, PAGE);
                assertTrue(view.isReadOnly());
                assertEquals(397312, view.capacity());
                var read = AdaptiveContactWindow.open(view, PAGE);
                assertEquals(0x7fc00001, read.passBits(0));
                assertEquals(0x80000000, read.passBits(PAGE - 1));
                assertEquals(0xAAAAAAAAAAAAAAAAL, read.incomingMask(0));
                assertTrue(read.repeatsContact(2));
                assertFalse(read.repeatsContact(64));
            }
            assertThrows(IllegalArgumentException.class, () -> backing.verifiedWindow(33 * PAGE, PAGE));
        }
    }
}
