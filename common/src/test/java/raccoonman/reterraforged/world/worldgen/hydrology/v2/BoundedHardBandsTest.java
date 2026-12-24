package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceMaterial.Layer;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

class BoundedHardBandsTest {
    private static final long WALL = 0x1122334455667788L;

    @Test
    void scratchCreditsOnlyArraysAcrossGrowthResetAndRefusal() {
        var ledger = new Ledger();
        try (var scratch = new SurfaceMaterial.Scratch(ledger)) {
            ledger.check(6224, 48); // Contacts only, no hard-band buffer yet.
            var layer = new Layer(Material.TALUS, 3, 0, 2);
            for (int i = 0; i < 4; i++) scratch.add(layer);
            ledger.check(7200, 48 + 64 + 96 + 112); // Input, ranked and endpoint arrays.
            scratch.add(layer);
            assertEquals(7200 + 1904, ledger.peak, "both partitions reserved during the copy");
            ledger.check(6224 + 1904, 48 + 96 + 160 + 176);
            scratch.reset();
            for (int i = 0; i < 8; i++) scratch.add(layer);
            ledger.deny = ledger.grants + 1;
            assertThrows(CancellationException.class, () -> scratch.add(layer));
            assertEquals(8, scratch.size());
            assertEquals(3, ledger.allocations);
            ledger.check(6224 + 1904, 48 + 96 + 160 + 176);
        }
        ledger.check(0, 0);
    }

    @Test
    void exactly64And65HardRunsMatchLegacyLayersFacesAndWireBytes() throws IOException {
        // The last two hard intervals are [492,501] and [504,505]. Cover hides just the latter.
        int[] neighbors = {0, 131, 321, 497};
        var buffered = new Gorge(505, neighbors, 4, 0, 2, 0.5, List.of());
        var replayed = new Gorge(505, neighbors, 0, 0, 2, 0.5, List.of());
        var expected = List.of(buffered.legacy(0), replayed.legacy(1), buffered.legacy(2));
        assertEquals(64, expected.getFirst().layers().size());
        assertEquals(Material.BASE, expected.getFirst().material());
        assertEquals(65, expected.get(1).layers().size());
        assertEquals(2, expected.get(1).materialDepth());
        var checks = new Checks();
        var ledger = new Ledger();
        try (var scratch = new SurfaceMaterial.Scratch(ledger);
             var rows = new BlockFacts.Packer(3, Lease.none(), "block-material")) {
            buffered.pack(0, scratch, rows, checks);
            assertEquals(1, checks.calls, "64 runs fit the first scan");
            ledger.check(6224, 48 + 544);
            replayed.pack(1, scratch, rows, checks);
            assertEquals(7, checks.calls, "65 runs require a count, four faces and vertical replay");
            buffered.pack(2, scratch, rows, checks);
            assertEquals(8, checks.calls);
            ledger.check(6224, 48 + 544);
            assertEquals(2, ledger.allocations, "one contact array and one reusable buffer");
            assertEquivalent(expected, rows.finish());
        }
        ledger.check(0, 0);
    }

    @Test
    void longSpanMatchesLegacyBytesAndClipsAllSides() throws IOException {
        int top = 32_768;
        var longRow = new Gorge(top, new int[] {-32_768, -31_706, 127, top - 2}, 2.000001,
            Math.nextUp(1.0 + 6.0e-9), 6.0, 0.528718552, List.of(
                new Layer(Material.ALLUVIAL_PLAIN, Long.MAX_VALUE, -32_771, top),
                new Layer(Material.TALUS, 17, 501, top),
                new Layer(Material.TERRACE_GRAVEL, 2, top - 6, top)));
        var single = new Gorge(512, new int[] {0, NO_Y, 511, 512}, 0, 0, 6, 1, List.of());
        var expected = List.of(longRow.legacy(0), single.legacy(1), longRow.legacy(2));
        assertTrue(expected.getFirst().layers().size() > 4096);
        assertEquals(1, expected.get(1).layers().size());
        var checks = new Checks();
        var ledger = new Ledger();
        try (var scratch = new SurfaceMaterial.Scratch(ledger);
             var rows = new BlockFacts.Packer(3, Lease.none(), "block-material")) {
            longRow.pack(0, scratch, rows, checks);
            assertEquals(6 * 255, checks.calls, "count, four clipped faces, then vertical");
            single.pack(1, scratch, rows, checks);
            assertEquals(6 * 255 + 2, checks.calls, "a single run needs just one scan");
            longRow.pack(2, scratch, rows, checks);
            assertEquals(7200, scratch.bytes());
            assertEquals(7200, ledger.peak);
            assertEquals(2, ledger.grants, "no new scratch reservations for later columns");
            ledger.check(7200, 48 + 272 + 544);
            assertEquals(3, ledger.allocations);
            var actual = rows.finish();
            var south = actual.columns().getFirst().faces().getLast();
            assertEquals(3, south.side());
            assertEquals(top - 1, south.bottomY());
            assertEquivalent(expected, actual);
        }
        ledger.check(0, 0);
    }

    @Test
    void tinyAndExtremeColumnsPreserveRankMergingAndEmptyRuns() throws IOException {
        int max = Integer.MAX_VALUE;
        var fixtures = List.of(
            new Gorge(10, new int[] {NO_Y, 4, 8, 10}, 0.75, 0, 6, 1, List.of(
                new Layer(Material.ALLUVIAL_PLAIN, 1, -8, 10),
                new Layer(Material.BEDROCK_GORGE_WALL, WALL, 3, 5),
                new Layer(Material.BEDROCK_GORGE_WALL, WALL - 1, 7, 7),
                new Layer(Material.BEDROCK_GORGE_WALL, WALL + 1, 8, 9),
                new Layer(Material.TALUS, 3, 8, 10),
                new Layer(Material.BED_GRAVEL, 4, 1, 10))),
            new Gorge(-8, new int[] {-9, -8, NO_Y, -9}, 0, -0.25, 0.5, 1, List.of()),
            new Gorge(30, new int[] {NO_Y, 30, 31, NO_Y}, 0, 0, 6, 1,
                List.of(new Layer(Material.BEDROCK_GORGE_WALL, WALL, 29, 30))),
            new Gorge(10, new int[] {8, 10, NO_Y, NO_Y}, 1.0001, 0, 6, 1, List.of()),
            new Gorge(max, new int[] {max - 20, NO_Y, max, max - 1}, 0.125, 0, 6, 1,
                List.of(new Layer(Material.ALLUVIAL_PLAIN, 7, NO_Y + 1, max))),
            new Gorge(max, new int[] {max, max - 1, NO_Y, max - 2}, 0, 0, 6, 1, List.of()),
            new Gorge(NO_Y + 7, new int[] {NO_Y + 1, NO_Y, NO_Y + 2, NO_Y + 7}, 0, 0, 6, 1, List.of()),
            new Gorge(512, new int[] {NO_Y, -512, 512, 1}, 3.5, -0.37, 0.625, 0.5,
                List.of(new Layer(Material.TALUS, 7, -699, -690))));
        var expected = new ArrayList<BlockFacts.Column>();
        try (var scratch = new SurfaceMaterial.Scratch(Lease.none());
             var rows = new BlockFacts.Packer(fixtures.size(), Lease.none(), "block-material")) {
            for (int i = 0; i < fixtures.size(); i++) {
                var fixture = fixtures.get(i);
                expected.add(fixture.legacy(i));
                fixture.pack(i, scratch, rows, SolveControl.NONE);
            }
            assertEquals(List.of(new BlockFacts.Layer(Material.ALLUVIAL_PLAIN, 1, -8, 2),
                new BlockFacts.Layer(Material.BEDROCK_GORGE_WALL, WALL, 3, 6),
                new BlockFacts.Layer(Material.BEDROCK_GORGE_WALL, WALL - 1, 7, 7),
                new BlockFacts.Layer(Material.BEDROCK_GORGE_WALL, WALL, 8, 9),
                new BlockFacts.Layer(Material.TALUS, 3, 10, 10)), expected.getFirst().layers());
            assertTrue(expected.get(2).layers().isEmpty());
            assertTrue(expected.get(3).layers().isEmpty());
            assertEquals(1, expected.get(4).materialDepth());
            assertTrue(expected.getLast().layers().size() > 64);
            assertEquivalent(expected, rows.finish());
        }
    }

    @Test
    void cancellationDuringReplayReleasesScratchAndOutput() {
        var fixture = new Gorge(8192, new int[] {0, NO_Y, NO_Y, NO_Y}, 0, 0, 6, 0.5, List.of());
        var checks = new Checks();
        checks.stop = 33; // The first 32 checks cover the count, then the row header is written.
        var scratchLease = new Ledger();
        var outputLease = new Ledger();
        assertThrows(CancellationException.class, () -> {
            try (var scratch = new SurfaceMaterial.Scratch(scratchLease);
                 var rows = new BlockFacts.Packer(1, outputLease, "block-material")) {
                fixture.pack(0, scratch, rows, checks);
            }
        });
        assertEquals(33, checks.calls);
        assertTrue(outputLease.grants >= 3, "output directory, index and first byte page");
        outputLease.check(0, 0);
        scratchLease.check(0, 0);
    }

    private record Gorge(int top, int[] neighbors, double cover, double phase, double thickness, double share,
                         List<Layer> ordinary) {
        private BlockFacts.Column row(int x) {
            return new BlockFacts.Column(x, -5, top, NO_Y, WetKind.DRY, Material.BASE, 0, NO_KEY, false,
                Long.MAX_VALUE, new BlockFacts.Section(11, 7, -0.0, 3.75), List.of());
        }

        void pack(int x, SurfaceMaterial.Scratch scratch, BlockFacts.Packer rows, SolveControl control) {
            scratch.reset();
            scratch.addAll(ordinary);
            System.arraycopy(neighbors, 0, scratch.cardinal, 0, 4);
            var column = new SurfaceMaterial.Column(top, NO_Y, WetKind.DRY, true, false);
            scratch.dressGorge(rows, row(x), column, cover, WALL, phase, thickness, share, control);
        }

        // 4762d9fa materialized every hard run, then partitioned the column and each face separately.
        BlockFacts.Column legacy(int x) {
            var all = new ArrayList<>(ordinary);
            int contact = top;
            for (int y : neighbors) if (y != NO_Y) contact = Math.min(contact, y);
            long rockTop = (long) top - (long) Math.ceil(cover);
            long start = NO_Y;
            for (long y = (long) contact + 1; y <= rockTop; y++) {
                boolean hard = legacyHard(y);
                if (hard && start == NO_Y) start = y;
                if (!hard && start != NO_Y) {
                    all.add(new Layer(Material.BEDROCK_GORGE_WALL, WALL, (int) start, (int) (y - 1)));
                    start = NO_Y;
                }
            }
            if (start != NO_Y) all.add(new Layer(Material.BEDROCK_GORGE_WALL, WALL, (int) start, (int) rockTop));
            // These fixtures are dry active gorges without a bare bed.
            var eligible = new ArrayList<Layer>();
            int lowest = top;
            for (var layer : all) {
                if (layer.bottomY() > top || !permitted(layer.material(), contact < top)) continue;
                lowest = Math.min(lowest, layer.bottomY());
                eligible.add(layer);
            }
            var surface = winner(eligible, top);
            var vertical = spans(lowest, top, eligible);
            int depth = surface == null ? 0 : Math.toIntExact((long) top - vertical.getLast().bottomY() + 1);
            var faces = new ArrayList<BlockFacts.Face>();
            for (int side = 0; side < 4; side++) {
                int ground = neighbors[side];
                if (ground == NO_Y || ground >= top) continue;
                for (var span : spans(ground + 1, top, eligible)) {
                    faces.add(new BlockFacts.Face(side, span.bottomY(), span.topY(), span.material(), span.source()));
                }
            }
            var original = row(x);
            return new BlockFacts.Column(x, original.z(), top, NO_Y, WetKind.DRY,
                surface == null ? Material.BASE : surface.material(), depth, surface == null ? NO_KEY : surface.source(),
                false, original.geometrySource(), original.section(), faces, vertical);
        }

        private boolean legacyHard(long y) {
            if (share <= 0) return false;
            if (share >= 1) return true;
            long layer = (long) Math.floor((y - phase) / thickness + 1.0e-9);
            long h = layer * 0x9e3779b97f4a7c15L + 0xd1b54a32d192ed03L;
            h = (h ^ (h >>> 30)) * 0xbf58476d1ce4e5b9L;
            h = (h ^ (h >>> 27)) * 0x94d049bb133111ebL;
            h ^= h >>> 31;
            return (h >>> 11) * 0x1.0p-53 < share;
        }

        private static boolean permitted(Material kind, boolean exposed) {
            return switch (kind) {
                case BED_GRAVEL, WETLAND_MUD, BASE -> false;
                case BEDROCK_GORGE_WALL -> exposed;
                case TERRACE_GRAVEL, OXBOW_WETLAND, DRY_PALEOCHANNEL, TALUS, ALLUVIAL_PLAIN, COLLUVIAL_SLOPE -> true;
            };
        }

        private static int rank(Material material) {
            return switch (material) {
                case BED_GRAVEL -> 0;
                case WETLAND_MUD -> 1;
                case BEDROCK_GORGE_WALL -> 2;
                case TERRACE_GRAVEL -> 3;
                case OXBOW_WETLAND -> 4;
                case DRY_PALEOCHANNEL -> 5;
                case TALUS -> 6;
                case ALLUVIAL_PLAIN -> 7;
                case COLLUVIAL_SLOPE -> 8;
                case BASE -> 9;
            };
        }

        private static Layer winner(List<Layer> layers, int y) {
            Layer best = null;
            for (var layer : layers) {
                if (y < layer.bottomY() || y > layer.topY()) continue;
                if (best == null || rank(layer.material()) < rank(best.material())
                    || (layer.material() == best.material() && layer.source() < best.source())) best = layer;
            }
            return best;
        }

        private static List<BlockFacts.Layer> spans(int from, int to, List<Layer> layers) {
            long[] endpoints = new long[2 * layers.size() + 2];
            long end = (long) to + 1;
            int n = 0;
            endpoints[n++] = from;
            endpoints[n++] = end;
            for (var layer : layers) {
                if (layer.topY() < from || layer.bottomY() > to) continue;
                endpoints[n++] = Math.max(layer.bottomY(), from);
                endpoints[n++] = Math.min((long) layer.topY() + 1, end);
            }
            Arrays.sort(endpoints, 0, n);
            var result = new ArrayList<BlockFacts.Layer>();
            for (int i = 1; i < n; i++) {
                if (endpoints[i] == endpoints[i - 1]) continue;
                int start = Math.toIntExact(endpoints[i - 1]);
                var best = winner(layers, start);
                if (best == null) continue;
                int last = Math.toIntExact(endpoints[i] - 1);
                if (!result.isEmpty()) {
                    var before = result.getLast();
                    if ((long) before.topY() + 1 == start && before.material() == best.material()
                            && before.source() == best.source()) {
                        start = before.bottomY();
                        result.removeLast();
                    }
                }
                result.add(new BlockFacts.Layer(best.material(), best.source(), start, last));
            }
            return result;
        }
    }

    private static void assertEquivalent(List<BlockFacts.Column> expected, BlockFacts actual) throws IOException {
        assertArrayEquals(PackedBlockFactsTest.legacy(expected), PackedBlockFactsTest.encoded(actual));
        assertEquals(expected, actual.columns());
    }

    private static final class Checks implements SolveControl {
        private int calls, stop = -1;

        @Override public boolean cancelled() { return ++calls == stop; }
        @Override public void progress(String stage, double fraction) {}
    }

    private static final class Ledger implements Lease {
        private int grants, allocations, deny = -1;
        private long reserved, live, peak;

        void check(long capacity, long arrays) {
            assertEquals(capacity, reserved);
            assertEquals(arrays, live);
        }

        @Override public void reserveRequired(String part, long bytes) {
            if (grants + 1 == deny) throw new CancellationException();
            reserved += bytes;
            peak = Math.max(peak, reserved);
            grants++;
        }
        @Override public void allocated(String part, long bytes) {
            assertTrue(bytes > 0 && bytes <= reserved - live);
            live += bytes;
            allocations++;
        }
        @Override public void releaseReserved(String part, long bytes) {
            assertTrue(bytes > 0 && bytes <= reserved - live);
            reserved -= bytes;
        }
        @Override public void retire(String part, long bytes) {
            assertTrue(bytes > 0 && bytes <= live);
            live -= bytes;
            reserved -= bytes;
        }
    }
}
