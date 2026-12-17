package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewFlowArea;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase.CoarseGrid;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase.CoarsePoint;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase.Viewport;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

final class ReadyPreviewStoredTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void storedBedAndWaterTakePriorityAndFlowDoesNotNeedGround(@TempDir Path directory) throws Exception {
		int spacing = 16;
		int width = StoredForm.TILE + 2, height = 3;
		int lakeNode = width + 1;
		int dryX = StoredForm.TILE * spacing;
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, spacing, width, height, 63, new ReadParameters());
		int cellsX = Math.ceilDiv((width - 1) * spacing, ChannelVectors.INDEX_CELL) + 1;
		int cellsZ = Math.ceilDiv((height - 1) * spacing, ChannelVectors.INDEX_CELL) + 1;
		var vectors = ChannelVectors.of(new int[] {0}, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[] {72}, new int[] {1}, 0, 0, cellsX, cellsZ,
			new int[cellsX * cellsZ + 1], new int[0]);
		var stored = new StoredForm(header, new StoredForm.Tile[] { tile(header, 0), tile(header, 1) }, vectors);
		var preset = TestContexts.preset();
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		var heightmap = terrain.generator.getHeightmap();
		int units = heightmap.levels().worldHeight;
		var area = new float[width * height];
		area[lakeNode] = 4096;
		var flow = new PreviewFlowArea(new PreparationLattice(0, 0, spacing, width, height, true), area);
		var codecs = HydrologyArtifactCodecs.production();
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, codecs, CompressionCodec.DEFLATE);
		var identity = ArtifactFingerprint.hashUtf8("READY preview fixture");
		var written = StoredFormFiles.write(store, 42, identity, identity, "1".repeat(32), units, identity, stored);
		try (var raster = RasterContainer.open(store.directory().resolve(written.raster().fileName()), written.raster(), codecs, ArtifactLimits.PREVIEW);
				var preview = preview(terrain, store, raster, written, header, units)) {
			var point = new CoarsePoint();
			assertTrue(preview.sampleCoarse(spacing, spacing, point));
			assertEquals(67.0, point.height());
			assertEquals(72.0, point.water());
			assertEquals(WetKind.LAKE, point.wet());
			assertTrue(preview.sampleFlow(spacing, spacing, index -> flow, point));
			assertEquals(4096.0F, point.runoffArea());
			assertEquals(WetKind.LAKE, point.wet());
			assertTrue(preview.sampleFlow(dryX, spacing, index -> flow, point));
			assertEquals(WetKind.DRY, point.wet());
			assertTrue(Double.isNaN(point.height()));
			assertTrue(Double.isNaN(point.water()));
			assertTrue(Double.isNaN(preview.exactHeightIfReady(dryX, spacing)));
			var base = new Cell();
			heightmap.applyLatticeTerrain(base.reset(), dryX, spacing);
			assertTrue(preview.sampleCoarse(dryX, spacing, point));
			assertEquals((double) base.height * units + 100, point.height());
			compareConcurrentReads(preview, flow, spacing, dryX);
		} finally {
			terrain.close();
		}
	}

	private static void compareConcurrentReads(ReadyPreviewBase preview, PreviewFlowArea flow, int spacing, int dryX) {
		var viewport = new Viewport(-16, -16, 8, 264, 9);
		try (var workers = Executors.newFixedThreadPool(3)) {
			var flowRead = CompletableFuture.runAsync(() -> {
				var point = new CoarsePoint();
				for (int i = 0; i < 64; i++) {
					assertTrue(preview.sampleFlow(spacing, spacing, index -> flow, point));
					assertEquals(4096.0F, point.runoffArea());
					assertEquals(WetKind.LAKE, point.wet());
					assertTrue(preview.sampleFlow(dryX, spacing, index -> flow, point));
					assertEquals(WetKind.DRY, point.wet());
					assertTrue(Double.isNaN(point.height()));
				}
			}, workers);
			var point = new CoarsePoint();
			for (int stride : new int[] {4, 2, 1}) {
				int columns = Math.ceilDiv(viewport.columns(), stride);
				int rows = Math.ceilDiv(viewport.rows(), stride);
				int count = columns * rows;
				var grid = new CoarseGrid(new int[count], new int[count], new boolean[count]);
				var work = preview.sampleCoarseGrid(viewport, stride, grid, workers).completion().toCompletableFuture().join();
				int latticeCalls = 0;
				for (int row = 0; row < rows; row++) {
					for (int column = 0; column < columns; column++) {
						int at = row * columns + column;
						boolean owned = preview.sampleCoarse(viewport.blockX(column * stride), viewport.blockZ(row * stride), point);
						assertEquals(owned, grid.owned()[at]);
						assertEquals(point.solidTopY(), grid.solidTopY()[at]);
						assertEquals(point.waterTopY(), grid.waterTopY()[at]);
						if (point.usedLatticeTerrain()) latticeCalls++;
					}
				}
				assertEquals(new ReadyPreviewBase.GridWork(count, latticeCalls, count - latticeCalls), work);
			}
			flowRead.join();
		}
		assertEquals(0, preview.nativeTileGenerations());
	}

	private static ReadyPreviewBase preview(GeneratorContext terrain, HydrologyArtifactStore store, RasterContainer raster,
			StoredFormFiles.Written written, StoredForm.Header header, int units) throws Exception {
		var tiles = new RasterTileCache(raster, 2);
		var decoded = StoredFormFiles.readReaderData(store, written.raster(), written.vectors(), raster.header(), header);
		var island = new RealisticFluvialOverlay.Island(decoded.reader(tiles), 0, 0, (int) ((header.width - 1) * header.spacing),
			(int) ((header.height - 1) * header.spacing), new long[0], tiles);
		return new ReadyPreviewBase(terrain, new RealisticFluvialOverlay(List.of(island), units), () -> true);
	}

	private static StoredForm.Tile tile(StoredForm.Header header, int tx) {
		int nodes = StoredForm.EDGE * StoredForm.EDGE;
		byte[] flags = new byte[nodes];
		short[] dz = new short[nodes];
		short[] elevation = tx == 0 ? new short[nodes] : null;
		short[] lakes = tx == 0 ? new short[nodes] : null;
		int origin = tx * StoredForm.TILE - StoredForm.APRON_LO;
		for (int z = 0; z < header.height; z++) {
			for (int x = Math.max(0, origin); x < Math.min(header.width, origin + StoredForm.EDGE); x++) {
				int at = (z + StoredForm.APRON_LO) * StoredForm.EDGE + x - origin;
				flags[at] = StoredForm.OWNED;
				dz[at] = (short) Math.round(100 / StoredForm.DZ_QUANTUM);
				if (elevation != null) elevation[at] = (short) Math.round(67 / StoredForm.Z_QUANTUM);
				if (x == 1 && z == 1) {
					flags[at] |= StoredForm.LAKE;
					lakes[at] = 1;
				}
			}
		}
		return new StoredForm.Tile(tx, 0, dz, elevation, flags, lakes);
	}
}
