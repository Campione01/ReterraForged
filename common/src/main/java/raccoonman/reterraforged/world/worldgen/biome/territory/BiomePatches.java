package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.Arrays;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;

/** Classify the finished quart grid once, while its neighbours are still unpacked. */
public final class BiomePatches {
	private static final int QUART = 4;
	private static final int MIN_LENGTH = 6, SMALL = 16;
	private static final byte WATER = -1, LAND = 0, STRIP = (byte) Site.GREEN_STRIP.ordinal();
	private static final Site[] SITES = Site.values();

	private final int stride, side;
	private final byte[] raw, result;
	private int[] groups, territories;

	BiomePatches(int side) {
		this.side = side;
		this.stride = side + 4;
		this.raw = new byte[this.stride * this.stride];
		this.result = new byte[this.raw.length];
		Arrays.fill(this.raw, WATER);
	}

	/** The caller owns the grid and can discard it once the two-bit sites are in the chunk handles. */
	public static BiomePatches prepare(Tile tile, Heightmap map, @Nullable FluvialOverlay overlay) {
		int border = tile.getBlockSize().border();
		int left = tile.getBlockX() - border, top = tile.getBlockZ() - border;
		int blocks = tile.getBlockSize().total();
		CellLookup cells = (x, z) -> x < left || z < top || x >= left + blocks || z >= top + blocks ? null
			: tile.getCellRaw(x - left, z - top);
		return read(map, cells, left, top, blocks / QUART, border / QUART, overlay);
	}

	static BiomePatches read(Heightmap map, CellLookup cells, int left, int top, int side, int padding, @Nullable FluvialOverlay overlay) {
		return read(map, cells, left, top, side, padding, overlay, side);
	}

	private static BiomePatches read(Heightmap map, CellLookup cells, int left, int top, int side, int padding, @Nullable FluvialOverlay overlay, int run) {
		var grid = new BiomePatches(side);
		boolean any = false;
		RiverStrip river = null;
		// In a preview the missing columns come from the point reader. Stay inside its bank and side patches.
		for (int leftQuart = 0; leftQuart < side; leftQuart += run) {
			int end = Math.min(leftQuart + run, side);
			for (int j = 0; j < side; j++) {
				int z = top + j * QUART;
				for (int i = leftQuart; i < end; i++) {
					int x = left + i * QUART;
					Cell cell = cells.lookup(x, z);
					if (cell == null) continue;
					if (RiverStrip.wetted(cell)) {
						if (river == null) river = new RiverStrip(side, grid.stride, padding);
						river.seed((j + 2) * grid.stride + i + 2, cell, map);
						continue;
					}
					byte kind = ground(cell, map, cells, x, z, overlay);
					grid.set(i, j, kind);
					any |= kind > LAND;
				}
			}
		}
		if (river != null) any |= grid.banks(river, map, cells, left, top, overlay);
		if (any) grid.finish(padding);
		return grid;
	}

	private static byte ground(Cell cell, Heightmap map, CellLookup cells, int x, int z, @Nullable FluvialOverlay overlay) {
		if (cell.height <= map.levels().water || FluvialLandform.holdsWater(cell.fluvialLandform)
				|| cell.terrain.isSubmerged() || cell.terrain.isCoast()) return WATER;
		// A wetland without fluvial marks may be outside this overlay.
		boolean possible = Site.groundMark(cell) && Site.candidate(cell) != Site.GREEN_STRIP && (cell.fluvialClass != 0
			|| cell.fluvialLandform != FluvialLandform.NONE || overlay == null || overlay.owns(x, z));
		Site site = possible ? Site.of(cell, map, true, x, z, cells) : Site.NONE;
		if (site != Site.NONE) site = BiomeGround.proposal(cell, map, x, z, site, false).site();
		return (byte) site.ordinal();
	}

	/** Expensive point reads give both the ground and the river field in one visit. */
	RiverStrip field(int padding) {
		this.territories = new int[this.raw.length];
		return new RiverStrip(this.side, this.stride, padding);
	}

	void point(Heightmap map, CellLookup cells, RiverStrip river, int left, int top, int i, int j) {
		int x = left + i * QUART, z = top + j * QUART;
		Cell cell = cells.lookup(x, z);
		if (cell == null) return;
		int p = (j + 2) * this.stride + i + 2;
		if (RiverStrip.wetted(cell)) {
			river.seed(p, cell, map);
		} else {
			this.raw[p] = ground(cell, map, cells, x, z, null);
			if (this.raw[p] != WATER) this.bank(river, p, cell, map);
		}
	}

	byte[] vote(RiverStrip river, Heightmap map, int left, int top, int padding) {
		this.spread(river, map, left, top, null);
		this.finish(padding);
		return this.result;
	}

	private boolean bank(RiverStrip river, int p, Cell cell, Heightmap map) {
		this.territories[p] = Float.floatToIntBits(cell.macroBiomeId);
		if (this.raw[p] != LAND || Site.candidate(cell) != Site.GREEN_STRIP || !Site.mainland(cell, map)) return false;
		river.ground(p, map.levels().scale(cell.height));
		return true;
	}

	/** Ordinary dry tiles never allocate or evaluate a river field. */
	private boolean banks(RiverStrip river, Heightmap map, CellLookup cells, int left, int top, @Nullable FluvialOverlay overlay) {
		boolean open = false;
		this.territories = new int[this.raw.length];
		for (int j = 0; j < this.side; j++) {
			for (int i = 0, p = (j + 2) * this.stride + 2; i < this.side; i++, p++) {
				if (this.raw[p] == WATER) continue;
				Cell cell = cells.lookup(left + i * QUART, top + j * QUART);
				open |= this.bank(river, p, cell, map);
			}
		}
		return open && this.spread(river, map, left, top, overlay);
	}

	private boolean spread(RiverStrip river, Heightmap map, int left, int top, @Nullable FluvialOverlay overlay) {
		river.spread();
		int seed = map.climate() == null ? 0 : map.climate().randomSeed();
		boolean any = false;
		for (int j = 0; j < this.side; j++) {
			int z = top + j * QUART;
			for (int i = 0, p = (j + 2) * this.stride + 2; i < this.side; i++, p++) {
				int x = left + i * QUART;
				if (river.includes(p, x, z, seed) && (overlay == null || overlay.owns(x, z))) {
					this.raw[p] = STRIP;
					any = true;
				}
			}
		}
		return any;
	}

	void set(int x, int z, byte kind) {
		this.raw[(z + 2) * this.stride + x + 2] = kind;
	}

	Site site(int x, int z) {
		return SITES[this.result[(z + 2) * this.stride + x + 2]];
	}

	public int chunk(int x, int z) {
		int mask = 0;
		for (int dz = 0; dz < 4; dz++) {
			int p = (z + dz + 2) * this.stride + x + 2;
			for (int dx = 0; dx < 4; dx++) mask |= this.result[p + dx] << (dz * 8 + dx * 2);
		}
		return mask;
	}

	/** A bounded search keeps the original unfiltered source and clips it to the tile of each centre. */
	public static final class Search implements CellLookup {
		private final CellLookup source;
		private final @Nullable TileCache tiles;
		private final Window window;
		private final boolean confirmingBiome;
		private long owner;

		public Search(CellLookup source, @Nullable TileCache tiles, FluvialOverlay overlay, boolean confirmingBiome) {
			this.source = source;
			this.tiles = tiles;
			this.confirmingBiome = confirmingBiome && tiles != null;
			this.window = this.confirmingBiome ? tiles.getGenerator().bankWindow(this)
				: new Window(this, Size.make(128, 48), overlay);
		}

		public Window at(int x, int z) {
			this.owner = this.tile(x, z);
			return this.window;
		}

		private long tile(int x, int z) {
			if (this.tiles == null) return 0;
			return (long) this.tiles.chunkToTile(x >> 4) << 32 | Integer.toUnsignedLong(this.tiles.chunkToTile(z >> 4));
		}

		@Override
		public Cell lookup(int x, int z) {
			return this.tile(x, z) == this.owner ? this.source.lookup(x, z) : null;
		}
	}

	/**
	 * World generation shares direct grids. Searches and previews own local patches because their input is clipped to a search
	 * or supplied by the current frame. A map is read row by row, so a row of patches has to stay.
	 */
	public static final class Window implements CellLookup {
		private static final int KEPT = 8;
		private final CellLookup source;
		private final Size extent;
		private final @Nullable FluvialOverlay overlay;
		private final Patch[] patches;
		private final int frameTiles;
		private final @Nullable BankGrids direct;

		public Window(CellLookup source) {
			this(source, source instanceof Tile tile ? tile.getBlockSize() : Size.make(128, 48));
		}

		public Window(CellLookup source, Size extent) {
			this(source, extent, null);
		}

		public Window(CellLookup source, Size extent, @Nullable FluvialOverlay overlay) {
			this(source, extent, overlay, 0, null);
		}

		public Window(CellLookup source, Size extent, FluvialOverlay overlay, BankGrids direct) {
			this(source, extent, overlay, 0, direct);
		}

		/** A frame has one row reader. Keep every tile it can reach, including neighbours and all quart phases. */
		public static Window preview(CellLookup source, Size extent, @Nullable FluvialOverlay overlay) {
			int margin = Math.ceilDiv(extent.border() + 12, extent.size());
			return new Window(source, extent, overlay, BiomeGround.NEAR_BLOCKS + 3 + 2 * margin, null);
		}

		private Window(CellLookup source, Size extent, @Nullable FluvialOverlay overlay, int frameTiles, @Nullable BankGrids direct) {
			this.direct = direct;
			this.frameTiles = frameTiles;
			this.patches = new Patch[frameTiles == 0 ? KEPT : frameTiles * frameTiles * QUART * QUART];
			this.extent = extent;
			this.overlay = overlay;
			if (source instanceof Tile tile) {
				int size = tile.getBlockSize().size();
				this.source = (x, z) -> Integer.compareUnsigned(x - tile.getBlockX(), size) < 0
					&& Integer.compareUnsigned(z - tile.getBlockZ(), size) < 0 ? tile.lookup(x, z) : null;
			} else {
				this.source = source;
			}
		}

		@Override
		public Cell lookup(int x, int z) {
			return this.source.lookup(x, z);
		}

		@Override
		public byte landform(int x, int z) {
			return this.source.landform(x, z);
		}

		boolean confirmingBiome() {
			return this.source instanceof Search search && search.confirmingBiome;
		}

		private int slot(int x, int z) {
			int tx = Math.floorDiv(x, this.extent.size()), tz = Math.floorDiv(z, this.extent.size());
			if (this.frameTiles == 0) return (tx + 3 * tz) & (KEPT - 1);
			int tile = Math.floorMod(tz, this.frameTiles) * this.frameTiles + Math.floorMod(tx, this.frameTiles);
			return (tile * QUART + (z & 3)) * QUART + (x & 3);
		}

		/** Missing frame samples live in the same patch as their site mask, shared by overlapping margins. */
		public Cell outside(int x, int z, CellLookup compute) {
			int slot = this.slot(x, z);
			int mask = ~this.extent.mask() | 3;
			int left = (x & mask) - this.extent.border(), top = (z & mask) - this.extent.border();
			Patch patch = this.patches[slot];
			int side = this.extent.size() / QUART;
			if (patch == null || patch.left != left || patch.top != top) {
				this.patches[slot] = patch = new Patch(left, top, null, 0, null, new Cell[side * side]);
			} else if (patch.extra == null) {
				this.patches[slot] = patch = new Patch(left, top, patch.map, patch.owner, patch.grid, new Cell[side * side]);
			}
			int at = (this.extent.mask(z) >> 2) * side + (this.extent.mask(x) >> 2);
			Cell cell = patch.extra[at];
			return cell != null ? cell : (patch.extra[at] = compute.lookup(x, z));
		}

		Site site(Heightmap map, int x, int z) {
			return this.site(map, x, z, Site.GREEN_STRIP);
		}

		Site site(Heightmap map, int x, int z, Site candidate) {
			int mask = ~this.extent.mask() | 3;
			int left = (x & mask) - this.extent.border(), top = (z & mask) - this.extent.border();
			if (this.direct != null) return SITES[this.direct.site(map, this.source, left, top, x, z)];
			int slot = this.slot(x, z);
			Patch patch = this.patches[slot];
			Search search = this.source instanceof Search bounded ? bounded : null;
			long owner = search == null ? 0 : search.owner;
			boolean known = patch != null && patch.left == left && patch.top == top && patch.map == map && patch.owner == owner;
			if (!known || patch.grid == null) {
				if (known && candidate == Site.GREEN_STRIP) return Site.NONE;
				if (search != null && search.confirmingBiome) {
					int site = search.tiles.finishedSite(x, z);
					if (site >= 0) return SITES[site];
				}
				if (candidate == Site.GREEN_STRIP && this.overlay != null && !RiverStrip.possible(this.overlay,
						x & ~this.extent.mask(), z & ~this.extent.mask(), this.extent.size())) {
					// A dry window can still contain a wooded hollow or floodplain.
					this.patches[slot] = new Patch(left, top, map, owner, null, patch == null ? null : patch.extra);
					return Site.NONE;
				}
				BiomePatches grid;
				if (search != null && search.confirmingBiome) {
					grid = search.tiles.getGenerator().locateBanks((int) (owner >> 32), (int) owner);
				} else {
					int side = this.extent.total() / QUART;
					grid = read(map, this.source, left, top, side, this.extent.border() / QUART, null, this.frameTiles == 0 ? side : 32 / QUART);
				}
				grid.groups = grid.territories = null;
				// Reading the grid itself may have filled the missing columns of this patch.
				Patch filled = this.frameTiles == 0 ? null : this.patches[slot];
				this.patches[slot] = patch = new Patch(left, top, map, owner, grid, filled == null ? null : filled.extra);
			}
			return patch.grid.site((x - left) >> 2, (z - top) >> 2);
		}

		private record Patch(int left, int top, @Nullable Heightmap map, long owner, @Nullable BiomePatches grid, @Nullable Cell[] extra) {}
	}

	void finish() {
		this.finish(0);
	}

	void finish(int padding) {
		int s = this.stride;
		boolean green = false;
		for (int z = 2; z < this.side + 2; z++) {
			for (int p = z * s + 2, end = p + this.side; p < end; p++) {
				byte kind = this.raw[p];
				if (kind <= LAND) {
					this.result[p] = kind;
					continue;
				}
				int neighbours = (this.raw[p - 1] == kind ? 1 : 0) + (this.raw[p + 1] == kind ? 1 : 0)
					+ (this.raw[p - s] == kind ? 1 : 0) + (this.raw[p + s] == kind ? 1 : 0);
				if (neighbours < 2) continue;
				if (kind == STRIP) {
					green = true;
					// Leave the water's edge to the tip. The shoulders need continuing bank on both sides.
					if (!this.atWater(p) && !this.continues(p, 1, s) && !this.continues(p, s, 1)) continue;
				}
				this.result[p] = kind;
			}
		}
		if (green) this.shape(padding);
		for (int p = 0; p < this.result.length; p++) if (this.result[p] < LAND) this.result[p] = LAND;
	}

	private boolean atWater(int p) {
		return this.raw[p - 1] == WATER || this.raw[p + 1] == WATER || this.raw[p - this.stride] == WATER || this.raw[p + this.stride] == WATER;
	}

	private boolean continues(int p, int along, int across) {
		return this.bankAt(p - along, across) && this.bankAt(p + along, across);
	}

	private boolean bankAt(int p, int across) {
		return this.raw[p] == STRIP || this.raw[p - across] == STRIP || this.raw[p + across] == STRIP;
	}

	// Two linear component passes. First protect the little pieces of old land a bend would cut off.
	// Then require a long enough continuous bank after pulling the ends in.
	private void shape(int padding) {
		int s = this.stride;
		this.groups = new int[this.raw.length];
		if (this.territories == null) this.territories = new int[this.raw.length];
		this.label(false, padding);
		boolean retreat = false;
		for (int p = 2 * s; p < this.raw.length - 2 * s; p++) {
			if (this.result[p] != STRIP) continue;
			if (this.smallLand(p - 1) || this.smallLand(p + 1) || this.smallLand(p - s) || this.smallLand(p + s)) {
				this.raw[p] = -2;
				retreat = true;
			}
		}
		if (retreat) {
			// At a corner even a quarter of the retreat must have room for sixteen quarts.
			for (int distance = 2; distance <= 5; distance++) {
				for (int p = 2 * s; p < this.raw.length - 2 * s; p++) {
					if (this.raw[p] != STRIP || this.result[p] != STRIP) continue;
					if (this.raw[p - 1] == -distance || this.raw[p + 1] == -distance || this.raw[p - s] == -distance || this.raw[p + s] == -distance) {
						this.raw[p] = (byte) (-distance - 1);
					}
				}
			}
			for (int p = 0; p < this.raw.length; p++) if (this.raw[p] < WATER) this.result[p] = LAND;
		}
		this.label(true, padding);
		this.trimShortBanks();
	}

	// A broad strip needs six quarts of length. A thin one must also cover one chunk's worth of land.
	private void trimShortBanks() {
		int s = this.stride;
		Arrays.fill(this.raw, LAND);
		int[] starts = this.territories;
		Arrays.fill(starts, 0);
		for (int p = 0; p < this.result.length; p++) {
			if (this.result[p] != STRIP) continue;
			int root = this.root(p);
			int x = p % s, z = p / s;
			int start = starts[root];
			if (start == 0) {
				starts[root] = p;
			} else {
				if (z - start / s >= MIN_LENGTH - 1) this.raw[root] = STRIP;
				if (x < start % s) starts[root] = start - start % s + x;
			}
		}
		for (int p = 0; p < this.result.length; p++) {
			if (this.result[p] != STRIP) continue;
			int root = this.root(p);
			if (p % s - starts[root] % s >= MIN_LENGTH - 1) this.raw[root] = STRIP;
		}
		for (int p = 0; p < this.result.length; p++) {
			if (this.result[p] != STRIP) continue;
			int root = this.root(p);
			if (this.raw[root] != STRIP || -this.groups[root] < SMALL) this.result[p] = LAND;
		}
	}

	private boolean smallLand(int p) {
		return this.groups[p] != 0 && -this.groups[this.root(p)] < SMALL;
	}

	private void label(boolean green, int padding) {
		int s = this.stride;
		Arrays.fill(this.groups, 0);
		int first = 2 + padding, last = this.side + 2 - padding;
		int from = green ? 2 : first, to = green ? this.side + 2 : last;
		for (int z = from; z < to; z++) {
			for (int x = from, p = z * s + x; x < to; x++, p++) {
				if (this.result[p] == WATER || (this.result[p] == STRIP) != green) continue;
				this.groups[p] = -1;
				if (this.groups[p - 1] != 0) this.connect(p, p - 1, x == first || x == last);
				if (this.groups[p - s] != 0) this.connect(p, p - s, z == first || z == last);
			}
		}
	}

	// A bank can cross the margin along the water or extend across it from a river in the padding.
	// In the latter case the whole shoulder must still be attached after the retreat.
	private void connect(int p, int q, boolean crossing) {
		if (this.territories[p] != this.territories[q]) return;
		if (!crossing || this.atWater(p) && this.atWater(q)
				|| this.reachesWater(p, p - q) || this.reachesWater(q, q - p)) this.join(p, q);
	}

	private boolean reachesWater(int p, int step) {
		int axis = Math.abs(step) == 1 ? p % this.stride : p / this.stride;
		int room = step > 0 ? this.side + 1 - axis : axis - 2;
		int end = Math.min(room, RiverStrip.MAX_REACH / QUART);
		for (int i = 0; i < end; i++) {
			int next = p + step;
			if (this.result[next] == WATER) return true;
			if (this.result[next] != STRIP || this.territories[next] != this.territories[p]) break;
			p = next;
		}
		return false;
	}

	private int root(int p) {
		while (this.groups[p] > 0) {
			int q = this.groups[p];
			if (this.groups[q] > 0) this.groups[p] = this.groups[q];
			p = q;
		}
		return p;
	}

	private void join(int p, int q) {
		int a = this.root(p), b = this.root(q);
		if (a == b) return;
		if (this.groups[a] > this.groups[b]) {
			int swap = a;
			a = b;
			b = swap;
		}
		this.groups[a] += this.groups[b];
		this.groups[b] = a;
	}

	static BiomeGround vote(BiomeGround centre, int x, int z, BiomeGround.Source proposals) {
		if (centre == BiomeGround.UNCHANGED) return centre;
		int yes = agrees(centre, proposals.at(x - QUART, z)) + agrees(centre, proposals.at(x + QUART, z));
		if (yes < 2) yes += agrees(centre, proposals.at(x, z - QUART));
		if (yes == 1) yes += agrees(centre, proposals.at(x, z + QUART));
		return yes >= 2 ? centre : BiomeGround.UNCHANGED;
	}

	private static int agrees(BiomeGround a, BiomeGround b) {
		if (a.site() != Site.NONE) return a.site() == b.site() ? 1 : 0;
		var first = a.neighbour();
		var second = b.neighbour();
		return first != null && second != null && first.x() == second.x() && first.z() == second.z() ? 1 : 0;
	}
}
