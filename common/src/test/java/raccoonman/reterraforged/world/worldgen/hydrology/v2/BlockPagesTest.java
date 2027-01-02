package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Face;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Layer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Section;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PackedBlockFactsTest.encoded;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/** The rows of an open landmass must be those of its file, for every position and any number of threads. */
class BlockPagesTest {
    /** Blocks -4096 to 28671 and -512 to 511. */
    static final StoredForm.Header LATTICE = new StoredForm.Header(StoredForm.VERSION, -4096, -512, 64, 512, 16, 63, new ReadParameters());
    private static final int WEST = -4000, EAST = 20_000, NORTH = -70, SOUTH = 70;

    private static BlockFacts read(byte[] bytes, StoredForm.Header lattice) throws IOException {
        var input = FactsInput.open(new ByteArrayInputStream(bytes), bytes.length);
        var facts = BlockFacts.read(input, lattice);
        assertFalse(input.hasRemaining());
        return facts;
    }

    static Column river(int x, int z, int bed, int depth, Section section, long source) {
        return new Column(x, z, bed, bed + depth, WetKind.RIVER, Material.BED_GRAVEL, 1, source, false, source, section, List.of(),
            List.of(new Layer(Material.BED_GRAVEL, source, bed, bed)), true);
    }

    /** One of the kinds that rivers leave beside their water, or one that no solver would make. */
    static Column other(int x, int z, int bed, int kind) {
        return switch (kind) {
            case 0 -> new Column(x, z, bed, NO_Y, WetKind.DRY, Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of());
            case 1 -> new Column(x, z, bed, NO_Y, WetKind.DRY, Material.TALUS, 3, 9, false, NO_KEY, null, List.of(),
                List.of(new Layer(Material.TALUS, 9, bed - 2, bed)), false, true);
            case 2 -> new Column(x, z, bed, bed + 1, WetKind.RIVER, Material.BASE, 0, NO_KEY, true, 50, new Section(NO_Y, bed - 2, -0.0, 3.125),
                List.of(), true);
            // A layer that is not the material of the column, and one that is not as thick as its depth.
            case 3 -> new Column(x, z, bed, bed + 9, WetKind.LAKE, Material.BED_GRAVEL, 2, 7, false, NO_KEY, null, List.of(),
                List.of(new Layer(Material.TALUS, 7, bed, bed)));
            case 4 -> new Column(x, z, bed, bed + 9, WetKind.LAKE, Material.BED_GRAVEL, 2, 7, false, NO_KEY, null, List.of(),
                List.of(new Layer(Material.BED_GRAVEL, 7, bed, bed)));
            case 5 -> new Column(x, z, bed, NO_Y, WetKind.DRY, Material.TERRACE_GRAVEL, 100, Long.MAX_VALUE, false, 17,
                new Section(bed + 5000, bed - 5000, 2.75, Double.MIN_VALUE),
                List.of(new Face(0, bed - 9, bed - 7, Material.TALUS, 7), new Face(0, bed - 3, bed, Material.COLLUVIAL_SLOPE, 3),
                    new Face(3, bed - 1, bed - 1, Material.TERRACE_GRAVEL, Long.MAX_VALUE)),
                List.of(new Layer(Material.TALUS, 7, bed - 8, bed - 6), new Layer(Material.TERRACE_GRAVEL, Long.MAX_VALUE, bed, bed)));
            case 6 -> new Column(x, z, -2_000_000_000, 2_000_000_000, WetKind.SEA, Material.WETLAND_MUD, 1, 5, false, 5,
                new Section(Integer.MAX_VALUE, NO_Y, 0, Double.MAX_VALUE), List.of(new Face(2, NO_Y + 1, -2_000_000_000, Material.TALUS, 0)), List.of());
            default -> new Column(x, z, 2_000_000_000, 2_000_000_001, WetKind.WETLAND, Material.WETLAND_MUD, 63, 5, false, Long.MAX_VALUE, null, List.of());
        };
    }

    /** Rivers with gaps between them, one strip without any row, and now and then a column of another kind. In canonical order. */
    static List<Column> landmass() {
        var random = new Random(5);
        var rows = new ArrayList<Column>();
        for (int z = NORTH; z < SOUTH; z++) {
            if (z >> 5 == 1) continue;
            int bed = 60;
            for (int x = WEST + random.nextInt(40); x < EAST; x += random.nextInt(40) == 0 ? 1 + random.nextInt(900) : 1) {
                bed = Math.clamp(bed + random.nextInt(-1, 2), 40, 300);
                int reach = Math.floorDiv(x, 16);
                rows.add(random.nextInt(50) == 0 ? other(x, z, bed, random.nextInt(random.nextInt(8) + 1))
                    : river(x, z, bed, 2, new Section(bed + 4 >> 3 << 3 | 7, 30, reach * 0.25 + 1024, 0.1 * (z & 3)), 1000 + reach));
            }
        }
        return rows;
    }

    @Test
    void mayWetMatchesPlainPlacementRowsAcrossPageAndStripEdges() throws IOException {
        var form = GateFixtures.flatForm(0, null, 0, 0);
        var columns = new ArrayList<Column>();
        for (int z : new int[]{0, 1, 30, 31, 32, 63, 96, 97, 123, 198, 255}) {
            for (int x : new int[]{0, 1, 30, 31, 32, 63, 99, 127, 193, 255}) {
                columns.add(other(x, z, 70, 0));
            }
        }
        var plain = BlockFacts.of(columns);
        var paged = read(encoded(plain), form.withBlockFacts(plain).header);
        assertInstanceOf(BlockPages.class, paged.columns());
        try (var rows = new FluvialReader(form.withBlockFacts(plain));
             var pages = new FluvialReader(form.withBlockFacts(paged))) {
            int hits = 0;
            for (int i = 0; i < 4096; i++) {
                int x = (i * 37 % 320) - 32, z = (i * 71 % 321) - 32;
                int right = x + (i % 67), bottom = z + (i / 67);
                boolean expected = RiverBounds.mayWet(rows, x, z, right, bottom);
                assertEquals(expected, RiverBounds.mayWet(pages, x, z, right, bottom));
                if (expected) hits++;
            }
            assertTrue(hits > 0 && hits < 4096);
        }
    }

    @Test
    void everyPositionGivesTheStoredColumnOrNone() throws IOException {
        var rows = landmass();
        assertTrue(rows.size() > 2 * BlockSection.Rows.STEP_ROWS, "several batches, " + rows.size());
        var stored = BlockFacts.of(rows).withUnattachedRuns(2, runs -> {
            runs.add(-9, -10, -3);
            runs.add(4, 2, 8);
        });
        byte[] bytes = encoded(stored);
        var facts = read(bytes, LATTICE);
        assertInstanceOf(BlockPages.class, facts.columns());
        assertTrue(facts.bytes() < stored.bytes() / 4, facts.bytes() + " bytes instead of " + stored.bytes());
        facts.requireCompatible(LATTICE);
        assertArrayEquals(bytes, encoded(facts));
        assertTrue(facts.unattachedAt(-4, -9));

        var contact = new BlockPages.Contact();
        int next = 0;
        for (int z = NORTH - 40; z < SOUTH + 40; z++) {
            for (int x = WEST - 100; x < EAST + 100; x++) {
                Column row = next < rows.size() && rows.get(next).x() == x && rows.get(next).z() == z ? rows.get(next++) : null;
                Column found = facts.column(x, z);
                if (row == null ? found != null : !row.equals(found)) fail(found + " instead of " + row + " at " + x + ", " + z);
                contact.read(facts, x, z);
                if (row == null || !row.overridesPlacement()) assertNull(contact.wet);
                else {
                    assertEquals(row.wet(), contact.wet);
                    assertEquals(row.waterTopY(), contact.top);
                    assertEquals(row.geometrySource(), contact.geometry);
                    assertEquals(row.material(), contact.material);
                    assertEquals(row.section() != null, contact.section);
                }
            }
        }
        assertEquals(rows.size(), next);
        for (int x : new int[] {Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertNull(facts.column(x, NORTH));
            assertNull(facts.column(WEST, x));
        }

        // The canonical order, all at once and one by one.
        assertEquals(rows, new ArrayList<>(facts.columns()));
        for (int i = 0; i < rows.size(); i += 997) assertEquals(rows.get(i), facts.columns().get(i));
        assertEquals(rows.getLast(), facts.columns().getLast());
        assertThrows(IndexOutOfBoundsException.class, () -> facts.columns().get(rows.size()));
    }

    /** Four full pages: one shape for all rows, one for each row in two forms, and a mixture. */
    static List<Column> fullPages() {
        var rows = new ArrayList<Column>();
        for (int z = 0; z < 32; z++) {
            for (int x = 0; x < 128; x++) {
                int number = z << 5 | x & 31;
                rows.add(switch (x >> 5) {
                    case 0 -> river(x, z, 70, 1, new Section(80, 60, 1, 1), 4); // No bit for a row.
                    case 1 -> river(x, z, 70 + number, 1, new Section(3000, 60, number, 0), 1000 + number);
                    case 2 -> new Column(x, z, 70, NO_Y, WetKind.DRY, Material.TALUS, 64 + number, 1, false, number, null, List.of(), List.of());
                    default -> number % 2 == 0 ? river(x, z, 70, 1, new Section(80, 60, number, 0), number) : other(x, z, 70, number / 2 % 8);
                });
            }
        }
        return rows;
    }

    @Test
    void aFullPageHoldsOneShapeOrOneForEachRow() throws IOException {
        var rows = fullPages();
        byte[] bytes = encoded(BlockFacts.of(rows));
        var facts = read(bytes, LATTICE);
        for (var row : rows) assertEquals(row, facts.column(row.x(), row.z()));
        assertEquals(rows, new ArrayList<>(facts.columns()));
        assertArrayEquals(bytes, encoded(facts));
    }

    @Test
    void aRowOutsideTheLatticeIsRefusedByTheSameCheck() throws IOException {
        for (int[] place : new int[][] {{-4097, 0}, {28_672, 0}, {0, 512}, {Integer.MIN_VALUE, Integer.MIN_VALUE}, {Integer.MAX_VALUE, Integer.MAX_VALUE}}) {
            byte[] bytes = encoded(BlockFacts.of(List.of(other(1, 1, 70, 0), other(place[0], place[1], 70, 0))));
            var facts = read(bytes, LATTICE);
            assertEquals(2, facts.columns().size());
            var before = assertThrows(IllegalArgumentException.class, () -> read(bytes, null).requireCompatible(LATTICE));
            assertEquals(before.getMessage(), assertThrows(IllegalArgumentException.class, () -> facts.requireCompatible(LATTICE)).getMessage());
            assertThrows(IllegalStateException.class, () -> facts.column(1, 1));
        }
        var corners = read(encoded(BlockFacts.of(List.of(other(-4096, -512, 70, 0), other(28_671, 511, 70, 0)))), LATTICE);
        corners.requireCompatible(LATTICE);
        assertEquals(-4096, corners.column(-4096, -512).x());
        assertEquals(511, corners.column(28_671, 511).z());
    }

    /** What becomes of these bytes: their facts, or the refusal. */
    private static String outcome(byte[] bytes, StoredForm.Header lattice) {
        try {
            var facts = read(bytes, lattice);
            facts.requireCompatible(LATTICE);
            return Arrays.hashCode(encoded(facts)) + " " + new ArrayList<>(facts.columns());
        } catch (IOException | RuntimeException refused) {
            return refused.toString();
        }
    }

    @Test
    void everyDamagedByteIsRefusedAsInTheStoredForm() throws IOException {
        var rows = new ArrayList<Column>();
        for (int kind = 0; kind < 8; kind++) {
            rows.add(other(kind * 40, -1, 70, kind));
            rows.add(river(kind * 40 + 1, -1, 70, 2, new Section(80, 60, 1, 0.5), 4));
        }
        var columns = BlockFacts.of(rows);
        byte[] onlyRuns = encoded(BlockFacts.EMPTY.withUnattachedRuns(1, runs -> runs.add(3, 1, 2)));
        assertArrayEquals(onlyRuns, encoded(read(onlyRuns, LATTICE)));
        int refused = 0, read = 0;
        for (byte[] bytes : List.of(onlyRuns, encoded(columns), encoded(columns.withUnattachedRuns(1, runs -> runs.add(3, 1, 2))))) {
            for (int at = 0; at < bytes.length; at++) {
                for (int value : new int[] {0, 1, 127, 128, 255}) {
                    byte[] damaged = bytes.clone();
                    damaged[at] = (byte) value;
                    String expected = outcome(damaged, null);
                    assertEquals(expected, outcome(damaged, LATTICE), "byte " + at + " is " + value);
                    if (expected.contains("Exception")) refused++;
                    else read++;
                }
            }
            for (int length = 0; length < bytes.length; length += 13) {
                byte[] cut = Arrays.copyOf(bytes, length);
                assertEquals(outcome(cut, null), outcome(cut, LATTICE), "cut at " + length);
            }
        }
        assertTrue(refused > 1000 && read > 1000, refused + " refused, " + read + " read");
    }

    @Test
    void threadsReadTheSameColumnsWhileTheReaderIsClosed() throws Exception {
        var rows = landmass();
        rows.removeIf(row -> row.z() >= 0);
        var stored = BlockFacts.of(rows);
        int nodes = LATTICE.width * LATTICE.height;
        float[] heights = new float[nodes];
        Arrays.fill(heights, 100);
        byte[] flags = new byte[nodes];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var vectors = ChannelVectors.of(new int[] {0}, new float[0], new float[0], new float[0], new float[0], new float[0], new int[0], new int[0],
            new byte[0], new float[0], new int[0], -4096, -512, 1, 1, new int[2], new int[0]);
        var form = new StoredForm(LATTICE, StoredForm.buildTiles(LATTICE, new float[nodes], heights, flags, new short[nodes], new byte[nodes]), vectors);
        var reader = FluvialReader.fromStored(LATTICE, form.source(), vectors, AdaptiveFacts.EMPTY.withBlockFacts(read(encoded(stored), LATTICE)));
        assertInstanceOf(BlockPages.class, reader.adaptiveFacts().blockFacts().columns());

        int threads = 8;
        var begun = new CountDownLatch(threads);
        try (var pool = Executors.newFixedThreadPool(threads)) {
            var scans = new ArrayList<Callable<Integer>>();
            for (int thread = 0; thread < threads; thread++) {
                int first = thread * 11;
                scans.add(() -> {
                    int found = 0;
                    for (int line = 0; line < -NORTH; line++) {
                        int z = NORTH + (first + line) % -NORTH;
                        for (int x = WEST; x < EAST; x++) {
                            Column row = reader.exactColumn(x, z);
                            if (row != null) found++;
                            if (row == null ? stored.column(x, z) != null : !row.equals(stored.column(x, z))) fail(row + " at " + x + ", " + z);
                        }
                        begun.countDown();
                    }
                    return found;
                });
            }
            var results = scans.stream().map(pool::submit).toList();
            begun.await();
            reader.close();
            for (var result : results) assertEquals(rows.size(), result.get());
        }
    }

    @Test
    void anOpenLandmassKeepsItsCoverageWithoutLeaves() {
        var facts = AdaptiveFactsStreamTest.everySection(3, 10);
        for (var whole : List.of(facts, AdaptiveFacts.decode(facts.encode()))) {
            var open = whole.withoutCoverageLeaves();
            var before = whole.coverage();
            var after = open.coverage();
            assertTrue(before.size() > 0);
            assertEquals(List.of(before.size(), before.sampledNodeCount(), before.bounds(), before.profile(), before.coverage()),
                List.of(after.size(), after.sampledNodeCount(), after.bounds(), after.profile(), after.coverage()));
            assertNull(after.exactColumns());
            assertEquals(0, after.bytes());
            assertSame(whole.blockFacts(), open.blockFacts());
            assertSame(whole.lakeShore(), open.lakeShore());
            assertThrows(IllegalStateException.class, () -> after.leaf(0));
            assertThrows(IllegalStateException.class, open::encode);
            assertDoesNotThrow(() -> before.leaf(0));
        }
        assertSame(AdaptiveFacts.EMPTY, AdaptiveFacts.EMPTY.withoutCoverageLeaves());
    }
}
