package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.List;
import java.util.Set;
import com.mojang.serialization.Lifecycle;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SandBand;

import static org.junit.jupiter.api.Assertions.*;

class RiverCoverTest {
	private static final Levels LEVELS = new Levels(256, 64);
	private static final ResourceKey<Biome> CUSTOM = ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("other", "lowland"));
	private static MappedRegistry<Biome> biomes;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		for (var key : List.of(Biomes.RIVER, Biomes.SNOWY_PLAINS, Biomes.PLAINS)) {
			biomes.register(key, vanilla.getOrThrow(key).value(), RegistrationInfo.BUILT_IN);
		}
		biomes.register(CUSTOM, vanilla.getOrThrow(Biomes.SUNFLOWER_PLAINS).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
	}

	@Test
	void onlyThinUnmanagedStripsBehindAcceptedBeachKeepTheLocalSurface() {
		var p = Presets.makeRTFDefault();
		for (int version : new int[]{WorldRules.ORIGINAL, WorldRules.RIVER_FACE_COVER, WorldRules.BAR_FRONT, WorldRules.BEACH_TURF}) {
			for (boolean management : new boolean[]{true, false}) {
				p.biomes().enabled = management;
				var levels = new Levels(new Preset(p.world(), p.surface(), p.caves(), p.climate(), p.terrain(), p.island(),
					p.fakeWaterBiomes(), p.rivers(), p.filters(), p.structures(), p.miscellaneous(), p.fluvialErosion(),
					p.overworldTerrainOverrides(), version, p.biomes()));
				boolean enabled = version == WorldRules.BEACH_TURF && !management;
				assertEquals(enabled, levels.beachTurf);
				for (int width : new int[]{1, 2, 3}) {
					checkBeach(levels, width, false, enabled && width <= 2);
					checkBeach(levels, width, true, enabled && width <= 2);
				}
			}
		}
	}

	private static void checkBeach(Levels levels, int width, boolean acrossZ, boolean local) {
		var cells = new Cell[16 * 16];
		java.util.Arrays.setAll(cells, i -> new Cell());
		var patch = new BeachPatch();
		int stride = acrossZ ? 16 : 1;
		for (int row = 0; row < 2; row++) {
			int start = row * (acrossZ ? 1 : 16);
			cells[start].fluvialLandform = FluvialLandform.CHANNEL;
			cells[start].fluvialWaterLevel = levels.scale(80);
			for (int n = 1; n <= 7; n++) {
				int i = start + n * stride;
				var c = cells[i];
				c.height = levels.scale(80);
				c.fluvialFlags = Cell.RIVER_SURFACE;
				c.fluvialLandform = FluvialLandform.BANK;
				int band = n <= 2 ? ColumnClass.BAND_WET_EDGE : n <= 6 ? ColumnClass.BAND_FLOODED : ColumnClass.BAND_BANK;
				c.fluvialClass = ColumnClass.of(0, 0, band, 0);
				int bank = n <= 6 - width ? SandBand.BEACH : SandBand.SOIL;
				WetBed.apply(c, RiverDeposit.DESERT | (acrossZ ? 0 : 4) | (long) bank << 32, false);
				if (RiverCover.needsPatch(c)) patch.add(i);
			}
		}
		patch.finish(cells, 16, levels);
		for (int n = 1; n <= 6; n++) {
			var c = cells[n * stride];
			assertEquals(0, WetBed.cover(c));
			var material = RiverCover.top(c, levels, 42, new BlockPos(0, 80, n), null, null);
			if (n <= 6 - width) assertSame(Blocks.SAND, material);
			else if (local) assertNull(material);
			else assertTrue(Set.of(Blocks.GRASS_BLOCK, Blocks.DIRT).contains(material));
		}
	}

	@Test
	void aBorrowedWadiBedInAGuestRiverStaysWet() {
		var c = new Cell();
		c.fluvialLandform = FluvialLandform.CHANNEL;
		int bed = RiverDeposit.DESERT | RiverDeposit.DRY | (ColumnClass.PLACE_BED << 3) | ColumnClass.GRAIN_FINE_SAND;
		WetBed.apply(c, RiverDeposit.DESERT | (long) bed << 32, true);
		assertEquals(bed, WetBed.cover(c));
		assertEquals(0, WetBed.bank(c));
	}

	@Test
	void aRejectedSingleSandBlockKeepsTheForeignBiomesSoil() {
		var bank = new Cell();
		bank.biome = BiomeType.DESERT;
		bank.fluvialLandform = FluvialLandform.BANK;
		bank.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_BAR, ColumnClass.BAND_WET_EDGE, 0);
		WetBed.apply(bank, RiverDeposit.DESERT | RiverDeposit.LOW | (long) SandBand.BEACH << 32, false);
		var floor = new BlockPos(0, 80, 0);
		var local = biomes.getHolderOrThrow(CUSTOM);
		assertSame(Blocks.SAND, RiverCover.top(bank, LEVELS, 42, floor, local, null));
		var patch = new BeachPatch();
		patch.add(0);
		patch.finish(new Cell[]{bank}, 1, LEVELS);
		assertEquals(RiverCover.Bank.SOIL, RiverCover.bank(bank));
		assertNull(RiverCover.top(bank, LEVELS, 42, floor, local, null));
	}

	@Test
	void bareSoilBreaksUpInsideTheGreenBank() {
		var bank = new Cell();
		bank.biome = BiomeType.DESERT;
		bank.fluvialClass = ColumnClass.of(0, 0, ColumnClass.BAND_FLOODED, 0);
		WetBed.apply(bank, RiverDeposit.DESERT | (long) SandBand.SOIL << 32, false);
		assertSame(Blocks.DIRT, RiverCover.choose(bank, false, false, false, false, 0, 0));
		assertSame(Blocks.GRASS_BLOCK, RiverCover.choose(bank, false, false, false, false, 0, 21));
	}

	private static ProtoChunk chunk() {
		return new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
	}

	@Test
	void dampRockInSprayGetsPatchesAndSnowKeepsItsOwnCap() {
		var cell = new Cell();
		cell.fluvialLandform = FluvialLandform.BANK;
		cell.fluvialClass = (short) (ColumnClass.HARD_SIDE | ColumnClass.of(ColumnClass.GRAIN_ROCK,
			ColumnClass.PLACE_ROCK, ColumnClass.BAND_WET_EDGE, 0));
		assertTrue(RiverDeposit.spray(cell.fluvialClass));
		assertFalse(RiverDeposit.spray((short) (cell.fluvialClass | ColumnClass.SIDE)));
		cell.moisture = 1;
		int moss = 0;
		for (int x = 0; x < 48; x++) {
			var pos = new BlockPos(x, 90, 18);
			if (RiverCover.top(cell, LEVELS, 42, pos, null, null) == Blocks.MOSSY_COBBLESTONE) moss++;
		}
		assertTrue(moss > 0 && moss < 48);
		cell.biome = BiomeType.ALPINE;
		assertNull(RiverCover.top(cell, LEVELS, 42, new BlockPos(1, 90, 18), null, null));
	}

	@Test
	void exposedRiffleAtTheWaterKeepsItsGravelInsteadOfGrowingTurf() {
		var cell = new Cell();
		cell.fluvialLandform = FluvialLandform.BANK;
		cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_LEAVE, ColumnClass.PLACE_RIFFLE, ColumnClass.BAND_WET_EDGE, 0);
		var p = Presets.makeRTFDefault();
		for (int version : new int[]{WorldRules.EXTRA_AIR, WorldRules.RIVER_FACE_COVER}) {
			var levels = new Levels(new Preset(p.world(), p.surface(), p.caves(), p.climate(), p.terrain(), p.island(),
				p.fakeWaterBiomes(), p.rivers(), p.filters(), p.structures(), p.miscellaneous(), p.fluvialErosion(),
				p.overworldTerrainOverrides(), version, p.biomes()));
			var top = RiverCover.top(cell, levels, 42, new BlockPos(1240, 71, 1601), null, null);
			if (version == WorldRules.EXTRA_AIR) assertNull(top);
			else {
				assertTrue(Set.of(Blocks.GRAVEL, Blocks.COBBLESTONE, Blocks.ANDESITE, Blocks.TUFF).contains(top));
				// An old rock shoal raised by an exact BASE column keeps its biome surface.
				cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_RIFFLE, ColumnClass.BAND_FLOODED, 0);
				assertNull(RiverCover.top(cell, levels, 42, new BlockPos(1240, 101, 1601), null, null));
			}
		}
	}

	@Test
	void aTwentyFourBlockDesertRiverKeepsSandInTheRiverBiomeWithOrWithoutStoredGravel() {
		var sand = Set.of(Blocks.SAND, Blocks.SANDSTONE, Blocks.PACKED_MUD);
		var stored = new BlockFacts.Column(0, 0, 80, 84, Round6Contracts.WetKind.RIVER,
			Round6Contracts.Material.BED_GRAVEL, 1, 0, false, 0, null, List.of());
		var chunk = chunk();
		var source = new RealisticFluvialOverlay(List.of(), 256);
		var facts = new FluvialWaterPlacement.BedFacts(chunk.getPos(), source, LEVELS.waterY);
		var plan = new WaterPlan(0, 0);
		var water = new Cell();
		water.fluvialLandform = FluvialLandform.CHANNEL;
		water.fluvialFlags = Cell.RIVER_SURFACE;
		facts.surface(0, 0, water);
		plan.setWater(0, 80, 84, FluvialLandform.CHANNEL, WaterColumnType.STILL);
		plan.setProfile(0, new byte[]{WaterPlan.SOURCE, WaterPlan.SOURCE, WaterPlan.SOURCE, WaterPlan.SOURCE});
		var stone = Blocks.STONE.defaultBlockState();
		var floor = new BlockPos(0, 80, 0);
		chunk.setBlockState(floor, stone, false);
		chunk.setBlockState(floor.below(), stone, false);
		FluvialWaterPlacement.apply(chunk, null, plan, stone, facts);
		assertTrue(chunk.getBlockState(floor).is(Blocks.STONE));
		assertTrue(chunk.getBlockState(floor.above()).is(Blocks.WATER));
		for (boolean exact : new boolean[]{true, false}) {
			var rule = new FluvialSurfaceRule((x, y, z) -> stone, stone, source, LEVELS, (cell, x, z) -> {
				cell.fluvialFlags = Cell.RIVER_SURFACE;
				cell.height = LEVELS.scale(80);
				cell.biome = BiomeType.DESERT;
				cell.fluvialLandform = FluvialLandform.CHANNEL;
				cell.fluvialWaterLevel = LEVELS.scale(84);
				cell.fluvialReach = RiverDeposit.LARGE;
				cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_GRAVEL_SAND, ColumnClass.PLACE_BED, 0, 7);
				if (exact) cell.fluvialBlock = stored;
			}, chunk, pos -> biomes.getHolderOrThrow(Biomes.RIVER));
			assertTrue(sand.contains(rule.tryApply(0, 80, 0).getBlock()));
			assertTrue(rule.tryApply(0, 79, 0).blocksMotion());
		}
	}

	@Test
	void aGuestHasGreenSoilOnlyOnItsMarkedBankAndSandInTheWater() {
		Cell c = new Cell();
		c.biome = BiomeType.DESERT;
		c.fluvialClass = ColumnClass.of(0, 0, ColumnClass.BAND_FLOODED, 0);
		c.fluvialReach = RiverDeposit.DESERT | RiverDeposit.SWAMP;
		assertSame(Blocks.GRASS_BLOCK, RiverCover.choose(c, false, false, false, false, 0, 150));
		assertSame(Blocks.DIRT, RiverCover.choose(c, false, false, false, false, 0, 0));
		assertNull(RiverCover.choose(c, false, true, false, false, 0, 0));
		assertNull(RiverCover.choose(c, false, false, true, false, 0, 0));
		c.fluvialReach = RiverDeposit.DESERT;
		assertSame(Blocks.SAND, RiverCover.choose(c, false, false, false, false, 0, 90));
		assertSame(Blocks.SAND, RiverCover.choose(c, true, false, false, false, 3, 0));
	}

	@Test
	void dryBackSwampsLeaveTurfBetweenMudPatchesAndAtTheirRim() {
		var c = new Cell();
		c.biome = BiomeType.GRASSLAND;
		int[] counts = new int[4];
		for (int i = 0; i < counts.length; i++) {
			c.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_BACK_SWAMP, 0, i == 0 ? 0 : i == 1 ? 3 : 7);
			c.fluvialReach = (short) (i == 3 ? RiverDeposit.LOW : 0);
			for (int x = 0; x < 128; x++) for (int z = 0; z < 128; z++) {
				var block = RiverCover.choose(c, false, false, false, false, 0, RiverPatches.soil(42, x, z));
				if (block == null) continue;
				assertSame(Blocks.MUD, block);
				counts[i]++;
			}
		}
		assertEquals(0, counts[0]);
		assertTrue(counts[1] > 0 && counts[1] < counts[2]);
		assertTrue(counts[2] > 0.18 * 128 * 128 && counts[2] < 0.32 * 128 * 128);
		assertTrue(counts[3] > counts[2]);
		assertNull(RiverCover.choose(c, false, true, false, false, 0, 0));
		assertNull(RiverCover.choose(c, false, false, true, false, 0, 0));
	}

	@Test
	void theDryLakeMarginKeepsSnowAndForeignGroundAndUsesTheLandClimate() {
		var cell = new Cell();
		cell.fluvialFlags = Cell.RIVER_SURFACE;
		cell.fluvialReach = RiverDeposit.shore(0, ColumnClass.GRAIN_MUD);
		cell.biome = BiomeType.GRASSLAND;
		assertTrue(RiverCover.applies(cell));
		assertSame(Blocks.MUD, RiverCover.choose(cell, false, false, false, false, 0, 0));
		assertNull(RiverCover.choose(cell, false, false, false, false, 0, 204));
		assertNull(RiverCover.choose(cell, false, true, false, false, 0, 0));
		assertNull(RiverCover.top(cell, LEVELS, 42, new BlockPos(0, 93, 0), biomes.getHolderOrThrow(Biomes.SNOWY_PLAINS), null));
		cell.fluvialReach |= RiverDeposit.SWAMP;
		assertNull(RiverCover.choose(cell, false, false, false, false, 0, 204));
		cell.fluvialReach = RiverDeposit.shore(0, ColumnClass.GRAIN_ROCK);
		assertSame(Blocks.GRAVEL, RiverCover.choose(cell, false, false, false, false, 0, 0));
		cell.fluvialReach = RiverDeposit.shore(0, ColumnClass.GRAIN_GRAVEL_SAND);
		assertSame(Blocks.SAND, RiverCover.choose(cell, false, false, false, false, 0, 0));
		cell.biome = BiomeType.DESERT;
		assertSame(Blocks.SAND, RiverCover.choose(cell, false, false, false, false, 0, 200));
		cell.fluvialFlags = 0;
		assertFalse(RiverCover.applies(cell));
	}

	@Test
	void aCustomBiomeKeepsItsOuterBankAndSnowHasPriorityEvenOnABar() {
		var cell = new Cell();
		cell.fluvialFlags = Cell.RIVER_SURFACE;
		cell.fluvialLandform = FluvialLandform.BANK;
		cell.fluvialClass = ColumnClass.of(0, 0, ColumnClass.BAND_FLOODED, 0);
		var floor = new BlockPos(0, 90, 0);
		assertNull(RiverCover.top(cell, LEVELS, 42, floor, biomes.getHolderOrThrow(CUSTOM), null));
		cell.fluvialReach = RiverDeposit.LOW;
		assertNull(RiverCover.choose(cell, false, true, false, false, 0, 0));
		cell.fluvialReach = RiverDeposit.LOW | RiverTable.CAUSE_ROOTS << 12;
		assertNotNull(RiverCover.choose(cell, false, true, false, false, 0, 0));
		assertNull(RiverCover.choose(cell, false, true, false, false, 0, 255 << 8));
		cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.PLACE_BAR, 1, 7);
		assertNull(RiverCover.top(cell, LEVELS, 42, floor, biomes.getHolderOrThrow(Biomes.SNOWY_PLAINS), null));
		cell.biome = BiomeType.TUNDRA;
		assertNull(RiverCover.top(cell, LEVELS, 42, floor, biomes.getHolderOrThrow(Biomes.PLAINS), null));
	}

	@Test
	void plainTurfContinuesToTheWaterAndARealBendBeachMixesSandWithGravel() {
		var c = new Cell();
		c.biome = BiomeType.GRASSLAND;
		c.fluvialClass = ColumnClass.of(0, 0, ColumnClass.BAND_WET_EDGE, 0);
		c.fluvialReach = RiverDeposit.LOW;
		assertNull(RiverCover.choose(c, false, false, false, false, 0, 0));
		c.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_WATERING_PLACE, ColumnClass.BAND_WET_EDGE, 0);
		assertNull(RiverCover.choose(c, false, false, false, false, 0, 0));
		for (int grain : new int[] {ColumnClass.GRAIN_FINE_SAND, ColumnClass.GRAIN_COARSE_GRAVEL}) {
			c.fluvialClass = ColumnClass.of(grain, ColumnClass.PLACE_BAR, 0, ColumnClass.STRENGTH_MAX);
			assertSame(Blocks.GRAVEL, RiverCover.choose(c, false, false, false, false, 0, 0));
			assertSame(Blocks.SAND, RiverCover.choose(c, false, false, false, false, 0, 251));
		}
	}

	@Test
	void depositsTurnWithTheRiverAndKeepTheThreeLengthScales() {
		for (int[] tier : new int[][] {{0, 2, 4}, {RiverDeposit.MEDIUM, 4, 7}, {RiverDeposit.LARGE, 6, 12}}) {
			int along = 0, across = 0;
			for (int x = -96; x < 96; x++) for (int z = -96; z < 96; z++) {
				int p = RiverPatches.along(971, x, z, tier[0]);
				assertEquals(p, RiverPatches.along(971, -z, x, tier[0] | 4));
				if (p != RiverPatches.along(971, x + 1, z, tier[0])) along++;
				if (p != RiverPatches.along(971, x, z + 1, tier[0])) across++;
			}
			double length = 192.0 * 192 / along;
			assertTrue(length >= tier[1] && length <= tier[2], "mean chord " + length);
			assertTrue(across >= 2 * along && across <= 3 * along, "axis ratio " + (double) across / along);
		}
	}

	private static Cell bed(int grain, int place, int reach) {
		var c = new Cell();
		c.biome = BiomeType.TEMPERATE_FOREST;
		c.fluvialLandform = FluvialLandform.CHANNEL;
		c.fluvialReach = (short) reach;
		c.fluvialClass = ColumnClass.of(grain, place, 0, 7);
		c.height = LEVELS.scale(80);
		c.fluvialWaterLevel = LEVELS.scale(82);
		return c;
	}

	@Test void wetRifflesAndPoolsKeepTheirMaterialShares() {
		var riffle = bed(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.PLACE_RIFFLE, RiverDeposit.MEDIUM);
		var pool = bed(ColumnClass.GRAIN_FINE_SAND, ColumnClass.PLACE_POOL, RiverDeposit.MEDIUM);
		var pos = new BlockPos.MutableBlockPos();
		int gravel = 0, cobble = 0, andesite = 0, tuff = 0, sand = 0, clay = 0, fineGravel = 0;
		for (int x = -96; x < 96; x++) for (int z = -96; z < 96; z++) {
			pos.set(x, 80, z);
			Block coarse = RiverCover.top(riffle, LEVELS, 971, pos, null, null);
			Block fine = RiverCover.top(pool, LEVELS, 971, pos, null, null);
			if (coarse == Blocks.GRAVEL) gravel++;
			if (coarse == Blocks.COBBLESTONE) cobble++;
			if (coarse == Blocks.ANDESITE) andesite++;
			if (coarse == Blocks.TUFF) tuff++;
			if (fine == Blocks.SAND) sand++;
			if (fine == Blocks.CLAY) clay++;
			if (fine == Blocks.GRAVEL) fineGravel++;
		}
		double n = 192 * 192;
		assertEquals(.45, gravel / n, .03);
		assertEquals(.25, cobble / n, .03);
		assertEquals(.20, andesite / n, .03);
		assertEquals(.10, tuff / n, .03);
		assertEquals(.70, sand / n, .03);
		assertEquals(.20, clay / n, .03);
		assertEquals(.10, fineGravel / n, .03);
	}

	@Test void diagonalRifflesHaveNoLongAxisAlignedMaterialRuns() {
		var c = bed(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.PLACE_RIFFLE, RiverDeposit.MEDIUM | 2);
		var pos = new BlockPos.MutableBlockPos();
		// On a diagonal either axis crosses the short dimension. Twenty four-block chords allow
		// chance joins of the commonest material (about 45% of the draws).
		for (boolean east : new boolean[] {false, true}) {
			int longest = 0, straight = 0;
			for (int i = -96; i < 96; i++) {
				Block previous = null, beside = null;
				int run = 0, edge = 0;
				for (int j = -96; j < 96; j++) {
					Block a = RiverCover.top(c, LEVELS, 971, pos.set(east ? j : i, 80, east ? i : j), null, null);
					Block b = RiverCover.top(c, LEVELS, 971, pos.set(east ? j : i + 1, 80, east ? i + 1 : j), null, null);
					run = previous == a ? run + 1 : 1;
					edge = a == b ? 0 : previous == a && beside == b ? edge + 1 : 1;
					longest = Math.max(longest, run);
					straight = Math.max(straight, edge);
					previous = a;
					beside = b;
				}
			}
			assertTrue(longest <= 80, "single material run " + longest);
			assertTrue(straight <= 14, "straight seam longer than two full deposits " + straight);
		}
	}

	@Test
	void aSpitRowDoesNotExtendAcrossAForeignFloodplain() {
		var cell = new Cell();
		cell.fluvialFlags = Cell.RIVER_SURFACE;
		cell.biome = BiomeType.TEMPERATE_FOREST;
		cell.fluvialLandform = FluvialLandform.BANK;
		cell.height = LEVELS.scale(72);
		// Six blocks beyond the right edge of a 20-wide river at level 70. The row carries a spit.
		cell.fluvialReach = RiverDeposit.MEDIUM | RiverTable.CAUSE_SPIT << 12;
		cell.fluvialClass = ColumnClass.of(0, 0, ColumnClass.BAND_FLOODED, 0);
		assertNull(RiverCover.top(cell, LEVELS, 42, new BlockPos(20, 72, 16), biomes.getHolderOrThrow(CUSTOM), null));
		assertNull(RiverCover.choose(cell, false, true, false, false, 0, 0));
		for (int place : new int[]{ColumnClass.PLACE_BAR, ColumnClass.PLACE_SPIT}) {
			cell.fluvialClass = ColumnClass.of(0, place, ColumnClass.BAND_FLOODED, 0);
			assertSame(Blocks.GRAVEL, RiverCover.choose(cell, false, true, false, false, 0, 0));
		}
	}

	@Test
	void taigaTakesColdGravelInTheChannelButKeepsItsOwnDryBank() {
		var c = new Cell();
		c.biome = BiomeType.TAIGA;
		c.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_FINE_SAND, ColumnClass.PLACE_BED, 0, 0);
		c.fluvialLandform = FluvialLandform.CHANNEL;
		assertSame(Blocks.GRAVEL, RiverCover.choose(c, true, false, false, false, 1, 0));
		assertSame(Blocks.COBBLED_DEEPSLATE, RiverCover.choose(c, true, false, false, false, 1, 254));
		c.fluvialLandform = FluvialLandform.BANK;
		c.fluvialReach = RiverDeposit.LOW;
		assertNull(RiverCover.choose(c, false, false, false, false, 0, 0));
	}

	@Test
	void temperateLandAboveABadlandsTerrainRecipeHasNoRedSand() {
		var cell = new Cell();
		cell.biome = BiomeType.TEMPERATE_FOREST;
		cell.terrain = raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType.BADLANDS;
		cell.fluvialLandform = FluvialLandform.CHANNEL;
		cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.PLACE_RIFFLE, 0, 6);
		assertSame(Blocks.GRAVEL, RiverCover.choose(cell, true, false, false, false, 2, 0));
		cell.fluvialReach = RiverDeposit.SWAMP;
		assertSame(Blocks.CLAY, RiverCover.choose(cell, true, false, false, false, 2, 0));
		cell.fluvialReach = RiverDeposit.BADLANDS;
		cell.biome = BiomeType.DESERT;
		assertSame(Blocks.RED_SAND, RiverCover.choose(cell, true, false, false, false, 2, 0));
	}

	@Test
	void aLocalDryBedHasPatchesBelowSandstoneWalls() {
		Cell c = new Cell();
		c.biome = BiomeType.DESERT;
		c.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_GRAVEL_SAND, ColumnClass.PLACE_DRY_BED, 0, 1);
		c.fluvialReach = RiverDeposit.DRY | RiverDeposit.DESERT;
		assertSame(Blocks.SAND, RiverCover.choose(c, false, false, false, false, 0, 0));
		assertSame(Blocks.GRAVEL, RiverCover.choose(c, false, false, false, false, 0, 254));
		c.fluvialReach |= RiverTable.CAUSE_ROCK << 12;
		assertSame(Blocks.SANDSTONE, RiverCover.choose(c, false, false, false, false, 0, 254));
		c.fluvialReach |= RiverDeposit.BADLANDS;
		assertSame(Blocks.RED_SANDSTONE, RiverCover.choose(c, false, false, false, false, 0, 0));
		assertNull(RiverCover.choose(c, false, true, false, false, 0, 0));
		assertNull(RiverCover.choose(c, false, false, true, false, 0, 0));
	}

	@Test
	void dryDesertAndFallingGrainsHaveSolidBeds() {
		var cell = new Cell();
		cell.fluvialClass = ColumnClass.of(0, ColumnClass.PLACE_DRY_BED, 0, 1);
		assertSame(Blocks.SAND, RiverCover.choose(cell, false, false, false, false, 0, 0));
		var chunk = chunk();
		var pos = new BlockPos.MutableBlockPos();
		int x = 0;
		for (var top : List.of(Blocks.GRAVEL, Blocks.SAND, Blocks.RED_SAND)) {
			assertTrue(chunk.getBlockState(pos.set(x, 79, 0)).isAir());
			assertTrue(RiverCover.supported(top, chunk, pos, x, 80, 0).is(top));
			assertTrue(chunk.getBlockState(pos.set(x, 79, 0)).is(RiverCover.support(top)));
			x++;
		}
	}

	@Test
	void temperateSandStaysAboveItsSupportAndCannotReplaceWaterBelowIt() {
		var cell = new Cell();
		cell.biome = BiomeType.TEMPERATE_FOREST;
		cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_FINE_SAND, ColumnClass.PLACE_POOL, 0, 7);
		for (int patch = 0; patch < 256; patch++) {
			for (short reach : new short[]{0, RiverDeposit.COAST, RiverDeposit.DRY}) {
				cell.fluvialReach = reach;
				assertNotSame(Blocks.SANDSTONE, RiverCover.choose(cell, reach != RiverDeposit.DRY, false, false, false, 2, patch));
			}
		}
		cell.fluvialReach = 0;
		assertSame(Blocks.SAND, RiverCover.choose(cell, true, false, false, false, 2, 208));
		cell.biome = BiomeType.DESERT;
		assertSame(Blocks.SANDSTONE, RiverCover.choose(cell, true, false, false, false, 2, 208));
		var chunk = chunk();
		var pos = new BlockPos.MutableBlockPos();
		chunk.setBlockState(pos.set(2, 79, 0), Blocks.WATER.defaultBlockState(), false);
		assertTrue(RiverCover.supported(Blocks.SAND, chunk, pos, 2, 80, 0).is(Blocks.CLAY));
		assertTrue(chunk.getBlockState(pos.set(2, 79, 0)).is(Blocks.WATER));
		assertTrue(RiverCover.supported(Blocks.SAND, chunk, pos, 2, chunk.getMinBuildHeight(), 0).is(Blocks.CLAY));
		assertTrue(RiverCover.supported(Blocks.SAND, null, pos, 2, 80, 0).is(Blocks.CLAY));
	}

	@Test
	void waterInThePlannedBedExposesSandOneBlockLower() {
		var chunk = chunk();
		var pos = new BlockPos.MutableBlockPos();
		var floor = new BlockPos(6, 54, 3);
		chunk.setBlockState(floor.below(), Blocks.STONE.defaultBlockState(), false);
		chunk.setBlockState(floor.above(), Blocks.WATER.defaultBlockState(), false);
		assertTrue(RiverCover.under(Blocks.SAND, chunk, pos, 6, 54, 3).is(Blocks.SAND));
		assertTrue(chunk.getBlockState(floor.above()).is(Blocks.WATER));
		chunk.setBlockState(floor.below(), Blocks.WATER.defaultBlockState(), false);
		assertTrue(RiverCover.under(Blocks.SAND, chunk, pos, 6, 54, 3).is(Blocks.CLAY));
		chunk.setBlockState(floor.above(), Blocks.SAND.defaultBlockState(), false);
		assertTrue(RiverCover.under(Blocks.SAND, chunk, pos, 6, 54, 3).is(Blocks.SANDSTONE));
	}

	@Test
	void flatsAreMudWithClayInWetRunnelsAndSandOnTheOpenSide() {
		var cell = new Cell();
		cell.biome = BiomeType.TEMPERATE_FOREST;
		int clay = 0;
		for (int patch = 0; patch < 256; patch++) {
			cell.fluvialLandform = FluvialLandform.DELTA;
			cell.fluvialReach = RiverDeposit.COAST | RiverDeposit.LARGE;
			assertSame(Blocks.MUD, RiverCover.choose(cell, false, false, false, false, 0, patch));
			cell.fluvialReach |= RiverDeposit.LOW;
			assertSame(Blocks.SAND, RiverCover.choose(cell, false, false, false, false, 0, patch));
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialReach |= RiverDeposit.SWAMP;
			var top = RiverCover.choose(cell, true, false, false, false, 1, patch);
			if (top == Blocks.CLAY) clay++;
			else assertSame(Blocks.MUD, top);
		}
		assertTrue(clay >= 0.35 * 256 && clay <= 0.45 * 256);
	}

	@Test
	void woodedIslandsHaveSoilAndRetainSnow() {
		var cell = new Cell();
		cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.PLACE_BAR, 0, 7);
		cell.fluvialReach = (short) RiverDeposit.WOODED;
		assertSame(Blocks.DIRT, RiverCover.choose(cell, false, false, false, false, 0, 0));
		cell.fluvialReach |= RiverDeposit.SWAMP;
		assertSame(Blocks.MUD, RiverCover.choose(cell, false, false, false, false, 0, 0));
		assertNull(RiverCover.choose(cell, false, true, true, false, 0, 0));
		cell.fluvialClass = ColumnClass.of(0, 0, ColumnClass.BAND_FLOODED, 0);
		assertNull(RiverCover.choose(cell, false, true, false, false, 0, 0));
	}

	@Test
	void claySharesFollowThePatchAndTheSlowReach() {
		var cell = new Cell();
		cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_FINE_SAND, ColumnClass.PLACE_POOL, 0, 7);
		int slow = 0, swamp = 0;
		for (int patch = 0; patch < 256; patch++) {
			cell.fluvialReach = 0;
			if (RiverCover.choose(cell, true, false, false, false, 2, patch) == Blocks.CLAY) slow++;
			cell.fluvialReach = RiverDeposit.SWAMP;
			if (RiverCover.choose(cell, true, false, false, false, 2, patch) == Blocks.CLAY) swamp++;
		}
		assertTrue(slow >= 0.15 * 256 && slow <= 0.25 * 256);
		assertTrue(swamp >= 0.35 * 256 && swamp <= 0.45 * 256);
	}
}
