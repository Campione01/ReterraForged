package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

class DryMaterialTest {
    private static final int WIDTH = 12;
    private static final int SLOPE = 8 * WIDTH + 8;
    private static final Round6Contracts.Quantizer QUANTIZER = new Round6Contracts.Quantizer() {
        public int solidTopY(double ground) { return (int) ground; }
        public int waterTopY(double water) { return (int) Math.floor(water); }
    };

    @Test
    void drySlopeKeepsItsLandformFromPublicationToThePreview(@TempDir Path directory) throws IOException {
        int n = WIDTH * WIDTH;
        var read = new ReadParameters();
        read.riverSurface = true;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 4, WIDTH, WIDTH, 64, read);
        var flags = new byte[n];
        var cover = new byte[n];
        var ground = new float[n];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(ground, 80);
        cover[SLOPE] = cover[SLOPE + 1] = 8;
        var tiles = StoredForm.buildTiles(header, new float[n], ground, flags, new short[n], new byte[n], cover, new byte[n], null);
        int side = 1 + (int) Math.ceil((WIDTH - 1) * header.spacing / ChannelVectors.INDEX_CELL);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, side, side, new int[side * side + 1], new int[0]);
        var form = new StoredForm(header, tiles, vectors).withRiverTable(RiverTable.neutral(vectors, 1));
        var state = new ErosionState(new Lattice(WIDTH, WIDTH, 4), ground, flags, ground, ground, 64);
        state.alluvium = new float[n];
        state.alluvium[SLOPE] = state.alluvium[SLOPE + 1] = 2;
        state.finalSlopeCover = Map.of(SLOPE, new ErosionState.SlopeCover(Material.TALUS, 2, 80, 2),
            SLOPE + 1, new ErosionState.SlopeCover(Material.COLLUVIAL_SLOPE, 2, 80, 2));
        var rows = BlockCompositionAssembly.compile(form, state, (x, z) -> 80.25, QUANTIZER, SolveControl.NONE);
        var key = ArtifactFingerprint.hashUtf8("dry slope");
        var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
        var files = StoredFormFiles.write(store, 42, key, key, "a".repeat(32), 256, key, form.withBlockFacts(rows.facts()));
        var loaded = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, files.raster(), files.vectors());
        var id = new PreviewProjection.Identity("slope", 0);
        var request = new PreviewProjection.Request(PreviewProjection.Status.READY, id);
        try (var reader = new FluvialReader(loaded)) {
            for (int x : new int[]{32, 36}) {
                var expected = x == 32 ? Material.TALUS : Material.COLLUVIAL_SLOPE;
                assertEquals(expected, reader.exactColumn(x, 32).material());
                var pixel = new PreviewProjection.Pixel();
                assertTrue(PreviewProjection.sample(id, request, (a, b) -> 80.25, reader, QUANTIZER, x, 32, pixel));
                assertEquals(expected, pixel.legend());
                assertEquals(80, pixel.solidY());
            }
        }
    }

    @Test
    void dryDepositsAndIndependentSlopesSurviveReopeningWithoutPlacingGroundOrWater() {
        int count = WIDTH * WIDTH;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 4, WIDTH, WIDTH, 64, new ReadParameters());
        byte[] flags = new byte[count], flags2 = new byte[count], cover = new byte[count];
        float[] laid = new float[count], ground = new float[count], dz = new float[count];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(ground, 100);
        for (int z = 1; z <= 5; z++) for (int x = 1; x <= 5; x++) {
            int at = z * WIDTH + x;
            laid[at] = dz[at] = 3.25F;
            ground[at] += dz[at];
            flags2[at] = StoredForm.RAISED | StoredForm.DEPOSIT;
        }
        flags[3 * WIDTH + 3] |= StoredForm.FLOODPLAIN;
        flags2[3 * WIDTH + 3] = StoredForm.RAISED;
        cover[SLOPE] = cover[SLOPE + 1] = 8;
        var tiles = StoredForm.buildTiles(header, dz, ground, flags, new short[count], new byte[count], cover, flags2, SparseColumns.of(0f, laid));
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
        var form = new StoredForm(header, tiles, vectors);
        var state = new ErosionState(new Lattice(WIDTH, WIDTH, 4), ground, flags, ground, ground, 64);
        state.alluvium = new float[count];
        state.alluvium[SLOPE] = state.alluvium[SLOPE + 1] = 2;
        state.finalSlopeCover = Map.of(SLOPE, new ErosionState.SlopeCover(Material.COLLUVIAL_SLOPE, 2, 100, 2),
            SLOPE + 1, new ErosionState.SlopeCover(Material.TALUS, 2, 99, 2));
        AdaptiveLakeShore.OwnedBase base = (x, z) -> x == 14 && z == 12 ? Double.NaN : 100.25;
        var composition = BlockCompositionAssembly.compile(form, state, base, QUANTIZER, SolveControl.NONE);
        var rows = SurfaceMaterial.finish(form, state, composition.facts().columns(), base, QUANTIZER, SolveControl.NONE);
        var encoded = form.withBlockFacts(BlockFacts.of(rows)).adaptiveFacts().encode();
        var reopened = AdaptiveFacts.decode(encoded);
        assertArrayEquals(encoded, reopened.encode());
        var reader = new FluvialReader(new StoredForm(header, tiles, vectors, form.captures, reopened));
        var plain = reader.exactColumn(13, 12);
        assertTrue(plain.materialOnly());
        assertFalse(plain.overridesPlacement());
        assertEquals(Material.ALLUVIAL_PLAIN, plain.material());
        assertEquals(3, plain.materialDepth());
        assertEquals(3 * WIDTH + 3, plain.materialSource());
        assertEquals(Material.ALLUVIAL_PLAIN, reader.exactColumn(16, 12).material());
        assertNull(reader.exactColumn(14, 12), "uncertified placement");
        assertNull(reader.exactColumn(36, 32), "stale slope credit");
        assertNull(reader.exactColumn(33, 32), "slope evidence belongs only to its exact node");
        var slope = reader.exactColumn(32, 32);
        assertEquals(Material.COLLUVIAL_SLOPE, slope.material());
        assertEquals(SLOPE, slope.materialSource());
        var span = reader.materialAt(32, 32, -64, 320, 100, NO_Y, null);
        assertEquals(99, span.layer(0).bottomY());
        assertEquals(100, span.layer(0).topY());
        assertNull(reader.materialAt(32, 32, -64, 320, 101, NO_Y, null));
        var baseline = new FluvialReader(form);
        for (double raw : new double[]{100.25, 108.75, 50}) {
            var before = new BlockSample();
            var after = new BlockSample();
            baseline.sample(32, 32, raw, before);
            reader.sample(32, 32, raw, after);
            assertEquals(before.height, after.height);
            assertEquals(before.water, after.water);
            assertEquals(before.landform, after.landform);
            assertEquals(before.absolute, after.absolute);
            assertEquals(before.correction, after.correction);
        }
    }
}
