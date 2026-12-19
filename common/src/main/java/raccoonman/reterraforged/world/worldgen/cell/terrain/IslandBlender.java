package raccoonman.reterraforged.world.worldgen.cell.terrain;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;

public class IslandBlender implements CellPopulator {
	private CellPopulator baseTerrain;
	private ArchipelagoPopulator archipelago;
	@SuppressWarnings("unused")
	private Levels levels;
	
	public IslandBlender(CellPopulator baseTerrain, ArchipelagoPopulator archipelago, Levels levels) {
		this.baseTerrain = baseTerrain;
		this.archipelago = archipelago;
		this.levels = levels;
	}
	
	// The census binds the exact nodes and settings used by apply.
	public CellPopulator censusBaseTerrain() { return this.baseTerrain; }
	public ArchipelagoPopulator censusArchipelago() { return this.archipelago; }

	@Override
	public void apply(Cell cell, float x, float z) {
		this.baseTerrain.apply(cell, x, z);
		
		if (!this.archipelago.isEnhanced() && cell.terrain != null && cell.terrain.isOverground() && !cell.terrain.isCoast()) {
			return;
		}
		
		this.archipelago.apply(cell, x, z);
	}
}
