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
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CraterReserve;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FilterMark;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverBounds;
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
	record Baseline(FluvialReader reader, Q4PlacementGate.RillIndex lakeHeads, Levels levels, boolean creeks,
		@Nullable CraterReserve craters) {
		RillPlanner.Survey survey(TerrainBlockSource.RillHeight height, @Nullable Runnable poll) {
			return survey(height, poll, height::at);
		}

		private RillPlanner.Survey survey(TerrainBlockSource.RillHeight height, @Nullable Runnable poll, FluvialReader.IceGround incoming) {
			return new RillPlanner.Survey() {
				private final BlockSample column = new BlockSample();

				@Override public boolean mayHaveRiver(int x, int z) {
					if (RiverBounds.mayReceive(reader, x, z)) return true;
					if (poll != null) poll.run();
					return false;
				}

				@Override public RillPlanner.Site at(int x, int z) {
					if (poll != null) poll.run();
					return Baseline.this.at(x, z, this.column, height, incoming);
				}

				@Override public RillPlanner.Survey onGround(HydrologyInput.WornGround.Lane ground) {
					return Baseline.this.survey(ground::height, poll, incoming);
				}
			};
		}

		private RillPlanner.Site at(int x, int z, BlockSample column, TerrainBlockSource.RillHeight height,
				FluvialReader.IceGround incoming) {
			if (excluded(this.lakeHeads, x, z) || !this.reader.owned(x, z)) return BLOCKED;
			if (this.craters != null && this.craters.reserved(x, z, 1)) return BLOCKED;
			double base = height.at(x, z);
			if (!Double.isFinite(base)) return BLOCKED;
			boolean place = FilterMark.lakeBank(this.reader, x, z, base, column);
			if (!place) {
				this.reader.sample(x, z, base, column);
				// Even a low rim can have been cut by the raster that placement no longer uses.
				place = this.reader.header().read.iceShores && column.rasterShoreCut();
			}
			if (place) {
				this.reader.sampleForPlacement(x, z, base, column, false, null, incoming);
			}
			if (!column.owned) return BLOCKED;
			if (this.creeks && (column.landform == BlockSample.DELTA || column.landform == BlockSample.DELTA_ARM)) return BLOCKED;
			boolean graded = this.reader.header().read.gradedFills;
			int bedY = this.levels.scale(WaterSurfaceResolver.encodedBed(column.height, column.water, this.levels.worldHeight,
				graded && column.landform != BlockSample.SEA));
			int waterY = Double.isFinite(column.water)
				? WaterSurfaceResolver.storedTop(column.water, this.levels, graded)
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
			var receipts = result.statistics.get("q4Admissions");
			var lakeHeads = new Q4PlacementGate.RillIndex(receipts instanceof List<?> list ? list : List.of(), memory);
			var baseline = new Baseline(reader, lakeHeads, heightmap.levels(), RiverPieces.CREEKS.on(), input.craters);
			var coordinator = baseline.survey(prepared.source()::rillBaseHeight, input.control::check);
			var lanes = new RillLanes(rows, () -> baseline.survey(prepared.source().rillSampler(), null), heldBytes - lakeHeads.bytes());
			long started = System.nanoTime();
			var rills = RillPlanner.planForPreparation(input, terrain, routing, network, coordinator,
				bytes -> memory.accept(Math.addExact(lakeHeads.bytes(), bytes)), lanes);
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
