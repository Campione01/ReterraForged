package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * Test overlay around a centre: an irregular owned region (a lobed disk), and inside it a smooth additive bump, one straight
 * channel strip with an absolute bed and water level, and one lake. Everything is a function of the coordinates only.
 * {@link Mode#MASK_ONLY} owns the same region but marks and composes nothing, which isolates the effect of ownership (no legacy
 * rivers) from the effect of mark and compose. {@link Mode#MARK_ONLY} marks like FULL but composes nothing: its cells are the
 * state FULL's compose starts from.
 */
public final class SyntheticOverlay implements FluvialOverlay {
	public enum Mode { FULL, MARK_ONLY, MASK_ONLY }

	public static final float REGION_RADIUS = 110.0F;
	public static final float REGION_MAX_RADIUS = REGION_RADIUS * 1.35F;
	// Offsets from the centre, in blocks.
	public static final float BUMP_X = 90.0F, BUMP_Z = 0.0F, BUMP_RADIUS = 25.0F;
	public static final float CHANNEL_X0 = -20.0F, CHANNEL_Z0 = -10.0F, CHANNEL_X1 = 40.0F, CHANNEL_Z1 = 18.0F, CHANNEL_HALF_WIDTH = 4.0F;
	public static final float LAKE_X = 20.0F, LAKE_Z = -40.0F, LAKE_RADIUS = 18.0F;

	private final Mode mode;
	private final float centerX, centerZ;
	private final float bumpHeight;
	private final float channelBed, channelWater;
	private final float lakeBed, lakeWater;

	public SyntheticOverlay(Mode mode, float centerX, float centerZ, Levels levels) {
		this.mode = mode;
		this.centerX = centerX;
		this.centerZ = centerZ;
		this.bumpHeight = levels.scale(5);
		this.channelBed = levels.scale(levels.waterLevel + 3);
		this.channelWater = levels.scale(levels.waterLevel + 5);
		this.lakeBed = levels.scale(levels.waterLevel + 1);
		this.lakeWater = levels.scale(levels.waterLevel + 4);
	}

	@Override
	public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
		return maxX >= this.centerX - REGION_MAX_RADIUS && minX <= this.centerX + REGION_MAX_RADIUS
			&& maxZ >= this.centerZ - REGION_MAX_RADIUS && minZ <= this.centerZ + REGION_MAX_RADIUS;
	}

	@Override
	public boolean owns(float x, float z) {
		double dx = x - this.centerX;
		double dz = z - this.centerZ;
		double angle = StrictMath.atan2(dz, dx);
		double radius = REGION_RADIUS * (1.0 + 0.25 * StrictMath.sin(3.0 * angle) + 0.1 * StrictMath.cos(5.0 * angle));
		return dx * dx + dz * dz < radius * radius;
	}

	@Override
	public void mark(Cell cell, float x, float z) {
		if (this.mode == Mode.MASK_ONLY) {
			return;
		}
		byte landform = this.landform(x, z);
		if (landform == FluvialLandform.CHANNEL) {
			FluvialMarks.channel(cell, 2.0F * CHANNEL_HALF_WIDTH);
		} else if (landform == FluvialLandform.LAKE) {
			FluvialMarks.lake(cell);
		} else if (landform == FluvialLandform.FLOODPLAIN) {
			FluvialMarks.floodplain(cell);
		}
	}

	@Override
	public boolean compose(Cell cell, float x, float z) {
		if (this.mode != Mode.FULL) {
			return false;
		}
		byte landform = this.landform(x, z);
		if (landform == FluvialLandform.CHANNEL) {
			cell.height = this.channelBed;
			cell.fluvialWaterLevel = this.channelWater;
			return true;
		}
		if (landform == FluvialLandform.LAKE) {
			cell.height = this.lakeBed;
			cell.fluvialWaterLevel = this.lakeWater;
			return true;
		}
		float bump = this.bump(x, z);
		if (bump != 0.0F) {
			cell.height += bump;
			return true;
		}
		return false;
	}

	/** The landform the full overlay gives (x, z); FLOODPLAIN marks the bump. */
	public byte landform(float x, float z) {
		float dx = x - this.centerX;
		float dz = z - this.centerZ;
		if (distanceToSegment(dx, dz, CHANNEL_X0, CHANNEL_Z0, CHANNEL_X1, CHANNEL_Z1) <= CHANNEL_HALF_WIDTH) {
			return FluvialLandform.CHANNEL;
		}
		float lx = dx - LAKE_X;
		float lz = dz - LAKE_Z;
		if (lx * lx + lz * lz <= LAKE_RADIUS * LAKE_RADIUS) {
			return FluvialLandform.LAKE;
		}
		return this.bump(x, z) != 0.0F ? FluvialLandform.FLOODPLAIN : FluvialLandform.NONE;
	}

	/** The additive correction at (x, z): a smooth bump, exactly 0 outside its radius. */
	public float bump(float x, float z) {
		float bx = x - this.centerX - BUMP_X;
		float bz = z - this.centerZ - BUMP_Z;
		float d2 = bx * bx + bz * bz;
		if (d2 >= BUMP_RADIUS * BUMP_RADIUS) {
			return 0.0F;
		}
		float t = 1.0F - d2 / (BUMP_RADIUS * BUMP_RADIUS);
		return this.bumpHeight * t * t;
	}

	public float channelBed() {
		return this.channelBed;
	}

	public float channelWater() {
		return this.channelWater;
	}

	public float lakeBed() {
		return this.lakeBed;
	}

	public float lakeWater() {
		return this.lakeWater;
	}

	private static float distanceToSegment(float px, float pz, float x0, float z0, float x1, float z1) {
		float vx = x1 - x0;
		float vz = z1 - z0;
		float t = ((px - x0) * vx + (pz - z0) * vz) / (vx * vx + vz * vz);
		t = Math.max(0.0F, Math.min(1.0F, t));
		float ex = px - (x0 + t * vx);
		float ez = pz - (z0 + t * vz);
		return (float) Math.sqrt(ex * ex + ez * ez);
	}
}
