package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FilterMark;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverBandTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

final class ReadyPreviewBaseTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void pointEditorAndBrookSurveyUseTheTilesOneDeepBed() {
		var preset = TestContexts.preset();
		preset.world().properties.heightReference = 224;
		var terrain = CanonicalWorldFixture.context(preset, 0, (x, z, cell, water) -> {
			cell.height = 140F / 224;
			return true;
		}, new AtomicInteger());
		try {
			for (boolean current : new boolean[]{false, true}) {
				var form = RiverBandTest.straight(16);
				// The flow pass gets the incoming terrain from the stored nodes alone.
				var tile = form.tiles[0];
				short[] ground = new short[tile.dz.length];
				Arrays.fill(ground, (short) (140 / StoredForm.Z_QUANTUM));
				form.tiles[0] = new StoredForm.Tile(0, 0, tile.dz, ground, tile.flags, tile.lake);
				Arrays.fill(form.vectors.water, 125);
				Arrays.fill(form.vectors.depth, 1);
				form.header.read.forProducer(current ? StoredForm.CURRENT_PRODUCER : 33);
				try (var reader = new FluvialReader(form); var detail = new FluvialReader.PointDetail()) {
					var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016);
					var overlay = new RealisticFluvialOverlay(List.of(island), 224);
					var cell = new Cell();
					cell.height = 140F / 224;
					overlay.mark(cell, 140, 200);
					overlay.compose(cell, 140, 200);
					int bed = WaterSurfaceResolver.floorY(cell, terrain.levels);
					int water = WaterSurfaceResolver.surfaceY(cell, terrain.levels);
					assertEquals(current ? 124 : 123, bed);
					if (current) assertEquals(125, water);
					try (var preview = new ReadyPreviewBase(terrain, overlay, () -> true)) {
						var point = new Round6Contracts.PointFacts();
						reader.samplePreviewPoint(140, 200, 140, point, detail, preview.quantizer(0), island.rills(), false, FilterMark.Divide.NONE);
						var coarse = new ReadyPreviewBase.CoarsePoint();
						assertTrue(preview.sampleCoarse(140, 200, coarse));
						var flow = new ReadyPreviewBase.CoarsePoint();
						assertTrue(preview.sampleOwned(0, 140, 200, flow, false));
						var baseline = new RillPreparation.Baseline(reader, new Q4PlacementGate.RillIndex(List.of()), terrain.levels, true, null);
						var site = baseline.survey((x, z) -> 140, null).at(140, 200);
						assertAll(() -> assertEquals(bed, point.solidTopY, "solid"),
							() -> assertEquals(bed, point.bedY, "bed"), () -> assertEquals(water, point.waterY),
							() -> assertEquals(bed, coarse.solidTopY(), "coarse"), () -> assertEquals(water, coarse.waterTopY()),
							() -> assertEquals(bed, flow.solidTopY(), "flow"), () -> assertEquals(water, flow.waterTopY()),
							() -> assertEquals(bed, site.groundY(), "survey"), () -> assertEquals(water, site.waterY()));
					}
				}
			}
		} finally {
			terrain.close();
		}
	}

	@Test
	void aBrookBetweenTwoTarnsKeepsBothLowBanksOfTheSpillway() {
		var read = new ReadParameters().forProducer(StoredForm.ICE_SHORE_PRODUCER);
		read.lakeEnds = read.softWaters = true;
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 12, 64, 64, 64, read);
		int size = StoredForm.EDGE * StoredForm.EDGE;
		var flags = new byte[size];
		var lakes = new short[size];
		var heights = new short[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		Arrays.fill(heights, (short) (402 / StoredForm.Z_QUANTUM));
		for (int j = 39; j <= 41; j++) {
			for (int i = 30; i <= 39; i++) {
				if (i > 32 && i < 37) continue;
				int at = (j + StoredForm.APRON_LO) * StoredForm.EDGE + i + StoredForm.APRON_LO;
				flags[at] |= StoredForm.LAKE;
				lakes[at] = (short) (i <= 32 ? 1 : 2);
				heights[at] = (short) (398 / StoredForm.Z_QUANTUM);
			}
		}
		var tile = new StoredForm.Tile(0, 0, new short[size], heights, flags, lakes);
		var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[]{400, 400}, new int[]{9, 9}, 0, 0, 24, 24, new int[577], new int[0]);
		try (var reader = new FluvialReader(new StoredForm(header, new StoredForm.Tile[]{tile}, vectors))) {
			var baseline = new RillPreparation.Baseline(reader, new Q4PlacementGate.RillIndex(List.of()), new Levels(1024, 64), true, null);
			var survey = baseline.survey((x, z) -> z != 480 ? 402 : x < 390 || x > 438 ? 398 : 400, null);
			var point = new BlockSample();
			for (int x : new int[]{390, 438}) {
				assertEquals(400, survey.at(x == 390 ? x - 1 : x + 1, 480).waterY());
				assertEquals(400, survey.at(x, 480).groundY());
				for (int z : new int[]{479, 481}) {
					reader.sample(x, z, 402, point);
					assertEquals(400, point.height);
					reader.sampleForPlacement(x, z, 402, point);
					assertTrue(Double.isNaN(point.water));
					assertEquals(402, point.height);
					assertEquals(point.height, survey.at(x, z).groundY());
				}
			}
		}
	}

	@Test
	void consecutiveScanlinesReuseFilteredTiles() {
		var preset = TestContexts.preset();
		preset.filters().erosion.dropletsPerChunk = 4;
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		var overlay = new CountingOverlay();
		try (var preview = new ReadyPreviewBase(terrain, overlay, () -> true)) {
			var layout = NativeAdaptivePlacementBase.serverLayout(terrain);
			var blocks = layout.blocks();
			int columns = layout.cacheTiles() + 1;
			int firstTile = -columns / 2;
			for (int column = 0; column < columns; column++) {
				int x = (firstTile + column) * blocks.size();
				assertTrue(Double.isFinite(preview.at(x, 0)));
			}
			assertEquals(columns, preview.nativeTileGenerations());
			// Neighbours share the chunks of their borders. A core column under the sea is sampled once more for its seabed.
			int distinct = columns * blocks.arraySize() - (columns - 1) * 2 * blocks.border() * blocks.total();
			int oneScan = overlay.marks;
			var levels = terrain.generator.getHeightmap().levels();
			int submerged = 0;
			for (int z = 0; z < blocks.size(); z++) {
				for (int x = 0; x < columns * blocks.size(); x++) {
					if (preview.exactHeightIfReady(firstTile * blocks.size() + x, z) < (double) levels.water * levels.worldHeight) submerged++;
				}
			}
			assertEquals(distinct + submerged, oneScan);

			for (int column = 0; column < columns; column++) {
				int x = (firstTile + column) * blocks.size();
				assertTrue(Double.isFinite(preview.at(x, 1)));
			}
			assertEquals(oneScan, overlay.marks, "A second scanline must reuse the filtered tiles");
			assertEquals(columns, preview.nativeTileGenerations());
		} finally {
			terrain.close();
		}
	}

	private static final class CountingOverlay implements FluvialOverlay {
		private int marks;

		@Override
		public boolean owns(float x, float z) {
			return true;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			this.marks++;
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			return false;
		}
	}
}
