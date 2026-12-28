package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** One small smoothing window, reused for ambiguous sea edges of a coarse request. */
public final class ShoreSmoothing {
	private final Smoothing filter;
	private final int iterations, side;
	private final float[] height, strength, source, target;
	private final boolean[] masked;

	public ShoreSmoothing(FilterSettings settings, Levels levels) {
		this.filter = Smoothing.make(settings.smoothing, levels);
		this.iterations = settings.smoothing.iterations;
		float radius = settings.smoothing.smoothingRadius;
		// The filter's border plus one whole stencil per pass. In-place passes can still carry a tail from farther away.
		int reach = NoiseUtil.round(radius + 0.5F) + (int) radius * this.iterations;
		this.side = 2 * reach + 1;
		this.height = new float[this.side * this.side];
		this.strength = new float[this.height.length];
		this.masked = new boolean[this.height.length];
		this.source = settings.erosion.isPhacelle() ? new float[this.height.length] : null;
		this.target = this.source == null ? null : new float[this.height.length];
	}

	public int size() {
		return this.side;
	}

	public void put(int index, Cell cell) {
		this.height[index] = cell.height;
		this.strength[index] = PackedErosion.UNIT_HEIGHT.modify(cell, 1.0F);
		this.masked[index] = cell.erosionMask;
	}

	public float centre() {
		if (this.source == null) this.filter.apply(this.height, this.strength, this.masked, this.side, this.iterations);
		else this.filter.frozen(null, this.height, this.strength, this.masked, this.side, this.iterations, this.source, this.target, null);
		return this.height[this.height.length / 2];
	}
}
