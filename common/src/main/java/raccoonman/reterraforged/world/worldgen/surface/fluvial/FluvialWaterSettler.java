package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

/**
 * Settles the planned water of a square of columns by the game's own fluid rules (FlowingFluid in 1.21.1), so that what placement
 * writes is a fixed point: no fluid tick, spread or freeze of the game changes it afterwards.
 * <p>
 * The rules, per water block: a source never changes. Any other water block becomes a source when two horizontal neighbours are
 * sources and the block below is solid or a source (the infinite-source rule); else it is falling water (level 8) when water is
 * directly above; else it holds the largest horizontal neighbour amount minus one (sources and falling water count 8), and drains
 * when that is zero. A water block spreads into open space below it, and sideways when it is a source or stands on something
 * solid. The game freezes only the exposed top block of a column, and only a source.
 * <p>
 * Water lives in wetted columns from the block above the bed; every other column is solid, because placement seals dry ground
 * next to water. Two monotone phases, so the result does not depend on the order of updates:
 * <ol>
 * <li>adding: still columns (no lower wetted neighbour) are sources, and so is what a flood from beyond the square is known to
 * fill; every other planned block, and the falls of steps of two or more blocks, start as water of unknown amount; amounts and
 * conversions only rise, and spreading only adds water;</li>
 * <li>removing: exposed sources where the game freezes become ice, and water left without supply drains.</li>
 * </ol>
 * Columns outside the square count as solid, so a caller keeps only the middle of a large enough square. The outermost ring of
 * the square is read for its planned tops (so an edge column with a lower neighbour outside is not taken for still water); a ring
 * column the caller gives fixed blocks holds them throughout (the water the channel brings in from beyond the square) and spreads
 * like any other, and every other ring column is solid in the settle itself.
 */
final class FluvialWaterSettler {
	static final byte AIR = 0, UNKNOWN = 1, FALLING = 9, SOURCE = 10, SOLID = 11, ICE = 12;
	// Codes 2..8 are flowing water of amount 1..7 (block level 7..1).

	@FunctionalInterface
	interface Freezer {
		/** Whether the game freezes an exposed water source at this position. */
		boolean freezes(int x, int y, int z);
	}

	private final int sizeX, sizeZ, originX, originZ, yLo, height;
	private final boolean[] wet, fixed;
	private final int[] bed;
	private final byte[] state;
	private final WarmColumns warm;
	private final boolean cut;

	/** Fixed Q4 supply, held and charged by the caller independently of the mutable settlement. */
	static final class WarmRing {
		private final int[] sources, high;
		private final byte[] tips;

		WarmRing(int columns) {
			this.sources = new int[columns];
			this.high = new int[columns];
			this.tips = new byte[columns];
		}

		void put(int index, int sourceTop, int high, byte tip) {
			this.sources[index] = sourceTop;
			this.high[index] = high;
			this.tips[index] = tip;
		}

		static long bytes(int columns) {
			return 48L + 2 * arrayBytes(4L * columns) + arrayBytes(columns);
		}

		long bytes() {
			return 48L + arrayBytes(4L * this.sources.length) + arrayBytes(4L * this.high.length) + arrayBytes(this.tips.length);
		}
	}

	/**
	 * From the bed up: sources, falling water, a tip at tipY and any UNKNOWN blocks added
	 * above it since the column's last visit. An earlier tip still supplies its original
	 * amount to neighbours until it is visited again. A dry prefix ends at the bed.
	 */
	private static final class WarmColumns {
		final int[] sources, tipY, high;
		final byte[] tips;

		WarmColumns(int columns) {
			this.sources = new int[columns];
			this.tipY = new int[columns];
			this.high = new int[columns];
			this.tips = new byte[columns];
		}

		byte get(int i, int y) {
			if (y > this.high[i]) return AIR;
			if (y > this.tipY[i]) return UNKNOWN;
			if (y <= this.sources[i]) return SOURCE;
			return y == this.tipY[i] ? this.tips[i] : FALLING;
		}
	}

	/** Q4 supplies no rills and never freezes. The caller owns bed, top and ring. */
	static FluvialWaterSettler trial(int sizeX, int sizeZ, int originX, int originZ, int[] bed, int[] top, WarmRing ring) {
		return new FluvialWaterSettler(sizeX, sizeZ, originX, originZ, bed, top, null, null, null, false, ring,
			new WarmColumns(Math.multiplyExact(sizeX, sizeZ)));
	}

	static long aprioriTrialBytes(int columns) {
		// Settler, WarmColumns, three int arrays, tips, wet and fixed.
		return 80L + 48L + 3 * arrayBytes(4L * columns) + 3 * arrayBytes(columns);
	}

	long actualTrialBytes() {
		return 80L + 48L + arrayBytes(this.wet.length) + arrayBytes(this.fixed.length) + arrayBytes(this.warm.tips.length)
			+ arrayBytes(4L * this.warm.sources.length) + arrayBytes(4L * this.warm.tipY.length) + arrayBytes(4L * this.warm.high.length);
	}

	/**
	 * @param bed the bed block of each wetted column, indexed x + z * sizeX from (originX, originZ)
	 * @param top the planned top water block of each column, or {@link WaterSurfaceResolver#NO_WATER} for a dry one
	 */
	FluvialWaterSettler(int sizeX, int sizeZ, int originX, int originZ, int[] bed, int[] top) {
		this(sizeX, sizeZ, originX, originZ, bed, top, null);
	}

	/**
	 * @param ring null, or for each column of the outermost ring the blocks it holds from the block above its bed (codes as
	 * {@link #get}) or null for a solid one
	 */
	FluvialWaterSettler(int sizeX, int sizeZ, int originX, int originZ, int[] bed, int[] top, byte[][] ring) {
		this(sizeX, sizeZ, originX, originZ, bed, top, ring, null, null, false);
	}

	/**
	 * A joined rill may also begin with a still source backed by a lake at the same plane.
	 *
	 * @param flooded null, or for each column the highest source block a known flood gives it ({@link BroadFlood#NONE} for none)
	 * @param cut whether that flood was stopped before its end, so that no further source may form between two others
	 */
	FluvialWaterSettler(int sizeX, int sizeZ, int originX, int originZ, int[] bed, int[] top, byte[][] ring, boolean[] lakeFed,
			int[] flooded, boolean cut) {
		this(sizeX, sizeZ, originX, originZ, bed, top, ring, lakeFed, flooded, cut, null, null);
	}

	private FluvialWaterSettler(int sizeX, int sizeZ, int originX, int originZ, int[] bed, int[] top,
			byte[][] ring, boolean[] lakeFed, int[] flooded, boolean cut, WarmRing supply, WarmColumns warm) {
		this.cut = cut;
		this.warm = warm;
		this.sizeX = sizeX;
		this.sizeZ = sizeZ;
		this.originX = originX;
		this.originZ = originZ;
		this.wet = new boolean[sizeX * sizeZ];
		this.fixed = new boolean[sizeX * sizeZ];
		this.bed = bed;
		int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
		for (int i = 0; i < sizeX * sizeZ; i++) {
			int x = i % sizeX, z = i / sizeX;
			if (top[i] != WaterSurfaceResolver.NO_WATER && x > 0 && z > 0 && x < sizeX - 1 && z < sizeZ - 1) {
				this.wet[i] = true;
				lo = Math.min(lo, bed[i] + 1);
				hi = Math.max(hi, flooded == null ? top[i] : Math.max(top[i], flooded[i]));
			} else if (supply != null ? supply.tips[i] != AIR : ring != null && ring[i] != null && ring[i].length > 0) {
				this.wet[i] = true;
				this.fixed[i] = true;
				lo = Math.min(lo, bed[i] + 1);
				hi = Math.max(hi, supply == null ? bed[i] + ring[i].length : supply.high[i]);
			}
		}
		this.yLo = lo == Integer.MAX_VALUE ? 0 : lo;
		this.height = lo == Integer.MAX_VALUE ? 0 : hi - lo + 2;
		this.state = warm == null ? new byte[sizeX * sizeZ * Math.max(1, this.height)] : null;
		long spill = 0;
		long rows = (long) hi - lo + 2;
		for (int i = 0; i < sizeX * sizeZ; i++) {
			// The dense layout seeds falls using even an unfed outer top. A fall past
			// the last row writes UNKNOWN into the next columns before their own seeds.
			long prefix = spill;
			if (spill > 0) spill = Math.max(0, spill - rows);
			if (!this.wet[i]) {
				continue;
			}
			if (this.fixed[i]) {
				if (warm != null) {
					warm.sources[i] = supply.sources[i];
					warm.tips[i] = supply.tips[i];
					warm.tipY[i] = supply.high[i];
					warm.high[i] = initialHigh(supply.high[i], prefix, lo, hi);
					continue;
				}
				for (int k = 0; k < ring[i].length; k++) {
					this.set(i, bed[i] + 1 + k, ring[i][k]);
				}
				continue;
			}
			int lowest = Integer.MAX_VALUE;
			int fallTop = Integer.MIN_VALUE;
			for (int k = 0; k < 4; k++) {
				int n = this.neighbour(i, k);
				// Gravel without water of its own holds the pool beside it.
				if (n >= 0 && top[n] != WaterSurfaceResolver.NO_WATER && top[n] != bed[n]) {
					lowest = Math.min(lowest, top[n]);
					if (top[n] >= top[i] + 2) {
						fallTop = Math.max(fallTop, top[n]);
					}
				}
			}
			// Still water and a rill at a lake's rim seed sources. The other columns above a lower neighbour start unknown.
			boolean still = lowest >= top[i] || lakeFed != null && lakeFed[i];
			if (warm != null) {
				warm.sources[i] = warm.tipY[i] = still ? top[i] : bed[i];
				warm.tips[i] = still ? SOURCE : AIR;
				warm.high[i] = initialHigh(Math.max(top[i], fallTop), prefix, lo, hi);
				spill = Math.max(spill, (long) fallTop - hi - 1);
				// The legacy seed would hit the first position past the last column.
				long length = rows * this.wet.length;
				if (length <= Integer.MAX_VALUE && spill > rows * (this.wet.length - 1 - i)) {
					throw new ArrayIndexOutOfBoundsException("Index " + length + " out of bounds for length " + length);
				}
				continue;
			}
			int filled = flooded == null ? BroadFlood.NONE : flooded[i];
			for (int y = bed[i] + 1; y <= top[i]; y++) {
				this.set(i, y, still || y <= filled ? SOURCE : UNKNOWN);
			}
			for (int y = top[i] + 1; y <= Math.max(fallTop, filled); y++) {
				this.set(i, y, y <= filled ? SOURCE : UNKNOWN);
			}
		}
	}

	private static int initialHigh(int seed, long prefix, int lo, int hi) {
		return (int) Math.min(Integer.MAX_VALUE, Math.min((long) hi + 1, Math.max(seed, lo + prefix - 1)));
	}

	void addSourceAtBed(int i) {
		this.set(i, this.bed[i] + 1, SOURCE);
	}

	void settle(Freezer freezer) {
		if (this.warm != null) {
			this.settleWarm();
			return;
		}
		if (this.height == 0) {
			return;
		}
		boolean changed;
		do {
			changed = false;
			for (int i = 0; i < this.wet.length; i++) {
				if (!this.wet[i]) {
					continue;
				}
				for (int y = this.bed[i] + 1; y < this.yLo + this.height; y++) {
					byte code = this.get(i, y);
					if (code >= UNKNOWN && code <= FALLING && !this.fixed[i]) {
						byte next = this.computed(i, y);
						if (rank(next) > rank(code)) {
							this.set(i, y, next);
							changed = true;
						}
					}
					changed |= this.spread(i, y);
				}
			}
		} while (changed);
		do {
			changed = false;
			for (int i = 0; i < this.wet.length; i++) {
				if (!this.wet[i] || this.fixed[i]) {
					continue;
				}
				int top = this.waterTop(i);
				if (top != Integer.MIN_VALUE && this.get(i, top) == SOURCE && this.get(i, top + 1) == AIR
					&& freezer.freezes(this.originX + i % this.sizeX, top, this.originZ + i / this.sizeX)) {
					this.set(i, top, ICE);
					changed = true;
				}
				for (int y = this.bed[i] + 1; y < this.yLo + this.height; y++) {
					byte code = this.get(i, y);
					if (code >= UNKNOWN && code <= FALLING) {
						byte next = this.computed(i, y);
						if (next == UNKNOWN) {
							next = AIR;
						}
						if (rank(next) < rank(code)) {
							this.set(i, y, next);
							changed = true;
						}
					}
				}
			}
		} while (changed);
	}

	/**
	 * The same two passes and column order as settle. With no ice there are no gaps.
	 * Only sources and the first block above solid can spread. All sources in one
	 * column spread to the same neighbours, and the highest one fills down through
	 * every lower addition. Those new UNKNOWN blocks supply neither amount nor sources.
	 */
	private void settleWarm() {
		boolean changed;
		do {
			changed = false;
			for (int i = 0; i < this.wet.length; i++) {
				if (!this.wet[i] || this.warm.high[i] <= this.bed[i]) continue;
				if (!this.fixed[i]) changed |= this.promote(i);
				changed |= this.spread(i, Math.max(this.bed[i] + 1, this.warm.sources[i]));
			}
		} while (changed);
		do {
			changed = false;
			for (int i = 0; i < this.wet.length; i++) {
				int y = this.warm.high[i];
				if (!this.wet[i] || this.fixed[i] || y <= this.warm.sources[i]) continue;
				// The bottom-up sweep still sees water over every block below the tip.
				// If the tip drains, its predecessor gets its turn on the next sweep.
				byte next = this.computed(i, y);
				if (next == UNKNOWN) next = AIR;
				if (rank(next) >= rank(this.warm.tips[i])) continue;
				changed = true;
				if (next == AIR) {
					this.warm.high[i] = this.warm.tipY[i] = --y;
					if (y > this.bed[i]) next = y == this.warm.sources[i] ? SOURCE : FALLING;
				}
				this.warm.tips[i] = next;
			}
		} while (changed);
	}

	private boolean promote(int i) {
		int high = this.warm.high[i], previous = this.warm.tipY[i], source = this.warm.sources[i];
		// Extend the source prefix through the overlap of two source intervals.
		// A higher neighbouring bed may start a new overlap at the next block.
		while (source < high) {
			int first = source, second = source;
			for (int k = 0; k < 4; k++) {
				int n = this.neighbour(i, k);
				if (n < 0 || !this.wet[n] || this.bed[n] > source) continue;
				int end = this.warm.sources[n];
				second = Math.max(second, Math.min(first, end));
				first = Math.max(first, end);
			}
			if (second == source) break;
			source = Math.min(high, second);
		}
		boolean changed = source != this.warm.sources[i];
		this.warm.sources[i] = source;
		// Every non-source below high has water above, including the old tip
		// when another column extended it. Only high can have a flowing amount.
		byte tip = this.warm.tips[i];
		if (previous < high) {
			if (previous < high - 1 || tip >= UNKNOWN && tip < FALLING) changed = true;
			tip = UNKNOWN;
		}
		byte next = source == high ? SOURCE : this.computed(i, high);
		if (rank(next) > rank(tip)) {
			tip = next;
			changed = true;
		}
		this.warm.tipY[i] = high;
		this.warm.tips[i] = tip;
		return changed;
	}

	// FlowingFluid.getNewLiquid for a water block that is not a source.
	private byte computed(int i, int y) {
		int sources = 0, amount = 0;
		for (int k = 0; k < 4; k++) {
			byte code = this.get(this.neighbour(i, k), y);
			if (code == SOURCE) {
				sources++;
			}
			amount = Math.max(amount, amount(code));
		}
		if (sources >= 2 && !this.cut) {
			byte below = this.get(i, y - 1);
			if (below == SOLID || below == ICE || below == SOURCE) {
				return SOURCE;
			}
		}
		if (isWater(this.get(i, y + 1))) {
			return FALLING;
		}
		return amount - 1 <= 0 ? UNKNOWN : (byte) (amount - 1 + 1);
	}

	// FlowingFluid.spread: down into open space, and sideways from a source or a block standing on something solid.
	private boolean spread(int i, int y) {
		byte code = this.get(i, y);
		if (code < 2 || code > SOURCE) {
			return false;
		}
		boolean changed = false;
		byte below = this.get(i, y - 1);
		if (below == AIR && !this.fixed[i]) {
			changed |= this.fill(i, y - 1);
		}
		if (code == SOURCE || below == SOLID || below == ICE) {
			int spread = code == SOURCE || code == FALLING ? 7 : amount(code) - 1;
			if (spread > 0) {
				for (int k = 0; k < 4; k++) {
					int n = this.neighbour(i, k);
					if (n >= 0 && this.wet[n] && !this.fixed[n] && this.get(n, y) == AIR) {
						changed |= this.fill(n, y);
					}
				}
			}
		}
		return changed;
	}

	// Water of unknown amount at (i, y) and below it down to the water or the bed: what falls from a spread.
	private boolean fill(int i, int y) {
		if (this.warm != null) {
			// Called only on AIR above a contiguous column.
			this.warm.high[i] = y;
			return true;
		}
		boolean changed = false;
		for (int at = y; at > this.bed[i] && this.get(i, at) == AIR; at--) {
			this.set(i, at, UNKNOWN);
			changed = true;
		}
		return changed;
	}

	/** The highest water or ice block of column i, or Integer.MIN_VALUE. */
	int waterTop(int i) {
		if (this.warm != null) {
			return this.wet[i] && this.warm.high[i] > this.bed[i] ? this.warm.high[i] : Integer.MIN_VALUE;
		}
		for (int y = this.yLo + this.height - 1; y > this.bed[i]; y--) {
			byte code = this.get(i, y);
			if (isWater(code) || code == ICE) {
				return y;
			}
		}
		return Integer.MIN_VALUE;
	}

	/** Top of the water or ice extending without a dry interval all the way to the specified bed. */
	int contiguousWaterTop(int i) {
		if (this.warm != null) {
			int top = this.warm.tipY[i] - (this.warm.tips[i] == UNKNOWN ? 1 : 0);
			return this.wet[i] && top > this.bed[i] ? top : Integer.MIN_VALUE;
		}
		int y = this.bed[i] + 1;
		while (y < this.yLo + this.height) {
			byte state = this.get(i, y);
			if (!(state >= 2 && state <= SOURCE) && state != ICE) break;
			y++;
		}
		return y > this.bed[i] + 1 ? y - 1 : Integer.MIN_VALUE;
	}

	/** Highest source of a warm trial, or the bed if the column has none. */
	int sourceTop(int i) {
		return this.wet[i] ? this.warm.sources[i] : this.bed[i];
	}

	/** The code at the settled warm tip, or AIR for a dry or drained column. */
	byte tip(int i) {
		int top = this.waterTop(i);
		return top == Integer.MIN_VALUE ? AIR : this.get(i, top);
	}

	byte get(int i, int y) {
		if (i < 0 || !this.wet[i] || y <= this.bed[i] || y < this.yLo) {
			return SOLID;
		}
		if (this.warm != null) return this.warm.get(i, y);
		if (y >= this.yLo + this.height) {
			return AIR;
		}
		return this.state[i * this.height + (y - this.yLo)];
	}

	private void set(int i, int y, byte code) {
		this.state[i * this.height + (y - this.yLo)] = code;
	}

	int neighbour(int i, int k) {
		int x = i % this.sizeX, z = i / this.sizeX;
		switch (k) {
		case 0 -> x--;
		case 1 -> x++;
		case 2 -> z--;
		default -> z++;
		}
		return x < 0 || z < 0 || x >= this.sizeX || z >= this.sizeZ ? -1 : x + z * this.sizeX;
	}

	boolean wet(int i) {
		return this.wet[i];
	}

	static boolean isWater(byte code) {
		return code >= UNKNOWN && code <= SOURCE;
	}

	static int amount(byte code) {
		return code >= 2 && code <= 8 ? code - 1 : code == FALLING || code == SOURCE ? 8 : 0;
	}

	// Unknown < flowing 1..7 < falling < source.
	private static int rank(byte code) {
		return code == AIR ? -1 : code == UNKNOWN ? 0 : code <= FALLING ? code : code == SOURCE ? 10 : -1;
	}
}
