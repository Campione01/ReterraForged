package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;

/**
 * Test overlay for the surface water chain and for the biome and structure marks, laid across the tile border x = originX:
 * <ul>
 * <li>a lake (bed 3 blocks below its level) that spills into</li>
 * <li>a wide trunk channel (river biome width) whose water steps down by 1 block (an edge) and later by 3 (a waterfall);</li>
 * <li>a narrow tributary (no river biome) joining the trunk 1 block above it;</li>
 * <li>a floodplain band and a wall band beside the trunk, both with their RTF heights;</li>
 * <li>a dipping bank: one stretch of the trunk's bank lowered below the water by an additive correction.</li>
 * </ul>
 * The levels come from the base terrain at construction, so outside the dip every bank stands above the water. At run time
 * everything is a function of the coordinates. Offsets below are in blocks from (originX, originZ).
 */
public final class WaterFixtureOverlay implements FluvialOverlay {
	public static final float OWN_X = 4.0F, OWN_Z = 12.0F, OWN_RADIUS = 125.0F;
	public static final float LAKE_X = -58.0F, LAKE_Z = 0.0F, LAKE_RADIUS = 14.0F;
	public static final float TRUNK_X0 = -46.0F, TRUNK_Z0 = 0.0F, TRUNK_X1 = 66.0F, TRUNK_Z1 = 12.0F, TRUNK_HALF_WIDTH = 5.0F;
	// Distances along the trunk from its start where the water steps down by EDGE_DROP and FALL_DROP blocks.
	public static final float EDGE_AT = 34.0F, FALL_AT = 70.0F;
	public static final int EDGE_DROP = 1, FALL_DROP = 3;
	// The tributary runs straight towards -z from (TRIB_X, TRIB_Z0) to the trunk centreline.
	public static final float TRIB_X = 30.0F, TRIB_Z0 = 54.0F, TRIB_HALF_WIDTH = 2.0F;
	public static final float FLOODPLAIN_REACH = 24.0F, WALL_REACH = 30.0F;
	// The dip: along the trunk from DIP_FROM to DIP_TO, on the side of smaller z, lowered fully up to DIP_FULL from the
	// centreline and fading out at DIP_OUTER.
	public static final float DIP_FROM = 84.0F, DIP_TO = 98.0F, DIP_FULL = 9.0F, DIP_OUTER = 12.0F;
	public static final int CHANNEL_DEPTH = 2, LAKE_DEPTH = 3;
	static final float TRUNK_DX = TRUNK_X1 - TRUNK_X0, TRUNK_DZ = TRUNK_Z1 - TRUNK_Z0;
	static final float TRUNK_LENGTH = (float) Math.sqrt(TRUNK_DX * TRUNK_DX + TRUNK_DZ * TRUNK_DZ);

	private final int originX, originZ;
	private final Levels levels;
	/** Top water block of the lake and of the trunk's first stretch. */
	public final int lakeLevel;
	public final int tributaryLevel;
	private final float dipDepth;
	private volatile LandTemperature landTemperature;

	public WaterFixtureOverlay(Heightmap heightmap, Levels levels, int originX, int originZ) {
		this.originX = originX;
		this.originZ = originZ;
		this.levels = levels;
		Cell cell = new Cell();
		int lowestBank = Integer.MAX_VALUE;
		int highestDip = Integer.MIN_VALUE;
		for (int dz = -40; dz <= 80; dz += 2) {
			for (int dx = -90; dx <= 90; dx += 2) {
				boolean nearWater = trunkDistance(dx, dz) <= TRUNK_HALF_WIDTH + 8.0F
					|| tributaryDistance(dx, dz) <= TRIB_HALF_WIDTH + 8.0F
					|| lakeDistance(dx, dz) <= LAKE_RADIUS + 8.0F;
				boolean dip = inDip(dx, dz);
				if (nearWater || dip) {
					heightmap.applyTerrain(cell.reset(), originX + dx, originZ + dz);
					int y = levels.scale(cell.height);
					if (nearWater) {
						lowestBank = Math.min(lowestBank, y);
					}
					if (dip) {
						highestDip = Math.max(highestDip, y);
					}
				}
			}
		}
		this.lakeLevel = lowestBank - 7;
		this.tributaryLevel = this.trunkLevel(trunkAlong(TRIB_X, trunkCentreZ(TRIB_X))) + 1;
		// Deep enough that the filtered bank ends several blocks below the water of the trunk's last stretch.
		int lowestWater = this.lakeLevel - EDGE_DROP - FALL_DROP;
		this.dipDepth = levels.scale(highestDip - lowestWater + 6);
	}

	public int originX() {
		return this.originX;
	}

	public int originZ() {
		return this.originZ;
	}

	@Override
	public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
		float cx = this.originX + OWN_X, cz = this.originZ + OWN_Z;
		return maxX >= cx - OWN_RADIUS && minX <= cx + OWN_RADIUS && maxZ >= cz - OWN_RADIUS && minZ <= cz + OWN_RADIUS;
	}

	@Override
	public boolean owns(float x, float z) {
		float dx = x - this.originX - OWN_X;
		float dz = z - this.originZ - OWN_Z;
		return dx * dx + dz * dz < OWN_RADIUS * OWN_RADIUS;
	}

	@Override
	public LandTemperature landTemperature() {
		return this.landTemperature;
	}

	@Override
	public void bindLandTemperature(LandTemperature land) {
		this.landTemperature = land;
	}

	@Override
	public void mark(Cell cell, float x, float z) {
		float dx = x - this.originX, dz = z - this.originZ;
		switch (this.landform(dx, dz)) {
			case FluvialLandform.LAKE -> FluvialMarks.lake(cell, true, this.levels.scale(this.waterLevel(dx, dz)));
			case FluvialLandform.CHANNEL -> FluvialMarks.channel(cell, this.width(dx, dz));
			case FluvialLandform.FLOODPLAIN -> FluvialMarks.floodplain(cell);
			case FluvialLandform.WALL -> FluvialMarks.wall(cell);
			default -> {
			}
		}
	}

	@Override
	public boolean compose(Cell cell, float x, float z) {
		float dx = x - this.originX, dz = z - this.originZ;
		byte landform = this.landform(dx, dz);
		if (FluvialLandform.holdsWater(landform)) {
			int level = this.waterLevel(dx, dz);
			cell.height = this.levels.scale(level - (landform == FluvialLandform.LAKE ? LAKE_DEPTH : CHANNEL_DEPTH));
			cell.fluvialWaterLevel = this.levels.scale(level);
			return true;
		}
		float dip = this.dip(dx, dz);
		if (dip != 0.0F) {
			cell.height += dip;
			return true;
		}
		return false;
	}

	/** Everything flows down the trunk, also the lake: who asks has to know that a lake stands. */
	@Override
	public byte riverFlow(int x, int z, Object scratch) {
		return ChunkCurrent.pack(TRUNK_DX, TRUNK_DZ, 0.5);
	}

	/** The landform at an offset from the origin. */
	public byte landform(float dx, float dz) {
		if (lakeDistance(dx, dz) <= LAKE_RADIUS) {
			return FluvialLandform.LAKE;
		}
		float trunk = trunkDistance(dx, dz);
		if (trunk <= TRUNK_HALF_WIDTH || tributaryDistance(dx, dz) <= TRIB_HALF_WIDTH) {
			return FluvialLandform.CHANNEL;
		}
		if (trunk <= FLOODPLAIN_REACH) {
			return FluvialLandform.FLOODPLAIN;
		}
		return trunk <= WALL_REACH ? FluvialLandform.WALL : FluvialLandform.NONE;
	}

	/** Channel width at an offset on a channel: the trunk wins where both meet. */
	public float width(float dx, float dz) {
		return trunkDistance(dx, dz) <= TRUNK_HALF_WIDTH ? 2.0F * TRUNK_HALF_WIDTH : 2.0F * TRIB_HALF_WIDTH;
	}

	/** Top water block at an offset on a lake or channel. */
	public int waterLevel(float dx, float dz) {
		if (lakeDistance(dx, dz) <= LAKE_RADIUS) {
			return this.lakeLevel;
		}
		if (trunkDistance(dx, dz) <= TRUNK_HALF_WIDTH) {
			return this.trunkLevel(trunkAlong(dx, dz));
		}
		return this.tributaryLevel;
	}

	/** The additive correction of the dip at an offset (negative or 0). */
	public float dip(float dx, float dz) {
		if (!inDip(dx, dz)) {
			return 0.0F;
		}
		float distance = trunkDistance(dx, dz);
		float weight = distance <= DIP_FULL ? 1.0F : (DIP_OUTER - distance) / (DIP_OUTER - DIP_FULL);
		return -this.dipDepth * weight;
	}

	public static boolean inDip(float dx, float dz) {
		float along = trunkAlong(dx, dz);
		float distance = trunkDistance(dx, dz);
		return along >= DIP_FROM && along <= DIP_TO && distance > TRUNK_HALF_WIDTH && distance < DIP_OUTER
			&& dz < trunkCentreZ(dx) && tributaryDistance(dx, dz) > TRIB_HALF_WIDTH;
	}

	int trunkLevel(float along) {
		return this.lakeLevel - (along >= EDGE_AT ? EDGE_DROP : 0) - (along >= FALL_AT ? FALL_DROP : 0);
	}

	public static float trunkAlong(float dx, float dz) {
		float t = ((dx - TRUNK_X0) * TRUNK_DX + (dz - TRUNK_Z0) * TRUNK_DZ) / (TRUNK_LENGTH * TRUNK_LENGTH);
		return Math.max(0.0F, Math.min(1.0F, t)) * TRUNK_LENGTH;
	}

	public static float trunkCentreZ(float dx) {
		return TRUNK_Z0 + (dx - TRUNK_X0) * TRUNK_DZ / TRUNK_DX;
	}

	public static float trunkDistance(float dx, float dz) {
		float t = trunkAlong(dx, dz) / TRUNK_LENGTH;
		float ex = dx - (TRUNK_X0 + t * TRUNK_DX);
		float ez = dz - (TRUNK_Z0 + t * TRUNK_DZ);
		return (float) Math.sqrt(ex * ex + ez * ez);
	}

	public static float tributaryDistance(float dx, float dz) {
		float end = trunkCentreZ(TRIB_X);
		float cz = Math.max(end, Math.min(TRIB_Z0, dz));
		float ex = dx - TRIB_X;
		float ez = dz - cz;
		return (float) Math.sqrt(ex * ex + ez * ez);
	}

	public static float lakeDistance(float dx, float dz) {
		float lx = dx - LAKE_X, lz = dz - LAKE_Z;
		return (float) Math.sqrt(lx * lx + lz * lz);
	}

	/**
	 * A site for the fixture near (startX, startZ): originX on a tile border, base terrain on land well above the sea under the
	 * whole layout and of moderate relief, preferably with the macro-biome weirdness flip active on the trunk (so the river climate
	 * rule is exercised). Returns {originX, originZ, 1 if the flip is active else 0}.
	 */
	public static int[] findSite(Heightmap heightmap, Levels levels, int tileBlocks, int startX, int startZ) {
		List<int[]> candidates = new ArrayList<>();
		int tileX0 = Math.floorDiv(startX, tileBlocks), tileZ0 = Math.floorDiv(startZ, tileBlocks);
		for (int tz = -10; tz <= 10; tz++) {
			for (int tx = -10; tx <= 10; tx++) {
				candidates.add(new int[] { (tileX0 + tx) * tileBlocks, (tileZ0 + tz) * tileBlocks + tileBlocks / 2 - 12 });
			}
		}
		candidates.sort(Comparator.comparingInt(c -> Math.abs(c[0] - startX) + Math.abs(c[1] - startZ)));
		Cell cell = new Cell();
		int[] fallback = null;
		search:
		for (int[] c : candidates) {
			int lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;
			for (int dz = -40; dz <= 80; dz += 4) {
				for (int dx = -100; dx <= 100; dx += 4) {
					heightmap.applyTerrain(cell.reset(), c[0] + dx, c[1] + dz);
					int y = levels.scale(cell.height);
					if (y < levels.waterLevel + 18) {
						continue search;
					}
					lowest = Math.min(lowest, y);
					highest = Math.max(highest, y);
				}
			}
			if (highest - lowest > 40) {
				continue;
			}
			heightmap.apply(cell.reset(), c[0] + 10, c[1] + 6, true);
			if (cell.macroBiomeId > 0.5F) {
				return new int[] { c[0], c[1], 1 };
			}
			if (fallback == null) {
				fallback = new int[] { c[0], c[1], 0 };
			}
		}
		if (fallback == null) {
			throw new IllegalStateException("no site for the water fixture");
		}
		return fallback;
	}
}
