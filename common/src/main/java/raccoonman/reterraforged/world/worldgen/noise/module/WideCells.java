package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.function.CellFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;

/** The hash repeats every 2^32 cells. The displacement and the coordinates of a nested noise do not. */
final class WideCells {
	private WideCells() {}

	static float sample(Noise source, float x, float z, int seed, float frequency, float jitter, DistanceFunction metric) {
		float u = x * frequency, v = z * frequency;
		if (Math.abs(u) < 0x1p31F && Math.abs(v) < 0x1p31F) return source.compute(x, z, seed);

		int i = LatticeAxis.index(u), j = LatticeAxis.index(v);
		float fx = LatticeAxis.offset(u, i), fz = LatticeAxis.offset(v, j);
		float first = Float.MAX_VALUE, second = Float.MAX_VALUE;
		int bestX = 0, bestZ = 0;
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				var point = NoiseUtil.cell(seed, i + dx, j + dz);
				float d = metric.apply(dx + point.x() * jitter - fx, dz + point.y() * jitter - fz);
				if (d < first) {
					second = first;
					first = d;
					bestX = dx;
					bestZ = dz;
				} else if (d < second) {
					second = d;
				}
			}
		}
		if (source instanceof WorleyEdge edge) {
			var function = edge.edgeFunction();
			float value = function.apply(first, second);
			return NoiseUtil.map(Float.isFinite(value) ? value : function.min(), function.min(), function.max(), function.range());
		}
		var cells = (Worley) source;
		var function = cells.cellFunction();
		var point = NoiseUtil.cell(seed, i + bestX, j + bestZ);
		if (function == CellFunction.NOISE_LOOKUP) {
			return cells.lookup().compute(u - fx + bestX + point.x(), v - fz + bestZ + point.y(), seed);
		}
		float value = function.apply(seed, i + bestX, j + bestZ, first, point, cells.lookup());
		return function.mapValue(value, cells.min(), cells.max(), cells.max() - cells.min());
	}
}
