package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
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
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.CountingOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.SyntheticOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.WaterFixtureOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * The surface water chain on real contexts with the water fixture overlay (W6): chunks built from the tile heights, each placed on
 * its own, give water exactly where planned and no water block with an air neighbour it could run into; tile-border chunks plan the
 * same water whether the neighbouring tile is cached or not; and without an overlay the hook does no work at all (gate G3(2)).
 */
class FluvialWaterPlacementTest {
	static final int SEED = 0;
	static final int TILE_BLOCKS = 16 << TestContexts.TILE_SIZE;
	static BlockState STONE;
	static final int AIR = 0, SOLID = 1, WATER = 2, OTHER = 3, ICE = 4, GRAVEL = 5;
	static final int MIN_Y = 0, HEIGHT = 256;
	static Preset preset;
	static Levels levels;
	static Heightmap heightmap;
	static WaterFixtureOverlay fixture;
	static MappedRegistry<Biome> biomes;
	static BiomeManager plains, snowy;
	static final List<GeneratorContext> CONTEXTS = new ArrayList<>();

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		STONE = Blocks.STONE.defaultBlockState();
		preset = TestContexts.preset();
		GeneratorContext probe = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT);
		levels = probe.levels;
		heightmap = probe.generator.getHeightmap();
		long centre = heightmap.continent().getNearestCenter(0, 0);
		int[] site = WaterFixtureOverlay.findSite(heightmap, levels, TILE_BLOCKS, PosUtil.unpackLeft(centre), PosUtil.unpackRight(centre));
		fixture = new WaterFixtureOverlay(heightmap, levels, site[0], site[1]);
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		Holder<Biome> plainsBiome = biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		Holder<Biome> snowyBiome = biomes.register(Biomes.SNOWY_PLAINS, vanilla.getOrThrow(Biomes.SNOWY_PLAINS).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
		plains = new BiomeManager((x, y, z) -> plainsBiome, 0L);
		snowy = new BiomeManager((x, y, z) -> snowyBiome, 0L);
		System.out.println("[water] fixture at " + site[0] + "," + site[1] + ", lake level " + fixture.lakeLevel + ", sea level " + levels.waterLevel);
	}

	@AfterEach
	void closeContexts() {
		CONTEXTS.forEach(GeneratorContext::close);
		CONTEXTS.clear();
	}

	static GeneratorContext context(raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay overlay) {
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		CONTEXTS.add(context);
		return context;
	}

	static ProtoChunk emptyChunk(int chunkX, int chunkZ) {
		return new ProtoChunk(new ChunkPos(chunkX, chunkZ), UpgradeData.EMPTY, LevelHeightAccessor.create(MIN_Y, HEIGHT), biomes, null);
	}

	@Test
	void aQuietStepIsOpenWaterFromBankToBank() {
		var recipe = TestContexts.preset().forNewWorld();
		recipe.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		recipe.rivers().waterfalls.enabled = true;
		var on = new Levels(recipe);
		recipe.rivers().waterfalls.enabled = false;
		var off = new Levels(recipe);
		Cell cell = new Cell();
		for (int width : new int[] { 16, 17, 37, 68 }) {
			for (boolean alongX : new boolean[] { false, true }) {
				FluvialWaterPlanner.ColumnSampler sample = (x, z) -> {
					cell.reset();
					int across = (alongX ? x : z) + width / 2;
					if (across < 0 || across >= width) return cell;
					int y = (alongX ? z : x) < 0 ? 79 : 78;
					cell.height = (y - 3.75F) / on.worldHeight;
					cell.fluvialWaterLevel = (y + .25F) / on.worldHeight;
					cell.fluvialLandform = FluvialLandform.CHANNEL;
					cell.fluvialFlags = Cell.RIVER_SURFACE;
					cell.fluvialReach = RiverDeposit.LARGE;
					return cell;
				};
				int open = 0;
				for (int start = -width / 2 & ~15; start <= (width - 1) / 2; start += 16) {
					int x = alongX ? start : 0, z = alongX ? 0 : start;
					WaterPlan base = FluvialWaterPlanner.plan(off, sample, x, z);
					WaterPlan placed = FluvialWaterPlanner.plan(on, sample, x, z);
					for (int i = 0; i < 256; i++) {
						assertEquals(base.hasWater(i), placed.hasWater(i), width + " wide, column " + i);
						if (!base.hasWater(i)) continue;
						assertTrue(placed.sameProfile(i, base));
						if ((alongX ? i >> 4 : i & 15) == 0) open++;
					}
				}
				assertEquals(width, open);
			}
		}
	}

	@Test
	void theBendBeyondBothSidesOfTheHaloFeedsTheSameFloodInBothChunks() {
		var recipe = TestContexts.preset().forNewWorld();
		recipe.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		recipe.rivers().waterfalls.enabled = true;
		var levels = new Levels(recipe);
		var cell = new Cell();
		FluvialWaterPlanner.ColumnSampler sample = (x, z) -> {
			cell.reset();
			if (x < -5 || x > 44 || z < -32 || z > 27) return cell;
			int y = x - z >= 50 ? 92 : 91;
			cell.height = 87.25F / levels.worldHeight;
			cell.fluvialWaterLevel = (y + .25F) / levels.worldHeight;
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialClass = ColumnClass.CHANNEL_FLOOR;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			cell.fluvialReach = RiverDeposit.LARGE;
			return cell;
		};
		var west = new FluvialWaterPlanner.Columns(levels, sample, -17, -17, 50);
		int[] reach = FluvialWaterPlanner.floodReach(west, 0, 0, 16);
		assertTrue(reach[1] > 16 && reach[2] > 16);
	}

	@Test
	void theSettledProfilesAgreeAcrossASeamWithADistantOrShortUpperShelf() {
		var recipe = TestContexts.preset().forNewWorld();
		recipe.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		recipe.rivers().waterfalls.enabled = true;
		var levels = new Levels(recipe);
		var cell = new Cell();
		for (boolean separate : new boolean[]{true, false}) {
			FluvialWaterPlanner.ColumnSampler sample = (x, z) -> {
				cell.reset();
				boolean other = separate && z == 0 && (x == -12 || x == -11);
				if (!other && (x < -5 || x > 60 || z < -48 || z > 27 || !separate && x - z > 58)) return cell;
				int y = (other ? x == -12 : x - z >= 50) ? 92 : 91;
				cell.height = 87.25F / levels.worldHeight;
				cell.fluvialWaterLevel = (y + .25F) / levels.worldHeight;
				cell.fluvialLandform = FluvialLandform.CHANNEL;
				cell.fluvialClass = ColumnClass.CHANNEL_FLOOR;
				cell.fluvialFlags = Cell.RIVER_SURFACE;
				cell.fluvialReach = RiverDeposit.LARGE;
				return cell;
			};
			var west = FluvialWaterPlanner.plan(levels, sample, 0, 0);
			var east = FluvialWaterPlanner.plan(levels, sample, 16, 0);
			assertEquals(92, east.waterTop(0));
			assertEquals(east.bed(0), west.bed(15));
			assertArrayEquals(east.profile(0), west.profile(15));
		}
	}

	@Test
	void theStoredChannelFloorCarriesTheCornerFloodWithFallsOffEvenInAnOldWorld() {
		var recipe = TestContexts.preset().forNewWorld();
		recipe.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		recipe.rivers().waterfalls.enabled = false;
		for (int rules : new int[]{1, WorldRules.BAR_FRONT, WorldRules.CURRENT}) {
			var levels = new Levels(TestContexts.withRules(recipe, rules));
			assertFalse(levels.waterfalls);
			var cell = new Cell();
			for (boolean marked : new boolean[]{false, true}) {
				FluvialWaterPlanner.ColumnSampler sample = (x, z) -> {
					cell.reset();
					if (x < -5 || x > 60 || z < -48 || z > 27) return cell;
					int y = x - z >= 50 ? 92 : 91;
					cell.height = 87.25F / levels.worldHeight;
					cell.fluvialWaterLevel = (y + .25F) / levels.worldHeight;
					cell.fluvialLandform = FluvialLandform.CHANNEL;
					cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_BED, 0, 0);
					if (marked) cell.fluvialClass |= ColumnClass.CHANNEL_FLOOR;
					cell.fluvialFlags = Cell.RIVER_SURFACE;
					cell.fluvialReach = RiverDeposit.LARGE;
					return cell;
				};
				var west = FluvialWaterPlanner.plan(levels, sample, 0, 0);
				var east = FluvialWaterPlanner.plan(levels, sample, 16, 0);
				for (int z = 0; z <= 8; z++) {
					int a = WaterPlan.column(15, z), b = WaterPlan.column(0, z);
					assertEquals(marked ? 92 : 91, west.waterTop(a));
					assertEquals(92, east.waterTop(b));
					if (marked) assertArrayEquals(east.profile(b), west.profile(a));
				}
			}
		}
	}

	@Test
	void bothChunksReachTheSourcesAtTheFarCornerOfAWideBend() {
		var recipe = TestContexts.preset().forNewWorld();
		recipe.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		recipe.rivers().waterfalls.enabled = true;
		var levels = new Levels(recipe);
		var cell = new Cell();
		FluvialWaterPlanner.ColumnSampler sample = (x, z) -> {
			cell.reset();
			if (x < -5 || x > 90 || z < -75 || z > 27) return cell;
			int y = x - z >= (x >= 70 || z <= -55 ? 76 : 80) ? 92 : 91;
			cell.height = 87.25F / levels.worldHeight;
			cell.fluvialWaterLevel = (y + .25F) / levels.worldHeight;
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialClass = ColumnClass.CHANNEL_FLOOR;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			cell.fluvialReach = RiverDeposit.LARGE;
			return cell;
		};
		var west = FluvialWaterPlanner.plan(levels, sample, 0, 0);
		var east = FluvialWaterPlanner.plan(levels, sample, 16, 0);
		assertEquals(92, east.waterTop(0));
		assertEquals(92, west.waterTop(15));
		assertEquals(east.bed(0), west.bed(15));
		assertArrayEquals(east.profile(0), west.profile(15));
	}

	@Test
	void drainedFallLipSealsTheTwoLowerSourcesAcrossAChunkCorner() {
		var high = new Levels(512, 63);
		var cell = new Cell();
		// The two rows end on unfed steps. The terrain below the eastern lip leaves seven and eight blocks of air.
		FluvialWaterPlanner.ColumnSampler lip = (x, z) -> {
			cell.reset();
			if (z < -1 || z > 0 || x < -4 || x > 0) return cell;
			int top = x < 0 ? 333 : 334 - z;
			cell.height = high.scale(top - 1);
			cell.fluvialWaterLevel = high.scale(top);
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			cell.fluvialClass = (short) (ColumnClass.CHANNEL_FLOOR | ColumnClass.OPEN_WATER);
			return cell;
		};
		for (int z = -1; z <= 0; z++) {
			int north = z & ~15;
			WaterPlan west = FluvialWaterPlanner.plan(high, lip, -16, north);
			WaterPlan east = FluvialWaterPlanner.plan(high, lip, 0, north);
			assertEquals(WaterPlan.SOURCE, west.profile(WaterPlan.column(15, z & 15))[0]);
			int i = WaterPlan.column(0, z & 15);
			assertFalse(east.hasWater(i));
			assertEquals(333, east.sealBottom(i));
			assertEquals(333, east.sealTop(i));
			var chunk = new ProtoChunk(new ChunkPos(0, z >> 4), UpgradeData.EMPTY, LevelHeightAccessor.create(0, 512), biomes, null);
			var face = new BlockPos(0, 333, z);
			chunk.setBlockState(face.below(8 + z), STONE, false);
			FluvialWaterPlacement.apply(chunk, plains, east, STONE, null);
			assertSame(STONE, chunk.getBlockState(face));
			assertTrue(chunk.getBlockState(face.above()).isAir());
			assertTrue(chunk.getBlockState(face.below()).isAir());
			WaterPlan legacy = FluvialWaterPlanner.plan(high, (x, b) -> {
				Cell original = lip.sample(x, b);
				original.fluvialClass &= ~ColumnClass.OPEN_WATER;
				return original;
			}, 0, north);
			assertFalse(legacy.hasSeal(i));
		}
		// An interior face cannot rely on the opposite chunk's roof pass to displace aquifer water.
		var interior = FluvialWaterPlanner.plan(high, (x, z) -> lip.sample(x - 8, z - 8), 0, 0);
		var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(0, 512), biomes, null);
		var face = new BlockPos(8, 333, 8);
		var slab = Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
		chunk.setBlockState(face, Blocks.WATER.defaultBlockState(), false);
		chunk.setBlockState(face.below(), Blocks.WATER.defaultBlockState(), false);
		chunk.setBlockState(face.north(), slab, false);
		assertEquals(FluvialLandform.CHANNEL, interior.landform(WaterPlan.column(8, 8)));
		assertTrue(interior.hasSeal(WaterPlan.column(8, 7)));
		FluvialWaterPlacement.apply(chunk, plains, interior, STONE, null);
		assertSame(STONE, chunk.getBlockState(face));
		assertSame(Blocks.WATER.defaultBlockState(), chunk.getBlockState(face.below()));
		assertSame(slab, chunk.getBlockState(face.north()));
	}

	@Test
	void aFreezingPoolSealsOnlyItsFinalFloorAtSeaLevel() {
		var sea = new Levels(256, 63);
		var chunk = emptyChunk(0, 0);
		var facts = new FluvialWaterPlacement.BedFacts(chunk.getPos(), fixture, sea.waterY);
		var cell = new Cell();
		var plan = FluvialWaterPlanner.plan(sea, (x, z) -> {
			cell.reset();
			if (z < 6 || z > 8) return cell;
			int top = x <= 8 ? 64 : 63;
			cell.height = (top - 1) / 256F;
			cell.fluvialWaterLevel = top / 256F;
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_POOL, 0, 0);
			if (z != 8) cell.fluvialClass |= ColumnClass.CHANNEL_FLOOR;
			facts.surface(x, z, cell);
			facts.place(x, z, cell.fluvialClass);
			return cell;
		}, 0, 0, (x, y, z) -> x == 7);
		// The source under ice feeds the edge at x=8. Its original bed was 63.
		assertEquals(62, plan.bed(WaterPlan.column(7, 7)));
		assertEquals(62, plan.bed(WaterPlan.column(7, 8)));
		assertEquals(63, plan.bed(WaterPlan.column(6, 7)));
		var floor = new BlockPos(7, 62, 7);
		var older = new BlockPos(7, 62, 8);
		var higher = new BlockPos(6, 63, 7);
		for (var pos : List.of(floor, floor.below(), older, higher)) {
			chunk.setBlockState(pos, Blocks.WATER.defaultBlockState(), false);
		}
		FluvialWaterPlacement.apply(chunk, snowy, plan, STONE, facts);
		assertSame(STONE, chunk.getBlockState(floor));
		assertTrue(chunk.getBlockState(floor.above()).is(Blocks.WATER));
		assertTrue(chunk.getBlockState(floor.above(2)).is(Blocks.ICE));
		assertTrue(chunk.getBlockState(floor.below()).is(Blocks.WATER));
		assertTrue(chunk.getBlockState(older).is(Blocks.WATER));
		assertTrue(chunk.getBlockState(higher).is(Blocks.WATER));
	}

	/** A chunk as the noise stage builds it from the tile heights: stone up to the floor, sea water below sea level, air above. */
	static ProtoChunk terrainChunk(GeneratorContext context, int chunkX, int chunkZ) {
		ProtoChunk chunk = emptyChunk(chunkX, chunkZ);
		BlockState water = Blocks.WATER.defaultBlockState();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		Cell cell = new Cell();
		for (int lz = 0; lz < 16; lz++) {
			for (int lx = 0; lx < 16; lx++) {
				int x = chunk.getPos().getMinBlockX() + lx, z = chunk.getPos().getMinBlockZ() + lz;
				context.lookup.applyCell(cell.reset(), x, z, true, false);
				int floor = levels.scale(cell.height);
				for (int y = MIN_Y; y < Math.max(floor + 1, levels.waterLevel); y++) {
					chunk.setBlockState(pos.set(x, y, z), y <= floor ? STONE : water, false);
				}
			}
		}
		return chunk;
	}

	static int kind(BlockState state) {
		if (state.isAir()) {
			return AIR;
		}
		if (state == STONE) {
			return SOLID;
		}
		if (state.is(Blocks.WATER)) {
			return WATER;
		}
		if (state.is(Blocks.ICE)) {
			return ICE;
		}
		return state.is(Blocks.GRAVEL) ? GRAVEL : OTHER;
	}

	@Test
	void placesThePlannedWaterAndNothingLeaks() {
		GeneratorContext context = context(fixture);
		int ox = fixture.originX(), oz = fixture.originZ();
		int minChunkX = Math.floorDiv(ox - 90, 16), maxChunkX = Math.floorDiv(ox + 90, 16);
		int minChunkZ = Math.floorDiv(oz - 40, 16), maxChunkZ = Math.floorDiv(oz + 80, 16);
		Map<Long, ProtoChunk> chunks = new HashMap<>();
		Map<Long, WaterPlan> plans = new HashMap<>();
		Map<Long, byte[]> before = new HashMap<>();
		int[] perturbed = new int[3];
		for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
			for (int cx = minChunkX; cx <= maxChunkX; cx++) {
				ProtoChunk chunk = terrainChunk(context, cx, cz);
				perturb(chunk, context, perturbed);
				long key = ChunkPos.asLong(cx, cz);
				chunks.put(key, chunk);
				plans.put(key, FluvialWaterPlacement.plan(context, cx << 4, cz << 4));
			}
		}
		assertTrue(perturbed[0] > 0 && perturbed[1] > 0 && perturbed[2] > 0, "the perturbations did not land");
		List<BlockPos> plantedWet = new ArrayList<>(), plantedBank = new ArrayList<>();
		for (Map.Entry<Long, ProtoChunk> entry : chunks.entrySet()) {
			plant(entry.getValue(), plans.get(entry.getKey()), plantedWet, plantedBank);
			before.put(entry.getKey(), snapshot(entry.getValue()));
		}
		assertTrue(plantedWet.size() == 2 && plantedBank.size() == 1, "nothing planted");
		for (Map.Entry<Long, ProtoChunk> entry : chunks.entrySet()) {
			FluvialWaterPlacement.place(entry.getValue(), plains, context, STONE);
		}
		for (BlockPos planted : plantedWet) {
			assertSame(Blocks.WATER, blockAt(chunks, planted.getX(), planted.getY(), planted.getZ()).getBlock(), "a solid block in a wetted column becomes water at " + planted);
		}
		for (BlockPos planted : plantedBank) {
			assertSame(Blocks.DIRT, blockAt(chunks, planted.getX(), planted.getY(), planted.getZ()).getBlock(), "a dry bank column keeps its block at " + planted);
		}

		int[] types = new int[4];
		int placedWater = 0, replaced = 0, sealed = 0, raisedBanks = 0, raisedInDip = 0, gravelBeds = 0, borderWater = 0, leaks = 0, changes = 0;
		int maxRaise = 0;
		List<String> problems = new ArrayList<>();
		Cell cell = new Cell();
		for (Map.Entry<Long, ProtoChunk> entry : chunks.entrySet()) {
			ProtoChunk chunk = entry.getValue();
			WaterPlan plan = plans.get(entry.getKey());
			assertEquals(plan, FluvialWaterPlacement.plan(context, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ()), "planning is deterministic");
			byte[] pre = before.get(entry.getKey());
			int marked = 0;
			for (ShortList list : chunk.getPostProcessing()) {
				marked += list == null ? 0 : list.size();
			}
			int placedHere = 0;
			for (int column = 0; column < WaterPlan.COLUMNS; column++) {
				int x = plan.minBlockX() + column % 16, z = plan.minBlockZ() + column / 16;
				types[plan.type(column).ordinal()]++;
				if (plan.hasWater(column) && (x == ox - 1 || x == ox)) {
					borderWater++;
				}
				context.lookup.applyCell(cell.reset(), x, z, true, false);
				int cellFloor = levels.scale(cell.height);
				int highestNewStone = Integer.MIN_VALUE;
				for (int y = MIN_Y; y < MIN_Y + HEIGHT; y++) {
					int was = pre[index(column, y)];
					BlockState state = chunk.getBlockState(new BlockPos(x, y, z));
					int now = kind(state);
					boolean inWater = plan.hasWater(column) && y > plan.bed(column) && y <= plan.waterTop(column);
					boolean inSeal = plan.hasSeal(column) && y >= plan.sealBottom(column) && y <= plan.sealTop(column);
					String where = x + "," + y + "," + z;
					if (was != now) {
						changes++;
					}
					if (inWater) {
						int level = WaterPlan.level(plan.profile(column)[y - plan.bed(column) - 1]);
						placedHere++;
						if (now == WATER && state.getValue(LiquidBlock.LEVEL) == level) {
							placedWater += was == WATER ? 0 : 1;
							replaced += was == AIR || was == WATER ? 0 : 1;
						} else {
							problems.add("planned water level " + level + " missing at " + where + " (now " + now + ")");
						}
					} else if (was == AIR && now == SOLID) {
						if (!inSeal) {
							problems.add("stone outside the seal at " + where);
						}
						sealed++;
						highestNewStone = y;
					} else if (was == SOLID && now == GRAVEL) {
						if (!plan.hasWater(column) || y != plan.bed(column)) {
							problems.add("gravel off a wetted bed at " + where);
						}
						gravelBeds++;
					} else if (was != now) {
						problems.add("unplanned change " + was + " -> " + now + " at " + where);
					}
					if (now == WATER && y >= levels.waterLevel) {
						leaks += countLeaks(chunks, plans, x, y, z, problems);
					}
				}
				if (!plan.hasWater(column) && highestNewStone > cellFloor) {
					raisedBanks++;
					maxRaise = Math.max(maxRaise, highestNewStone - cellFloor);
					if (WaterFixtureOverlay.inDip(x - ox, z - oz)) {
						raisedInDip++;
					}
				}
			}
			assertEquals(placedHere, marked, "every settled water block is marked for post-processing in chunk " + chunk.getPos());
		}
		System.out.printf("[water] %d chunks; columns still %d, edge %d, waterfall %d; water blocks %d (in place of solid blocks %d); air sealed %d; banks raised %d (in the dip %d, highest raise %d); gravel beds %d; water columns on the tile border %d; blocks changed %d%n",
			chunks.size(), types[1], types[2], types[3], placedWater, replaced, sealed, raisedBanks, raisedInDip, maxRaise, gravelBeds, borderWater, changes);
		assertTrue(problems.isEmpty(), problems.size() + " problems, first: " + problems.subList(0, Math.min(12, problems.size())));
		assertEquals(0, leaks, "leaking water blocks");
		List<String> unsettled = new ArrayList<>();
		for (ProtoChunk chunk : chunks.values()) {
			for (int column = 0; column < WaterPlan.COLUMNS; column++) {
				unsettled.addAll(FluidFixedPoint.check((x, y, z) -> blockAt(chunks, x, y, z), chunk.getPos().getMinBlockX() + column % 16, chunk.getPos().getMinBlockZ() + column / 16, MIN_Y + 1, MIN_Y + HEIGHT - 2, FluvialWaterPlanner.Freezer.NEVER));
			}
		}
		assertTrue(unsettled.isEmpty(), unsettled.size() + " blocks the game would change, first: " + unsettled.subList(0, Math.min(12, unsettled.size())));
		assertTrue(types[1] > 0 && types[2] > 0 && types[3] > 0, "the fixture misses still, edge or waterfall columns");
		assertTrue(raisedInDip > 0, "the dipping bank was not raised");
		assertTrue(gravelBeds > 0, "no wetted bed got gravel");
		assertTrue(replaced >= plantedWet.size() + 1, "the planted blocks and the stone in the trunk were not replaced, " + replaced);
		assertTrue(borderWater > 0, "no water on the tile border");
	}

	/** Water at (x, y, z) leaks where a 4-neighbour is air without being a lower water column, or the block below is air. */
	static int countLeaks(Map<Long, ProtoChunk> chunks, Map<Long, WaterPlan> plans, int x, int y, int z, List<String> problems) {
		int leaks = 0;
		BlockState below = blockAt(chunks, x, y - 1, z);
		if (below != null && below.isAir()) {
			leaks++;
			problems.add("water over air at " + x + "," + y + "," + z);
		}
		int[][] offsets = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };
		for (int[] offset : offsets) {
			int nx = x + offset[0], nz = z + offset[1];
			BlockState state = blockAt(chunks, nx, y, nz);
			if (state == null || !state.isAir()) {
				continue;
			}
			WaterPlan plan = plans.get(ChunkPos.asLong(nx >> 4, nz >> 4));
			int column = WaterPlan.column(nx & 15, nz & 15);
			if (!(plan.hasWater(column) && plan.waterTop(column) < y)) {
				leaks++;
				problems.add("water at " + x + "," + y + "," + z + " runs into air at " + nx + "," + nz);
			}
		}
		return leaks;
	}

	static BlockState blockAt(Map<Long, ProtoChunk> chunks, int x, int y, int z) {
		ProtoChunk chunk = chunks.get(ChunkPos.asLong(x >> 4, z >> 4));
		return chunk == null ? null : chunk.getBlockState(new BlockPos(x, y, z));
	}

	static int index(int column, int y) {
		return column * HEIGHT + (y - MIN_Y);
	}

	static byte[] snapshot(ProtoChunk chunk) {
		byte[] kinds = new byte[WaterPlan.COLUMNS * HEIGHT];
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			int x = chunk.getPos().getMinBlockX() + column % 16, z = chunk.getPos().getMinBlockZ() + column / 16;
			for (int y = MIN_Y; y < MIN_Y + HEIGHT; y++) {
				kinds[index(column, y)] = (byte) kind(chunk.getBlockState(pos.set(x, y, z)));
			}
		}
		return kinds;
	}

	/**
	 * What the noise stage, carvers or structure beards can do to the terrain the cells describe: a cave pocket under one channel
	 * bed, a bank column lowered three blocks below its cell height next to the trunk, and a stone block inside one channel's water.
	 */
	static void perturb(ProtoChunk chunk, GeneratorContext context, int[] done) {
		int ox = fixture.originX(), oz = fixture.originZ();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		Cell cell = new Cell();
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			int x = chunk.getPos().getMinBlockX() + column % 16, z = chunk.getPos().getMinBlockZ() + column / 16;
			int dx = x - ox, dz = z - oz;
			context.lookup.applyCell(cell.reset(), x, z, true, false);
			int floor = levels.scale(cell.height);
			if (dx == -20 && Math.round(WaterFixtureOverlay.trunkCentreZ(dx)) == dz) {
				for (int y = floor - 2; y <= floor; y++) {
					chunk.setBlockState(pos.set(x, y, z), Blocks.CAVE_AIR.defaultBlockState(), false);
				}
				done[0]++;
			}
			if (dx == 10 && Math.round(WaterFixtureOverlay.trunkCentreZ(dx) + WaterFixtureOverlay.TRUNK_HALF_WIDTH + 1.0F) == dz) {
				for (int y = floor - 2; y <= floor; y++) {
					chunk.setBlockState(pos.set(x, y, z), Blocks.AIR.defaultBlockState(), false);
				}
				done[1]++;
			}
			if (dx == 0 && Math.round(WaterFixtureOverlay.trunkCentreZ(dx)) == dz) {
				chunk.setBlockState(pos.set(x, floor + 1, z), STONE, false);
				done[2]++;
			}
		}
	}

	/**
	 * Plants stone above the bed of one wetted column at the water's edge (a 4-neighbour dry) and of one in the middle (all four
	 * wetted), and dirt on the ground of one dry column the plan seals beside the water: what an aquifer's barrier leaves.
	 */
	static void plant(ProtoChunk chunk, WaterPlan plan, List<BlockPos> wet, List<BlockPos> bank) {
		if (!wet.isEmpty()) {
			return;
		}
		int edge = -1, middle = -1, dry = -1;
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			int lx = column % 16, lz = column / 16;
			if (lx == 0 || lx == 15 || lz == 0 || lz == 15) {
				continue;
			}
			int wetNeighbours = 0;
			for (int[] o : new int[][] { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } }) {
				wetNeighbours += plan.hasWater(WaterPlan.column(lx + o[0], lz + o[1])) ? 1 : 0;
			}
			if (plan.hasWater(column) && plan.surface(column) > plan.bed(column) + 1 && plan.bed(column) + 1 >= levels.waterLevel) {
				if (wetNeighbours < 4 && edge < 0) {
					edge = column;
				} else if (wetNeighbours == 4 && middle < 0) {
					middle = column;
				}
			} else if (!plan.hasWater(column) && plan.hasSeal(column) && dry < 0) {
				dry = column;
			}
		}
		if (edge < 0 || middle < 0 || dry < 0) {
			return;
		}
		for (int column : new int[] { edge, middle }) {
			BlockPos pos = new BlockPos(plan.minBlockX() + column % 16, plan.bed(column) + 1, plan.minBlockZ() + column / 16);
			chunk.setBlockState(pos, STONE, false);
			wet.add(pos);
		}
		int x = plan.minBlockX() + dry % 16, z = plan.minBlockZ() + dry / 16;
		int top = MIN_Y + HEIGHT - 1;
		while (top > MIN_Y && chunk.getBlockState(new BlockPos(x, top, z)).isAir()) {
			top--;
		}
		BlockPos pos = new BlockPos(x, top + 1, z);
		chunk.setBlockState(pos, Blocks.DIRT.defaultBlockState(), false);
		bank.add(pos);
	}

	// The surface rules dress the top of the ground after placement, seals included; powder snow lets water through. At the end of
	// the surface step every seal position blocks motion again: powder snow becomes a snow block, other dressing the default block;
	// fluids, solid dressing and every block outside the seals stay as they are.
	@Test
	void theSealsAreSolidAgainAfterTheSurfaceRules() {
		GeneratorContext context = context(fixture);
		int ox = fixture.originX(), oz = fixture.originZ();
		int sealed = 0, powder = 0, plants = 0, outside = 0, chunksWithSeals = 0;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int cz = Math.floorDiv(oz - 40, 16); cz <= Math.floorDiv(oz + 80, 16); cz++) {
			for (int cx = Math.floorDiv(ox - 90, 16); cx <= Math.floorDiv(ox + 90, 16); cx++) {
				ProtoChunk chunk = terrainChunk(context, cx, cz);
				FluvialWaterPlacement.place(chunk, plains, context, STONE);
				WaterPlan plan = FluvialWaterPlacement.plan(context, cx << 4, cz << 4);
				List<BlockPos> powdered = new ArrayList<>(), planted = new ArrayList<>(), kept = new ArrayList<>(), beyond = new ArrayList<>();
				for (int column = 0; column < WaterPlan.COLUMNS; column++) {
					if (!plan.hasSeal(column)) {
						continue;
					}
					int x = plan.minBlockX() + column % 16, z = plan.minBlockZ() + column / 16;
					int top = plan.sealTop(column), bottom = plan.sealBottom(column);
					BlockPos first = new BlockPos(x, top, z);
					if (chunk.getBlockState(first).getFluidState().isEmpty()) {
						// Dressing as the surface rules would: the top of the seal, alternately powder snow and a non-solid plant.
						BlockState dressing = (column & 1) == 0 ? Blocks.POWDER_SNOW.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
						chunk.setBlockState(first, dressing, false);
						((column & 1) == 0 ? powdered : planted).add(first);
					}
					if (top - 1 >= bottom && chunk.getBlockState(pos.set(x, top - 1, z)).getFluidState().isEmpty()) {
						chunk.setBlockState(pos, Blocks.SAND.defaultBlockState(), false);
						kept.add(pos.immutable());
					}
					if (!plan.hasWater(column) && chunk.getBlockState(pos.set(x, top + 1, z)).isAir()) {
						chunk.setBlockState(pos, Blocks.POWDER_SNOW.defaultBlockState(), false);
						beyond.add(pos.immutable());
					}
				}
				if (powdered.isEmpty() && planted.isEmpty()) {
					continue;
				}
				chunksWithSeals++;
				int changed = FluvialWaterPlacement.closeSeals(chunk, plan, STONE);
				assertEquals(powdered.size() + planted.size(), changed, "blocks changed in chunk " + cx + "," + cz);
				for (BlockPos p : powdered) {
					assertSame(Blocks.SNOW_BLOCK, chunk.getBlockState(p).getBlock(), "powder snow on a seal at " + p);
				}
				for (BlockPos p : planted) {
					assertSame(STONE, chunk.getBlockState(p), "a non-solid dressing on a seal at " + p);
				}
				for (BlockPos p : kept) {
					assertSame(Blocks.SAND, chunk.getBlockState(p).getBlock(), "a solid dressing on a seal at " + p);
				}
				for (BlockPos p : beyond) {
					assertSame(Blocks.POWDER_SNOW, chunk.getBlockState(p).getBlock(), "powder snow above a seal at " + p);
				}
				for (int column = 0; column < WaterPlan.COLUMNS; column++) {
					if (!plan.hasSeal(column)) {
						continue;
					}
					int x = plan.minBlockX() + column % 16, z = plan.minBlockZ() + column / 16;
					for (int y = Math.max(MIN_Y, plan.sealBottom(column)); y <= Math.min(MIN_Y + HEIGHT - 1, plan.sealTop(column)); y++) {
						BlockState state = chunk.getBlockState(pos.set(x, y, z));
						assertTrue(state.blocksMotion() || !state.getFluidState().isEmpty(), "seal " + x + "," + y + "," + z + " holds " + state);
						sealed++;
					}
				}
				powder += powdered.size();
				plants += planted.size();
				outside += beyond.size();
			}
		}
		System.out.println("[water] seals closed again: " + powder + " powder snow, " + plants + " plants in " + chunksWithSeals + " chunks; " + sealed
			+ " seal blocks checked; " + outside + " powder snow above seals kept");
		assertTrue(powder > 0 && plants > 0 && outside > 0, "no seal was dressed");
	}

	// The settle sees SETTLE_RADIUS blocks around the chunk; a chunk's plan must be the same with twice that halo, or two chunks could
	// disagree about their common border.
	@Test
	void theSettleHaloIsWideEnough() {
		GeneratorContext context = context(fixture);
		int ox = fixture.originX(), oz = fixture.originZ();
		Cell scratch = new Cell();
		FluvialWaterPlanner.ColumnSampler sampler = (x, z) -> {
			context.lookup.applyCell(scratch.reset(), x, z, true, false);
			return scratch;
		};
		int chunks = 0, differing = 0;
		String first = null;
		for (int cz = Math.floorDiv(oz - 40, 16); cz <= Math.floorDiv(oz + 80, 16); cz++) {
			for (int cx = Math.floorDiv(ox - 90, 16); cx <= Math.floorDiv(ox + 90, 16); cx++) {
				WaterPlan normal = FluvialWaterPlanner.plan(levels, sampler, cx << 4, cz << 4, FluvialWaterPlanner.Freezer.NEVER, FluvialWaterPlanner.SETTLE_RADIUS);
				WaterPlan wide = FluvialWaterPlanner.plan(levels, sampler, cx << 4, cz << 4, FluvialWaterPlanner.Freezer.NEVER, 2 * FluvialWaterPlanner.SETTLE_RADIUS);
				chunks++;
				if (!normal.equals(wide)) {
					differing++;
					if (first == null) {
						first = "chunk " + cx + "," + cz + ": " + difference(normal, wide);
					}
				}
			}
		}
		System.out.println("[water] settle halo " + FluvialWaterPlanner.SETTLE_RADIUS + " against " + (2 * FluvialWaterPlanner.SETTLE_RADIUS) + ": " + differing + " of " + chunks + " chunks differ");
		assertEquals(0, differing, first);
	}

	static String difference(WaterPlan a, WaterPlan b) {
		StringBuilder text = new StringBuilder();
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			String one = java.util.Arrays.toString(a.profile(column)) + " seal " + a.sealBottom(column) + "-" + a.sealTop(column);
			String two = java.util.Arrays.toString(b.profile(column)) + " seal " + b.sealBottom(column) + "-" + b.sealTop(column);
			if (!one.equals(two)) {
				text.append(a.minBlockX() + column % 16).append(',').append(a.minBlockZ() + column / 16).append(" bed ").append(a.bed(column)).append(": ")
					.append(one).append(" | wide ").append(two).append("; ");
			}
		}
		return text.toString();
	}

	// Under its mark a far view can be refused land, interrupted and put behind the players. A wrapper may break off a plan at the question
	// for the rivers too: its own exception comes out, the mark is gone, and the next plan of the chunk is the whole one.
	@Test
	void aFarViewAsksForItsRiversUnderItsMark() {
		int minX = fixture.originX() + 32 & -16, minZ = fixture.originZ() + Math.round(WaterFixtureOverlay.trunkCentreZ(32)) & -16;
		for (boolean farView : new boolean[] { false, true }) {
			List<Boolean> marks = new ArrayList<>(), owners = new ArrayList<>();
			RuntimeException[] later = new RuntimeException[1];
			FluvialOverlay overlay = new FluvialOverlay() {
				@Override
				public boolean owns(float x, float z) {
					return fixture.owns(x, z);
				}

				@Override
				public void mark(Cell cell, float x, float z) {
					fixture.mark(cell, x, z);
				}

				@Override
				public boolean compose(Cell cell, float x, float z) {
					boolean changed = fixture.compose(cell, x, z);
					// The bed of new land. Stone that the noise has left over such a river is opened.
					if (cell.fluvialLandform == FluvialLandform.CHANNEL) cell.fluvialClass |= ColumnClass.CHANNEL_FLOOR;
					return changed;
				}

				@Override
				public boolean mayWetRiver(int minX, int minZ, int maxX, int maxZ) {
					marks.add(FluvialQueryOrigin.isFarView());
					if (later[0] != null) throw later[0];
					return true;
				}

				@Override
				public FluvialOverlay searchOwner() {
					owners.add(FluvialQueryOrigin.isFarView());
					return this;
				}
			};
			GeneratorContext context = farView ? GeneratorContext.makeBackground(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE,
				TestContexts.BATCH_COUNT, false, overlay) : context(overlay);
			if (farView) CONTEXTS.add(context);
			WaterPlan plan = FluvialWaterPlacement.plan(context, minX, minZ);
			assertFalse(marks.isEmpty(), "the plan has not asked");
			assertEquals(List.of(farView), marks.stream().distinct().toList(), "far view " + farView);
			later[0] = new IllegalStateException("later");
			assertSame(later[0], assertThrows(IllegalStateException.class, () -> FluvialWaterPlacement.plan(context, minX, minZ)));
			assertFalse(FluvialQueryOrigin.isFarView(), "the mark stays on the thread");
			later[0] = null;
			assertEquals(plan, FluvialWaterPlacement.plan(context, minX, minZ));

			// Where the opening reaches the edge of the chunk, the age of the next column is asked for as well.
			marks.clear();
			owners.clear();
			ProtoChunk chunk = emptyChunk(minX >> 4, minZ >> 4);
			BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
			for (int i = 0; i < 140 * WaterPlan.COLUMNS; i++) chunk.setBlockState(pos.set(minX + i % 16, i / 256, minZ + i / 16 % 16), STONE, false);
			chunk.setPersistedStatus(ChunkStatus.NOISE);
			var surface = net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG;
			net.minecraft.world.level.levelgen.Heightmap.primeHeightmaps(chunk, EnumSet.of(surface));
			assertTrue(FluvialWaterPlacement.place(chunk, plains, context, STONE));
			int roof = owners.size() - marks.size();
			assertTrue(roof > 0, "no age was asked for");
			assertEquals(List.of(farView), owners.stream().distinct().toList(), roof + " questions of the roof, far view " + farView);
		}
	}

	// The overlay shapes the bluff of a dry bank last, for any point that is not asked for its landform alone. It needs a page of
	// neighbours for that, most of what a single column costs, and no plan reads the height of dry ground.
	@Test
	void noDryBankIsShapedForAPlanWhereNoTileIsThere() {
		int[] shaped = new int[1], composed = new int[1];
		FluvialOverlay counting = new FluvialOverlay() {
			@Override
			public boolean owns(float x, float z) {
				return fixture.owns(x, z);
			}

			@Override
			public void mark(Cell cell, float x, float z) {
				fixture.mark(cell, x, z);
			}

			@Override
			public boolean compose(Cell cell, float x, float z) {
				boolean changed = fixture.compose(cell, x, z);
				composed[0]++;
				if (!FluvialLandform.holdsWater(cell.fluvialLandform) && !(cell instanceof Cell.LandformSample)) shaped[0]++;
				return changed;
			}
		};
		GeneratorContext single = context(counting), tiles = context(fixture);
		int ox = fixture.originX(), oz = fixture.originZ();
		for (int z = -2; z <= 2; z++) {
			for (int x = -2; x <= 2; x++) tiles.cache.provide(Math.floorDiv(ox, TILE_BLOCKS) + x, Math.floorDiv(oz, TILE_BLOCKS) + z);
		}
		int wet = 0;
		for (int x = ox - 64; x <= ox + 64; x += 16) {
			int minX = x & -16, minZ = oz + Math.round(WaterFixtureOverlay.trunkCentreZ(x - ox)) & -16;
			WaterPlan plan = FluvialWaterPlacement.plan(single, minX, minZ);
			assertEquals(FluvialWaterPlacement.plan(tiles, minX, minZ), plan, "chunk at " + minX + ", " + minZ);
			if (!plan.isEmpty()) wet++;
		}
		assertTrue(wet > 4 && composed[0] > 1000, wet + " chunks with water, " + composed[0] + " single columns");
		assertEquals(0, shaped[0], "dry columns with a bluff of their own");
	}

	// The tile border: the ring of a chunk next to it lies in the neighbouring tile; whether that tile is cached must not change the plan.
	@Test
	void tileBorderChunksPlanTheSameWithTheNeighbourTileCachedOrNot() {
		int ox = fixture.originX(), oz = fixture.originZ();
		int chunkZ = Math.floorDiv(oz + Math.round(WaterFixtureOverlay.trunkCentreZ(0)), 16);
		int westTile = Math.floorDiv(ox - 1, TILE_BLOCKS), eastTile = Math.floorDiv(ox, TILE_BLOCKS);
		int tileZ = Math.floorDiv(chunkZ << 4, TILE_BLOCKS);
		int differingRingCells = 0;
		for (int side = 0; side < 2; side++) {
			int minX = side == 0 ? ox - 16 : ox;
			int ownTile = side == 0 ? westTile : eastTile, otherTile = side == 0 ? eastTile : westTile;
			int ringX = side == 0 ? ox : ox - 1;
			GeneratorContext alone = context(fixture);
			GeneratorContext both = context(fixture);
			alone.cache.provide(ownTile, tileZ);
			both.cache.provide(ownTile, tileZ);
			both.cache.provide(otherTile, tileZ);
			WaterPlan withoutNeighbour = FluvialWaterPlacement.plan(alone, minX, chunkZ << 4);
			WaterPlan withNeighbour = FluvialWaterPlacement.plan(both, minX, chunkZ << 4);
			assertNull(alone.cache.provideIfPresent(otherTile, tileZ), "planning loaded the neighbouring tile");
			assertNotNull(both.cache.provideIfPresent(otherTile, tileZ));
			assertFalse(withNeighbour.isEmpty(), "no water at the tile border");
			assertEquals(withNeighbour, withoutNeighbour, "side " + side);
			Cell uncached = new Cell(), cached = new Cell();
			for (int z = (chunkZ << 4) - 1; z <= (chunkZ << 4) + 16; z++) {
				alone.lookup.applyCell(uncached.reset(), ringX, z, false, false);
				both.lookup.applyCell(cached.reset(), ringX, z, false, false);
				if (Float.floatToRawIntBits(uncached.height) != Float.floatToRawIntBits(cached.height)) {
					differingRingCells++;
				}
			}
			CONTEXTS.forEach(GeneratorContext::close);
			CONTEXTS.clear();
		}
		System.out.println("[water] tile border chunks: ring cells whose height differs between the cached tile and the uncached path: " + differingRingCells);
		assertTrue(differingRingCells > 0, "the two paths agree on every ring height here, so the check proves nothing");
	}

	// Gate G3(2): without an overlay the hooks (water placement, carver shield) read no cell and touch no block; with an overlay far
	// away each asks one question.
	@Test
	void theHookCostsANullCheckWithoutAnOverlayAndOneQuestionFarAway() {
		GeneratorContext off = context(null);
		CountingLookup offLookups = new CountingLookup(off);
		off.lookup = offLookups;
		CountingChunk offChunk = new CountingChunk(fixture.originX() >> 4, fixture.originZ() >> 4);
		assertFalse(FluvialWaterPlacement.place(offChunk, plains, off, STONE));
		assertEquals(0, offLookups.calls, "cell lookups without an overlay");
		assertEquals(0, offChunk.reads + offChunk.writes, "block accesses without an overlay");
		assertNull(FluvialCarverShield.forChunk(offChunk, off), "no carver shield without an overlay");
		assertEquals(0, offLookups.calls, "carver shield: cell lookups without an overlay");
		assertEquals(0, offChunk.reads + offChunk.writes, "carver shield: block and heightmap reads without an overlay");

		CountingOverlay far = new CountingOverlay(new SyntheticOverlay(SyntheticOverlay.Mode.FULL, fixture.originX() + 100_000, fixture.originZ(), levels));
		GeneratorContext distant = context(far);
		CountingLookup distantLookups = new CountingLookup(distant);
		distant.lookup = distantLookups;
		CountingChunk distantChunk = new CountingChunk(fixture.originX() >> 4, fixture.originZ() >> 4);
		assertFalse(FluvialWaterPlacement.place(distantChunk, plains, distant, STONE));
		assertEquals(1, far.intersects.get(), "one intersects call for the halo box");
		assertEquals(0, far.owns.get() + far.mark.get() + far.compose.get(), "overlay cell calls");
		assertEquals(0, distantLookups.calls, "cell lookups for a chunk the overlay does not reach");
		assertEquals(0, distantChunk.reads + distantChunk.writes, "block accesses for a chunk the overlay does not reach");
		assertNull(FluvialCarverShield.forChunk(distantChunk, distant), "no carver shield for a chunk the overlay does not reach");
		assertEquals(2, far.intersects.get(), "carver shield: one intersects call for the halo box");
		assertEquals(0, far.owns.get() + far.mark.get() + far.compose.get(), "carver shield: overlay cell calls");
		assertEquals(0, distantLookups.calls + distantChunk.reads + distantChunk.writes, "carver shield: lookups and reads far away");

		GeneratorContext near = context(fixture);
		CountingLookup nearLookups = new CountingLookup(near);
		near.lookup = nearLookups;
		FluvialWaterPlacement.place(new CountingChunk((fixture.originX() + 100) >> 4, (fixture.originZ() + 100) >> 4), plains, near, STONE);
		int halo = 16 + 2 * FluvialWaterPlanner.SETTLE_RADIUS + 2;
		assertEquals(halo * halo, nearLookups.calls, "a chunk the overlay reaches reads its settle halo once");
		nearLookups.calls = 0;
		FluvialCarverShield.forChunk(new CountingChunk((fixture.originX() + 100) >> 4, (fixture.originZ() + 100) >> 4), near);
		assertEquals(18 * 18, nearLookups.calls, "the carver shield reads the halo once too");
	}

	// The noise stage can leave dips under the read layer's floor, which REALISTIC brings near the sea, where they fill with sea water.
	// On an owned dry column whose floor stands above the sea's top block the air and water from the floor down to the first solid
	// block become the default block; a cavity under a solid roof, a wetted column and a column off the overlay's land keep theirs;
	// without an overlay nothing is read.
	@Test
	void theNoiseStagesDipsInOwnedDryLandAreFilledToTheFloor() {
		GeneratorContext context = context(fixture);
		Cell cell = new Cell();
		int[] dry = null, roofed = null, wet = null, unowned = null;
		int ox = fixture.originX(), oz = fixture.originZ();
		for (int z = oz - 120; z <= oz + 120 && (dry == null || roofed == null || wet == null || unowned == null); z++) {
			for (int x = ox - 120; x <= ox + 120; x++) {
				context.lookup.applyCell(cell.reset(), x, z, true, false);
				int floor = levels.scale(cell.height);
				boolean wetted = WaterSurfaceResolver.surfaceY(cell, levels) != WaterSurfaceResolver.NO_WATER;
				boolean owned = fixture.owns(x, z);
				if (owned && !wetted && cell.fluvialLandform != FluvialLandform.SEA && floor > levels.waterY + 4) {
					if (dry == null) {
						dry = new int[] { x, z, floor };
					} else if (roofed == null && (x >> 4) == (dry[0] >> 4) && (z >> 4) == (dry[1] >> 4) && x != dry[0]) {
						roofed = new int[] { x, z, floor };
					}
				} else if (owned && wetted && wet == null && floor > levels.waterY) {
					wet = new int[] { x, z, floor };
				} else if (!owned && unowned == null && floor > levels.waterY + 4) {
					unowned = new int[] { x, z, floor };
				}
			}
		}
		assertNotNull(dry);
		assertNotNull(roofed, "a second dry column in the same chunk");
		assertNotNull(wet);
		assertNotNull(unowned, "no high column off the overlay's land near the fixture");
		BlockState air = Blocks.AIR.defaultBlockState(), water = Blocks.WATER.defaultBlockState();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		ProtoChunk chunk = terrainChunk(context, dry[0] >> 4, dry[1] >> 4);
		// A dip three blocks deep, its bottom block holding water.
		chunk.setBlockState(pos.set(dry[0], dry[2], dry[1]), air, false);
		chunk.setBlockState(pos.set(dry[0], dry[2] - 1, dry[1]), air, false);
		chunk.setBlockState(pos.set(dry[0], dry[2] - 2, dry[1]), water, false);
		// A cavity under the column's own top block.
		chunk.setBlockState(pos.set(roofed[0], roofed[2] - 2, roofed[1]), air, false);
		chunk.setBlockState(pos.set(roofed[0], roofed[2] - 3, roofed[1]), air, false);
		int filled = FluvialWaterPlacement.fillToFloors(chunk, context, STONE);
		for (int y = dry[2] - 2; y <= dry[2]; y++) {
			assertSame(STONE, chunk.getBlockState(pos.set(dry[0], y, dry[1])), "the dip is filled at y " + y);
		}
		assertSame(air, chunk.getBlockState(pos.set(dry[0], dry[2] + 1, dry[1])), "nothing above the floor");
		assertTrue(chunk.getBlockState(pos.set(roofed[0], roofed[2] - 2, roofed[1])).isAir(), "a cavity under a solid roof stays");
		assertEquals(3, filled, "only the dip's blocks");

		ProtoChunk wetChunk = terrainChunk(context, wet[0] >> 4, wet[1] >> 4);
		wetChunk.setBlockState(pos.set(wet[0], wet[2], wet[1]), air, false);
		FluvialWaterPlacement.fillToFloors(wetChunk, context, STONE);
		assertTrue(wetChunk.getBlockState(pos.set(wet[0], wet[2], wet[1])).isAir(), "a wetted column is left to the water placement");

		ProtoChunk offChunk = terrainChunk(context, unowned[0] >> 4, unowned[1] >> 4);
		offChunk.setBlockState(pos.set(unowned[0], unowned[2], unowned[1]), air, false);
		FluvialWaterPlacement.fillToFloors(offChunk, context, STONE);
		assertTrue(offChunk.getBlockState(pos.set(unowned[0], unowned[2], unowned[1])).isAir(), "a column off the overlay's land is left alone");

		GeneratorContext off = context(null);
		CountingLookup lookups = new CountingLookup(off);
		off.lookup = lookups;
		CountingChunk counting = new CountingChunk(dry[0] >> 4, dry[1] >> 4);
		assertEquals(0, FluvialWaterPlacement.fillToFloors(counting, off, STONE));
		assertEquals(0, lookups.calls + counting.reads + counting.writes, "nothing is read without an overlay");
		System.out.println("[water] fill: dip at " + dry[0] + "," + dry[1] + " floor " + dry[2] + " filled with " + filled + " blocks");
	}

	@Test
	void dryGulliesOpenOnlyTheNativeColumnBeforeSurfaceDressing() throws Exception {
		int bed = levels.waterY + 8;
		var gullies = RillPlan.readOrdered(5, true, true,
			i -> new RillPlan.Column(4 + i, 3, bed, bed, RillPlan.Role.DRY_GULLY));
		var context = context(new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return x >= 4 && x <= 8 && z == 3; }
			@Override public void mark(Cell cell, float x, float z) {
				var column = gullies.at((int) x, (int) z);
				if (column != null) FluvialMarks.rill(cell, column, levels.scale(column.waterY()));
			}
			@Override public boolean compose(Cell cell, float x, float z) {
				cell.height = (bed + 2.5F) / levels.worldHeight;
				this.mark(cell, x, z);
				return true;
			}
		});
		var chunk = emptyChunk(0, 0);
		var pos = new BlockPos.MutableBlockPos();
		for (int x = 3; x <= 9; x++) {
			for (int y = bed; y <= bed + 2; y++) chunk.setBlockState(pos.set(x, y, 3), STONE, false);
		}
		chunk.setBlockState(pos.set(5, bed + 1, 3), Blocks.BEDROCK.defaultBlockState(), false);
		chunk.setBlockState(pos.set(6, bed + 1, 3), Blocks.WATER.defaultBlockState(), false);
		chunk.setBlockState(pos.set(7, bed + 3, 3), STONE, false);
		chunk.setBlockState(pos.set(8, bed + 1, 3), Blocks.OAK_PLANKS.defaultBlockState(), false);

		assertEquals(0, FluvialWaterPlacement.fillToFloors(chunk, context, STONE), "no dips to fill");
		assertTrue(FluvialWaterPlacement.plan(context, 0, 0).isEmpty(), "dry cuts need no water plan");
		assertSame(STONE, chunk.getBlockState(pos.set(4, bed, 3)));
		assertTrue(chunk.getBlockState(pos.set(4, bed + 1, 3)).isAir());
		assertTrue(chunk.getBlockState(pos.set(4, bed + 2, 3)).isAir());
		for (int x : new int[]{3, 5, 6, 7, 8, 9}) {
			assertSame(STONE, chunk.getBlockState(pos.set(x, bed + 2, 3)), "intact ground at x=" + x);
		}
		assertTrue(chunk.getBlockState(pos.set(5, bed + 1, 3)).is(Blocks.BEDROCK));
		assertTrue(chunk.getBlockState(pos.set(6, bed + 1, 3)).is(Blocks.WATER));
		assertSame(STONE, chunk.getBlockState(pos.set(7, bed + 3, 3)));
		assertTrue(chunk.getBlockState(pos.set(8, bed + 1, 3)).is(Blocks.OAK_PLANKS));
	}

	@Test
	void surfaceOpensTheGrooveAboveItsSettledWaterAndClosesTheNativeBed() {
		RillPlan.Column rill = new RillPlan.Column(4, 3, 70, 71);
		WaterPlan plan = planRills(RillPlan.of(List.of(rill)), 0, FluvialWaterPlanner.Freezer.NEVER);
		ProtoChunk chunk = emptyChunk(0, 0);
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int x = 3; x <= 5; x++) {
			for (int z = 2; z <= 4; z++) {
				for (int y = 68; y <= 74; y++) {
					if (x == 5 && y == 72 && z >= 3) continue;
					if (x != rill.x() || z != rill.z() || y < 69 || y > rill.bedY()) {
						chunk.setBlockState(pos.set(x, y, z), STONE, false);
					}
				}
			}
		}
		assertTrue(FluvialWaterPlacement.apply(chunk, plains, plan, STONE));
		assertSame(STONE, chunk.getBlockState(pos.set(4, 68, 3)), "the first existing solid block is preserved");
		assertSame(STONE, chunk.getBlockState(pos.set(4, 69, 3)), "the bed support closes the noise-stage dip");
		assertSame(Blocks.GRAVEL.defaultBlockState(), chunk.getBlockState(pos.set(4, 70, 3)), "the original river bed material applies");
		assertSame(Blocks.WATER.defaultBlockState(), chunk.getBlockState(pos.set(4, 71, 3)));
		assertSame(STONE, chunk.getBlockState(pos.set(5, 72, 3)), "a dry face seals through one block above the crest");
		assertTrue(chunk.getBlockState(pos.set(5, 72, 4)).isAir(), "a diagonal gap lies outside the immediate rim");
		for (int y = 72; y <= 74; y++) {
			assertTrue(chunk.getBlockState(pos.set(4, y, 3)).isAir(), "the interpolated overburden is cleared");
			assertSame(STONE, chunk.getBlockState(pos.set(5, y, 3)), "the dry bank keeps its original height");
		}
	}

	@Test
	void surfacePlacesAnAuthoredFallInEachChunkWithoutReadingItsNeighbour() {
		RillPlan rills = RillPlan.of(List.of(new RillPlan.Column(14, 3, 72, 73), new RillPlan.Column(15, 3, 72, 73),
			new RillPlan.Column(16, 3, 69, 70)));
		for (int chunkX : new int[] {1, 0}) {
			ProtoChunk chunk = emptyChunk(chunkX, 0);
			int ox = chunk.getPos().getMinBlockX();
			WaterPlan plan = planRills(rills, ox, (x, y, z) -> true);
			BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
			for (int x = ox; x < ox + 16; x++) {
				for (int z = 2; z <= 4; z++) {
					for (int y = 68; y <= 74; y++) chunk.setBlockState(pos.set(x, y, z), STONE, false);
				}
			}
			FluvialWaterPlacement.apply(chunk, snowy, plan, STONE);
			for (RillPlan.Column rill : rills.columns()) {
				if (Math.floorDiv(rill.x(), 16) != chunkX) continue;
				int column = WaterPlan.column(rill.x() - ox, rill.z());
				assertEquals(rill.bedY(), plan.bed(column));
				assertEquals(rill.waterY(), plan.surface(column));
				assertEquals(73, plan.waterTop(column));
				assertTrue(plan.keepsLiquid(column));
				for (int y = rill.bedY() + 1; y <= plan.waterTop(column); y++) {
					assertTrue(chunk.getBlockState(pos.set(rill.x(), y, rill.z())).is(Blocks.WATER), "the whole settled column stays liquid");
				}
				assertTrue(chunk.getBlockState(pos.set(rill.x(), 74, rill.z())).isAir());
				assertSame(STONE, chunk.getBlockState(pos.set(rill.x(), 74, rill.z() + 1)));
			}
		}
	}

	@Test
	void nativeMouthsAndBothTarnRolesFollowOrdinarySourceFreezing() {
		Cell scratch = new Cell();
		var creek = new RillPlan.Column(3, 3, 75, 76, RillPlan.Role.TARN_CREEK);
		var plunge = new RillPlan.Column(4, 3, 74, 76, RillPlan.Role.PLUNGE);
		var old = new RillPlan.Column(9, 3, 75, 76);
		var tagged = RillPlan.of(List.of(creek, plunge, old));
		FluvialWaterPlanner.Freezer cold = new FluvialWaterPlanner.Freezer() {
			public boolean freezes(int x, int y, int z) { return true; }
			public boolean keepsIce(int x, int y, int z, byte landform, Biome biome) { return landform != FluvialLandform.RILL; }
		};
		WaterPlan plan = FluvialWaterPlanner.plan(levels, (x, z) -> {
			scratch.reset();
			if (z == 3 && (x == 2 || x == 5)) {
				scratch.height = 75.5F / levels.worldHeight;
				scratch.fluvialLandform = x == 2 ? FluvialLandform.LAKE : FluvialLandform.CHANNEL;
				scratch.fluvialWaterLevel = 76.5F / levels.worldHeight;
			} else if (tagged.at(x, z) != null) {
				FluvialMarks.rill(scratch, tagged.at(x, z), levels.scale(76));
			}
			return scratch;
		}, 0, 0, cold);
		var chunk = new FreezeTestChunk(new ChunkPos(0, 0), snowy.getBiome(new BlockPos(3, 76, 3)));
		for (int x : new int[]{2, 3, 4, 5, 9}) {
			int bed = plan.bed(WaterPlan.column(x, 3));
			chunk.setBlockState(new BlockPos(x, bed, 3), Blocks.DIRT.defaultBlockState(), false);
		}
		FluvialWaterPlacement.apply(chunk, snowy, plan, STONE);
		for (int x = 2; x <= 5; x++) {
			int index = WaterPlan.column(x, 3);
			BlockPos top = new BlockPos(x, 76, 3);
			assertEquals(WaterPlan.ICE, plan.profile(index)[plan.profile(index).length - 1], "a cold tarn source freezes at its exposed grade");
			assertFalse(plan.keepsLiquid(index), "tarn columns and native mouths get no permanent freeze exclusion");
			assertTrue(chunk.getBlockState(top).is(Blocks.ICE));
			assertFalse(FluvialFreezeProtection.contains(chunk, top));
		}
		assertTrue(chunk.getBlockState(new BlockPos(3, 75, 3)).is(Blocks.DIRT), "a one-block frozen creek may cap its original dirt bed");
		assertTrue(chunk.getBlockState(new BlockPos(4, 75, 3)).is(Blocks.WATER), "deep pools retain water under their cap");
		assertTrue(FluvialFreezeProtection.contains(chunk, new BlockPos(9, 76, 3)), "legacy CREEK keeps its existing liquid contract");
	}

	@Test
	void aFedTwelveBlockTarnSheetHasALocalPoolBankAndARealBedAcrossChunks() {
		var rills = RillPlan.of(List.of(
			new RillPlan.Column(14, 3, 81, 82, RillPlan.Role.TARN_CREEK),
			new RillPlan.Column(15, 3, 81, 82, RillPlan.Role.TARN_CREEK),
			new RillPlan.Column(16, 3, 68, 70, RillPlan.Role.PLUNGE),
			new RillPlan.Column(17, 3, 69, 70, RillPlan.Role.TARN_CREEK)));
		WaterPlan upper = planRills(rills, 0, FluvialWaterPlanner.Freezer.NEVER);
		WaterPlan lower = planRills(rills, 16, FluvialWaterPlanner.Freezer.NEVER);
		int lip = WaterPlan.column(15, 3), pool = WaterPlan.column(0, 3);
		assertTrue(WaterPlan.level(upper.profile(lip)[0]) > 0, "the adjacent lip carries a top-fed flow");
		assertEquals(82, lower.waterTop(pool));
		assertEquals(70, lower.surface(pool));
		assertEquals(71, lower.sealTop(WaterPlan.column(0, 4)), "the plunge side seals only one block above its pool");
		assertEquals(83, upper.sealTop(WaterPlan.column(15, 4)), "the upstream side retains its crest");
		ProtoChunk chunk = emptyChunk(1, 0);
		chunk.setBlockState(new BlockPos(16, 68, 3), STONE, false);
		chunk.setBlockState(new BlockPos(16, 67, 3), STONE, false);
		chunk.setBlockState(new BlockPos(17, 69, 3), STONE, false);
		chunk.setBlockState(new BlockPos(16, 75, 2), STONE, false);
		FluvialWaterPlacement.apply(chunk, plains, lower, STONE);
		assertTrue(chunk.getBlockState(new BlockPos(16, 68, 3)).is(Blocks.GRAVEL), "pool bed rests on native solid ground");
		assertSame(STONE, chunk.getBlockState(new BlockPos(16, 67, 3)));
		assertSame(STONE, chunk.getBlockState(new BlockPos(16, 75, 2)), "leave the natural cliff face intact");
		for (int y = 69; y <= 82; y++) {
			var state = chunk.getBlockState(new BlockPos(16, y, 3));
			assertTrue(state.is(Blocks.WATER), "the water sheet must join the pool at every height");
			if (y > 70 && y < 82) assertEquals(8, state.getValue(LiquidBlock.LEVEL), "interior falling water has vanilla level eight");
			if (y > 71) assertTrue(chunk.getBlockState(new BlockPos(16, y, 4)).isAir(), "leave the airborne side open");
		}
		assertTrue(chunk.getBlockState(new BlockPos(17, 70, 3)).is(Blocks.WATER));
	}

	@Test
	void aDetachedIceCapCannotTurnAnAirGapIntoAFallingTarnSheet() {
		// Fixed upstream halo data makes a separated top directly observable by the profile reader.
		int[] beds = new int[9], tops = new int[9];
		java.util.Arrays.fill(tops, WaterSurfaceResolver.NO_WATER);
		beds[1] = 70;
		tops[1] = 74;
		byte[][] ring = new byte[9][];
		ring[1] = new byte[]{WaterPlan.SOURCE, WaterPlan.FALLING, FluvialWaterSettler.AIR, WaterPlan.ICE};
		var settled = new FluvialWaterSettler(3, 3, 0, 0, beds, tops, ring);
		assertEquals(74, settled.waterTop(1));
		assertEquals(72, settled.contiguousWaterTop(1), "the profile ends at the first dry gap below a detached cap");
	}

	@Test
	void aTarnFallWithoutAnUpperSupplyCannotManufactureItsOwnLip() {
		var rills = RillPlan.of(List.of(new RillPlan.Column(5, 3, 80, 82, RillPlan.Role.TARN_CREEK),
			new RillPlan.Column(6, 3, 68, 70, RillPlan.Role.PLUNGE)));
		WaterPlan plan = planRills(rills, 0, FluvialWaterPlanner.Freezer.NEVER);
		assertFalse(plan.hasWater(WaterPlan.column(5, 3)), "a dry tarn lip cannot invent a source above its pool");
		assertEquals(70, plan.waterTop(WaterPlan.column(6, 3)), "an unfed pool has no airborne sheet");
	}

	@Test
	void unsupportedRillRetainsItsLowestWaterBlockAndPreparedBed() {
		RillPlan rills = RillPlan.of(List.of(new RillPlan.Column(5, 3, 72, 74), new RillPlan.Column(6, 3, 69, 70)));
		WaterPlan plan = planRills(rills, 0, FluvialWaterPlanner.Freezer.NEVER);
		int high = WaterPlan.column(5, 3);
		assertTrue(plan.hasWater(high));
		assertEquals(72, plan.bed(high));
		assertEquals(74, plan.surface(high));
		assertEquals(73, plan.waterTop(high), "a repair restores the lowest block from which the step can flow");
		assertEquals(WaterPlan.SOURCE, plan.profile(high)[0]);
	}

	private static WaterPlan planRills(RillPlan rills, int ox, FluvialWaterPlanner.Freezer freezer) {
		Cell cell = new Cell();
		return FluvialWaterPlanner.plan(levels, (x, z) -> {
			cell.reset();
			RillPlan.Column rill = rills.at(x, z);
			if (rill != null) {
				FluvialMarks.rill(cell, rill, levels.scale(rill.waterY()));
			}
			return cell;
		}, ox, 0, freezer);
	}

	// Placement writes the settled blocks as given (levels, ice) whatever stands there, except bedrock; freezing itself is decided by
	// the settle (FluvialWaterSettleTest).
	@Test
	void placementWritesTheSettledBlocksWhateverStandsThere() {
		WaterPlan plan = new WaterPlan(0, 0);
		plan.setWater(WaterPlan.column(1, 1), 70, 73, FluvialLandform.CHANNEL, WaterColumnType.EDGE);
		plan.setProfile(WaterPlan.column(1, 1), new byte[] { WaterPlan.FALLING, WaterPlan.FALLING, (byte) 8 });
		plan.setWater(WaterPlan.column(2, 1), 70, 73, FluvialLandform.CHANNEL, WaterColumnType.STILL);
		plan.setProfile(WaterPlan.column(2, 1), new byte[] { WaterPlan.SOURCE, WaterPlan.SOURCE, WaterPlan.ICE });
		plan.setWater(WaterPlan.column(3, 1), 70, 73, FluvialLandform.LAKE, WaterColumnType.WATERFALL);
		plan.setProfile(WaterPlan.column(3, 1), new byte[] { WaterPlan.SOURCE, WaterPlan.FALLING, WaterPlan.FALLING, (byte) 7 });
		ProtoChunk chunk = emptyChunk(0, 0);
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				for (int y = MIN_Y; y <= 70; y++) {
					chunk.setBlockState(pos.set(x, y, z), STONE, false);
				}
			}
		}
		chunk.setBlockState(pos.set(2, 69, 1), Blocks.AIR.defaultBlockState(), false);
		chunk.setBlockState(pos.set(3, 72, 1), Blocks.DIRT.defaultBlockState(), false);
		chunk.setBlockState(pos.set(2, 72, 1), Blocks.BEDROCK.defaultBlockState(), false);
		chunk.setBlockState(pos.set(1, 71, 1), Blocks.WATER.defaultBlockState(), false);
		chunk.setBlockState(pos.set(4, 71, 1), Blocks.DIRT.defaultBlockState(), false);
		FluvialWaterPlacement.apply(chunk, plains, plan, STONE);
		assertEquals(8, chunk.getBlockState(pos.set(1, 71, 1)).getValue(LiquidBlock.LEVEL), "standing water takes the settled level");
		assertEquals(1, chunk.getBlockState(pos.set(1, 73, 1)).getValue(LiquidBlock.LEVEL), "a flowing top of amount 7 is level 1");
		assertSame(Blocks.ICE, chunk.getBlockState(pos.set(2, 73, 1)).getBlock(), "settled ice");
		assertSame(Blocks.BEDROCK, chunk.getBlockState(pos.set(2, 72, 1)).getBlock(), "bedrock is never replaced");
		assertEquals(8, chunk.getBlockState(pos.set(3, 72, 1)).getValue(LiquidBlock.LEVEL), "a block in the water's way becomes the settled water");
		assertEquals(2, chunk.getBlockState(pos.set(3, 74, 1)).getValue(LiquidBlock.LEVEL), "a fall above the planned top");
		assertSame(Blocks.DIRT, chunk.getBlockState(pos.set(4, 71, 1)).getBlock(), "a dry column keeps its blocks");
		assertSame(Blocks.GRAVEL, chunk.getBlockState(pos.set(1, 70, 1)).getBlock(), "wetted bed");
		assertSame(Blocks.STONE, chunk.getBlockState(pos.set(2, 70, 1)).getBlock(), "no gravel over air");
	}

	@Test
	void aOneBlockIceColumnGetsGravelOnItsSupportedBed() {
		BlockPos bed = new BlockPos(1, 67, 1);
		BlockPos cover = bed.above();
		int column = WaterPlan.column(bed.getX(), bed.getZ());
		WaterPlan plan = new WaterPlan(0, 0);
		plan.setWater(column, bed.getY(), cover.getY(), FluvialLandform.CHANNEL, WaterColumnType.STILL);
		plan.setProfile(column, new byte[] { WaterPlan.ICE });
		ProtoChunk chunk = emptyChunk(0, 0);
		chunk.setBlockState(bed.below(), STONE, false);
		chunk.setBlockState(bed, STONE, false);

		FluvialWaterPlacement.apply(chunk, snowy, plan, STONE);

		assertSame(Blocks.ICE, chunk.getBlockState(cover).getBlock());
		assertSame(Blocks.GRAVEL, chunk.getBlockState(bed).getBlock(), "gravel under single-block ice");
	}

	static final class CountingLookup extends WorldLookup {
		volatile long calls;

		CountingLookup(GeneratorContext context) {
			super(context);
		}

		@Override
		public boolean applyCell(Cell cell, int x, int z, boolean load, boolean applyClimate) {
			this.calls++;
			return super.applyCell(cell, x, z, load, applyClimate);
		}
	}

	static final class CountingChunk extends ProtoChunk {
		int reads, writes;

		CountingChunk(int chunkX, int chunkZ) {
			super(new ChunkPos(chunkX, chunkZ), UpgradeData.EMPTY, LevelHeightAccessor.create(MIN_Y, HEIGHT), biomes, null);
		}

		@Override
		public BlockState getBlockState(BlockPos pos) {
			this.reads++;
			return super.getBlockState(pos);
		}

		@Override
		public BlockState setBlockState(BlockPos pos, BlockState state, boolean moved) {
			this.writes++;
			return super.setBlockState(pos, state, moved);
		}

		@Override
		public int getHeight(net.minecraft.world.level.levelgen.Heightmap.Types type, int x, int z) {
			this.reads++;
			return super.getHeight(type, x, z);
		}
	}
}
