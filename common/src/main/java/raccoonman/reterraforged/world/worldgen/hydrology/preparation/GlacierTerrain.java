package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;
import raccoonman.reterraforged.data.worldgen.preset.settings.GlacierSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierBasins;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;

/** One overlay-free heightmap on the preparation coordinator, never on a tile worker. */
public final class GlacierTerrain implements GlacierPlan.Ground {
	@FunctionalInterface
	public interface Elevation {
		float ownedHeight(int x, int z);
	}

	private final Heightmap map;
	private final Elevation ground;
	private final Cell site = new Cell();

	public GlacierTerrain(Heightmap map, Elevation ground) {
		this.map = map;
		this.ground = ground;
	}

	@Override public float height(int x, int z) {
		return this.ground.ownedHeight(x, z);
	}

	@Override public float regionalTemperature(int x, int z) {
		Cell cell = this.site.reset();
		this.map.applyTerrainAboveWater(cell, x, z);
		// The same regional belt as LandChoice, before the mountain and snow-cap draws.
		this.map.climate().apply(cell, x, z, true);
		return cell.temperature;
	}

	@Override public GlacierPlan.Climate climate(int x, int z) {
		Cell cell = this.site.reset();
		this.map.applyTerrainAboveWater(cell, x, z);
		this.map.applyClimate(cell, x, z, true);
		boolean alpine = switch (cell.biome) {
			case TUNDRA, ALPINE -> true;
			default -> false;
		};
		return new GlacierPlan.Climate(alpine, cell.terrain.isVolcano(), cell.temperature, cell.moisture,
			Drivers.erodibility(cell.terrain.getId()));
	}

	private static GlacierPlan.Settings settings(GlacierSettings ice) {
		return new GlacierPlan.Settings(ice.count, ice.cold, ice.mountains, ice.reach, ice.thickness,
			ice.crevasses, ice.tunnels, ice.meltwater);
	}

	static HydrologyResult finish(GeneratorContext context, HydrologyInput input, LatticeSampler.Sampled land,
			HydrologyResult solved, RillPlan rills) {
		GlacierBasins basins = GlacierBasins.of(input);
		if (basins == null) return solved;
		var control = input.control;
		var lease = control.riverLease();
		var layout = NativeAdaptivePlacementBase.serverLayout(context);
		try (var reader = FluvialReader.open(solved.stored, lease)) {
			int x = (int) input.originX, z = (int) input.originZ, step = (int) input.spacing;
			var plan = rills == null ? RillPlan.EMPTY : rills;
			var island = new RealisticFluvialOverlay.Island(reader, x, z, x + (input.width - 1) * step,
				z + (input.height - 1) * step, land.riverContinents(), null, plan);
			var overlay = new RealisticFluvialOverlay(List.of(island), land.unitsPerNormalized());
			try (var workers = new RowParallel(input.erosion.threads, input.threadFactory, control)) {
				// Give optional lanes back before the runs from this valley need their room.
				var world = context.preset.world().properties;
				GlacierBasins.Survey floor = (left, top, width, wanted, ground, inputs, banks) -> {
					try (var survey = new GlacierSurvey(context, overlay, layout, workers, reader, plan, control);
							var bed = banks == null ? null : GlacierBasins.beforeBanks(solved.stored, control)) {
						survey.read(left, top, width, wanted, ground, inputs, banks, bed);
					}
				};
				return basins.publish(solved, floor, -world.worldDepth, WorldHeight.get(world), control);
			}
		}
	}

	static void bind(HydrologyInput input, Heightmap map, GlacierSettings ice, long seed) {
		var grid = new GlacierPlan.Domain((int) input.originX, (int) input.originZ, input.width, input.height,
			(int) input.spacing, input.seaLevel, Long.hashCode(seed));
		var terrain = new GlacierTerrain(map, (x, z) -> {
			int i = (z - grid.z()) / grid.step() * grid.width() + (x - grid.x()) / grid.step();
			return input.owned[i] != 0 && input.nodeKind[i] == HydrologyInput.LAND
				? input.baseElevation[i] : (float) input.seaLevel;
		});
		GlacierBasins.bind(input, grid, terrain, settings(ice));
	}
}
