package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** Runs only on a preparation coordinator, on the same immutable core and exact block base used by worldgen. */
final class RillPreparation {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	private RillPreparation() {
	}

	record Solved(HydrologyResult core, RillPlan plan, @Nullable FlowRouting routing) {}

	static Solved solve(SolveBackends.PreparedInput prepared, Heightmap heightmap, String domain) {
		var detailed = HydrologySolver.solveForPublication(prepared.input());
		return plan(prepared, heightmap, domain, detailed.result, detailed.state,
			detailed.solve == null ? null : detailed.solve.routing, detailed.network);
	}

	static Solved solveFast(SolveBackends.PreparedInput prepared, Heightmap heightmap, String domain) {
		var detailed = FastPreparation.solveDetailed(prepared.input());
		return plan(prepared, heightmap, domain, detailed.result(), detailed.terrain(), detailed.routing(), detailed.network());
	}

	private static Solved plan(SolveBackends.PreparedInput prepared, Heightmap heightmap, String domain, HydrologyResult result,
		ErosionState terrain, FlowRouting routing, ChannelNetwork network) {
		var input = prepared.input();
		if (result.empty) return new Solved(result, RillPlan.EMPTY, routing);
		java.util.function.LongConsumer memory = input.control instanceof SolveControlAdapter.Controlled live
			? live.rills : ignored -> {};
		try (var scope = new AutoCloseable() { @Override public void close() { memory.accept(0L); } };
			 var reader = FluvialReader.open(result.stored, BlockCompositionAssembly.Lease.none())) {
			var levels = heightmap.levels();
			var column = new BlockSample();
			var receipts = result.statistics.get("q4Admissions");
			var lakeHeads = new Q4PlacementGate.RillIndex(receipts instanceof List<?> list ? list : List.of(), memory);
			var blocked = new RillPlanner.Site(Integer.MIN_VALUE, RillPlanner.Site.NO_WATER, -1, -1, false);
			long started = System.nanoTime();
			var rills = RillPlanner.planForPreparation(input, terrain, routing, network, (x, z) -> {
				input.control.check();
				if (excluded(lakeHeads, x, z) || !reader.owned(x, z)) {
					return blocked;
				}
				double base = prepared.source().rillBaseHeight(x, z);
				if (!Double.isFinite(base)) return blocked;
				reader.sample(x, z, base, column);
				if (!column.owned) return blocked;
				int bedY = levels.scale((float) (column.height / levels.worldHeight));
				int waterY = Double.isFinite(column.water)
					? WaterSurfaceResolver.topBlock((float) (column.water / levels.worldHeight), levels)
					: RillPlanner.Site.NO_WATER;
				if (waterY <= bedY) waterY = RillPlanner.Site.NO_WATER;
				int lake = column.landform == BlockSample.LAKE ? column.lake : -1;
				int stream = column.landform == BlockSample.CHANNEL ? column.stream : -1;
				return new RillPlanner.Site(bedY, waterY, lake, stream, true);
			}, bytes -> memory.accept(Math.addExact(lakeHeads.bytes(), bytes)));
			long millis = (System.nanoTime() - started) / 1_000_000L;
			if (Boolean.getBoolean("reterraforged.rillWitness")) {
				LOGGER.info("REALISTIC rill plan {} in {} ms: {} witnesses {}", domain, millis, rills.metrics(), rills.witnesses());
			} else {
				LOGGER.debug("REALISTIC rill plan {} in {} ms: {}", domain, millis, rills.metrics());
			}
			return new Solved(result, rills.plan(), routing);
		}
	}

	static boolean excluded(Q4PlacementGate.RillIndex index, int x, int z) {
		if (index.isEmpty()) return false;
		// The old dilation was symmetric, including wraparound at the two int limits.
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				if (index.contains(x + dx, z + dz)) return true;
			}
		}
		return false;
	}
}
