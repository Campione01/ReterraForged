package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SyntheticIsland;

/**
 * Manual: finds a small synthetic landmass on which production's forcing re-levels a lake (statistic 13_lakeExits), for the
 * version guard. Usage: RelevelGuardProbe <island seed> <scale> <radius>... (one run per island seed:scale:radius triple)
 */
public final class RelevelGuardProbe {
	private RelevelGuardProbe() {
	}

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		for (String arg : args) {
			String[] p = arg.split(":");
			long started = System.nanoTime();
			var outcome = p[0].equals("bowl") ? solve(bowl(Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]), Double.parseDouble(p[4]),
					p.length > 5 ? Double.parseDouble(p[5]) : 70.0, p.length > 6 ? Double.parseDouble(p[6]) : 600.0, p.length > 7 ? Double.parseDouble(p[7]) : 150.0))
				: solve(Integer.parseInt(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]));
			System.out.printf("RELEVEL_PROBE %s %s (%.1f s)%n", arg, outcome, (System.nanoTime() - started) / 1e9);
		}
		System.exit(0);
	}

	static String solve(int seed, double scale, double radius) {
		return solve(surface(TestContexts.preset(), seed, scale, radius));
	}

	/** A dome island of radius 600 and 70 blocks, with a bowl of the given depth and radius at (150, 0), deeper by tilt toward the coast. */
	static CanonicalWorldFixture.Surface bowl(double depth, double radius, double tilt, double rim) {
		return bowl(depth, radius, tilt, rim, 70.0, 600.0, 150.0);
	}

	/** The same with the dome's height and radius and the bowl centre's distance from the dome's top as parameters. */
	static CanonicalWorldFixture.Surface bowl(double depth, double radius, double tilt, double rim, double domeHeight, double domeRadius, double at) {
		// The heightmap's vertical scale is 2/3 of a block per 1/worldHeight here (measured): heights below are in blocks.
		float perBlock = 1.5F / TestContexts.preset().world().properties.worldHeight;
		return (x, z, cell, water) -> {
			double r = Math.sqrt((double) x * x + (double) z * z);
			double h = r < domeRadius ? domeHeight * (1.0 - r / domeRadius) + 0.5 : -5.0;
			double d = Math.sqrt((x - at) * (x - at) + (double) z * z);
			if (r < domeRadius && d < radius) {
				double q = 1.0 - (d / radius) * (d / radius);
				h -= depth * q * (1.0 + tilt * (x - at) / radius);
			} else if (r < domeRadius && d < radius + 40) {
				h += rim * (1.0 - (d - radius) / 40.0);
			}
			cell.height = water + (float) (h * perBlock);
			return h > 0;
		};
	}

	static String solve(CanonicalWorldFixture.Surface surface) {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var preparation = CanonicalWorldFixture.preparation(preset, 42L, () -> 2L << 30, surface, new AtomicInteger());
		var work = PreparationWork.fixed(2, Thread.NORM_PRIORITY - 1, () -> false);
		var resolution = preparation.resolve(new BlockPos(0, 64, 0), work);
		if (!(resolution instanceof LandmassPreparation.Resolved resolved)) return "not resolved: " + resolution;
		var planning = preparation.plan(resolved.descriptor(), new LandmassPreparation.Named(FluvialQuality.DRAFT));
		if (!(planning instanceof LandmassPreparation.Plan plan)) return "not planned: " + planning;
		var input = new java.util.concurrent.atomic.AtomicReference<raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput>();
		preparation.solveInputForTest(input::set);
		var outcome = preparation.compute(plan, work);
		if (!(outcome instanceof LandmassPreparation.Computed computed)) return "not computed: " + outcome;
		var detailed = raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver.solveDetailed(input.get(), true);
		Map<?, ?> exits = (Map<?, ?>) detailed.result.statistics.get("13_lakeExits");
		return "lattice " + computed.lattice() + " hash " + computed.storedFormHash().value() + " detailed " + detailed.result.contentHash.substring(0, 8)
			+ " lakes " + detailed.state.lakeCount + " lakeExits " + exits + " base(150,0) " + base(input.get(), 150, 0) + " base(0,0) " + base(input.get(), 0, 0)
			+ " base(300,0) " + base(input.get(), 300, 0) + " sea " + input.get().seaLevel;
	}

	static String base(raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput in, double x, double z) {
		int i = (int) Math.round((x - in.originX) / in.spacing), j = (int) Math.round((z - in.originZ) / in.spacing);
		return in.baseElevation[j * in.width + i] + "/" + in.nodeKind[j * in.width + i];
	}

	/** SyntheticIsland's base elevation (blocks) around (0, 0), its coordinates multiplied by {@code scale}. */
	static CanonicalWorldFixture.Surface surface(Preset preset, int seed, double scale, double radius) {
		double sea = 62.0;
		var island = new SyntheticIsland(seed, sea, 0.0, 0.0, radius);
		float perBlock = 1.5F / preset.world().properties.worldHeight;
		return (x, z, cell, water) -> {
			double h = island.height(x * scale, z * scale);
			cell.height = water + (float) ((h - sea) * perBlock);
			return h > sea;
		};
	}
}
