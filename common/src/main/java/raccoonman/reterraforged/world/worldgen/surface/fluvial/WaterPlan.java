package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.Arrays;
import java.util.BitSet;

import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;

/**
 * The surface-stage plan for the 16 x 16 columns of one chunk: where water goes, how it is placed, and which air must become
 * solid so the water cannot run out. Columns are indexed localX + 16 * localZ. Filled by {@link FluvialWaterPlanner}.
 */
public final class WaterPlan {
	public static final int CHUNK_SIZE = 16;
	public static final int COLUMNS = CHUNK_SIZE * CHUNK_SIZE;
	private static final WaterColumnType[] TYPES = WaterColumnType.values();
	// An ineligible one-block ice cap becomes a source and retains the original stone bed.
	static final byte SOURCE_OVER_UNCHANGED_BED = 13;

	private final int minBlockX, minBlockZ;
	private final byte[] type = new byte[COLUMNS];
	private final byte[] landform = new byte[COLUMNS];
	private final int[] bed = new int[COLUMNS];
	private final int[] surface = new int[COLUMNS];
	private final int[] sealBottom = new int[COLUMNS];
	private final int[] sealTop = new int[COLUMNS];
	private final byte[][] profile;
	// Q4 only: a contiguous source prefix, a falling run, and one tip code.
	private final int[] sourceTop, high;
	private final byte[] tips;
	private final BitSet keepLiquid = new BitSet();
	private boolean empty = true;

	WaterPlan(int minBlockX, int minBlockZ) {
		this(minBlockX, minBlockZ, false);
	}

	WaterPlan(int minBlockX, int minBlockZ, boolean trial) {
		this.profile = trial ? null : new byte[COLUMNS][];
		this.sourceTop = trial ? new int[COLUMNS] : null;
		this.high = trial ? new int[COLUMNS] : null;
		this.tips = trial ? new byte[COLUMNS] : null;
		this.minBlockX = minBlockX;
		this.minBlockZ = minBlockZ;
		Arrays.fill(this.sealTop, -1);
	}

	void setWater(int column, int bed, int surface, byte landform, WaterColumnType type) {
		this.bed[column] = bed;
		this.surface[column] = surface;
		this.landform[column] = landform;
		this.type[column] = (byte) type.ordinal();
		this.empty = false;
	}

	void setProfile(int column, byte[] blocks) {
		this.profile[column] = blocks;
	}

	void trialProfile(int column, int sources, int top, byte tip) {
		this.sourceTop[column] = sources;
		this.high[column] = top;
		this.tips[column] = tip;
	}

	/** Q4 never marks keepLiquid, so the BitSet retains only its initial word. */
	public static long aprioriTrialBytes() {
		return 128 + 48 + 48 + 3L * (32 + COLUMNS) + 6L * (32 + 4 * COLUMNS);
	}

	public long actualTrialBytes() {
		if (this.profile != null) throw new IllegalStateException("Not a trial plan");
		return aprioriTrialBytes();
	}

	void keepLiquid(int column) {
		this.keepLiquid.set(column);
	}

	boolean keepsLiquid(int column) {
		return this.keepLiquid.get(column);
	}

	void setSeal(int column, int bottom, int top) {
		this.sealBottom[column] = bottom;
		this.sealTop[column] = top;
		this.empty = false;
	}

	void setDrySeal(int column, int bottom, int top, byte landform) {
		this.landform[column] = landform;
		setSeal(column, bottom, top);
	}

	public static int column(int localX, int localZ) {
		return localX + localZ * CHUNK_SIZE;
	}

	public int minBlockX() {
		return this.minBlockX;
	}

	public int minBlockZ() {
		return this.minBlockZ;
	}

	/** Whether the plan places or seals nothing in the chunk. */
	public boolean isEmpty() {
		return this.empty;
	}

	public WaterColumnType type(int column) {
		return TYPES[this.type[column]];
	}

	public boolean hasWater(int column) {
		return this.type[column] != WaterColumnType.NONE.ordinal();
	}

	/** The top bed block of a water column; water fills the air from the block above it up to {@link #surface}. */
	public int bed(int column) {
		return this.bed[column];
	}

	/** The planned top water block of a water column (the overlay's); the settled blocks are {@link #profile}. */
	public int surface(int column) {
		return this.surface[column];
	}

	/**
	 * The settled blocks of a water column from the block above its bed upwards: {@link #SOURCE}, {@link #FALLING}, {@link #ICE} or
	 * flowing water of amount 1..7 (codes 2..8, block level 8 - amount). Use {@link #level} to include sources with preserved
	 * stone beds. A copy.
	 */
	public byte[] profile(int column) {
		if (this.profile != null) return this.profile[column] == null ? new byte[0] : this.profile[column].clone();
		if (!hasWater(column)) return new byte[0];
		byte[] result = new byte[this.high[column] - this.bed[column]];
		int prefix = this.sourceTop[column] - this.bed[column];
		Arrays.fill(result, 0, prefix, SOURCE);
		Arrays.fill(result, prefix, result.length, FALLING);
		result[result.length - 1] = this.tips[column];
		return result;
	}

	/** The highest settled water or ice block of a water column: its {@link #surface}, or higher under a fall, or lower where water drains. */
	public int waterTop(int column) {
		if (this.profile == null) return hasWater(column) ? this.high[column] : this.bed[column];
		return this.bed[column] + (this.profile[column] == null ? 0 : this.profile[column].length);
	}

	/**
	 * The {@link #waterTop} of a water column where a boat could float or fall, {@link ChunkCurrent#NO_SURFACE} where it is ice or lies
	 * outside minY to maxY, both included.
	 */
	int openSurface(int column, int minY, int maxY) {
		byte[] blocks = this.profile[column];
		if (blocks == null || blocks.length == 0 || blocks[blocks.length - 1] == ICE) return ChunkCurrent.NO_SURFACE;
		int y = this.bed[column] + blocks.length;
		return y >= minY && y <= maxY ? y : ChunkCurrent.NO_SURFACE;
	}

	public static final byte SOURCE = FluvialWaterSettler.SOURCE, FALLING = FluvialWaterSettler.FALLING, ICE = FluvialWaterSettler.ICE;

	/** The block level of a settled water code (0 for a source, 8 for falling water), or -1 for ice. */
	public static int level(byte code) {
		return code == SOURCE || code == SOURCE_OVER_UNCHANGED_BED ? 0 : code == FALLING ? 8 : code == ICE ? -1 : 8 - FluvialWaterSettler.amount(code);
	}

	/** The FluvialLandform of a water column. */
	public byte landform(int column) {
		return this.landform[column];
	}

	/** Lowest block of the column whose air must become solid; nothing when above {@link #sealTop}. */
	public int sealBottom(int column) {
		return this.sealBottom[column];
	}

	public int sealTop(int column) {
		return this.sealTop[column];
	}

	public boolean hasSeal(int column) {
		return this.sealTop[column] >= this.sealBottom[column];
	}

	/** No profile copies in the verification loop. All warm tip fields are canonical. */
	public boolean sameProfile(int column, WaterPlan other) {
		if (this.profile != null && other.profile != null) return Arrays.equals(this.profile[column], other.profile[column]);
		if (this.profile != null || other.profile != null) return Arrays.equals(profile(column), other.profile(column));
		if (!hasWater(column) || !other.hasWater(column)) return hasWater(column) == other.hasWater(column);
		return this.high[column] - this.bed[column] == other.high[column] - other.bed[column]
			&& this.sourceTop[column] - this.bed[column] == other.sourceTop[column] - other.bed[column]
			&& this.tips[column] == other.tips[column];
	}

	private boolean sameProfiles(WaterPlan other) {
		if (this.profile != null && other.profile != null) return Arrays.deepEquals(this.profile, other.profile);
		for (int i = 0; i < COLUMNS; i++) if (!sameProfile(i, other)) return false;
		return true;
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof WaterPlan plan && plan.minBlockX == this.minBlockX && plan.minBlockZ == this.minBlockZ
			&& Arrays.equals(plan.type, this.type) && Arrays.equals(plan.landform, this.landform) && Arrays.equals(plan.bed, this.bed)
			&& Arrays.equals(plan.surface, this.surface) && Arrays.equals(plan.sealBottom, this.sealBottom)
			&& Arrays.equals(plan.sealTop, this.sealTop) && sameProfiles(plan) && plan.keepLiquid.equals(this.keepLiquid);
	}

	@Override
	public int hashCode() {
		return 31 * (31 * Arrays.hashCode(this.type) + Arrays.hashCode(this.surface)) + Arrays.hashCode(this.sealTop);
	}

	@Override
	public String toString() {
		StringBuilder text = new StringBuilder("WaterPlan[" + this.minBlockX + "," + this.minBlockZ + "]");
		for (int column = 0; column < COLUMNS; column++) {
			if (this.hasWater(column) || this.hasSeal(column)) {
				text.append(' ').append(column % CHUNK_SIZE).append(',').append(column / CHUNK_SIZE).append(':').append(this.type(column));
				if (this.hasWater(column)) {
					text.append(' ').append(this.bed[column]).append('-').append(this.surface[column]).append(" settled ").append(Arrays.toString(profile(column)));
				}
				if (this.hasSeal(column)) {
					text.append(" seal ").append(this.sealBottom[column]).append('-').append(this.sealTop[column]);
				}
			}
		}
		return text.toString();
	}
}
