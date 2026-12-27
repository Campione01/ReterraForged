package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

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

/** The table that keeps a surveyed bed by its numbers, against one that keeps every row in its canonical bytes. */
class DressedRowsTest {
    private static final BlockCompositionAssembly.Lease NONE = BlockCompositionAssembly.Lease.none();
    private static final int ROWS = 5 * 4096 + 77;
    /** The first of the reaches that only TWINS use. */
    private static final int TWIN_REACH = 1000;
    /**
     * Pairs of stations that differ in one value alone: the right extent, the bank, the sign of the left zero, that of the right one.
     * A page of rows compares two stations only when their searches meet, so the first two pairs begin at the same slot. The sign of
     * a zero always keeps them some 500 slots apart. The writer compares neighbours in any case.
     */
    private static final List<Section> TWINS = List.of(
        new Section(94, 5, 2, 0), meeting(TWIN_REACH, new Section(94, 5, 2, 0), k -> new Section(94, 5, 2, 0.1 * k)),
        new Section(94, 5, 2, 3.5), meeting(TWIN_REACH + 1, new Section(94, 5, 2, 3.5), k -> new Section(94 + k, 5, 2, 3.5)),
        new Section(94, 5, 0.0, 3.5), new Section(94, 5, -0.0, 3.5),
        new Section(94, 5, 2, 0.0), new Section(94, 5, 2, -0.0));

    private static Section meeting(int reach, Section first, IntFunction<Section> others) {
        return IntStream.range(1, 1_000_000).mapToObj(others).filter(s -> slot(reach, s) == slot(reach, first)).findFirst().orElseThrow();
    }

    /** Where the search for a station begins in a page of rows. */
    private static int slot(int reach, Section s) {
        return DressedRows.hash(reach, (long) s.bankY() << 32 | s.valleyFloorY(), Double.doubleToRawLongBits(s.leftExtent()),
            Double.doubleToRawLongBits(s.rightExtent())) & 2 * BlockFacts.GROUP_ROWS - 1;
    }

    /**
     * Mostly beds, of stations that come back in the next line and after a long time. Every line begins with the twins and leaves its
     * odd columns out at its end.
     */
    private static List<Column> rows(int length) {
        var rows = new ArrayList<Column>();
        for (int i = 0; i < length; i++) {
            int x = i % 100 < 60 ? i % 100 - 70 : 2 * (i % 100) - 130, z = i / 100 - 90, top = 90 + i % 7;
            if (i % 41 == 7 || i > 9000 && i < 9200) {
                rows.add(new Column(x, z, top, NO_Y, WetKind.DRY, Material.TALUS, 1, i, false, NO_KEY, null, List.of(),
                    List.of(new Layer(Material.TALUS, i, top, top)), false, i % 82 == 7));
                continue;
            }
            int station = i / 500 % 9 * 50 + i % 100 / 4;
            boolean twin = i % 100 < TWINS.size();
            var section = twin ? TWINS.get(i % 100)
                : new Section(top + 4 - i % 7, station % 3, station % 5 == 0 ? -0.0 : station, station % 5 == 1 ? 0.0 : 3.5);
            var faces = i % 53 == 0 ? List.of(new Face(1, top, top, Material.TALUS, 4)) : List.<Face>of();
            rows.add(new Column(x, z, top - i % 7, top + 1 - i % 7, WetKind.RIVER, Material.BASE, 0, NO_KEY, i % 59 == 0,
                twin ? TWIN_REACH + i % 100 / 2 : station / 7, section,
                faces.isEmpty() ? faces : List.of(new Face(1, 80, 81, Material.TALUS, 4)), true));
        }
        return rows;
    }

    /** The same rows, each in its canonical bytes. */
    private static BlockFacts plain(List<Column> original, BlockFacts dressed) {
        var rows = new ArrayList<Column>();
        for (int i = 0; i < original.size(); i++) {
            var row = original.get(i);
            rows.add(row.overridesPlacement() ? dressed.columns().get(i) : SurfaceMaterial.description(row));
        }
        return BlockFacts.fromOrdered(rows, rows.size(), NONE);
    }

    private static void assertSameTable(BlockFacts expected, BlockFacts actual) throws IOException {
        byte[] bytes = PackedBlockFactsTest.encoded(expected);
        assertEquals(bytes.length, actual.encodedBytes());
        assertArrayEquals(bytes, PackedBlockFactsTest.encoded(actual));
        PackedBlockFactsTest.assertRanges(bytes, actual);
        assertEquals(expected.columns(), actual.columns());
        var index = (BlockFacts.ColumnIndex) actual.columns();
        for (int i = 0; i < expected.columns().size(); i++) {
            var row = expected.columns().get(i);
            assertTrue(StoredRowMatch.same(actual.columns, i, row, false));
            assertEquals(row.x(), index.x(i));
            assertEquals(row.z(), index.z(i));
            assertEquals(row.overridesPlacement(), index.overridesPlacement(i));
            assertEquals(row, actual.column(row.x(), row.z()));
            assertEquals(row.solidTopY(), actual.lookup().solidTop(row.x(), row.z()));
            assertEquals(expected.column(row.x() + 1, row.z()), actual.column(row.x() + 1, row.z()));
        }
        assertThrows(IndexOutOfBoundsException.class, () -> actual.columns().get(actual.columns().size()));
        assertThrows(IndexOutOfBoundsException.class, () -> actual.columns().get(-1));
    }

    @Test
    void bedsReadAsTheirFullRows() throws IOException {
        var original = rows(ROWS);
        for (int threads : new int[] {1, 16}) {
            try (var workers = new RowParallel(threads)) {
                var account = new MaterialGroupsTest.Account(workers, true);
                var actual = MaterialGroupsTest.dress(original, account, 0);
                assertInstanceOf(DressedRows.class, actual.columns());
                var expected = plain(original, actual);
                assertSameTable(expected, actual);
                assertEquals(actual.bytes(), account.live().get("block-material"));
                // Four pages of the smaller table are never full: other rows, their offsets, beds and stations.
                assertTrue(2 * actual.bytes() < expected.bytes(), actual.bytes() + " of " + expected.bytes());
                assertTrue(actual.canShareMaterial() && actual.addressable());
            }
        }
    }

    @Test
    void additionsAndPromotionsMergeIntoTheSameRows() throws IOException {
        var original = rows(ROWS);
        try (var workers = new RowParallel(16)) {
            var account = new MaterialGroupsTest.Account(workers, true);
            var dressed = MaterialGroupsTest.dress(original, account, 0);
            var expected = merged(plain(original, dressed), NONE);
            var actual = merged(dressed, account);
            assertSameTable(expected, actual);
            assertEquals(actual.bytes(), account.live().get("block-material"));
            assertTrue(actual.addressable());
            assertFalse(actual.canShareMaterial());
        }
    }

    /** Fills the gaps of every other line, and lets rows of all kinds override their placement. */
    private static BlockFacts merged(BlockFacts input, BlockCompositionAssembly.Lease lease) {
        var rows = input.columns();
        int additions = 0;
        for (var row : rows) if (isGap(row)) additions++;
        try (var merge = new PageMerge(input, rows.size() + additions, lease)) {
            for (int i = 0; i < rows.size(); i++) {
                var row = rows.get(i);
                merge.keep(i, i % 9 == 0 || i > 6000 && i < 6100);
                if (isGap(row)) merge.insert(new Column(row.x() + 1, row.z(), 70, 71, WetKind.LAKE, Material.BASE, 0, NO_KEY, false, NO_KEY,
                    null, List.of()));
            }
            return merge.finish();
        }
    }

    private static boolean isGap(Column row) { return row.x() >= -10 && row.x() < 60 && (row.z() & 1) == 0; }

    @Test
    void aTableWithoutABedKeepsTheCanonicalBytes() throws IOException {
        var original = new ArrayList<Column>();
        for (var row : rows(9000)) if (row.section() == null || !row.faces().isEmpty()) original.add(row);
        try (var workers = new RowParallel(16)) {
            var account = new MaterialGroupsTest.Account(workers, true);
            var actual = MaterialGroupsTest.dress(original, account, 0);
            assertFalse(actual.columns() instanceof DressedRows);
            assertSameTable(plain(original, actual), actual);
            assertEquals(actual.bytes(), account.live().get("block-material"));
        }
    }

    @Test
    void onlyTheGeometryPageWithASectionNeedsOffsets() throws IOException {
        int page = BlockFacts.PAGE_ROWS;
        var rows = new ArrayList<Column>();
        for (int x = 0; x < page + 100; x++) {
            if (x == page + 70) {
                rows.add(new Column(x, 0, 80, 81, WetKind.RIVER, Material.BED_GRAVEL, 1, 7, false, 7,
                    new Section(84, 78, 2, 3), List.of()));
            } else {
                rows.add(new Column(x, 0, 80, NO_Y, WetKind.DRY, Material.ALLUVIAL_PLAIN, 1, GeometryRows.LOCAL_SURFACE,
                    false, NO_KEY, null, List.of(), List.of(), false, true));
            }
        }
        var expected = BlockFacts.fromOrdered(rows, rows.size(), NONE);
        var account = new MaterialGroupsTest.Account(null, false);
        try (var writer = new DressedRows.Writer(rows.size(), account, true)) {
            rows.forEach(writer::geometry);
            var actual = writer.finish();
            assertSameTable(expected, actual);
            assertEquals(BlockCompositionAssembly.Lease.array((long) Integer.BYTES * (page + 1)), expected.bytes() - actual.bytes());
            assertEquals(actual.bytes(), account.live().get("block-material"));
        }
    }

    @Test
    void aDeniedReservationReturnsAllOthers() {
        var original = rows(ROWS);
        for (int threads : new int[] {1, 16}) {
            try (var workers = new RowParallel(threads)) {
                var all = new MaterialGroupsTest.Account(workers, true);
                MaterialGroupsTest.dress(original, all, 0);
                for (int denied = 1; denied <= all.grants; denied++) {
                    var account = new MaterialGroupsTest.Account(workers, true);
                    account.denyAt = denied;
                    var failure = assertThrows(IllegalStateException.class, () -> MaterialGroupsTest.dress(original, account, 0));
                    assertEquals("denied", failure.getMessage());
                    // The segment belongs to the survey, which outlives the attempt.
                    assertEquals(Set.of("material-cache"), account.live().keySet());
                }
            }
        }
    }
}
