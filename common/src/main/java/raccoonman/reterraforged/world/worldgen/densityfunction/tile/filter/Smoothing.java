package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

public record Smoothing(float smoothingRadius, float smoothingRate, Modifier modifier) implements Filter {

	@Override
	public void apply(Filterable map, int seedX, int seedZ, int iterations) {
		while (iterations-- > 0) {
			this.apply(map);
		}
	}

	private void apply(Filterable cellMap) {
		int radius = NoiseUtil.round(this.smoothingRadius + 0.5F);
		float radiusSq = this.smoothingRadius * this.smoothingRadius;
		
		int maxZ = cellMap.getBlockSize().total() - radius;
		int maxX = cellMap.getBlockSize().total() - radius;
		for (int z = radius; z < maxZ; ++z) {
			for (int x = radius; x < maxX; ++x) {
				Cell cell = cellMap.getCellRaw(x, z);
				if (!cell.erosionMask) {
					float total = 0.0F;
					float weights = 0.0F;
					for (int dz = -radius; dz <= radius; ++dz) {
						for (int dx = -radius; dx <= radius; ++dx) {
							float dist2 = (float) (dx * dx + dz * dz);
							if (dist2 <= radiusSq) {
								int px = x + dx;
								int pz = z + dz;
								Cell neighbour = cellMap.getCellRaw(px, pz);
								if (!neighbour.isAbsent()) {
									float value = neighbour.height;
									float weight = 1.0F - dist2 / radiusSq;
									total += value * weight;
									weights += weight;
								}
							}
						}
					}
					if (weights > 0.0F) {
						float dif = cell.height - total / weights;
						Cell cell2 = cell;
						cell2.height -= this.modifier.modify(cell, dif * this.smoothingRate);
					}
				}
			}
		}
	}
	
	/**
	 * The same passes on bare planes of {@code side * side} cells in row order. A height is normalized and is changed in place,
	 * so the next cell already reads it.
	 *
	 * @param strength the part of each cell's modifier that its height does not change
	 * @param masked cells that keep their height
	 */
	public void apply(float[] height, float[] strength, boolean[] masked, int side, int iterations) {
		int radius = NoiseUtil.round(this.smoothingRadius + 0.5F);
		float radiusSq = this.smoothingRadius * this.smoothingRadius;
		int width = 2 * radius + 1, count = 0;
		int[] offsets = new int[width * width];
		float[] weights = new float[width * width];
		float sum = 0.0F;
		for (int dz = -radius; dz <= radius; ++dz) {
			for (int dx = -radius; dx <= radius; ++dx) {
				float dist2 = (float) (dx * dx + dz * dz);
				if (dist2 > radiusSq) continue;
				offsets[count] = dz * side + dx;
				weights[count] = 1.0F - dist2 / radiusSq;
				sum += weights[count++];
			}
		}
		if (!(sum > 0.0F)) return;
		while (iterations-- > 0) {
			for (int z = radius; z < side - radius; ++z) {
				for (int i = z * side + radius, end = (z + 1) * side - radius; i < end; ++i) {
					if (masked[i]) continue;
					float total = 0.0F;
					for (int k = 0; k < count; ++k) total += height[i + offsets[k]] * weights[k];
					float old = height[i];
					float dif = old - total / sum;
					height[i] = old - this.modifier.getValueModifier(old) * strength[i] * (dif * this.smoothingRate);
				}
			}
		}
	}

	public static Smoothing make(FilterSettings.Smoothing settings, Levels levels) {
		return new Smoothing(settings.smoothingRadius, settings.smoothingRate, Modifier.range(levels.ground(1), levels.ground(120)).invert());
	}
}
