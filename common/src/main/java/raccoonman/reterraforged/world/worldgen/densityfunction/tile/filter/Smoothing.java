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
		
		// For a three by three footprint the same three weights repeat in every cell.
		// Keep the original margin, row order and additions, including zero-weight corners.
		boolean square = radius >= 1 && radiusSq >= 2 && radiusSq < 4;
		int reach = square ? 1 : radius;
		float edge = 1.0F - 1.0F / radiusSq, corner = 1.0F - 2.0F / radiusSq;
		int maxZ = cellMap.getBlockSize().total() - radius;
		int maxX = cellMap.getBlockSize().total() - radius;
		for (int z = radius; z < maxZ; ++z) {
			for (int x = radius; x < maxX; ++x) {
				Cell cell = cellMap.getCellRaw(x, z);
				if (!cell.erosionMask) {
					float total = 0.0F;
					float weights = 0.0F;
					for (int dz = -reach; dz <= reach; ++dz) {
						for (int dx = -reach; dx <= reach; ++dx) {
							float dist2 = (float) (dx * dx + dz * dz);
							if (dist2 <= radiusSq) {
								int px = x + dx;
								int pz = z + dz;
								Cell neighbour = cellMap.getCellRaw(px, pz);
								if (!neighbour.isAbsent()) {
									float value = neighbour.height;
									float weight = square ? (dist2 == 0 ? 1.0F : dist2 == 1 ? edge : corner) : 1.0F - dist2 / radiusSq;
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

	// Both representations keep the post-erosion heights for the modifier. Each pass reads one frozen plane.
	void frozen(Cell[] cells, float[] height, float[] strength, boolean[] masked, int side, int iterations,
			float[] source, float[] target, Runnable check) {
		float square = smoothingRadius * smoothingRadius;
		if (!(square > 0) || smoothingRate == 0) return;
		int radius = NoiseUtil.round(smoothingRadius + 0.5F);
		if (cells == null) System.arraycopy(height, 0, source, 0, source.length);
		else for (int i = 0; i < source.length; i++) source[i] = cells[i].height;
		for (int pass = 0; pass < iterations; pass++) {
			System.arraycopy(source, 0, target, 0, source.length);
			for (int z = radius; z < side - radius; z++) {
				if (check != null) check.run();
				for (int x = radius; x < side - radius; x++) {
					int i = z * side + x;
					if (cells == null ? masked[i] : cells[i].erosionMask) continue;
					float sum = 0, weights = 0;
					for (int dz = -radius; dz <= radius; dz++) {
						for (int dx = -radius; dx <= radius; dx++) {
							int distance = dz * dz + dx * dx;
							if (distance > square) continue;
							float weight = 1.0F - distance / square;
							sum += source[i + dz * side + dx] * weight;
							weights += weight;
						}
					}
					float delta = (source[i] - sum / weights) * smoothingRate;
					float change = cells == null ? modifier.getValueModifier(height[i]) * strength[i] * delta
						: modifier.modify(cells[i], delta);
					target[i] = source[i] - change;
				}
			}
			float[] swap = target;
			target = source;
			source = swap;
		}
		if (cells == null) System.arraycopy(source, 0, height, 0, height.length);
		else for (int i = 0; i < source.length; i++) cells[i].height = source[i];
	}

	public static Smoothing make(FilterSettings.Smoothing settings, Levels levels) {
		return new Smoothing(settings.smoothingRadius, settings.smoothingRate, Modifier.range(levels.ground(1), levels.ground(120)).invert());
	}
}
