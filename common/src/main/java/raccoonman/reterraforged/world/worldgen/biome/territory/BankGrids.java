package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.RiverWaits;

/** Direct, unfiltered banks of one generator. Only the final site bytes survive a vote. */
public final class BankGrids {
	private static final int MAX_BYTES = 2 * 1024 * 1024;
	private static final byte[] DRY = {};
	private final Size extent;
	private final FluvialOverlay overlay;
	private final int side, padding;
	private volatile @Nullable Store store;

	public BankGrids(Size extent, FluvialOverlay overlay) {
		this.extent = extent;
		this.overlay = overlay;
		this.side = extent.total() / 4;
		this.padding = extent.border() / 4;
		// One mask, its array header, the two records and a slot. Work space belongs to active reads only.
		int bytes = (this.side + 4) * (this.side + 4) + 128;
		this.store = new Store(Integer.highestOneBit(Math.min(1024, (MAX_BYTES - 128) / bytes)));
	}

	public void close() {
		this.store = null;
	}

	// Both origins include the sample's phase within a quart. A heightmap is a landscape, not a value.
	private record Key(Heightmap map, CellLookup owner, int left, int top) {
		boolean matches(Heightmap map, CellLookup owner, int left, int top) {
			return this.map == map && this.owner == owner && this.left == left && this.top == top;
		}

		@Override public boolean equals(Object obj) {
			return obj instanceof Key b && matches(b.map, b.owner, b.left, b.top);
		}

		@Override public int hashCode() {
			return 31 * (31 * this.left + this.top) + System.identityHashCode(this.map);
		}
	}

	private record Ready(Key key, byte[] sites) {}

	private static final class Store {
		final AtomicReferenceArray<Ready> ready;
		final ConcurrentHashMap<Key, Work> active = new ConcurrentHashMap<>();

		Store(int slots) {
			this.ready = new AtomicReferenceArray<>(slots);
		}
	}

	int site(Heightmap map, CellLookup owner, int left, int top, int x, int z) {
		Store current = this.store;
		int index = (((z - top) >> 2) + 2) * (this.side + 4) + ((x - left) >> 2) + 2;
		int x0 = left + this.extent.border(), z0 = top + this.extent.border();
		if (current == null || current.ready.length() == 0) {
			if (!RiverStrip.possible(this.overlay, x0 & ~3, z0 & ~3, this.extent.size())) return 0;
			BiomePatches grid = BiomePatches.read(map, owner, left, top, this.side, this.padding, null);
			return grid.site((x - left) >> 2, (z - top) >> 2).ordinal();
		}
		int tile = Math.floorDiv(x0, this.extent.size()) + 31 * Math.floorDiv(z0, this.extent.size());
		int slot = (tile + 131 * ((x & 3) + 4 * (z & 3))) & (current.ready.length() - 1);
		Ready ready = current.ready.get(slot);
		if (ready != null && ready.key.matches(map, owner, left, top)) return ready.sites == DRY ? 0 : ready.sites[index];
		Key key = new Key(map, owner, left, top);
		if (!RiverStrip.possible(this.overlay, x0 & ~3, z0 & ~3, this.extent.size())) {
			current.ready.set(slot, new Ready(key, DRY));
			return 0;
		}
		// A strip can only arrive from a seed at most twelve quarts away. The direct centre
		// can still be a hollow or a floodplain even if the filtered centre is open land.
		if (!RiverStrip.possible(this.overlay, x, z, 1)) {
			Site kind = Site.candidate(owner.lookup(x, z));
			if (kind == Site.NONE || kind == Site.GREEN_STRIP) return 0;
		}
		if (FluvialOverlayRegistry.global().onServerThread()) {
			return new Work().fill(key, current, slot)[index];
		}
		Work work = current.active.computeIfAbsent(key, k -> new Work());
		try {
			byte[] sites = work.fill(key, current, slot);
			return sites[index];
		} finally {
			current.active.remove(key, work);
		}
	}

	/** A second reader can take a different 32-block patch of the very same grid before waiting for the vote. */
	private final class Work implements RiverWaits.BankGrid {
		private final BiomePatches grid = new BiomePatches(side);
		private final RiverStrip river = this.grid.field(padding);
		// Line up with the point reader's 32-block terrain pages, even with a three-chunk margin.
		private final int offset = -padding & 7;
		private final int across = Math.ceilDiv(side + this.offset, 8);
		private final AtomicInteger next = new AtomicInteger();
		private final AtomicInteger remaining = new AtomicInteger(this.across * this.across);
		private final CompletableFuture<byte[]> answer = new CompletableFuture<>();
		private final CopyOnWriteArrayList<Thread> makers = new CopyOnWriteArrayList<>();

		@Override public boolean waitsFor(Thread worker) {
			return !this.answer.isDone() && this.makers.contains(worker);
		}

		byte[] fill(Key key, Store current, int slot) {
			Ready ready = current.ready.get(slot);
			if (ready != null && ready.key.equals(key) && ready.sites != DRY) return ready.sites;
			Thread maker = Thread.currentThread();
			this.makers.add(maker);
			try {
				for (int part; (part = this.next.getAndIncrement()) < this.across * this.across;) {
					int i = (part % this.across) * 8 - this.offset, j = (part / this.across) * 8 - this.offset;
					for (int z = Math.max(j, 0); z < Math.min(j + 8, side); z++) {
						for (int x = Math.max(i, 0); x < Math.min(i + 8, side); x++) {
							this.grid.point(key.map, key.owner, this.river, key.left, key.top, x, z);
						}
					}
					if (this.remaining.decrementAndGet() == 0) {
						byte[] sites = this.grid.vote(this.river, key.map, key.left, key.top, padding);
						current.ready.set(slot, new Ready(key, sites));
						this.answer.complete(sites);
						return sites;
					}
				}
			} catch (RuntimeException | Error failure) {
				this.answer.completeExceptionally(failure);
				throw failure;
			} finally {
				this.makers.remove(maker);
			}
			if (this.answer.isDone()) return this.answer.join();
			try (var reader = RiverWaits.joining(this)) {
				return this.answer.join();
			}
		}
	}
}
