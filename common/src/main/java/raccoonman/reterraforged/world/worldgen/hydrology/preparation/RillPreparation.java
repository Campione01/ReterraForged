package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillLanes;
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
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** Runs only on a preparation coordinator, on the same immutable core and exact block base used by worldgen. */
final class RillPreparation {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	private static final AtomicLong LANE_ROUTES = new AtomicLong();
	private static final RillPlanner.Site BLOCKED = new RillPlanner.Site(Integer.MIN_VALUE, RillPlanner.Site.NO_WATER, -1, -1, false);

	private RillPreparation() {
	}

	/** Rill routes the plans of all solves have taken over from their lanes since the process started. Tests tell the paths apart by it. */
	static long laneRoutes() {
		return LANE_ROUTES.get();
	}

	record Solved(HydrologyResult core, RillPlan plan, @Nullable FlowRouting routing) {}

	/** The finished block columns before any rill. Any number of threads may read them, each with its own sample. */
	private record Baseline(FluvialReader reader, Q4PlacementGate.RillIndex lakeHeads, Levels levels, boolean creeks) {
		RillPlanner.Site at(int x, int z, BlockSample column, TerrainBlockSource.RillHeight height) {
			if (excluded(this.lakeHeads, x, z) || !this.reader.owned(x, z)) return BLOCKED;
			double base = height.at(x, z);
			if (!Double.isFinite(base)) return BLOCKED;
			this.reader.sample(x, z, base, column);
			if (!column.owned) return BLOCKED;
			if (this.creeks && (column.landform == BlockSample.DELTA || column.landform == BlockSample.DELTA_ARM)) return BLOCKED;
			int bedY = this.levels.scale((float) (column.height / this.levels.worldHeight));
			int waterY = Double.isFinite(column.water)
				? WaterSurfaceResolver.topBlock((float) (column.water / this.levels.worldHeight), this.levels)
				: RillPlanner.Site.NO_WATER;
			if (waterY <= bedY) waterY = RillPlanner.Site.NO_WATER;
			int lake = column.landform == BlockSample.LAKE ? column.lake : -1;
			int stream = column.landform == BlockSample.CHANNEL || this.creeks && column.landform == BlockSample.BANK
				? this.reader.vectors().sourceStream(column.stream) : -1;
			return new RillPlanner.Site(bedY, waterY, lake, stream, true);
		}
	}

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
		var live = input.control instanceof SolveControlAdapter.Controlled controlled ? controlled : null;
		java.util.function.LongConsumer memory = live != null ? live.rills : ignored -> {};
		long heldBytes = live != null ? live.rillBytes : 0L;
		try (var scope = new AutoCloseable() { @Override public void close() { memory.accept(0L); } };
			 var reader = FluvialReader.open(result.stored, BlockCompositionAssembly.Lease.none());
			 var rows = new RowParallel(input.erosion.threads, input.threadFactory, input.control)) {
			var column = new BlockSample();
			var receipts = result.statistics.get("q4Admissions");
			var lakeHeads = new Q4PlacementGate.RillIndex(receipts instanceof List<?> list ? list : List.of(), memory);
			var baseline = new Baseline(reader, lakeHeads, heightmap.levels(), RiverPieces.CREEKS.on());
			TerrainBlockSource.RillHeight height = prepared.source()::rillBaseHeight;
			var lanes = new RillLanes(rows, () -> {
				var own = new BlockSample();
				var sampler = prepared.source().rillSampler();
				return (x, z) -> baseline.at(x, z, own, sampler);
			}, heldBytes - lakeHeads.bytes());
			long started = System.nanoTime();
			var rills = RillPlanner.planForPreparation(input, terrain, routing, network, (x, z) -> {
				input.control.check();
				return baseline.at(x, z, column, height);
			}, bytes -> memory.accept(Math.addExact(lakeHeads.bytes(), bytes)), lanes);
			long millis = (System.nanoTime() - started) / 1_000_000L;
			LANE_ROUTES.addAndGet(lanes.takenRoutes());
			if (Boolean.getBoolean("reterraforged.rillWitness")) {
				LOGGER.info("REALISTIC rill plan {} in {} ms: {} witnesses {}", domain, millis, rills.metrics(), rills.witnesses());
			} else {
				LOGGER.debug("REALISTIC rill plan {} in {} ms: {}, {} routes from lanes", domain, millis, rills.metrics(), lanes.takenRoutes());
			}
			return new Solved(result, rills.plan(), routing);
		}
	}

	static boolean excluded(Q4PlacementGate.RillIndex index, int x, int z) { return index.touches(x, z); }
}
