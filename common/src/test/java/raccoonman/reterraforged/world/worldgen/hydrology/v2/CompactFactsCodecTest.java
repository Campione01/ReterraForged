package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompactFactsCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Face;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Layer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Section;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.WetColumn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

class CompactFactsCodecTest {
    private static ChangeSet.Identity identity(int transport) {
        var terrain = new ChangeSet.Terrain(42, "overworld", "terrain", "registry", "coast", "source",
            Double.doubleToRawLongBits(256));
        return new ChangeSet.Identity(ChangeSet.Arm.G_CANDIDATE, terrain, "input", "settings", 0,
            StoredFormFiles.PROD_ALGORITHM_VERSION, AdaptiveFacts.VERSION, transport);
    }

    private static Column survey(int x, int z, double left) {
        return new Column(x, z, 80, 83, WetKind.RIVER, Material.BED_GRAVEL, 1, 6, false, 6,
            new Section(90, 81, left, Math.nextUp(1.5)), List.of(),
            List.of(new Layer(Material.BED_GRAVEL, 6, 80, 80)), true);
    }

    private static Column dry(int x, int z, int y) {
        return new Column(x, z, y, NO_Y, WetKind.DRY, Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of());
    }

    private static StoredForm form(BlockFacts blocks, List<WetColumn> shore) {
        var header = new StoredForm.Header(StoredForm.VERSION, -64, -64, 1, 128, 128, 63, new ReadParameters());
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        var channels = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
            new float[0], new int[0], new int[0], new byte[0], new float[]{88}, new int[]{1}, -64, -64, 5, 5, new int[26], new int[0]);
        var facts = AdaptiveFacts.of(shore.isEmpty() ? null : new LakeShoreRefinement(shore), List.of(), null);
        return new StoredForm(header, new StoredForm.Tile[]{tile}, channels, null, facts.withBlockFacts(blocks));
    }

    private static byte[] wire(CompactFactsCodec.Section section) throws IOException {
        var out = new ByteArrayOutputStream();
        section.write(out);
        assertEquals(section.encodedBytes(), out.size());
        return out.toByteArray();
    }

    private static CompactFactsCodec.Decoded roundTrip(StoredForm old, List<BaseOverridePage> bases) throws IOException {
        var id = identity(StoredForm.VERSION);
        var input = CompactFactsCodec.prepare(old, id, bases);
        var data = wire(input);
        var bytes = new ByteArrayInputStream(Arrays.copyOf(data, data.length + 1));
        var core = old.withDecodedFacts(AdaptiveFacts.EMPTY);
        var read = CompactFactsCodec.read(bytes, data.length, core, id);
        assertEquals(1, bytes.available());
        assertArrayEquals(data, wire(read.section()));
        var restored = read.form();
        assertArrayEquals(old.adaptiveFacts().encode(), restored.adaptiveFacts().encode());
        assertEquals(ContentHash.of(old), ContentHash.of(restored));
        assertArrayEquals(input.canonicalHash(), ContentHash.canonical(restored, identity(StoredForm.VERSION + 1), bases));
        var columns = old.blockFacts().columns();
        assertEquals(columns, restored.blockFacts().columns());
        var index = (BlockFacts.ColumnIndex) restored.blockFacts().columns();
        var sample = new BlockSample();
        for (int i = columns.size() - 1; i >= 0; i--) {
            var c = columns.get(i);
            assertEquals(c.x(), index.x(i));
            assertEquals(c.z(), index.z(i));
            assertEquals(c.overridesPlacement(), index.overridesPlacement(i));
            var value = restored.blockFacts().column(c.x(), c.z(), sample);
            assertEquals(c, value);
            assertSame(value, restored.blockFacts().column(c.x(), c.z()));
        }
        return read;
    }

    @Test void signedStationOrderIndependentShoreOrderAndApplicationBits() throws IOException {
        var blocks = BlockFacts.of(List.of(survey(16, 0, -0.0), survey(0, 1, 0.0), survey(-33, 1, -0.0),
            survey(-1, 2, 0.0), survey(32, 1, -0.0), survey(31, 1, 0.0),
            new Column(-2, -1, 78, 80, WetKind.RIVER, Material.BASE, 0, NO_KEY, true, 51,
                new Section(92, 79, 2, 4), List.of(), true)))
            .withUnattachedRuns(1, sink -> sink.add(3, -42, -39));
        var shores = List.of(new WetColumn(-33, 1, Math.nextUp(83.0), 81, 88, 0),
            new WetColumn(8, -15, -0.0, -2, 88, 0));
        long[] mask = new long[16];
        mask[0] = 1L << 16;
        mask[15] = Long.MIN_VALUE;
        var base = new BaseOverridePage(0, 0, mask, new int[]{Float.floatToRawIntBits(-0.0f), 1});
        var original = form(blocks, shores);
        var read = roundTrip(original, List.of(base));
        var codec = read.section().columns();
        assertEquals(3, codec.index().stationCount());
        assertEquals(1, codec.shoreOverlap());
        assertEquals(shores, read.form().adaptiveFacts().lakeShore().columns());
        assertTrue(read.form().blockFacts().unattachedAt(-41, 3));
        assertNull(codec.index().column(15, 0));
        var applied = codec.bases().getFirst();
        assertFalse(applied.applies(15, 0));
        assertEquals(Integer.MIN_VALUE, applied.bitsAt(16, 0));
        assertEquals(1, applied.bitsAt(31, 31));
        assertFalse(Arrays.equals(read.section().canonicalHash(), ContentHash.canonical(original, identity(StoredForm.VERSION), List.of())));
    }

    @Test void denseRepairsCrossChunksAndKeepLayeredAndMaterialOnlyExceptions() throws IOException {
        var rows = new ArrayList<Column>();
        for (int z = -2; z < 32; z++) for (int x = -33; x < 34; x++) {
            if (z == 0 && x == 5) {
                rows.add(new Column(x, z, 90, NO_Y, WetKind.DRY, Material.TALUS, 1, 22, false, NO_KEY, null,
                    List.of(new Face(3, 90, 90, Material.TALUS, 22)),
                    List.of(new Layer(Material.COLLUVIAL_SLOPE, 20, 89, 89), new Layer(Material.TALUS, 22, 90, 90)), false, true));
            } else if (x < 0) rows.add(dry(x, z, 90 + (x & 1)));
            else rows.add(new Column(x, z, 90, NO_Y, WetKind.DRY, Material.TALUS, 1, 22, false, NO_KEY, null,
                List.of(), List.of(new Layer(Material.TALUS, 22, 90, 90))));
        }
        var old = form(BlockFacts.of(rows), List.of());
        var read = roundTrip(old, List.of());
        var index = read.section().columns().index();
        assertTrue(index.densePageCount() >= 2);
        assertTrue(index.denseColumns() >= 2 * 1024 - 1);
        assertTrue(index.encodedBytes() < old.blockFacts().encodedBytes());
        assertFalse(index.column(5, 0).overridesPlacement());
        var source = new FluvialReader(old);
        var decoded = new FluvialReader(read.form());
        var expected = new BlockSample();
        var actual = new BlockSample();
        for (int x : new int[]{-33, -32, -1, 0, 5, 15, 16, 31, 32}) {
            source.sample(x, 0, 90.75, expected);
            decoded.sample(x, 0, 90.75, actual);
            assertEquals(expected.exactColumn, actual.exactColumn);
            assertEquals(index.column(x, 0), actual.exactColumn);
            assertEquals(Double.doubleToRawLongBits(expected.height), Double.doubleToRawLongBits(actual.height));
            if (x == 0) assertEquals(90.75, actual.height);
            if (x == -1) assertEquals(91.0, actual.height);
        }
    }

    @Test void continuationSpansCrossThePhysicalBlock() throws IOException {
        var layers = new ArrayList<Layer>();
        for (int i = 1; i <= 13108; i++) layers.add(new Layer(Material.TALUS, i, i, i));
        var huge = new Column(31, -1, layers.size(), NO_Y, WetKind.DRY, Material.TALUS, 1, layers.size(),
            false, NO_KEY, null, List.of(), layers);
        var read = roundTrip(form(BlockFacts.of(List.of(huge)), List.of()), List.of());
        var key = new WorkspacePlan.WorkKey("test", 1, identity(StoredForm.VERSION), "columns", 1, false);
        var timing = new PreparationMetrics.Timing(1, 1, 0, -1, -1, -1);
        var sample = new PreparationMetrics.WorkSample(key, "large", 1, "read", "compact", 0, timing, false, null);
        var cost = read.section().columns().cost(sample, 1, read.section().columnsOffset(), 256 << 10, true);
        assertEquals(1, cost.blockCrossings());
        assertEquals(1, cost.exceptionColumns());
        assertTrue(cost.largestPageBytes() > 256 << 10);
    }

    @Test void legalButChangedStationExtentIsCaughtByTheCanonicalDigest() throws IOException {
        var form = form(BlockFacts.of(List.of(survey(0, 0, 2.0))), List.of());
        var identity = identity(StoredForm.VERSION);
        var section = CompactFactsCodec.prepare(form, identity, List.of());
        var data = wire(section);
        int firstExtent = Math.toIntExact(section.columnsOffset() + Long.BYTES + 3 * Integer.BYTES + 2 * Integer.BYTES);
        ByteBuffer.wrap(data).putDouble(firstExtent, 3.0);
        IOException rejected = assertThrows(IOException.class,
            () -> CompactFactsCodec.read(new ByteArrayInputStream(data), data.length, form, identity));
        assertEquals("Canonical column digest mismatch", rejected.getMessage());
    }

    private static final class Ledger implements BlockCompositionAssembly.Lease {
        long live, peak;
        @Override public void allocated(String part, long bytes) {
            live += bytes;
            peak = Math.max(peak, live);
        }
        @Override public void retire(String part, long bytes) {
            live -= bytes;
            assertTrue(live >= 0);
        }
    }

    @Test void pageMergeKeepsTheInputForRetryAndChargesSharedPagesOnce() throws IOException {
        var ledger = new Ledger();
        int rows = 8192;
        BlockFacts original;
        try (var source = new BlockFacts.Packer(rows, ledger, "block-material")) {
            for (int i = 0; i < rows; i++) source.add(survey(i * 2, -1, -0.0));
            original = source.finish();
        }
        long old = ledger.live;
        try (var aborted = new PageMerge(original, rows + 1, ledger)) {
            aborted.keep(0, false);
            aborted.insert(dry(1, -1, 80));
        }
        assertEquals(old, ledger.live);
        assertEquals(survey(0, -1, -0.0), original.column(0, -1));

        var copy = new Ledger();
        copy.live = old;
        BlockFacts expected, actual;
        int count = rows + rows / 8;
        try (var full = new BlockFacts.Packer(count, copy, "block-material");
             var shared = new PageMerge(original, count, ledger)) {
            for (int i = 0; i < rows; i++) {
                boolean promote = (i % 17) == 0;
                shared.keep(i, promote);
                if (promote) {
                    var c = original.columns().get(i);
                    full.add(new Column(c.x(), c.z(), c.solidTopY(), c.waterTopY(), c.wet(), c.material(),
                        c.materialDepth(), c.materialSource(), c.bareBedrock(), c.geometrySource(), c.section(), c.faces(), c.layers()));
                } else full.copy(original, i);
                if ((i & 7) == 0) {
                    var added = dry(2 * i + 1, -1, 90);
                    full.add(added);
                    shared.insert(added);
                }
            }
            expected = full.finish();
            actual = shared.finish();
        }
        assertEquals(actual.columnBytes(), ledger.live);
        assertTrue(ledger.peak < copy.peak);
        assertArrayEquals(PackedBlockFactsTest.encoded(expected), PackedBlockFactsTest.encoded(actual));
        assertEquals(expected.columns(), actual.columns());
        var mask = (BlockFacts.ColumnIndex) actual.columns();
        for (int i = 0; i < count; i++) {
            var c = expected.columns().get(i);
            assertEquals(c.overridesPlacement(), mask.overridesPlacement(i));
            assertEquals(c, actual.column(c.x(), c.z()));
        }
        assertTrue(original.column(0, -1).sectionOnly());
        System.out.println("WP19 merge rows=" + rows + " union=" + count + " old=" + old
            + " copyLive=" + copy.live + " sharedLive=" + ledger.live + " directory=" + PageMerge.directoryBytes(count));
    }
}
