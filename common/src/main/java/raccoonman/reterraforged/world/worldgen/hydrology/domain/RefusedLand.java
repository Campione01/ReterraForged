package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.LongFunction;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.GrantObserver;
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
	private static final long LEGACY_BUCKET_BYTES = 160;
	private static final long PATCH_BYTES = 256, MASK_BYTES = arrayBytes(Long.BYTES * WORDS);

	/**
	 * One failed flood at the guarantee point. RAW and COARSE stop at maxClassifiedNodes, FINE stops at
	 * maxFineRegionNodes. All three check the extent before appending the next land node. A span can start at
	 * the last node of a bucket, including on a negative axis. No solve-lattice count bounds unrelated floods.
	 */
	private static int patchLimit(Grid grid, Limits limits, boolean buckets) {
		int count = grid == Grid.FINE ? limits.maxFineRegionNodes() : limits.maxClassifiedNodes();
		long side = 1L + limits.maxExtentBlocks() / grid.spacing;
		if (buckets) side = Math.ceilDiv(side + SIDE - 1L, SIDE);
		return Math.toIntExact(Math.min(count, Math.multiplyExact(side, side)));
	}

	/** Retained patch only. The mask table starts at the default capacity even for a single reached node. */
	public static long aprioriPatchBytes(Grid grid, Limits limits) {
		return patchTableBytes(patchLimit(grid, limits, true), Hash.DEFAULT_INITIAL_SIZE, false);
	}

	/** Once frozen, use the physical directories. An imported patch with identical nodes can have smaller tables. */
	public static long actualPatchBytes(Patch patch) {
		return patch.bytes();
	}

	/** Peak including the producer's packed copy and the new patch. The producer's flood and cache are separate. */
	public static long aprioriPatchWorkspaceBytes(Grid grid, Limits limits) {
		return actualPatchWorkspaceBytes(patchLimit(grid, limits, false), patchLimit(grid, limits, true));
	}

	/** Patch.of inputs at the failure site. Include duplicates in packedNodes. Only occupied buckets get masks. */
	public static long actualPatchWorkspaceBytes(int packedNodes, int occupiedBuckets) {
		if (occupiedBuckets <= 0 || occupiedBuckets > packedNodes) throw new IllegalArgumentException("Invalid packed patch counts");
		return Math.addExact(arrayBytes(8L * packedNodes), patchTableBytes(occupiedBuckets, Hash.DEFAULT_INITIAL_SIZE, true));
	}

	/** One pre-sized Patch.ofBuckets import. The enclosing file frame is charged separately by the store. */
	public static long aprioriPatchImportBytes(int maximumBuckets) {
		return actualPatchImportBytes(maximumBuckets);
	}

	/** After the count is read, keys, mask references and original masks overlap the patch's private clones. */
	public static long actualPatchImportBytes(int buckets) {
		long table = patchTableBytes(buckets, buckets, true);
		long input = Math.addExact(2L * arrayBytes(8L * buckets), Math.multiplyExact(MASK_BYTES, buckets));
		return Math.addExact(input, table);
	}

	// GeodesicOwnershipStore.readRefusal checks the declared count before reading the masks.
	// A truncated frame can declare the entire limit even when its own length is tiny.
	private static final int REFUSAL_FRAME = 64 << 20, REFUSAL_BUCKETS = REFUSAL_FRAME / 40;

	/**
	 * World-cache charge at attachStore, separate from an island solve. Supply an upper
	 * bound on the whole directory, including damaged files, and the higher of the
	 * prior cache and publisher high-water counts. No single island bounds either.
	 * Existing patches, file-system paths and the store's I/O and digest state stay
	 * with their owners. This includes the frame array if it is not separately leased.
	 */
	public static long aprioriCrossIslandImportBytes(int files, int previous) {
		long perFile = patchTableBytes(REFUSAL_BUCKETS, REFUSAL_BUCKETS, false);
		return actualCrossIslandImportBytes(files, previous, Math.multiplyExact(files, perFile),
			REFUSAL_FRAME, REFUSAL_BUCKETS, REFUSAL_BUCKETS * SIDE * SIDE);
	}

	/**
	 * Sum all decoded patches, including equivalent patches held only by publishedRefusals.
	 * Use the largest frame, accepted header count (including corrupt bodies) and expanded
	 * patch. Reserve one additional in-flight clone for a file that fails validation.
	 */
	public static long actualCrossIslandImportBytes(int files, int previous, long decodedBytes,
			int frameBytes, int declaredBuckets, int largestPatchNodes) {
		if (files < 0 || previous < 0 || decodedBytes < 0 || (files == 0 && decodedBytes != 0)
				|| frameBytes < 0 || frameBytes > REFUSAL_FRAME || declaredBuckets < 0 || declaredBuckets > REFUSAL_BUCKETS
				|| largestPatchNodes < 0 || largestPatchNodes > declaredBuckets * SIDE * SIDE) {
			throw new IllegalArgumentException("Invalid refused import counts");
		}
		if (files == 0) return 64;
		int total = Math.addExact(previous, files);
		// files and found, both old and new directories, plus JDK 21 TimSort's
		// reference buffer and run stacks for Path sorting. No path bodies here.
		long lists = Math.multiplyExact(2L, directoryCharge(files, true));
		long sort = Math.addExact(arrayBytes(8L * Math.max(files, 256)), 2 * arrayBytes(4L * 49));
		long decode = Math.addExact(32L, arrayBytes(frameBytes));
		if (declaredBuckets != 0) decode = Math.addExact(decode, actualPatchImportBytes(declaredBuckets));

		// During transfer the cache and the identity set can retain different rows.
		// Include both generations of the paired JDK 21 IdentityHashMap table.
		long slots = 64;
		while (slots < 3L * total && slots < (1L << 30)) slots *= 2;
		long published = arrayBytes(8L * slots) + (slots == 64 ? 0 : arrayBytes(4L * slots));
		long transfer = Math.addExact(directoryCharge(total, true), published);
		if (largestPatchNodes != 0) {
			// Patch.nodes and sequential DualPivotQuicksort's possible merge copy and run indexes.
			long nodes = 2 * arrayBytes(8L * largestPatchNodes) + arrayBytes(4L * 5120) + arrayBytes(4L * 10240);
			transfer = Math.addExact(transfer, nodes);
		}
		// The old cache is still reachable while reading. The two list owners,
		// synchronized publisher wrappers, iterators and sorter have fixed shells.
		long read = Math.addExact(directoryCharge(previous, false), Math.max(sort, decode));
		long peak = Math.max(Math.addExact(read, published), transfer);
		return Math.addExact(decodedBytes, Math.addExact(2048L, Math.addExact(lists, peak)));
	}

	private static long patchTableBytes(int buckets, int expected, boolean peak) {
		if (buckets <= 0 || buckets > HashCommon.maxFill(1 << 30, Hash.DEFAULT_LOAD_FACTOR)) {
			throw new IllegalArgumentException("Invalid refused bucket count");
		}
		int capacity = HashCommon.arraySize(expected, Hash.DEFAULT_LOAD_FACTOR);
		long overlap = 0;
		// fastutil inserts the triggering mask into the old table before growing. Only references are moved.
		while (buckets > HashCommon.maxFill(capacity, Hash.DEFAULT_LOAD_FACTOR)) {
			int inserted = Math.incrementExact(HashCommon.maxFill(capacity, Hash.DEFAULT_LOAD_FACTOR));
			int next = HashCommon.arraySize(Math.incrementExact(inserted), Hash.DEFAULT_LOAD_FACTOR);
			if (next <= capacity) throw new IllegalArgumentException("Refused bucket directory cannot grow");
			long directories = Math.addExact(Buckets.directories(capacity), Buckets.directories(next));
			overlap = Math.max(overlap, Math.addExact(directories, Math.multiplyExact(MASK_BYTES, inserted)));
			capacity = next;
		}
		long retained = Math.addExact(Buckets.directories(capacity), Math.multiplyExact(MASK_BYTES, buckets));
		return Math.addExact(PATCH_BYTES, peak ? Math.max(retained, overlap) : retained);
	}

	/**
	 * Whole cache after transfer. Only use a proved bound on the number of distinct accepted patches, including
	 * prior entries. Limits bound each flood independently. Without a count bound admit growth on demand.
	 */
	public static long aprioriRefusedLandBytes(int maximumPatches, long maximumBytesPerPatch) {
		if (maximumBytesPerPatch < 0) throw new IllegalArgumentException("Negative patch size");
		return actualRefusedLandBytes(maximumPatches, Math.multiplyExact(maximumPatches, maximumBytesPerPatch));
	}

	/** Sum actualPatchBytes once per accepted patch. Retire the publisher's separate charge when ownership transfers. */
	public static long actualRefusedLandBytes(int acceptedPatches, long sumPatchBytes) {
		if (acceptedPatches < 0 || (acceptedPatches == 0 ? sumPatchBytes != 0 : sumPatchBytes <= 0)) {
			throw new IllegalArgumentException("Inconsistent refused patch totals");
		}
		return Math.addExact(Math.addExact(64L, directoryCharge(acceptedPatches, false)), sumPatchBytes);
	}

	/**
	 * Upper bound on the add observer's largest grant up to and including this many accepted patches.
	 * The node copy dies before directory growth. The latter includes the old directory already in the cache.
	 * Excludes the caller-owned incoming patch, flood and JDK sort internals.
	 */
	public static long aprioriPatchTransferBytes(int maximumPatches, Grid grid, Limits limits) {
		if (maximumPatches < 1) throw new IllegalArgumentException("Missing refused patch");
		return Math.max(arrayBytes(8L * patchLimit(grid, limits, false)), directoryCharge(maximumPatches, true));
	}

	/** Before add, reserve possible growth. A duplicate only needs the node copy and does not transfer ownership. */
	public static long actualPatchTransferBytes(int acceptedBefore, Patch incoming) {
		if (acceptedBefore < 0) throw new IllegalArgumentException("Negative patch count");
		long before = directoryCharge(acceptedBefore, false), after = directoryCharge(Math.incrementExact(acceptedBefore), false);
		return Math.max(arrayBytes(8L * incoming.nodeCount()), before == after ? 0L : Math.addExact(before, after));
	}

	private static long directoryCharge(int count, boolean overlap) {
		long previous = 0, capacity = 0;
		while (capacity < count) {
			previous = capacity;
			capacity = capacity == 0 ? 10 : Math.min(Integer.MAX_VALUE, capacity + capacity / 2);
		}
		long current = capacity == 0 ? 0L : arrayBytes(8L * capacity);
		return overlap && previous != 0 ? Math.addExact(current, arrayBytes(8L * previous)) : current;
	}

	/** A fastutil directory has a slot for zero in addition to its power-of-two table. */
	private static final class Buckets extends Long2ObjectOpenHashMap<long[]> {
		private transient GrantObserver grant;

		Buckets(int expected, GrantObserver grant) {
			super(expected);
			this.grant = grant;
		}

		static long directories(int capacity) {
			return 2L * arrayBytes(8L * (capacity + 1L));
		}

		long bytes() {
			// The erased value directory is Object[], even though every occupied slot contains a long[].
			Object[] values = this.value;
			return arrayBytes(8L * this.key.length) + arrayBytes(8L * values.length) + MASK_BYTES * this.size();
		}

		long[] newMask(long ignored) {
			if (this.grant != GrantObserver.NONE) this.grant.resize(PATCH_BYTES + this.bytes() + MASK_BYTES);
			return new long[WORDS];
		}

		@Override protected void rehash(int capacity) {
			// The triggering mask is already in the old table. Rehash copies references only.
			if (this.grant != GrantObserver.NONE) this.grant.resize(PATCH_BYTES + this.bytes() + directories(capacity));
			super.rehash(capacity);
			if (this.grant != GrantObserver.NONE) this.grant.resize(PATCH_BYTES + this.bytes());
		}
	}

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
		private final Buckets buckets;
		private final int nodes;

		private Patch(Grid grid, Limits limits, @Nullable IncompleteReason reason, Buckets buckets, int nodes) {
			buckets.grant = GrantObserver.NONE;
			this.grid = grid; this.limits = limits; this.reason = reason; this.buckets = buckets; this.nodes = nodes;
		}

		/** Packed grid coordinates (unit: the grid's spacing); duplicates are ignored. */
		public static Patch of(Grid grid, Limits limits, @Nullable IncompleteReason reason, long[] packedNodes) {
			return of(grid, limits, reason, packedNodes, GrantObserver.NONE);
		}

		public static Patch of(Grid grid, Limits limits, @Nullable IncompleteReason reason, long[] packedNodes, GrantObserver grant) {
			Objects.requireNonNull(grid); Objects.requireNonNull(limits);
			if (packedNodes.length == 0) throw new IllegalArgumentException("A refused patch needs land");
			if (grid == Grid.COARSE && reason != null) throw new IllegalArgumentException("Coarse refusals are identity-limit refusals");
			try {
				grant.resize(PATCH_BYTES + Buckets.directories(HashCommon.arraySize(Hash.DEFAULT_INITIAL_SIZE, Hash.DEFAULT_LOAD_FACTOR)));
				var buckets = new Buckets(Hash.DEFAULT_INITIAL_SIZE, grant);
				LongFunction<long[]> allocate = buckets::newMask;
				int count = 0;
				for (long node : packedNodes) {
					int x = HydrologyDomainDescriptor.unpackX(node), z = HydrologyDomainDescriptor.unpackZ(node);
					long[] mask = buckets.computeIfAbsent(bucket(x, z), allocate);
					int bit = bit(x, z);
					if ((mask[bit >>> 6] & 1L << bit) == 0) { mask[bit >>> 6] |= 1L << bit; count++; }
				}
				return new Patch(grid, limits, reason, buckets, count);
			} finally { grant.resize(0L); }
		}

		/** The store's form: sorted bucket keys and their masks. */
		public static Patch ofBuckets(Grid grid, Limits limits, @Nullable IncompleteReason reason, long[] keys, long[][] masks) {
			return ofBuckets(grid, limits, reason, keys, masks, GrantObserver.NONE);
		}

		public static Patch ofBuckets(Grid grid, Limits limits, @Nullable IncompleteReason reason, long[] keys, long[][] masks, GrantObserver grant) {
			Objects.requireNonNull(grid); Objects.requireNonNull(limits);
			if (keys.length == 0 || keys.length != masks.length) throw new IllegalArgumentException("A refused patch needs land");
			if (grid == Grid.COARSE && reason != null) throw new IllegalArgumentException("Coarse refusals are identity-limit refusals");
			try {
				grant.resize(PATCH_BYTES + Buckets.directories(HashCommon.arraySize(keys.length, Hash.DEFAULT_LOAD_FACTOR)) + MASK_BYTES * keys.length);
				var buckets = new Buckets(keys.length, grant);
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
			} finally { grant.resize(0L); }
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
		public int bucketCount() { return this.buckets.size(); }
		long retainedBytes() { return PATCH_BYTES + LEGACY_BUCKET_BYTES * this.buckets.size(); }
		/** Fixed patch/map allowance, both allocated directories and one four-word mask per occupied bucket. */
		public long bytes() { return PATCH_BYTES + this.buckets.bytes(); }

		public boolean contains(int gridX, int gridZ) {
			long[] mask = this.buckets.get(bucket(gridX, gridZ));
			int bit = bit(gridX, gridZ);
			return mask != null && (mask[bit >>> 6] & 1L << bit) != 0;
		}

		/** Sorted packed nodes, rebuilt from the masks (a patch does not keep its node list). */
		public long[] nodes() {
			long[] sorted = new long[this.nodes];
			int next = 0;
			for (var entry : this.buckets.long2ObjectEntrySet()) {
				int bx = HydrologyDomainDescriptor.unpackX(entry.getLongKey()), bz = HydrologyDomainDescriptor.unpackZ(entry.getLongKey());
				long[] mask = entry.getValue();
				for (int word = 0; word < WORDS; word++) {
					for (long bits = mask[word]; bits != 0; bits &= bits - 1) {
						int i = word * Long.SIZE + Long.numberOfTrailingZeros(bits);
						sorted[next++] = HydrologyDomainDescriptor.pack(bx * SIDE + i % SIDE, bz * SIDE + i / SIDE);
					}
				}
			}
			Arrays.sort(sorted);
			return sorted;
		}

		/** The same typed failure the flood threw, located at the query (so the answer never depends on lookup order). */
		public RuntimeException failure(int blockX, int blockZ) {
			return this.reason == null ? new LandmassLimitException(this.limits) : new FineDiscoveryLimitException(this.reason, this.limits, blockX, blockZ);
		}
	}

	private static final Patch[] EMPTY = new Patch[0];
	private Patch[] patches = EMPTY;
	private int size;
	private long retained, patchBytes;

	/** The first patch on this grid and limits that holds the block's grid node, or null. */
	public synchronized @Nullable Patch find(Grid grid, Limits limits, int blockX, int blockZ) {
		int gx = Math.floorDiv(blockX, grid.spacing), gz = Math.floorDiv(blockZ, grid.spacing);
		for (int i = 0; i < this.size; i++) {
			Patch patch = this.patches[i];
			if (patch.grid == grid && patch.limits.equals(limits) && patch.contains(gx, gz)) return patch;
		}
		return null;
	}

	/** Returns false when every node of the patch was already refused on its grid and limits. */
	public synchronized boolean add(Patch patch) {
		return this.add(patch, GrantObserver.NONE);
	}

	/** The incoming patch is already owned. Check its nodes before growing the insertion-ordered directory. */
	public synchronized boolean add(Patch patch, GrantObserver grant) {
		Objects.requireNonNull(patch);
		try {
			grant.resize(arrayBytes(8L * patch.nodeCount()));
			if (!this.hasNewNode(patch)) return false;
			if (this.size == this.patches.length) {
				int next = this.size == 0 ? 10 : (int) Math.min(Integer.MAX_VALUE, this.size + (long) this.size / 2);
				grant.resize(this.directoryBytes() + arrayBytes(8L * next));
				this.patches = Arrays.copyOf(this.patches, next);
			}
			this.patches[this.size++] = patch;
			this.retained += patch.retainedBytes();
			this.patchBytes = Math.addExact(this.patchBytes, patch.bytes());
			return true;
		} finally { grant.resize(0L); }
	}

	private boolean hasNewNode(Patch patch) {
		for (long node : patch.nodes()) {
			int x = HydrologyDomainDescriptor.unpackX(node), z = HydrologyDomainDescriptor.unpackZ(node);
			if (this.find(patch.grid, patch.limits, x * patch.grid.spacing, z * patch.grid.spacing) == null) return true;
		}
		return false;
	}

	private long directoryBytes() { return this.patches == EMPTY ? 0L : arrayBytes(8L * this.patches.length); }
	public synchronized List<Patch> patches() { return List.copyOf(Arrays.asList(this.patches).subList(0, this.size)); }
	public synchronized long retainedBytes() { return 64L + this.retained + 16L * this.size; }
	/** Includes the full reference directory. A patch also held by the publisher must only be charged once. */
	public synchronized long bytes() { return Math.addExact(64L + this.directoryBytes(), this.patchBytes); }

	private static long bucket(int x, int z) { return HydrologyDomainDescriptor.pack(Math.floorDiv(x, SIDE), Math.floorDiv(z, SIDE)); }
	private static int bit(int x, int z) { return Math.floorMod(z, SIDE) * SIDE + Math.floorMod(x, SIDE); }
}
