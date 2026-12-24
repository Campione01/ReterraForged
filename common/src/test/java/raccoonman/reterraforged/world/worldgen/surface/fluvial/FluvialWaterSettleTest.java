package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * The settled water on hand-made rivers over 3 x 3 chunks, each chunk planned and placed on its own: the placed blocks are a fixed
 * point of the game's fluid rules ({@link FluidFixedPoint}), steep reaches stay liquid, falls are built to the lip, the
 * infinite-source rule is applied where it converts, and the game's freezing only takes exposed sources.
 */
class FluvialWaterSettleTest {
	static final Levels LEVELS = new Levels(256, 63);
	static MappedRegistry<Biome> biomes;
	static BlockState stone;
	static final FluvialWaterPlanner.Freezer COLD = (x, y, z) -> true;

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		stone = Blocks.STONE.defaultBlockState();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
	}

	/** Per absolute block column: the planned top water block (NO_WATER for dry ground) and the bed or ground. */
	interface Layout {
		int surface(int x, int z);

		int floor(int x, int z);
	}

	static final class World {
		final Map<Long, ProtoChunk> chunks = new HashMap<>();
		final Map<Long, WaterPlan> plans = new HashMap<>();

		BlockState at(int x, int y, int z) {
			ProtoChunk chunk = this.chunks.get(ChunkPos.asLong(x >> 4, z >> 4));
			return chunk == null || y < 0 || y > 255 ? null : chunk.getBlockState(new BlockPos(x, y, z));
		}

		WaterPlan plan(int x, int z) {
			return this.plans.get(ChunkPos.asLong(x >> 4, z >> 4));
		}
	}

	/** Plans one chunk of the fixture from the layout's cells. */
	interface ChunkPlanner {
		WaterPlan plan(FluvialWaterPlanner.ColumnSampler sampler, int minBlockX, int minBlockZ);
	}

	static World build(Layout layout, FluvialWaterPlanner.Freezer freezer) {
		return buildWith(layout, (sampler, minX, minZ) -> FluvialWaterPlanner.plan(LEVELS, sampler, minX, minZ, freezer));
	}

	static World buildWith(Layout layout, ChunkPlanner planner) {
		World world = new World();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int cz = 0; cz < 3; cz++) {
			for (int cx = 0; cx < 3; cx++) {
				ProtoChunk chunk = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, LevelHeightAccessor.create(0, 256), biomes, null);
				for (int z = cz * 16; z < cz * 16 + 16; z++) {
					for (int x = cx * 16; x < cx * 16 + 16; x++) {
						for (int y = 0; y <= layout.floor(x, z); y++) {
							chunk.setBlockState(pos.set(x, y, z), stone, false);
						}
					}
				}
				world.chunks.put(ChunkPos.asLong(cx, cz), chunk);
			}
		}
		Cell cell = new Cell();
		for (ProtoChunk chunk : world.chunks.values()) {
			int minX = chunk.getPos().getMinBlockX(), minZ = chunk.getPos().getMinBlockZ();
			WaterPlan plan = planner.plan((x, z) -> {
				cell.reset();
				cell.height = height(layout.floor(x, z));
				int surface = layout.surface(x, z);
				if (surface != WaterSurfaceResolver.NO_WATER) {
					cell.fluvialLandform = FluvialLandform.CHANNEL;
					cell.fluvialWaterLevel = height(surface);
				}
				return cell;
			}, minX, minZ);
			world.plans.put(ChunkPos.asLong(chunk.getPos().x, chunk.getPos().z), plan);
			FluvialWaterPlacement.apply(chunk, null, plan, stone);
		}
		return world;
	}

	static float height(int y) {
		return (y + 0.5F) / LEVELS.worldHeight;
	}

	/** Build the same supply for the dense game settler and the non-freezing Q4 settler. */
	private static final class TrialGrid {
		final int width, height;
		final int[] bed, top;
		final byte[][] ring;
		final FluvialWaterSettler.WarmRing supply;
		int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;

		TrialGrid(int width, int height) {
			this.width = width;
			this.height = height;
			this.bed = new int[width * height];
			this.top = new int[width * height];
			Arrays.fill(this.top, WaterSurfaceResolver.NO_WATER);
			this.ring = new byte[width * height][];
			this.supply = new FluvialWaterSettler.WarmRing(width * height);
		}

		int column(int x, int z, int floor, int surface) {
			int i = x + this.width * z;
			this.bed[i] = floor;
			this.top[i] = surface;
			this.low = Math.min(this.low, floor);
			this.high = Math.max(this.high, surface);
			return i;
		}

		void feed(int i, int sourceTop, int high, byte tip) {
			this.supply.put(i, sourceTop, high, tip);
			this.high = Math.max(this.high, high);
			byte[] row = this.ring[i] = new byte[high - this.bed[i]];
			Arrays.fill(row, FluvialWaterSettler.FALLING);
			Arrays.fill(row, 0, sourceTop - this.bed[i], FluvialWaterSettler.SOURCE);
			row[row.length - 1] = tip;
		}

		FluvialWaterSettler compare() {
			var dense = new FluvialWaterSettler(this.width, this.height, -27, 13, this.bed, this.top, this.ring);
			var trial = FluvialWaterSettler.trial(this.width, this.height, -27, 13, this.bed, this.top, this.supply);
			assertEquals(FluvialWaterSettler.aprioriTrialBytes(this.top.length), trial.actualTrialBytes());
			assertEquals(FluvialWaterSettler.WarmRing.bytes(this.top.length), this.supply.bytes());
			this.sameColumns(dense, trial);
			dense.settle(FluvialWaterPlanner.Freezer.NEVER::freezes);
			trial.settle(FluvialWaterPlanner.Freezer.NEVER::freezes);
			this.sameColumns(dense, trial);
			return trial;
		}

		private void sameColumns(FluvialWaterSettler dense, FluvialWaterSettler trial) {
			for (int i = 0; i < this.top.length; i++) {
				assertEquals(dense.wet(i), trial.wet(i));
				int end = dense.waterTop(i);
				assertEquals(end, trial.waterTop(i));
				assertEquals(dense.contiguousWaterTop(i), trial.contiguousWaterTop(i));
				int source = this.bed[i];
				while (source < end && dense.get(i, source + 1) == FluvialWaterSettler.SOURCE) source++;
				assertEquals(source, trial.sourceTop(i));
				assertEquals(end == Integer.MIN_VALUE ? FluvialWaterSettler.AIR : dense.get(i, end), trial.tip(i));
				for (int y = this.low - 1; y <= this.high + 2; y++) {
					byte expected = dense.get(i, y), actual = trial.get(i, y);
					if (expected != actual) assertEquals(expected, actual, "column " + i + " at " + y);
				}
			}
		}
	}

	@Test
	void warmTrialMatchesDeepWaterFallsAndDrainedSteps() {
		var deep = new TrialGrid(5, 3);
		int pool = deep.column(2, 1, -3071, 6200);
		var placed = deep.compare();
		assertEquals(6200, placed.sourceTop(pool));

		var falls = new TrialGrid(6, 3);
		falls.feed(falls.column(0, 1, -5, 14), 14, 14, FluvialWaterSettler.SOURCE);
		falls.column(1, 1, -1, 14);
		int drop = falls.column(2, 1, -4, 6);
		falls.column(3, 1, -5, 6);
		falls.column(4, 1, 4, 6);
		falls.feed(falls.column(5, 1, 4, 6), 4, 8, (byte) 7);
		var settled = falls.compare();
		assertEquals(14, settled.waterTop(drop));
		assertEquals(FluvialWaterSettler.FALLING, settled.get(drop, 11));

		var steps = new TrialGrid(5, 3);
		int dry = steps.column(1, 1, 6, 7);
		steps.column(2, 1, 5, 6);
		steps.column(3, 1, 4, 5);
		var drained = steps.compare();
		assertEquals(Integer.MIN_VALUE, drained.waterTop(dry));
		assertEquals(FluvialWaterSettler.AIR, drained.tip(dry));
		assertEquals(placed.actualTrialBytes(), drained.actualTrialBytes());
	}

	@Test
	void warmTrialMatchesSidewaysSpreadAndAnUnfedOuterFall() {
		var spread = new TrialGrid(4, 4);
		spread.feed(spread.column(0, 1, 0, 4), 4, 4, FluvialWaterSettler.SOURCE);
		spread.feed(spread.column(1, 0, 0, 4), 4, 4, FluvialWaterSettler.SOURCE);
		int corner = spread.column(1, 1, 1, 3);
		int next = spread.column(2, 1, 2, 3);
		var filled = spread.compare();
		assertEquals(4, filled.sourceTop(corner));
		assertEquals(4, filled.waterTop(next));
		assertEquals(3, filled.sourceTop(next));

		var unfed = new TrialGrid(6, 3);
		unfed.column(0, 1, 1, 12);
		unfed.column(1, 1, 1, 3);
		unfed.column(2, 1, 1, 3);
		unfed.column(3, 1, 1, 3);
		unfed.compare();
	}

	/** The fixed-point violations in the middle chunk, water running into it from its neighbours included. */
	static List<String> violations(World world, FluvialWaterPlanner.Freezer freezer) {
		Set<String> problems = new LinkedHashSet<>();
		for (int z = 16; z < 32; z++) {
			for (int x = 16; x < 32; x++) {
				problems.addAll(FluidFixedPoint.check(world::at, x, z, 1, 254, freezer));
			}
		}
		return new ArrayList<>(problems);
	}

	static String column(World world, int x, int z, int y0, int y1) {
		StringBuilder text = new StringBuilder();
		for (int y = y0; y <= y1; y++) {
			BlockState state = world.at(x, y, z);
			text.append(state.isAir() ? '.' : state.is(Blocks.ICE) ? 'I' : FluidFixedPoint.water(state) ? (char) ('0' + Math.min(9, FluidFixedPoint.level(state))) : '#');
		}
		return text.toString();
	}

	// Water flows towards +x down a cold channel z in [20, 27]: a pool at 80 (x < 19), one-block steps 80, 79, ... 73 (x = 19..26),
	// a pool at 73 beyond. The banks stand at 90.
	static final Layout STEEP = new Layout() {
		public int surface(int x, int z) {
			return z < 20 || z > 27 ? WaterSurfaceResolver.NO_WATER : x < 19 ? 80 : x <= 26 ? 80 - (x - 19) : 73;
		}

		public int floor(int x, int z) {
			return this.surface(x, z) == WaterSurfaceResolver.NO_WATER ? 90 : this.surface(x, z) - 3;
		}
	};

	@Test
	void aColdSteepReachStaysLiquidAndOnlyStillWaterFreezes() {
		World world = build(STEEP, COLD);
		List<String> problems = violations(world, COLD);
		assertTrue(problems.isEmpty(), problems.size() + " violations, first: " + problems.subList(0, Math.min(8, problems.size())));
		int iced = 0, flowingTops = 0;
		for (int x = 16; x < 32; x++) {
			for (int z = 20; z <= 27; z++) {
				WaterPlan plan = world.plan(x, z);
				byte[] blocks = plan.profile(WaterPlan.column(x & 15, z & 15));
				byte top = blocks[blocks.length - 1];
				boolean flowing = false;
				for (byte b : blocks) {
					flowing |= b != WaterPlan.SOURCE && b != WaterPlan.ICE;
				}
				if (top == WaterPlan.ICE) {
					iced++;
					assertTrue(!flowing, "ice on a column with flowing water at " + x + "," + z + ": " + column(world, x, z, 68, 82));
				} else {
					flowingTops++;
				}
			}
		}
		// x = 19 is the first flowing column below the iced pool: the pool's frozen top no longer feeds its top block, which drains.
		WaterPlan first = world.plan(19, 23);
		assertEquals(79, first.waterTop(WaterPlan.column(19 & 15, 23 & 15)), "the first flowing column's top: " + column(world, 19, 23, 74, 82));
		assertTrue(world.at(18, 80, 23).is(Blocks.ICE), "the still pool freezes at its top");
		assertTrue(iced > 0 && flowingTops > 0, "iced " + iced + ", liquid " + flowingTops + "; x=17..20 at z=23: " + column(world, 17, 23, 74, 82) + " " + column(world, 18, 23, 74, 82) + " " + column(world, 19, 23, 74, 82) + " " + column(world, 20, 23, 74, 82));
		System.out.println("[settle] cold steep reach: " + iced + " iced still columns, " + flowingTops + " liquid columns; x=18..27 at z=23:");
		for (int x = 18; x <= 27; x++) {
			System.out.println("[settle]   x=" + x + " y68..82 " + column(world, x, 23, 68, 82));
		}
	}

	// The cold steep reach with water one block deep: under the frozen pool the first step would be fed only by water the game
	// freezes and drain, and every step below it with it. That step is planned one block deeper, so the pool's source under the ice
	// feeds it, and the reach stays liquid.
	static final Layout SHALLOW = new Layout() {
		public int surface(int x, int z) {
			return STEEP.surface(x, z);
		}

		public int floor(int x, int z) {
			return this.surface(x, z) == WaterSurfaceResolver.NO_WATER ? 90 : x > 18 && x < 26 ? this.surface(x, z) - 1 : this.surface(x, z) - 3;
		}
	};

	@Test
	void aShallowColdReachStaysLiquidBecauseItsFirstStepIsDeepened() {
		World world = build(SHALLOW, COLD);
		List<String> problems = violations(world, COLD);
		assertTrue(problems.isEmpty(), problems.size() + " violations, first: " + problems.subList(0, Math.min(8, problems.size())));
		int liquid = 0, deepened = 0;
		for (int x = 19; x <= 25; x++) {
			for (int z = 20; z <= 27; z++) {
				WaterPlan plan = world.plan(x, z);
				int column = WaterPlan.column(x & 15, z & 15);
				assertTrue(plan.hasWater(column), "a step keeps water at " + x + "," + z + ": " + column(world, x, z, 68, 82));
				liquid++;
				deepened += plan.bed(column) < SHALLOW.floor(x, z) ? 1 : 0;
				for (byte b : plan.profile(column)) {
					assertTrue(b != WaterPlan.ICE, "no ice on a step at " + x + "," + z);
				}
			}
		}
		assertEquals(8, deepened, "only the first step below the frozen pool is deepened (one row of 8 across the channel)");
		System.out.println("[settle] cold shallow reach: " + liquid + " liquid step columns, " + deepened + " deepened; x=18..27 at z=23:");
		for (int x = 18; x <= 27; x++) {
			System.out.println("[settle]   x=" + x + " y68..82 " + column(world, x, 23, 68, 82));
		}
	}

	// A deep upper pool (water 71..90 on bed 70) for x < 24 above a lower pool (77..80 on bed 76): a ten-block fall at x = 23|24 whose
	// lip does not spill on its own (its water reaches below the lower pool's top), z in [20, 27].
	static final Layout FALL = new Layout() {
		public int surface(int x, int z) {
			return z < 20 || z > 27 ? WaterSurfaceResolver.NO_WATER : x < 24 ? 90 : 80;
		}

		public int floor(int x, int z) {
			return this.surface(x, z) == WaterSurfaceResolver.NO_WATER ? 95 : x < 24 ? 70 : 76;
		}
	};

	@Test
	void aFallIsBuiltToTheLipAndIsAFixedPointWarmOrCold() {
		for (FluvialWaterPlanner.Freezer freezer : new FluvialWaterPlanner.Freezer[] { FluvialWaterPlanner.Freezer.NEVER, COLD }) {
			World world = build(FALL, freezer);
			List<String> problems = violations(world, freezer);
			assertTrue(problems.isEmpty(), problems.size() + " violations, first: " + problems.subList(0, Math.min(8, problems.size())));
			int lip = world.plan(23, 23).waterTop(WaterPlan.column(23 & 15, 23 & 15));
			for (int z = 21; z <= 26; z++) {
				WaterPlan plan = world.plan(24, z);
				int column = WaterPlan.column(24 & 15, z & 15);
				byte[] blocks = plan.profile(column);
				assertEquals(lip, plan.waterTop(column), "the fall reaches the lip's water at z=" + z + ": " + column(world, 24, z, 75, 92));
				for (int y = 81; y < lip; y++) {
					assertEquals(8, FluidFixedPoint.level(world.at(24, y, z)), "falling water at y=" + y);
				}
				assertTrue(blocks[blocks.length - 1] != WaterPlan.ICE, "a fall column is never iced");
			}
			System.out.println("[settle] fall (" + (freezer == COLD ? "cold" : "warm") + "): lip water top " + lip + "; x=22..25 at z=23 y75..92: "
				+ column(world, 22, 23, 75, 92) + " " + column(world, 23, 23, 75, 92) + " " + column(world, 24, 23, 75, 92) + " " + column(world, 25, 23, 75, 92));
		}
	}

	// A lower pool at 80 (x, z in [20, 27]) under water at 81 on its north and west sides: the corner column (20, 20) has two higher
	// neighbours, and the game's infinite-source rule turns the water spilling over its corner into sources.
	static final Layout CORNER = new Layout() {
		public int surface(int x, int z) {
			boolean inside = x >= 12 && x <= 27 && z >= 12 && z <= 27;
			return !inside ? WaterSurfaceResolver.NO_WATER : x >= 20 && z >= 20 ? 80 : 81;
		}

		public int floor(int x, int z) {
			return this.surface(x, z) == WaterSurfaceResolver.NO_WATER ? 95 : this.surface(x, z) - 3;
		}
	};

	// A channel (x in [-8, 90], z in [20, 40]) with water at 81 north of z = 24 and at 80 south of it, except a staircase of 81 at the
	// east end: rows z = 24..27 hold 81 from x = 52, 56, 60, 64. The stair's corners turn the spill into sources, and rows 24..26 then
	// fill westwards along the row above, through the middle chunk (x 16..31) to the channel's end. The stair lies 20 blocks beyond
	// the middle chunk's halo: only a chunk that takes in the whole step line plans the flood its eastern neighbour plans.
	static final Layout STAIR = new Layout() {
		public int surface(int x, int z) {
			if (x < -8 || x > 90 || z < 20 || z > 40) {
				return WaterSurfaceResolver.NO_WATER;
			}
			return z < 24 || z <= 27 && x >= 52 + 4 * (z - 24) ? 81 : 80;
		}

		public int floor(int x, int z) {
			return this.surface(x, z) == WaterSurfaceResolver.NO_WATER ? 95 : 76;
		}
	};

	@Test
	void aFloodFromAStepLineBeyondTheHaloIsPlannedByEveryChunkItReaches() {
		World world = build(STAIR, FluvialWaterPlanner.Freezer.NEVER);
		List<String> problems = violations(world, FluvialWaterPlanner.Freezer.NEVER);
		assertTrue(problems.isEmpty(), problems.size() + " blocks the game would change, first: " + problems.subList(0, Math.min(8, problems.size())));
		for (int z = 24; z <= 26; z++) {
			for (int x = 16; x < 48; x++) {
				assertEquals(0, FluidFixedPoint.level(world.at(x, 81, z)), "the flood holds a source at " + x + ",81," + z + ": " + column(world, x, z, 76, 83));
			}
		}
		// The last stair row has no source at its east end, so its lips stay flowing and the row below the flood only holds the spill.
		assertEquals(1, FluidFixedPoint.level(world.at(20, 81, 27)), "the row below the flood holds the spill: " + column(world, 20, 27, 76, 83));
		System.out.println("[settle] stair beyond the halo: rows z=24..26 flooded at 81 in the middle and east chunks; x=20 z=23..28 y77..82: " + column(world, 20, 23, 77, 82)
			+ " " + column(world, 20, 24, 77, 82) + " " + column(world, 20, 26, 77, 82) + " " + column(world, 20, 27, 77, 82) + " " + column(world, 20, 28, 77, 82));
	}

	// A cascade (z in [20, 27]) climbing one block per block from 72 at x = -8 to 139 at x = 59, under a still pool at 140 for x in
	// [60, 90]: every column of the cascade steps down, so its only supply is the pool, 13 blocks beyond the middle chunk's halo and
	// inside the east chunk's. The banks stand at 200.
	static final Layout CASCADE = new Layout() {
		public int surface(int x, int z) {
			if (x < -8 || x > 90 || z < 20 || z > 27) {
				return WaterSurfaceResolver.NO_WATER;
			}
			return x >= 60 ? 140 : 80 + x;
		}

		public int floor(int x, int z) {
			return this.surface(x, z) == WaterSurfaceResolver.NO_WATER ? 200 : this.surface(x, z) - 3;
		}
	};

	@Test
	void aCascadeFedFromBeyondTheHaloKeepsItsWaterInEveryChunk() {
		World world = build(CASCADE, FluvialWaterPlanner.Freezer.NEVER);
		List<String> problems = violations(world, FluvialWaterPlanner.Freezer.NEVER);
		assertTrue(problems.isEmpty(), problems.size() + " blocks the game would change, first: " + problems.subList(0, Math.min(8, problems.size())));
		for (int z = 20; z <= 27; z++) {
			for (int x = 16; x < 32; x++) {
				WaterPlan plan = world.plan(x, z);
				int column = WaterPlan.column(x & 15, z & 15);
				assertTrue(plan.hasWater(column) && plan.waterTop(column) >= CASCADE.surface(x, z), "the cascade holds water at " + x + "," + z + ": "
					+ column(world, x, z, CASCADE.floor(x, z), CASCADE.surface(x, z) + 2));
			}
		}
		System.out.println("[settle] cascade fed from beyond the halo: x=20..23 at z=23: " + column(world, 20, 23, 97, 104) + " " + column(world, 21, 23, 98, 105)
			+ " " + column(world, 22, 23, 99, 106) + " " + column(world, 23, 23, 100, 107));
	}

	// A cold cascade (z in [20, 27]) climbing one block per block from 72 at x = -8 to 179 at x = 99, under a still pool at 180 for x
	// in [100, 130], as deep as given (one block: the game would freeze it solid). At every x = 2 (mod 10) the middle of the channel
	// (z in [22, 25]) is a still spot one block deep and one below the step above it, so the game freezes it solid unless the fall
	// from above runs onto it. The pool lies beyond the cascade reach of the middle chunk and within the east chunk's, and nothing
	// between them is still all across the channel.
	static Layout coldCascade(int poolDepth) {
		return new Layout() {
			public int surface(int x, int z) {
				if (x < -8 || x > 130 || z < 20 || z > 27) {
					return WaterSurfaceResolver.NO_WATER;
				}
				return x >= 100 ? 180 : spot(x, z) ? 79 + x : 80 + x;
			}

			public int floor(int x, int z) {
				int surface = this.surface(x, z);
				return surface == WaterSurfaceResolver.NO_WATER ? 230 : x >= 100 ? surface - poolDepth : spot(x, z) ? surface - 1 : surface - 3;
			}

			boolean spot(int x, int z) {
				return x < 100 && Math.floorMod(x, 10) == 2 && z >= 22 && z <= 25;
			}
		};
	}

	/** The fixed-point violations of every chunk of the fixture, water running across their borders included. */
	static List<String> violationsEverywhere(World world, FluvialWaterPlanner.Freezer freezer) {
		Set<String> problems = new LinkedHashSet<>();
		for (int z = 0; z < 48; z++) {
			for (int x = 0; x < 48; x++) {
				problems.addAll(FluidFixedPoint.check(world::at, x, z, 1, 254, freezer));
			}
		}
		return new ArrayList<>(problems);
	}

	// Whether a reach is wet must not depend on which chunk plans it: the channel brings its water into every chunk's settle, and still
	// water one block deep that feeds a step stays liquid under its ice, so warm and with everything freezing, under a deep pool and
	// under one the game would freeze solid, the chunks agree at their borders and the cascade keeps its water in the middle chunk,
	// whose settle never sees the pool.
	@Test
	void aColdCascadeIsPlannedAlikeByEveryChunkWhereverItsSupplyLies() {
		for (int depth : new int[] { 4, 1 }) {
			Layout layout = coldCascade(depth);
			for (FluvialWaterPlanner.Freezer freezer : new FluvialWaterPlanner.Freezer[] { FluvialWaterPlanner.Freezer.NEVER, COLD }) {
				String climate = (freezer == COLD ? "all freezing" : "warm") + ", pool " + depth + " deep";
				World world = build(layout, freezer);
				List<String> problems = violationsEverywhere(world, freezer);
				assertTrue(problems.isEmpty(), climate + ": " + problems.size() + " blocks the game would change, first: " + problems.subList(0, Math.min(8, problems.size())));
				int iced = 0;
				for (int z = 20; z <= 27; z++) {
					for (int x = 16; x < 32; x++) {
						WaterPlan plan = world.plan(x, z);
						int column = WaterPlan.column(x & 15, z & 15);
						assertTrue(plan.hasWater(column), climate + ": the cascade holds water at " + x + "," + z + ": " + column(world, x, z, layout.floor(x, z) - 1, layout.surface(x, z) + 3));
						byte[] blocks = plan.profile(column);
						for (int k = 0; k < blocks.length; k++) {
							iced += blocks[k] == WaterPlan.ICE ? 1 : 0;
							assertTrue(blocks[k] != WaterPlan.ICE || k == blocks.length - 1 && k > 0, climate + ": ice only on top of liquid water at " + x + "," + z);
						}
					}
				}
				System.out.println("[settle] cold cascade (" + climate + "): chunks agree; iced tops in the middle chunk " + iced + "; x=20..23 at z=23: "
					+ column(world, 20, 23, 96, 106) + " " + column(world, 21, 23, 97, 107) + " " + column(world, 22, 23, 97, 107) + " " + column(world, 23, 23, 99, 109));
			}
		}
	}

	// The check of the middle chunk alone must see water its neighbour runs into it: the cascade with the middle chunk planned as if
	// the channel ended at the east chunk's far edge (nothing feeds it, its beds drain) beside the east chunk's water.
	@Test
	void theStitchedCheckSeesWaterRunningIntoADryBedAcrossAChunkBorder() {
		Cell bank = new Cell();
		World world = buildWith(CASCADE, (sampler, minX, minZ) -> FluvialWaterPlanner.plan(LEVELS, minX != 16 || minZ != 16 ? sampler : (x, z) -> {
			if (x < 48) {
				return sampler.sample(x, z);
			}
			bank.reset();
			bank.height = height(200);
			return bank;
		}, minX, minZ, FluvialWaterPlanner.Freezer.NEVER));
		for (int z = 20; z <= 27; z++) {
			assertTrue(!world.plan(31, z).hasWater(WaterPlan.column(15, z & 15)) && world.plan(32, z).hasWater(WaterPlan.column(0, z & 15)),
				"the middle chunk's bed is dry beside the east chunk's water at z=" + z);
		}
		List<String> problems = violations(world, FluvialWaterPlanner.Freezer.NEVER);
		long across = problems.stream().filter(p -> p.startsWith("spreads sideways from 32,") && p.contains(" into open space at 31,")).count();
		System.out.println("[settle] middle chunk drained beside the east chunk's water: " + problems.size() + " problems, " + across + " across the border, first: "
			+ problems.subList(0, Math.min(3, problems.size())));
		assertTrue(across > 0, "water running across the chunk border into the drained bed is not reported: " + problems);
	}

	@Test
	void theInfiniteSourceRuleIsAppliedWhereItConverts() {
		World world = build(CORNER, FluvialWaterPlanner.Freezer.NEVER);
		List<String> problems = violations(world, FluvialWaterPlanner.Freezer.NEVER);
		assertTrue(problems.isEmpty(), problems.size() + " violations, first: " + problems.subList(0, Math.min(8, problems.size())));
		int raised = 0;
		for (int z = 20; z <= 27; z++) {
			for (int x = 20; x <= 27; x++) {
				WaterPlan plan = world.plan(x, z);
				if (plan.waterTop(WaterPlan.column(x & 15, z & 15)) > 80) {
					raised++;
				}
			}
		}
		assertEquals(0, FluidFixedPoint.level(world.at(20, 81, 20)), "the corner column holds a source at 81: " + column(world, 20, 20, 76, 83));
		System.out.println("[settle] concave corner: " + raised + " of 64 lower columns hold water at 81 (the game's infinite-source rule)");
	}
}
