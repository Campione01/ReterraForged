package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import io.netty.util.internal.PlatformDependent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ScratchTestAdapter;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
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

    private static RowParallel sharedRows(int workers, SolveControl control) {
        return new RowParallel(workers, SharedRowBatches.factory(control, null), control);
    }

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
        try (var backing = ScratchTestAdapter.arcs(dir, PAGE); var rows = sharedRows(16, SolveControl.NONE)) {
            var actual = graph(leaves, backing);
            assertEquals(reference.edgeCount(), actual.edgeCount());
            assertTrue(actual.spilledPayloadBytes() >= 2L * PAGE * 12);
            if (PlatformDependent.hasUnsafe()) {
                assertTrue(actual.residentContacts());
                assertTrue(actual.payloadBytes() < reference.payloadBytes());
            } else {
                assertNull(backing.verifiedWindow(0, PAGE));
            }
            rows.forTasks(16, task -> {
                int[] geometry = new int[2], heights = new int[2];
                for (int edge = task; edge < actual.edgeCount(); edge += 16) {
                    assertEquals(reference.endpoints(edge), actual.endpoints(edge));
                    assertEquals(reference.from(edge), actual.from(edge));
                    assertEquals(reference.to(edge), actual.to(edge));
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
                if (!PlatformDependent.hasUnsafe()) {
                    assertNull(view);
                    continue;
                }
                assertNotNull(view);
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

    @Test
    void packedContactsPreserveDirectionMasksAndRawPassBitsAcrossPages(@TempDir Path dir) {
        if (Boolean.getBoolean("io.netty.noUnsafe")) assertFalse(PlatformDependent.hasUnsafe());
        // One authenticated block on each side of the boundary. Reverse the order
        // on page two so a repeated block cannot pass the direction checks.
        int[] anchors = {17, 500};
        long[] directions = {0xAAAAAAAAAAAAAAAAL, 0x5555555555555555L};
        int[] bits = {0x80000000, 0, 1, 0x7fc00001, 0x7fc00002};
        try (var backing = ScratchTestAdapter.arcs(dir, PAGE)) {
            for (int page = 0; page < 2; page++) {
                int[] tags = new int[PAGE], geometry = new int[PAGE];
                float[] heights = new float[PAGE];
                int start = page == 0 ? PAGE - 64 : 0;
                for (int i = 0; i < 64; i++) {
                    int pair = i / 2, larger = anchors[page] + 100 + pair;
                    tags[start + i] = (i & 1) == page ? larger : ~larger;
                    geometry[start + i] = (pair << CompactAdaptiveGraph.CROSS_BITS) | (page * 64 + i);
                    heights[start + i] = Float.intBitsToFloat(bits[(page + pair) % bits.length]);
                }
                assertTrue(backing.append(page * PAGE, tags, geometry, heights));
            }
            if (!PlatformDependent.hasUnsafe()) assertNull(backing.verifiedWindow(0, PAGE));
            byte[] raw = new byte[128 * 12];
            backing.readPacked(PAGE - 64, 128, raw);
            var words = ByteBuffer.wrap(raw);
            var flood = AdaptiveFloodPage.encode(raw, anchors, AdaptiveFloodPage.limitBytes(128));
            assertNotNull(flood);
            for (int slot = 0; slot < 128; slot++) {
                int page = slot / 64, pair = (slot % 64) / 2;
                int pass = bits[(page + pair) % bits.length];
                int larger = anchors[page] + 100 + pair;
                boolean reverse = (directions[page] & (1L << (slot % 64))) != 0;
                assertEquals(reverse ? ~larger : larger, words.getInt());
                assertEquals((pair << CompactAdaptiveGraph.CROSS_BITS) | slot, words.getInt());
                assertEquals(pass, words.getInt());
                assertEquals(directions[page], flood.incomingMask(slot));
                assertEquals(reverse, flood.incoming(slot));
                assertEquals((slot & 1) != 0, flood.repeatsContact(slot));
                assertEquals(pair, flood.anchorDelta(slot));
                assertEquals(((100L + pair) << 32) | Integer.toUnsignedLong(pass), flood.otherAndPass(slot));
                assertEquals(pass, flood.passBits(slot));
            }
        }
    }

    @Test
    void siblingFailureDrainsMappedReaderBeforeRelease(@TempDir Path dir) throws Exception {
        assumeTrue(HydrologyWorkers.capacity() >= 2, "The failing sibling needs a second shared worker");
        assertMappedDrain(dir, Stop.SIBLING_FAILURE);
    }

    @Test
    void coordinatorInterruptionDrainsMappedReaderBeforeRelease(@TempDir Path dir) throws Exception {
        assertMappedDrain(dir, Stop.INTERRUPT);
    }

    @Test
    void solveCancellationDrainsMappedReaderBeforeRelease(@TempDir Path dir) throws Exception {
        assertMappedDrain(dir, Stop.CANCEL);
    }

    private enum Stop { SIBLING_FAILURE, INTERRUPT, CANCEL }

    private static void assertMappedDrain(Path dir, Stop stop) throws Exception {
        assumeTrue(PlatformDependent.hasUnsafe(), "The native provider requires Unsafe to retire a mapping");
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var returned = new CountDownLatch(1);
        var injected = new IllegalStateException("sibling failed");
        var control = new SolveControl() {
            @Override public boolean cancelled() { return stop == Stop.CANCEL && entered.getCount() == 0; }
            @Override public void progress(String stage, double fraction) {}
        };

        var solve = new FutureTask<Void>(() -> {
            try (var backing = ScratchTestAdapter.arcs(dir, PAGE)) {
                int[] geometry = new int[PAGE];
                float[] heights = new float[PAGE];
                geometry[0] = 37;
                heights[0] = -0f;
                heights[PAGE - 1] = Float.intBitsToFloat(0x7fc00001);
                assertTrue(backing.append(0, new int[PAGE], geometry, heights));
                var view = backing.verifiedWindow(0, PAGE);
                assertNotNull(view);
                var read = AdaptiveContactWindow.open(view, PAGE);
                try (var rows = sharedRows(2, control)) {
                    var failure = assertThrows(RuntimeException.class, () -> {
                        try {
                            rows.forTasks(stop == Stop.SIBLING_FAILURE ? 2 : 1, task -> {
                                assertTrue(HydrologyWorkers.isWorker());
                                if (task != 0) {
                                    try {
                                        assertTrue(TestDeadlines.await(entered, 10, TimeUnit.SECONDS));
                                    } catch (InterruptedException unexpected) {
                                        throw new AssertionError(unexpected);
                                    }
                                    throw injected;
                                }
                                // Serialize only native accesses against unmapping, never the
                                // barrier. A missing drain must fail safely even on a slow worker.
                                synchronized (view) {
                                    assertTrue(view.limit() > 0);
                                    assertEquals((37L << 32) | 0x80000000L, read.profile(0));
                                }
                                entered.countDown();
                                for (;;) {
                                    try {
                                        assertTrue(TestDeadlines.await(release, 10, TimeUnit.SECONDS));
                                        break;
                                    } catch (InterruptedException requested) {
                                        interrupted.countDown();
                                    }
                                }
                                synchronized (view) {
                                    assertTrue(view.limit() > 0);
                                    assertEquals(0x7fc00001, read.passBits(PAGE - 1));
                                }
                                finished.countDown();
                            });
                        } finally {
                            // Observe the forTasks boundary before a second close can hide an early return.
                            returned.countDown();
                            assertEquals(0L, finished.getCount(), "The mapped reader still owns the window");
                        }
                    });
                    if (stop != Stop.SIBLING_FAILURE) {
                        assertInstanceOf(CancellationException.class, failure);
                        assertEquals(stop == Stop.INTERRUPT, Thread.currentThread().isInterrupted());
                    } else {
                        assertSame(injected, failure);
                    }
                } finally {
                    synchronized (view) {
                        backing.releaseWindows();
                        assertEquals(0, view.limit()); // Java slice metadata only.
                    }
                }
            }
            return null;
        });
        var coordinator = Thread.ofPlatform().daemon().name("contact-window-coordinator").start(solve);
        try {
            if (stop == Stop.INTERRUPT) {
                TestDeadlines.await(() -> entered.getCount() == 0 || solve.isDone(),
                    10, TimeUnit.SECONDS, "reader enters mapped window");
                if (solve.isDone()) TestDeadlines.get(solve, 10, TimeUnit.SECONDS);
                coordinator.interrupt();
            }
            TestDeadlines.await(() -> returned.getCount() == 0 || solve.isDone()
                    || (interrupted.getCount() == 0 && coordinator.getState() == Thread.State.WAITING),
                10, TimeUnit.SECONDS, "coordinator drains the interrupted reader or returns prematurely");
            assertEquals(0L, interrupted.getCount(), "The active reader did not receive cancellation");
            assertEquals(1L, returned.getCount(), "The batch returned while the reader was blocked");
            assertEquals(1L, finished.getCount());
        } finally {
            release.countDown();
            TestDeadlines.join(coordinator, 10, TimeUnit.SECONDS);
        }
        TestDeadlines.get(solve, 10, TimeUnit.SECONDS);
    }
}
