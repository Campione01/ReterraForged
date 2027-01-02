package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.Random;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;

/**
 * Steps of any shape in a broad river, falls off. What a chunk plans is held against the flood of the whole fixture, which no
 * search has a say in. Two chunks that both plan that flood agree wherever they touch.
 */
class BroadFloodTest {
	private static final Levels LEVELS = new Levels(256, 63);
	private static final int DRY = WaterSurfaceResolver.NO_WATER, BED = 87, POOL = 91;
	/** A square of this reach holds every fixture whose banks are drawn below. */
	private static final int WHOLE = 112;

	/**
	 * What a column's water belongs to. A lake says nothing of its rivers. An arm of a delta has its width but no channel floor, and so has
	 * every river of an old landmass. The gravel of a riffle stands one block under the level of the pool that runs over it and never freezes.
	 */
	private enum Water {
		RIVER, LAKE, ARM, SMALL_RIVER, OLD_RIVER, GRAVEL
	}

	@FunctionalInterface
	private interface River {
		/** The planned top water block, or DRY. */
		int top(int x, int z);

		default int bed(int x, int z) {
			return BED;
		}

		default Water water(int x, int z) {
			return Water.RIVER;
		}
	}

	/** What the stored lines tell of a fixture: how high its rivers stand, or only that they could stand at any height. */
	private enum Lines {
		EXACT, UNKNOWN
	}

	/** The columns of a fixture, and how many of them were read beyond the square that every plan of a chunk at (minX, minZ) reads. */
	private static final class Sampler implements FluvialWaterPlanner.ColumnSampler {
		// The halo with its ring, and the neighbours of that ring.
		private static final int HALO = FluvialWaterPlanner.SETTLE_RADIUS + 2;
		private final River river;
		private final Lines lines;
		private final int minX, minZ;
		private final Cell cell = new Cell();
		private int far;

		private Sampler(River river, Lines lines, int minX, int minZ) {
			this.river = river;
			this.lines = lines;
			this.minX = minX - HALO;
			this.minZ = minZ - HALO;
		}

		@Override
		public Cell sample(int x, int z) {
			if (x < this.minX || z < this.minZ || x > this.minX + 15 + 2 * HALO || z > this.minZ + 15 + 2 * HALO) this.far++;
			this.cell.reset();
			int top = this.river.top(x, z);
			if (top == DRY) return this.cell;
			this.cell.height = (this.river.bed(x, z) + .25F) / LEVELS.worldHeight;
			this.cell.fluvialWaterLevel = (top + .25F) / LEVELS.worldHeight;
			this.cell.fluvialFlags = Cell.RIVER_SURFACE;
			if (this.river.water(x, z) == Water.LAKE) {
				this.cell.fluvialLandform = FluvialLandform.LAKE;
				return this.cell;
			}
			this.cell.fluvialLandform = FluvialLandform.CHANNEL;
			Water water = this.river.water(x, z);
			this.cell.fluvialReach = water == Water.SMALL_RIVER ? RiverDeposit.MEDIUM : (byte) (RiverDeposit.LARGE | (water == Water.ARM ? RiverDeposit.COAST : 0));
			if (water == Water.RIVER || water == Water.SMALL_RIVER) this.cell.fluvialClass = ColumnClass.CHANNEL_FLOOR;
			if (water == Water.GRAVEL) this.cell.fluvialClass = (short) (ColumnClass.CHANNEL_FLOOR | ColumnClass.RUN | ColumnClass.OPEN_WATER);
			return this.cell;
		}

		@Override
		public FluvialWaterPlanner.Rivers rivers() {
			return (atX, atZ, box, broad) -> {
				if (this.lines == Lines.UNKNOWN) return Integer.MAX_VALUE;
				int highest = DRY;
				for (int z = box[1]; z <= box[3]; z++) {
					for (int x = box[0]; x <= box[2]; x++) {
						Water water = this.river.water(x, z);
						if (water == Water.RIVER || water == Water.GRAVEL || water != Water.LAKE && !broad) highest = Math.max(highest, this.river.top(x, z));
					}
				}
				return highest;
			};
		}
	}

	private static WaterPlan plan(River river, int x, int z) {
		return plan(river, Lines.EXACT, x, z, FluvialWaterPlanner.Freezer.NEVER);
	}

	private static WaterPlan plan(River river, Lines lines, int x, int z, FluvialWaterPlanner.Freezer freezer) {
		return FluvialWaterPlanner.plan(LEVELS, new Sampler(river, lines, x, z), x, z, freezer);
	}

	/** The top of the source water that stands on the bed, or the bed. */
	private static int sources(WaterPlan plan, int column) {
		int top = plan.bed(column);
		for (byte block : plan.profile(column)) {
			if (block != WaterPlan.SOURCE) break;
			top++;
		}
		return top;
	}

	/** Compares each chunk, given by its corner, with a plan whose settled square holds the whole fixture, warm and in frost. */
	private static void assertWhole(River river, int... corners) {
		for (var freezer : new FluvialWaterPlanner.Freezer[] { FluvialWaterPlanner.Freezer.NEVER, (x, y, z) -> true }) {
			for (int i = 0; i < corners.length; i += 2) {
				int x = corners[i], z = corners[i + 1];
				WaterPlan whole = FluvialWaterPlanner.plan(LEVELS, new Sampler(river, Lines.UNKNOWN, x, z), x, z, freezer, WHOLE, false);
				for (Lines lines : Lines.values()) assertNull(difference(whole, plan(river, lines, x, z, freezer)), lines + ", chunk at " + x + ", " + z);
			}
		}
	}

	private static String difference(WaterPlan whole, WaterPlan plan) {
		if (whole.equals(plan)) return null;
		int count = 0;
		String first = "only a seal or a type";
		for (int i = 0; i < WaterPlan.COLUMNS; i++) {
			if (whole.sameProfile(i, plan)) continue;
			if (count++ == 0) {
				first = (whole.minBlockX() + i % 16) + ", " + (whole.minBlockZ() + i / 16) + " whole " + java.util.Arrays.toString(whole.profile(i))
					+ " planned " + java.util.Arrays.toString(plan.profile(i));
			}
		}
		return count + " of 256 columns differ, first " + first;
	}

	@Test
	void theUpperWaterBeyondOneChunksReachFeedsBothSidesOfTheSeam() {
		River river = (x, z) -> x < -5 || x > 90 || z < -48 || z > 27 ? DRY : z <= -38 || x - z >= 76 ? 92 : POOL;
		WaterPlan west = plan(river, 0, 0), east = plan(river, 16, 0);
		StringBuilder seam = new StringBuilder();
		for (int z = 0; z < 16; z++) {
			seam.append(z).append(':').append(sources(west, WaterPlan.column(15, z))).append('/').append(sources(east, WaterPlan.column(0, z))).append(' ');
		}
		for (int z = 0; z < 16; z++) {
			int a = WaterPlan.column(15, z), b = WaterPlan.column(0, z);
			assertArrayEquals(east.profile(b), west.profile(a), "z " + z + " of z:sources at x15/x16 " + seam);
			// The last row with a source behind its lip and one beside it.
			assertEquals(z <= 13 ? 92 : POOL, sources(west, a), "z " + z);
		}
		assertWhole(river, 0, 0, 16, 0, 0, -16, 0, 16, 32, 0, 64, 0);
	}

	/** The step runs from (-5, -38) over (38, -38) to (90, 14). South of its box stands the same pool, but no flood gets there. */
	@Test
	void theFloodReadsNoWaterFarFromTheChunkAndFromEveryStep() {
		River river = (x, z) -> x < -5 || x > 90 || z < -48 || z > 27 ? DRY : z <= -38 || x - z >= 76 ? 92 : POOL;
		for (int chunk : new int[] { 0, 16 }) {
			var sampler = new Sampler(river, Lines.EXACT, chunk, 0);
			int[] idle = new int[1];
			FluvialWaterPlanner.plan(LEVELS, new FluvialWaterPlanner.ColumnSampler() {
				@Override
				public Cell sample(int x, int z) {
					// Two blocks around a box are looked through for another step, with the neighbours of each column.
					if (z > 14 + 3 && x > chunk + 15 + Sampler.HALO) idle[0]++;
					return sampler.sample(x, z);
				}

				@Override
				public FluvialWaterPlanner.Rivers rivers() {
					return sampler.rivers();
				}
			}, chunk, 0);
			assertEquals(0, idle[0], "chunk at " + chunk);
		}
	}

	/** A slanting shelf in the north fills up to a square one in the east. Between them the pool runs out to the far bank. */
	@Test
	void aFloodThatOnlyTwoStepsMakeTogetherIsKnownOnBothSides() {
		River river = (x, z) -> x < -5 || x > 60 || z < -72 || z > 27 ? DRY : x + z <= -29 || x >= 41 && z >= -24 ? 92 : POOL;
		WaterPlan north = plan(river, 0, -16), south = plan(river, 0, 0);
		for (int x = 0; x < 16; x++) {
			assertArrayEquals(north.profile(WaterPlan.column(x, 15)), south.profile(WaterPlan.column(x, 0)), "z -1 and 0 at x " + x);
		}
		assertWhole(river, 0, -16, 0, 0, 16, 0, 0, 16);
	}

	/** Below the lip at z 7 stands one rock, at its far western end. From there the lip turns into source water, column by column. */
	@Test
	void aLipThatFillsFromItsFarEndIsKnownOnBothSides() {
		River river = (x, z) -> x < -90 || x > 60 || z < -40 || z > 50 || x == -75 && z == 8 ? DRY : z <= 7 ? 92 : POOL;
		WaterPlan west = plan(river, -16, 0), east = plan(river, 0, 0);
		for (int x = 0; x < 16; x++) {
			assertEquals(92, sources(west, WaterPlan.column(x, 7)), "x " + (x - 16));
			assertEquals(92, sources(east, WaterPlan.column(x, 7)), "x " + x);
		}
		assertWhole(river, -16, 0, 0, 0, 16, 0);
	}

	/** A slanting step so far off and so long that its flood would need more steps than there are. */
	@Test
	void aFloodWithoutAnEndStopsAtTheSameColumnForEveryChunk() {
		int step = BroadFlood.STEPS + 3;
		River river = (x, z) -> x < -5 || x > step + 65 || z < -step - 65 || z > 60 ? DRY : x - z >= step ? 92 : POOL;
		// The lip fills block by block from its bed. From then on the flood gains one diagonal a step.
		int last = step + (92 - BED) - BroadFlood.STEPS;
		byte[][] lanes = new byte[64][];
		for (int minX = 0; minX <= 16; minX += 16) {
			WaterPlan plan = plan(river, minX, 0);
			for (int i = 0; i < WaterPlan.COLUMNS; i++) {
				int lane = minX + i % 16 - i / 16;
				assertEquals(lane >= last ? 92 : POOL, sources(plan, i), "x - z " + lane);
				if (lanes[lane + 16] == null) lanes[lane + 16] = plan.profile(i);
				assertArrayEquals(lanes[lane + 16], plan.profile(i), "x - z " + lane);
			}
		}
	}

	/**
	 * A slanting river. It steps down where x - z reaches the first front and again at the second, and its banks lie half a width from
	 * x + z = 8. Below the first front it runs on, opens into a lake or goes on as an arm of a delta.
	 */
	private static River slant(int first, int second, int width, Water below) {
		double half = width / Math.sqrt(2);
		return new River() {
			@Override
			public int top(int x, int z) {
				boolean bank = Math.abs(x + z - 8) > half && (x - z >= first || below != Water.LAKE);
				return bank || x < -60 || x > 100 || z < -100 || z > 70 ? DRY : x - z >= second ? 93 : x - z >= first ? 92 : POOL;
			}

			@Override
			public Water water(int x, int z) {
				return x - z < first ? below : Water.RIVER;
			}
		};
	}

	/** The second step stands 20 blocks behind the first, and neither is seen from the inner corner of its flood. */
	@Test
	void everyStepOfAFlightFeedsBothSidesOfTheSeam() {
		assertWhole(slant(48, 68, 90, Water.RIVER), -16, -16, 0, -16, 16, -16, -16, 0, 0, 0, 16, 0, 32, 0, -16, 16, 0, 16, 16, 16);
	}

	/** Out there no column of the halo names the river, and yet the chunk plans the flood that comes in from its last step. */
	@Test
	void whatARiverEndsInIsFloodedAsFarAsTheRiverItself() {
		for (Water below : new Water[] { Water.LAKE, Water.ARM }) {
			River open = new River() {
				@Override
				public int top(int x, int z) {
					return x < -5 || x > 60 || z < -48 || z > 27 ? DRY : x - z >= 50 ? 92 : POOL;
				}

				@Override
				public Water water(int x, int z) {
					return x - z < 50 ? below : Water.RIVER;
				}
			};
			WaterPlan west = plan(open, 0, 0), east = plan(open, 16, 0);
			for (int z = 0; z < 16; z++) {
				assertArrayEquals(east.profile(WaterPlan.column(0, z)), west.profile(WaterPlan.column(15, z)), below + " at x 15 and 16, z " + z);
			}
			assertWhole(open, 0, 0, 16, 0);
			for (int width : new int[] { 30, 46, 62, 96 }) {
				River river = slant(40, 60, width, below);
				int[] game = flood(river);
				for (int chunk = 0; chunk < 25; chunk++) assertNull(missing(river, game, 16 * (chunk % 5) - 32, 16 * (chunk / 5) - 32), below + ", width " + width);
			}
		}
	}

	/**
	 * An arm 300 wide on the slant. The step above it meets the banks at (-106, 106) and (106, -106) and bows up the stream between them,
	 * so its flood needs some 290 steps to the far corner of its box.
	 */
	@Test
	void theFloodOfAnArmThreeHundredWideIsFollowedToItsFarCorner() {
		River river = new River() {
			@Override
			public int top(int x, int z) {
				if (Math.abs(x - z) > 212 || Math.max(Math.abs(x), Math.abs(z)) > 108) return DRY;
				return this.water(x, z) == Water.RIVER ? 92 : POOL;
			}

			@Override
			public Water water(int x, int z) {
				double across = (x - z) / 212.0;
				return x + z >= 70 * (1 - across * across) ? Water.RIVER : Water.ARM;
			}
		};
		int[] game = flood(river);
		// The last column of the lip at each bank has one source beside it and never fills, so the flood ends a block before the box.
		int corner = -105 + WHOLE + (-105 + WHOLE) * 2 * WHOLE;
		assertEquals(92, game[corner]);
		assertEquals(POOL, game[corner - 1]);
		for (int chunk = 0; chunk < 4; chunk++) assertNull(missing(river, game, 16 * (chunk % 2) - 112, 16 * (chunk / 2) - 112));
	}

	/**
	 * A lake, one block wide, ends in a lip at the only inner corner of a wide river's straight step. Every other column below the step has one
	 * source beside it, so its flood begins with the water under the lake's ice. A lake one block deep has some only because frost lays its bed
	 * deeper, and a lip one block deep only takes it in because it runs dry beside the ice and is laid deeper too. Most chunks of the flood have
	 * neither in sight.
	 */
	@Test
	void theFloodThatBeginsUnderTheIceBesideAStepIsKnownToEveryChunk() {
		for (int depths = 0; depths < 4; depths++) {
			int lake = 92 - depths % 2, lip = 91 + depths / 2;
			assertWhole(new River() {
				@Override
				public int top(int x, int z) {
					if (this.water(x, z) == Water.LAKE) return 93;
					if (x >= 0 && x <= (z <= 4 ? 49 : 50) && z >= -30 && z <= 6 || x == 51 && z == 6 || x >= 52 && x <= 60 && z >= 6 && z <= 40) return 92;
					return x >= 0 && x <= 51 && z >= 7 && z <= 60 ? POOL : DRY;
				}

				@Override
				public int bed(int x, int z) {
					return this.water(x, z) != Water.LAKE ? BED : z == 5 ? lip : lake;
				}

				@Override
				public Water water(int x, int z) {
					return x == 51 && z >= -30 && z <= 5 ? Water.LAKE : Water.RIVER;
				}
			}, 16, 16, 32, 16, 16, 0, 0, 32, 32, 32);
		}
	}

	/**
	 * The river above, but in the west its pool runs out over the gravel of a riffle. What frost lets in at the eastern corner fills the lower
	 * water up to the gravel. There the first row lies between the pool and the flood, turns into still water, and lets the flood go on.
	 */
	@Test
	void aFloodThatBeginsUnderTheIceCrossesTheRiffleBesideItsStepForEveryChunk() {
		assertWhole(new River() {
			@Override
			public int top(int x, int z) {
				if (this.water(x, z) == Water.LAKE) return 93;
				if (this.water(x, z) == Water.GRAVEL) return 92;
				if (x >= 0 && x <= (z <= 4 ? 49 : 50) && z >= -30 && z <= 6 || x == 51 && z == 6 || x >= 52 && x <= 60 && z >= 6 && z <= 40) return 92;
				return x >= 0 && x <= 51 && z >= 7 && z <= 60 ? POOL : DRY;
			}

			@Override
			public int bed(int x, int z) {
				return switch (this.water(x, z)) {
					case LAKE -> z == 5 ? 91 : 92;
					case GRAVEL -> 91;
					default -> BED;
				};
			}

			@Override
			public Water water(int x, int z) {
				return x == 51 && z >= -30 && z <= 5 ? Water.LAKE : x >= 0 && x <= 30 && z >= 7 && z <= 10 ? Water.GRAVEL : Water.RIVER;
			}
		}, 16, 0, 32, 0, 0, 0, 16, 16, 32, 16, 0, 16, 0, 32, 32, 32);
	}

	/** A brook at the level of the pool meets the first row of the gravel. Beside pool and brook its end turns into still water, then the row. */
	@Test
	void theRowOfGravelBetweenAPoolAndABrookIsStillFromBankToBank() {
		assertWhole(new River() {
			@Override
			public int top(int x, int z) {
				return switch (this.water(x, z)) {
					case SMALL_RIVER -> x <= 60 && z == 10 ? 92 : DRY;
					case GRAVEL -> x >= 0 ? 92 : DRY;
					default -> x >= 0 && z >= -40 && z <= 50 ? z < 10 ? 92 : POOL : DRY;
				};
			}

			@Override
			public int bed(int x, int z) {
				return this.water(x, z) == Water.RIVER ? BED : 91;
			}

			@Override
			public Water water(int x, int z) {
				return x > 37 ? Water.SMALL_RIVER : z >= 10 && z <= 13 ? Water.GRAVEL : Water.RIVER;
			}
		}, 0, 0, 16, 0, 32, 0, 0, 16);
	}

	/**
	 * A frozen lake runs over a row of lips one block deep into a wide river. Each lip runs dry beside the ice and is laid deeper. If the river
	 * stands one lower, the new block lies between two sources at once. If it stands two lower there is only the lake behind it, and just the
	 * first lip has a small pool at its western side as well: from there the blocks become sources one after the other, 100 blocks far. With
	 * higher water beside the river's eastern corner the flood of the river begins only when they have arrived there.
	 */
	@Test
	void aRowOfLipsThatRunDryBesideIceIsKnownAtBothOfItsEnds() {
		for (int shape = 0; shape < 3; shape++) {
			int pool = shape == 0 ? 92 : POOL;
			boolean corner = shape == 2;
			assertWhole(new River() {
				@Override
				public int top(int x, int z) {
					if (this.water(x, z) == Water.LAKE) return x < 0 ? 92 : 93;
					if (x >= 0 && x <= 100 && z >= 7 && z <= 20) return pool;
					return corner && x >= 101 && x <= 110 && z >= 7 && z <= 30 ? 92 : DRY;
				}

				@Override
				public int bed(int x, int z) {
					return x >= 0 && z == 6 ? 92 : BED;
				}

				@Override
				public Water water(int x, int z) {
					return x >= 0 && x <= 100 && z >= -20 && z <= 6 || x >= -3 && x < 0 && z == 6 ? Water.LAKE : Water.RIVER;
				}
			}, 0, 0, 48, 0, 64, 0, 80, 0, 96, 0, 0, 16, 80, 16);
		}
	}

	/** The last steps of two wide rivers touch, and the land between them begins right behind. Together they flood a corner that neither sees. */
	@Test
	void twoWideMouthsFloodTheirLakeTogether() {
		River river = new River() {
			@Override
			public int top(int x, int z) {
				if (Math.max(Math.abs(x - 6), Math.abs(z - 8)) > 100) return DRY;
				if (this.water(x, z) == Water.LAKE) return POOL;
				double along = Math.abs(x - 6 + z - 8), land = .58 * (x - z);
				return along > land && along <= 164 + land ? 92 : DRY;
			}

			@Override
			public Water water(int x, int z) {
				return x - 6 >= z - 8 ? Water.RIVER : Water.LAKE;
			}
		};
		int[] game = flood(river);
		for (int chunk = 0; chunk < 169; chunk++) assertNull(missing(river, game, 16 * (chunk % 13) - 96, 16 * (chunk / 13) - 96));
	}

	/**
	 * A wide river floods its end of a narrow lake up to the mouth of a small one, whose step carries the flood on along the shore. It comes
	 * into the next chunk from the side: no corner of that halo lies in open water, and no column of it names the wide river.
	 */
	@Test
	void aSmallRiverCarriesTheFloodOfAWideOneOn() {
		River river = new River() {
			@Override
			public int top(int x, int z) {
				return switch (this.water(x, z)) {
					case RIVER -> x + z >= 12 && x + z <= 92 && x <= 100 && z >= -90 ? 92 : DRY;
					case SMALL_RIVER -> x >= 14 && x <= 33 && z <= 60 ? 92 : DRY;
					default -> x >= 32 && x <= 72 && z >= -20 || x >= -60 && x <= 31 && z >= 0 ? POOL : DRY;
				};
			}

			@Override
			public Water water(int x, int z) {
				return x - z >= 52 ? Water.RIVER : z >= 20 ? Water.SMALL_RIVER : Water.LAKE;
			}
		};
		int[] game = flood(river);
		// The wide river alone fills the lake from 33 / 19 on, the small one goes on to its far bank.
		assertEquals(92, game[14 + WHOLE + WHOLE * 2 * WHOLE]);
		assertEquals(POOL, game[13 + WHOLE + WHOLE * 2 * WHOLE]);
		for (int chunk = 0; chunk < 25; chunk++) assertNull(missing(river, game, 16 * (chunk % 5) - 16, 16 * (chunk / 5) - 32));
	}

	/** The first case of this class in an old landmass. Chunks of that world stand beside it, so it is cut where it always was. */
	@Test
	void anOldLandmassKeepsItsPlanWhenNothingIsKnownOfItsRivers() {
		River river = new River() {
			@Override
			public int top(int x, int z) {
				return x < -5 || x > 90 || z < -48 || z > 27 ? DRY : z <= -38 || x - z >= 76 ? 92 : POOL;
			}

			@Override
			public Water water(int x, int z) {
				return Water.OLD_RIVER;
			}
		};
		int cut = 0;
		for (int chunk = 0; chunk < 30; chunk++) {
			int x = 16 * (chunk % 6) - 16, z = 16 * (chunk / 6) - 48;
			Sampler columns = new Sampler(river, Lines.UNKNOWN, x, z);
			WaterPlan before = FluvialWaterPlanner.plan(LEVELS, columns::sample, x, z);
			assertNull(difference(before, plan(river, Lines.UNKNOWN, x, z, FluvialWaterPlanner.Freezer.NEVER)), "chunk at " + x + ", " + z);
			if (!before.equals(FluvialWaterPlanner.plan(LEVELS, columns, x, z, FluvialWaterPlanner.Freezer.NEVER, WHOLE, false))) cut++;
		}
		assertTrue(cut > 0, "no chunk could show the difference");
	}

	/** The solver plans a lake from its columns alone. Beyond the halo it may have none, and nothing tells it of rivers. */
	@Test
	void whereOnlyColumnsAreKnownNoRiverIsLookedFor() {
		Sampler lake = new Sampler(new River() {
			@Override
			public int top(int x, int z) {
				return POOL;
			}

			@Override
			public Water water(int x, int z) {
				return Water.LAKE;
			}
		}, Lines.UNKNOWN, 0, 0);
		WaterPlan plan = FluvialWaterPlanner.plan(LEVELS, (x, z) -> {
			Cell cell = lake.sample(x, z);
			assertEquals(0, lake.far, () -> "column " + x + ", " + z + " is the sea or foreign land");
			return cell;
		}, 0, 0);
		for (int i = 0; i < WaterPlan.COLUMNS; i++) assertEquals(POOL, sources(plan, i));
	}

	/** Beyond the halo a column is dear. In open water none is read unless a river stands higher somewhere a flood could come from. */
	@Test
	void openWaterReadsNoFarColumnWithoutHigherWater() {
		// A river 60 wide runs south into an endless lake. Its step stands 40 blocks before the mouth, or so far off that no flood arrives.
		for (int step : new int[] { Integer.MIN_VALUE, -330, -40 }) {
			River river = new River() {
				@Override
				public int top(int x, int z) {
					return this.water(x, z) == Water.RIVER && z < step ? POOL + 1 : POOL;
				}

				@Override
				public Water water(int x, int z) {
					return Math.abs(x) <= 30 && z < 0 ? Water.RIVER : Water.LAKE;
				}
			};
			int asked = 0;
			for (int chunk = 0; chunk < 49; chunk++) {
				int x = 16 * (chunk % 7) - 48, z = 16 * (chunk / 7) - 48;
				Sampler sampler = new Sampler(river, Lines.EXACT, x, z);
				FluvialWaterPlanner.plan(LEVELS, sampler, x, z);
				asked += sampler.far;
			}
			if (step == -40) assertTrue(asked > 0, "the step has to be looked at");
			else assertEquals(0, asked, "step at " + step);
		}
	}

	/** Banks, shelves one block higher each, rocks and shoals at random. A step can run in any direction and in several pieces. */
	private static River random(long seed) {
		Random random = new Random(seed);
		int west = -5 - random.nextInt(60), east = 40 + random.nextInt(60), north = -10 - random.nextInt(70), south = 35 + random.nextInt(40);
		int[][] shelves = new int[1 + random.nextInt(3)][], rocks = new int[random.nextInt(7)][], shoals = new int[random.nextInt(3)][];
		for (int i = 0; i < shelves.length; i++) {
			int[] far = side(random), end = side(random);
			shelves[i] = new int[] { far[0], far[1], (Math.abs(far[0]) + Math.abs(far[1])) * (14 + random.nextInt(40)),
				end[0], end[1], random.nextBoolean() ? Integer.MIN_VALUE : (Math.abs(end[0]) + Math.abs(end[1])) * (random.nextInt(60) - 40) };
		}
		int[] low = side(random);
		int lower = random.nextInt(3) == 0 ? (Math.abs(low[0]) + Math.abs(low[1])) * (10 + random.nextInt(40)) : Integer.MAX_VALUE;
		for (int i = 0; i < rocks.length; i++) rocks[i] = patch(random, west, east, north, south, 6);
		for (int i = 0; i < shoals.length; i++) shoals[i] = patch(random, west, east, north, south, 20);
		int[] mouth = side(random);
		int shore = random.nextBoolean() ? Integer.MAX_VALUE : (Math.abs(mouth[0]) + Math.abs(mouth[1])) * (random.nextInt(60) - 30);
		Water below = random.nextBoolean() ? Water.LAKE : Water.ARM;
		return new River() {
			@Override
			public int top(int x, int z) {
				if (x < west || x > east || z < north || z > south || within(rocks, x, z)) return DRY;
				int top = low[0] * (x - 16) + low[1] * (z - 8) >= lower ? POOL - 1 : POOL;
				for (int[] shelf : shelves) {
					if (shelf[0] * (x - 16) + shelf[1] * (z - 8) >= shelf[2] && shelf[3] * (x - 16) + shelf[4] * (z - 8) >= shelf[5]) top++;
				}
				return top;
			}

			@Override
			public int bed(int x, int z) {
				return within(shoals, x, z) ? POOL - 2 : BED;
			}

			@Override
			public Water water(int x, int z) {
				return mouth[0] * (x - 16) + mouth[1] * (z - 8) >= shore && this.top(x, z) == POOL ? below : Water.RIVER;
			}
		};
	}

	private static int[] side(Random random) {
		int x, z;
		do {
			x = random.nextInt(5) - 2;
			z = random.nextInt(5) - 2;
		} while (x == 0 && z == 0);
		return new int[] { x, z };
	}

	private static int[] patch(Random random, int west, int east, int north, int south, int size) {
		int x = west + random.nextInt(east - west), z = north + random.nextInt(south - north);
		return new int[] { x, z, x + random.nextInt(size), z + random.nextInt(size) };
	}

	private static boolean within(int[][] patches, int x, int z) {
		for (int[] patch : patches) if (x >= patch[0] && x <= patch[2] && z >= patch[1] && z <= patch[3]) return true;
		return false;
	}

	/** The source tops of the whole fixture by the rule alone, on a square of twice WHOLE from (-WHOLE, -WHOLE), row after row. */
	private static int[] flood(River river) {
		int side = 2 * WHOLE;
		int[] top = new int[side * side], bed = new int[side * side], source = new int[side * side];
		for (int i = 0; i < top.length; i++) {
			top[i] = river.top(i % side - WHOLE, i / side - WHOLE);
			bed[i] = river.bed(i % side - WHOLE, i / side - WHOLE);
		}
		int[] sides = { -1, 1, -side, side };
		ArrayDeque<Integer> open = new ArrayDeque<>();
		for (int i = 0; i < top.length; i++) {
			if (top[i] == DRY) continue;
			boolean still = true;
			for (int n : sides) still &= top[i + n] == DRY || top[i + n] >= top[i];
			source[i] = still ? top[i] : bed[i];
			open.add(i);
		}
		while (!open.isEmpty()) {
			int i = open.poll();
			for (;;) {
				int y = source[i] + 1, beside = 0;
				for (int n : sides) if (top[i + n] != DRY && bed[i + n] < y && source[i + n] >= y) beside++;
				if (beside < 2) break;
				source[i] = y;
				for (int n : sides) if (top[i + n] != DRY) open.add(i + n);
			}
		}
		return source;
	}

	/** The first column of a chunk's plan whose sources are not those of the whole flood, or null. */
	private static String missing(River river, int[] whole, int minX, int minZ) {
		for (Lines lines : Lines.values()) {
			WaterPlan plan = plan(river, lines, minX, minZ, FluvialWaterPlanner.Freezer.NEVER);
			for (int i = 0; i < WaterPlan.COLUMNS; i++) {
				int x = minX + i % 16, z = minZ + i / 16;
				if (river.top(x, z) == DRY) continue;
				int expected = whole[x + WHOLE + (z + WHOLE) * 2 * WHOLE];
				// A lip that nothing feeds runs dry and has no bed to compare.
				int actual = plan.hasWater(i) ? sources(plan, i) : river.bed(x, z);
				if (actual != expected) return x + ", " + z + " whole " + expected + " planned " + actual + " with lines " + lines;
			}
		}
		return null;
	}

	@Test
	void everyChunkPlansTheFloodOfTheWholeRiverWhateverItsStepsLookLike() {
		int worlds = 0, plans = 0, differing = 0;
		String first = null;
		for (int seed = 0; seed < 150; seed++) {
			River river = random(seed);
			int[] whole = flood(river);
			int before = differing;
			for (int chunk = 0; chunk < 4; chunk++) {
				String missing = missing(river, whole, 16 * (chunk & 1), 16 * (chunk >> 1));
				plans++;
				if (missing == null) continue;
				differing++;
				if (first == null) first = "seed " + seed + " at " + missing;
			}
			if (differing > before) worlds++;
		}
		assertEquals(0, differing, differing + " of " + plans + " plans in " + worlds + " rivers miss a source, first " + first);
	}
}
