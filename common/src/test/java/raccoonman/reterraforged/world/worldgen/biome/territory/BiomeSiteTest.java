package raccoonman.reterraforged.world.worldgen.biome.territory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biomes;
import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.data.worldgen.preset.settings.FakeWaterBiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate.Centre;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate.Centres;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeResolver;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;

class BiomeSiteTest {
	private static final Levels LEVELS = new Levels(256, 63);
	static final Heightmap MAP = new Heightmap(null, null, null, null, LEVELS,
		new ControlPoints(0, 0, 0.1F, 0.25F, 0.32F, 0.44F, 0.52F), 1, null,
		new FakeWaterBiomeResolver(new FakeWaterBiomeSettings(false, false, false, 0), LEVELS));

	private static Cell land(float height, float temperature, float humidity) {
		var cell = new Cell();
		cell.terrain = TerrainType.HILLS;
		cell.height = height;
		cell.continentEdge = 0.7F;
		cell.erosion = 0.2F;
		cell.weirdness = -0.3F;
		cell.temperature = temperature;
		cell.moisture = humidity;
		cell.biomeRegionEdge = 0.1F;
		return cell;
	}

	private static Cell plain() {
		Cell cell = land(0.5F, 0, 0.2F);
		cell.fluvialLandform = FluvialLandform.FLOODPLAIN;
		return cell;
	}

	@Test
	void locateCanKeepThePlainOrAskForAStripOutsideTheMarkedBand() {
		var isolated = plain();
		assertEquals(Site.VALLEY_FLOOR, Site.seen(isolated));
		assertEquals(Site.NONE, Site.of(isolated, MAP, true, 0, 0, (x, z) -> null));
		var open = land(0.5F, 0, -.6F);
		assertEquals(Site.NONE, Site.seen(open));
		for (Cell cell : List.of(isolated, open)) {
			try (var options = new BiomeGlance().begin()) {
				assertEquals(BiomeGround.UNCHANGED, options.ground(cell, MAP, 0, 0, true, false));
				assertTrue(options.advance());
				assertEquals(Site.candidate(cell), options.ground(cell, MAP, 0, 0, true, false).site());
				assertFalse(options.advance());
			}
		}
	}

	@Test
	void oneTileKeepsTheForestUnderRulesTwoAndGetsSwampInTheHollowUnderRulesThree() {
		TestContexts.bootstrapMinecraft();
		Preset old = TestContexts.withRules(TestContexts.preset(), WorldRules.BIOME_MANAGEMENT);
		Preset current = old.forNewWorld();
		var biomes = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		var land = LandChoiceTest.forestAndSwamp();
		var before = SurfaceBiomes.of(SurfaceBiomes.Snapshot.of(land, old), biomes);
		var after = SurfaceBiomes.of(SurfaceBiomes.Snapshot.of(land, current), biomes);
		var forest = woodedTile(old);
		try {
			var marsh = woodedTile(current);
			try {
				assertFalse(forest.levels.biomeRules.active());
				assertTrue(marsh.levels.biomeRules.sites() && marsh.levels.biomeRules.borders());
				Tile first = forest.cache.provide(0, 0), second = marsh.cache.provide(0, 0);
				var older = new CellSampler(() -> forest.lookup, CellSampler.Field.TERRITORY);
				var newer = new CellSampler(() -> marsh.lookup, CellSampler.Field.TERRITORY);
				int swamp = 0;
				for (int z = 0; z < first.getBlockSize().size(); z += 4) {
					for (int x = 0; x < first.getBlockSize().size(); x += 4) {
						boolean wet = x >= 16 && x < 48;
						assertEquals(-1, first.getChunkReader(x >> 4, z >> 4).site(x, z));
						Site site = wet ? Site.WET_HOLLOW : Site.NONE;
						var chunk = second.getChunkReader(x >> 4, z >> 4);
						assertEquals(site.ordinal(), chunk.site(x, z));
						assertEquals(site, newer.new CacheChunk(chunk, null, x >> 4, z >> 4).at(x, z).site());
						assertEquals(site, newer.at(x, z).site());
						assertEquals(Site.NONE, older.at(x, z).site());
						var was = before.surfaceBiome(first.lookup(x, z), forest.lookup.getHeightmap(), x, z, true, first);
						var now = after.surfaceBiome(second.lookup(x, z), marsh.lookup.getHeightmap(), x, z, true, second);
						assertEquals(Biomes.FOREST, was.unwrapKey().orElseThrow());
						assertEquals(wet ? Biomes.SWAMP : Biomes.FOREST, now.unwrapKey().orElseThrow());
						if (now.is(Biomes.SWAMP)) swamp++;
					}
				}
				assertEquals(128, swamp);
			} finally {
				marsh.close();
			}
		} finally {
			forest.close();
		}
	}

	private static GeneratorContext woodedTile(Preset preset) {
		return woodedTile(preset, (x, z) -> x >= 16 && x < 48);
	}

	@Test
	void locateConfirmsThePaddedHollowAtTheWesternRim() {
		TestContexts.bootstrapMinecraft();
		var marsh = woodedTile(TestContexts.preset().forNewWorld(), (x, z) -> Math.abs(x) + Math.abs(z - 32) <= 4);
		try {
			Tile tile = marsh.cache.provide(0, 0);
			int generated = tile.getChunkReader(0, 2).site(0, 32);
			assertEquals(Site.WET_HOLLOW.ordinal(), generated);
			var window = marsh.lookup.searchBanks(true).at(0, 32);
			assertNull(window.lookup(-4, 32));
			assertEquals(FluvialLandform.NONE, window.landform(-4, 32));
			var ground = BiomeGround.read(tile.lookup(0, 32), marsh.lookup.getHeightmap(), 0, 32, true, window);
			assertEquals(BiomeGround.site(generated), ground);
		} finally {
			marsh.close();
		}
	}

	private static GeneratorContext woodedTile(Preset preset, java.util.function.BiPredicate<Float, Float> wet) {
		Cell wood = land(new Levels(preset).water(10), 0, 0.6F);
		wood.biomeRegionEdge = 1;
		FluvialOverlay hollow = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public boolean mayWetRiver(int x0, int z0, int x1, int z1) { return false; }
			@Override public void mark(Cell cell, float x, float z) { cell.erosionMask = true; }

			@Override
			public boolean compose(Cell cell, float x, float z) {
				cell.copyFrom(wood);
				if (wet.test(x, z)) cell.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_BACK_SWAMP, 0, 0);
				return true;
			}
		};
		return GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, TestContexts.BATCH_COUNT, false, hollow);
	}

	@Test
	void onlyTheTwoDistantWitnessesCanSkipTheRestOfTheCell() {
		Cell floor = plain();
		var source = new CellLookup() {
			int witnesses;
			int exact;

			@Override
			public byte landform(int x, int z) {
				assertEquals(12, Math.abs(x));
				assertEquals(0, z);
				this.witnesses++;
				return FluvialLandform.FLOODPLAIN;
			}

			@Override
			public Cell lookup(int x, int z) {
				assertTrue(Math.abs(x) + Math.abs(z) <= 4);
				this.exact++;
				return floor;
			}
		};
		assertEquals(Site.VALLEY_FLOOR, Site.of(floor, MAP, true, 0, 0, new BiomePatches.Window(source)));
		assertEquals(2, source.witnesses);
		assertEquals(5, source.exact);
	}

	@Test
	void floorNeedsTheCentreAndBothTwelveBlockOffsetsOnOneAxis() {
		Cell centre = plain(), dry = land(0.5F, 0, 0.2F);
		CellLookup horizontal = (x, z) -> Math.abs(z + 8) <= 4 ? centre : dry;
		CellLookup vertical = (x, z) -> Math.abs(x - 40) <= 4 ? centre : dry;
		assertEquals(Site.VALLEY_FLOOR, Site.of(centre, MAP, true, 40, -8, horizontal));
		assertEquals(Site.VALLEY_FLOOR, Site.of(centre, MAP, true, 40, -8, vertical));
		assertEquals(Site.NONE, Site.of(centre, MAP, true, 40, -8, (x, z) -> x == 52 || z == 4 ? centre : dry));
		assertEquals(Site.NONE, Site.of(centre, MAP, true, 40, -8, (x, z) -> Math.abs(x - 40) < 12 && Math.abs(z + 8) < 12 ? centre : dry));
		assertEquals(Site.NONE, Site.of(dry, MAP, true, 40, -8, horizontal));
		assertEquals(Site.NONE, Site.of(centre, MAP, false, 40, -8, horizontal));
		assertEquals(Site.NONE, Site.of(centre, MAP, true));
		centre.fluvialTerraceLevel = 1;
		assertEquals(Site.NONE, Site.of(centre, MAP, true, 40, -8, horizontal));
	}

	@Test
	void zoomedPreviewMeasuresTwelveBlocksRatherThanTwelvePixels() {
		Cell floor = plain();
		var frame = new BiomeGround.Frame() {
			@Override public int spacing() { return 4; }
			@Override public boolean solved(int x, int z) { return true; }
			@Override public Cell lookup(int x, int z) { return Math.abs(x - 9) <= 3 && Math.abs(z - 6) <= 1 ? floor : null; }
		};
		assertEquals(Site.VALLEY_FLOOR, Site.of(floor, MAP, true, frame.worldX(9), frame.worldZ(6), frame::worldCell));
		assertEquals(FluvialLandform.NONE, frame.cells().landform(37, 24));
		assertEquals(FluvialLandform.FLOODPLAIN, frame.cells().landform(48, 24));
	}

	@Test
	void adjacentSearchQuestionsShareOneWindowAndDryLandNeedsNone() {
		Cell open = land(.5F, 0, -.6F);
		int[] reads = {0};
		var overlay = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) {}
			@Override public boolean compose(Cell cell, float x, float z) { return false; }
			@Override public boolean mayWetRiver(int x0, int z0, int x1, int z1) {
				return x0 <= 48 && 48 <= x1 && z0 <= 0 && 0 <= z1;
			}
		};
		var search = new BiomePatches.Search((x, z) -> {
			reads[0]++;
			return open;
		}, null, overlay, false);
		assertEquals(Site.NONE, search.at(-4, 0).site(MAP, -4, 0));
		assertEquals(0, reads[0]);
		assertEquals(Site.NONE, search.at(0, 0).site(MAP, 0, 0));
		assertEquals(Site.NONE, search.at(4, 0).site(MAP, 4, 0));
		assertEquals(56 * 56, reads[0]);
	}

	@Test
	void aMapReadRowByRowReadsEachNeighbourhoodOnce() {
		Cell open = land(0.5F, 0, -0.6F);
		int[] reads = new int[1];
		var size = Size.make(64, 16);
		var window = new BiomePatches.Window((x, z) -> {
			reads[0]++;
			return open;
		}, size);
		for (int z = -64; z < 64; z += 4) {
			for (int x = -128; x < 128; x += 4) assertEquals(Site.NONE, Site.of(open, MAP, true, x, z, window));
		}
		int quarts = size.total() / 4;
		assertEquals(2 * 4 * quarts * quarts, reads[0]);
	}

	@Test
	void aSampleOfACoarseMapShowsWhatItsOwnColumnShows() {
		Cell open = land(0.5F, 0, -0.6F);
		assertEquals(Site.GREEN_STRIP, Site.candidate(open));
		assertEquals(Site.NONE, Site.seen(open));
		open.fluvialClass = ColumnClass.of(0, 0, ColumnClass.BAND_BANK, 0);
		assertEquals(Site.GREEN_STRIP, Site.seen(open));
		assertEquals(Site.VALLEY_FLOOR, Site.seen(plain()));
	}

	@Test
	void aTileDoesNotWrapTheFloorAndAgreesWithTheDirectQuestionAtItsWestEdge() {
		var size = Size.blocks(1, 0);
		Cell[] columns = new Cell[size.arraySize()];
		Arrays.setAll(columns, i -> land(0.5F, 0, 0.2F));
		try (Tile tile = new Tile(-1, 0, 1, 0, size, Size.chunks(1, 0), new SimpleResource<>(columns, cells -> {}),
				new SimpleResource<>(new Tile.Chunk[4], chunks -> {}))) {
			int x = -32, z = 16;
			CellLookup direct = (bx, bz) -> bx < -32 || bx >= 0 || bz < 0 || bz >= 32 ? null : tile.lookup(bx, bz);
			Cell centre = tile.lookup(x, z);
			centre.moisture = 0.2F;
			centre.fluvialLandform = FluvialLandform.FLOODPLAIN;
			tile.lookup(x + 12, z).fluvialLandform = FluvialLandform.FLOODPLAIN;
			tile.lookup(x + 20, z).fluvialLandform = FluvialLandform.FLOODPLAIN;
			var window = new BiomePatches.Window(tile);
			assertEquals(FluvialLandform.NONE, window.landform(x - 12, z));
			assertEquals(FluvialLandform.FLOODPLAIN, window.landform(x + 12, z));
			assertEquals(Site.NONE, Site.of(centre, MAP, true, x, z, direct));
			assertEquals(Site.NONE, Site.of(centre, MAP, true, x, z, tile));
			for (int i = 0; i <= 8; i += 4) {
				for (int j = -8; j <= 8; j += 4) tile.lookup(x + i, z + j).fluvialLandform = FluvialLandform.FLOODPLAIN;
			}
			tile.lookup(x, z - 12).fluvialLandform = FluvialLandform.FLOODPLAIN;
			tile.lookup(x, z + 12).fluvialLandform = FluvialLandform.FLOODPLAIN;
			assertEquals(Site.VALLEY_FLOOR, Site.of(centre, MAP, true, x, z, direct));
			assertEquals(Site.VALLEY_FLOOR, Site.of(centre, MAP, true, x, z, tile));
		}
	}

	@Test
	void openGroundNeedsActualWaterAndWoodlandNeedsAHollowOrFloor() {
		Cell bank = land(LEVELS.water(7), 0, -0.6F);
		Cell water = land(LEVELS.water(3), 0, -0.6F);
		water.fluvialLandform = FluvialLandform.CHANNEL;
		water.fluvialWaterLevel = LEVELS.water(6);
		water.terrain = TerrainType.RIVER;
		CellLookup river = (x, z) -> x < 0 && x >= -24 ? water : bank;
		for (int band : List.of(ColumnClass.BAND_NONE, ColumnClass.BAND_BANK, ColumnClass.BAND_FLOODED, ColumnClass.BAND_WET_EDGE)) {
			bank.fluvialClass = ColumnClass.of(0, 0, band, 0);
			for (float rain : new float[] {-0.6F, -0.225F}) {
				bank.moisture = rain;
				assertEquals(Site.GREEN_STRIP, Site.of(bank, MAP, true, 0, 0, river));
			}
			bank.moisture = 0.6F;
			assertEquals(Site.NONE, Site.of(bank, MAP, true, 0, 0, river));
			bank.temperature = 0.8F;
			assertEquals(Site.GREEN_STRIP, Site.of(bank, MAP, true, 0, 0, river));
			bank.temperature = 0;
		}
		bank.moisture = -.6F;
		bank.temperature = -.7F;
		assertEquals(Site.NONE, Site.of(bank, MAP, true, 0, 0, river));
		bank.temperature = .8F;
		water.fluvialWaterLevel = 0;
		assertEquals(Site.NONE, Site.of(bank, MAP, true, 0, 0, river));
		water.fluvialWaterLevel = LEVELS.water(6);
		water.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_DRY_BED, 0, 0);
		assertEquals(Site.NONE, Site.of(bank, MAP, true, 0, 0, river));
		water.fluvialClass = 0;
		bank.fluvialLandform = FluvialLandform.FLOODPLAIN;
		bank.fluvialClass = 0;
		assertEquals(Site.NONE, Site.of(bank, MAP, true, 0, 0, (x, z) -> bank));
		for (int place : List.of(ColumnClass.PLACE_DRY_BED, ColumnClass.PLACE_LEVEE, ColumnClass.PLACE_FAN)) {
			bank.fluvialClass = ColumnClass.of(0, place, ColumnClass.BAND_BANK, 0);
			assertEquals(Site.NONE, Site.of(bank, MAP, true, 0, 0, river));
		}
		bank.temperature = 0;
		bank.moisture = .6F;
		bank.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_BACK_SWAMP, 0, 0);
		assertEquals(Site.WET_HOLLOW, Site.of(bank, MAP, true, 0, 0, (x, z) -> bank));
	}

	@Test
	void referenceBandsStillEndAtTwelveButAreNotTheLimitOfTheFinishedTile() {
		assertEquals(ColumnClass.BAND_BANK, ColumnClass.band(Site.measuredClass(BlockSample.BANK, 0, 8, 12, 5)));
		assertEquals(ColumnClass.BAND_BANK, ColumnClass.band(Site.measuredClass(BlockSample.BANK, 0, 7, 12, 5)));
		assertEquals(0, Site.measuredClass(BlockSample.BANK, 0, 8, 12.01, 5));
		assertEquals(0, Site.measuredClass(BlockSample.BANK, 0, 8, 12, 5.01));
		for (int kind : List.of(ChannelVectors.KIND_PALEOCHANNEL, ChannelVectors.KIND_DRY_RIVER, ChannelVectors.KIND_OXBOW)) {
			assertEquals(0, ColumnClass.band(Site.measuredClass(BlockSample.BANK, kind, 40, 2, 1)));
		}
		for (byte form : new byte[] {BlockSample.PALEOCHANNEL, BlockSample.DEPOSIT}) {
			assertEquals(0, ColumnClass.band(Site.measuredClass(form, ChannelVectors.KIND_ACTIVE, 40, 2, 1)));
		}
	}

	@Test
	void warmHumidityTwoIsNeitherAStripLevelNorWoodland() {
		var floor = plain();
		floor.temperature = 0.375F;
		floor.moisture = 0;
		CellLookup cells = (x, z) -> floor;
		assertEquals(Site.NONE, Site.of(floor, MAP, true, 0, 0, cells));
		floor.fluvialClass = ColumnClass.of(0, 0, ColumnClass.BAND_BANK, 0);
		assertEquals(Site.NONE, Site.of(floor, MAP, true, 0, 0, cells));
		floor.moisture = 0.2F;
		assertEquals(Site.VALLEY_FLOOR, Site.of(floor, MAP, true, 0, 0, cells));
	}

	@Test
	void widthFollowsTheChannelWithSeparateSmallStreamAndInsideBendRules() {
		assertEquals(4, RiverStrip.width(6, -1, .2F, 0));
		assertEquals(12, RiverStrip.width(6, 1, 1, 0));
		assertEquals(8, RiverStrip.width(8, -1, 0, 0));
		assertEquals(12, RiverStrip.width(24, -1, 0, 0));
		assertEquals(48, RiverStrip.width(24, 1, 1, 0));
		assertTrue(RiverStrip.width(24, 0, 0, 0) > RiverStrip.width(12, 0, 0, 0));
		assertTrue(RiverStrip.width(24, 0, 0, 1) > RiverStrip.width(24, 0, 0, 0));
		assertFalse(RiverStrip.wooded(-.4F, false, 0));
		assertFalse(RiverStrip.wooded(0, true, 0));
		assertTrue(RiverStrip.wooded(0, false, 0));
		assertTrue(RiverStrip.wooded(.3F, true, 0));
	}

	@Test
	void aFarBankOutsideThePaddingDoesNotTurnABroadChannelIntoARill() {
		Cell bank = land(LEVELS.water(7), 0, -.6F);
		Cell water = land(LEVELS.water(3), 0, -.6F);
		water.fluvialLandform = FluvialLandform.CHANNEL;
		water.fluvialWaterLevel = LEVELS.water(6);
		water.terrain = TerrainType.RIVER;
		CellLookup river = (x, z) -> x >= -44 && x <= -24 ? water : bank;
		var west = BiomePatches.read(MAP, river, -160, -32, 48, 8, null);
		var east = BiomePatches.read(MAP, river, -32, -32, 48, 8, null);
		assertEquals(Site.GREEN_STRIP, west.site(40, 8));
		assertEquals(west.site(40, 8), east.site(8, 8));
		assertEquals(east.site(8, 8), new BiomePatches.Window(river, Size.make(128, 32)).site(MAP, 0, 0));
	}

	@Test
	void aFourBlockRiseStopsTheWoodAndShieldsTheLowGroundBeyondIt() {
		Cell bank = land(LEVELS.water(9), 0, -.6F);
		Cell wall = land(LEVELS.water(10), 0, -.6F);
		Cell water = land(LEVELS.water(3), 0, -.6F);
		water.fluvialLandform = FluvialLandform.CHANNEL;
		water.terrain = TerrainType.RIVER;
		water.fluvialWaterLevel = LEVELS.water(6);
		CellLookup low = (x, z) -> x < 0 && x >= -32 ? water : bank;
		CellLookup high = (x, z) -> x == 0 ? wall : low.lookup(x, z);
		assertEquals(Site.GREEN_STRIP, Site.of(bank, MAP, true, 16, 0, low));
		assertEquals(Site.NONE, Site.of(wall, MAP, true, 0, 0, high));
		assertEquals(Site.NONE, Site.of(bank, MAP, true, 16, 0, high));
		bank.fluvialTerraceLevel = 1;
		assertEquals(Site.NONE, Site.of(bank, MAP, true, 0, 0, low));
	}

	@Test
	void oneAndTwoQuartRibbonsCannotBecomeAValley() {
		var floor = plain();
		for (int width = 1; width <= 3; width++) {
			int limit = width * 4;
			CellLookup strip = (x, z) -> z >= 0 && z < limit ? floor : null;
			assertEquals(width == 3 ? Site.VALLEY_FLOOR : Site.NONE, Site.of(floor, MAP, true, 0, 0, strip));
		}
	}

	@Test
	void neitherFloorNorGreenCanReplaceWaterOrBeach() {
		for (var terrain : List.of(TerrainType.RIVER, TerrainType.BEACH, TerrainType.LAKE, TerrainType.DEEP_OCEAN)) {
			Cell cell = plain();
			cell.terrain = terrain;
			assertEquals(Site.NONE, Site.of(cell, MAP, true, 0, 0, (x, z) -> cell), terrain.getName());
			cell.temperature = 0.8F;
			cell.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_NONE, ColumnClass.BAND_WET_EDGE, 0);
			assertEquals(Site.NONE, Site.of(cell, MAP, true), terrain.getName());
		}
	}

	@Test
	void lowGroundKeepsItsCoastalRuleEverywhereAndASnowyDeltaIsDry() {
		var point = net.minecraft.world.level.biome.Climate.target(0, 0.6F, 0.4F, 0.2F, 0, -0.3F);
		for (float high : new float[] {1, 2, 3}) assertTrue(LandChoice.wetLowland(point, high, Formation.NONE));
		assertFalse(LandChoice.wetLowland(point, 3.01F, Formation.NONE));
		var cell = land(LEVELS.water(2), 0, 0.5F);
		for (boolean solved : List.of(false, true)) assertTrue(BiomeGround.decide(cell, MAP, 0, 0, solved, true, false, null, 1, Site.NONE).lowGroundRule());
		cell.fluvialWetland = true;
		cell.temperature = -0.7F;
		assertEquals(Site.NONE, Site.of(cell, MAP, true));
		assertEquals(Formation.DELTA, Formation.of(cell, MAP));
	}

	@Test
	void signedBiasMovesOneBoundaryFromTheMeanByAtMostHalfTheZone() {
		Centre dry = new Centre(0, 0, 80, 0, -0.2F, 0.25F, 0.4F, 1, 1);
		Centre wet = new Centre(100, 0, 112, 0, 0.5F, 0.75F, 0.6F, 2, 2);
		for (int height : new int[] {32, 80, 96, 112, 160}) {
			int changes = 0;
			boolean wasWet = false;
			for (int i = -40; i <= 40; i++) {
				float edge = i / 100F;
				boolean nowWet = i < 0 ? BiomeGround.changesSide(new Centres(dry, wet, edge), height)
					: !BiomeGround.changesSide(new Centres(wet, dry, edge), height);
				if (wasWet != nowWet) changes++;
				wasWet = nowWet;
			}
			assertEquals(1, changes);
		}
		assertTrue(BiomeGround.changesSide(new Centres(dry, wet, .19F), 80));
		assertFalse(BiomeGround.changesSide(new Centres(dry, wet, .21F), 80));
		assertTrue(BiomeGround.changesSide(new Centres(wet, dry, .19F), 112));
		assertFalse(BiomeGround.changesSide(new Centres(wet, dry, .21F), 112));
		Centre warm = new Centre(0, 0, 112, .4F, -.2F, .25F, .7F, 1, 1);
		assertTrue(BiomeGround.changesSide(new Centres(dry, warm, .19F), 80));
	}

	@Test
	void neitherSideOfABorderMayUseASnowySummitBeachOceanRiverLakeIslandDeltaOrVolcano() {
		Cell low = land(0.4F, 0, -0.2F);
		for (var terrain : List.of(TerrainType.MOUNTAIN_CHAIN, TerrainType.BEACH, TerrainType.SHALLOW_OCEAN,
				TerrainType.RIVER, TerrainType.LAKE, TerrainType.ISLAND, TerrainType.VOLCANO)) {
			Cell other = land(0.5F, 0, 0.6F);
			other.terrain = terrain;
			assertNull(border(low, other).neighbour(), terrain.getName());
			assertNull(border(other, low).neighbour(), terrain.getName());
		}
		Cell snow = land(0.5F, -0.7F, 0.6F);
		assertNull(border(low, snow).neighbour());
		assertNull(border(snow, low).neighbour());
		snow.terrain = TerrainType.MOUNTAINS_1;
		assertNull(border(low, snow).neighbour());
		Cell delta = land(0.5F, 0, 0.6F);
		delta.fluvialWetland = true;
		assertNull(border(low, delta).neighbour());
		assertNull(border(delta, low).neighbour());
	}

	private static BiomeGround border(Cell here, Cell other) {
		return BiomeGround.decide(here, MAP, 0, 0, true, false, true, (x, z) -> other, 1, Site.NONE);
	}

	@Test
	void formationBoundsCoverBothExtremesAlsoWhenWrapped() {
		TestContexts.bootstrapMinecraft();
		CellSampler field = new CellSampler(() -> null, CellSampler.Field.FORMATION);
		var wrapped = field.new CacheChunk(null, null, 0, 0);
		assertEquals((double) Formation.DELTA, field.minValue());
		assertEquals((double) Formation.volcano(LandClimate.HOT_AND_DRY, 1), field.maxValue());
		assertEquals(field.minValue(), wrapped.minValue());
		assertEquals(field.maxValue(), wrapped.maxValue());
	}
}
