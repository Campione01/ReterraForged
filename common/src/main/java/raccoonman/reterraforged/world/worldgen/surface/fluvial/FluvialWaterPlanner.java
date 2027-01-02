package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Role;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;

/**
 * Plans the fluvial water of one chunk using the game's fluid rules. Where the REALISTIC snow policy keeps a settled ice cap
 * liquid, placement restores the source at that position and normal fluid ticks resume from it.
 *
 * The planned columns come from the overlay ({@link WaterSurfaceResolver}): a bed and a top water block per wetted column. A
 * column is STILL unless a 4-neighbour holds lower water; then it is EDGE for a one-block step and WATERFALL for more (the type
 * only names the step; the blocks come from the settle). The halo of {@link #SETTLE_RADIUS} blocks around the chunk is settled by
 * {@link FluvialWaterSettler}: still water is source water, the water of a column above a lower neighbour is flowing or falling
 * water as the game computes it, a step of two or more blocks gets a fall in the lower column up to the lip, the infinite-source
 * rule converts what it converts, and an exposed source top freezes where the game freezes it (the caller's {@link Freezer}).
 *
 * Sealing: every dry column next to water is solid from the lowest neighbouring water block to the highest neighbouring settled
 * water block. Older rills retain one extra block of freeboard. At a tagged plunge the dry bank bounds the pool,
 * leaving the descending sheet open above its bank. A water column is sealed from the lowest
 * neighbouring water block up to its own bed (which includes plugging its bed). Placement fills air in these ranges.
 *
 * Infinite-source floods: where water spills one level over lower water, the game turns the spill into sources wherever it lies
 * between two sources, and every new source can make the next one, so a flood runs along a whole step line however far it goes.
 * Such a flood never leaves the bounding box of the columns that border lower water at its level (a block between two sources has
 * one inside that box on each side). The step lines near the chunk are traced in full, the flood each box can hold is worked out
 * on the planned tops, and the settle reaches beyond its halo as far as those floods ({@link #FLOOD_REACH} at most). Every chunk
 * then plans the whole flood of each step line it touches, and two chunks plan the same blocks where they meet. In a broad river
 * a step can be wider than that and lie wholly outside the halo of a chunk it floods. There {@link BroadFlood} says how far a flood
 * runs and which steps count, and the settle is given its sources instead of a wider square. Only where the flood hangs on a lip that
 * can run dry beside ice does the settle reach over all of it.
 *
 * Cascades: a column above a lower neighbour holds only the water its higher neighbours feed it (every fall resets the amount), so
 * on a steep reach where nearly every column steps down the supply comes from the still water at the reach's head, however far up
 * it lies. The settle's square would cut such a reach and drain everything below the cut. The supply of every stepping column of
 * the chunk and its ring is traced up to the still columns it ends at, and the settle reaches as far as that
 * ({@link #CASCADE_REACH} at most).
 *
 * Supply: a drawn channel carries water along its whole length, so the water columns on the edge of the settle's square are fed
 * water, not dry ground ({@link #supply}): where a cascade's trace is cut at its bound, the reach below the cut still gets its
 * water, and whether it is wet does not depend on how far the square reaches. Where the game freezes still water one block deep
 * that feeds a step, that water is planned one block deeper, so a source stays under the ice and the supply passes the frozen
 * spot; a cold cascade is then wet or dry alike in every chunk.
 *
 * The plan depends only on the water columns of the halo, whose beds and tops the overlay sets absolutely, so it is the same
 * whether a halo cell came from a cached tile or from the uncached path. Floors of dry columns are never read.
 */
public final class FluvialWaterPlanner {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	public static final int CHUNK_SIZE = WaterPlan.CHUNK_SIZE;
	/** The ring of one column the carver shield reads. */
	public static final int HALO_SIZE = CHUNK_SIZE + 2;
	/**
	 * Blocks of halo the water settle sees on each side of the chunk at least: the reach of flowing water (7 blocks from a source)
	 * and of falls, checked against a halo of 32 on the fixture and the real island; a radius of 8 failed it. Floods reach further
	 * (see the class comment).
	 */
	public static final int SETTLE_RADIUS = 16;
	/** The farthest the settle reaches beyond the chunk to take in a flood outside broad rivers; a longer step line is cut there. */
	static final int FLOOD_REACH = 64;
	/** Blocks around a flood's box the settle also sees: what decides the sources on its upper side and the water it feeds. */
	static final int FLOOD_MARGIN = 8;
	/** The farthest the settle reaches beyond the chunk to take in a cascade's supply; a supply traced further is cut there. */
	static final int CASCADE_REACH = 64;
	/** Blocks around a cascade's traced supply the settle also sees. */
	static final int CASCADE_MARGIN = 2;

	private FluvialWaterPlanner() {
	}


	/** The cell at a block column; the planner reads it before the next call, so one scratch cell may be reused. */
	@FunctionalInterface
	public interface ColumnSampler {
		Cell sample(int blockX, int blockZ);

		/** The rivers behind the columns, or null where nothing but the columns is known: then no river is looked for. */
		default @Nullable Rivers rivers() {
			return null;
		}
	}

	/** What the stored lines of the rivers tell without a column being read. */
	@FunctionalInterface
	public interface Rivers {
		/**
		 * The highest top block that moving water of the landmass at column (x, z) can have in a box (minX, minZ, maxX, maxZ), both ends
		 * included. {@link WaterSurfaceResolver#NO_WATER} where none can stand, Integer.MAX_VALUE where it could be any.
		 *
		 * @param broad only rivers whose columns are {@link Column#broad()}
		 */
		int highest(int x, int z, int[] box, boolean broad);
	}

	/** Temperature-only settlement and the final eligibility of its ice caps. */
	@FunctionalInterface
	public interface Freezer {
		Freezer NEVER = (x, y, z) -> false;

		boolean freezes(int x, int y, int z);

		default boolean keepsIce(int x, int y, int z, byte landform, @Nullable Biome lakeLandBiome) {
			return true;
		}
	}

	public static WaterPlan plan(Levels levels, ColumnSampler sampler, int minBlockX, int minBlockZ) {
		return plan(levels, sampler, minBlockX, minBlockZ, Freezer.NEVER);
	}

	public static WaterPlan plan(Levels levels, ColumnSampler sampler, int minBlockX, int minBlockZ, Freezer freezer) {
		return plan(levels, sampler, minBlockX, minBlockZ, freezer, SETTLE_RADIUS);
	}

	static WaterPlan plan(Levels levels, ColumnSampler sampler, int minBlockX, int minBlockZ, Freezer freezer, int radius) {
		return plan(levels, sampler, minBlockX, minBlockZ, freezer, radius, true);
	}

	static WaterPlan plan(Levels levels, ColumnSampler sampler, int minBlockX, int minBlockZ, Freezer freezer, int radius, boolean floods) {
		return plan(levels, sampler, minBlockX, minBlockZ, freezer, radius, floods, null);
	}

	private static long arrayBytes(long payload) {
		return Math.addExact(32L, Math.addExact(payload, 15L) & ~15L);
	}

	// Every settled set, frontier and sampled column is local to one chunk.
	private static final int SUPPORT = TrialFlood.EDGE + 2;
	private static final int SETTLE_SIDE = CHUNK_SIZE + 2 * Math.max(FLOOD_REACH, CASCADE_REACH) + 2;

	/**
	 * Trial readers have only lattice lakes. Each top is the rounded level of
	 * one of the four lakeWet corners. No assumption about vertical range is needed.
	 * A 162-wide interval acquires at most four extra cell widths from float
	 * rounding if the largest float step is <= 4s, plus the two end corners and
	 * one for inverse-spacing rounding. If larger, consecutive distinct rounded
	 * positions are > 2s apart (at most one exponent boundary in that interval),
	 * each using at most two corners. At int wrap the step is >= 128 on both ends.
	 */
	public static long aprioriTrialFluidBytes(int width, int height, int spacing) {
		if (width <= 0 || height <= 0 || spacing <= 0) throw new IllegalArgumentException("invalid trial lattice");
		int axis = Math.ceilDiv(SUPPORT, spacing) + 8;
		int levels = Math.min(SUPPORT * SUPPORT, Math.min(width, axis) * Math.min(height, axis));
		return actualTrialFluidBytes(levels + 2);
	}

	/** Upper bound at the current number of distinct low-word partitions. Includes
	 * the other completed trial plan and one active planner. No fluid profiles are copied. */
	public static long actualTrialFluidBytes(int partitions) {
		if (partitions < 0 || partitions > SUPPORT * SUPPORT + 2) throw new IllegalArgumentException("invalid level bands");
		int columns = SUPPORT * SUPPORT;
		int area = SETTLE_SIDE * SETTLE_SIDE;
		int halo = CHUNK_SIZE + 2 * SETTLE_RADIUS + 2;
		long cache = 128 + arrayBytes(8L * halo * halo) + arrayBytes(8L * columns) + 48L * columns;
		long flow = 2 * arrayBytes(4L * area) + arrayBytes(area)
			+ FluvialWaterSettler.aprioriTrialBytes(area) + FluvialWaterSettler.WarmRing.bytes(area);
		long cascade = arrayBytes(4L * TrialFlood.SQUARE) + arrayBytes(TrialFlood.SQUARE);
		long flood = TrialFlood.peakBytes(partitions);
		// Reach, bounds, feed scratch and the fixed number of loop locals.
		return Math.addExact(2048 + cache + 2 * WaterPlan.aprioriTrialBytes(), Math.max(flood, Math.max(flow, cascade)));
	}

	/** Warm, pre-rill Q4 trial only. The ordinary placement and final reader keep
	 * their original freezer, profile and rill semantics. */
	public static WaterPlan planTrial(Levels levels, ColumnSampler sampler, int minBlockX, int minBlockZ,
			java.util.function.LongConsumer grant) {
		grant.accept(actualTrialFluidBytes(0));
		return plan(levels, sampler, minBlockX, minBlockZ, Freezer.NEVER, SETTLE_RADIUS, true, grant);
	}

	private static WaterPlan plan(Levels levels, ColumnSampler sampler, int minBlockX, int minBlockZ, Freezer freezer,
			int radius, boolean floods, java.util.function.LongConsumer grant) {
		boolean trial = grant != null;
		Columns columns = new Columns(levels, sampler, minBlockX - radius - 1, minBlockZ - radius - 1, CHUNK_SIZE + 2 * radius + 2, trial);
		WaterPlan plan = new WaterPlan(minBlockX, minBlockZ, trial);
		if (!columns.anyWater) {
			return plan;
		}
		// West, north, east and south: blocks beyond the chunk the settle sees. One more ring than that is read only for its planned
		// tops (FluvialWaterSettler).
		int[] reach = trial ? trialReach(columns, minBlockX, minBlockZ, grant)
			: floods ? floodReach(columns, minBlockX, minBlockZ, radius) : new int[] { radius, radius, radius, radius };
		// The flood of a broad river is worked out on its own, so the settle need not follow it.
		int[] flooding = reach;
		if (columns.steps != null) reach = new int[] { radius, radius, radius, radius };
		if (trial) {
			trialCascadeReach(columns, minBlockX, minBlockZ, reach);
		} else if (floods) {
			cascadeReach(columns, minBlockX, minBlockZ, reach);
		}
		// The original CREEK companion promises a liquid path. Tarn reaches use the supplied freezer.
		Freezer settlement = FluvialFreezePolicy.settlement(columns, freezer);
		BroadFlood flood = null;
		if (columns.steps != null) {
			for (int side = 0; side < 4; side++) flooding[side] = Math.max(flooding[side], reach[side]);
			flood = BroadFlood.around(columns, settlement, minBlockX, minBlockZ, flooding, reach);
			reach = flood.reach();
		}
		int sizeX = CHUNK_SIZE + reach[0] + reach[2] + 2, sizeZ = CHUNK_SIZE + reach[1] + reach[3] + 2;
		int originX = minBlockX - reach[0] - 1, originZ = minBlockZ - reach[1] - 1;
		int[] bed = new int[sizeX * sizeZ];
		int[] surface = new int[sizeX * sizeZ];
		byte[] landform = new byte[sizeX * sizeZ];
		boolean hasRills = false;
		for (int z = 0; z < sizeZ; z++) {
			for (int x = 0; x < sizeX; x++) {
				int index = x + z * sizeX;
				int top = columns.top(originX + x, originZ + z);
				surface[index] = top;
				if (top != WaterSurfaceResolver.NO_WATER) {
					bed[index] = columns.bed(originX + x, originZ + z);
					landform[index] = columns.landform(originX + x, originZ + z);
					hasRills |= landform[index] == FluvialLandform.RILL;
				}
			}
		}
		boolean[] lakeFed = hasRills ? new boolean[bed.length] : null;
		if (lakeFed != null) {
			for (int i = 0; i < lakeFed.length; i++) {
				if (landform[i] == FluvialLandform.RILL) {
					lakeFed[i] = columns.lakeFeedsRill(originX + i % sizeX, originZ + i / sizeX);
				}
			}
		}
		// A channel column that drains completely beside the ice of a frozen pool is planned one block deeper and the halo settled
		// again: its bed block becomes water the pool's source under the ice feeds, so a shallow steep reach stays liquid where the
		// game freezes the pool above it.
		FluvialWaterSettler.Freezer freezes = settlement::freezes;
		int[] flooded = flood == null ? null : flood.sources(originX, originZ, sizeX, sizeZ);
		boolean cut = flood != null && flood.cut();
		FluvialWaterSettler settler;
		if (trial) {
			var ring = new FluvialWaterSettler.WarmRing(bed.length);
			supply(columns, bed, sizeX, sizeZ, originX, originZ, settlement, ring);
			settler = FluvialWaterSettler.trial(sizeX, sizeZ, originX, originZ, bed, surface, ring);
		} else {
			settler = new FluvialWaterSettler(sizeX, sizeZ, originX, originZ, bed, surface,
				supply(columns, bed, sizeX, sizeZ, originX, originZ, settlement), lakeFed, flooded, cut);
		}
		settler.settle(freezes);
		for (int round = 0; !trial && round < 4; round++) {
			boolean deepened = false;
			for (int index = 0; index < sizeX * sizeZ; index++) {
				if (!settler.wet(index) || landform[index] == FluvialLandform.RILL || settler.waterTop(index) != Integer.MIN_VALUE
						|| surface[index] - bed[index] != 1) {
					continue;
				}
				for (int k = 0; k < 4 && surface[index] - bed[index] == 1; k++) {
					int neighbour = settler.neighbour(index, k);
					if (neighbour >= 0 && settler.get(neighbour, surface[index]) == FluvialWaterSettler.ICE) {
						bed[index]--;
						deepened = true;
					}
				}
			}
			if (!deepened) {
				break;
			}
			settler = new FluvialWaterSettler(sizeX, sizeZ, originX, originZ, bed, surface,
				supply(columns, bed, sizeX, sizeZ, originX, originZ, settlement), lakeFed, flooded, cut);
			settler.settle(freezes);
		}
		if (hasRills) {
			repairUnfedRills(settler, freezes, columns, landform, sizeX, sizeZ, originX, originZ, minBlockX, minBlockZ);
		}
		BrookPools pools = null;
		for (int z = 0; z < CHUNK_SIZE; z++) {
			for (int x = 0; x < CHUNK_SIZE; x++) {
				int index = (x + reach[0] + 1) + (z + reach[1] + 1) * sizeX;
				int column = WaterPlan.column(x, z);
				int top = surface[index] == WaterSurfaceResolver.NO_WATER ? Integer.MIN_VALUE : settledTop(settler, columns, landform, index, originX, originZ, sizeX);
				int lowestBottom = Integer.MAX_VALUE, highestTop = Integer.MIN_VALUE, lowestSurface = Integer.MAX_VALUE;
				for (int k = 0; k < 4; k++) {
					int neighbour = settler.neighbour(index, k);
					if (neighbour < 0 || surface[neighbour] == WaterSurfaceResolver.NO_WATER) {
						continue;
					}
					lowestSurface = Math.min(lowestSurface, surface[neighbour]);
					int adjacent = settledTop(settler, columns, landform, neighbour, originX, originZ, sizeX);
					if (adjacent != Integer.MIN_VALUE) {
						lowestBottom = Math.min(lowestBottom, bed[neighbour] + 1);
						if (surface[index] == WaterSurfaceResolver.NO_WATER && landform[neighbour] == FluvialLandform.RILL) {
							Column side = columns.at(originX + neighbour % sizeX, originZ + neighbour / sizeX);
							if (side.landform == FluvialLandform.RILL) adjacent = (side.role == Role.PLUNGE ? side.top : adjacent) + 1;
						}
						highestTop = Math.max(highestTop, adjacent);
					}
				}
				boolean rill = landform[index] == FluvialLandform.RILL;
				if (top != Integer.MIN_VALUE) {
					int drop = lowestSurface == Integer.MAX_VALUE ? 0 : Math.max(0, surface[index] - lowestSurface);
					WaterColumnType type = drop == 0 ? WaterColumnType.STILL : drop == 1 ? WaterColumnType.EDGE : WaterColumnType.WATERFALL;
					if (trial) {
						plan.setWater(column, bed[index], surface[index], landform[index], type);
						plan.trialProfile(column, settler.sourceTop(index), top, settler.tip(index));
						plan.setSeal(column, Math.min(bed[index], lowestBottom), bed[index]);
						continue;
					}
					byte[] profile = new byte[top - bed[index]];
					for (int y = bed[index] + 1; y <= top; y++) {
						profile[y - bed[index] - 1] = settler.get(index, y);
					}
					// Flowing water can later become a source, so keep the same weather decision at its generated top.
					int last = profile.length - 1;
					boolean iceCap = profile[last] == WaterPlan.ICE;
					int blockX = minBlockX + x, blockZ = minBlockZ + z;
					Column sampled = columns.at(blockX, blockZ);
					boolean open = sampled.noIce(columns, blockX, blockZ);
					if (rill && sampled.legacyRill()) {
						plan.keepLiquid(column);
					} else if (!rill && (open || iceCap || freezer.freezes(blockX, top, blockZ))) {
						// Only the exposed, settled source may change. Keep the falling sheet and its supply.
						boolean brook = levels.riverFaceCover && sampled.brook() && (iceCap || profile[last] == WaterPlan.SOURCE)
							&& FluvialFreezePolicy.keepsChannelIce(true, top, columns, blockX, blockZ);
						boolean snow = !open && (brook || iceCap || !sampled.riverSurface())
							&& freezer.keepsIce(blockX, top, blockZ, landform[index], sampled.lakeLandBiome());
						if (snow && brook) {
							if (pools == null) pools = new BrookPools(columns, minBlockX, minBlockZ);
							profile[last] = pools.cap(blockX, blockZ, sampled, profile[last], last == 0);
						}
						if (!snow || sampled.riverSurface() && profile[last] != WaterPlan.ICE) {
							plan.keepLiquid(column);
							if (profile[last] == WaterPlan.ICE) {
								profile[last] = last == 0 ? WaterPlan.SOURCE_OVER_UNCHANGED_BED : WaterPlan.SOURCE;
							}
						}
					}
					plan.setWater(column, bed[index], surface[index], landform[index], type);
					plan.setProfile(column, profile);
					plan.setSeal(column, Math.min(bed[index], lowestBottom), bed[index]);
				} else if (highestTop != Integer.MIN_VALUE && surface[index] == WaterSurfaceResolver.NO_WATER) {
					plan.setSeal(column, lowestBottom, highestTop);
				} else if (highestTop != Integer.MIN_VALUE && surface[index] == bed[index]) {
					// Gravel at the bank that the running water does not reach belongs to the bank.
					plan.setDrySeal(column, Math.min(lowestBottom, highestTop), highestTop, landform[index]);
				} else if (landform[index] == FluvialLandform.CHANNEL && lowestBottom <= bed[index]
						&& columns.at(minBlockX + x, minBlockZ + z).openChannel()) {
					// A drained lip can still be the wall of the lower pool. Leave the space above its bed open.
					plan.setDrySeal(column, lowestBottom, Math.min(highestTop, bed[index]), FluvialLandform.CHANNEL);
				}
			}
		}
		return plan;
	}

	// A frozen cap or high fluid left over a dry interval is not a continuous sheet.
	// The placed profile must never translate that dry interval into falling water.
	private static int settledTop(FluvialWaterSettler settler, Columns columns, byte[] landform, int index, int originX, int originZ, int sizeX) {
		if (landform[index] == FluvialLandform.RILL && !columns.at(originX + index % sizeX, originZ + index / sizeX).legacyRill()) {
			return settler.contiguousWaterTop(index);
		}
		return settler.waterTop(index);
	}

	// Legacy rills restore the lowest water block. A tarn fall must get its water from above.
	private static void repairUnfedRills(FluvialWaterSettler settler, FluvialWaterSettler.Freezer freezer, Columns columns, byte[] landform,
		int sizeX, int sizeZ, int originX, int originZ, int minBlockX, int minBlockZ) {
		boolean repaired = false;
		int localRepairs = 0;
		int firstX = 0, firstZ = 0;
		for (int z = 1; z < sizeZ - 1; z++) {
			for (int x = 1; x < sizeX - 1; x++) {
				int i = x + z * sizeX;
				if (landform[i] != FluvialLandform.RILL || settler.waterTop(i) != Integer.MIN_VALUE || !columns.at(originX + x, originZ + z).legacyRill()) {
					continue;
				}
				settler.addSourceAtBed(i);
				repaired = true;
				int localX = originX + x - minBlockX, localZ = originZ + z - minBlockZ;
				if (localX >= 0 && localZ >= 0 && localX < CHUNK_SIZE && localZ < CHUNK_SIZE) {
					if (localRepairs++ == 0) {
						firstX = originX + x;
						firstZ = originZ + z;
					}
				}
			}
		}
		if (repaired) {
			settler.settle(freezer);
		}
		if (localRepairs > 0) {
			LOGGER.warn("REALISTIC water at chunk origin {}, {} needed {} rill bed sources, first at {}, {}",
				minBlockX, minBlockZ, localRepairs, firstX, firstZ);
		}
	}

	/**
	 * The settle's reach beyond the chunk (west, north, east, south): at least {@code radius}, and on each side as far as every flood
	 * a step line's box can hold ({@link #flood}) that comes within {@link #FLOOD_MARGIN} of the chunk, plus that margin, up to
	 * {@link #FLOOD_REACH}.
	 * <p>
	 * At a level y the step line is the set of water columns whose top is at least y beside a water column whose top is below y.
	 * Only water at y over lower water can become a source there, and it needs two horizontal neighbours with sources at y; the
	 * columns whose top is at least y hold every source at y the flood starts from, and a block outside the box of the step line has
	 * at most one neighbour inside it, so the flood stays inside the box. Step lines are traced from every one of their columns in
	 * the halo, through 8-neighbours at the same level, and lines whose boxes come within two blocks of each other (one block can
	 * then touch both floods) count as one.
	 * <p>
	 * At a broad river the reach goes as far as a flood can run ({@link BroadFlood#REACH}), step lines outside the halo are looked
	 * for wherever a flood could still come in from them, and all of them are kept in {@link Columns#steps}.
	 */
	static int[] floodReach(Columns columns, int minBlockX, int minBlockZ, int radius) {
		return floodReach(columns, minBlockX, minBlockZ, radius, false);
	}

	/** @param known whether the columns read before tell if a broad river has a part in the floods here */
	private static int[] floodReach(Columns columns, int minBlockX, int minBlockZ, int radius, boolean known) {
		int[] reach = { radius, radius, radius, radius };
		int maxBlockX = minBlockX + CHUNK_SIZE - 1, maxBlockZ = minBlockZ + CHUNK_SIZE - 1;
		// The columns of the halo above lower water or gravel: x, z, the lowest level of their step and the highest.
		List<int[]> above = new ArrayList<>();
		int x0 = columns.originX + 1, z0 = columns.originZ + 1, x1 = columns.originX + columns.size - 2, z1 = columns.originZ + columns.size - 2;
		for (int z = z0; z <= z1; z++) {
			for (int x = x0; x <= x1; x++) {
				int top = columns.top(x, z);
				if (top == WaterSurfaceResolver.NO_WATER) {
					continue;
				}
				int lowest = columns.lowestNeighbourTop(x, z, true);
				if (lowest < top) {
					above.add(new int[] { x, z, lowest + 1, top });
				}
			}
		}
		Map<Integer, List<int[]>> boxes = new TreeMap<>();
		boolean broad = known ? columns.broad : BroadSteps.concern(columns, above, minBlockX, minBlockZ);
		BroadSteps steps = broad ? new BroadSteps(columns, boxes, minBlockX, minBlockZ) : null;
		int farthest = steps == null ? FLOOD_REACH : BroadFlood.REACH, limit = steps == null ? FLOOD_REACH + FLOOD_MARGIN : BroadFlood.REACH;
		Bounds bounds = new Bounds(minBlockX - limit, minBlockZ - limit, maxBlockX + limit, maxBlockZ + limit);
		Set<Long> seen = new HashSet<>();
		for (int[] step : above) {
			for (int y = step[2]; y <= step[3]; y++) {
				if (seen.add(key(step[0], y, step[1], minBlockX, minBlockZ))) {
					boxes.computeIfAbsent(y, k -> new ArrayList<>()).add(trace(columns, step[0], y, step[1], minBlockX, minBlockZ, bounds, seen));
				}
			}
		}
		if (steps != null) steps.addOpenLevels();
		for (Map.Entry<Integer, List<int[]>> level : boxes.entrySet()) {
			int y = level.getKey();
			List<int[]> merged = merge(level.getValue());
			// A line beyond the halo whose box comes within two blocks of a found one joins it: look for its columns around each box.
			for (boolean grown = true; grown;) {
				grown = false;
				for (int[] box : List.copyOf(merged)) {
					for (int z = Math.max(bounds.minZ, box[1] - 2); z <= Math.min(bounds.maxZ, box[3] + 2); z++) {
						for (int x = Math.max(bounds.minX, box[0] - 2); x <= Math.min(bounds.maxX, box[2] + 2); x++) {
							if (onStep(columns, x, y, z) && seen.add(key(x, y, z, minBlockX, minBlockZ))) {
								merged.add(trace(columns, x, y, z, minBlockX, minBlockZ, bounds, seen));
								grown = true;
							}
						}
					}
				}
				if (steps != null && !grown) {
					for (int[] step : steps.beyond(merged, y)) {
						if (seen.add(key(step[0], y, step[1], minBlockX, minBlockZ))) {
							merged.add(trace(columns, step[0], y, step[1], minBlockX, minBlockZ, bounds, seen));
							grown = true;
						}
					}
				}
				merged = merge(merged);
			}
			level.setValue(merged);
			for (int[] line : merged) {
				int[] box = steps == null ? flood(columns, y, line) : steps.flood(y, line);
				if (box == null || box[0] - FLOOD_MARGIN > maxBlockX || box[2] + FLOOD_MARGIN < minBlockX || box[1] - FLOOD_MARGIN > maxBlockZ
					|| box[3] + FLOOD_MARGIN < minBlockZ) {
					continue;
				}
				reach[0] = Math.max(reach[0], Math.min(farthest, minBlockX - box[0] + FLOOD_MARGIN));
				reach[1] = Math.max(reach[1], Math.min(farthest, minBlockZ - box[1] + FLOOD_MARGIN));
				reach[2] = Math.max(reach[2], Math.min(farthest, box[2] + FLOOD_MARGIN - maxBlockX));
				reach[3] = Math.max(reach[3], Math.min(farthest, box[3] + FLOOD_MARGIN - maxBlockZ));
			}
		}
		// A line of another water can lead on to a broad river. And one that was looked for may have no part in any flood here, or the land
		// is old and has none: then the chunk plans as if nobody had asked.
		if (broad != columns.broad) return floodReach(columns, minBlockX, minBlockZ, radius, true);
		if (steps != null && steps.highest != Integer.MIN_VALUE) columns.steps = steps;
		return reach;
	}

	/**
	 * Widens the settle's reach (west, north, east, south) to the supply of the chunk's cascades: from every column of the chunk and
	 * its ring that holds water above a lower neighbour, the water columns that can feed it, through columns that step down
	 * themselves to neighbours whose top is at least as high; a still column is a source and ends the trace there. Each side reaches
	 * the traced columns plus {@link #CASCADE_MARGIN}, up to {@link #CASCADE_REACH}; columns beyond that are not traced.
	 */
	static void cascadeReach(Columns columns, int minBlockX, int minBlockZ, int[] reach) {
		int maxBlockX = minBlockX + CHUNK_SIZE - 1, maxBlockZ = minBlockZ + CHUNK_SIZE - 1;
		int limit = CASCADE_REACH - CASCADE_MARGIN;
		Bounds bounds = new Bounds(minBlockX - limit, minBlockZ - limit, maxBlockX + limit, maxBlockZ + limit);
		Set<Long> seen = new HashSet<>();
		ArrayDeque<int[]> queue = new ArrayDeque<>();
		for (int z = minBlockZ - 1; z <= maxBlockZ + 1; z++) {
			for (int x = minBlockX - 1; x <= maxBlockX + 1; x++) {
				int top = columns.top(x, z);
				if (top != WaterSurfaceResolver.NO_WATER && columns.lowestNeighbourTop(x, z) < top) {
					seen.add(key(x, 0, z, minBlockX, minBlockZ));
					queue.add(new int[] { x, z });
				}
			}
		}
		int[] box = { minBlockX, minBlockZ, maxBlockX, maxBlockZ };
		while (!queue.isEmpty()) {
			int[] at = queue.poll();
			int top = columns.top(at[0], at[1]);
			box[0] = Math.min(box[0], at[0]);
			box[1] = Math.min(box[1], at[1]);
			box[2] = Math.max(box[2], at[0]);
			box[3] = Math.max(box[3], at[1]);
			if (columns.lowestNeighbourTop(at[0], at[1]) >= top) {
				continue;
			}
			for (int k = 0; k < 4; k++) {
				int nx = at[0] + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = at[1] + (k == 2 ? -1 : k == 3 ? 1 : 0);
				int neighbour = columns.top(nx, nz);
				if (neighbour != WaterSurfaceResolver.NO_WATER && neighbour >= top && bounds.contains(nx, nz) && seen.add(key(nx, 0, nz, minBlockX, minBlockZ))) {
					queue.add(new int[] { nx, nz });
				}
			}
		}
		reach[0] = Math.max(reach[0], Math.min(CASCADE_REACH, minBlockX - box[0] + CASCADE_MARGIN));
		reach[1] = Math.max(reach[1], Math.min(CASCADE_REACH, minBlockZ - box[1] + CASCADE_MARGIN));
		reach[2] = Math.max(reach[2], Math.min(CASCADE_REACH, box[2] + CASCADE_MARGIN - maxBlockX));
		reach[3] = Math.max(reach[3], Math.min(CASCADE_REACH, box[3] + CASCADE_MARGIN - maxBlockZ));
	}

	// Only Q4 trials reserve the full visited square and FIFO in actualTrialFluidBytes.
	private static void trialCascadeReach(Columns columns, int minBlockX, int minBlockZ, int[] reach) {
		int maxBlockX = minBlockX + CHUNK_SIZE - 1, maxBlockZ = minBlockZ + CHUNK_SIZE - 1;
		int limit = CASCADE_REACH - CASCADE_MARGIN;
		Bounds bounds = new Bounds(minBlockX - limit, minBlockZ - limit, maxBlockX + limit, maxBlockZ + limit);
		int width = CHUNK_SIZE + 2 * limit;
		boolean[] seen = null;
		int[] queue = null;
		int head = 0, tail = 0;
		for (int z = minBlockZ - 1; z <= maxBlockZ + 1; z++) {
			for (int x = minBlockX - 1; x <= maxBlockX + 1; x++) {
				int top = columns.top(x, z);
				if (top != WaterSurfaceResolver.NO_WATER && columns.lowestNeighbourTop(x, z) < top) {
					if (seen == null) {
						seen = new boolean[width * width];
						queue = new int[width * width];
					}
					int index = (x - bounds.minX) + width * (z - bounds.minZ);
					seen[index] = true;
					queue[tail++] = index;
				}
			}
		}
		int[] box = { minBlockX, minBlockZ, maxBlockX, maxBlockZ };
		while (head < tail) {
			int index = queue[head++];
			int x = bounds.minX + index % width, z = bounds.minZ + index / width;
			int top = columns.top(x, z);
			box[0] = Math.min(box[0], x);
			box[1] = Math.min(box[1], z);
			box[2] = Math.max(box[2], x);
			box[3] = Math.max(box[3], z);
			if (columns.lowestNeighbourTop(x, z) >= top) {
				continue;
			}
			for (int k = 0; k < 4; k++) {
				int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);
				int neighbour = columns.top(nx, nz);
				if (neighbour != WaterSurfaceResolver.NO_WATER && neighbour >= top && bounds.contains(nx, nz)) {
					int next = (nx - bounds.minX) + width * (nz - bounds.minZ);
					if (seen[next]) continue;
					seen[next] = true;
					queue[tail++] = next;
				}
			}
		}
		reach[0] = Math.max(reach[0], Math.min(CASCADE_REACH, minBlockX - box[0] + CASCADE_MARGIN));
		reach[1] = Math.max(reach[1], Math.min(CASCADE_REACH, minBlockZ - box[1] + CASCADE_MARGIN));
		reach[2] = Math.max(reach[2], Math.min(CASCADE_REACH, box[2] + CASCADE_MARGIN - maxBlockX));
		reach[3] = Math.max(reach[3], Math.min(CASCADE_REACH, box[3] + CASCADE_MARGIN - maxBlockZ));
	}

	/**
	 * The water the channel brings into the settle's square: what the outermost ring of the square holds (null where it is solid
	 * for the settle), and, written into {@code bed}, the still water that must stay liquid for that to hold.
	 * <p>
	 * A drawn channel carries water along its whole length, so a water column at the edge of the square is taken as fed, not dry: a
	 * still column holds sources (its top ice where the game freezes it and nothing runs over it), a column above a lower neighbour
	 * falling water under a top of amount 7, the way every step of a fed reach settles, with the fall from a higher neighbour or the
	 * spill of a one-block-deep higher neighbour on top at amount 6. A column with only lower neighbours and no still one beside it
	 * has nothing feeding it and stays solid. Whether a reach below is wet then no longer depends on how far the square reaches.
	 * <p>
	 * For that to be so in the game, no still water a reach is fed from may freeze solid: a still column one block deep whose top
	 * the game freezes, beside a column of the same top that steps down, is planned one block deeper, so a source stays under its
	 * ice and feeds the step. Both rules read only the planned columns and the freezer, so every chunk takes the same decisions.
	 */
	static byte[][] supply(Columns columns, int[] bed, int sizeX, int sizeZ, int originX, int originZ, Freezer freezer) {
		return supply(columns, bed, sizeX, sizeZ, originX, originZ, freezer, null);
	}

	private static byte[][] supply(Columns columns, int[] bed, int sizeX, int sizeZ, int originX, int originZ, Freezer freezer,
			FluvialWaterSettler.WarmRing warm) {
		for (int index = 0; index < sizeX * sizeZ; index++) {
			int x = originX + index % sizeX, z = originZ + index / sizeX;
			if (keepsLiquidUnderIce(columns, x, z, freezer)) {
				bed[index] = Math.min(bed[index], columns.bed(x, z) - 1);
			}
		}
		byte[][] ring = warm == null ? new byte[sizeX * sizeZ][] : null;
		for (int index = 0; index < sizeX * sizeZ; index++) {
			int lx = index % sizeX, lz = index / sizeX;
			if ((lx == 0 || lz == 0 || lx == sizeX - 1 || lz == sizeZ - 1) && columns.top(originX + lx, originZ + lz) != WaterSurfaceResolver.NO_WATER) {
				byte[] blocks = fed(columns, bed, sizeX, sizeZ, originX, originZ, originX + lx, originZ + lz, bed[index], freezer, warm, index);
				if (ring != null) ring[index] = blocks;
			}
		}
		return ring;
	}

	static boolean keepsLiquidUnderIce(Columns columns, int x, int z, Freezer freezer) {
		int top = columns.top(x, z);
		if (top == WaterSurfaceResolver.NO_WATER || columns.bed(x, z) != top - 1 || columns.lowestNeighbourTop(x, z) < top
			|| columns.at(x, z).role != Role.CREEK) {
			return false;
		}
		boolean feedsAStep = false;
		for (int k = 0; k < 4 && !feedsAStep; k++) {
			int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);
			feedsAStep = columns.top(nx, nz) == top && columns.lowestNeighbourTop(nx, nz) < top
				&& columns.at(nx, nz).role == Role.CREEK && !columns.lakeFeedsRill(nx, nz);
		}
		return feedsAStep && freezer.freezes(x, top, z);
	}

	// The blocks of a fed ring column from the block above its bed b (settler codes), or null when nothing feeds it.
	private static byte[] fed(Columns columns, int[] bed, int sizeX, int sizeZ, int originX, int originZ, int x, int z, int b, Freezer freezer,
			FluvialWaterSettler.WarmRing warm, int index) {
		int t = columns.top(x, z);
		boolean still = true, higher = false, spill = false, stillBeside = false;
		int fallTop = Integer.MIN_VALUE;
		int[] tops = new int[4];
		for (int k = 0; k < 4; k++) {
			int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);
			int top = tops[k] = columns.top(nx, nz);
			if (top == WaterSurfaceResolver.NO_WATER || columns.at(nx, nz).gravel()) {
				continue;
			}
			still &= top >= t;
			higher |= top > t;
			if (top >= t + 2) {
				fallTop = Math.max(fallTop, top);
			}
			if (top == t + 1) {
				int lx = nx - originX, lz = nz - originZ;
				spill |= (lx >= 0 && lz >= 0 && lx < sizeX && lz < sizeZ ? bed[lx + lz * sizeX] : columns.bed(nx, nz)) == t;
			}
		}
		still |= columns.lakeFeedsRill(x, z);
		for (int k = 0; k < 4 && !still && !higher && !stillBeside; k++) {
			stillBeside = tops[k] == t && columns.lowestNeighbourTop(x + (k == 0 ? -1 : k == 1 ? 1 : 0), z + (k == 2 ? -1 : k == 3 ? 1 : 0)) >= t;
		}
		if (!still && !higher && !stillBeside) {
			return null;
		}
		int top = fallTop != Integer.MIN_VALUE ? fallTop : spill ? t + 1 : t;
		if (warm != null) {
			byte tip = still && top == t ? FluvialWaterSettler.SOURCE : top > t ? (byte) 7 : (byte) 8;
			warm.put(index, still ? t : b, top, tip);
			return null;
		}
		byte[] blocks = new byte[top - b];
		for (int y = b + 1; y <= top; y++) {
			blocks[y - b - 1] = still && y <= t ? FluvialWaterSettler.SOURCE : y < top ? FluvialWaterSettler.FALLING : top > t ? (byte) 7 : (byte) 8;
		}
		if (still && top == t && freezer.freezes(x, t, z)) {
			blocks[t - b - 1] = FluvialWaterSettler.ICE;
		}
		return blocks;
	}

	/**
	 * The flood a step line's box can hold at level y, with every column whose top is at least y counted as a source: water columns
	 * below y that come to lie between two of them or of each other. Returns the box of the flood and the sources beside it, or
	 * null when nothing floods (a straight line, a convex corner).
	 */
	private static int[] flood(Columns columns, int y, int[] line) {
		return flood(columns, y, line, null);
	}

	private static int[] flood(Columns columns, int y, int[] line, TrialFlood levels) {
		return flood(columns, y, line, levels, new byte[(line[2] - line[0] + 1) * (line[3] - line[1] + 1)]);
	}

	/** @param state one zero for each column of the box, row by row. After the call 1 is a source at y, 2 is lower water that stays */
	static int[] flood(Columns columns, int y, int[] line, TrialFlood levels, byte[] state) {
		int w = line[2] - line[0] + 1, h = line[3] - line[1] + 1;
		// 1: a source at y, 2: water below y that may flood, 0: anything else
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				int top = columns.top(line[0] + x, line[1] + z);
				if (levels != null) levels.observe(top);
				state[x + z * w] = top == WaterSurfaceResolver.NO_WATER ? 0 : top >= y ? (byte) 1 : (byte) 2;
			}
		}
		int[] box = null;
		boolean grown = true;
		// A sweep carries a flood along with it to its end, against it by one column. So each starts at another corner.
		for (int sweep = 0; grown; sweep++) {
			grown = false;
			for (int row = 0; row < h; row++) {
				int z = (sweep & 1) == 0 ? row : h - 1 - row;
				for (int place = 0; place < w; place++) {
					int x = (sweep & 2) == 0 ? place : w - 1 - place;
					if (state[x + z * w] != 2) {
						continue;
					}
					int sources = (x > 0 && state[x - 1 + z * w] == 1 ? 1 : 0) + (x < w - 1 && state[x + 1 + z * w] == 1 ? 1 : 0)
						+ (z > 0 && state[x + (z - 1) * w] == 1 ? 1 : 0) + (z < h - 1 && state[x + (z + 1) * w] == 1 ? 1 : 0);
					if (sources >= 2) {
						state[x + z * w] = 1;
						grown = true;
						int bx = line[0] + x, bz = line[1] + z;
						box = box == null ? new int[] { bx, bz, bx, bz } : new int[] { Math.min(box[0], bx), Math.min(box[1], bz), Math.max(box[2], bx), Math.max(box[3], bz) };
					}
				}
			}
		}
		return box == null ? null : new int[] { box[0] - 1, box[1] - 1, box[2] + 1, box[3] + 1 };
	}

	private record Bounds(int minX, int minZ, int maxX, int maxZ) {
		boolean contains(int x, int z) {
			return x >= this.minX && x <= this.maxX && z >= this.minZ && z <= this.maxZ;
		}
	}

	private static boolean onStep(Columns columns, int x, int y, int z) {
		int top = columns.top(x, z);
		return top != WaterSurfaceResolver.NO_WATER && top >= y && columns.lowestNeighbourTop(x, z, true) < y;
	}

	// The box (minX, minZ, maxX, maxZ) of the step line at level y through (x, z), within the bounds.
	private static int[] trace(Columns columns, int x, int y, int z, int minBlockX, int minBlockZ, Bounds bounds, Set<Long> seen) {
		int[] box = { x, z, x, z };
		ArrayDeque<int[]> queue = new ArrayDeque<>();
		queue.add(new int[] { x, z });
		while (!queue.isEmpty()) {
			int[] at = queue.poll();
			box[0] = Math.min(box[0], at[0]);
			box[1] = Math.min(box[1], at[1]);
			box[2] = Math.max(box[2], at[0]);
			box[3] = Math.max(box[3], at[1]);
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					int nx = at[0] + dx, nz = at[1] + dz;
					if ((dx != 0 || dz != 0) && bounds.contains(nx, nz) && onStep(columns, nx, y, nz) && seen.add(key(nx, y, nz, minBlockX, minBlockZ))) {
						queue.add(new int[] { nx, nz });
					}
				}
			}
		}
		return box;
	}

	// Boxes whose gaps along x and z add up to two or less merged, until none are.
	private static List<int[]> merge(List<int[]> boxes) {
		List<int[]> out = new ArrayList<>(boxes);
		for (boolean merged = true; merged;) {
			merged = false;
			search: for (int i = 0; i < out.size(); i++) {
				for (int j = i + 1; j < out.size(); j++) {
					int[] a = out.get(i), b = out.get(j);
					int gapX = Math.max(0, Math.max(b[0] - a[2], a[0] - b[2])), gapZ = Math.max(0, Math.max(b[1] - a[3], a[1] - b[3]));
					if (gapX + gapZ <= 2) {
						out.set(i, new int[] { Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[2], b[2]), Math.max(a[3], b[3]) });
						out.remove(j);
						merged = true;
						break search;
					}
				}
			}
		}
		return out;
	}

	private static int[] trialReach(Columns columns, int minX, int minZ, java.util.function.LongConsumer grant) {
		int[] reach = { SETTLE_RADIUS, SETTLE_RADIUS, SETTLE_RADIUS, SETTLE_RADIUS };
		TrialFlood trace = null;
		for (int z = columns.originZ + 1; z <= columns.originZ + columns.size - 2; z++) {
			for (int x = columns.originX + 1; x <= columns.originX + columns.size - 2; x++) {
				int top = columns.top(x, z);
				if (top == WaterSurfaceResolver.NO_WATER) continue;
				int lowest = columns.lowestNeighbourTop(x, z);
				if (lowest >= top) continue;
				if (trace == null) trace = new TrialFlood(columns, minX, minZ, grant);
				trace.seed(x, z, lowest, top);
			}
		}
		if (trace != null) {
			trace.finishReach(reach);
			grant.accept(actualTrialFluidBytes(0));
		}
		return reach;
	}

	/**
	 * Warm lake trials have no authored rills or freezing. Flood comparisons use only
	 * top >= y and lowest < y. Up to the next such threshold, every level follows
	 * the same trace. Keep the legacy key's exact high bits, including OR collisions.
	 */
	private static final class TrialFlood {
		static final int LIMIT = FLOOD_REACH + FLOOD_MARGIN;
		static final int EDGE = CHUNK_SIZE + 2 * LIMIT;
		static final int SQUARE = EDGE * EDGE;
		static final int SHIFT = 21, MASK = (1 << SHIFT) - 1, BIAS = 1024;
		// y+1024 can have 2048 different signed high words plus the wrapped last part.
		static final int GROUPS = 2049;
		static final int FIRST_Z = BIAS - LIMIT;
		static final int NEGATIVE = (2048 - FIRST_Z) * EDGE;
		static final int WORDS = Math.ceilDiv(NEGATIVE + 1024, Long.SIZE);

		final Columns columns;
		final int minX, minZ;
		final Bounds bounds;
		final java.util.function.LongConsumer grant;
		final TreeMap<Integer, Band> bands = new TreeMap<>();
		final int[] queue = new int[SQUARE];
		int firstGroup = GROUPS, lastGroup = -1;
		Band current;
		int used, group, y, from, through;

		TrialFlood(Columns columns, int minX, int minZ, java.util.function.LongConsumer grant) {
			this.columns = columns;
			this.minX = minX;
			this.minZ = minZ;
			this.grant = grant;
			this.bounds = new Bounds(minX - LIMIT, minZ - LIMIT, minX + CHUNK_SIZE - 1 + LIMIT, minZ + CHUNK_SIZE - 1 + LIMIT);
		}

		static long peakBytes(int partitions) {
			// For each low word, distinct initial seeds have at most 48 different x values.
			// The key's z word lies in [1008,2047]. A negative key has no x/z bits.
			long seeds = 48L * (2048 - (BIAS - SETTLE_RADIUS)) + 1024;
			// At most one packed box per fresh seed, with a count slot per high
			// word and doubling below twice the number of boxes. Include map entries.
			long band = 48 + arrayBytes(8L * WORDS) + arrayBytes(8L * GROUPS)
				+ 48L * GROUPS + 8L * seeds + 160;
			// One line per fresh visit at this height, 4-int boxes. The two lists
			// can overlap at merge, including old and new backing arrays on growth.
			long merge = 2 * 48L * SQUARE + 4 * arrayBytes(16L * SQUARE) + arrayBytes(SQUARE);
			long scratch = 1024 + arrayBytes(4L * SQUARE) + merge + arrayBytes(4L * (48 * 48 + 1));
			return Math.addExact(scratch, Math.multiplyExact(band, partitions));
		}

		long bytes() {
			long total = 128 + arrayBytes(4L * queue.length);
			for (Band band : bands.values()) total += 160 + band.bytes();
			return total;
		}

		private static final class Band {
			final long[] seen;
			final int[][] boxes;
			int end;

			Band() {
				this.end = MASK;
				this.seen = new long[WORDS];
				this.boxes = new int[GROUPS][];
			}

			Band(Band source) {
				this.end = source.end;
				this.seen = source.seen.clone();
				this.boxes = source.boxes.clone();
				for (int i = 0; i < boxes.length; i++) if (boxes[i] != null) boxes[i] = boxes[i].clone();
			}

			void append(int group, int[] box, Bounds bounds) {
				int[] rows = boxes[group];
				if (rows == null) rows = boxes[group] = new int[2];
				if (rows[0] == rows.length - 1) rows = boxes[group] = java.util.Arrays.copyOf(rows, 2 * rows.length - 1);
				rows[++rows[0]] = (box[0] - bounds.minX) | ((box[1] - bounds.minZ) << 8)
					| ((box[2] - bounds.minX) << 16) | ((box[3] - bounds.minZ) << 24);
			}

			long bytes() {
				long n = 48 + arrayBytes(8L * seen.length) + arrayBytes(8L * boxes.length);
				for (int[] rows : boxes) if (rows != null) n += arrayBytes(4L * rows.length);
				return n;
			}
		}

		// Positive keys retain x and the OR of z+1024 with the high word of y+1024.
		// A negative low int sign-extends over both coordinates. The low 21 bits
		// are implicit in the band. The flood visits only offsets [-72,87].
		private int bit(int x, int z) {
			long k = key(x, y, z, minX, minZ);
			if (k < 0) return NEGATIVE + ((int) (k >>> SHIFT) & 1023);
			return (((int) (k >>> SHIFT) & 2047) - FIRST_Z) * EDGE + (x - bounds.minX);
		}

		private boolean enter(int x, int z) {
			int slot = bit(x, z);
			if ((current.seen[slot >>> 6] & (1L << slot)) != 0) return false;
			current.seen[slot >>> 6] |= 1L << slot;
			queue[used++] = (x - bounds.minX) | ((z - bounds.minZ) << 8);
			return true;
		}

		private Band split(Band left, int start) {
			grant.accept(actualTrialFluidBytes(bands.size() + 1));
			Band right = new Band(left);
			left.end = start - 1;
			bands.put(start, right);
			return right;
		}

		private void begin(Band band, int low, int high, int level) {
			current = band;
			from = low;
			group = high;
			y = level;
			through = band.end;
			used = 0;
		}

		private int finish() {
			if (through < current.end) {
				// The suffix has not run this level yet. Undo just this traversal's
				// new visits there. The initial rectangles have not been appended yet.
				Band right = split(current, through + 1);
				for (int i = 0; i < used; i++) {
					int slot = bit(bounds.minX + (queue[i] & 255), bounds.minZ + (queue[i] >>> 8));
					right.seen[slot >>> 6] &= ~(1L << slot);
				}
			}
			return through - from + 1;
		}

		private void observe(int value) {
			if (value >= y) through = (int) Math.min(through, (long) from + value - y);
		}

		private boolean step(int x, int z) {
			int top = columns.top(x, z);
			if (top == WaterSurfaceResolver.NO_WATER || top < y) return false;
			observe(top);
			int low = columns.lowestNeighbourTop(x, z);
			if (low >= y) observe(low);
			return low < y;
		}

		private int[] trace(int x, int z) {
			int[] box = { x, z, x, z };
			// Earlier traces this level remain in the prefix for split rollback.
			for (int cursor = used - 1; cursor < used; cursor++) {
				int p = queue[cursor];
				int ax = bounds.minX + (p & 255), az = bounds.minZ + (p >>> 8);
				box[0] = Math.min(box[0], ax);
				box[1] = Math.min(box[1], az);
				box[2] = Math.max(box[2], ax);
				box[3] = Math.max(box[3], az);
				for (int dz = -1; dz <= 1; dz++) {
					for (int dx = -1; dx <= 1; dx++) {
						int nx = ax + dx, nz = az + dz;
						if ((dx != 0 || dz != 0) && bounds.contains(nx, nz) && step(nx, nz)) enter(nx, nz);
					}
				}
			}
			return box;
		}

		void seed(int x, int z, int lowest, int top) {
			if (bands.isEmpty()) {
				grant.accept(actualTrialFluidBytes(1));
				bands.put(0, new Band());
			}
			for (long level = (long) lowest + 1; level <= top;) {
				int low = (int) (level + BIAS) & MASK;
				int high = (int) ((level + BIAS) >> SHIFT) + BIAS;
				var entry = bands.floorEntry(low);
				Band band = entry.getKey() == low ? entry.getValue() : split(entry.getValue(), low);
				begin(band, low, high, (int) level);
				if (!enter(x, z)) {
					level += band.end - low + 1;
					continue;
				}
				observe(top);
				int[] box = trace(x, z);
				level += finish();
				band.append(high, box, bounds);
				firstGroup = Math.min(firstGroup, high);
				lastGroup = Math.max(lastGroup, high);
			}
		}

		void finishReach(int[] reach) {
			for (int high = firstGroup; high <= lastGroup; high++) {
				for (int low = 0; low <= MASK;) {
					Band band = bands.get(low);
					int[] list = band.boxes[high];
					if (list != null) {
						begin(band, low, high, ((high - BIAS) << SHIFT) + low - BIAS);
						grow(list, reach);
						finish();
					}
					low = band.end + 1;
				}
			}
		}

		private void grow(int[] rows, int[] reach) {
			int maxX = minX + CHUNK_SIZE - 1, maxZ = minZ + CHUNK_SIZE - 1;
			List<int[]> lines = new ArrayList<>(rows[0]);
			for (int i = 1; i <= rows[0]; i++) {
				int b = rows[i];
				lines.add(new int[]{bounds.minX + (b & 255), bounds.minZ + ((b >>> 8) & 255),
					bounds.minX + ((b >>> 16) & 255), bounds.minZ + (b >>> 24)});
			}
			lines = merge(lines);
			for (boolean grown = true; grown;) {
				grown = false;
				for (int i = 0, end = lines.size(); i < end; i++) {
					int[] box = lines.get(i);
					for (int z = Math.max(bounds.minZ, box[1] - 2); z <= Math.min(bounds.maxZ, box[3] + 2); z++) {
						for (int x = Math.max(bounds.minX, box[0] - 2); x <= Math.min(bounds.maxX, box[2] + 2); x++) {
							if (step(x, z) && enter(x, z)) {
								lines.add(trace(x, z));
								grown = true;
							}
						}
					}
				}
				lines = merge(lines);
			}
			for (int[] line : lines) {
				int[] box = flood(columns, y, line, this);
				if (box == null || box[0] - FLOOD_MARGIN > maxX || box[2] + FLOOD_MARGIN < minX
						|| box[1] - FLOOD_MARGIN > maxZ || box[3] + FLOOD_MARGIN < minZ) continue;
				reach[0] = Math.max(reach[0], Math.min(FLOOD_REACH, minX - box[0] + FLOOD_MARGIN));
				reach[1] = Math.max(reach[1], Math.min(FLOOD_REACH, minZ - box[1] + FLOOD_MARGIN));
				reach[2] = Math.max(reach[2], Math.min(FLOOD_REACH, box[2] - maxX + FLOOD_MARGIN));
				reach[3] = Math.max(reach[3], Math.min(FLOOD_REACH, box[3] - maxZ + FLOOD_MARGIN));
			}
		}
	}

	private static long key(int x, int y, int z, int minBlockX, int minBlockZ) {
		return ((long) (x - minBlockX + 1024) << 42) | ((long) (z - minBlockZ + 1024) << 21) | (y + 1024);
	}

	record Column(int top, int bed, byte landform, @Nullable Biome lakeLandBiome, Role role, byte protection,
			byte reach, boolean smallPool) {
		private static final byte NO_RIVER = -1;
		// The channel floor comes from the stored soft-water rule, even with falls off.
		// Keep it in the spare reach bits, away from the ice protection flags.
		private static final int BROAD = RiverDeposit.LARGE | (ColumnClass.CHANNEL_FLOOR >>> Byte.SIZE);
		private static final Column DRY = new Column(WaterSurfaceResolver.NO_WATER, 0, (byte) 0, null, Role.CREEK, (byte) 0, NO_RIVER, false);

		boolean noIce(Columns columns, int x, int z) {
			if (this.protection != 0) return true;
			// The lake can own the last source of a pool. Only the faces supplying its gravel stay open.
			if (this.landform != FluvialLandform.LAKE) return false;
			for (int k = 0; k < 4; k++) {
				Column face = columns.at(x + (k == 0 ? -1 : k == 1 ? 1 : 0), z + (k == 2 ? -1 : k == 3 ? 1 : 0));
				if (face.gravel() && face.bed == this.top - 1) return true;
			}
			return false;
		}

		boolean openChannel() {
			return (this.protection << Byte.SIZE & ColumnClass.OPEN_WATER) != 0;
		}

		// BrookPools measures straight across a liquid path. Only a mouth ends its width measurement.
		boolean mouthWater() {
			return (this.protection & Cell.MOUTH_WATER) != 0;
		}

		boolean riverSurface() {
			return this.reach != NO_RIVER;
		}

		/**
		 * The gravel of a riffle: a wet column without water of its own, its top is its bed. What runs over it comes from the pool above,
		 * and it is no lower water that this pool would fall into: the pool keeps its sources up to its rim.
		 */
		boolean gravel() {
			return this.top == this.bed;
		}

		/** A river of new land whose floods are followed to their end. */
		boolean broad() {
			return this.riverSurface() && (this.reach & BROAD) == BROAD;
		}

		/** The river runs closer to the z axis, so its banks are nearest along x. */
		boolean acrossX() {
			int axis = this.reach & RiverDeposit.AXIS;
			return axis >= 2 && axis <= 6;
		}

		boolean brook() {
			return this.riverSurface() && (this.reach & RiverDeposit.LARGE) == 0;
		}

		boolean legacyRill() {
			return FluvialLandform.isRill(this.landform) && this.role == Role.CREEK;
		}
	}

	/** The water columns the planner reads: the square of the halo read up front, any column beyond it when first asked for. */
	static final class Columns {
		final Levels levels;
		final ColumnSampler sampler;
		final int originX, originZ, size;
		private final Column[] halo;
		/** Columns beyond the halo, a page for each chunk they lie in. Most lookups stay on the last page. */
		private final Map<Long, Column[]> beyond;
		private Column[] page;
		private int pageX, pageZ;
		private Column[] trialBeyond;
		final boolean anyWater;
		/** Whether any column read so far lies in a broad river. */
		boolean broad;
		/** The steps {@link #floodReach} has found there, or null without one near enough to matter to the chunk. */
		@Nullable BroadSteps steps;

		Columns(Levels levels, ColumnSampler sampler, int originX, int originZ, int size) {
			this(levels, sampler, originX, originZ, size, false);
		}

		Columns(Levels levels, ColumnSampler sampler, int originX, int originZ, int size, boolean trial) {
			this.beyond = trial ? null : new HashMap<>();
			this.levels = levels;
			this.sampler = sampler;
			this.originX = originX;
			this.originZ = originZ;
			this.size = size;
			this.halo = new Column[size * size];
			boolean anyWater = false;
			for (int z = 0; z < size; z++) {
				for (int x = 0; x < size; x++) {
					Column column = this.read(originX + x, originZ + z);
					this.halo[x + z * size] = column;
					anyWater |= column.top() != WaterSurfaceResolver.NO_WATER;
				}
			}
			this.anyWater = anyWater;
		}

		private Column read(int x, int z) {
			Cell cell = this.sampler.sample(x, z);
			int top = WaterSurfaceResolver.surfaceY(cell, this.levels);
			if (top == WaterSurfaceResolver.NO_WATER) return Column.DRY;
			byte protection = (byte) (cell.fluvialFlags & Cell.MOUTH_WATER);
			byte reach = Column.NO_RIVER;
			boolean pool = false;
			int bed = WaterSurfaceResolver.floorY(cell, this.levels);
			if (cell.fluvialSurface() && cell.fluvialLandform == FluvialLandform.CHANNEL) {
				if (bed == top - 1 && ColumnClass.running(cell.fluvialClass)) top = bed;
				// Keep the reader's high bit beside the mouth flag in the same byte. On dry banks it means hard rock.
				protection |= (cell.fluvialClass & ColumnClass.OPEN_WATER) >>> Byte.SIZE;
				reach = (byte) (cell.fluvialReach & (RiverDeposit.AXIS | RiverDeposit.MEDIUM | RiverDeposit.LARGE));
				reach |= (cell.fluvialClass & ColumnClass.CHANNEL_FLOOR) >>> Byte.SIZE;
				pool = FluvialFreezePolicy.smallPool(cell);
			}
			Column column = new Column(top, bed, cell.fluvialLandform, cell.fluvialLakeLandBiome,
				cell.fluvialRill == null ? Role.CREEK : cell.fluvialRill.role(), protection, reach, pool);
			this.broad |= column.broad();
			return column;
		}

		Column at(int x, int z) {
			int lx = x - this.originX, lz = z - this.originZ;
			if (lx >= 0 && lz >= 0 && lx < this.size && lz < this.size) {
				return this.halo[lx + lz * this.size];
			}
			if (this.beyond == null) {
				if (this.trialBeyond == null) this.trialBeyond = new Column[SUPPORT * SUPPORT];
				int shift = (SUPPORT - this.size) / 2;
				int index = lx + shift + (lz + shift) * SUPPORT;
				Column cached = this.trialBeyond[index];
				if (cached == null) this.trialBeyond[index] = cached = this.read(x, z);
				return cached;
			}
			int px = x >> 4, pz = z >> 4;
			if (this.page == null || px != this.pageX || pz != this.pageZ) {
				this.page = this.beyond.computeIfAbsent(((long) px << 32) | (pz & 0xffffffffL), k -> new Column[WaterPlan.COLUMNS]);
				this.pageX = px;
				this.pageZ = pz;
			}
			int index = WaterPlan.column(x & 15, z & 15);
			Column column = this.page[index];
			if (column == null) this.page[index] = column = this.read(x, z);
			return column;
		}

		int top(int x, int z) {
			return this.at(x, z).top();
		}

		int bed(int x, int z) {
			return this.at(x, z).bed();
		}

		byte landform(int x, int z) {
			// Settlement and placement share the rill rules. Only a side seal reads the original creek mark.
			byte mark = this.at(x, z).landform();
			return mark == FluvialLandform.CREEK ? FluvialLandform.RILL : mark;
		}

		boolean lakeFeedsRill(int x, int z) {
			Column rill = this.at(x, z);
			if (!FluvialLandform.isRill(rill.landform())) {
				return false;
			}
			for (int k = 0; k < 4; k++) {
				Column face = this.at(x + (k == 0 ? -1 : k == 1 ? 1 : 0), z + (k == 2 ? -1 : k == 3 ? 1 : 0));
				if (face.landform() == FluvialLandform.LAKE && face.top() == rill.top()) {
					return true;
				}
			}
			return false;
		}

		/** The lowest planned top among the columns beside (x, z) that hold water of their own, or Integer.MAX_VALUE without one. */
		int lowestNeighbourTop(int x, int z) {
			return this.lowestNeighbourTop(x, z, false);
		}

		/** @param gravel whether gravel counts as well: no pool falls over its rim there, but a flood that comes to it finds the pool beside it */
		int lowestNeighbourTop(int x, int z, boolean gravel) {
			int lowest = Integer.MAX_VALUE;
			for (int k = 0; k < 4; k++) {
				Column beside = this.at(x + (k == 0 ? -1 : k == 1 ? 1 : 0), z + (k == 2 ? -1 : k == 3 ? 1 : 0));
				if (beside.top() != WaterSurfaceResolver.NO_WATER && (gravel || !beside.gravel())) {
					lowest = Math.min(lowest, beside.top());
				}
			}
			return lowest;
		}
	}
}
