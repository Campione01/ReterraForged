package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;

class FluvialFreezePolicyTest {
	private static final Levels LEVELS = new Levels(256, 63);
	private static final BlockPos ALPINE_WATER = new BlockPos(0, 192, 0);
	private static final BlockPos BELOW_SNOW_LINE = new BlockPos(0, 120, 0);
	private static HolderGetter<Biome> biomes;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		biomes = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
	}

	@Test
	void channelNeedsASnowyBiomeEvenWhereAltitudeWouldFreezeARegularTaiga() {
		Holder<Biome> taiga = biomes.getOrThrow(Biomes.TAIGA);
		assertTrue(taiga.value().coldEnoughToSnow(ALPINE_WATER), "temperature-only mutant freezes this witness");
		assertEquals(Biome.Precipitation.SNOW, taiga.value().getPrecipitationAt(ALPINE_WATER.above()));
		assertFalse(iceAtTop(FluvialLandform.CHANNEL, taiga, null, ALPINE_WATER));
		assertTrue(iceAtTop(FluvialLandform.CHANNEL, biomes.getOrThrow(Biomes.FROZEN_RIVER), null, ALPINE_WATER),
			"never-freeze-channel mutant removes ordinary ice from still sources in a snowy river");
	}

	@Test
	void lakeFollowsLandSnowLineEvenWhenItsInteriorBiomeIsFrozenRiver() {
		Holder<Biome> frozenRiver = biomes.getOrThrow(Biomes.FROZEN_RIVER);
		Biome taiga = biome(Biomes.TAIGA);
		assertEquals(Biome.Precipitation.SNOW, frozenRiver.value().getPrecipitationAt(BELOW_SNOW_LINE.above()));
		assertEquals(Biome.Precipitation.RAIN, taiga.getPrecipitationAt(BELOW_SNOW_LINE.above()));
		assertFalse(iceAtTop(FluvialLandform.LAKE, frozenRiver, taiga, BELOW_SNOW_LINE),
			"ignore-surrounding-land mutant freezes a lake beside green taiga");
		assertTrue(iceAtTop(FluvialLandform.LAKE, frozenRiver, taiga, ALPINE_WATER),
			"base-temperature-only lake mutant loses the snowy alpine lake");
		assertTrue(iceAtTop(FluvialLandform.LAKE, biomes.getOrThrow(Biomes.TAIGA), taiga, ALPINE_WATER),
			"alpine lakes can freeze where the exposed biome itself is an altitude-snowy taiga");
		assertFalse(iceAtTop(FluvialLandform.LAKE, biomes.getOrThrow(Biomes.PLAINS), taiga, ALPINE_WATER),
			"a lake needs a snowy exposed biome too");
	}

	@Test
	void coldAndDryDoesNotCountAsSnow() {
		Biome snow = biome(Biomes.SNOWY_PLAINS);
		Biome dry = new Biome.BiomeBuilder().hasPrecipitation(false).temperature(0.0F).downfall(0.0F)
			.specialEffects(snow.getSpecialEffects()).mobSpawnSettings(snow.getMobSettings()).generationSettings(snow.getGenerationSettings()).build();
		assertTrue(dry.coldEnoughToSnow(ALPINE_WATER));
		assertEquals(Biome.Precipitation.NONE, dry.getPrecipitationAt(ALPINE_WATER.above()));
		assertFalse(iceAtTop(FluvialLandform.CHANNEL, Holder.direct(dry), null, ALPINE_WATER));
		assertFalse(iceAtTop(FluvialLandform.LAKE, biomes.getOrThrow(Biomes.SNOWY_PLAINS), dry, ALPINE_WATER),
			"temperature-only land mutant treats cold dry land as snowy");
	}

	@Test
	void landBiomeIsKeptAcrossCellCopiesBeforeTheLakeGetsRiverClimate() {
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
		try {
			var heightmap = context.generator.getHeightmap();
			float lakeTop = (BELOW_SNOW_LINE.getY() + 0.5F) / context.levels.worldHeight;
			Climate.ParameterPoint point = Climate.parameters(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
			var source = MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(List.of(Pair.of(point, biomes.getOrThrow(Biomes.TAIGA)))));
			for (boolean interior : new boolean[] { true, false }) {
				var cell = new Cell();
				FluvialMarks.lake(cell, interior, lakeTop);
				FluvialMarks.afterClimate(cell, heightmap, FluvialLandTemperature.of(source));
				assertSame(biome(Biomes.TAIGA), cell.fluvialLakeLandBiome);
				assertEquals(interior, cell.fluvialRiverClimate);
				var copy = new Cell();
				copy.copyFrom(cell);
				assertSame(cell.fluvialLakeLandBiome, copy.fluvialLakeLandBiome);
				assertNull(copy.reset().fluvialLakeLandBiome);
			}
		} finally {
			context.close();
		}
	}

	@Test
	void onlyTheOriginalGeneratedSurfaceWaterRetainsItsWeatherVeto() {
		Holder<Biome> taiga = biomes.getOrThrow(Biomes.TAIGA);
		BiomeManager manager = new BiomeManager((x, y, z) -> taiga, 0L);
		WaterPlan plan = levelPlan(FluvialLandform.CHANNEL, null, ALPINE_WATER, 3, FluvialWaterPlacement.freezer(manager));
		var chunk = newFreezeChunk(new ChunkPos(0, 0));
		var source = Blocks.WATER.defaultBlockState();
		var field = chunk.reader();
		chunk.setBlockState(ALPINE_WATER, source, false);
		assertTrue(taiga.value().shouldFreeze(field, ALPINE_WATER, false), "vanilla can freeze ordinary water at this elevation");
		FluvialWaterPlacement.apply(chunk, manager, plan, Blocks.STONE.defaultBlockState());
		assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(field, ALPINE_WATER));
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(field, ALPINE_WATER.below()), "only the generated top is protected");
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(field, ALPINE_WATER.above()), "new water above the top is ordinary");
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(field, ALPINE_WATER.east(16)), "adjacent chunk is unmarked");
		assertFalse(FluvialFreezeProtection.contains(chunk, ALPINE_WATER.east(16)), "a local-coordinate alias cannot match");
		chunk.setBlockState(ALPINE_WATER, source.setValue(LiquidBlock.LEVEL, 1), false);
		chunk.setBlockState(ALPINE_WATER, source, false);
		assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(field, ALPINE_WATER), "level changes of the same water keep provenance");
		chunk.setBlockState(ALPINE_WATER, Blocks.AIR.defaultBlockState(), false);
		chunk.setBlockState(ALPINE_WATER, source, false);
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(field, ALPINE_WATER), "replacement water can freeze at the identical XYZ");

		Holder<Biome> snowy = biomes.getOrThrow(Biomes.FROZEN_RIVER);
		BiomeManager snowyManager = new BiomeManager((x, y, z) -> snowy, 0L);
		var snowyChunk = newFreezeChunk(new ChunkPos(0, 0));
		FluvialWaterPlacement.apply(snowyChunk, snowyManager,
			levelPlan(FluvialLandform.CHANNEL, null, ALPINE_WATER, 3, FluvialWaterPlacement.freezer(snowyManager)), Blocks.STONE.defaultBlockState());
		assertTrue(snowyChunk.getBlockState(ALPINE_WATER).is(Blocks.ICE));
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(snowyChunk.reader(), ALPINE_WATER));
	}

	@Test
	void provenanceSurvivesPromotionAndChunkNbtWithExactSignedCoordinates() throws Exception {
		ChunkPos origin = new ChunkPos(-1, 1);
		BlockPos water = new BlockPos(origin.getBlockX(15), -1, origin.getBlockZ(4));
		var source = Blocks.WATER.defaultBlockState();
		var proto = newFreezeChunk(origin);
		proto.setBlockState(water, source, false);
		FluvialFreezeProtection.add(proto, water);
		var promoted = newFreezeChunk(origin);
		promoted.setBlockState(water, source, false);
		FluvialFreezeProtection.copy(proto, promoted);
		proto.setBlockState(water, Blocks.AIR.defaultBlockState(), false);
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(proto.reader(), water));
		assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(promoted.reader(), water), "promotion copies before proto mutation");

		var tag = new CompoundTag();
		FluvialFreezeProtection.write(promoted, tag);
		var bytes = new ByteArrayOutputStream();
		NbtIo.write(tag, new DataOutputStream(bytes));
		CompoundTag persisted = NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
		var reloaded = newFreezeChunk(origin);
		reloaded.setBlockState(water, source, false);
		FluvialFreezeProtection.read(reloaded, persisted);
		assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(reloaded.reader(), water));
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(reloaded.reader(), water.above()));
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(reloaded.reader(), water.below()));

		var neighbor = newFreezeChunk(new ChunkPos(origin.x + 1, origin.z));
		neighbor.setBlockState(water.east(16), source, false);
		FluvialFreezeProtection.read(neighbor, persisted);
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(neighbor.reader(), water.east(16)), "metadata cannot protect a relocated chunk");
		var stale = newFreezeChunk(origin);
		FluvialFreezeProtection.read(stale, persisted);
		stale.setBlockState(water, source, false);
		assertTrue(FluvialFreezePolicy.allowsVanillaFreeze(stale.reader(), water), "a saved marker needs the water it describes");

		int exact = persisted.getIntArray(FluvialFreezeProtection.NBT_KEY)[2];
		for (int[] malformed : List.of(new int[] { origin.x, origin.z, exact, exact },
				new int[] { origin.x, origin.z, exact + (1 << 20) }, new int[WaterPlan.COLUMNS + 3])) {
			var invalid = newFreezeChunk(origin);
			invalid.setBlockState(water, source, false);
			var badTag = new CompoundTag();
			badTag.putIntArray(FluvialFreezeProtection.NBT_KEY, malformed);
			FluvialFreezeProtection.read(invalid, badTag);
			assertNull(invalid.reterraforged$freezeProtection(), "malformed data cannot leave partially loaded markers");
		}
	}

	private static FreezeTestChunk newFreezeChunk(ChunkPos pos) {
		return new FreezeTestChunk(pos, biomes.getOrThrow(Biomes.PLAINS));
	}

	@Test
	void snowyBanksKeepOneIceBlockAndTheExposedMiddleResistsVanillaFreeze() {
		var snow = biomes.getOrThrow(Biomes.FROZEN_RIVER);
		var manager = new BiomeManager((x, y, z) -> snow, 0L);
		var freezer = FluvialWaterPlacement.freezer(manager);
		Cell river = new Cell();
		Cell dry = new Cell();
		river.height = LEVELS.scale(189);
		river.fluvialLandform = FluvialLandform.CHANNEL;
		river.fluvialWaterLevel = LEVELS.scale(192);
		river.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.PLACE_BED, ColumnClass.BAND_NONE, 0);
		// The west bank is outside the chunk. Neither end of the chunk is a bank.
		FluvialWaterPlanner.ColumnSampler strip = (x, z) -> x >= 0 && x <= 4 ? river : dry;
		var legacy = FluvialWaterPlanner.plan(LEVELS, strip, 0, 0, freezer);
		river.fluvialFlags = Cell.RIVER_SURFACE;
		var plan = FluvialWaterPlanner.plan(LEVELS, strip, 0, 0, freezer);
		assertSameGeometry(legacy, plan);
		var chunk = newFreezeChunk(new ChunkPos(0, 0));
		FluvialWaterPlacement.apply(chunk, manager, plan, Blocks.STONE.defaultBlockState());
		var field = chunk.reader();
		for (int z = 0; z < WaterPlan.CHUNK_SIZE; z++) {
			for (int x = 0; x <= 4; x++) {
				int column = WaterPlan.column(x, z);
				boolean rim = x == 0 || x == 4;
				var water = new BlockPos(x, 192, z);
				assertEquals(WaterPlan.ICE, cap(legacy, x, z));
				assertTrue(chunk.getBlockState(water).is(rim ? Blocks.ICE : Blocks.WATER), water.toString());
				assertTrue(chunk.getBlockState(water.below()).is(Blocks.WATER));
				assertEquals(!rim, plan.keepsLiquid(column));
				assertEquals(rim, FluvialFreezePolicy.allowsVanillaFreeze(field, water));
			}
		}
		assertTrue(snow.value().shouldFreeze(field, new BlockPos(1, 192, 7), true), "vanilla would advance the rim");
	}

	@Test
	void onlySmallStillPoolsCanFreezeAcrossTheChannel() {
		var snow = biomes.getOrThrow(Biomes.FROZEN_RIVER);
		var manager = new BiomeManager((x, y, z) -> snow, 0L);
		var cell = new Cell();
		FluvialWaterPlanner.ColumnSampler pools = (x, z) -> {
			cell.reset();
			if (z < 6 || z > 10) return cell;
			cell.height = LEVELS.scale(189);
			cell.fluvialWaterLevel = LEVELS.scale(192);
			cell.fluvialLandform = x == 5 ? FluvialLandform.LAKE : FluvialLandform.CHANNEL;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			if (x == 4) cell.fluvialFlags |= Cell.MOUTH_WATER;
			cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.PLACE_POOL, ColumnClass.BAND_NONE, 0);
			cell.fluvialReach = (short) (x == 2 || x == 5 ? RiverDeposit.MEDIUM : x == 3 ? RiverDeposit.LARGE : 0);
			return cell;
		};
		var plan = FluvialWaterPlanner.plan(LEVELS, pools, 0, 0, FluvialWaterPlacement.freezer(manager));
		assertEquals(WaterPlan.ICE, cap(plan, 1, 8));
		for (int x : new int[] { 2, 3 }) {
			assertEquals(WaterPlan.ICE, cap(plan, x, 6));
			assertEquals(WaterPlan.SOURCE, cap(plan, x, 8));
			assertTrue(plan.keepsLiquid(WaterPlan.column(x, 8)));
		}
		assertTrue(plan.keepsLiquid(WaterPlan.column(4, 6)), "mouth veto includes the bank");
		assertEquals(WaterPlan.ICE, cap(plan, 5, 8), "lake climate still controls the whole lake");
		var taiga = biomes.getOrThrow(Biomes.TAIGA);
		var alpine = FluvialWaterPlacement.freezer(new BiomeManager((x, y, z) -> taiga, 0L));
		var green = FluvialWaterPlanner.plan(LEVELS, pools, 0, 0, alpine);
		assertTrue(green.keepsLiquid(WaterPlan.column(1, 8)), "a pool still needs a snowy base climate");
		assertTrue(green.keepsLiquid(WaterPlan.column(2, 6)), "a bank still needs a snowy base climate");
	}

	@Test
	void neitherNarrowRunsNorTheLipAndFootOfAFallCloseWithIce() {
		var cell = new Cell();
		var plan = FluvialWaterPlanner.plan(LEVELS, (x, z) -> {
			cell.reset();
			if (z < 4 || z > 5) return cell;
			int top = x < 8 ? 90 : 80;
			cell.height = LEVELS.scale(x < 8 ? 70 : 76);
			cell.fluvialWaterLevel = LEVELS.scale(top);
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			int place = x < 5 ? ColumnClass.PLACE_BED : ColumnClass.PLACE_POOL;
			cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, place, ColumnClass.BAND_NONE, 0);
			return cell;
		}, 0, 0, (x, y, z) -> true);
		for (int z : new int[] { 4, 5 }) {
			assertTrue(plan.keepsLiquid(WaterPlan.column(2, z)), "two rims would close this narrow run");
			assertEquals(WaterPlan.ICE, cap(plan, 6, z), "still pool above the lip");
			assertEquals(WaterColumnType.WATERFALL, plan.type(WaterPlan.column(7, z)));
			assertTrue(plan.waterTop(WaterPlan.column(8, z)) > plan.surface(WaterPlan.column(8, z)));
			for (int x : new int[] { 7, 8 }) {
				int column = WaterPlan.column(x, z);
				assertTrue(plan.keepsLiquid(column), "a pool mark cannot freeze a fall");
				for (byte block : plan.profile(column)) assertNotEquals(WaterPlan.ICE, block);
			}
		}
	}

	private static Levels brookLevels(int rules) {
		return new Levels(TestContexts.withRules(TestContexts.preset(), rules));
	}

	@Test
	void aMarkedCourseSurvivesTheFinalBrookIceAndWeatherWhileQuietBanksFreeze() {
		var levels = brookLevels(WorldRules.RIVER_ICE_EDGE);
		var snow = biomes.getOrThrow(Biomes.FROZEN_RIVER);
		var manager = new BiomeManager((x, y, z) -> snow, 0L);
		var cell = new Cell();
		FluvialWaterPlanner.ColumnSampler brook = (x, z) -> {
			cell.reset();
			if (z < 5 || z > 9) return cell;
			int top = x < 16 ? 112 : 80;
			cell.height = levels.scale(top - 1) + levels.unit * .25F;
			cell.fluvialWaterLevel = levels.scale(top) + levels.unit * .25F;
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			int place = z == 7 ? ColumnClass.PLACE_POOL : ColumnClass.PLACE_BED;
			cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, place, 0, 0);
			if (z == 7) cell.fluvialClass |= ColumnClass.OPEN_WATER;
			return cell;
		};
		for (int minX : new int[] { 0, 16 }) {
			var plan = FluvialWaterPlanner.plan(levels, brook, minX, 0, FluvialWaterPlacement.freezer(manager));
			var chunk = newFreezeChunk(new ChunkPos(minX >> 4, 0));
			FluvialWaterPlacement.apply(chunk, manager, plan, Blocks.STONE.defaultBlockState());
			var field = chunk.reader();
			for (int x = minX; x < minX + 16; x++) {
				var top = new BlockPos(x, x <= 16 ? 112 : 80, 7);
				assertTrue(chunk.getBlockState(top).is(Blocks.WATER), top.toString());
				assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(field, top));
			}
			var far = minX == 0 ? new BlockPos(0, 112, 7) : new BlockPos(31, 80, 7);
			assertTrue(snow.value().shouldFreeze(field, far, false), "the exposed source needs a weather veto");
			// These are inside the rims. Counting the path as a mouth would make this narrow brook look wide.
			assertTrue(chunk.getBlockState(far.north()).is(Blocks.ICE));
			assertTrue(chunk.getBlockState(far.south()).is(Blocks.ICE));
			if (minX == 16) {
				for (int y = 81; y < 112; y++) {
					var state = chunk.getBlockState(new BlockPos(16, y, 7));
					assertTrue(state.is(Blocks.WATER));
					assertEquals(8, state.getValue(LiquidBlock.LEVEL));
				}
				assertTrue(chunk.getBlockState(new BlockPos(16, 80, 7)).getFluidState().isSource());
			}
		}
	}

	@Test
	void oneLongChordOnALevelRiverDoesNotSplitTheIceAtAChunkBoundary() {
		Levels old = brookLevels(WorldRules.RIVER_FACE_COVER), now = brookLevels(WorldRules.RIVER_ICE_EDGE);
		var cell = new Cell();
		FluvialWaterPlanner.ColumnSampler river = (x, z) -> {
			cell.reset();
			int along = x + z;
			if (along < 0 || along >= (z == 0 ? 18 : z < 0 ? 16 : 17)) return cell;
			cell.height = now.scale(348) + now.unit * .25F;
			cell.fluvialWaterLevel = now.scale(351) + now.unit * .25F;
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			cell.fluvialReach = RiverDeposit.MEDIUM | 6;
			return cell;
		};
		FluvialWaterPlanner.Freezer frost = (x, y, z) -> true;
		int open = 0;
		for (int start : new int[] { 0, 16 }) {
			var legacy = FluvialWaterPlanner.plan(old, river, start, 0, frost);
			var trial = FluvialWaterPlanner.plan(now, river, start, 0, frost);
			assertSameGeometry(legacy, trial);
			for (int i = 0; i < WaterPlan.COLUMNS; i++) {
				byte[] a = legacy.profile(i), b = trial.profile(i);
				if (i >= 16) assertTrue(java.util.Arrays.equals(a, b), "narrower flat");
				if (i >= 16 || start + i < 2 || start + i > 15) continue;
				assertEquals(WaterPlan.SOURCE, a[a.length - 1]);
				for (int j = 0; j < a.length - 1; j++) assertEquals(a[j], b[j]);
				assertEquals(b[b.length - 1] != WaterPlan.ICE, trial.keepsLiquid(i));
				if (trial.keepsLiquid(i)) open++;
			}
		}
		assertTrue(open <= 3, "no straight slot across the ice");

		// A diagonal chord of 23 columns measures 16.3 blocks and has its old rims again; both chunks have to read all of it.
		FluvialWaterPlanner.ColumnSampler wide = (x, z) -> {
			cell.reset();
			if (x + z < 0 || x + z >= 23) return cell;
			cell.height = now.scale(348) + now.unit * .25F;
			cell.fluvialWaterLevel = now.scale(351) + now.unit * .25F;
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			cell.fluvialReach = RiverDeposit.MEDIUM | 6;
			return cell;
		};
		assertTrue(FluvialWaterPlanner.plan(now, wide, 0, 0, frost).keepsLiquid(WaterPlan.column(1, 0)));
		assertTrue(FluvialWaterPlanner.plan(now, wide, 16, 0, frost).keepsLiquid(WaterPlan.column(21 - 16, 0)));

		// The first full block beyond the brook leaves an opening around the centre.
		// Once the transition ends the original river rims decide every column again.
		for (int width : new int[] { 13, 17 }) {
			FluvialWaterPlanner.ColumnSampler reach = (x, z) -> {
				cell.reset();
				if (x < 0 || x >= width) return cell;
				cell.height = now.scale(348) + now.unit * .25F;
				cell.fluvialWaterLevel = now.scale(351) + now.unit * .25F;
				cell.fluvialLandform = FluvialLandform.CHANNEL;
				cell.fluvialFlags = Cell.RIVER_SURFACE;
				cell.fluvialReach = RiverDeposit.MEDIUM | 4;
				return cell;
			};
			var trial = FluvialWaterPlanner.plan(now, reach, 0, 0, frost);
			var control = FluvialWaterPlanner.plan(old, reach, 0, 0, frost);
			assertSameGeometry(control, trial);
			for (int i = 0; i < WaterPlan.COLUMNS; i++) {
				int x = i % 16;
				if (width == 17) assertTrue(java.util.Arrays.equals(control.profile(i), trial.profile(i)));
				else if (x == 6) assertTrue(trial.keepsLiquid(i));
				else if (x >= 1 && x <= 11 && Math.abs(x - 6) >= 4) {
					assertTrue(control.keepsLiquid(i));
					assertFalse(trial.keepsLiquid(i));
				}
			}
		}
	}

	@Test
	void shortPoolsKeepOnlyTheRimAndSnowyBanksKeepTheirSoil() {
		var old = brookLevels(WorldRules.EXTRA_AIR);
		var now = brookLevels(WorldRules.RIVER_FACE_COVER);
		Cell cell = new Cell();
		FluvialWaterPlanner.ColumnSampler brook = (x, z) -> {
			cell.reset();
			if (z < 1 || z == 3 || z == 9 || z > 14) return cell;
			// Both streams cross the west chunk edge. They have 23 and 24 level columns.
			int top = x < -5 ? 94 : x < (z < 9 ? 18 : 19) ? 90 : 86;
			cell.height = now.scale(80) + now.unit * .25F;
			cell.fluvialWaterLevel = now.scale(top) + now.unit * .25F;
			cell.fluvialLandform = z < 3 ? FluvialLandform.LAKE : FluvialLandform.CHANNEL;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			cell.fluvialClass = ColumnClass.of(1, ColumnClass.PLACE_POOL, 0, 0);
			return cell;
		};
		var before = FluvialWaterPlanner.plan(old, brook, 0, 0, (x, y, z) -> true);
		var after = FluvialWaterPlanner.plan(now, brook, 0, 0, (x, y, z) -> true);
		assertSameGeometry(before, after);
		assertEquals(WaterPlan.ICE, cap(before, 8, 6));
		assertEquals(WaterPlan.ICE, cap(after, 8, 1));
		assertEquals(WaterPlan.ICE, cap(after, 8, 12));
		for (int z = 4; z <= 8; z++) {
			boolean rim = z == 4 || z == 8;
			assertEquals(rim, cap(after, 8, z) == WaterPlan.ICE);
			assertEquals(!rim, after.keepsLiquid(WaterPlan.column(8, z)));
		}
		var sand = Blocks.SAND.defaultBlockState();
		var rock = Blocks.STONE.defaultBlockState();
		var snow = Blocks.SNOW_BLOCK.defaultBlockState();
		FluvialSurfaceRule.ColumnReader bank = (c, x, z) -> {
			c.biome = x == 2 ? BiomeType.GRASSLAND : BiomeType.TUNDRA;
			c.fluvialLandform = FluvialLandform.BANK;
			c.fluvialFlags = Cell.RIVER_SURFACE;
			c.height = now.scale(95);
			if (x == 3) c.fluvialReach = RiverDeposit.shore(0, ColumnClass.GRAIN_GRAVEL_SAND);
		};
		var face = new FluvialSurfaceRule((x, y, z) -> y == 95 ? snow : sand, rock, null, now, bank);
		assertSame(snow, face.tryApply(1, 95, 0));
		assertSame(rock, face.tryApply(1, 91, 0));
		assertSame(sand, face.tryApply(2, 91, 0));
		assertSame(sand, face.tryApply(3, 91, 0));
		assertSame(sand, new FluvialSurfaceRule((x, y, z) -> sand, rock, null, old, bank).tryApply(1, 91, 0));
	}

	@Test
	void aFallOnAChunkEdgeOpensATongueOnBothSidesWithoutChangingTheWaterBelow() {
		var old = brookLevels(WorldRules.EXTRA_AIR);
		var now = brookLevels(WorldRules.RIVER_FACE_COVER);
		var snow = FluvialWaterPlacement.freezer(new BiomeManager((x, y, z) -> biomes.getOrThrow(Biomes.FROZEN_RIVER), 0L));
		Cell cell = new Cell();
		for (int width : new int[] { 7, 12, 14 }) {
			FluvialWaterPlanner.ColumnSampler brook = (x, z) -> {
				cell.reset();
				if (z < 1 || z > width) return cell;
				cell.height = now.scale(80) + now.unit * .25F;
				cell.fluvialWaterLevel = now.scale(x < 0 ? 94 : 90) + now.unit * .25F;
				cell.fluvialLandform = FluvialLandform.CHANNEL;
				cell.fluvialFlags = Cell.RIVER_SURFACE;
				cell.fluvialReach = (short) (width < 8 ? 0 : RiverDeposit.MEDIUM);
				// A pool mark ends in the flat. It must neither close the tongue nor split the quiet centre.
				int place = Math.abs(x) < 8 ? ColumnClass.PLACE_POOL : ColumnClass.PLACE_BED;
				cell.fluvialClass = ColumnClass.of(1, place, 0, 0);
				return cell;
			};
			boolean uneven = false;
			for (int minX : new int[] { -16, 0 }) {
				var before = FluvialWaterPlanner.plan(old, brook, minX, 0, snow);
				var after = FluvialWaterPlanner.plan(now, brook, minX, 0, snow);
				assertSameGeometry(before, after);
				boolean tongue = false;
				for (int d = 1; d <= 16; d++) {
					int x = minX < 0 ? 16 - d : d - 1;
					int open = 0;
					for (int z = 1; z <= width; z++) {
						int index = WaterPlan.column(x, z);
						byte[] a = before.profile(index), b = after.profile(index);
						for (int y = 0; y < a.length - 1; y++) assertEquals(a[y], b[y]);
						byte cap = b[b.length - 1];
						if (width > 12 || d == 1) assertEquals(a[a.length - 1], cap);
						else if (d > 12) assertEquals(WaterPlan.ICE, cap);
						else if (d == 3) assertEquals(z == 1 || z == width, cap == WaterPlan.ICE);
						assertEquals(cap != WaterPlan.ICE, after.keepsLiquid(index));
						if (cap != WaterPlan.ICE) open++;
						if (z <= width / 2 && d > 1) uneven |= cap != cap(after, x, width + 1 - z);
					}
					tongue |= d >= 5 && open > 0 && open < width - 2;
				}
				if (width <= 12) assertTrue(tongue, "a narrower opening before the full sheet");
			}
			if (width <= 12) assertTrue(uneven, "the two shelves need not end together");
		}
	}

	private static byte cap(WaterPlan plan, int x, int z) {
		byte[] blocks = plan.profile(WaterPlan.column(x, z));
		assertTrue(blocks.length > 0, "missing water at " + x + "," + z);
		return blocks[blocks.length - 1];
	}

	@Test
	void preparedRillKeepsItsLiquidCapThroughTheExistingWeatherProtection() {
		Holder<Biome> snow = biomes.getOrThrow(Biomes.FROZEN_RIVER);
		BiomeManager manager = new BiomeManager((x, y, z) -> snow, 0L);
		RillPlan.Column rill = new RillPlan.Column(4, 4, 191, 192);
		BlockPos water = new BlockPos(rill.x(), rill.waterY(), rill.z());
		BlockPos ordinary = water.east(5);
		Cell cell = new Cell();
		WaterPlan plan = FluvialWaterPlanner.plan(LEVELS, (x, z) -> {
			cell.reset();
			if (x == rill.x() && z == rill.z()) {
				FluvialMarks.rill(cell, rill, LEVELS.scale(rill.waterY()));
			} else if (x == ordinary.getX() && z == ordinary.getZ()) {
				FluvialMarks.channel(cell, 1.0F);
				cell.height = LEVELS.scale(ordinary.getY() - 1);
				cell.fluvialWaterLevel = LEVELS.scale(ordinary.getY());
			}
			return cell;
		}, 0, 0, FluvialWaterPlacement.freezer(manager));
		var chunk = newFreezeChunk(new ChunkPos(0, 0));
		BlockState stone = Blocks.STONE.defaultBlockState();
		chunk.setBlockState(water.below(), stone, false);
		chunk.setBlockState(ordinary.below(), stone, false);
		FluvialWaterPlacement.apply(chunk, manager, plan, stone);
		assertSame(Blocks.WATER.defaultBlockState(), chunk.getBlockState(water));
		assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(chunk.reader(), water));
		assertSame(Blocks.ICE.defaultBlockState(), chunk.getBlockState(ordinary));

		var tag = new CompoundTag();
		FluvialFreezeProtection.write(chunk, tag);
		var reloaded = newFreezeChunk(chunk.getPos());
		reloaded.setBlockState(water, Blocks.WATER.defaultBlockState(), false);
		FluvialFreezeProtection.read(reloaded, tag);
		assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(reloaded.reader(), water));
	}

	@Test
	void frozenLakeKeepsItsBedAndFeedsTheRillAtTheOutletPlane() {
		RillPlan.Column inlet = new RillPlan.Column(15, 4, 190, 192);
		RillPlan.Column fall = new RillPlan.Column(16, 4, 188, 189);
		Cell cell = new Cell();
		FluvialWaterPlanner.ColumnSampler columns = (x, z) -> {
			cell.reset();
			if (z == 4) {
				if (x == 14) {
					FluvialMarks.lake(cell, false, LEVELS.scale(192));
					cell.height = LEVELS.scale(191);
				} else if (x == inlet.x()) {
					FluvialMarks.rill(cell, inlet, LEVELS.scale(inlet.waterY()));
				} else if (x == fall.x()) {
					FluvialMarks.rill(cell, fall, LEVELS.scale(fall.waterY()));
				}
			}
			return cell;
		};
		FluvialWaterPlanner.Freezer frozen = (x, y, z) -> true;
		WaterPlan west = FluvialWaterPlanner.plan(LEVELS, columns, 0, 0, frozen);
		WaterPlan east = FluvialWaterPlanner.plan(LEVELS, columns, 16, 0, frozen);
		int lakeColumn = WaterPlan.column(14, 4);
		assertEquals(191, west.bed(lakeColumn), "an outlet supplied at the lake plane requires no deeper lake bed");
		assertEquals(WaterPlan.ICE, west.profile(lakeColumn)[0]);
		int inletColumn = WaterPlan.column(15, 4);
		assertEquals(inlet.bedY(), west.bed(inletColumn));
		assertEquals(192, west.waterTop(inletColumn), "the lake-fed crest stays liquid without moving the prepared bed");
		assertEquals(WaterPlan.SOURCE, west.profile(inletColumn)[1]);
		assertEquals(192, east.waterTop(WaterPlan.column(0, 4)));
		assertEquals(193, east.sealTop(WaterPlan.column(0, 5)), "the rim uses the settled crest, including the incoming fall");
	}

	@Test
	void theFreezePolicyChangesTheCapAndKeepsTheTerrainPlan() {
		var taiga = biomes.getOrThrow(Biomes.TAIGA);
		var frozenRiver = biomes.getOrThrow(Biomes.FROZEN_RIVER);
		assertCapWitness("alpine regular-taiga river", FluvialLandform.CHANNEL, taiga, null, ALPINE_WATER, Blocks.WATER.defaultBlockState());
		assertCapWitness("frozen river", FluvialLandform.CHANNEL, frozenRiver, null, ALPINE_WATER, Blocks.ICE.defaultBlockState());
		assertCapWitness("lake beside green taiga", FluvialLandform.LAKE, frozenRiver, taiga.value(), BELOW_SNOW_LINE, Blocks.WATER.defaultBlockState());
		assertCapWitness("lake above the taiga snow line", FluvialLandform.LAKE, taiga, taiga.value(), ALPINE_WATER, Blocks.ICE.defaultBlockState());

		// Shallow still water immediately upstream of a step relies on the original plan's bed deepening.
		var manager = new BiomeManager((x, y, z) -> taiga, 0L);
		var production = FluvialWaterPlacement.freezer(manager);
		Cell sample = new Cell();
		FluvialWaterPlanner.ColumnSampler step = (x, z) -> {
			int top = x < 8 ? 192 : 190;
			sample.height = (top - 0.5F) / LEVELS.worldHeight;
			sample.fluvialWaterLevel = (top + 0.5F) / LEVELS.worldHeight;
			sample.fluvialLandform = FluvialLandform.CHANNEL;
			return sample;
		};
		WaterPlan before = FluvialWaterPlanner.plan(LEVELS, step, 0, 0, production::freezes);
		WaterPlan after = FluvialWaterPlanner.plan(LEVELS, step, 0, 0, production);
		assertTrue(before.hasWater(WaterPlan.column(6, 0)));
		assertEquals(190, before.bed(WaterPlan.column(6, 0)), "legacy shallow feeder bed is one block deeper");
		assertSameGeometry(before, after);
	}

	private static void assertCapWitness(String name, byte landform, Holder<Biome> exposed, Biome land, BlockPos pos, BlockState expected) {
		BiomeManager manager = new BiomeManager((x, y, z) -> exposed, 0L);
		var production = FluvialWaterPlacement.freezer(manager);
		WaterPlan before = levelPlan(landform, land, pos, 1, production::freezes);
		WaterPlan after = levelPlan(landform, land, pos, 1, production);
		assertSameGeometry(before, after);
		ProtoChunk oldChunk = writeNativeBlocks(manager, before);
		ProtoChunk newChunk = writeNativeBlocks(manager, after);
		BlockState baselineCap = oldChunk.getBlockState(pos);
		assertSame(Blocks.ICE.defaultBlockState(), baselineCap, name + " baseline");
		assertSame(expected, newChunk.getBlockState(pos), name + " candidate");
		BlockPos bed = pos.below();
		BlockState baselineBed = oldChunk.getBlockState(bed);
		// Single-block ice now receives the gravel fallback.
		assertSame(Blocks.GRAVEL.defaultBlockState(), baselineBed, name + " baseline bed");
		BlockState freshCandidateBed = newChunk.getBlockState(bed);
		BlockState candidateBed = freshCandidateBed;
		if (expected.is(Blocks.WATER)) {
			int column = WaterPlan.column(pos.getX(), pos.getZ());
			assertEquals(WaterPlan.SOURCE_OVER_UNCHANGED_BED, after.profile(column)[0], name + " restored source");
			assertSame(Blocks.STONE.defaultBlockState(), freshCandidateBed, name + " source keeps the original stone bed");
			FluvialWaterPlacement.apply(oldChunk, manager, after, Blocks.STONE.defaultBlockState());
			assertSame(expected, oldChunk.getBlockState(pos), name + " source over the dressed bed");
			candidateBed = oldChunk.getBlockState(bed);
		}
		assertSame(baselineBed, candidateBed, name + " candidate bed");
		System.out.printf("[freeze] %s at %s: %s -> %s, fresh candidate bed %s, dressed candidate bed %s%n", name, pos,
			baselineCap, expected, freshCandidateBed, candidateBed);
	}

	private static void assertSameGeometry(WaterPlan before, WaterPlan after) {
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			assertEquals(before.bed(column), after.bed(column), "bed");
			assertEquals(before.surface(column), after.surface(column), "surface");
			assertEquals(before.waterTop(column), after.waterTop(column), "placed top");
			assertEquals(before.type(column), after.type(column), "column type");
			assertEquals(before.sealBottom(column), after.sealBottom(column), "seal bottom");
			assertEquals(before.sealTop(column), after.sealTop(column), "seal top");
		}
	}

	private static ProtoChunk writeNativeBlocks(BiomeManager manager, WaterPlan plan) {
		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		registry.register(Biomes.PLAINS, biome(Biomes.PLAINS), RegistrationInfo.BUILT_IN);
		var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(0, 256), registry.freeze(), null);
		var stone = Blocks.STONE.defaultBlockState();
		var pos = new BlockPos.MutableBlockPos();
		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				int bed = plan.bed(WaterPlan.column(x, z));
				chunk.setBlockState(pos.set(x, bed - 1, z), stone, false);
				chunk.setBlockState(pos.set(x, bed, z), stone, false);
			}
		}
		FluvialWaterPlacement.apply(chunk, manager, plan, stone);
		return chunk;
	}

	private static Biome biome(ResourceKey<Biome> key) {
		return biomes.getOrThrow(key).value();
	}

	/** Deep still source profile extending through the complete halo. */
	private static boolean iceAtTop(byte landform, Holder<Biome> exposed, Biome land, BlockPos water) {
		var manager = new BiomeManager((x, y, z) -> exposed, 0L);
		WaterPlan plan = levelPlan(landform, land, water, 5, FluvialWaterPlacement.freezer(manager));
		int column = WaterPlan.column(0, 0);
		assertEquals(water.getY(), plan.waterTop(column));
		byte[] profile = plan.profile(column);
		for (int y = 0; y < profile.length - 1; y++) {
			assertEquals(0, WaterPlan.level(profile[y]), "the lower water stays a source");
		}
		return profile[profile.length - 1] == WaterPlan.ICE;
	}

	private static WaterPlan levelPlan(byte landform, Biome land, BlockPos water, int depth, FluvialWaterPlanner.Freezer freezer) {
		Cell sample = new Cell();
		sample.height = (water.getY() - depth + 0.5F) / LEVELS.worldHeight;
		sample.fluvialLandform = landform;
		sample.fluvialLakeLandBiome = land;
		sample.fluvialWaterLevel = (water.getY() + 0.5F) / LEVELS.worldHeight;
		return FluvialWaterPlanner.plan(LEVELS, (x, z) -> sample, 0, 0, freezer);
	}
}
