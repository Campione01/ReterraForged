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

	public NoiseRange selection(NoiseRange.Box box, boolean local) {
		return TerrainNoiseBounds.of(this.control, box, 0, local);
	}

	public NoiseRange heightBounds(NoiseRange lower, NoiseRange upper, NoiseRange select) {
		if (!select.finite()) return NoiseRange.UNKNOWN;
		if (select.hi() < this.blendLower) return lower;
		if (select.lo() > this.blendUpper) return upper;
		if (!(this.blendRange > 0) || !Float.isFinite(this.blendRange)) return NoiseRange.UNKNOWN;
		var alpha = select.minus(NoiseRange.point(this.blendLower)).divide(this.blendRange).clamp(0, 1);
		var blended = lower.blend(upper, alpha);
		if (select.lo() < this.blendLower) blended = blended.hull(lower);
		if (select.hi() > this.blendUpper) blended = blended.hull(upper);
		return blended;
	}
}
