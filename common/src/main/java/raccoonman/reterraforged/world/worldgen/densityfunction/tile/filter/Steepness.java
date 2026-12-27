package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Filter.Visitor;

public record Steepness(int radius, float scaler, float waterLevel) implements Filter, Visitor {

	@Override
	public void apply(Filterable cellMap, int seedX, int seedZ, int iterations) {
		this.iterate(cellMap, this);
	}

	@Override
	public void visit(Filterable cellMap, Cell cell, int cx, int cz) {
		// On a creek bank the first pass measured the hillside. Its short cut to water is no rock face.
		if ((cell.fluvialFlags & Cell.CREEK_SIDE) != 0) return;
		boolean cut = cell.fluvialSurface() && Float.isFinite(cell.fluvialBankBaseHeight);
		boolean bank = cell.fluvialSurface() && (cut || cell.fluvialGorgeWall
			|| cell.fluvialLandform == FluvialLandform.BANK || cell.fluvialLandform == FluvialLandform.SHORE
			|| cell.fluvialLandform == FluvialLandform.WALL);
		boolean besideRiver = false;
		float bankHeightDif = 0.0F;
		float totalHeightDif = 0.0F;
		for (int dz = -1; dz <= 2; ++dz) {
			for (int dx = -1; dx <= 2; ++dx) {
				if (dx != 0 || dz != 0) {
					int x = cx + dx * this.radius;
					int z = cz + dz * this.radius;
					Cell neighbour = cellMap.getCellRaw(x, z);
					if (!neighbour.isAbsent()) {
						float height = Math.max(neighbour.height, this.waterLevel);
						float difference = Math.abs(cell.height - height) / this.radius;
						totalHeightDif += difference;
						if (bank) {
							if (neighbour.fluvialWaterLevel > 0.0F && FluvialLandform.holdsWater(neighbour.fluvialLandform)) {
								besideRiver |= neighbour.fluvialLandform != FluvialLandform.LAKE;
								float water = Math.max(neighbour.fluvialWaterLevel, this.waterLevel);
								difference = Math.abs(cell.height - water) / this.radius;
							}
							bankHeightDif += difference;
						}
					}
				}
			}
		}
		cell.gradient = totalHeightDif * this.scaler;
		// Only erosion sees the slope to water. A shore without a river keeps its lake's protection.
		if (cut || besideRiver) {
			if (!cut) cell.fluvialBankBaseHeight = cell.height;
			cell.fluvialBankBaseGradient = bankHeightDif * this.scaler;
		}
	}
	
	public static Steepness make(int radius, float scaler, Levels levels) {
		return new Steepness(radius, scaler, levels.water);
	}
}
