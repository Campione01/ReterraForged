package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

class GeometryRowsTest {
    private static StoredForm table(boolean surface) {
        var plain = ReleasedReadingTest.landmass();
        var form = plain.withRiverTable(RiverTable.neutral(plain.vectors, plain.header.read.freeboard));
        form.header.read.riverSurface = surface;
        return form;
    }

    private static HydrologyArtifactStore store(Path directory) throws IOException {
        return new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
    }

    private static StoredFormFiles.Written write(HydrologyArtifactStore store, StoredForm form) throws IOException {
        var key = ArtifactFingerprint.hashUtf8("surface rows");
        return StoredFormFiles.write(store, 42, key, key, "a".repeat(32), 256, key, form);
    }

    private static List<Column> examples() {
        var rows = new ArrayList<Column>();
        for (int k = 0; k < 8; k++) rows.add(BlockPagesTest.other(2 * k, 4, 70, k));
        for (var material : List.of(Material.DRY_PALEOCHANNEL, Material.OXBOW_WETLAND)) {
            rows.add(new Column(rows.size() * 2, 4, 72, NO_Y, WetKind.DRY, material, 3, 33, false, 7, null, List.of()));
        }
        rows.add(BlockPagesTest.river(20, 4, 70, 2, new BlockFacts.Section(74, 68, -0.0, 3.14), 13));
        return rows;
    }

    @ExtendWith(RiverLine.class)
    @Test void theTableAloneKeepsAllMaterialSpans(@TempDir Path dir) throws Exception {
        var store = store(dir);
        var form = table(false).withBlockFacts(BlockFacts.of(examples()));
        var files = write(store, form);
        var read = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, files.raster(), files.vectors());
        assertTrue(read.header.read.riverTable);
        assertFalse(read.header.read.riverSurface);
        assertFalse(read.header.read.riverPlants);
        assertEquals(examples(), read.blockFacts().columns());
    }

    private static BlockFacts published(List<Column> rows) {
        try (var writer = new DressedRows.Writer(rows.size(), Lease.none(), true)) {
            rows.forEach(writer::geometry);
            return writer.finish();
        }
    }

    @Test void unpreparedRowsMatchPublicationBeforeHashingAndAfterWriting(@TempDir Path dir) throws Exception {
        var base = table(true);
        var input = BlockFacts.of(examples());
        var form = base.withBlockFacts(input);
        var scar = form.blockFacts().column(16, 4);
        assertEquals(Material.DRY_PALEOCHANNEL, scar.material());
        assertEquals(1, scar.materialDepth());
        assertEquals(7, scar.materialSource());
        assertEquals(3, input.column(16, 4).materialDepth());
        assertEquals(33, input.column(16, 4).materialSource());

        var solved = published(input.columns());
        var expected = base.withBlockFacts(solved);
        assertSame(solved, expected.blockFacts());
        assertEquals(solved.columns(), form.blockFacts().columns());
        var hash = ContentHash.of(expected);
        assertEquals(hash, ContentHash.of(form));
        var store = store(dir);
        var files = write(store, form);
        assertEquals(ArtifactFingerprint.parse(hash), files.storedFormHash());
        var read = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, files.raster(), files.vectors());
        assertEquals(hash, ContentHash.of(read));
        assertEquals(solved.columns(), read.blockFacts().columns());
    }

    @Test void attachingAdaptiveFactsKeepsTheOwnershipRunsWithTheProjectedRows() {
        var base = table(true);
        var raw = BlockFacts.of(examples()).withUnattachedRuns(1, runs -> runs.add(3, 2, 9));
        var form = new StoredForm(base.header, base.tiles, base.vectors, base.captures, AdaptiveFacts.EMPTY.withBlockFacts(raw));
        assertTrue(form.blockFacts().matchesUnattachedRun(0, 3, 2, 9));
        assertEquals(published(raw.columns()).columns(), form.blockFacts().columns());
    }

    @Test void projectedSectionsAndInsertedPlacementsReopenWithoutSpans(@TempDir Path dir) throws Exception {
        var rows = examples();
        var projected = published(rows);
        BlockFacts merged;
        try (var merge = new PageMerge(projected, rows.size() + 1, Lease.none(), true)) {
            merge.keep(0, 3);
            merge.insert(BlockPagesTest.other(5, 4, 81, 0));
            merge.keep(3, rows.size() - 1);
            merge.keep(rows.size() - 1, true);
            merged = merge.finish();
        }
        var store = store(dir);
        var form = table(true).withBlockFacts(merged);
        assertSame(merged, form.blockFacts());
        var files = write(store, form);
        var read = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, files.raster(), files.vectors());
        assertEquals(ContentHash.of(form), ContentHash.of(read));
        assertEquals(merged.columns(), read.blockFacts().columns());
        assertTrue(read.blockFacts().columns().getLast().overridesPlacement());
        try (var raster = store.openRaster(files.raster())) {
            var data = StoredFormFiles.readReaderData(store, files.raster(), files.vectors(), raster.header(), form.header);
            for (var row : rows) {
                var next = data.adaptiveFacts().blockFacts().column(row.x(), row.z());
                assertEquals(row.solidTopY(), next.solidTopY());
                assertEquals(row.waterTopY(), next.waterTopY());
                assertEquals(row.wet(), next.wet());
                assertEquals(row.section(), next.section());
                assertEquals(row.geometrySource(), next.geometrySource());
                assertTrue(next.layers().isEmpty() && next.faces().isEmpty());
                if (row.wet() == WetKind.DRY) assertEquals(GeometryRows.landform(row.material()), GeometryRows.landform(next.material()));
            }
            StoredFormFiles.verificationView(store, raster, files, form, () -> false, bytes -> {});
        }
    }

    @ExtendWith(RiverLine.class)
    @Test void theSurfaceGroupAndItsHeaderMustTravelTogether(@TempDir Path dir) throws Exception {
        var store = store(dir);
        var wire = new VectorsArtifactSerializer();
        var old = write(store, table(false));
        var now = write(store, table(true));
        var with = store.readRequired(now.vectors(), wire);
        var without = store.readRequired(old.vectors(), wire);
        for (var target : List.of(now, old)) {
            var source = target == now ? without : with;
            store.write(target.vectors(), new VectorsArtifactSerializer.Vectors(source.domainId(),
                target.raster().fingerprint(), source.arrays()), wire, CompressionCodec.DEFLATE);
            var failure = assertThrows(RequiredArtifactException.class,
                () -> StoredFormFiles.read(store, ArtifactLimits.PREVIEW, target.raster(), target.vectors()));
            assertTrue(failure.getMessage().contains("river surface rows"), failure.getMessage());
        }
    }
}
