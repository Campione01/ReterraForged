package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.IncompleteReason;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;

/**
 * Review B B1: land whose identity exceeded a fixed limit. A failed flood records the land it reached before the limit; all of
 * it belongs to the same over-limit region or component, so a later lookup of any of it refuses at once instead of flooding
 * again. Patches are kept per grid (raw blocks, the 16-block grid, the 256-block grid) and per limits, and a world's store keeps
 * them across sessions. A lookup outside every patch floods as before and, if it fails too, adds its own patch.
 */
public final class RefusedLand {
	private static final int SIDE = 16, WORDS = SIDE * SIDE / Long.SIZE;
	private static final long BUCKET_BYTES = 160;

	/** Grid of a patch: raw blocks, the 16-block region grid, or coarse 256-block sites. */
	public enum Grid {
		RAW(1), FINE(CanonicalLandmassResolver.CONNECTION_SPACING), COARSE(CanonicalLandmassResolver.COARSE_SPACING);
		public final int spacing;
		Grid(int spacing) { this.spacing = spacing; }
	}

	/** reason null: the coarse identity graph exceeded its limits (LandmassLimitException); otherwise the fine reason. */
	public static final class Patch {
		/** Words of one bucket mask: a bucket is 16 x 16 grid nodes. */
		public static final int MASK_WORDS = WORDS;
		private final Grid grid;
		private final Limits limits;
		private final @Nullable IncompleteReason reason;
		private final Long2ObjectOpenHashMap<long[]> buckets;
		private final int nodes;

		private Patch(Grid grid, Limits limits, @Nullable IncompleteReason reason, Long2ObjectOpenHashMap<long[]> buckets, int nodes) {
			this.grid = grid; this.limits = limits; this.reason = reason; this.buckets = buckets; this.nodes = nodes;
		}

		/** Packed grid coordinates (unit: the grid's spacing); duplicates are ignored. */
		public static Patch of(Grid grid, Limits limits, @Nullable IncompleteReason reason, long[] packedNodes) {
			Objects.requireNonNull(grid); Objects.requireNonNull(limits);
			if (packedNodes.length == 0) throw new IllegalArgumentException("A refused patch needs land");
			if (grid == Grid.COARSE && reason != null) throw new IllegalArgumentException("Coarse refusals are identity-limit refusals");
			var buckets = new Long2ObjectOpenHashMap<long[]>();
			int count = 0;
			for (long node : packedNodes) {
				int x = HydrologyDomainDescriptor.unpackX(node), z = HydrologyDomainDescriptor.unpackZ(node);
				long[] mask = buckets.computeIfAbsent(bucket(x, z), ignored -> new long[WORDS]);
				int bit = bit(x, z);
				if ((mask[bit >>> 6] & 1L << bit) == 0) { mask[bit >>> 6] |= 1L << bit; count++; }
			}
			return new Patch(grid, limits, reason, buckets, count);
		}

		/** The store's form: sorted bucket keys and their masks. */
		public static Patch ofBuckets(Grid grid, Limits limits, @Nullable IncompleteReason reason, long[] keys, long[][] masks) {
			Objects.requireNonNull(grid); Objects.requireNonNull(limits);
			if (keys.length == 0 || keys.length != masks.length) throw new IllegalArgumentException("A refused patch needs land");
			if (grid == Grid.COARSE && reason != null) throw new IllegalArgumentException("Coarse refusals are identity-limit refusals");
			var buckets = new Long2ObjectOpenHashMap<long[]>(keys.length);
			long count = 0;
			for (int i = 0; i < keys.length; i++) {
				if (masks[i].length != WORDS || i > 0 && keys[i] <= keys[i - 1]) throw new IllegalArgumentException("Invalid refused bucket");
				int bits = 0;
				for (long word : masks[i]) bits += Long.bitCount(word);
				if (bits == 0) throw new IllegalArgumentException("Empty refused bucket");
				count += bits;
				buckets.put(keys[i], masks[i].clone());
			}
			return new Patch(grid, limits, reason, buckets, Math.toIntExact(count));
		}

		public long[] bucketKeys() {
			long[] keys = this.buckets.keySet().toLongArray();
			Arrays.sort(keys);
			return keys;
		}

		public long[] bucketMask(long key) {
			long[] mask = this.buckets.get(key);
			if (mask == null) throw new IllegalArgumentException("No such refused bucket");
			return mask.clone();
		}

		public Grid grid() { return this.grid; }
		public Limits limits() { return this.limits; }
		public @Nullable IncompleteReason reason() { return this.reason; }
		public int nodeCount() { return this.nodes; }
		long retainedBytes() { return 256L + BUCKET_BYTES * this.buckets.size(); }

		public boolean contains(int gridX, int gridZ) {
			long[] mask = this.buckets.get(bucket(gridX, gridZ));
			int bit = bit(gridX, gridZ);
			return mask != null && (mask[bit >>> 6] & 1L << bit) != 0;
		}

		/** Sorted packed nodes, rebuilt from the masks (a patch does not keep its node list). */
		public long[] nodes() {
			var out = new LongArrayList(this.nodes);
			for (var entry : this.buckets.long2ObjectEntrySet()) {
				int bx = HydrologyDomainDescriptor.unpackX(entry.getLongKey()), bz = HydrologyDomainDescriptor.unpackZ(entry.getLongKey());
				long[] mask = entry.getValue();
				for (int word = 0; word < WORDS; word++) {
					for (long bits = mask[word]; bits != 0; bits &= bits - 1) {
						int i = word * Long.SIZE + Long.numberOfTrailingZeros(bits);
						out.add(HydrologyDomainDescriptor.pack(bx * SIDE + i % SIDE, bz * SIDE + i / SIDE));
					}
				}
			}
			long[] sorted = out.toLongArray();
			Arrays.sort(sorted);
			return sorted;
		}

		/** The same typed failure the flood threw, located at the query (so the answer never depends on lookup order). */
		public RuntimeException failure(int blockX, int blockZ) {
			return this.reason == null ? new LandmassLimitException(this.limits) : new FineDiscoveryLimitException(this.reason, this.limits, blockX, blockZ);
		}
	}

	private final List<Patch> patches = new ArrayList<>();
	private long retained;

	/** The first patch on this grid and limits that holds the block's grid node, or null. */
	public synchronized @Nullable Patch find(Grid grid, Limits limits, int blockX, int blockZ) {
		int gx = Math.floorDiv(blockX, grid.spacing), gz = Math.floorDiv(blockZ, grid.spacing);
		for (Patch patch : this.patches) {
			if (patch.grid == grid && patch.limits.equals(limits) && patch.contains(gx, gz)) return patch;
		}
		return null;
	}

	/** Returns false when every node of the patch was already refused on its grid and limits. */
	public synchronized boolean add(Patch patch) {
		Objects.requireNonNull(patch);
		boolean added = false;
		for (long node : patch.nodes()) {
			int x = HydrologyDomainDescriptor.unpackX(node), z = HydrologyDomainDescriptor.unpackZ(node);
			if (this.find(patch.grid, patch.limits, x * patch.grid.spacing, z * patch.grid.spacing) == null) { added = true; break; }
		}
		if (!added) return false;
		this.patches.add(patch);
		this.retained += patch.retainedBytes();
		return true;
	}

	public synchronized List<Patch> patches() { return List.copyOf(this.patches); }
	public synchronized long retainedBytes() { return 64L + this.retained + 16L * this.patches.size(); }

	private static long bucket(int x, int z) { return HydrologyDomainDescriptor.pack(Math.floorDiv(x, SIDE), Math.floorDiv(z, SIDE)); }
	private static int bit(int x, int z) { return Math.floorMod(z, SIDE) * SIDE + Math.floorMod(x, SIDE); }
}
