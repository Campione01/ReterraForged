package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Face;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Layer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Section;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/** The material segment written and described in groups by workers, against the same rows taken one by one. */
class MaterialGroupsTest {
    private static final int SIDE = 128, GROUP = BlockFacts.GROUP_ROWS;
    private static final Round6Contracts.Quantizer LEVELS = new Round6Contracts.Quantizer() {
        @Override public int solidTopY(double ground) { return (int) Math.floor(ground); }
        @Override public int waterTopY(double water) { return (int) Math.floor(water); }
    };

    @Test
    void theSegmentHoldsTheRowsOfTheResidentTable() throws IOException {
        try (var active = ExactProfileAssembly.compile(wideRiver(), new Account(null, false), LEVELS, SolveControl.NONE).columns()) {
            assertTrue(active.size() > 5 * GROUP, "active rows " + active.size());
            var plans = new ArrayList<List<Column>>();
            plans.add(List.of());
            // An edit on both sides of a group border, one that replaces a row and one that is new.
            plans.add(List.of(dry(active.key(GROUP), 2), dry(active.key(2 * GROUP - 1), 1), dry(active.key(0) - 1, 2),
                dry(active.key(active.size() - 1) + 1, 0)));
            // Groups of edits without a row of the river between them, too wide for the usual number of groups in one write.
            var behind = new ArrayList<Column>();
            for (int i = 0; i < 7 * GROUP + 5; i++) behind.add(dry(BlockWindow.key(i % 100, 500 + i / 100), 2));
            plans.add(behind);
            var random = new Random(7);
            var mixed = new ArrayList<Column>();
            for (int i = 0; i < 6000; i++) mixed.add(dry(BlockWindow.key(random.nextInt(SIDE), random.nextInt(SIDE)), i % 3));
            plans.add(mixed);
            for (var edits : plans) {
                try (var rows = new BlockCompositionAssembly.Rows(active, BlockCompositionAssembly.Lease.none())) {
                    for (var edit : edits) rows.put(BlockWindow.key(edit.x(), edit.z()), edit);
                    var expected = BlockFacts.fromOrdered(rows, rows.size, BlockCompositionAssembly.Lease.none());
                    byte[] bytes = PackedBlockFactsTest.encoded(expected);
                    for (int threads : new int[] {1, 16}) {
                        try (var workers = new RowParallel(threads)) {
                            var account = new Account(workers, true);
                            var actual = CompositionRows.pack(rows, account);
                            var view = assertInstanceOf(BlockFacts.MaterialView.class, actual.columns());
                            assertEquals(1, account.asked);
                            assertEquals(bytes.length - Integer.BYTES, account.segment.length);
                            for (int count : account.written) assertEquals(1, count, "every byte is written once");
                            assertArrayEquals(bytes, PackedBlockFactsTest.encoded(actual));
                            assertEquals(expected.columns(), actual.columns());
                            for (var column : expected.columns()) {
                                assertEquals(column.solidTopY(), actual.lookup().solidTop(column.x(), column.z()));
                            }
                            assertEquals(Map.of("material-cache", BlockFacts.materialCacheBytes(rows.size)), account.live());
                            assertTrue(account.peak < expected.bytes() + BlockFacts.materialCacheBytes(rows.size));
                            view.release(account);
                            assertEquals(Map.of(), account.live());
                        }
                    }
                }
            }
        }
    }

    @Test
    void aWideRowOrALeaseWithoutASegmentLeavesTheTableResident() throws IOException {
        try (var active = ExactProfileAssembly.compile(wideRiver(), new Account(null, false), LEVELS, SolveControl.NONE).columns();
             var workers = new RowParallel(4)) {
            for (boolean wide : new boolean[] {false, true}) {
                try (var rows = new BlockCompositionAssembly.Rows(active, BlockCompositionAssembly.Lease.none())) {
                    var layers = new ArrayList<Layer>();
                    for (int y = 0; y < 13; y++) layers.add(new Layer(Material.TALUS, y, 2 * y, 2 * y));
                    if (wide) rows.put(BlockWindow.key(3, 900), new Column(3, 900, 24, NO_Y, WetKind.DRY, Material.TALUS, 1, 12,
                        false, NO_KEY, null, List.of(), layers));
                    var expected = BlockFacts.fromOrdered(rows, rows.size, BlockCompositionAssembly.Lease.none());
                    var account = new Account(workers, wide);
                    var actual = CompositionRows.pack(rows, account);
                    assertFalse(actual.columns() instanceof BlockFacts.MaterialView);
                    assertEquals(wide ? 0 : 1, account.asked);
                    assertArrayEquals(PackedBlockFactsTest.encoded(expected), PackedBlockFactsTest.encoded(actual));
                    assertEquals(Map.of("block-columns", actual.bytes()), account.live());
                }
            }
        }
    }

    @Test
    void aFailedWriteReturnsTheRoomOfTheTable() {
        try (var active = ExactProfileAssembly.compile(wideRiver(), new Account(null, false), LEVELS, SolveControl.NONE).columns();
             var rows = new BlockCompositionAssembly.Rows(active, BlockCompositionAssembly.Lease.none())) {
            for (int threads : new int[] {1, 16}) {
                try (var workers = new RowParallel(threads)) {
                    var account = new Account(workers, true);
                    account.failAt = 2;
                    assertEquals("no room", assertThrows(IllegalStateException.class, () -> CompositionRows.pack(rows, account)).getMessage());
                    assertEquals(Map.of(), account.live());
                }
            }
        }
    }

    @Test
    void describedGroupsKeepTheRowsAndEveryCallOfTheOrderedWalk() throws IOException {
        for (int length : new int[] {40 * GROUP - 7, 7 * GROUP}) {
            var original = surveyed(length);
            // The rows of the ordered walk come from the same segment, which offers no transfer to workers.
            var ordered = new Account(null, true);
            var expected = dress(original, ordered, 0);
            byte[] bytes = PackedBlockFactsTest.encoded(expected);
            assertTrue(ordered.events.contains("check") && ordered.events.stream().anyMatch(e -> e.startsWith("height")));
            for (int threads : new int[] {2, 16}) {
                try (var workers = new RowParallel(threads)) {
                    var account = new Account(workers, true);
                    var actual = dress(original, account, 0);
                    assertTrue(account.sharedReads.get() > 0, "the workers read groups");
                    assertArrayEquals(bytes, PackedBlockFactsTest.encoded(actual));
                    assertEquals(expected.columns(), actual.columns());
                    assertEquals(ordered.events, account.events);
                    assertEquals(ordered.live(), account.live());
                    assertEquals(ordered.peak, account.peak, "the described groups lie in the pages of the cache");
                }
            }
        }
    }

    @Test
    void aCancelledWalkOverDescribedGroupsStopsAtTheSameCall() {
        var original = surveyed(23 * GROUP);
        for (int stop : new int[] {1, 2, 14, 22}) {
            var ordered = new Account(null, true);
            assertThrows(CancellationException.class, () -> dress(original, ordered, stop));
            try (var workers = new RowParallel(16)) {
                var account = new Account(workers, true);
                assertThrows(CancellationException.class, () -> dress(original, account, stop));
                assertEquals(ordered.events, account.events);
                assertEquals(ordered.live(), account.live());
            }
        }
    }

    /** Beds with and without spans, deposits, and placed rows alone, in runs and at the borders of groups. */
    private static List<Column> surveyed(int length) {
        var rows = new ArrayList<Column>();
        var random = new Random(3);
        for (int i = 0; i < length; i++) {
            int x = i % 300 - 120, z = i / 300 - 120, top = 90 + i % 7, group = i / GROUP, at = i % GROUP;
            boolean placed = group == 2 || at == 0 && group % 3 == 0 || at == GROUP - 1 && group % 4 == 0 || random.nextInt(400) == 0;
            // One group is too wide to be described in its own page.
            boolean wide = group == 21;
            if (placed || !wide && i % 5 == 0) {
                rows.add(new Column(x, z, top, NO_Y, WetKind.DRY, Material.TALUS, 1, i, false, NO_KEY, null, List.of(),
                    List.of(new Layer(Material.TALUS, i, top, top)), false, !placed));
                continue;
            }
            var faces = new ArrayList<Face>();
            for (int k = 0; k < (wide ? 8 : i % 3); k++) faces.add(new Face(k / 2, top - 4 + k % 2, top - 4 + k % 2, Material.TALUS, i));
            var layers = List.of(new Layer(Material.TALUS, i, top - 2, top - 1), new Layer(Material.BED_GRAVEL, 4, top, top));
            rows.add(new Column(x, z, top, top + 1, WetKind.RIVER, Material.BASE, 0, NO_KEY, i % 11 == 0, i,
                new Section(top + 4, top - 3, i + 0.25, -0.0), faces, !wide && i % 2 == 0 ? layers : List.of(), true));
        }
        return rows;
    }

    /** Dresses the rows from their segment. The control cancels at this check, or never at 0. */
    static BlockFacts dress(List<Column> rows, Account account, int cancelAt) {
        var checks = new AtomicInteger();
        var control = new SolveControl() {
            @Override public boolean cancelled() {
                account.events.add("check");
                return checks.incrementAndGet() == cancelAt;
            }

            @Override public void progress(String stage, double fraction) {}
        };
        return PackedBlockFactsTest.dressOrdered(rows, account, account, (form, state, input, base, quantizer, ignored) -> {
            assertInstanceOf(BlockFacts.MaterialView.class, input);
            account.events.clear();
            return SurfaceMaterial.finish(form, state, input, base, quantizer, control);
        });
    }

    private static Column dry(long key, int layers) {
        int top = 100;
        var spans = new ArrayList<Layer>();
        for (int i = 0; i < layers; i++) spans.add(new Layer(Material.TALUS, i, top - layers + 1 + i, top - layers + 1 + i));
        return new Column(BlockWindow.x(key), BlockWindow.z(key), top, NO_Y, WetKind.DRY, Material.TALUS, 1, 5, false, NO_KEY, null,
            List.of(), spans);
    }

    /** One straight reach that is wide enough for several groups of rows. */
    private static StoredForm wideRiver() {
        var read = new ReadParameters();
        read.c4Hydraulics = true;
        read.sideReach = 0;
        read.freeboard = 2;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 1, SIDE, SIDE, 63, read);
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null, null, new byte[flags.length], null);
        float[] x = {8, 120}, z = {64, 64};
        int cells = SIDE / ChannelVectors.INDEX_CELL;
        int[] starts = new int[cells * cells + 1];
        for (int i = 0; i < cells * cells; i++) starts[i + 1] = i + 1;
        var vectors = ChannelVectors.of(new int[] {0, 2}, x, z, new float[] {80, 80}, new float[] {4, 4}, new float[] {64, 64},
            new int[] {1}, new int[] {-1}, new byte[] {ChannelVectors.END_JOIN}, new float[0], new int[0], 0, 0, cells, cells,
            starts, new int[cells * cells]);
        var active = List.of(new LandformFacts.ActivePiece(0, 0, 0, 0, 0, 0, 1, 0, 112));
        var runs = List.of(new LandformFacts.ValleyRun(0, 0, 0, 0, 112, Round6Contracts.Valley.CANYON));
        var entries = List.of(new PointMembershipIndex.Entry(Round6Contracts.Membership.VALLEY, 0, 0,
            new PointMembershipIndex.Band(x[0], z[0], x[1], z[1], 40, 40)));
        return new StoredForm(header, new StoredForm.Tile[] {tile}, vectors)
            .withLandformFacts(LandformFacts.of(List.of(), runs, entries, active));
    }

    /** A publication of one flat surface with its segment in memory. */
    static final class Account implements PublicationSurvey, BlockCompositionAssembly.MaterialPlan, BlockFacts.MaterialLease {
        final RowParallel workers;
        final boolean spilled;
        final AtomicInteger writes = new AtomicInteger(), sharedReads = new AtomicInteger();
        /** Heights, requests and releases of memory in their order. */
        final List<String> events = new ArrayList<>();
        private final Map<String, Long> parts = new ConcurrentHashMap<>();
        private final Thread coordinator = Thread.currentThread();
        byte[] segment;
        int[] written;
        int asked, failAt, denyAt, grants;
        long peak;

        Account(RowParallel workers, boolean spilled) {
            this.workers = workers;
            this.spilled = spilled;
        }

        Map<String, Long> live() {
            var live = new java.util.HashMap<>(parts);
            live.values().removeIf(bytes -> bytes == 0);
            return live;
        }

        @Override public BlockFacts.Segment materialSegment(long bytes) {
            asked++;
            if (!spilled) return null;
            segment = new byte[Math.toIntExact(bytes)];
            written = new int[segment.length];
            return new Bytes(true);
        }

        @Override public RowParallel materialWorkers() { return workers; }

        private final class Bytes implements BlockFacts.Segment {
            private final boolean single;

            Bytes(boolean single) { this.single = single; }

            @Override public void write(long offset, ByteBuffer source) {
                if (single) assertSame(coordinator, Thread.currentThread());
                if (writes.incrementAndGet() == failAt) throw new IllegalStateException("no room");
                int count = source.remaining();
                source.get(segment, (int) offset, count);
                for (int i = 0; i < count; i++) written[(int) offset + i]++;
            }

            @Override public void read(long offset, ByteBuffer destination) {
                if (single) assertSame(coordinator, Thread.currentThread());
                else sharedReads.incrementAndGet();
                destination.put(segment, (int) offset, destination.remaining());
            }

            @Override public BlockFacts.Segment shared() {
                assertSame(coordinator, Thread.currentThread());
                return new Bytes(false);
            }
        }

        @Override public void reserveRequired(String part, long bytes) {
            assertSame(coordinator, Thread.currentThread());
            events.add("reserve " + part + " " + bytes);
            if (part.equals("block-material") && ++grants == denyAt) throw new IllegalStateException("denied");
        }

        @Override public void allocated(String part, long bytes) {
            assertSame(coordinator, Thread.currentThread());
            events.add("allocated " + part + " " + bytes);
            parts.merge(part, bytes, Long::sum);
            peak = Math.max(peak, parts.values().stream().mapToLong(Long::longValue).sum());
        }

        @Override public void retire(String part, long bytes) {
            assertSame(coordinator, Thread.currentThread());
            events.add("retire " + part + " " + bytes);
            assertTrue(parts.merge(part, -bytes, Long::sum) >= 0, part);
        }

        @Override public double height(int x, int z) {
            events.add("height " + x + " " + z);
            return 96;
        }

        @Override public boolean finiteHeight(int x, int z) { return true; }
        @Override public void materialColumns(List<Column> columns) {}
        @Override public boolean reserve(long bytes) { return true; }
        @Override public void request(int x, int z) {}
        @Override public void prepare() {}
        @Override public void stage(String name) {}
    }
}
