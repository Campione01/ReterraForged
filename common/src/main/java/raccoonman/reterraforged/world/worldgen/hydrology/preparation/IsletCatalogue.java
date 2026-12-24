package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongConsumer;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineDiscoveryLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/** The exact radius union is a seed catalogue, not a boundary on whole components. */
final class IsletCatalogue {
	static final byte UNKNOWN = 0, LAND = 1, CONNECTED = 2, OWN_ISLET = 3, OTHER_ISLET = 4;
	private static final int FINE = FineLandComponents.FINE_SPACING;
	private static final int COARSE = FineLandComponents.COARSE_SPACING;
	private static final int SIDE = COARSE / FINE;
	private static final int TILE_NODES = SIDE * SIDE;
	private static final int RADIUS = FineLandComponents.ATTACHMENT_RADIUS;
	private static final int TILE_RADIUS = RADIUS / COARSE;
	private static final int MIN_TILE = Integer.MIN_VALUE / COARSE, MAX_TILE = Integer.MAX_VALUE / COARSE;
	private static final int MIN_FINE = Integer.MIN_VALUE / FINE, MAX_FINE = Integer.MAX_VALUE / FINE;
	private static final int[][] NEIGHBORS = {{0, -1}, {-1, 0}, {1, 0}, {0, 1}};
	private static final WindowTile[] WINDOW = windowMask();
	private static final long RETAINED_PER_TILE = 448, WORK_PER_SEED_TILE = 2_400;

	private final LongOpenHashSet own;
	private final TerrainSurfaceSampler sampler;
	private final CanonicalLandmassResolver.Scope scope;
	private final GeodesicLandRegion base;
	private final LongConsumer preflight;
	private final Runnable checkpoint;
	private final Long2ObjectOpenHashMap<Tile> tiles = new Long2ObjectOpenHashMap<>();
	private final List<GeodesicOwnership> attachments = new ArrayList<>();
	private HydrologyBounds bounds;
	private long sweepWorkingBytes, closingIsletBytes;

	IsletCatalogue(LongOpenHashSet own, HydrologyBounds initial, TerrainSurfaceSampler sampler, CanonicalLandmassResolver.Scope scope,
		GeodesicLandRegion base, LongConsumer preflight, Runnable checkpoint) {
		this.own = own;
		this.bounds = initial;
		this.sampler = sampler;
		this.scope = scope;
		this.base = base;
		this.preflight = preflight;
		this.checkpoint = checkpoint;
	}

	void discover(FineLandComponents components) {
		long[] seeds = seedTiles();
		labelLand(seeds);
		var queue = new LongArrayFIFOQueue();
		for (long tileKey : seeds) {
			var tile = this.tiles.get(tileKey);
			if (tile.kind[0] == LAND) follow(x(tileKey) * SIDE, z(tileKey) * SIDE, queue);
		}
		markConnected(queue);
		for (long tileKey : seeds) {
			this.checkpoint.run();
			var tile = this.tiles.get(tileKey);
			for (int i = 0; i < TILE_NODES; i++) {
				if (tile.kind[i] != LAND) continue;
				int gx = x(tileKey) * SIDE + i % SIDE, gz = z(tileKey) * SIDE + i / SIDE;
				var found = components.discover(gx * FINE, gz * FINE);
				switch (found) {
					case FineLandComponents.ConnectedToCoarse ignored -> {
						follow(gx, gz, queue);
						markConnected(queue);
					}
					case FineLandComponents.ClosedIslet closed -> closeIslet(closed,
						closed.nearestMatch().filter(match -> this.own.contains(match.site())).isPresent());
					case FineLandComponents.NotLand ignored -> throw new IllegalStateException("Stable fine LAND became water during islet discovery");
					case FineLandComponents.LimitReached limit -> throw incomplete(limit, gx * FINE, gz * FINE);
				}
			}
		}
		this.sweepWorkingBytes = 0;
	}

	HydrologyBounds bounds() { return this.bounds; }
	long retainedBytes() { return RETAINED_PER_TILE * this.tiles.size(); }
	long workingBytes() { return retainedBytes() + this.sweepWorkingBytes + this.closingIsletBytes; }
	List<GeodesicOwnership> attachments() { return List.copyOf(this.attachments); }

	byte kindAtBlock(long point) {
		int gx = x(point) / FINE, gz = z(point) / FINE;
		var tile = this.tiles.get(tileKey(gx, gz));
		return tile == null ? UNKNOWN : tile.kind[index(gx, gz)];
	}

	private long[] seedTiles() {
		var keys = new LongOpenHashSet();
		for (long site : this.own) {
			this.checkpoint.run();
			for (WindowTile part : WINDOW) {
				int x = x(site) + part.dx, z = z(site) + part.dz;
				if (x >= MIN_TILE && x <= MAX_TILE && z >= MIN_TILE && z <= MAX_TILE) keys.add(pack(x, z));
			}
		}
		this.sweepWorkingBytes = (WORK_PER_SEED_TILE - RETAINED_PER_TILE) * keys.size();
		this.preflight.accept(WORK_PER_SEED_TILE * keys.size());
		long[] sorted = keys.toLongArray();
		Arrays.sort(sorted);
		for (long tile : sorted) this.tiles.put(tile, new Tile(new long[4]));
		for (long site : this.own) {
			this.checkpoint.run();
			for (WindowTile part : WINDOW) {
				var tile = this.tiles.get(pack(x(site) + part.dx, z(site) + part.dz));
				if (tile == null) continue;
				for (int i = 0; i < 4; i++) tile.window[i] |= part.mask[i];
			}
		}
		return sorted;
	}

	private void labelLand(long[] seeds) {
		var sample = new TerrainSurfaceSampler.Sample();
		for (long key : seeds) {
			this.checkpoint.run();
			Tile tile = this.tiles.get(key);
			for (int word = 0; word < 4; word++) {
				for (long bits = tile.window[word]; bits != 0; bits &= bits - 1) {
					int i = word * 64 + Long.numberOfTrailingZeros(bits);
					int gx = x(key) * SIDE + i % SIDE, gz = z(key) * SIDE + i / SIDE;
					if (this.base.indexOfFine(gx, gz) >= 0) {
						tile.kind[i] = CONNECTED;
						continue;
					}
					this.sampler.sample(gx * FINE, gz * FINE, sample);
					if (sample.land()) tile.kind[i] = LAND;
				}
			}
			tile.window = null;
		}
	}

	private void markConnected(LongArrayFIFOQueue queue) {
		int visits = 0;
		while (!queue.isEmpty()) {
			if ((visits++ & 255) == 0) this.checkpoint.run();
			long p = queue.dequeueLong();
			for (int[] step : NEIGHBORS) follow(x(p) + step[0], z(p) + step[1], queue);
		}
	}

	private void follow(int gx, int gz, LongArrayFIFOQueue queue) {
		if (gx < MIN_FINE || gx > MAX_FINE || gz < MIN_FINE || gz > MAX_FINE) return;
		Tile tile = this.tiles.get(tileKey(gx, gz));
		int index = index(gx, gz);
		if (tile == null || tile.kind[index] != LAND) return;
		tile.kind[index] = CONNECTED;
		queue.enqueue(pack(gx, gz));
	}

	/** Own islets are indexed whole. Foreign closed components are marked only in existing sweep tiles. */
	private void closeIslet(FineLandComponents.ClosedIslet closed, boolean assignedHere) {
		if (assignedHere) {
			var b = closed.bounds();
			var joined = new HydrologyBounds(Math.min(this.bounds.minX(), b.minX()), Math.min(this.bounds.minZ(), b.minZ()),
				Math.max(this.bounds.maxX(), b.maxX()), Math.max(this.bounds.maxZ(), b.maxZ()));
			int extent = CanonicalLandmassResolver.Limits.PRODUCTION.maxExtentBlocks();
			if ((long) joined.maxX() - joined.minX() > extent || (long) joined.maxZ() - joined.minZ() > extent) {
				throw new LandmassLimitException(CanonicalLandmassResolver.Limits.PRODUCTION);
			}
			this.bounds = joined;
			this.closingIsletBytes = (long) closed.nodeCount() * Long.BYTES;
			try {
				this.attachments.add(this.scope.ownershipOfClosedIslet(closed));
			} finally { this.closingIsletBytes = 0; }
		}
		long arrayBytes = (long) closed.nodeCount() * Long.BYTES;
		this.preflight.accept(workingBytes() + (assignedHere ? 64 * RETAINED_PER_TILE : 0) + 2 * arrayBytes);
		long[] nodes = closed.nodes();
		int visited = 0;
		for (long node : nodes) {
			if ((visited++ & 255) == 0) this.checkpoint.run();
			int gx = x(node), gz = z(node);
			long key = tileKey(gx, gz);
			var tile = this.tiles.get(key);
			if (tile == null) {
				if (!assignedHere) continue;
				if ((this.tiles.size() & 63) == 0 || this.tiles.size() <= 64) {
					this.preflight.accept(workingBytes() + 64 * RETAINED_PER_TILE + 2 * arrayBytes);
				}
				tile = new Tile(null);
				this.tiles.put(key, tile);
			}
			int i = index(gx, gz);
			if (assignedHere || tile.kind[i] == LAND) tile.kind[i] = assignedHere ? OWN_ISLET : OTHER_ISLET;
		}
	}

	private static FineDiscoveryLimitException incomplete(FineLandComponents.LimitReached limit, int x, int z) {
		var reason = switch (limit) {
			case CLASSIFIED_NODES -> CanonicalLandmassResolver.IncompleteReason.CLASSIFIED_NODES;
			case EXTENT -> CanonicalLandmassResolver.IncompleteReason.EXTENT;
		};
		return new FineDiscoveryLimitException(reason, CanonicalLandmassResolver.Limits.PRODUCTION, x, z);
	}

	private static WindowTile[] windowMask() {
		var result = new java.util.ArrayList<WindowTile>();
		for (int dz = -TILE_RADIUS; dz <= TILE_RADIUS; dz++) for (int dx = -TILE_RADIUS; dx <= TILE_RADIUS; dx++) {
			long[] mask = new long[4];
			boolean any = false;
			for (int i = 0; i < TILE_NODES; i++) {
				int x = dx * COARSE + i % SIDE * FINE, z = dz * COARSE + i / SIDE * FINE;
				if (x * x + z * z <= RADIUS * RADIUS) {
					mask[i / 64] |= 1L << (i % 64);
					any = true;
				}
			}
			if (any) result.add(new WindowTile(dx, dz, mask));
		}
		return result.toArray(WindowTile[]::new);
	}

	private static long tileKey(int x, int z) { return pack(Math.floorDiv(x, SIDE), Math.floorDiv(z, SIDE)); }
	private static int index(int x, int z) { return Math.floorMod(z, SIDE) * SIDE + Math.floorMod(x, SIDE); }
	private static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	private static int x(long p) { return HydrologyDomainDescriptor.unpackX(p); }
	private static int z(long p) { return HydrologyDomainDescriptor.unpackZ(p); }
	private record WindowTile(int dx, int dz, long[] mask) {}
	private static final class Tile {
		private long[] window;
		private final byte[] kind = new byte[TILE_NODES];
		Tile(long[] window) { this.window = window; }
	}
}
