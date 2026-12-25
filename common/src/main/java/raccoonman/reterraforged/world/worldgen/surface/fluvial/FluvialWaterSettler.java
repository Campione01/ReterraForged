package raccoonman.reterraforged.world.worldgen.surface.fluvial;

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
 * <li>adding: still columns (no lower wetted neighbour) are sources; every other planned block, and the falls of steps of two or
 * more blocks, start as water of unknown amount; amounts and conversions only rise, and spreading only adds water;</li>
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
				hi = Math.max(hi, top[i]);
			} else if (ring != null && ring[i] != null && ring[i].length > 0) {
				this.wet[i] = true;
				this.fixed[i] = true;
				lo = Math.min(lo, bed[i] + 1);
				hi = Math.max(hi, bed[i] + ring[i].length);
			}
		}
		this.yLo = lo == Integer.MAX_VALUE ? 0 : lo;
		this.height = lo == Integer.MAX_VALUE ? 0 : hi - lo + 2;
		this.state = new byte[sizeX * sizeZ * Math.max(1, this.height)];
		for (int i = 0; i < sizeX * sizeZ; i++) {
			if (!this.wet[i]) {
				continue;
			}
			if (this.fixed[i]) {
				for (int k = 0; k < ring[i].length; k++) {
					this.set(i, bed[i] + 1 + k, ring[i][k]);
				}
				continue;
			}
			int lowest = Integer.MAX_VALUE;
			int fallTop = Integer.MIN_VALUE;
			for (int k = 0; k < 4; k++) {
				int n = this.neighbour(i, k);
				if (n >= 0 && top[n] != WaterSurfaceResolver.NO_WATER) {
					lowest = Math.min(lowest, top[n]);
					if (top[n] >= top[i] + 2) {
						fallTop = Math.max(fallTop, top[n]);
					}
				}
			}
			// Still water (no lower neighbour) is source water; a column above a lower neighbour starts unknown and the rules decide
			// (its blocks become sources only where the game converts them, so a steep reach stays liquid).
			boolean still = lowest >= top[i];
			for (int y = bed[i] + 1; y <= top[i]; y++) {
				this.set(i, y, still ? SOURCE : UNKNOWN);
			}
			for (int y = top[i] + 1; y <= fallTop; y++) {
				this.set(i, y, UNKNOWN);
			}
		}
	}

	void settle(Freezer freezer) {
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
		if (sources >= 2) {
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
		boolean changed = false;
		for (int at = y; at > this.bed[i] && this.get(i, at) == AIR; at--) {
			this.set(i, at, UNKNOWN);
			changed = true;
		}
		return changed;
	}

	/** The highest water or ice block of column i, or Integer.MIN_VALUE. */
	int waterTop(int i) {
		for (int y = this.yLo + this.height - 1; y > this.bed[i]; y--) {
			byte code = this.get(i, y);
			if (isWater(code) || code == ICE) {
				return y;
			}
		}
		return Integer.MIN_VALUE;
	}

	byte get(int i, int y) {
		if (i < 0 || !this.wet[i] || y <= this.bed[i] || y < this.yLo) {
			return SOLID;
		}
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
