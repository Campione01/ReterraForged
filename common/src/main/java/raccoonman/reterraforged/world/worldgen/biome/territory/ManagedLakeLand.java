package raccoonman.reterraforged.world.worldgen.biome.territory;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;

/**
 * The land around the lakes of a dimension whose land RTF shares out.
 *
 * @param table of the biome source, for a lake that lies in no land
 */
public record ManagedLakeLand(SurfaceBiomes biomes, LandTemperature table) implements LandTemperature {
	@Override
	public float baseTemperature(Climate.TargetPoint target) {
		return this.table.baseTemperature(target);
	}

	@Override
	public Biome biome(Climate.TargetPoint target) {
		return this.table.biome(target);
	}

	@Override
	public Biome biome(Climate.TargetPoint target, Cell cell, Heightmap heightmap) {
		// The cell does not have its bed yet. Once it has, CellSampler.Field.LAND gives the bank as well.
		Holder<Biome> land = this.biomes.landBiome(target, FluvialMarks.bank(cell.fluvialWaterLevel, heightmap.levels()),
			CellSampler.Field.TERRITORY.read(cell, heightmap), CellSampler.Field.BIOME_REGION.read(cell, heightmap), CellSampler.Field.FORMATION.read(cell, heightmap),
			CellSampler.Field.WARMTH.read(cell, heightmap));
		return land == null ? this.table.biome(target) : land.value();
	}
}
