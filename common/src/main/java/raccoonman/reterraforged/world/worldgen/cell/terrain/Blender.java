package raccoonman.reterraforged.world.worldgen.cell.terrain;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.TerrainNoiseBounds;

public class Blender implements CellPopulator {
	private Noise control;
	private CellPopulator lower;
	private CellPopulator upper;
	private float blendLower;
	private float blendUpper;
	private float blendRange;
	private float midpoint;

	public Blender(Noise control, CellPopulator lower, CellPopulator upper, float min, float max, float split) {
		this.control = control;
		this.lower = lower;
		this.upper = upper;
		this.blendLower = min;
		this.blendUpper = max;
		this.blendRange = this.blendUpper - this.blendLower;
		this.midpoint = this.blendLower + this.blendRange * split;
	}

	public Noise censusControl() { return this.control; }
	public CellPopulator censusLower() { return this.lower; }
	public CellPopulator censusUpper() { return this.upper; }
	public float censusLow() { return this.blendLower; }
	public float censusHigh() { return this.blendUpper; }
	public float censusRange() { return this.blendRange; }
	public float censusMidpoint() { return this.midpoint; }

	@Override
	public void apply(Cell cell, float x, float y) {
		float select = this.control.compute(x, y, 0);
		if (select < this.blendLower) {
			this.lower.apply(cell, x, y);
			return;
		}
		if (select > this.blendUpper) {
			this.upper.apply(cell, x, y);
			return;
		}
		float alpha = Interpolation.LINEAR.apply((select - this.blendLower) / this.blendRange);
		this.lower.apply(cell, x, y);
		float lowerHeight = cell.height;
		float lowerErosion = cell.erosion;
		float lowerWeirdness = cell.weirdness;
		Terrain lowerType = cell.terrain;
		this.upper.apply(cell, x, y);
		float upperHeight = cell.height;
		float upperErosion = cell.erosion;
		float upperWeirdness = cell.weirdness;
		cell.height = NoiseUtil.lerp(lowerHeight, upperHeight, alpha);
		cell.erosion = NoiseUtil.lerp(lowerErosion, upperErosion, alpha);
		cell.weirdness = NoiseUtil.lerp(lowerWeirdness, upperWeirdness, alpha);
		if (select < this.midpoint) {
			cell.terrain = lowerType;
		}
	}

	/** The control's values over a box, each a {@link NoiseRange} like the bounds below. */
	public long selection(long boxX, long boxZ, boolean local) {
		return TerrainNoiseBounds.of(this.control, boxX, boxZ, 0, local);
	}

	public long heightBounds(long lower, long upper, long select) {
		if (!NoiseRange.finite(select)) return NoiseRange.UNKNOWN;
		if (NoiseRange.hi(select) < this.blendLower) return lower;
		if (NoiseRange.lo(select) > this.blendUpper) return upper;
		if (!(this.blendRange > 0) || !Float.isFinite(this.blendRange)) return NoiseRange.UNKNOWN;
		long alpha = NoiseRange.clamp(NoiseRange.divide(NoiseRange.minus(select, NoiseRange.point(this.blendLower)), this.blendRange), 0, 1);
		long blended = NoiseRange.blend(lower, upper, alpha);
		if (NoiseRange.lo(select) < this.blendLower) blended = NoiseRange.hull(blended, lower);
		if (NoiseRange.hi(select) > this.blendUpper) blended = NoiseRange.hull(blended, upper);
		return blended;
	}
}
