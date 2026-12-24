package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ChunkDirectory;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ChunkedVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BaseOverridePage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Layer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

import static java.nio.file.StandardOpenOption.*;
import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChunkedVectorsTest {
    private final String domain = "c".repeat(32);
    private final ChangeSet.Identity id = new ChangeSet.Identity(ChangeSet.Arm.G_CANDIDATE,
        new ChangeSet.Terrain(42, "overworld", "terrain", "registry", "coast", "sample", Double.doubleToRawLongBits(256)),
        "input", "settings", 0, StoredFormFiles.PROD_ALGORITHM_VERSION, AdaptiveFacts.VERSION, ChunkedVectors.PROVISIONAL);
    private final Bounds frame = new Bounds(-128, 0, 128, 128);
    private final NativeAdaptiveCoverage census = census(frame);
    private HydrologyArtifactStore store;
    private StoredFormFiles.Written keys;
    private StoredForm original;
    private List<BaseOverridePage> bases;
    private Path single, parallel;
    private ArtifactFingerprint expected;
    private byte[] wire;

    @BeforeAll void sameInput(@TempDir Path dir) throws IOException {
        original = fixture();
        store = new HydrologyArtifactStore(dir, ArtifactLimits.TEST, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
        keys = StoredFormFiles.write(store, 42, ArtifactFingerprint.hashUtf8("input"), ArtifactFingerprint.hashUtf8("settings"),
            domain, 256, ArtifactFingerprint.hashUtf8("sampled"), original);
        long[] mask = new long[16];
        mask[0] = 1;
        bases = List.of(new BaseOverridePage(-1, 0, mask, new int[] {Float.floatToRawIntBits(-0.0f)}));
        single = dir.resolve("single.vec");
        parallel = dir.resolve("parallel.vec");
        expected = write(single, HydrologyParallelism.direct());
        try (var pool = HydrologyScheduler.production(2)) {
            assertEquals(2, pool.workers());
            assertEquals(expected, write(parallel, pool));
        }
        wire = Files.readAllBytes(parallel);
    }

    private ArtifactFingerprint write(Path path, HydrologyParallelism workers) throws IOException {
        try (var file = FileChannel.open(path, CREATE_NEW, WRITE)) {
            return ChunkedVectors.write(file, domain, keys.raster(), original, id, bases, census,
                ArtifactLimits.TEST, workers, () -> false);
        }
    }

    private ChunkedVectors.Verified read(FileChannel file, ArtifactFingerprint digest) throws IOException {
        try (var raster = store.openRaster(keys.raster())) {
            return ChunkedVectors.readVerified(file, digest, keys.raster(), raster, id, ArtifactLimits.TEST, () -> false);
        }
    }

    @Test void oneAndTwoSlotsMatchTheFormalWriterInOriginalOrderAndReadEveryByteOnce() throws IOException {
        assertEquals(-1L, Files.mismatch(single, parallel));
        assertEquals(ArtifactFingerprint.hash(wire), expected);
        var legacy = StoredFormFiles.read(store, ArtifactLimits.TEST, keys.raster(), keys.vectors());
        var once = new Once(wire);
        var verified = read(once, expected);
        assertEquals(wire.length, once.seen.cardinality());
        var directory = verified.directory();
        assertEquals(256 << 10, ChunkDirectory.BLOCK_BYTES);
        assertTrue(directory.blocks().size() >= 3);
        assertEquals(ChunkDirectory.BLOCK_BYTES, directory.blocks().getFirst().rawLength());
        var decoded = verified.form();
        assertNotSame(original.vectors, decoded.vectors);
        assertArrayEquals(original.adaptiveFacts().encode(), legacy.adaptiveFacts().encode());
        assertArrayEquals(legacy.adaptiveFacts().encode(), decoded.adaptiveFacts().encode());
        assertEquals(legacy.blockFacts().columns(), decoded.blockFacts().columns());
        assertEquals(legacy.adaptiveFacts().coverage().leaf(1), decoded.adaptiveFacts().coverage().leaf(1));
        assertTrue(decoded.blockFacts().unattachedAt(-41, 3));
        assertArrayEquals(legacy.tiles[0].support2, decoded.tiles[0].support2);
        assertEquals(ContentHash.of(legacy), ContentHash.of(decoded));
        var canonical = ContentHash.canonical(legacy, id, bases);
        assertArrayEquals(canonical, verified.facts().canonicalHash());
        var exact = decoded.adaptiveFacts().coverage().exactColumns();
        assertSame(verified.facts().pages(), exact);
        assertTrue(exact.unattachedAt(-41, 3));
        assertArrayEquals(ContentHash.coverage(canonical, frame, legacy.blockFacts(),
            (box, sink) -> census.visitRuns(box, sink::accept)), verified.facts().exactCoverageHash());
        assertEquals(Integer.MIN_VALUE, verified.facts().columns().bases().getFirst().bitsAt(-32, 0));
        var a = FluvialReader.forVerification(legacy);
        var b = FluvialReader.forVerification(decoded);
        var before = new BlockSample();
        var after = new BlockSample();
        for (var column : legacy.blockFacts().columns().reversed()) {
            int x = column.x(), z = column.z();
            assertEquals(column, b.exactColumn(x, z));
            a.sample(x, z, 90.75, before);
            b.sample(x, z, 90.75, after);
            assertEquals(before.exactColumn, after.exactColumn);
            assertEquals(Double.doubleToRawLongBits(before.height), Double.doubleToRawLongBits(after.height));
        }
        StoredFormWriter.compareSamples(a, b, (x, z) -> 90.75, domain, () -> false);

        var pages = verified.facts().columns().index();
        int large = 0;
        while (pages.pageLength(large) < ChunkDirectory.BLOCK_BYTES) large++;
        var section = new ByteArrayOutputStream();
        verified.facts().write(section);
        int from = Math.toIntExact(verified.pageOffset(large) - directory.factsOffset());
        int to = Math.toIntExact(from + pages.pageLength(large));
        var page = new ByteArrayOutputStream();
        try (var file = FileChannel.open(parallel, READ)) {
            verified.copyPage(file, large, page, () -> false);
        }
        assertArrayEquals(Arrays.copyOfRange(section.toByteArray(), from, to), page.toByteArray());
        System.out.printf("Chunked vectors: old=%d new=%d logical=%d directory=%d blocks=%d rows=%d verified=%d%n",
            Files.size(store.directory().resolve(keys.vectors().fileName())), wire.length, directory.logicalBytes(),
            directory.directoryBytes(), directory.blocks().size(), directory.columnCount(), once.seen.cardinality());
    }

    // Independent wire offsets: 32 bytes per descriptor, then length, three counts and SHA-256.
    private int footer() { return wire.length - 52; }
    private int directory() { return footer() - 32 * ByteBuffer.wrap(wire).getInt(footer() + 16); }

    @Test void rejectsTruncation() {
        assertThrows(IOException.class, () -> read(new Once(Arrays.copyOf(wire, wire.length - 1)), expected));
    }

    @Test void rejectsOverlappingEncodedOffsets() {
        var bytes = ByteBuffer.wrap(wire.clone());
        bytes.putLong(directory() + 32 + 8, bytes.getLong(directory() + 8));
        var error = assertThrows(IOException.class, () -> read(new Once(bytes.array()), expected));
        assertEquals("Non-contiguous chunk offset at block 1", error.getMessage());
    }

    @Test void rejectsAlteredCrcBeforeConsumingBlock() {
        byte[] changed = wire.clone();
        changed[directory() + 24] ^= 1;
        var error = assertThrows(IOException.class, () -> read(new Once(changed), expected));
        assertEquals("CRC32C mismatch at block 0", error.getMessage());
    }

    @Test void rejectsOverflowingLengthBeforeAllocation() {
        var changed = ByteBuffer.wrap(wire.clone()).putLong(footer(), Long.MAX_VALUE);
        var error = assertThrows(IOException.class, () -> read(new Once(changed.array()), expected));
        assertEquals("Invalid chunked logical length or count", error.getMessage());
    }

    @Test void rejectsWrongLogicalShaEvenWithMatchingFileSha() {
        byte[] changed = wire.clone();
        changed[changed.length - 1] ^= 1;
        var error = assertThrows(IOException.class, () -> read(new Once(changed), ArtifactFingerprint.hash(changed)));
        assertEquals("Chunked logical SHA-256 mismatch", error.getMessage());
    }

    @Test void rejectsWrongFileSha() {
        var error = assertThrows(IOException.class, () -> read(new Once(wire), ArtifactFingerprint.hashUtf8("other")));
        assertEquals("Chunked file SHA-256 mismatch", error.getMessage());
    }

    @Test void rejectsWrongTransportVersionAndCrossFormatReads() throws IOException {
        byte[] changed = wire.clone();
        changed[19] ^= 1;
        assertEquals("transport", assertThrows(UnsupportedArtifactVersionException.class,
            () -> read(new Once(changed), expected)).layer());
        try (var file = FileChannel.open(store.directory().resolve(keys.vectors().fileName()), READ)) {
            assertEquals("format", assertThrows(UnsupportedArtifactVersionException.class, () -> read(file, expected)).layer());
        }
        assertThrows(IOException.class, () -> ArtifactStreams.verify(parallel, keys.vectors(),
            HydrologyArtifactCodecs.production(), ArtifactLimits.TEST));
    }

    private static NativeAdaptiveCoverage census(Bounds frame) {
        try (var parallel = new RowParallel(1, null, SolveControl.NONE)) {
            return new NativeAdaptiveCoverage(frame, SolveControl.NONE, NativeAdaptiveTerrain.bandRows(frame),
                parallel, new NativeCensusMetrics(), (from, to) -> new NativeAdaptiveCoverage.EncodedBand() {
                    @Override public void encode(int z, NativeAdaptiveCoverage.RowRuns row) {
                        // Run ends are exclusive and relative to the left edge of the native frame.
                        if (z == 3) {
                            row.add(-42 - frame.x0(), Kind.OWNED);
                            row.addUnattached(-39 - frame.x0());
                        }
                        row.add(frame.x1() - frame.x0(), Kind.OWNED);
                    }
                    @Override public void accept(int z, int left, int right, Kind kind) {}
                    @Override public void finish() {}
                });
        }
    }

    private StoredForm fixture() {
        var header = new StoredForm.Header(StoredForm.VERSION, -128, 0, 1, 256, 128, 63, new ReadParameters());
        var tiles = new StoredForm.Tile[2];
        for (int tx = 0; tx < tiles.length; tx++) {
            int edge = StoredForm.EDGE;
            byte[] flags = new byte[edge * edge], secondary = new byte[flags.length];
            for (int z = 0; z < header.height; z++) {
                for (int x = 0; x < edge; x++) {
                    int node = tx * StoredForm.TILE + x - StoredForm.APRON_LO;
                    if (node < 0 || node >= header.width) continue;
                    int i = (z + StoredForm.APRON_LO) * edge + x;
                    flags[i] = StoredForm.OWNED;
                    if (z == 7) secondary[i] = StoredForm.CORRIDOR;
                }
            }
            tiles[tx] = new StoredForm.Tile(tx, 0, new short[flags.length], null, flags, null, null, null, secondary);
        }
        float[] empty = new float[0];
        int[] none = new int[0];
        var vectors = ChannelVectors.of(new int[]{0}, empty, empty, empty, empty, empty, none, none, new byte[0],
            new float[]{88}, new int[]{1}, -128, 0, 9, 5, new int[46], none);
        // Existing coverage wire: two adjacent leaves and a certified shore with an exact double base.
        var data = ByteBuffer.allocate(4 * (4 + 8 + 2 * 11) + 36);
        data.putInt(1).putInt(1).putInt(0).putInt(2);
        data.putInt(frame.x0()).putInt(frame.z0()).putInt(frame.x1()).putInt(frame.z1());
        data.putInt(128).putInt(32).putInt(8).putInt(2);
        for (int x = frame.x0(); x < frame.x1(); x += 128) {
            var leaf = new Bounds(x, frame.z0(), x + 128, frame.z1());
            var counts = census.coverage(leaf);
            data.putInt(leaf.x0()).putInt(leaf.z0()).putInt(leaf.x1()).putInt(leaf.z1()).putInt(128);
            for (var kind : Kind.values()) data.putInt(Math.toIntExact(counts.area(kind)));
            data.putInt(leaf.centerX()).putInt(leaf.centerZ());
        }
        data.putInt(8).putInt(15).putDouble(Math.nextUp(83.0)).putDouble(81).putDouble(88).putInt(0);
        var base = new StoredForm(header, tiles, vectors, null, AdaptiveFacts.decode(data.array()));
        var layers = new ArrayList<Layer>();
        for (int i = 1; i <= 27000; i++) layers.add(new Layer(Material.TALUS, i, i, i));
        var large = new Column(31, 1, layers.size(), NO_Y, WetKind.DRY, Material.TALUS, 1, layers.size(),
            false, NO_KEY, null, List.of(), layers);
        var survey = new Column(-33, 3, 80, 83, WetKind.RIVER, Material.BED_GRAVEL, 1, 6, false, 6,
            new BlockFacts.Section(90, 81, -0.0, Math.nextUp(1.5)), List.of(),
            List.of(new Layer(Material.BED_GRAVEL, 6, 80, 80)), true);
        var dry = new Column(-32, 0, 90, NO_Y, WetKind.DRY, Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of());
        return base.withBlockFacts(census.withUnattachedRuns(BlockFacts.of(List.of(survey, large, dry))));
    }

    /** Positional reads only. Fail at the first overlap, including a second pass over a header or trailer. */
    private static final class Once extends FileChannel {
        private final BitSet seen = new BitSet();
        private final byte[] source;

        Once(byte[] source) { this.source = source; }

        @Override public long size() { return source.length; }
        @Override public int read(ByteBuffer target, long position) {
            int start = Math.toIntExact(position);
            if (start >= source.length) return -1;
            int count = Math.min(target.remaining(), source.length - start);
            int overlap = seen.nextSetBit(start);
            assertTrue(overlap < 0 || overlap >= start + count, "Re-read at " + overlap);
            seen.set(start, start + count);
            target.put(source, start, count);
            return count;
        }

        @Override protected void implCloseChannel() {}
        @Override public int read(ByteBuffer dst) { throw new AssertionError(); }
        @Override public long read(ByteBuffer[] dst, int off, int len) { throw new AssertionError(); }
        @Override public int write(ByteBuffer src) { throw new AssertionError(); }
        @Override public int write(ByteBuffer src, long pos) { throw new AssertionError(); }
        @Override public long write(ByteBuffer[] src, int off, int len) { throw new AssertionError(); }
        @Override public long position() { throw new AssertionError(); }
        @Override public FileChannel position(long pos) { throw new AssertionError(); }
        @Override public FileChannel truncate(long size) { throw new AssertionError(); }
        @Override public void force(boolean meta) { throw new AssertionError(); }
        @Override public long transferTo(long pos, long count, WritableByteChannel dst) { throw new AssertionError(); }
        @Override public long transferFrom(ReadableByteChannel src, long pos, long count) { throw new AssertionError(); }
        @Override public MappedByteBuffer map(MapMode mode, long pos, long len) { throw new AssertionError(); }
        @Override public FileLock lock(long pos, long len, boolean shared) { throw new AssertionError(); }
        @Override public FileLock tryLock(long pos, long len, boolean shared) { throw new AssertionError(); }
    }
}
