package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/** Resolver-local snapshots of a pure sampler: once full, the memo starts over (review B M3) rather than ceasing to retain. */
final class TerrainSampleMemo implements TerrainSurfaceSampler {
	private static final int SNAPSHOT_FIELDS = 6;
	private static final int PAGE_SHIFT = 6;
	private static final int PAGE_SIZE = 1 << PAGE_SHIFT;
	private static final int PAGE_MASK = PAGE_SIZE - 1;
	private static final int FIRST_PAGES = 8;
	private final TerrainSurfaceSampler sampler;
	private final int capacity;
	private final Long2IntOpenHashMap samples;
	private int[][] snapshots;

	/** The sampler this memo keeps snapshots of. */
	TerrainSurfaceSampler delegate() { return this.sampler; }

	TerrainSampleMemo(TerrainSurfaceSampler sampler, int capacity) {
		this.sampler = sampler;
		this.capacity = capacity;
		this.samples = new Long2IntOpenHashMap(Math.min(capacity, PAGE_SIZE));
	}

	@Override
	public void sample(int blockX, int blockZ, Sample output) {
		long key = HydrologyDomainDescriptor.pack(blockX, blockZ);
		// Indices are one-based so the map's zero default remains a miss, including for the zero coordinate key.
		int hit = this.samples.get(key);
		if (hit != 0) {
			int index = hit - 1;
			int[] page = this.snapshots[index >>> PAGE_SHIFT];
			int offset = (index & PAGE_MASK) * SNAPSHOT_FIELDS;
			output.set(Float.intBitsToFloat(page[offset]), Float.intBitsToFloat(page[offset + 1]),
				Float.intBitsToFloat(page[offset + 2]), Float.intBitsToFloat(page[offset + 3]), page[offset + 4], page[offset + 5]);
			return;
		}
		int before = this.samples.size();
		this.sampler.sample(blockX, blockZ, output);
		int size = this.samples.size();
		if (size >= this.capacity && this.capacity > 0) {
			this.samples.clear();
			before = size = 0;
		}
		if (size < this.capacity) {
			int continentEdge = Float.floatToRawIntBits(output.continentEdge());
			int height = Float.floatToRawIntBits(output.height());
			int shallowOcean = Float.floatToRawIntBits(output.shallowOcean());
			int water = Float.floatToRawIntBits(output.water());
			int continentCellX = output.continentCellX();
			int continentCellZ = output.continentCellZ();
			// A delegate may have admitted the same key recursively before returning.
			int existing = size == before ? 0 : this.samples.get(key);
			int index = existing == 0 ? size : existing - 1;
			int[] page = snapshotPage(index);
			int offset = (index & PAGE_MASK) * SNAPSHOT_FIELDS;
			page[offset] = continentEdge;
			page[offset + 1] = height;
			page[offset + 2] = shallowOcean;
			page[offset + 3] = water;
			page[offset + 4] = continentCellX;
			page[offset + 5] = continentCellZ;
			this.samples.put(key, index + 1);
		}
	}

	private int[] snapshotPage(int index) {
		int pageIndex = index >>> PAGE_SHIFT;
		int allPages = (this.capacity - 1) / PAGE_SIZE + 1;
		// Most memos answer one question and end with a handful of pages, which fill one after the other.
		if (this.snapshots == null) this.snapshots = new int[Math.min(allPages, FIRST_PAGES)][];
		else if (pageIndex == this.snapshots.length) this.snapshots = Arrays.copyOf(this.snapshots, Math.min(allPages, pageIndex * 2));
		int[] page = this.snapshots[pageIndex];
		if (page == null) {
			int entries = Math.min(PAGE_SIZE, this.capacity - pageIndex * PAGE_SIZE);
			this.snapshots[pageIndex] = page = new int[entries * SNAPSHOT_FIELDS];
		}
		return page;
	}
}
