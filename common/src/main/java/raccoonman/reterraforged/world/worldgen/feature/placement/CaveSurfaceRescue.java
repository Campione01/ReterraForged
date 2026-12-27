package raccoonman.reterraforged.world.worldgen.feature.placement;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntBinaryOperator;
import java.util.stream.Stream;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.feature.placement.CaveSurfacePlacement.Band;
import raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement.Frame;

/** Per PlacedFeature call, never shared across chunks, nested placements or workers. */
final class CaveSurfaceRescue {
	private static final int BUFFER = QuartPos.SIZE;
	private final Frame frame;
	private final BlockPredicate target;
	private final List<PlacementModifier> filters;
	private final IntBinaryOperator surface;
	private final RandomSource filterRandom = RandomSource.create(0L);
	private final Map<Band, Budget> budgets = new HashMap<>();
	private final Map<ColumnBand, int[]> columns = new HashMap<>();
	private final LongOpenHashSet reserved = new LongOpenHashSet();
	private final Long2IntOpenHashMap ceilings = new Long2IntOpenHashMap();
	private int count = 1;

	CaveSurfaceRescue(Frame frame, GeneratorContext generator, BlockPredicate target, List<PlacementModifier> filters) {
		this(frame, target, filters, terrain(generator));
	}

	CaveSurfaceRescue(Frame frame, BlockPredicate target, List<PlacementModifier> filters, IntBinaryOperator surface) {
		this.frame = frame;
		this.target = target;
		this.filters = filters;
		this.surface = surface;
	}

	private static IntBinaryOperator terrain(GeneratorContext generator) {
		// A nine-block square reaches at most two adjacent tiles on either axis.
		Tile[] tiles = new Tile[4];
		return (x, z) -> {
			var cache = generator.cache;
			int chunkX = x >> 4, chunkZ = z >> 4;
			int tileX = cache.chunkToTile(chunkX), tileZ = cache.chunkToTile(chunkZ);
			int slot = (tileX & 1) | ((tileZ & 1) << 1);
			Tile tile = tiles[slot];
			if (tile == null || tile.getX() != tileX || tile.getZ() != tileZ) {
				tiles[slot] = tile = cache.provideAtChunk(chunkX, chunkZ);
			}
			return generator.levels.scale(tile.getChunkReader(chunkX, chunkZ).getHeight(x, z));
		};
	}

	private static long column(int x, int z) {
		return (long) x << 32 | Integer.toUnsignedLong(z);
	}

	void sampledCount(long size) {
		// Unknown size means a non-vanilla count stream: keep its results, skip speculative scans.
		this.count = size > 0 && size <= Integer.MAX_VALUE ? (int) size : 0;
	}

	Stream<BlockPos> retry(PlacementContext context, BlockPos origin) {
		int y = origin.getY();
		if (count == 0 || y < frame.min() || y > frame.max() || CaveSurfacePlacement.referenceBand(y)) return Stream.empty();
		var band = CaveSurfacePlacement.band(frame, y);
		if (!budgets.computeIfAbsent(band, ignored -> new Budget(count)).allow()) return Stream.empty();
		var key = new ColumnBand(origin.getX(), origin.getZ(), band);
		var candidates = columns.get(key);
		boolean firstScan = candidates == null;
		if (firstScan) {
			candidates = scan(context, key);
			columns.put(key, candidates);
		}
		if (candidates.length == 0) return Stream.empty();
		int ceiling = ceilings.computeIfAbsent(column(key.x(), key.z()), ignored -> maximumPlacementY(surface, key.x(), key.z()));
		var eligible = new IntArrayList(candidates.length);
		for (int floor : candidates) {
			if (floor + 1 <= ceiling && !reserved.contains(BlockPos.asLong(key.x(), floor + 1, key.z()))
					&& (firstScan || allowed(context, origin.atY(floor)))) eligible.add(floor);
		}
		if (eligible.isEmpty()) return Stream.empty();
		int selected = eligible.getInt((y - band.min()) % eligible.size());
		reserved.add(BlockPos.asLong(key.x(), selected + 1, key.z()));
		return Stream.of(origin.atY(selected)); // The original +1 offset and filters still run.
	}

	private int[] scan(PlacementContext context, ColumnBand key) {
		var floors = new IntArrayList();
		var cursor = new BlockPos.MutableBlockPos();
		// Both the target and its +1 placement must belong to this same band.
		for (int y = key.band().min(); y < key.band().max(); y++) {
			if (allowed(context, cursor.set(key.x(), y, key.z()))) floors.add(y);
		}
		return floors.toIntArray();
	}

	private boolean allowed(PlacementContext context, BlockPos floor) {
		if (!target.test(context.getLevel(), floor)) return false;
		var placement = floor.above();
		if (!BlockPredicate.ONLY_IN_AIR_PREDICATE.test(context.getLevel(), placement)) return false;
		for (var filter : filters) {
			filterRandom.setSeed(0L);
			if (filter.getPositions(context, filterRandom, placement).findAny().isEmpty()) return false;
		}
		return true;
	}

	static int maximumPlacementY(IntBinaryOperator surface, int x, int z) {
		int lowest = Integer.MAX_VALUE;
		for (int dz = -BUFFER; dz <= BUFFER; dz++) {
			for (int dx = -BUFFER; dx <= BUFFER; dx++) {
				lowest = Math.min(lowest, surface.applyAsInt(x + dx, z + dz));
			}
		}
		return lowest - BUFFER - 1;
	}

	private record ColumnBand(int x, int z, Band band) {}

	static final class Budget {
		private final int total, searches;
		private long remaining;

		Budget(int count) {
			total = count;
			searches = count <= 8 ? count : 8 + Integer.SIZE - Integer.numberOfLeadingZeros((count - 1) / 8);
			remaining = count / 2;
		}

		boolean allow() {
			remaining += searches;
			if (remaining < total) return false;
			remaining -= total;
			return true;
		}
	}
}
