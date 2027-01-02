package raccoonman.reterraforged.world.worldgen.cell.terrain;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.TerrainNoiseBounds;

public class Blender implements CellPopulator {
	private static final float FOOT = 0.125F;
	private final boolean easeFoot;
	private final MountainFoot foot;
	private Noise control;
	private CellPopulator lower;
	private CellPopulator upper;
	private float blendLower;
	private float blendUpper;
	private float blendRange;
	private float midpoint;

	public Blender(Noise control, CellPopulator lower, CellPopulator upper, float min, float max, float split) {
		this(control, lower, upper, min, max, split, false);
	}

	public Blender(Noise control, CellPopulator lower, CellPopulator upper, float min, float max, float split, boolean easeFoot) {
		this(control, lower, upper, min, max, split, easeFoot, null);
	}

	Blender(Noise control, CellPopulator lower, CellPopulator upper, float min, float max, float split, boolean easeFoot, MountainFoot foot) {
		this.easeFoot = easeFoot;
		this.foot = foot;
		this.control = control;
		this.lower = lower;
		this.upper = upper;
		this.blendLower = min;
		this.blendUpper = max;
		this.blendRange = this.blendUpper - this.blendLower;
		this.midpoint = this.blendLower + this.blendRange * split;
	}

	public Noise censusControl() { return this.control; }
	public MountainFoot mountainFoot() { return this.foot; }
	public CellPopulator censusLower() { return this.lower; }
	public CellPopulator censusUpper() { return this.upper; }
	public float censusLow() { return this.blendLower; }
	public float censusHigh() { return this.blendUpper; }
	public float censusRange() { return this.blendRange; }
	public float censusMidpoint() { return this.midpoint; }

	/** The height starts flat and rejoins the linear weight with slope one at an eighth.
	 * One rounding of 2u - u² keeps that factor monotone on [0, 1], so both bounds can use the endpoints. */
	public float heightWeight(float t) {
		if (!this.easeFoot || t >= FOOT) return t;
		float u = 8.0F * t;
		return t * Math.fma(-u, u, 2.0F * u);
	}

	public float heightWeight(float t, float turn, float mountain, float x, float z) {
		return heightWeight(foot == null ? t : foot.advance(t, turn, mountain, x, z));
	}

	private float minimumWeight(float t) {
		return heightWeight(foot == null ? t : MountainFoot.minimum(t));
	}

	/** The mapped weight retains its spatial slopes outside the foot. */
	public AffineForm heightWeights(AffineForm t) {
		if (!this.easeFoot || t.lo() >= (foot == null ? FOOT : MountainFoot.END) || !t.finite()) return t;
		return t.range(minimumWeight(Math.max(0, t.lo())), heightWeight(Math.min(1, t.hi())));
	}

	@Override
	public void apply(Cell cell, float x, float y) {
		float select, turn = 0;
		if (foot == null) {
			select = this.control.compute(x, y, 0);
		} else {
			var warp = foot.warp();
			long pair = foot.sample(warp.getX(x, y, 0), warp.getZ(x, y, 0));
			select = MountainFoot.control(pair);
			turn = MountainFoot.turn(pair);
		}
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
		cell.height = NoiseUtil.lerp(lowerHeight, upperHeight, heightWeight(alpha, turn, upperHeight, x, y));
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
		if (this.easeFoot && NoiseRange.lo(alpha) < (foot == null ? FOOT : MountainFoot.END)) {
			alpha = NoiseRange.of(minimumWeight(NoiseRange.lo(alpha)), heightWeight(NoiseRange.hi(alpha)));
		}
		long blended = NoiseRange.blend(lower, upper, alpha);
		if (NoiseRange.lo(select) < this.blendLower) blended = NoiseRange.hull(blended, lower);
		if (NoiseRange.hi(select) > this.blendUpper) blended = NoiseRange.hull(blended, upper);
		return blended;
	}
}
