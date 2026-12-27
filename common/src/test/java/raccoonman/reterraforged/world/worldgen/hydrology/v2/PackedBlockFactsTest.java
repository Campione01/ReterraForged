package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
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

public class PackedBlockFactsTest {
    public static byte[] encoded(BlockFacts facts) throws IOException { return write(facts); }

    /** Some ranges of the section, short ones and long ones, each written for itself. */
    static void assertRanges(byte[] expected, BlockFacts facts) throws IOException {
        for (int i = 0, from = 0; from < expected.length; i++) {
            int to = Math.min(expected.length, from + 1 + i * 7919 % 60_000);
            var bytes = new ByteArrayOutputStream();
            var range = new AdaptiveFacts.Range(bytes, from, to);
            facts.write(new DataOutputStream(range), range);
            assertArrayEquals(Arrays.copyOfRange(expected, from, to), bytes.toByteArray(), "bytes " + from + " to " + to);
            from = i % 3 == 0 ? to : from + 20_011;
        }
    }

    public static BlockFacts dressOrdered(List<Column> original, PublicationSurvey survey, BlockFacts.MaterialLease lease) {
        return dressOrdered(original, survey, lease, SurfaceMaterial::finish);
    }

    @FunctionalInterface
    interface Dressing {
        List<Column> finish(StoredForm form, ErosionState state, List<Column> rows, AdaptiveLakeShore.OwnedBase base,
                            Round6Contracts.Quantizer quantizer, SolveControl control);
    }

    static BlockFacts dressOrdered(List<Column> original, PublicationSurvey survey, BlockFacts.MaterialLease lease, Dressing dressing) {
        int side = 80;
        var header = new StoredForm.Header(StoredForm.VERSION, -128, -128, 4, side, side, 63, new ReadParameters());
        float[] heights = new float[side * side];
        Arrays.fill(heights, 100);
        byte[] flags = new byte[heights.length];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tiles = StoredForm.buildTiles(header, new float[flags.length], heights, flags, new short[flags.length], new byte[flags.length]);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], -128, -128, 1, 1, new int[2], new int[0]);
        var form = new StoredForm(header, tiles, vectors);
        var state = new ErosionState(new Lattice(side, side, 4), heights, flags, heights, heights, 63);
        var quantizer = new Round6Contracts.Quantizer() {
            @Override public int solidTopY(double ground) { return (int) ground; }
            @Override public int waterTopY(double water) { return (int) Math.floor(water); }
        };
        var input = BlockFacts.fromOrdered(original, original.size(), lease);
        ((BlockCompositionAssembly.MaterialPlan) survey).materialColumns(input.columns());
        survey.stage("MATERIAL");
        var packed = BlockFacts.of(dressing.finish(form, state, input.columns(), survey, quantizer, SolveControl.NONE));
        survey.stage("SETTLE");
        return packed;
    }

    private static final int PAGE = 1 << 18;
    private static final int INDEX = 4096;

    @Test
    void canonicalRowsMatchLegacyBytesAndSignedOrder() throws IOException {
        var first = new Column(Integer.MIN_VALUE, Integer.MIN_VALUE, -90, NO_Y, WetKind.DRY,
            Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of());
        var bare = new Column(-7, -2, 10, 11, WetKind.RIVER, Material.BASE, 0, NO_KEY, true, 50,
            new Section(12, 8, -0.0, 3.125), List.of(), true);
        var layered = new Column(-1, -2, 12, NO_Y, WetKind.DRY, Material.TERRACE_GRAVEL, 2, Long.MAX_VALUE,
            false, 17, new Section(18, 6, 2.75, Double.MIN_VALUE),
            List.of(new Face(0, 6, 7, Material.TALUS, 7), new Face(0, 9, 10, Material.COLLUVIAL_SLOPE, 3),
                new Face(3, 11, 12, Material.TERRACE_GRAVEL, Long.MAX_VALUE)),
            List.of(new Layer(Material.TALUS, 7, 6, 7), new Layer(Material.COLLUVIAL_SLOPE, 3, 9, 10),
                new Layer(Material.TERRACE_GRAVEL, Long.MAX_VALUE, 11, 12)));
        var sediment = sediment(0, -2, 6);
        var wetland = new Column(7, -2, 20, 21, WetKind.WETLAND, Material.WETLAND_MUD, 1, 5,
            false, 5, null, List.of());
        var last = new Column(Integer.MAX_VALUE, Integer.MAX_VALUE, -3, 0, WetKind.OPEN_BRANCH, Material.BED_GRAVEL,
            1, 12, false, Long.MAX_VALUE, null, List.of());
        var ordered = List.of(first, bare, layered, sediment, wetland, last);
        var mutable = new ArrayList<>(List.of(sediment, first, last, wetland, layered, bare));
        var packed = BlockFacts.of(mutable);
        mutable.clear();
        assertSame(packed.columns(), BlockFacts.of(packed.columns()).columns());
        assertSame(packed, packed.withColumns(packed.columns()));
        assertArrayEquals(legacy(ordered), write(packed));
        var runs = new int[][] {{-9, -10, -3}, {-9, 2, 8}, {-2, 3, 7}};
        var combined = packed.withUnattachedRuns(runs.length, out -> {
            for (int[] run : runs) out.add(run[0], run[1], run[2]);
        });
        assertSame(packed.columns(), combined.columns());
        assertSame(packed.columns(), combined.ownershipOnly().withColumns(packed.columns()).columns());
        byte[] bytes = legacy(ordered, runs);
        assertEquals(bytes.length, combined.encodedBytes());
        assertArrayEquals(bytes, write(combined));
        var decoded = read(bytes);
        assertEquals(combined.bytes(), decoded.bytes());
        assertEquals(packed.bytes() + 112 + arr(8) + arr(36), combined.bytes());
        assertTrue(decoded.unattachedAt(-4, -9));
        assertFalse(decoded.unattachedAt(-3, -9));
        assertTrue(decoded.touchesUnattached(1, -9, 3, -8));
        assertFalse(decoded.touchesUnattached(-3, -9, 2, -8));
        assertArrayEquals(bytes, write(decoded));
        var adaptive = AdaptiveFacts.EMPTY.withBlockFacts(combined);
        var roundTrip = AdaptiveFacts.decode(adaptive.encode());
        assertArrayEquals(adaptive.encode(), roundTrip.encode());
        for (var facts : List.of(packed, combined, decoded, roundTrip.blockFacts())) {
            assertEquals(ordered, facts.columns());
            var index = assertInstanceOf(BlockFacts.ColumnIndex.class, facts.columns());
            for (int i = 0; i < ordered.size(); i++) {
                Column row = ordered.get(i);
                assertEquals(row, facts.column(row.x(), row.z()));
                assertEquals(row.x(), index.x(i));
                assertEquals(row.z(), index.z(i));
                assertEquals(row.overridesPlacement(), index.overridesPlacement(i));
                assertEquals(row.solidTopY(), facts.lookup().solidTop(row.x(), row.z()));
            }
            assertNull(facts.column(-6, -2));
            assertEquals(NO_Y, facts.lookup().solidTop(1, -2));
            assertEquals(Long.MIN_VALUE, Double.doubleToRawLongBits(facts.columns().get(1).section().leftExtent()));
        }
        assertThrows(UnsupportedOperationException.class, () -> packed.columns().removeFirst());
        var view = packed.columns().get(2);
        assertThrows(UnsupportedOperationException.class, () -> view.layers().removeFirst());
        assertThrows(UnsupportedOperationException.class, () -> view.faces().removeFirst());
        assertThrows(IllegalArgumentException.class, () -> new Column(0, 0, 5, NO_Y, WetKind.DRY,
            Material.BASE, 0, NO_KEY, false, NO_KEY, null, view.faces(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Column(0, 0, 5, NO_Y, WetKind.DRY,
            Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of(), view.layers()));
    }

    @Test
    void pageBoundariesAndGrowthAreChargedOnce() throws IOException {
        // At 106 bytes per row, the first page splits a key six bytes in. Subsequent pages
        // split the height, depth and source fields. The index has a single-row tail.
        int count = 3 * INDEX + 1;
        var rows = new AbstractList<Column>() {
            @Override public int size() { return count; }
            @Override public Column get(int i) { return row(i); }
        };
        var traversals = new AtomicInteger();
        var ledger = new Ledger();
        var packed = BlockFacts.fromOrdered(() -> {
            assertEquals(1, traversals.incrementAndGet());
            return rows.iterator();
        }, count, ledger);
        long length = 106L * count;
        int pages = Math.toIntExact(Math.ceilDiv(length, PAGE));
        int groups = Math.ceilDiv(count, INDEX);
        int initial = Math.toIntExact(Math.ceilDiv(47L * count, PAGE));
        assertEquals(3, initial);
        assertEquals(5, pages);
        long charge = 464 + 3 * arr(8L * groups) + arr(8L * initial * 2)
            + 3 * arr(4L * (INDEX + 1)) + arr(8) + pages * (96 + arr(PAGE));
        assertEquals(charge, packed.bytes());
        assertEquals(charge, ledger.live("block-columns"));
        assertEquals(1 + groups + pages + 1, ledger.grants);
        assertEquals(arr(8L * initial), ledger.retired);
        assertEquals(length + 4, packed.encodedBytes());
        byte[] legacy = legacy(rows);
        assertArrayEquals(legacy, write(packed));
        var decoded = read(legacy);
        assertEquals(charge, decoded.bytes());
        assertArrayEquals(legacy, write(decoded));
        assertEquals(rows, decoded.columns());
        for (int i = 0; i < count; i++) {
            var row = rows.get(i);
            assertEquals(row, packed.column(row.x(), row.z()));
            assertEquals(row, decoded.column(row.x(), row.z()));
        }
        assertNull(decoded.column(row(0).x() - 1, 0));
        assertNull(decoded.column(row(count - 1).x() + 1, 0));
        assertEquals(1 + groups + pages + 1, ledger.grants, "lookups do not charge");
        assertThrows(IndexOutOfBoundsException.class, () -> packed.columns().get(count));
    }

    @Test
    void editAddressesSurviveReplacementsAndDirectoryGrowth() {
        var ledger = new Ledger();
        Column retained;
        try (var log = new BlockFacts.EditLog(ledger)) {
            long first = log.append(row(99));
            long second = log.append(row(2));
            long replacement = log.append(sediment(row(99).x(), 0, 99));
            assertEquals(0L, first);
            assertEquals(106L, second);
            retained = log.get(first);
            for (int i = 0; i < 5000; i++) log.append(row(i));
            assertEquals(row(99), log.get(first));
            assertEquals(row(2), log.get(second));
            assertEquals(sediment(row(99).x(), 0, 99), log.get(replacement));
            assertEquals(192 + arr(4 * 8) + 3 * (96 + arr(PAGE)), log.bytes());
            assertEquals(log.bytes(), ledger.live("block-edits"));
            assertEquals(7, ledger.grants);
            assertThrows(IndexOutOfBoundsException.class, () -> log.get(-1));
        }
        assertEquals(row(99), retained);
        assertEquals(0, ledger.live("block-edits"));
    }

    @Test
    void rejectedInputReleasesEveryAdmittedPage() throws IOException {
        var ledger = new Ledger();
        assertThrows(IllegalArgumentException.class, () -> BlockFacts.of(List.of(row(7), row(7))));
        assertThrows(IllegalArgumentException.class, () -> BlockFacts.fromOrdered(List.of(row(2), row(1)), 2, ledger));
        assertThrows(IllegalArgumentException.class, () -> BlockFacts.fromOrdered(List.of(row(1)), 2, ledger));
        assertThrows(IllegalArgumentException.class, () -> BlockFacts.fromOrdered(List.of(row(1)), 0, ledger));
        assertThrows(IllegalArgumentException.class, () -> BlockFacts.fromOrdered(List.of(), -1, ledger));
        assertEquals(0, ledger.live("block-columns"));
        ledger.deny = ledger.grants + 1;
        // A legal large in-memory product must reach admission even when its minimal wire size is >2 GiB.
        assertThrows(CancellationException.class, () -> BlockFacts.fromOrdered(List.of(), 50_000_000, ledger));
        ledger.deny = ledger.grants + 3;
        assertThrows(CancellationException.class, () -> BlockFacts.fromOrdered(List.of(row(1)), 1, ledger));
        assertEquals(0, ledger.live("block-columns"));
        assertThrows(IllegalArgumentException.class, () -> read(legacy(List.of(row(2), row(1)))));
        byte[] bytes = legacy(List.of(row(7)));
        for (int offset : new int[] {16, 17, 38, 71, 72, 89}) {
            byte[] invalid = bytes.clone();
            invalid[4 + offset] = (byte) 0xff;
            assertThrows(IllegalArgumentException.class, () -> read(invalid));
        }
        byte[] invalid = bytes.clone();
        ByteBuffer.wrap(invalid).putInt(4 + 39, Integer.MAX_VALUE);
        assertThrows(IllegalArgumentException.class, () -> read(invalid));
        ByteBuffer.wrap(invalid).putInt(4 + 39, 1).putInt(4 + 89 + 13, 200);
        assertThrows(IllegalArgumentException.class, () -> read(invalid));
    }

    @Test
    void streamedMaterialUsesOriginalContactsAndPreservesSurveyFlags() throws IOException {
        int width = 12, count = width * width;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 4, width, width, 64, new ReadParameters());
        byte[] flags = new byte[count];
        float[] heights = new float[count];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(heights, 100);
        var tiles = StoredForm.buildTiles(header, new float[count], heights, flags, new short[count], new byte[count]);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
        var form = new StoredForm(header, tiles, vectors);
        var state = new ErosionState(new Lattice(width, width, 4), heights, flags, heights, heights, 64);
        var quantizer = new Round6Contracts.Quantizer() {
            @Override public int solidTopY(double ground) { return (int) ground; }
            @Override public int waterTopY(double water) { return (int) Math.floor(water); }
        };
        var north = sediment(16, 15, 94);
        var west = new Column(15, 16, 97, 98, WetKind.RIVER, Material.BASE, 0, NO_KEY, false, 17,
            new Section(100, 95, -0.0, 2), List.of(), true);
        var east = new Column(17, 16, 98, 99, WetKind.RIVER, Material.BASE, 0, NO_KEY, true, 18,
            new Section(100, 96, 4, 6), List.of(), true);
        var south = sediment(16, 17, 100);
        var layers = List.of(new Layer(Material.ALLUVIAL_PLAIN, 1, 90, 95),
            new Layer(Material.COLLUVIAL_SLOPE, 2, 96, 98), new Layer(Material.TALUS, 3, 99, 100));
        var centre = new Column(16, 16, 100, NO_Y, WetKind.DRY, Material.TALUS, 2, 3, false, NO_KEY,
            null, List.of(), layers);
        var original = List.of(north, west, centre, east, south);
        var ledger = new Ledger();
        var input = BlockFacts.fromOrdered(original, original.size(), ledger);
        var rows = SurfaceMaterial.finish(form, state, input.columns(), ledger, quantizer, SolveControl.NONE);
        var packed = BlockFacts.of(rows);
        assertSame(rows, packed.columns());
        assertEquals(original, input.columns());
        assertEquals(input.bytes(), ledger.live("block-columns"));
        assertEquals(packed.bytes(), ledger.live("block-material"));
        assertEquals(0, ledger.live("block-material-scratch"));
        assertTrue(ledger.pending.isEmpty());
        assertEquals(List.of(BlockWindow.key(16, 16)), ledger.heights);
        var gravel = new Column(15, 16, 97, 98, WetKind.RIVER, Material.BED_GRAVEL, 1, 17, false, 17, west.section(),
            List.of(), List.of(new Layer(Material.BED_GRAVEL, 17, 97, 97)), true);
        var faces = List.of(new Face(0, 95, 95, Material.ALLUVIAL_PLAIN, 1),
            new Face(0, 96, 98, Material.COLLUVIAL_SLOPE, 2), new Face(0, 99, 100, Material.TALUS, 3),
            new Face(1, 98, 98, Material.COLLUVIAL_SLOPE, 2), new Face(1, 99, 100, Material.TALUS, 3),
            new Face(2, 99, 100, Material.TALUS, 3));
        var dressed = new Column(16, 16, 100, NO_Y, WetKind.DRY, Material.TALUS, 2, 3, false, NO_KEY, null, faces, layers);
        var expected = List.of(north, gravel, dressed, east, south);
        assertEquals(expected, rows);
        assertArrayEquals(legacy(expected), write(packed));
        var reader = new FluvialReader(form.withBlockFacts(read(legacy(expected))));
        for (var row : expected) assertEquals(row, reader.exactColumn(row.x(), row.z()));
        var sample = new BlockSample();
        reader.sample(16, 16, 100, sample);
        var retained = sample.exactColumn;
        assertEquals(dressed, retained);
        assertSame(retained, reader.exactColumn(16, 16));
        // Only the assembly iterator may return spans backed by the whole island.
        var borrowed = packed.columns().get(2);
        assertNotEquals(borrowed.faces().getClass(), retained.faces().getClass());
        assertNotEquals(borrowed.layers().getClass(), retained.layers().getClass());
        var detail = reader.materialAt(16, 16, -64, 320, 100, NO_Y, new int[] {94, 97, 98, 100});
        assertNotNull(detail);
        assertEquals(Material.TALUS.code, detail.surfaceCode());
        assertEquals(2, detail.surfaceDepth());
        assertEquals(3L, detail.surfaceSource());
        assertEquals(layers.size(), detail.layerCount());
        assertEquals(faces.size(), detail.faceSpanCount());
        for (int i = 0; i < layers.size(); i++) {
            Layer layer = layers.get(i);
            assertEquals(new PointMaterialV2.Layer(layer.bottomY(), layer.topY(), layer.material().code, layer.source()),
                detail.layer(i));
        }
        for (int i = 0; i < faces.size(); i++) {
            Face face = faces.get(i);
            assertEquals(new PointMaterialV2.FaceSpan(PointMaterialV2.Side.values()[face.side()], face.bottomY(),
                face.topY(), face.material().code, face.source()), detail.faceSpan(i));
        }
        var cancelled = new SolveControl() {
            @Override public boolean cancelled() { return true; }
            @Override public void progress(String stage, double fraction) {}
        };
        var interrupted = new Ledger();
        assertThrows(CancellationException.class, () -> SurfaceMaterial.finish(form, state, original.reversed(),
            interrupted, quantizer, cancelled));
        assertEquals(0, interrupted.live("block-material"));
        assertEquals(0, interrupted.live("block-material-scratch"));
        assertTrue(interrupted.pending.isEmpty());
    }

    @Test
    void rowsWithoutAPlacementAreDressedFromTheirBytes() throws IOException {
        // 64 to 130 bytes per row, so keys, sections and spans fall across the byte pages of both tables.
        var original = new ArrayList<Column>();
        for (int i = 0; i < 9000; i++) {
            int x = i % 200 - 100, z = i / 200 - 100, top = 90 + i % 7;
            var section = new Section(top + 4, top - 3, i + 0.25, -0.0);
            var faces = List.of(new Face(i & 1, top - 2, top - 1, Material.TALUS, i), new Face(3, top, top, Material.BED_GRAVEL, 7));
            var layers = List.of(new Layer(Material.TALUS, i, top - 2, top - 1));
            original.add(i % 97 == 5
                ? new Column(x, z, top, NO_Y, WetKind.DRY, Material.TALUS, 1, i, false, NO_KEY, null, List.of(),
                    List.of(new Layer(Material.TALUS, i, top, top)))
                : switch (i % 5) {
                    case 0 -> sediment(x, z, top);
                    case 1 -> new Column(x, z, top, top + 1, WetKind.RIVER, Material.BASE, 0, NO_KEY, false, i, section, List.of(), true);
                    case 2 -> new Column(x, z, top, top + 2, WetKind.RIVER, Material.BASE, 0, NO_KEY, false, i, section, faces, layers, true);
                    case 3 -> new Column(x, z, top, top + 1, WetKind.RIVER, Material.BASE, 0, NO_KEY, true, i, section, faces, true);
                    default -> new Column(x, z, top, top + 3, WetKind.RIVER, Material.BED_GRAVEL, 2, 9, false, i, section, faces, layers, true);
                });
        }
        for (boolean spilled : new boolean[] {false, true}) {
            var expanded = new Assembly(spilled);
            var expected = dressOrdered(original, expanded, expanded, (form, state, rows, base, quantizer, control) -> {
                // The same dressing with each of the other rows taken apart and put together again.
                var dressed = new ArrayList<>(SurfaceMaterial.finish(form, state, rows, new Ledger(), quantizer, control));
                for (int i = 0; i < dressed.size(); i++) {
                    if (!original.get(i).overridesPlacement()) dressed.set(i, SurfaceMaterial.description(original.get(i)));
                }
                return BlockFacts.fromOrdered(dressed, dressed.size(), new Ledger()).columns();
            });
            var copied = new Assembly(spilled);
            var actual = dressOrdered(original, copied, copied);
            assertEquals(spilled, copied.segment != null);
            assertArrayEquals(write(expected), write(actual));
            assertEquals(expected.columns(), actual.columns());
            assertTrue(actual.bytes() < expected.bytes(), "the beds without faces are kept by their numbers");
            assertEquals(actual.bytes(), copied.live("block-material"));
            assertEquals(0, copied.live("block-material-scratch"));
        }
    }

    @Test
    void overlappingMaterialSourcesPreserveRankTiesAndGaps() {
        var column = new SurfaceMaterial.Column(10, NO_Y, WetKind.DRY, true, false);
        var sources = List.of(new SurfaceMaterial.Layer(Material.ALLUVIAL_PLAIN, 1, 3, 10),
            new SurfaceMaterial.Layer(Material.TALUS, 20, 5, 8),
            new SurfaceMaterial.Layer(Material.TALUS, 3, 6, 7),
            new SurfaceMaterial.Layer(Material.BEDROCK_GORGE_WALL, 2, 7, 7),
            new SurfaceMaterial.Layer(Material.TERRACE_GRAVEL, 5, 8, 9),
            new SurfaceMaterial.Layer(Material.TERRACE_GRAVEL, 5, 9, 9),
            new SurfaceMaterial.Layer(Material.COLLUVIAL_SLOPE, 23, -3, 0));
        var facts = SurfaceMaterial.compile(column, sources, new int[] {NO_Y, 4, 6, 10});
        assertEquals(Material.ALLUVIAL_PLAIN, facts.primary());
        assertEquals(1, facts.depth());
        assertEquals(1L, facts.source());
        assertEquals(List.of(new SurfaceMaterial.Layer(Material.COLLUVIAL_SLOPE, 23, -3, 0),
            new SurfaceMaterial.Layer(Material.ALLUVIAL_PLAIN, 1, 3, 4),
            new SurfaceMaterial.Layer(Material.TALUS, 20, 5, 5),
            new SurfaceMaterial.Layer(Material.TALUS, 3, 6, 6),
            new SurfaceMaterial.Layer(Material.BEDROCK_GORGE_WALL, 2, 7, 7),
            new SurfaceMaterial.Layer(Material.TERRACE_GRAVEL, 5, 8, 9),
            new SurfaceMaterial.Layer(Material.ALLUVIAL_PLAIN, 1, 10, 10)), facts.layers());
        assertEquals(8, facts.faces().size());
        assertEquals(new SurfaceMaterial.Face(1, 5, 5, Material.TALUS, 20), facts.faces().getFirst());
        assertEquals(new SurfaceMaterial.Face(2, 7, 7, Material.BEDROCK_GORGE_WALL, 2), facts.faces().get(5));
        var bare = new SurfaceMaterial.Column(10, 11, WetKind.RIVER, false, true);
        var rock = SurfaceMaterial.compile(bare, List.of(sources.getFirst()), new int[] {8, 10, 10, 10});
        assertTrue(rock.bareBedrock());
        assertEquals(Material.BASE, rock.primary());
        assertEquals(List.of(new SurfaceMaterial.Layer(Material.ALLUVIAL_PLAIN, 1, 3, 9)), rock.layers());
        assertEquals(List.of(new SurfaceMaterial.Face(0, 9, 9, Material.ALLUVIAL_PLAIN, 1)), rock.faces());
    }

    private static Column sediment(int x, int z, int top) {
        return new Column(x, z, top, NO_Y, WetKind.DRY, Material.TALUS, 1, 9, false, NO_KEY, null, List.of(),
            List.of(new Layer(Material.TALUS, 9, top, top)), false, true);
    }

    private static Column row(int i) {
        return new Column(i - 6000, 0, 100, 101, WetKind.RIVER, Material.BED_GRAVEL, 2, i, false, 3L * i,
            new Section(103, 98, i + 0.25, -0.0), List.of(new Face(i & 3, 99, 100, Material.BED_GRAVEL, i)),
            List.of(new Layer(Material.BED_GRAVEL, i, 99, 100)));
    }

    private static long arr(long raw) { return 32 + ((raw + 15) & ~15L); }

    /** A ledger that also stands for the native survey, with or without a segment for the accepted rows. */
    private static final class Assembly extends Ledger implements PublicationSurvey, BlockCompositionAssembly.MaterialPlan,
            BlockFacts.MaterialLease {
        private final boolean spilled;
        private byte[] segment;

        Assembly(boolean spilled) { this.spilled = spilled; }

        @Override public BlockFacts.Segment materialSegment(long bytes) {
            if (!spilled) return null;
            var body = segment = new byte[Math.toIntExact(bytes)];
            return new BlockFacts.Segment() {
                @Override public void write(long offset, ByteBuffer source) { source.get(body, (int) offset, source.remaining()); }
                @Override public void read(long offset, ByteBuffer destination) {
                    destination.put(body, (int) offset, destination.remaining());
                }
            };
        }

        @Override public void materialColumns(List<Column> columns) {}
        @Override public boolean reserve(long bytes) { return true; }
        @Override public void request(int x, int z) {}
        @Override public void prepare() {}
        @Override public void stage(String name) {}
    }

    private static class Ledger implements BlockCompositionAssembly.Lease, AdaptiveLakeShore.OwnedBase {
        private final Map<String, Long> parts = new HashMap<>();
        private final List<Long> heights = new ArrayList<>();
        private int grants, deny = -1;
        private long retired;
        private final Map<String, Long> pending = new HashMap<>();

        @Override public double height(int x, int z) {
            heights.add(BlockWindow.key(x, z));
            return 100.25;
        }

        long live(String part) { return parts.getOrDefault(part, 0L); }

        @Override public void reserveRequired(String part, long bytes) {
            if (bytes < 0) {
                releaseReserved(part, -bytes);
                return;
            }
            assertTrue(bytes > 0);
            if (grants + 1 == deny) throw new CancellationException();
            pending.merge(part, bytes, Math::addExact);
            grants++;
        }

        @Override public void allocated(String part, long bytes) {
            releaseReserved(part, bytes);
            parts.put(part, live(part) + bytes);
        }

        @Override public void releaseReserved(String part, long bytes) {
            long unallocated = pending.getOrDefault(part, 0L);
            assertTrue(bytes >= 0 && bytes <= unallocated);
            if (bytes == unallocated) pending.remove(part);
            else pending.put(part, unallocated - bytes);
        }

        @Override public void retire(String part, long bytes) {
            assertTrue(bytes > 0 && bytes <= live(part));
            parts.put(part, live(part) - bytes);
            retired += bytes;
        }
    }

    private static BlockFacts read(byte[] bytes) throws IOException {
        var input = FactsInput.open(new ByteArrayInputStream(bytes), bytes.length);
        var decoded = BlockFacts.read(input, null);
        assertFalse(input.hasRemaining());
        return decoded;
    }

    private static byte[] write(BlockFacts facts) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var all = new AdaptiveFacts.Range(bytes, 0, Long.MAX_VALUE);
        facts.write(new DataOutputStream(all), all);
        return bytes.toByteArray();
    }

    // The old wire grammar, deliberately independent of the packed offsets, flags, key and codecs.
    static byte[] legacy(List<Column> ordered, int[]... runs) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(runs.length == 0 ? ordered.size() : ~ordered.size());
        for (var row : ordered) {
            out.writeInt(row.z());
            out.writeInt(row.x() ^ Integer.MIN_VALUE);
            out.writeInt(row.solidTopY());
            out.writeInt(row.waterTopY());
            out.writeByte(row.wet().code);
            out.writeByte(row.material().code);
            out.writeInt(row.materialDepth());
            out.writeLong(row.materialSource());
            out.writeLong(row.geometrySource());
            out.writeByte((row.bareBedrock() ? 1 : 0) + (row.section() != null ? 2 : 0)
                + (row.sectionOnly() ? 4 : 0) + (row.materialOnly() ? 8 : 0));
            out.writeInt(row.faces().size());
            out.writeInt(row.layers().size());
            if (row.section() != null) {
                out.writeInt(row.section().bankY());
                out.writeInt(row.section().valleyFloorY());
                out.writeDouble(row.section().leftExtent());
                out.writeDouble(row.section().rightExtent());
            }
            for (var face : row.faces()) {
                out.writeByte(face.side());
                out.writeByte(face.material().code);
                out.writeLong(face.source());
                out.writeInt(face.bottomY());
                out.writeInt(face.topY());
            }
            for (var layer : row.layers()) {
                out.writeByte(layer.material().code);
                out.writeLong(layer.source());
                out.writeInt(layer.bottomY());
                out.writeInt(layer.topY());
            }
        }
        if (runs.length > 0) {
            out.writeInt(runs.length);
            for (int[] run : runs) for (int entry : run) out.writeInt(entry);
        }
        return bytes.toByteArray();
    }
}
