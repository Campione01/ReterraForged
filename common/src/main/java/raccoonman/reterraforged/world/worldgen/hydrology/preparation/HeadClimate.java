package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelStarts;

/** Reads the original terrain name at a candidate source. Badlands hills and hills have the same erosion driver. */
record HeadClimate(Heightmap map) implements ChannelStarts.Climate {
	@Override public int terrain(int x, int z) {
		try (var resource = Cell.getResource()) {
			Cell cell = resource.get().reset();
			this.map.applyTerrainAboveWater(cell, x, z);
			VolcanoPopulator.modifyVolcanoType(cell, this.map.levels());
			return cell.terrain.getId();
		}
	}

	@Override public boolean snow(int x, int z) {
		try (var resource = Cell.getResource()) {
			Cell cell = resource.get().reset();
			this.map.applyTerrainAboveWater(cell, x, z);
			this.map.applyClimate(cell, x, z, true);
			return switch (cell.biome) {
				case TUNDRA, ALPINE -> true;
				default -> false;
			};
		}
	}
}
