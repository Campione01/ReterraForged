package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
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
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FilterMark;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverBandTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.LakeDivideTest;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

final class ReadyPreviewStoredTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void flowWithoutGeometryUsesTheStoredOceanAndOnlyAsksForTerrainAtJoinedTips() {
		var form = RiverBandTest.table(LakeDivideTest.shore(63));
		var tile = form.tiles[0];
		int sea = (16 + StoredForm.APRON_LO) * (StoredForm.EDGE + 1);
		tile.flags[sea] |= StoredForm.OCEAN;
		tile.zFinal[sea] = (short) (55 / StoredForm.Z_QUANTUM);
		try (var reader = new FluvialReader(form)) {
			var stored = new ReadyPreviewStored(new RealisticFluvialOverlay.Island(reader, -32, -32, 31, 31));
			var point = new ReadyPreviewStored.Sample();
			FilterMark.Divides incoming = (x, z, level) -> {
				assertEquals(0, x);
				assertTrue(z == 5 || z == 14);
				assertEquals(100, level);
				return FilterMark.Divide.on(z == 5 ? 99.75 : 100.25, level);
			};
			assertTrue(stored.sample(-16, -16, point, Double.NaN, incoming));
			assertEquals(WetKind.SEA, point.wet);
			assertEquals(63, point.water);
			assertTrue(stored.sample(-16, -16, point, 55, incoming));
			assertEquals(WetKind.SEA, point.wet);
			assertEquals(55, point.height);
			assertTrue(stored.sample(-15, -16, point, Double.NaN, incoming));
			assertEquals(WetKind.DRY, point.wet);
			for (int z : new int[]{5, 14}) {
				var wet = z == 5 ? WetKind.LAKE : WetKind.DRY;
				assertTrue(stored.sample(0, z, point, Double.NaN, incoming));
				assertEquals(wet, point.wet);
				assertTrue(stored.sample(0, z, point, z == 5 ? 99.75 : 100.25, (x, row, level) -> {
					throw new AssertionError("geometry already sampled this tip");
				}));
				assertEquals(wet, point.wet);
			}
		}
	}

	@Test
	void aDryGullyHasOnlyGroundInTheFootprintPlacementAndBothPreviewReads() throws Exception {
		var dry = new RillPlan.Column(140, 220, 80, 80, RillPlan.Role.DRY_GULLY);
		var gully = RillPlan.Column.fromStep(dry.x(), dry.z(), dry.bedY(), dry.stepTag());
		assertEquals(dry, gully);
		var rills = RillPlan.readOrdered(1, true, true, index -> gully);
		var preset = TestContexts.preset();
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		try (var reader = new FluvialReader(RiverBandTest.table(RiverBandTest.straight(16)))) {
			var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 256, 256).withRills(rills);
			var overlay = new RealisticFluvialOverlay(List.of(island), terrain.levels.worldHeight);
			var cell = new Cell();
			overlay.mark(cell, gully.x(), gully.z());
			assertEquals(FluvialLandform.NONE, cell.fluvialLandform, "heightless structure mark");
			assertEquals(0.0F, cell.fluvialWaterLevel);
			cell.height = terrain.levels.scale(82);
			overlay.compose(cell, gully.x(), gully.z());
			assertEquals(FluvialLandform.NONE, cell.fluvialLandform);
			assertEquals(0.0F, cell.fluvialWaterLevel);
			assertEquals(gully.bedY(), WaterSurfaceResolver.floorY(cell, terrain.levels));
			assertEquals(WaterSurfaceResolver.NO_WATER, WaterSurfaceResolver.surfaceY(cell, terrain.levels));
			var plan = FluvialWaterPlanner.plan(terrain.levels, (x, z) -> {
				cell.reset().height = terrain.levels.scale(82);
				overlay.compose(cell, x, z);
				return cell;
			}, 128, 208);
			assertFalse(plan.hasWater(WaterPlan.column(12, 12)));
			try (var preview = new ReadyPreviewBase(terrain, overlay, () -> true)) {
				var point = new CoarsePoint();
				assertTrue(preview.sampleFlow(140, 200, islandIndex -> null, point));
				assertEquals(WetKind.RIVER, point.wet());
				for (boolean coarse : new boolean[]{false, true}) {
					assertTrue(coarse ? preview.sampleCoarse(gully.x(), gully.z(), point)
						: preview.sampleFlow(gully.x(), gully.z(), islandIndex -> null, point));
					assertEquals(WetKind.DRY, point.wet());
					assertTrue(Double.isNaN(point.water()));
					assertEquals(Round6Contracts.NO_Y, point.waterTopY());
					assertEquals(gully.bedY(), point.solidTopY());
					assertEquals((double) gully.bedY(), point.height());
				}
			}
		} finally {
			terrain.close();
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void aStoredRiverIslandIsDryInThePreview(boolean moving, @TempDir Path directory) throws Exception {
		var plain = RiverBandTest.straight(16);
		java.util.Arrays.fill(plain.vectors.width, 20);
		var h = plain.header;
		var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, h.read);
		var stored = RiverBandTest.table(new StoredForm(header, plain.tiles, plain.vectors));
		// The original rectangular bar predates both the graded cover and the moving shores.
		stored.header.read.variedBars = moving;
		stored.header.read.softWaters = moving;
		java.util.Arrays.fill(stored.vectors.table.islandHalf, (byte) 8);
		java.util.Arrays.fill(stored.vectors.table.islandTop, (byte) 16);
		var preset = TestContexts.preset();
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		var codecs = HydrologyArtifactCodecs.production();
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, codecs, CompressionCodec.DEFLATE);
		var identity = ArtifactFingerprint.hashUtf8("river section");
		int units = terrain.generator.getHeightmap().levels().worldHeight;
		var files = StoredFormFiles.write(store, 42, identity, identity, "1".repeat(32), units, identity, stored);
		try (var raster = RasterContainer.open(store.directory().resolve(files.raster().fileName()), files.raster(), codecs, ArtifactLimits.PREVIEW);
			var preview = preview(terrain, store, raster, files, stored.header, units)) {
			var point = new CoarsePoint();
			assertTrue(preview.sampleCoarse(140, 200, point));
			if (!moving) assertEquals(92.0, point.height());
			assertEquals(WetKind.DRY, point.wet());
			assertTrue(Double.isNaN(point.water()));
			assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(point.columnClass()));
			assertTrue(preview.sampleFlow(140, 205, island -> null, point));
			assertEquals(WetKind.RIVER, point.wet());
			assertEquals(90.0, point.water());
			try (var reader = new FluvialReader(stored)) {
				var placed = new BlockSample();
				for (int z = 195; z <= 205; z++) {
					reader.sampleForPlacement(140, z, 92, placed);
					assertTrue(preview.sampleCoarse(140, z, point));
					assertEquals(placed.water, point.water());
					if (Double.isFinite(placed.water)) {
						assertEquals(WetKind.RIVER, point.wet());
					} else {
						assertEquals(WetKind.DRY, point.wet());
						assertEquals(placed.height, point.height());
						assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(point.columnClass()));
					}
				}
			}
		} finally {
			terrain.close();
		}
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
