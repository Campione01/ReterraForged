package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.management.ManagementFactory;
import java.util.HashSet;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;

/** The water planner on hand-made halos: still water, an edge, a waterfall, bank sealing, the ring and the water rule. */
class FluvialWaterPlannerTest {
	static final Levels LEVELS = new Levels(256, 63);
	static final int MIN_X = 32, MIN_Z = -48;

	/** A halo given per local column (-1..16): bed and surface blocks, NO_WATER for a dry column with that floor. */
	interface Layout {
		int floor(int x, int z);

		int surface(int x, int z);

		default byte landform(int x, int z) {
			return FluvialLandform.CHANNEL;
		}
	}

	static WaterPlan plan(Layout layout) {
		Cell cell = new Cell();
		int[] calls = new int[1];
		Set<Long> read = new HashSet<>();
		WaterPlan plan = FluvialWaterPlanner.plan(LEVELS, (blockX, blockZ) -> {
			calls[0]++;
			read.add(((long) blockX << 32) | (blockZ & 0xffffffffL));
			int x = blockX - MIN_X, z = blockZ - MIN_Z;
			cell.reset();
			cell.height = height(layout.floor(x, z));
			int surface = layout.surface(x, z);
			if (surface != WaterSurfaceResolver.NO_WATER) {
				cell.fluvialLandform = layout.landform(x, z);
				cell.fluvialWaterLevel = height(surface);
			}
			return cell;
		}, MIN_X, MIN_Z);
		// Every column of the halo once; beyond it only the columns of step lines traced for floods, each once too.
		int halo = 16 + 2 * FluvialWaterPlanner.SETTLE_RADIUS + 2;
		for (int z = 0; z < halo; z++) {
			for (int x = 0; x < halo; x++) {
				assertTrue(read.contains(((long) (MIN_X - FluvialWaterPlanner.SETTLE_RADIUS - 1 + x) << 32) | ((MIN_Z - FluvialWaterPlanner.SETTLE_RADIUS - 1 + z) & 0xffffffffL)), "halo samples");
			}
		}
		assertEquals(read.size(), calls[0], "each column is sampled once");
		return plan;
	}

	@Test
	void lakeSourcesOnTheChunkEdgeKeepTheirGravelWetInFrost() {
		Cell cell = new Cell();
		for (boolean shared : new boolean[]{false, true}) {
			FluvialWaterPlanner.ColumnSampler outlet = (x, z) -> {
				cell.reset();
				if (z < 2 || z >= 14) return cell;
				boolean lake = x < 15 || x == 15 && (!shared || z < 8);
				cell.fluvialLandform = lake ? FluvialLandform.LAKE : FluvialLandform.CHANNEL;
				cell.fluvialFlags = Cell.RIVER_SURFACE;
				cell.fluvialWaterLevel = height(x < 21 ? 100 : 99);
				cell.height = height(x < 21 ? 99 : 98);
				if (!lake && x < 21) {
					cell.fluvialClass = (short) (ColumnClass.OPEN_WATER | (x > 15 ? ColumnClass.RUN : 0));
				}
				return cell;
			};
			FluvialWaterPlanner.Freezer frost = (x, y, z) -> true;
			var rim = FluvialWaterPlanner.plan(LEVELS, outlet, 0, 0, frost);
			var cold = FluvialWaterPlanner.plan(LEVELS, outlet, 16, 0, frost);
			var warm = FluvialWaterPlanner.plan(LEVELS, outlet, 16, 0);
			for (int z = 2; z < 14; z++) {
				int source = 15 + 16 * z;
				assertTrue(rim.keepsLiquid(source), "feeder at z=" + z);
				assertEquals(WaterPlan.SOURCE, rim.profile(source)[0]);
				assertEquals(WaterPlan.ICE, rim.profile(source - 1)[0]);
				for (int dx = 0; dx < 5; dx++) {
					int i = dx + 16 * z;
					assertEquals(100, cold.waterTop(i));
					assertEquals(warm.profile(i)[0], cold.profile(i)[0]);
				}
			}
		}
	}

	@Test
	void sparseStepDoesNotAllocateTheTrialCascadeSquare() {
		var cell = new Cell();
		FluvialWaterPlanner.ColumnSampler pair = (x, z) -> {
			cell.reset();
			if (z == MIN_Z && (x == MIN_X || x == MIN_X + 1)) {
				cell.height = height(78);
				cell.fluvialLandform = FluvialLandform.LAKE;
				cell.fluvialWaterLevel = height(x == MIN_X ? 81 : 80);
			}
			return cell;
		};
		var threads = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
		assumeTrue(threads != null && threads.isThreadAllocatedMemorySupported() && threads.isThreadAllocatedMemoryEnabled(),
			"requires per-thread allocation counts");
		// Warm the ordinary path, then subtract the same halo and dense settle without reach tracing.
		FluvialWaterPlanner.plan(LEVELS, pair, MIN_X, MIN_Z);
		long before = threads.getCurrentThreadAllocatedBytes();
		var direct = FluvialWaterPlanner.plan(LEVELS, pair, MIN_X, MIN_Z, FluvialWaterPlanner.Freezer.NEVER,
			FluvialWaterPlanner.SETTLE_RADIUS, false);
		long between = threads.getCurrentThreadAllocatedBytes();
		var traced = FluvialWaterPlanner.plan(LEVELS, pair, MIN_X, MIN_Z);
		long extra = threads.getCurrentThreadAllocatedBytes() - between - (between - before);
		assertEquals(direct, traced);
		assertTrue(traced.hasWater(col(1, 0)));
		// One seed needs a small frontier. The trial FIFO alone would consume 140 x 140 ints.
		assertTrue(extra < 64 * 1024L, () -> "reach tracing allocated " + extra + " extra bytes");
	}

	@Test
	void trialBandsKeepTheOriginalStepTraceAndEveryProfileByte() {
		// A local bed keeps the dense reference small even at a million and across the old key's 21-bit boundary.
		for (int datum : new int[]{80, 1_000_000, (1 << 21) - 1028}) {
			var expected = new java.util.ArrayList<Long>();
			var actual = new java.util.ArrayList<Long>();
			var amounts = new java.util.ArrayList<Long>();
			var old = FluvialWaterPlanner.plan(LEVELS, steps(datum, expected), MIN_X, MIN_Z);
			var trial = FluvialWaterPlanner.planTrial(LEVELS, steps(datum, actual), MIN_X, MIN_Z, amounts::add);
			assertEquals(expected, actual);
			assertEquals(expected.size(), new HashSet<>(actual).size());
			assertTrue(expected.size() > 2500);
			assertTrue(java.util.Collections.max(amounts) > amounts.getFirst());
			assertTrue(java.util.Collections.max(amounts) <= FluvialWaterPlanner.aprioriTrialFluidBytes(3297, 2913, 12));
			assertEquals(WaterPlan.aprioriTrialBytes(), trial.actualTrialBytes());
			assertEquals(old, trial);
			for (int i = 0; i < WaterPlan.COLUMNS; i++) {
				assertEquals(old.waterTop(i), trial.waterTop(i));
				org.junit.jupiter.api.Assertions.assertArrayEquals(old.profile(i), trial.profile(i));
			}
		}
	}

	private static FluvialWaterPlanner.ColumnSampler steps(int datum, java.util.List<Long> calls) {
		var cell = new Cell();
		return (x, z) -> {
			calls.add((long) x << 32 | Integer.toUnsignedLong(z));
			int dx = x - MIN_X, dz = z - MIN_Z;
			cell.reset();
			cell.height = height(datum - 5);
			if (dx >= -40 && dx <= 75 && dz >= -14 && dz <= 31) {
				int distance = dz - 6;
				int level = distance < 0 || distance < 9 && dx > 34 + distance * 3 ? 12
					: dx < 4 ? 0 : dx <= 7 ? 2 : 4;
				cell.fluvialLandform = FluvialLandform.LAKE;
				cell.fluvialWaterLevel = height(datum + level);
			}
			return cell;
		};
	}

	@Test
	void warmCapacityIsIndependentOfTheVerticalRange() {
		var cell = new Cell();
		cell.height = height(-3071);
		cell.fluvialLandform = FluvialLandform.LAKE;
		cell.fluvialWaterLevel = 1_000_000f / LEVELS.worldHeight;
		var grants = new java.util.ArrayList<Long>();
		var samples = new java.util.ArrayList<Long>();
		var trial = FluvialWaterPlanner.planTrial(LEVELS, (x, z) -> {
			samples.add((long) x << 32 | Integer.toUnsignedLong(z));
			return cell;
		}, MIN_X, MIN_Z, grants::add);
		// The legacy 50 x 50 x 1,003,071 state overflows int. A level, unfrozen lake has only
		// sources above the truncated bed, with a single bed plug in every column.
		var expected = new WaterPlan(MIN_X, MIN_Z, true);
		for (int i = 0; i < WaterPlan.COLUMNS; i++) {
			expected.setWater(i, -3070, 1_000_000, FluvialLandform.LAKE, WaterColumnType.STILL);
			expected.setSeal(i, -3070, -3070);
			expected.trialProfile(i, 1_000_000, 1_000_000, WaterPlan.SOURCE);
		}
		// Keep the comparison and any failure message compact, even for million-block profiles.
		assertTrue(expected.equals(trial), "uniform deep lake differs from the all-source plan");
		assertEquals(levelLakeSamples(), samples);
		assertEquals(FluvialWaterPlanner.actualTrialFluidBytes(0), java.util.Collections.max(grants));
		assertTrue(FluvialWaterPlanner.aprioriTrialFluidBytes(3297, 2913, 12) < (384L << 20));
		assertTrue(FluvialWaterPlanner.aprioriTrialFluidBytes(2785, 2857, 16) < (384L << 20));
	}

	private static java.util.List<Long> levelLakeSamples() {
		// The 50 x 50 halo is read first. Only the fed ring needs another face outside it.
		var expected = new java.util.ArrayList<Long>();
		int west = MIN_X - 17, east = MIN_X + 32, north = MIN_Z - 17, south = MIN_Z + 32;
		for (int z = north; z <= south; z++) {
			for (int x = west; x <= east; x++) {
				expected.add((long) x << 32 | Integer.toUnsignedLong(z));
			}
		}
		for (int z = north; z <= south; z++) {
			for (int x = west; x <= east; x++) {
				if (x == west) expected.add((long) (west - 1) << 32 | Integer.toUnsignedLong(z));
				if (x == east) expected.add((long) (east + 1) << 32 | Integer.toUnsignedLong(z));
				if (z == north) expected.add((long) x << 32 | Integer.toUnsignedLong(north - 1));
				if (z == south) expected.add((long) x << 32 | Integer.toUnsignedLong(south + 1));
			}
		}
		return expected;
	}

	static float height(int y) {
		return (y + 0.5F) / LEVELS.worldHeight;
	}

	static int col(int x, int z) {
		return WaterPlan.column(x, z);
	}

	@Test
	void aLevelLakeIsStillAndOnlyPlugsItsBed() {
		WaterPlan plan = plan(new Layout() {
			public int floor(int x, int z) { return 70; }
			public int surface(int x, int z) { return 74; }
			public byte landform(int x, int z) { return FluvialLandform.LAKE; }
		});
		for (int c = 0; c < WaterPlan.COLUMNS; c++) {
			assertEquals(WaterColumnType.STILL, plan.type(c));
			assertEquals(70, plan.bed(c));
			assertEquals(74, plan.surface(c));
			assertEquals(FluvialLandform.LAKE, plan.landform(c));
			assertEquals(70, plan.sealBottom(c), "seal bottom");
			assertEquals(70, plan.sealTop(c), "seal top");
		}
	}

	@Test
	void aOneBlockStepIsAnEdgeAndALargerOneAWaterfall() {
		// Water falls towards +x: 80 for x < 6, 79 for 6 <= x < 11 (an edge at x = 5), 76 from x = 11 (a waterfall at x = 10).
		WaterPlan plan = plan(new Layout() {
			public int surface(int x, int z) { return x < 6 ? 80 : x < 11 ? 79 : 76; }
			public int floor(int x, int z) { return this.surface(x, z) - 2; }
		});
		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				WaterColumnType expected = x == 5 ? WaterColumnType.EDGE : x == 10 ? WaterColumnType.WATERFALL : WaterColumnType.STILL;
				assertEquals(expected, plan.type(col(x, z)), "type at " + x + "," + z);
			}
		}
		// The waterfall's bed is sealed down to the lower neighbour's first water block; so is the edge's.
		assertEquals(75, plan.sealBottom(col(10, 3)));
		assertEquals(77, plan.sealTop(col(10, 3)));
		assertEquals(78, plan.sealBottom(col(5, 3)));
		assertEquals(78, plan.sealTop(col(5, 3)));
		// A column above the step keeps only its bed plug: its higher neighbour falls into it, which is the drop.
		assertEquals(74, plan.sealBottom(col(11, 3)));
		assertEquals(74, plan.sealTop(col(11, 3)));
	}

	@Test
	void aShallowDiagonalBrookFeedsTheWholeFallAtAChunkCornerInFrost() {
		Cell cell = new Cell();
		FluvialWaterPlanner.ColumnSampler brook = (x, z) -> {
			cell.reset();
			if (x != z && x != z + 1) return cell;
			int top = x < 16 ? 112 : 80;
			cell.height = height(top - 1);
			cell.fluvialWaterLevel = height(top);
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			cell.fluvialClass = (short) (ColumnClass.CHANNEL_FLOOR | ColumnClass.OPEN_WATER
				| ColumnClass.of(ColumnClass.GRAIN_ROCK, ColumnClass.PLACE_POOL, 0, 0));
			return cell;
		};
		FluvialWaterPlanner.Freezer frost = (x, y, z) -> true;
		WaterPlan exit = FluvialWaterPlanner.plan(LEVELS, brook, 16, 16, frost);
		WaterPlan jet = FluvialWaterPlanner.plan(LEVELS, brook, 16, 0, frost);
		WaterPlan lip = FluvialWaterPlanner.plan(LEVELS, brook, 0, 0, frost);
		assertEquals(FluvialWaterPlanner.plan(LEVELS, brook, 0, 0), lip);
		assertEquals(FluvialWaterPlanner.plan(LEVELS, brook, 16, 0), jet);
		assertEquals(FluvialWaterPlanner.plan(LEVELS, brook, 16, 16), exit);

		assertEquals(WaterPlan.SOURCE, lip.profile(col(15, 14))[0]);
		assertEquals(WaterColumnType.WATERFALL, lip.type(col(15, 15)));
		assertEquals(112, lip.waterTop(col(15, 15)));
		assertEquals(1, WaterPlan.level(lip.profile(col(15, 15))[0]));
		int toe = col(0, 15);
		assertEquals(80, jet.surface(toe));
		assertEquals(112, jet.waterTop(toe));
		byte[] sheet = jet.profile(toe);
		assertEquals(2, WaterPlan.level(sheet[sheet.length - 1]));
		for (int i = 1; i < sheet.length - 1; i++) assertEquals(WaterPlan.FALLING, sheet[i]);
		assertEquals(WaterPlan.SOURCE, sheet[0]);
		assertEquals(80, exit.waterTop(col(0, 0)));
		assertEquals(WaterPlan.SOURCE, exit.profile(col(0, 0))[0]);
	}

	@Test
	void aBankBelowTheWaterIsSealedUpToTheSurface() {
		// A channel z in [6, 9], water 74 on bed 72; its banks dip to 73 next to it and stand at 90 elsewhere.
		WaterPlan plan = plan(new Layout() {
			public int surface(int x, int z) { return z >= 6 && z <= 9 ? 74 : WaterSurfaceResolver.NO_WATER; }
			public int floor(int x, int z) { return z >= 6 && z <= 9 ? 72 : z == 5 || z == 10 ? 73 : 90; }
		});
		for (int x = 0; x < 16; x++) {
			for (int z : new int[] { 5, 10 }) {
				assertFalse(plan.hasWater(col(x, z)));
				assertTrue(plan.hasSeal(col(x, z)), "bank at " + x + "," + z);
				assertEquals(73, plan.sealBottom(col(x, z)));
				assertEquals(74, plan.sealTop(col(x, z)));
			}
			assertFalse(plan.hasSeal(col(x, 4)), "a column two blocks from the water is left alone");
			assertFalse(plan.hasSeal(col(x, 11)), "a column two blocks from the water is left alone");
			assertEquals(WaterColumnType.STILL, plan.type(col(x, 7)));
		}
	}

	@Test
	void aDryColumnBetweenTwoWatersIsSealedForBoth() {
		// A dry column (8, 8) with water at 74 (bed 71) to its west and at 77 (bed 75) to its east.
		WaterPlan plan = plan(new Layout() {
			public int surface(int x, int z) { return x == 8 && z == 8 ? WaterSurfaceResolver.NO_WATER : x < 8 ? 74 : 77; }
			public int floor(int x, int z) { return x == 8 && z == 8 ? 60 : x < 8 ? 71 : 75; }
		});
		assertFalse(plan.hasWater(col(8, 8)));
		assertEquals(72, plan.sealBottom(col(8, 8)));
		assertEquals(77, plan.sealTop(col(8, 8)));
	}

	@Test
	void waterInTheRingSealsTheChunkEdge() {
		// Only the ring column x = -1 holds water (another chunk places it); this chunk must seal its edge column.
		WaterPlan plan = plan(new Layout() {
			public int surface(int x, int z) { return x == -1 ? 81 : WaterSurfaceResolver.NO_WATER; }
			public int floor(int x, int z) { return x == -1 ? 78 : 70; }
		});
		for (int z = 0; z < 16; z++) {
			assertEquals(79, plan.sealBottom(col(0, z)));
			assertEquals(81, plan.sealTop(col(0, z)));
			assertFalse(plan.hasWater(col(0, z)));
			assertFalse(plan.hasSeal(col(1, z)));
		}
		assertFalse(plan.isEmpty());
	}

	@Test
	void aDryHaloPlansNothing() {
		WaterPlan plan = plan(new Layout() {
			public int surface(int x, int z) { return WaterSurfaceResolver.NO_WATER; }
			public int floor(int x, int z) { return 64 + x + z; }
		});
		assertTrue(plan.isEmpty());
		for (int c = 0; c < WaterPlan.COLUMNS; c++) {
			assertFalse(plan.hasWater(c) || plan.hasSeal(c));
		}
	}

	@Test
	void onlyChannelsAndLakesWithAWaterLevelAboveTheirFloorHoldWater() {
		Cell cell = new Cell();
		cell.height = height(70);
		cell.fluvialWaterLevel = height(73);
		for (byte landform = FluvialLandform.NONE; landform <= FluvialLandform.FILLED_BASIN; landform++) {
			cell.fluvialLandform = landform;
			int expected = FluvialLandform.holdsWater(landform) ? 73 : WaterSurfaceResolver.NO_WATER;
			assertEquals(expected, WaterSurfaceResolver.surfaceY(cell, LEVELS), "landform " + landform);
		}
		cell.fluvialLandform = FluvialLandform.CHANNEL;
		cell.fluvialWaterLevel = height(70);
		assertEquals(WaterSurfaceResolver.NO_WATER, WaterSurfaceResolver.surfaceY(cell, LEVELS), "water level at the floor");
		cell.fluvialWaterLevel = 0.0F;
		cell.height = -0.5F;
		assertEquals(WaterSurfaceResolver.NO_WATER, WaterSurfaceResolver.surfaceY(cell, LEVELS), "no water level");
		cell.fluvialWaterLevel = height(71);
		cell.height = height(70);
		cell.riverMask = 0.0F;
		cell.fluvialLandform = FluvialLandform.FLOODPLAIN;
		assertEquals(WaterSurfaceResolver.NO_WATER, WaterSurfaceResolver.surfaceY(cell, LEVELS), "riverMask makes no water");
	}

	// A level W covers the blocks y <= floor(W), like RTF's sea: a level at the sea's value (Levels.water, 62 blocks for sea level
	// 63) puts water in exactly the blocks the sea fills, top block y 62 (Levels.waterY).
	@Test
	void aWaterLevelCoversTheBlocksUpToItsFloor() {
		Cell cell = new Cell();
		cell.fluvialLandform = FluvialLandform.CHANNEL;
		cell.height = 60.0F / LEVELS.worldHeight;
		cell.fluvialWaterLevel = LEVELS.water;
		assertEquals(LEVELS.waterY, WaterSurfaceResolver.surfaceY(cell, LEVELS), "a level at the sea's value");
		assertEquals(LEVELS.waterLevel - 1, WaterSurfaceResolver.surfaceY(cell, LEVELS), "the sea's top water block for sea level " + LEVELS.waterLevel);
		cell.fluvialWaterLevel = 72.7F / LEVELS.worldHeight;
		assertEquals(72, WaterSurfaceResolver.surfaceY(cell, LEVELS));
		cell.fluvialWaterLevel = 72.0F / LEVELS.worldHeight;
		assertEquals(72, WaterSurfaceResolver.surfaceY(cell, LEVELS), "an integer level covers its own block");
	}

	// The plan reads only water columns, so the heights of dry columns (which differ between a cached tile and the uncached path)
	// cannot change it.
	@Test
	void dryFloorsDoNotChangeThePlan() {
		Layout base = new Layout() {
			public int surface(int x, int z) { return (x - z) * (x - z) <= 9 ? 76 - (x + z) / 8 : WaterSurfaceResolver.NO_WATER; }
			public int floor(int x, int z) { return this.surface(x, z) != WaterSurfaceResolver.NO_WATER ? this.surface(x, z) - 3 : 80; }
		};
		WaterPlan reference = plan(base);
		Random random = new Random(7);
		for (int round = 0; round < 20; round++) {
			// Random dry floors on every column the planner may read (step lines are traced beyond the halo).
			int salt = random.nextInt();
			WaterPlan shuffled = plan(new Layout() {
				public int surface(int x, int z) { return base.surface(x, z); }
				public int floor(int x, int z) {
					return base.surface(x, z) != WaterSurfaceResolver.NO_WATER ? base.floor(x, z) : 60 + Math.floorMod(Objects.hash(x, z, salt), 40);
				}
			});
			assertEquals(reference, shuffled, "round " + round);
		}
		assertFalse(reference.isEmpty());
	}
}
