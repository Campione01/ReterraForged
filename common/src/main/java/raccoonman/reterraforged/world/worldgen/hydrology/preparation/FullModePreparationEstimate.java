package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

/**
 * Cold, single-island wall time for STANDARD preparation through publication, conditional on success.
 * Regular routing uses separate costs for the committed epochs and the work before NETWORK.
 * Native routing retains the 8419df95 BALANCED seed-42 climate calibration at 16 workers and 8 GiB.
 * Native LEGACY committed 20 in R4. Both engines estimate publication from NETWORK through READY.
 * Worker transfers for regular routing are projections from measured CPU at 16 workers.
 */
public final class FullModePreparationEstimate {
	private FullModePreparationEstimate() {}

	/**
	 * The planned solve lattice supplies the enclosing rectangle and solve-node count. Land points are an optional
	 * count on a separate regular grid, whose spacing is in blocks. The optional working-surface estimate counts
	 * exact column evaluations (including repeat visits) per erosion epoch, excluding the initial surface.
	 */
	public record Workload(PreparationLattice lattice, OptionalLong coarseLandPoints, int landSpacingBlocks,
		OptionalLong exactEvaluationsPerEpoch) {
		public Workload {
			Objects.requireNonNull(lattice);
			if (landSpacingBlocks < 1 || coarseLandPoints.orElse(0) < 0 || exactEvaluationsPerEpoch.orElse(0) < 0) {
				throw new IllegalArgumentException("Invalid full-mode workload");
			}
		}

		/** Uses the already-resolved identity. No terrain, native columns or solver arrays are sampled. */
		public static Workload fromPlan(LandmassPreparation.Plan plan) {
			return fromPlan(plan, plan.descriptor().coarseLandMask().length);
		}

		private static Workload fromPlan(LandmassPreparation.Plan plan, int points) {
			return new Workload(plan.coverageLattice(), OptionalLong.of(points),
				plan.descriptor().coarseSpacing(), OptionalLong.empty());
		}

		/** Counts world columns between the first and last coarse points, both inclusive. */
		public double frameColumns() {
			long width = (long) lattice.maxX() - lattice.originX() + 1;
			long height = (long) lattice.maxZ() - lattice.originZ() + 1;
			return (double) width * height;
		}
	}

	public enum SurfaceBasis { SUPPLIED_EVALUATIONS, COARSE_LAND_AREA, REFERENCE_LAND_FRACTION }

	/**
	 * The regular scenarios cover the measured phase-rate spread and worker extrapolation.
	 * Native climate uses measured setup and the middle 60% of epoch times for the central case.
	 * The low and high cases use the fast and slow ends of this group, adding each outer deviation once.
	 * LEGACY repeats its R4 first-pair mean, 20-epoch mean and slowest committed epoch, respectively.
	 * The two errors are distances from the central scenario. Coarse preflight also allows for
	 * cold startup and the uncertainty of transferring one measured island's rates to another.
	 * These scenarios are not confidence intervals.
	 */
	public record WallSeconds(double low, double central, double high) {
		public WallSeconds {
			if (!(0 <= low && low <= central && central <= high && Double.isFinite(high))) {
				throw new IllegalArgumentException("Invalid full-mode time range");
			}
		}

		public double lowerError() { return central - low; }
		public double upperError() { return high - central; }

		/** Keep the measured transfer margin for work whose speed we have not observed yet.
		 * The cold-start supplement in the high scenario is not a per-stage cost. */
		public double unmeasuredSeconds() { return central + Math.min(upperError(), central * TRANSFER_MARGIN); }
	}

	public record Estimate(Workload workload, int epochs, RunoffProfile runoff, SurfaceBasis surfaceBasis,
		double modeledEvaluationsPerEpoch, WallSeconds wallSeconds) {}

	/** Central seconds shared by the preflight and the running progress bar. Sampling is part of setup. */
	record Schedule(Estimate estimate, double sampling, double setup, double evolution, double publication,
			RegularTiming regular, double pending) {
		Schedule(Estimate estimate, double sampling, double setup, double evolution, double publication) {
			this(estimate, sampling, setup, evolution, publication, null, estimate.wallSeconds().unmeasuredSeconds());
		}

		double total() { return estimate.wallSeconds().central(); }

		Schedule forRuntime(int workers) {
			if (regular == null || workers >= 16) return this;
			// A 51.85M-column island took 48.76 s on one worker. Extrapolating
			// the cold 16-worker phases gave 234 s. Remove the excess transfer
			// in proportion to that same worker term, fading to the calibrated range.
			double frame = estimate.workload().frameColumns() / 1_000_000;
			double weight = Math.clamp((153 - frame) / (153 - 51.85), 0.0, 1.0);
			double extra = 16.0 / workers - 1;
			double transfer = (234 / 48.76 - 1) / 15;
			double prior = total() / (1 + weight * transfer * extra);
			return new Schedule(estimate, sampling, setup, evolution, publication, regular, prior);
		}
	}

	/** The last commit leaves a separate routing, join-reference and packing interval.
	 * Its duration does not scale with the number or observed pace of the epochs. */
	record RegularTiming(double first, double subsequent, double transition, double fixedPublicationShare) {
		double committed(double epochs) {
			return Math.min(1, epochs) * first + Math.max(0, epochs - 1) * subsequent;
		}
	}

	/** Estimates for serially dispatched islands, in dispatch order, including the worker count and quality requested. */
	public record Preflight(List<Estimate> islands, int workers, FluvialQuality quality) {
		public Preflight {
			islands = List.copyOf(islands);
			Objects.requireNonNull(quality);
			if (islands.isEmpty() || workers < 1) throw new IllegalArgumentException("Invalid full-mode preflight");
		}

		public WallSeconds totalWallSeconds() {
			double low = 0, central = 0, high = 0;
			for (var island : islands) {
				low += island.wallSeconds().low();
				central += island.wallSeconds().central();
				high += island.wallSeconds().high();
			}
			return new WallSeconds(low, central, high);
		}
	}

	/**
	 * Model the same ordered starts as runCanonical, using central completion times. A positive
	 * budget limits the time spent before the last start, never the duration of the last island.
	 * Condition the earlier islands' upper margins on reaching that start. With no budget, or
	 * when the first island alone exhausts it, all island times remain unchanged.
	 */
	static Preflight dispatch(List<Estimate> plans, int workers, FluvialQuality quality, int budgetSeconds) {
		if (budgetSeconds == 0 || plans.size() == 1) return new Preflight(plans, workers, quality);
		int last = 0;
		double start = 0;
		while (last + 1 < plans.size()) {
			double next = start + plans.get(last).wallSeconds().central();
			if (next >= budgetSeconds) break;
			start = next;
			last++;
		}
		var started = new ArrayList<>(plans.subList(0, last + 1));
		double slack = budgetSeconds - start;
		for (int i = 0; i < last; i++) {
			var island = started.get(i);
			var time = island.wallSeconds();
			if (time.upperError() > slack) {
				var bounded = new WallSeconds(time.low(), time.central(), time.central() + slack);
				started.set(i, new Estimate(island.workload(), island.epochs(), island.runoff(), island.surfaceBasis(),
					island.modeledEvaluationsPerEpoch(), bounded));
			}
			slack = Math.max(0, slack - time.upperError());
		}
		return new Preflight(started, workers, quality);
	}

	/** Prefix includes the bootstrap surface. Epoch costs cover entry through commit. */
	private record Calibration(WallSeconds prefixSeconds, WallSeconds epochSeconds, double referenceEvaluations,
		double proofShare, double frameColumns, double landColumns) {
		// Seed 42 on 8419df95. The editor supplies the initial lattice and coarse LAND area.
		static final Calibration CLIMATE = new Calibration(
			new WallSeconds(281.2597101, 281.2597101, 281.2597101),
			new WallSeconds(22.376243616666667, 23.529320827777777, 24.854734376666666),
			6_986_383_347L / 30.0, 0.6281902811753469, 1_361_240_257.0, 11_039L * 256.0 * 256.0);
		// R4 native LEGACY first-pair mean, 20-epoch mean and maximum, using the R5 projected geometry.
		static final Calibration LEGACY = new Calibration(new WallSeconds(766.880044, 766.880044, 766.880044),
			new WallSeconds(250.152442, 6_284.267175 / 20.0, 857.255695),
			(373_620_678L + 377_123_742L) / 2.0, 1_622.854 / 6_284.267175,
			1_382_179_585.0, 5_034_022L * 12.0 * 12.0);
	}

	/**
	 * Tile generations include repeat misses. Their density follows coarse LAND area, falling back to the
	 * reference land fraction when only the frame is known. Other publication work follows solve-node count.
	 * With a measured reference, secondsPerTile is generation CPU per miss and effectiveParallelism is that
	 * CPU divided by elapsed generation time, including batch barriers.
	 */
	record Publication(double frameColumns, double landColumns, int solveNodes, long generated,
		double secondsPerTile, double effectiveParallelism, double otherSeconds) {
		double wallSeconds(Workload work) {
			return wallSeconds(work, 16);
		}

		double wallSeconds(Workload work, int workers) {
			double areaScale = work.coarseLandPoints().isPresent()
				? boundedLandColumns(work) / landColumns : work.frameColumns() / frameColumns;
			double generations = generated * areaScale;
			// For tile generation alone, solve S + P = CPU and S + P / 16 = measured wall.
			double parallelShare = Math.clamp((effectiveParallelism - 1) / 15, 0.0, 1.0);
			double generation = generations * secondsPerTile / effectiveParallelism;
			return generation * (1 + parallelShare * (16.0 / workers - 1)) + otherSeconds * work.lattice().nodes() / solveNodes;
		}
	}

	// Publication reference: 054437fc integrated seed 42, BALANCED climate, 16 workers, 8 GiB.
	// NETWORK through READY. Only exact survey tile generations have separate CPU and wall
	// counters. Shore recovery, composition, verification and writing stay in the remainder.
	private static final Publication PUBLICATION = new Publication(
		1_361_240_257.0, 723_451_904.0, 9_458_705, 4_701L,
		0.949036774090619, 6.9348620340328475, 442.0495367000001);

	private static double boundedLandColumns(Workload work) {
		double area = (double) work.coarseLandPoints().getAsLong() * work.landSpacingBlocks() * work.landSpacingBlocks();
		return Math.min(work.frameColumns(), area);
	}

	// R14, c78b049e. Scale setup and committed epochs separately. Interpolate in inverse worker
	// count, equivalent to fitting a serial cost and a divisible cost between adjacent observations.
	private record Rate(double setup, double epoch) {
		static final Rate BASE = new Rate(1, 1);
		// The paired 4- and 8-worker epoch times overlap and reverse order.
		// Pool those observations instead of assuming that extra workers make the solver slower.
		static final double POOLED_EPOCH = 53.68117155 / 47.4319658;
		static final Rate EIGHT = new Rate(359.7293741 / 292.5559795, POOLED_EPOCH);
		static final Rate FOUR = new Rate(483.53749665 / 292.5559795, POOLED_EPOCH);

		static Rate forWorkers(int workers) {
			if (workers == 16) return BASE;
			if (workers == 8) return EIGHT;
			if (workers == 4) return FOUR;
			var fast = workers > 8 ? BASE : EIGHT;
			var slow = workers > 8 ? EIGHT : FOUR;
			double t = (workers > 8 ? 16.0 : 8.0) / workers - 1;
			return new Rate(fast.setup + t * (slow.setup - fast.setup), fast.epoch + t * (slow.epoch - fast.epoch));
		}
	}

	// At scale 2,000 the three standard profiles had identical samples and exact work.
	// DETAILED uses the 128/32/4 profile. Normalize its CPU by the two adjacent standard runs.
	private record Profile(double setup, double epoch, double evaluations) {
		static final Profile STANDARD = new Profile(1, 1, 1);
		static final Profile DETAILED = new Profile(129.28125 / 124.5546875, 11.984375 / 11.015625, 6_629_799.0 / 6_543_805);

		static Profile of(FluvialQuality quality) {
			return switch (quality) {
				case DRAFT, FAST, BALANCED -> STANDARD;
				case DETAILED -> DETAILED;
			};
		}
	}

	// R12: of 222.71 seconds outside proof passes, 95.74 were outside native stages too.
	// Model only that residual by the actual grid density. Node and exact-work limits are ceilings.
	private static final double GRID_SHARE = 95.7397003 / 222.7114872;
	// Largest relative change in the observed worker multipliers between scales 2,000 and
	// 10,000 was 31.91% (8-worker epochs). The largest deviation around the pooled rate was 9.22%.
	private static final double TRANSFER_MARGIN = 0.32;

	/** Retain the reference calibration for callers with no worker or quality information. */
	public static Estimate estimate(Workload work, int epochs, RunoffProfile runoff) {
		return estimate(work, epochs, runoff, 16, FluvialQuality.BALANCED);
	}

	static Estimate estimate(Workload work, int epochs, RunoffProfile runoff, int workers, FluvialQuality quality) {
		return schedule(work, epochs, runoff, workers, quality).estimate();
	}

	static Schedule schedule(Workload work, int epochs, RunoffProfile runoff, int workers, FluvialQuality quality) {
		return schedule(work, epochs, runoff, workers, quality, null);
	}

	static Schedule schedule(LandmassPreparation.Plan plan, int epochs, RunoffProfile runoff, int workers, FluvialQuality quality) {
		var mask = plan.descriptor().coarseLandMask();
		return schedule(Workload.fromPlan(plan, mask.length), epochs, runoff, workers, quality, mask);
	}

	static Schedule schedule(Workload work, int epochs, RunoffProfile runoff, int workers, FluvialQuality quality, long[] mask) {
		if (epochs < 1) throw new IllegalArgumentException("Epoch count must be positive");
		if (EvolutionEngine.regularSelected()) return regular(work, epochs, runoff, workers, quality);
		var calibration = switch (runoff) {
			case LEGACY -> Calibration.LEGACY;
			case CLIMATE_REDISTRIBUTED_V1 -> Calibration.CLIMATE;
		};
		boolean climate = calibration == Calibration.CLIMATE;
		var profile = climate ? Profile.of(quality) : Profile.STANDARD;
		var rate = climate ? Rate.forWorkers(workers) : Rate.BASE;
		double frameScale = work.frameColumns() / calibration.frameColumns();
		double evaluations;
		SurfaceBasis basis;
		if (work.exactEvaluationsPerEpoch().isPresent()) {
			evaluations = work.exactEvaluationsPerEpoch().getAsLong();
			basis = SurfaceBasis.SUPPLIED_EVALUATIONS;
		} else if (work.coarseLandPoints().isPresent()) {
			evaluations = calibration.referenceEvaluations() * boundedLandColumns(work) / calibration.landColumns() * profile.evaluations;
			basis = SurfaceBasis.COARSE_LAND_AREA;
		} else {
			evaluations = calibration.referenceEvaluations() * frameScale * profile.evaluations;
			basis = SurfaceBasis.REFERENCE_LAND_FRACTION;
		}
		// The profile's epoch cost already includes the exact work at that quality.
		double proofScale = evaluations / (calibration.referenceEvaluations() * profile.evaluations);
		double otherScale = climate ? frameScale + GRID_SHARE * (work.lattice().nodes() / 9_458_705.0 - frameScale) : frameScale;
		double epochScale = calibration.proofShare() * proofScale + (1.0 - calibration.proofShare()) * otherScale;
		double scaledEpochs = epochs * epochScale * rate.epoch * profile.epoch;
		double setup = frameScale * rate.setup * profile.setup;
		double tail = PUBLICATION.wallSeconds(work, climate ? workers : 16);
		var prefixes = calibration.prefixSeconds();
		var perEpoch = calibration.epochSeconds();
		// R23: a wide native frame shares the scratch quota equally between height frames and arcs.
		// Estimate the land outside that height prefix, not the number of disk misses. Median excess
		// seconds per million such columns across the three islands: 0.662 at setup, 0.328 per epoch
		// (median E2..E30, so the time to bootstrap and the first commit are never counted twice).
		double exposed = 0;
		if (climate && work.frameColumns() > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT) {
			double land = work.coarseLandPoints().isPresent() ? boundedLandColumns(work) : calibration.landColumns() * frameScale;
			double capacity = TerrainScratch.ROOT_BYTES / 2 / Float.BYTES;
			exposed = Math.max(0, land - capacity) / 1_000_000;
		} else if (climate && work.coarseLandPoints().isPresent()) {
			exposed = ordinaryExposedColumns(work, mask) / 1_000_000.0;
		}
		double extraSetup = exposed * 0.662 * rate.setup * profile.setup;
		double extraEpochs = exposed * 0.328 * epochs * rate.epoch * profile.epoch;
		double prefix = prefixes.central() * setup + extraSetup;
		double evolution = scaledEpochs * perEpoch.central() + extraEpochs;
		double central = prefix + tail + evolution;
		double low = prefixes.low() * setup + tail + scaledEpochs * perEpoch.low() + extraSetup + extraEpochs;
		double high = prefixes.high() * setup + tail + scaledEpochs * perEpoch.high() + extraSetup + extraEpochs;
		if (climate) {
			boolean extrapolated = workers < 4 || epochs != 30 || work.frameColumns() < 54_573_505
				|| frameScale > 1 || quality != FluvialQuality.BALANCED || work.coarseLandPoints().isEmpty()
				|| work.lattice().spacing() > 12 || work.lattice().spacing() < 8;
			double uncertainty = extrapolated ? (central - tail) * TRANSFER_MARGIN
				: scaledEpochs * perEpoch.central() * 0.093 * Math.min(1.0, 16.0 / workers - 1);
			low = Math.max(tail, low - uncertainty);
			if (basis == SurfaceBasis.SUPPLIED_EVALUATIONS) {
				high += uncertainty;
			} else {
				// R14's small frame used 37.46 s for setup and 2.03 s for E2, about 27 s
				// and 1.1 s above area scaling. Preserve those fixed costs on tiny islands.
				// R15's observed miss also included publication, absent from the old margin.
				double cold = 27 * rate.setup + 1.1 * epochs * rate.epoch;
				// A slower machine also scales the slow-epoch allowance and cold setup.
				// Apply the same transfer factor to the whole high scenario, once.
				high = (high + cold) * (1 + TRANSFER_MARGIN);
				// Below the four-worker observation, the inverse-worker curve itself is extrapolated.
				if (workers < 4) high += uncertainty;
			}
		}
		var range = new WallSeconds(low, central, high);
		var estimate = new Estimate(work, epochs, runoff, basis, evaluations, range);
		// R15: the sampling/census portion of the normal setup lasted 120 s of 281 s.
		return new Schedule(estimate, prefixes.central() * setup * (120.0 / 281.0), prefix, evolution, tail);
	}

	// cfe92120, single-island BALANCED climate, 16 workers, 8 GiB. EstimateBase (14)
	// and Gate25 (42, 29), prepare entry to READY. Regress each interval separately
	// in seconds per million units. Census covers the frame, regular routing visits
	// lattice nodes, and the final survey follows land area. Only cold setup, the
	// first commit and publication have a fitted intercept.
	private static Schedule regular(Workload work, int epochs, RunoffProfile runoff, int workers, FluvialQuality quality) {
		double frame = work.frameColumns() / 1_000_000;
		double nodes = work.lattice().nodes() / 1_000_000.0;
		boolean known = work.coarseLandPoints().isPresent();
		double land = known ? boundedLandColumns(work) / 1_000_000 : frame * (1614.545 / 3571.131);
		double sampling = 19.34 + 0.03432 * frame;
		double conditioning = 1.616 * nodes;
		double first = 1.082 + 0.4124 * nodes;
		double subsequent = 0.182 * nodes;
		double transition = 0.141 * frame;
		double coldPublication = 10.565;
		double publication = coldPublication + 0.2345 * land;
		double reference = sampling + conditioning + first + (epochs - 1) * subsequent + transition + publication;

		// Solve S + P = CPU and S + P / 16 = wall for each pooled phase.
		// (CPU / wall - 1) / 15 is the parallel share of its 16-worker wall time.
		double extra = 16.0 / Math.clamp(workers, 1, 16) - 1;
		sampling *= 1 + 0.315 * extra;
		double setup = sampling + conditioning * (1 + 0.174 * extra);
		var rounds = new RegularTiming(first * (1 + 0.591 * extra), subsequent * (1 + 0.317 * extra),
			transition * (1 + 0.057 * extra), coldPublication / publication);
		double evolution = rounds.committed(epochs) + rounds.transition();
		publication *= 1 + 0.190 * extra;
		double central = setup + evolution + publication;
		// Round the largest measured phase residual up to 10%. Outside the
		// calibrated profile allow an additional transfer margin. Worker effects
		// are projections, so include the span back to the measured concurrency.
		boolean calibrated = known && epochs == 30 && quality == FluvialQuality.BALANCED
			&& runoff == RunoffProfile.CLIMATE_REDISTRIBUTED_V1 && frame >= 153 && frame <= 2036;
		double spread = reference * (calibrated ? 0.10 : 0.25) + Math.abs(central - reference);
		var range = new WallSeconds(Math.max(0, central - spread), central, central + spread);
		// A supplied native proof count is not work performed by RegularDrainage.
		var basis = known ? SurfaceBasis.COARSE_LAND_AREA : SurfaceBasis.REFERENCE_LAND_FRACTION;
		return new Schedule(new Estimate(work, epochs, runoff, basis, 0, range),
			sampling, setup, evolution, publication, rounds, central);
	}

	// Ordinary frames store up to 3 GiB of 256 x 256 float pages. A coastline page takes
	// a whole slot even when it contains only one surveyed land corner. The cache fills
	// in z,x order. Estimate each uncovered page's land area by its four corner samples.
	private static double ordinaryExposedColumns(Workload work, long[] mask) {
		int side = 256;
		var grid = work.lattice();
		// Only dimensions affect band capacity. A partial band cannot prefill even one page.
		var bounds = new Bounds(0, 0, grid.maxX() - grid.originX() + 1, grid.maxZ() - grid.originZ() + 1);
		if (NativeAdaptiveTerrain.bandRows(bounds) != side) return boundedLandColumns(work);
		long pageColumns = (long) side * side;
		long slots = TerrainScratch.ISLAND_BYTES / (pageColumns * Float.BYTES);
		if (mask == null || work.landSpacingBlocks() != side) {
			return Math.max(0, boundedLandColumns(work) - slots * pageColumns);
		}
		int x0 = Math.floorDiv(grid.originX(), side), z0 = Math.floorDiv(grid.originZ(), side);
		int width = Math.floorDiv(grid.maxX(), side) - x0 + 1;
		int depth = Math.floorDiv(grid.maxZ(), side) - z0 + 1;
		if ((long) width * depth <= slots || 4L * mask.length <= slots) return 0;
		// One byte per page, only on the side of the frame limit with a bounded page grid.
		byte[] corners = new byte[Math.multiplyExact(width, depth)];
		for (long point : mask) {
			int col = HydrologyDomainDescriptor.unpackX(point) - x0;
			int row = HydrologyDomainDescriptor.unpackZ(point) - z0;
			for (int z = Math.max(0, row - 1); z <= row && z < depth; z++) {
				for (int x = Math.max(0, col - 1); x <= col && x < width; x++) corners[z * width + x]++;
			}
		}
		long outside = 0;
		for (byte count : corners) {
			if (count > 0 && --slots < 0) outside += count;
		}
		return outside * (pageColumns / 4);
	}
}
