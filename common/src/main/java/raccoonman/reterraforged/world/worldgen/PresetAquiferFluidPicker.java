package raccoonman.reterraforged.world.worldgen;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.structure.StructureProbe;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** A single noise chunk's picker where the configured lava would reach the sea floor. */
public final class PresetAquiferFluidPicker implements Aquifer.FluidPicker {
	private final GeneratorContext context;
	private final int sea, land, ocean;
	private final float shallow, coast;
	private final Aquifer.FluidStatus water, lava, deep;
	private final Cell cell = new Cell();
	private int lastX, lastZ, boundary;
	private Aquifer.FluidStatus status;

	public static boolean matches(WorldSettings.Properties props, NoiseSettings shape, int sea) {
		return sea == props.seaLevel && shape.minY() == -props.worldDepth && shape.height() == WorldHeight.span(props);
	}

	public static boolean needed(Preset preset) {
		var props = preset.world().properties;
		return preset.rulesVersion() >= WorldRules.STRUCTURE_PLACES && props.lavaLevel > props.effectiveLavaLevel();
	}

	public PresetAquiferFluidPicker(GeneratorContext context, BlockState fluid) {
		this.context = context;
		var world = context.preset.world();
		this.sea = world.properties.seaLevel;
		this.land = world.properties.lavaLevel;
		this.ocean = world.properties.effectiveLavaLevel();
		this.shallow = world.controlPoints.shallowOcean;
		this.coast = world.controlPoints.coast;
		this.water = new Aquifer.FluidStatus(this.sea, fluid);
		this.lava = new Aquifer.FluidStatus(this.land, Blocks.LAVA.defaultBlockState());
		this.deep = new Aquifer.FluidStatus(this.ocean, Blocks.LAVA.defaultBlockState());
	}

	public Aquifer.FluidStatus highestLava() {
		return this.lava;
	}

	@Override
	public Aquifer.FluidStatus computeFluid(int x, int y, int z) {
		if (y >= Math.min(this.land, this.sea)) return this.water;
		if (this.status == null || this.lastX != x || this.lastZ != z) {
			// A search checks one column. Only the actual start needs the filtered bed.
			if (StructureProbe.searching()) {
				this.context.generator.getHeightmap().applyLand(this.cell.reset(), x, z, false);
			} else {
				this.context.cache.provideAtChunk(x >> 4, z >> 4).read(x, z, this.cell);
			}
			this.boundary = this.lavaLevel(this.cell);
			this.status = this.boundary == this.land ? this.lava : this.boundary == this.ocean ? this.deep
				: new Aquifer.FluidStatus(this.boundary, Blocks.LAVA.defaultBlockState());
			this.lastX = x;
			this.lastZ = z;
		}
		return y < this.boundary ? this.status : this.water;
	}

	int lavaLevel(Cell column) {
		float edge = column.continentEdge;
		boolean wet = FluvialLandform.holdsWater(column.fluvialLandform) || column.fluvialLandform == FluvialLandform.SEA
			|| column.terrain.isRiver() || column.terrain.isLake();
		int level;
		if (wet || edge <= this.shallow) {
			level = this.ocean;
		} else if (edge < this.coast) {
			level = (int) (this.ocean + (double) (edge - this.shallow) / (this.coast - this.shallow) * ((double) this.land - this.ocean));
		} else {
			level = this.land;
		}
		int bed = WaterSurfaceResolver.floorY(column, this.context.levels);
		return wet || bed < this.sea ? Math.min(level, bed - 5) : level;
	}
}
