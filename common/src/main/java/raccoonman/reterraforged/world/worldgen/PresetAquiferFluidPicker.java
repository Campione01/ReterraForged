package raccoonman.reterraforged.world.worldgen;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;

/** A picker belongs to a single NoiseChunk. Never load a neighbouring tile from an aquifer query. */
public final class PresetAquiferFluidPicker {
	private PresetAquiferFluidPicker() {}

	public static boolean matches(WorldSettings.Properties properties, NoiseSettings noiseSettings, int seaLevel) {
		return seaLevel == properties.seaLevel
			&& (long) noiseSettings.minY() == -(long) properties.worldDepth
			&& (long) noiseSettings.height() == (long) properties.worldDepth + properties.worldHeight;
	}

	public static Aquifer.FluidPicker create(WorldSettings world, BlockState defaultFluid, WorldLookup lookup) {
		return create(world, defaultFluid, (x, z, cell) -> lookup.applyCell(cell, x, z, false, false));
	}

	@FunctionalInterface
	interface Sample {
		void read(int x, int z, Cell cell);
	}

	static Aquifer.FluidPicker create(WorldSettings world, BlockState defaultFluid, Sample sample) {
		int sea = world.properties.seaLevel;
		int land = world.properties.lavaLevel;
		int ocean = world.properties.effectiveLavaLevel();
		var water = new Aquifer.FluidStatus(sea, defaultFluid);
		var lava = new Aquifer.FluidStatus(land, Blocks.LAVA.defaultBlockState());
		if (land == ocean) return (x, y, z) -> y < land ? lava : water;

		var deep = new Aquifer.FluidStatus(ocean, Blocks.LAVA.defaultBlockState());
		float shallow = world.controlPoints.shallowOcean;
		float coast = world.controlPoints.coast;
		int height = world.properties.terrainScaler();
		return new Aquifer.FluidPicker() {
			private final Cell scratch = new Cell();
			private int lastX, lastZ, boundary;
			private Aquifer.FluidStatus status;

			@Override
			public Aquifer.FluidStatus computeFluid(int x, int y, int z) {
				if (y >= Math.min(land, sea)) return water;
				if (status == null || lastX != x || lastZ != z) {
					sample.read(x, z, scratch.reset());
					float edge = scratch.continentEdge;
					if (FluvialLandform.holdsWater(scratch.fluvialLandform) || scratch.fluvialLandform == FluvialLandform.SEA
							|| scratch.terrain.isRiver() || scratch.terrain.isLake() || edge <= shallow) {
						boundary = ocean;
					} else if (edge < coast) {
						boundary = (int) (ocean + (double) (edge - shallow) / (coast - shallow) * ((double) land - ocean));
					} else {
						boundary = land;
					}
					// The local coast and REALISTIC overlay can put the bed below the interpolated boundary.
					int bed = (int) Math.floor(scratch.height * height);
					if (bed < sea) boundary = Math.min(boundary, bed - 5);
					status = boundary == land ? lava : boundary == ocean ? deep
						: new Aquifer.FluidStatus(boundary, Blocks.LAVA.defaultBlockState());
					lastX = x;
					lastZ = z;
				}
				return y < boundary ? status : water;
			}
		};
	}
}
