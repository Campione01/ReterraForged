package raccoonman.reterraforged.server.hydrology;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Bounds;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Point;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.State;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore.ScreenPage;

/** The passive viewport's own bounded terrain cache. All calls run on the view worker. */
final class HydrologyMapView {
	private static final int SIDE = HydrologyLimits.TILE_SIDE, SPACING = HydrologyLimits.GRID_SPACING, CELLS = SIDE * SIDE;
	private static final int PAGE_SIDE = GeodesicOwnershipStore.PAGE_BLOCKS / SPACING, PAGES_PER_SIDE = SIDE / PAGE_SIDE;
	private static final int MAX_CACHED_TILES = 32, PROJECTIONS_PER_REFRESH = 2;
	private static final int MAX_MASK_CHECKS = 16 * CELLS, SLICES_PER_SECOND = 4, SAMPLES_PER_SLICE = 256;
	private static final long SLICE_NANOS = 5_000_000L, SECOND = 1_000_000_000L;
	private static final String CONFLICT = "";

	interface Terrain {
		Terrain UNAVAILABLE = new Terrain() {
			@Override public int peek(int gridX, int gridZ) { return -1; }
			@Override public int sample(int blockX, int blockZ) { return -1; }
			@Override public boolean canSample() { return false; }
		};

		/** Raw terrain only. Return 1 for land, 0 for sea, and -1 when unknown. */
		int peek(int gridX, int gridZ);
		int sample(int blockX, int blockZ);
		default boolean canSample() { return true; }
		default boolean hasProjections() { return false; }
		default @Nullable ScreenPage projection(int pageX, int pageZ) { return null; }
	}

	@FunctionalInterface
	interface MaskPoints {
		boolean contains(int gridX, int gridZ);
	}

	static final class Ownership {
		private final HydrologyMapTile.Key key;
		private final String[] ids = new String[CELLS];
		private boolean complete;
		private int checks;

		Ownership(HydrologyMapTile.Key key, boolean complete) {
			this.key = key;
			this.complete = complete;
		}

		void markPartial() {
			this.complete = false;
		}

		boolean add(String id, Bounds bounds, int spacing, MaskPoints points) {
			int minX = Math.max(0, Math.ceilDiv(bounds.minX() - this.key.originX(), SPACING));
			int maxX = Math.min(SIDE - 1, Math.floorDiv(bounds.maxX() - this.key.originX(), SPACING));
			int minZ = Math.max(0, Math.ceilDiv(bounds.minZ() - this.key.originZ(), SPACING));
			int maxZ = Math.min(SIDE - 1, Math.floorDiv(bounds.maxZ() - this.key.originZ(), SPACING));
			for (int z = minZ; z <= maxZ; z++) {
				int blockZ = this.key.originZ() + z * SPACING;
				if (blockZ % spacing != 0) continue;
				for (int x = minX; x <= maxX; x++) {
					if (this.checks++ == MAX_MASK_CHECKS) {
						this.complete = false;
						return false;
					}
					int blockX = this.key.originX() + x * SPACING;
					if (blockX % spacing != 0 || !points.contains(blockX / spacing, blockZ / spacing)) continue;
					int cell = z * SIDE + x;
					String previous = this.ids[cell];
					this.ids[cell] = previous == null || previous.equals(id) ? id : CONFLICT;
				}
			}
			return true;
		}
	}

	private final Terrain terrain;
	private final LongSupplier clock;
	private final Map<HydrologyMapTile.Key, Tile> tiles = new LinkedHashMap<>(MAX_CACHED_TILES, 0.75f, true);
	private final long[] sliceStarts = new long[SLICES_PER_SECOND];
	private int slices, nextSlice;

	HydrologyMapView(Terrain terrain, LongSupplier clock) {
		this.terrain = terrain;
		this.clock = clock;
	}

	HydrologyMapTile tile(HydrologyMapTile.Key key, boolean sampleCold, Ownership ownership, Function<String, State> states,
		BiConsumer<String, Point> ownedPoint) {
		Tile tile = this.tiles.computeIfAbsent(key, unused -> new Tile());
		if (this.tiles.size() > MAX_CACHED_TILES) this.tiles.remove(this.tiles.keySet().iterator().next());
		this.refreshProjections(key, tile);
		byte[] samples = new byte[CELLS];
		Map<String, Integer> palette = new LinkedHashMap<>();
		boolean complete = ownership.complete;
		for (int i = 0; i < CELLS; i++) {
			int x = i % SIDE, z = i / SIDE;
			int blockX = key.originX() + x * SPACING, blockZ = key.originZ() + z * SPACING;
			if (!withinWorld(blockX, blockZ)) continue;
			ScreenPage page = tile.projections[(z / PAGE_SIDE) * PAGES_PER_SIDE + x / PAGE_SIDE];
			String proven = ownership.ids[i];
			int known = -1;
			if (page != null) {
				int localX = x % PAGE_SIDE, localZ = z % PAGE_SIDE;
				known = page.terrain(localX, localZ);
				String exact = page.owner(localX, localZ);
				if (exact != null) proven = exact;
				else if (known == 0) proven = null;
			}
			if (proven != null) {
				Integer label = palette.get(proven);
				if (!proven.isEmpty() && label == null && palette.size() < HydrologyLimits.MAX_TILE_OWNERS) {
					label = HydrologyMapTile.FIRST_OWNER + palette.size();
					palette.put(proven, label);
					ownedPoint.accept(proven, new Point(blockX, blockZ));
				}
				samples[i] = (byte) (label == null ? HydrologyMapTile.LAND_UNKNOWN_OWNER : label);
			} else if (known >= 0) {
				samples[i] = classification(known);
			} else {
				int peek = this.terrain.peek(blockX / SPACING, blockZ / SPACING);
				samples[i] = peek >= 0 ? classification(peek) : tile.sampled[i];
			}
		}
		if (sampleCold && this.terrain.canSample()) this.sample(key, tile, samples);
		for (byte sample : samples) {
			if (sample == HydrologyMapTile.UNKNOWN || sample == HydrologyMapTile.LAND_UNKNOWN_OWNER) {
				complete = false;
				break;
			}
		}
		List<HydrologyMapTile.Owner> owners = new ArrayList<>(palette.size());
		for (String id : palette.keySet()) owners.add(new HydrologyMapTile.Owner(id, states.apply(id)));
		return new HydrologyMapTile(key, revision(samples, palette.keySet(), complete), complete, samples, owners);
	}

	private void refreshProjections(HydrologyMapTile.Key key, Tile tile) {
		if (!this.terrain.hasProjections()) return;
		for (int i = 0; i < PROJECTIONS_PER_REFRESH; i++) {
			int slot = tile.nextProjection;
			tile.nextProjection = (slot + 1) % tile.projections.length;
			int pageX = key.x() * PAGES_PER_SIDE + slot % PAGES_PER_SIDE;
			int pageZ = key.z() * PAGES_PER_SIDE + slot / PAGES_PER_SIDE;
			ScreenPage page = this.terrain.projection(pageX, pageZ);
			if (page != null) tile.projections[slot] = page;
		}
	}

	private void sample(HydrologyMapTile.Key key, Tile tile, byte[] samples) {
		long start = this.clock.getAsLong();
		if (this.slices == SLICES_PER_SECOND && start - this.sliceStarts[this.nextSlice] < SECOND) return;
		int count = 0;
		for (int visited = 0; visited < CELLS && count < SAMPLES_PER_SLICE; visited++) {
			if (this.clock.getAsLong() - start >= SLICE_NANOS || Thread.currentThread().isInterrupted()) break;
			int at = tile.nextSample;
			tile.nextSample = (at + 1) % CELLS;
			if (samples[at] != HydrologyMapTile.UNKNOWN) continue;
			int x = key.originX() + at % SIDE * SPACING, z = key.originZ() + at / SIDE * SPACING;
			if (!withinWorld(x, z)) continue;
			if (count++ == 0) {
				this.sliceStarts[this.nextSlice] = start;
				this.nextSlice = (this.nextSlice + 1) % SLICES_PER_SECOND;
				this.slices = Math.min(SLICES_PER_SECOND, this.slices + 1);
			}
			int observed = this.terrain.sample(x, z);
			if (observed >= 0) samples[at] = tile.sampled[at] = classification(observed);
		}
	}

	private static byte classification(int terrain) {
		return (byte) (terrain == 0 ? HydrologyMapTile.SEA : HydrologyMapTile.LAND_UNKNOWN_OWNER);
	}

	static boolean withinWorld(int x, int z) {
		int border = HydrologyLimits.WORLD_LIMIT;
		return x >= -border && x <= border && z >= -border && z <= border;
	}

	private static long revision(byte[] samples, Iterable<String> palette, boolean complete) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update((byte) (complete ? 1 : 0));
			digest.update(samples);
			for (String id : palette) digest.update(id.getBytes(StandardCharsets.US_ASCII));
			byte[] hash = digest.digest();
			long revision = 0;
			for (int i = 0; i < Long.BYTES; i++) revision = (revision << 8) | Byte.toUnsignedLong(hash[i]);
			revision &= Long.MAX_VALUE;
			return revision == 0 ? 1 : revision;
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	void clear() { this.tiles.clear(); }

	private static final class Tile {
		private final byte[] sampled = new byte[CELLS];
		private final ScreenPage[] projections = new ScreenPage[PAGES_PER_SIDE * PAGES_PER_SIDE];
		private int nextSample, nextProjection;
	}
}
