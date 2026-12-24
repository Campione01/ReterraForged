package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import com.mojang.serialization.Lifecycle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ChunkedVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CompactStoredReader;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseLandBitmap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseMask;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.Exploration;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassKeeper;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LocalSeaRules;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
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
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CompactColumnIndex;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialCarverShield;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFeatureGuard;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlacement;

import static java.nio.file.StandardOpenOption.*;
import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SharedReaderTest {
    private final String domain = "a".repeat(32);
    private final Bounds frame = new Bounds(-128, 0, 128, 128);
    private NativeAdaptiveCoverage census;
    private FluvialReader old, shared;
    private CompactStoredReader pages;
    private int units;
    private FileChannel file;
    private StoredForm form;

    @BeforeAll void publish(@TempDir Path root) throws IOException {
        TestContexts.bootstrapMinecraft();
        units = TestContexts.preset().world().properties.terrainScaler();
        var identity = new ChangeSet.Identity(ChangeSet.Arm.G_CANDIDATE,
            new ChangeSet.Terrain(42, "overworld", "terrain", "registry", "coast", "sample", Double.doubleToRawLongBits(units)),
            "input", "settings", 0, StoredFormFiles.PROD_ALGORITHM_VERSION, AdaptiveFacts.VERSION, ChunkedVectors.PROVISIONAL);
        census = census();
        form = fixture();
        var store = new HydrologyArtifactStore(root, ArtifactLimits.TEST, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
        var keys = StoredFormFiles.write(store, 42, ArtifactFingerprint.hashUtf8("input"), ArtifactFingerprint.hashUtf8("settings"),
            domain, units, ArtifactFingerprint.hashUtf8("sampled"), form);
        long[] mask = new long[16], lake = new long[16];
        mask[0] = 3;
        lake[7] = 1L << 40; // (8,15), also covered by the higher precision shore certificate
        var bases = List.of(new BaseOverridePage(0, 0, lake, new int[]{0}),
            new BaseOverridePage(-3, 3, mask, new int[]{Integer.MIN_VALUE, Float.floatToRawIntBits(0.375f)}));
        file = FileChannel.open(root.resolve("query.vec"), CREATE_NEW, READ, WRITE);
        try (var raster = store.openRaster(keys.raster())) {
            var data = StoredFormFiles.readReaderData(store, keys.raster(), keys.vectors(), raster.header(),
                StoredFormFiles.readHeader(raster.header()));
            old = data.reader(new RasterTileCache(store.directory().resolve(keys.raster().fileName()), raster.index(), 2));
            var hash = ChunkedVectors.write(file, domain, keys.raster(), form, identity, bases, census,
                ArtifactLimits.TEST, HydrologyParallelism.direct(), () -> false);
            pages = CompactStoredReader.open(file, hash, keys.raster(), raster, identity, ArtifactLimits.TEST, () -> false);
            shared = pages.reader();
        }
    }

    @AfterAll void close() throws IOException {
        if (file != null) file.close();
        if (shared != null) shared.close();
        if (old != null) old.close();
    }

    @Test void coldPageCopiesFollowSignedCoordinatesAndRejectChangedBlocks() throws IOException {
        var index = CompactColumnIndex.build(form.blockFacts().columns());
        var wire = new ByteArrayOutputStream();
        index.write(new DataOutputStream(wire));
        byte[] bytes = wire.toByteArray();
        var target = new ByteArrayOutputStream();
        assertEquals(0, pages.copyPage(100, 100, target, () -> false));
        for (int i = 0; i < index.pageCount(); i++) {
            long key = index.pageKey(i);
            int x = ((int) key ^ Integer.MIN_VALUE) << 5, z = (int) (key >> 32) << 5;
            int from = Math.toIntExact(index.pageOffset(i)), length = Math.toIntExact(index.pageLength(i));
            assertEquals(length, pages.copyPage(x + 31, z + 31, target, () -> false));
            assertArrayEquals(Arrays.copyOfRange(bytes, from, from + length), target.toByteArray());
            target.reset();
        }
        // Break the first DEFLATE header of this private one-block fixture after verification.
        file.write(ByteBuffer.wrap(new byte[]{0}), 5L * Integer.BYTES);
        assertThrows(IOException.class, () -> pages.copyPage(7, 7, target, () -> false));
        assertEquals(0, target.size());
    }

    @Test void everyColumnKeepsCensusOwnershipShoreAndPublicationBits() {
        assertNull(old.exactCoverage());
        var exact = shared.exactCoverage();
        assertSame(shared.adaptiveFacts().coverage().exactColumns(), exact);
        assertThrows(IllegalArgumentException.class, () -> shared.baseRawBits(-94, 96));
        var a = new BlockSample();
        var b = new BlockSample();
        for (int z = frame.z0(); z < frame.z1(); z++) {
            for (int x = frame.x0(); x < frame.x1(); x++) {
                assertEquals(census.kindAt(x, z), exact.kindAt(x, z));
                assertEquals(census.unattachedAt(x, z), shared.unattachedAt(x, z));
                assertEquals(old.unattachedAt(x, z), shared.unattachedAt(x, z));
                assertEquals(old.owned(x, z), shared.owned(x, z));
                assertEquals(old.exactColumn(x, z), shared.exactColumn(x, z));
                assertEquals(old.shoreAt(x, z), shared.shoreAt(x, z));
                boolean applied = z == 96 && (x == -96 || x == -95);
                boolean shore = x == 8 && z == 15;
                assertEquals(applied || shore, shared.hasBaseOverride(x, z));
                float normalized = x == -96 ? -0.0f : 0.375f;
                if (applied) assertEquals(Float.floatToRawIntBits(normalized), shared.baseRawBits(x, z));
                double terrain = 90.75;
                // The legacy caller supplies the frozen terrain input, independently of B's mask.
                double expected = old.sampleForPlacement(x, z, applied ? (double) normalized * units : terrain, a);
                double actual = shared.sampleForPlacement(x, z, terrain, b);
                bits(expected, actual);
                if (shore) bits(Math.nextUp(83.0), actual);
                same(a, b);
            }
        }
        old.sampleBeforeShore(-95, 96, 88.5, a);
        shared.sampleBeforeShore(-95, 96, 88.5, b);
        same(a, b);
    }

    private static void bits(double a, double b) {
        assertEquals(Double.doubleToRawLongBits(a), Double.doubleToRawLongBits(b));
    }

    private static void same(BlockSample a, BlockSample b) {
        assertEquals(a.owned, b.owned);
        assertEquals(a.absolute, b.absolute);
        assertEquals(a.landform, b.landform);
        assertEquals(a.stream, b.stream);
        assertEquals(a.lake, b.lake);
        assertEquals(a.relict, b.relict);
        assertEquals(a.terraceLevel, b.terraceLevel);
        assertEquals(a.entrenched, b.entrenched);
        assertEquals(a.cliffBand, b.cliffBand);
        assertEquals(a.exactColumn, b.exactColumn);
        bits(a.height, b.height);
        bits(a.correction, b.correction);
        bits(a.water, b.water);
        bits(a.bed, b.bed);
        bits(a.channelWidth, b.channelWidth);
        bits(a.relative, b.relative);
        bits(a.floor, b.floor);
        bits(a.distanceToWater, b.distanceToWater);
        bits(a.sideCut, b.sideCut);
        bits(a.alluvium, b.alluvium);
    }

    @Test void playersShareTheReaderAcrossPageAndRasterSeams() throws Exception {
        assertSame(shared, pages.reader());
        var start = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var left = workers.submit(() -> { start.await(); comparePath(-1); return null; });
            var right = workers.submit(() -> { start.await(); comparePath(1); return null; });
            left.get();
            right.get();
        }
    }

    private void comparePath(int step) {
        var a = new BlockSample();
        var b = new BlockSample();
        for (int i = -65; i <= 65; i++) {
            int x = i * step;
            old.sampleForClassification(x, 7, 92.0, a);
            shared.sampleForClassification(x, 7, 92.0, b);
            same(a, b);
        }
    }

    private RealisticFluvialOverlay.Island island(FluvialReader reader) {
        return new RealisticFluvialOverlay.Island(reader, frame.x0(), frame.z0(), frame.x1() - 1, frame.z1() - 1);
    }

    private GeneratorContext level(FluvialReader reader) {
        var preset = TestContexts.preset();
        var overlay = new RealisticFluvialOverlay(List.of(island(reader)), units);
        return GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE,
            TestContexts.BATCH_COUNT, false, overlay);
    }

    @Test void realChunkAndItsHaloUseUncachedCheckerboardAndCachedDecisions() {
        var a = level(old);
        var b = level(shared);
        try {
            for (int hits : new int[]{0, 2, 4}) {
                assertEquals(hits, prepareTiles(a, hits));
                assertEquals(hits, prepareTiles(b, hits));
                var plan = FluvialWaterPlacement.plan(a, 0, 0);
                assertFalse(plan.isEmpty());
                assertEquals(plan, FluvialWaterPlacement.plan(b, 0, 0));
            }
            var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
            var biomes = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
            var plains = registry.register(Biomes.PLAINS, biomes.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
            registry.freeze();
            var climate = new BiomeManager((x, y, z) -> plains, 0L);
            var pos = new ChunkPos(0, 0);
            var height = LevelHeightAccessor.create(0, 256);
            var before = new ProtoChunk(pos, UpgradeData.EMPTY, height, registry, null);
            var after = new ProtoChunk(pos, UpgradeData.EMPTY, height, registry, null);
            var stone = Blocks.STONE.defaultBlockState();
            var point = new BlockPos.MutableBlockPos();
            var ca = new Cell();
            var cb = new Cell();
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    assertTrue(a.lookup.applyCell(ca.reset(), x, z, false, false));
                    assertTrue(b.lookup.applyCell(cb.reset(), x, z, false, false));
                    sameCell(ca, cb);
                    assertEquals(FluvialFeatureGuard.wetted(a, ca, x, z), FluvialFeatureGuard.wetted(b, cb, x, z));
                    for (int y = 0; y <= a.levels.scale(ca.height); y++) {
                        before.setBlockState(point.set(x, y, z), stone, false);
                        after.setBlockState(point, stone, false);
                    }
                }
            }
            assertEquals(FluvialCarverShield.forChunk(before, a), FluvialCarverShield.forChunk(after, b));
            assertTrue(FluvialWaterPlacement.place(before, climate, a, stone));
            assertTrue(FluvialWaterPlacement.place(after, climate, b, stone));
            assertTrue(after.getBlockState(point.set(7, 81, 7)).is(Blocks.WATER));
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    for (int y = 0; y < 256; y++) {
                        assertSame(before.getBlockState(point.set(x, y, z)), after.getBlockState(point));
                    }
                }
            }
        } finally {
            a.close();
            b.close();
        }
    }

    private static int prepareTiles(GeneratorContext level, int hits) {
        if (hits > 0) {
            boolean diagonal = hits == 2;
            level.cache.provide(-1, diagonal ? -1 : 0);
            level.cache.provide(0, diagonal ? 0 : -1);
        }
        int cached = 0;
        var cell = new Cell();
        for (int z = -1; z <= 0; z++) {
            for (int x = -1; x <= 0; x++) {
                if (level.lookup.applyCell(cell.reset(), x, z, false, false)) cached++;
            }
        }
        return cached;
    }

    private static void sameCell(Cell a, Cell b) {
        assertEquals(Float.floatToRawIntBits(a.height), Float.floatToRawIntBits(b.height));
        assertEquals(Float.floatToRawIntBits(a.fluvialWaterLevel), Float.floatToRawIntBits(b.fluvialWaterLevel));
        assertEquals(a.fluvialLandform, b.fluvialLandform);
        assertEquals(a.fluvialTerraceLevel, b.fluvialTerraceLevel);
        assertEquals(a.fluvialGorgeWall, b.fluvialGorgeWall);
        assertEquals(a.fluvialBlock, b.fluvialBlock);
        assertEquals(a.fluvialRill, b.fluvialRill);
    }

    @Test void farViewRequestsColdDecisionsThenReadsTheRetainedBackgroundTile() {
        var a = prediction(old);
        var b = prediction(shared);
        assertNotNull(b[7 * 16 + 7].fluvialBlock);
        for (int i = 0; i < a.length; i++) sameCell(a[i], b[i]);
    }

    private Cell[] prediction(FluvialReader reader) {
        var plan = new LandmassSource.Plan(domain, 0, CoarseMask.of(new long[]{0}), null);
        var source = new LandmassSource() {
            @Override public List<Plan> locate(int x, int z) { return List.of(plan); }
            @Override public Outcome compute(Plan p, Work work) { throw new AssertionError("Recomputed stored island"); }
        };
        var keeper = new LandmassKeeper() {
            @Override public Kept recall(LandmassSource.Plan p) { return new Kept(island(reader), null, false, true, 1, null, 0); }
            @Override public Kept keep(LandmassSource.Plan p, int budget, LandmassSource.Computed c, int workers) {
                throw new AssertionError();
            }
            @Override public Kept refuse(LandmassSource.Plan p, int budget, LandmassSource.Refused refusal) {
                throw new AssertionError();
            }
        };
        var bitmap = new CoarseLandBitmap((x, z) -> x == 0 && z == 0);
        try (var overlay = new LazyFluvialOverlay(bitmap, source, LocalSeaRules.PROVISIONAL, units,
                Exploration.inMemory(1).withKeeper(keeper))) {
            var preset = TestContexts.preset();
            var context = GeneratorContext.makeBackground(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE,
                TestContexts.BATCH_COUNT, false, overlay);
            var box = context.generator.hydrologyFootprint(0, 0);
            int x0 = box.minX(), z0 = box.minZ(), x1 = box.maxX(), z1 = box.maxZ();
            try (var lease = overlay.retainRange(x0, z0, x1, z1)) {
                assertFalse(FluvialOverlay.ready(overlay, x0, z0, x1, z1));
                FluvialOverlay.request(overlay, x0, z0, x1, z1, FluvialOverlay.Priority.FAR_VIEW);
                // The real owner can join the request. Prediction only consumes a ready rectangle.
                overlay.resolve(x0, z0, x1, z1);
                assertTrue(FluvialOverlay.ready(overlay, x0, z0, x1, z1));
                assertEquals(FluvialOverlay.RangeStatus.DECISIONS_READY, overlay.classifyRange(x0, z0, x1, z1));
                var tile = context.cache.provide(0, 0);
                Cell[] cells = new Cell[256];
                for (int i = 0; i < cells.length; i++) {
                    cells[i] = new Cell();
                    cells[i].copyFrom(tile.lookup(i & 15, i >>> 4));
                }
                assertEquals(0, overlay.stats().tilePoolWaits());
                return cells;
            } finally {
                context.close();
            }
        }
    }

    private NativeAdaptiveCoverage census() {
        try (var parallel = new RowParallel(1, null, SolveControl.NONE)) {
            return new NativeAdaptiveCoverage(frame, SolveControl.NONE, NativeAdaptiveTerrain.bandRows(frame), parallel,
                new NativeCensusMetrics(), (from, to) -> new NativeAdaptiveCoverage.EncodedBand() {
                    @Override public void encode(int z, NativeAdaptiveCoverage.RowRuns row) {
                        row.add(1, Kind.GUARD);
                        row.add(2, Kind.FOREIGN);
                        row.add(3, Kind.SEA);
                        if (z == 7) {
                            row.add(64, Kind.OWNED);
                            row.addUnattached(65);
                        }
                        row.add(256, Kind.OWNED);
                    }
                    @Override public void accept(int z, int left, int right, Kind kind) {}
                    @Override public void finish() {}
                });
        }
    }

    private StoredForm fixture() {
        var header = new StoredForm.Header(StoredForm.VERSION, -128, 0, 1, 256, 128, 63, new ReadParameters());
        var tiles = new StoredForm.Tile[2];
        int edge = StoredForm.EDGE;
        for (int tx = 0; tx < tiles.length; tx++) {
            var flags = new byte[edge * edge];
            for (int z = 0; z < 128; z++) {
                for (int i = 0; i < edge; i++) {
                    int x = -128 + tx * StoredForm.TILE + i - StoredForm.APRON_LO;
                    if (frame.contains(x, z) && census.kindAt(x, z) == Kind.OWNED && !census.unattachedAt(x, z)) {
                        flags[(z + StoredForm.APRON_LO) * edge + i] = StoredForm.OWNED;
                    }
                }
            }
            tiles[tx] = new StoredForm.Tile(tx, 0, new short[flags.length], null, flags, null);
        }
        float[] empty = new float[0];
        int[] none = new int[0];
        var vectors = ChannelVectors.of(new int[]{0}, empty, empty, empty, empty, empty, none, none, new byte[0],
            new float[]{88}, new int[]{1}, -128, 0, 9, 5, new int[46], none);
        // Two legacy leaves. Only the native runs identify the unattached column inside the first leaf.
        var data = ByteBuffer.allocate(4 * (4 + 8 + 2 * 11) + 36);
        data.putInt(1).putInt(1).putInt(0).putInt(2);
        data.putInt(frame.x0()).putInt(frame.z0()).putInt(frame.x1()).putInt(frame.z1());
        data.putInt(128).putInt(32).putInt(8).putInt(2);
        for (int x = -128; x < 128; x += 128) {
            var leaf = new Bounds(x, 0, x + 128, 128);
            var counts = census.coverage(leaf);
            data.putInt(x).putInt(0).putInt(x + 128).putInt(128).putInt(128);
            for (var kind : Kind.values()) data.putInt(Math.toIntExact(counts.area(kind)));
            data.putInt(leaf.centerX()).putInt(leaf.centerZ());
        }
        data.putInt(8).putInt(15).putDouble(Math.nextUp(83.0)).putDouble(81).putDouble(88).putInt(0);
        var form = new StoredForm(header, tiles, vectors, null, AdaptiveFacts.decode(data.array()));
        var rows = new ArrayList<Column>();
        for (int z = 0; z < 32; z++) {
            for (int x = -16; x < 32; x++) {
                if (x == 8 && z == 15) continue;
                if (x >= 5 && x <= 10 && z >= 5 && z <= 10) {
                    rows.add(new Column(x, z, 80, 83, WetKind.RIVER, Material.BED_GRAVEL, 1, 6, false, 6, null,
                        List.of(), List.of(new Layer(Material.BED_GRAVEL, 6, 80, 80))));
                } else {
                    rows.add(new Column(x, z, 94, NO_Y, WetKind.DRY, Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of()));
                }
            }
        }
        rows.add(new Column(-95, 96, 80, 83, WetKind.RIVER, Material.BED_GRAVEL, 1, 6, false, 6,
            new BlockFacts.Section(90, 81, -0.0, Math.nextUp(1.5)), List.of(),
            List.of(new Layer(Material.BED_GRAVEL, 6, 80, 80)), true));
        rows.add(new Column(-33, 7, 90, NO_Y, WetKind.DRY, Material.TALUS, 1, 5, false, NO_KEY, null,
            List.of(new BlockFacts.Face(1, 87, 89, Material.TALUS, 5)),
            List.of(new Layer(Material.TALUS, 4, 88, 89), new Layer(Material.TALUS, 5, 90, 90)), false, true));
        return form.withBlockFacts(census.withUnattachedRuns(BlockFacts.of(rows)));
    }
}
