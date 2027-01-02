package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredFormReaders;

class DryRiversTest {
    @Test void theLastPoolNarrowsWithTheRiverButKeepsWaterUpToTheSill() {
        var network = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var form = DryRivers.lay(valley(network), network.streams, SolveControl.NONE);
        form.header.read.softWaters = true;
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            for (int x = 176; x <= 184; x++) {
                reader.sample(x, 400, 90, out);
                assertEquals(90, out.water);
            }
            reader.sample(184, 403, 90, out);
            assertTrue(Double.isNaN(out.water));
            reader.sample(188, 400, 88, out);
            assertTrue(Double.isNaN(out.water));
            assertTrue(out.height >= 91);
            double previous = 91;
            for (int x = 192; x <= 206; x++) {
                reader.sample(x, 400, 90, out);
                assertTrue(Double.isNaN(out.water));
                assertTrue(previous - out.height <= 1, "sill step at " + x);
                previous = out.height;
            }
            assertTrue(previous < 90);
        }
    }

    /** Behind the sand of the last pool nothing narrows the bed that the river has left, on either side. */
    @Test void aDryBedIsAsWideAsTheRiverThatHasLeftIt() {
        var network = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var form = DryRivers.lay(valley(network), network.streams, SolveControl.NONE);
        form.header.read.softWaters = true;
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            for (int x = 200; x <= 380; x++) {
                if (Math.abs(x - 260) < 10) continue;
                for (int side = -1; side <= 1; side += 2) for (int d = 0; d <= 4; d++) {
                    reader.sample(x, 400 + side * d, 100, out);
                    assertEquals(d < 4, out.relict == 3, x + "/" + (400 + side * d));
                }
            }
        }
    }

    @Test void tiedEndsRetainBothInflowsAndOnlyPullBackTheWiderRim() {
        var form = GateFixtures.flatForm(0, null, 0, 0);
        var a = new GateFixtures.Drawn().at(400, 600, 62, 64).to(400, 400, 62, 64, 8);
        var b = new GateFixtures.Drawn().at(600, 400, 62, 12).to(400, 400, 62, 12, 8);
        var v = GateFixtures.drawnVectors(form, a, b);
        form.header.read.softWaters = true;
        var tied = new StoredForm(form.header, form.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        try (var reader = FluvialReader.forVerification(tied)) {
            var out = new BlockSample();
            for (int d = 0; d <= 40; d++) {
                reader.sample(400, 400 + d, 65, out);
                assertEquals(62, out.water);
                reader.sample(400 + d, 400, 65, out);
                assertEquals(62, out.water);
            }
            var radii = new java.util.HashSet<Integer>();
            for (int x = 380; x <= 400; x++) {
                for (int z = 367; z < 400; z++) {
                    reader.sample(x, z, 65, out);
                    if (!Double.isFinite(out.water)) continue;
                    radii.add((int) Math.round(Math.hypot(x - 400, z - 400)));
                    break;
                }
            }
            assertTrue(radii.size() >= 3, radii.toString());
        }
    }

    @Test
    void onlyAnInflowWithWaterCanRestartTheDryTrunk() {
        var network = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var form = valley(network);
        var packed = DryRivers.lay(form, network.streams, SolveControl.NONE);
        var v = packed.vectors;
        assertArrayEquals(new byte[] {ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_ACTIVE,
            ChannelVectors.KIND_DRY_RIVER, ChannelVectors.KIND_DRY_RIVER, ChannelVectors.KIND_OXBOW}, v.kind);
        assertArrayEquals(new int[] {3, -1, 1, 1, 3, -1}, v.receiving);
        assertEquals(3, v.parent[5]);
        assertEquals(ChannelVectors.END_CLOSED, v.end[5]);
        assertEquals(0, v.sourceStream(1));
        assertEquals(1, v.sourceStream(4));
        assertEquals(-1, v.sourceStream(-1));
        assertEquals(180, v.x[v.start[3]]);
        assertEquals(400, v.x[v.start[1]]);
        assertEquals(RiverTypes.WADI | RiverTypes.GORGE, v.table.types.type()[v.table.types.pieceAt(v.table.start[3])] & 255);
        assertEquals(RiverTypes.DESERT_GUEST, v.table.types.type()[v.table.types.pieceAt(v.table.start[1])]);
        assertFalse(form.vectors.hasDryRivers());
        var wet = DryRivers.activeNetwork(network, v);
        assertEquals(3, wet.streams.size());
        assertSame(network.streams.getFirst().nodes, wet.streams.get(1).nodes);
        assertEquals(75, wet.streams.get(1).param[0]);
        assertEquals(400, wet.streams.get(1).x[0]);
        var supply = new RiverDeltas.Rivers(new int[] {73, -1, -1}, new double[] {77, 0, 0}, new double[] {23, 0, 0},
            new double[] {8, 0, 0}, new double[] {2, 0, 0});
        var outlets = DryRivers.outlets(v, supply);
        assertArrayEquals(new int[] {-1, 73, -1, -1, -1}, outlets.outlet());
        assertEquals(23, outlets.sediment()[1]);
        assertEquals(77, outlets.discharge()[1]);
        checkWater(packed);
    }

    @Test
    void aCloseWetJoinLeavesASillAcrossTheWholeDryBed() {
        var network = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var packed = DryRivers.lay(valley(network, 188), network.streams, SolveControl.NONE);
        var v = packed.vectors;
        assertEquals(180, v.x[v.start[3]]);
        assertEquals(188, v.x[v.start[1]]);
        assertEquals(1, v.receiving[2]);
        try (var reader = new FluvialReader(packed)) {
            checkSill(reader, 181, 184);
        }
    }

    @Test
    void aDiagonalWetTributaryLeavesASillAcrossTheWholeDryBed() {
        var network = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var wet = new GateFixtures.Drawn().at(128, 460, 90, 6).to(188, 400, 90, 6, 4);
        var packed = DryRivers.lay(valley(network, wet), network.streams, SolveControl.NONE);
        var v = packed.vectors;
        assertEquals(176, v.x[v.start[3]]);
        assertEquals(188, v.x[v.start[1]]);
        assertEquals(400, v.z[v.start[1]]);
        assertEquals(1, v.receiving[2]);
        try (var reader = new FluvialReader(packed)) {
            checkSill(reader, 177, 180);
            var out = new BlockSample();
            reader.sample(181, 403, 88, out);
            assertEquals(90, out.water);
            assertEquals(2, out.stream);
            reader.sample(184, 400, 88, out);
            assertEquals(90, out.water);
            assertEquals(2, out.stream);
        }
    }

    private static void checkSill(FluvialReader reader, int pool, int sill) {
        var out = new BlockSample();
        reader.sample(pool, 400, 88, out);
        assertEquals(BlockSample.OXBOW, out.landform);
        assertEquals(90, out.water);
        assertEquals(0, RiverCurrent.at(reader, pool, 400, out));
        for (int z = 397; z <= 403; z++) {
            reader.sample(sill, z, 88, out);
            assertTrue(Double.isNaN(out.water), "dry sill at z=" + z);
            assertEquals(ColumnClass.PLACE_DRY_BED, ColumnClass.place(out.columnClass));
            assertTrue(out.height >= 91, "solid sill at z=" + z);
        }
        reader.sample(188, 400, 88, out);
        assertEquals(90, out.water);
        assertEquals(1, out.stream);
    }

    @Test
    void theLastPoolAndSillSurviveTheProductionWriter(@TempDir Path directory) throws IOException {
        var network = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var packed = DryRivers.lay(valley(network).withCurrentVersion(), network.streams, SolveControl.NONE);
        var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
        var seal = ArtifactFingerprint.hashUtf8("dry river");
        var files = StoredFormFiles.write(store, 42L, seal, seal, "1".repeat(32), 256, seal, packed);
        var read = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, files.raster(), files.vectors());
        assertEquals(ContentHash.of(packed), ContentHash.of(read));
        assertEquals(packed.vectors.table, read.vectors.table);
        checkWater(read);
    }

    @Test
    void onlyTheDryPartitionEndClosesOnReload(@TempDir Path directory) throws Exception {
        var ground = GateFixtures.flatForm(0, null, 0, 0);
        var lines = GateFixtures.drawnVectors(ground,
            new GateFixtures.Drawn().at(100, 200, 90, 8).to(500, 200, 90, 8, 4),
            new GateFixtures.Drawn().at(100, 400, 90, 8).to(500, 400, 90, 8, 4),
            new GateFixtures.Drawn().at(260, 100, 90, 6).to(260, 200, 90, 6, 4));
        // Two partition terminals as ChannelVectors builds them, and a real tributary of the dry one.
        Arrays.fill(lines.end, ChannelVectors.END_JOIN);
        lines.receiving[2] = 0;
        int[] rows = RiverTable.rowStarts(lines.start, lines.x, lines.z);
        var vectors = RiverTable.attach(lines, RiverTable.neutralColumns(rows[3], 1), new int[] {0, rows[1], rows[2]},
            new byte[] {RiverTypes.WADI, RiverTypes.DESERT_GUEST, RiverTypes.WADI}, new byte[] {-1, -1, -1});
        var form = new StoredForm(ground.header, ground.tiles, lines).withTableVectors(vectors).withCurrentVersion();
        var packed = DryRivers.lay(form, java.util.List.of(stream(lines, 0), stream(lines, 1), stream(lines, 2)), SolveControl.NONE);
        var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
        var seal = ArtifactFingerprint.hashUtf8("dry divide");
        String domain = "1".repeat(32);
        var files = StoredFormFiles.write(store, 42L, seal, seal, domain, 256, seal, packed);
        var reader = StoredFormReaders.require(domain, StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.PROD_ALGORITHM_VERSION);
        var content = reader.verifyContent(store, store.directory().resolve(files.raster().fileName()), files.raster(), files.vectors());
        assertEquals(files.storedFormHash(), content.raster().header().storedFormHash());
        assertArrayEquals(new byte[] {ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_DRY_RIVER, ChannelVectors.KIND_DRY_RIVER}, packed.vectors.kind);
        assertArrayEquals(new int[] {-1, -1, 1}, packed.vectors.receiving);
        assertArrayEquals(new byte[] {ChannelVectors.END_JOIN, ChannelVectors.END_CLOSED, ChannelVectors.END_JOIN}, packed.vectors.end);
    }

    @Test
    void aDrySourceKeepsItsOceanOutletAndItsLonePoolNeverFeedsTheBed() {
        var network = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var ground = GateFixtures.flatForm(0, null, 0, 0);
        var lines = GateFixtures.drawnVectors(ground, new GateFixtures.Drawn().at(100, 200, 90, 8).to(500, 200, 90, 8, 4));
        var stream = stream(lines, 0);
        network.streams.add(stream);
        var rows = RiverTable.rowStarts(lines.start, lines.x, lines.z);
        var columns = RiverTable.neutralColumns(rows[1], 1);
        columns[RiverTable.Column.REACH.ordinal()][20] = ColumnClass.PLACE_POOL;
        var vectors = RiverTable.attach(lines, columns, new int[] {0, 42}, new byte[] {RiverTypes.WADI, RiverTypes.MOUTH},
            new byte[] {-1, -1});
        var form = new StoredForm(ground.header, ground.tiles, lines).withTableVectors(vectors);
        var packed = DryRivers.lay(form, network.streams, SolveControl.NONE);
        var v = packed.vectors;
        assertArrayEquals(new byte[] {ChannelVectors.KIND_DRY_RIVER, ChannelVectors.KIND_OXBOW}, v.kind);
        assertEquals(ChannelVectors.END_OCEAN, v.end[0]);
        assertEquals(0, v.parent[1]);
        assertEquals(ChannelVectors.END_CLOSED, v.end[1]);
        try (var r = new FluvialReader(packed)) {
            var out = new BlockSample();
            r.sample(181, 200, 90, out);
            assertEquals(89, out.water);
            assertEquals(BlockSample.OXBOW, out.landform);
            for (int x : new int[] {112, 200, 340, 480}) {
                r.sample(x, 200, 90, out);
                assertTrue(Double.isNaN(out.water));
            }
        }
    }

    /** The store holds the spill height of a dry hollow, and the reader leaves its floor far under it. */
    @Test
    void noLonePoolStandsAtTheFillOfADryHollow() {
        for (int fill : new int[] {0, 10}) {
            var network = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
            var flat = GateFixtures.flatForm(0, null, 0, 0);
            var h = flat.header;
            h.read.confinedTerrainWrites = true;
            int nodes = h.width * h.height;
            float[] change = new float[nodes], height = new float[nodes];
            byte[] flags = new byte[nodes], details = new byte[nodes];
            Arrays.fill(change, fill);
            Arrays.fill(height, 90);
            Arrays.fill(flags, (byte) (StoredForm.OWNED | StoredForm.FILLED));
            Arrays.fill(details, (byte) StoredForm.WRITE_SUPPORT);
            var lines = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 90, 8).to(500, 200, 90, 8, 4));
            network.streams.add(stream(lines, 0));
            var columns = RiverTable.neutralColumns(RiverTable.rowStarts(lines.start, lines.x, lines.z)[1], 1);
            columns[RiverTable.Column.REACH.ordinal()][20] = ColumnClass.PLACE_POOL;
            var vectors = RiverTable.attach(lines, columns, new int[] {0, 42}, new byte[] {RiverTypes.WADI, RiverTypes.MOUTH},
                new byte[] {-1, -1});
            var tiles = StoredForm.buildTiles(h, change, height, flags, new short[nodes], new byte[nodes], null, details);
            var packed = DryRivers.lay(new StoredForm(h, tiles, lines).withTableVectors(vectors), network.streams, SolveControl.NONE);
            assertEquals(fill == 0 ? 2 : 1, packed.vectors.kind.length);
            if (fill > 0) {
                packed.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
                try (var reader = new FluvialReader(packed)) {
                    var meadow = new BlockSample();
                    var centre = new BlockSample();
                    reader.sample(300, 208, 80, meadow);
                    reader.sample(300, 200, 80, centre);
                    assertTrue(Double.isNaN(meadow.water) && Double.isNaN(centre.water));
                    assertTrue(meadow.height > 80 && meadow.height < 82);
                    assertEquals(ColumnClass.PLACE_DRY_BED, ColumnClass.place(centre.columnClass));
                    assertEquals(2, meadow.height - centre.height, 1e-9);
                }
            }
        }
    }

    @Test
    void theMouthSwitchAloneControlsSplittingOfTypedRows() {
        var ground = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(ground, new GateFixtures.Drawn().at(100, 200, 90, 8).to(500, 200, 90, 8, 4));
        var form = new StoredForm(ground.header, ground.tiles, v);
        var stream = stream(v, 0);
        var kinds = new byte[stream.x.length];
        Arrays.fill(kinds, (byte) RiverTypes.WADI);
        var along = Arrays.stream(stream.param).map(p -> 4 * p).toArray();
        stream.kinds = new RiverKinds(stream.param, along, stream.width, kinds, new byte[kinds.length], kinds);
        var rivers = java.util.List.of(stream);
        String key = "rtf.fluvial." + RiverPieces.MOUTHS.key(), typed = "rtf.fluvial." + RiverPieces.TYPES.key();
        String before = System.getProperty(key), wasTyped = System.getProperty(typed);
        StoredForm packed;
        try {
            System.setProperty(typed, "true");
            System.setProperty(key, "false");
            var wet = RiverTable.lay(form, rivers);
            assertFalse(wet.vectors.hasDryRivers());
            assertSame(v.x, wet.vectors.x);
            System.setProperty(key, "true");
            packed = RiverTable.lay(form, rivers);
            assertTrue(packed.vectors.isDry(0));
            System.setProperty(key, "false");
            assertTrue(packed.vectors.isDry(0));
            try (var reader = new FluvialReader(packed)) {
                var out = new BlockSample();
                reader.sample(108, 200, 90, out);
                assertTrue(Double.isNaN(out.water));
                assertEquals(ColumnClass.PLACE_DRY_BED, ColumnClass.place(out.columnClass));
            }
        } finally {
            restore(key, before);
            restore(typed, wasTyped);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) System.clearProperty(key);
        else System.setProperty(key, value);
    }

    private static void checkWater(StoredForm form) {
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            reader.sample(184, 400, 90, out);
            assertEquals(BlockSample.OXBOW, out.landform);
            assertEquals(90, out.water);
            assertEquals(0, RiverCurrent.at(reader, 184, 400, out));
            for (int x = 188; x < 192; x++) {
                reader.sample(x, 400, 88, out);
                assertTrue(Double.isNaN(out.water));
                assertTrue(out.height >= 91, "solid sill at " + x);
            }
            for (int x : new int[] {208, 244, 260, 300, 390}) {
                reader.sample(x, 400, 90, out);
                assertTrue(Double.isNaN(out.water), "dry bed at " + x);
                assertEquals(ColumnClass.PLACE_DRY_BED, ColumnClass.place(out.columnClass));
            }
            reader.sample(420, 400, 90, out);
            assertEquals(90, out.water);
            assertEquals(1, out.stream);
        }
    }

    private static StoredForm valley(ChannelNetwork network) {
        return valley(network, 400);
    }

    private static StoredForm valley(ChannelNetwork network, int wetJoin) {
        return valley(network, new GateFixtures.Drawn().at(wetJoin, 500, 90, 6).to(wetJoin, 400, 90, 6, 4));
    }

    private static StoredForm valley(ChannelNetwork network, GateFixtures.Drawn wet) {
        var ground = GateFixtures.flatForm(0, null, 0, 0);
        var main = new GateFixtures.Drawn().at(100, 400, 90, 8).to(500, 400, 90, 8, 4);
        var dry = new GateFixtures.Drawn().at(260, 300, 90, 6).to(260, 400, 90, 6, 4);
        var v = GateFixtures.drawnVectors(ground, main, dry, wet);
        for (int s = 0; s < v.streamCount; s++) {
            if (s > 0) {
                v.end[s] = ChannelVectors.END_JOIN;
                v.receiving[s] = 0;
            }
            network.streams.add(stream(v, s));
        }
        int[] rows = RiverTable.rowStarts(v.start, v.x, v.z);
        byte[][] columns = RiverTable.neutralColumns(rows[3], 1);
        var table = RiverTable.of(v.start, v.x, v.z, columns, new int[] {0, 20, 30, rows[1], rows[2]},
            new byte[] {RiverTypes.MEANDERING, (byte) (RiverTypes.WADI | RiverTypes.GORGE), RiverTypes.DESERT_GUEST,
                RiverTypes.WADI, RiverTypes.POOL_RIFFLE}, new byte[] {-1, -1, -1, -1, -1});
        return new StoredForm(ground.header, ground.tiles, v).withRiverTable(table);
    }

    private static ChannelNetwork.Stream stream(ChannelVectors v, int s) {
        var stream = new ChannelNetwork.Stream();
        int first = v.start[s], n = v.start[s + 1] - first;
        stream.nodes = new int[n];
        stream.x = new double[n];
        stream.z = new double[n];
        stream.width = new double[n];
        stream.water = new double[n];
        stream.bed = new double[n];
        stream.param = new double[n];
        for (int i = 0; i < n; i++) {
            stream.x[i] = v.x[first + i];
            stream.z[i] = v.z[first + i];
            stream.width[i] = v.width[first + i];
            stream.water[i] = v.water[first + i];
            stream.bed[i] = stream.water[i] - v.depth[first + i];
            stream.param[i] = i;
        }
        return stream;
    }
}
