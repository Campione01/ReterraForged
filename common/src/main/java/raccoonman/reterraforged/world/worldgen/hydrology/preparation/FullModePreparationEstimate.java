package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

/**
 * Cold, single-island wall time for STANDARD preparation through publication, conditional on success.
 * Regular routing uses separate costs for the committed epochs and the work before NETWORK.
 * Native routing retains the 8419df95 BALANCED seed-42 climate calibration at 16 workers and 8 GiB.
 * Native LEGACY committed 20 in R4. Both engines estimate publication from NETWORK through READY.
 * Regular worker transfers follow seed 42 measured at 16, 8 and 4 workers.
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
	 * The regular scenarios cover the model residual, a busy machine and worker extrapolation.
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

		/** Where a countdown starts before any work is observed: the native transfer margin covers native
		 * speed not yet observed. Regular forecasts start at the central time, as their running schedule does;
		 * their high scenario is a busy machine, not a per-stage cost. */
		public double unmeasuredSeconds() {
			return EvolutionEngine.regularSelected() ? central : central + Math.min(upperError(), central * TRANSFER_MARGIN);
		}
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

		// The initial callbacks precede a resolved island. Charge their actual elapsed
		// time against the front of setup without reporting any completed samples.
		double planningAllowance() { return sampling * (regular == null ? 0.10 : RegularTiming.PLANNING_SHARE); }

		// b778b9ec, 16 workers: VERIFYING took 3880/4703 ms and MANIFEST through
		// READY took 9/18 ms. Split the existing regular I/O allowance, once per
		// dispatch. Native has only a combined verification/publication prior.
		double manifest() {
			return regular == null ? 0 : publication * (1 - regular.verifyShare()) * (27.0 / (3880 + 4703 + 27));
		}

		/** Cumulative central seconds at an actual solver or service callback.
		 * Stored form uses the weighted publication milestones. The census, epoch
		 * commits, final routing and output already belong to the cold estimate. */
		double work(Stage stage, double fraction) {
			double network = regular == null ? 0.002 : 0.01;
			double write = regular == null ? 0.97 : regular.writeShare();
			double verify = regular == null ? 0.99 : regular.verifyShare();
			return switch (stage) {
				case ANCHOR, DOMAIN, LATTICE -> 0;
				case SAMPLING -> sampling * (regular == null ? 0.1 * fraction
					: RegularTiming.PLANNING_SHARE + (regular.censusStart() - RegularTiming.PLANNING_SHARE) * fraction);
				case CENSUS -> sampling * (regular == null ? 0.1 + 0.89 * fraction : regular.censusStart()
					+ (regular.firstBand() - regular.censusStart()) * Math.min(1, 100 * fraction) + (0.99 - regular.firstBand()) * fraction);
				case EXCLUSION -> sampling * (0.99 + 0.01 * fraction);
				case CONDITIONING -> sampling + (setup - sampling) * fraction;
				case EVOLUTION -> {
					if (fraction == 1) yield setup + evolution;
					double part = Math.min(1, fraction / PreparationProgressTracker.islandErosionFraction());
					yield setup + (regular == null ? evolution * (0.99 * part) : regular.committed(part * estimate.epochs()));
				}
				case NETWORK -> setup + evolution + publication * network * fraction;
				case STORED_FORM -> setup + evolution + publication * (network + (write - network) * fraction);
				case SERIALIZING -> setup + evolution + publication * (write + (verify - write) * fraction);
				case VERIFYING -> total() - manifest() - (publication * (1 - verify) - manifest()) * (1 - fraction);
				case MANIFEST -> total() - manifest();
				case READY -> total();
				case RECALCULATING -> throw new IllegalArgumentException("A retry starts at exclusion");
			};
		}

		Schedule forRuntime(int workers) {
			if (regular == null || workers >= 16) return this;
			// A runtime solve of RUNTIME_REFERENCE on one worker took RUNTIME_REFERENCE_SECONDS,
			// less than the cold editor phases extrapolated to one worker. Remove the excess
			// transfer in proportion to that same worker term, fading to the calibrated range.
			double frame = estimate.workload().frameColumns() / 1_000_000;
			double reference = RUNTIME_REFERENCE.frameColumns() / 1_000_000;
			double weight = Math.clamp((REGULAR_FRAMES_MCOLUMNS[0] - frame) / (REGULAR_FRAMES_MCOLUMNS[0] - reference), 0.0, 1.0);
			double extra = 16.0 / workers - 1;
			double transfer = (RuntimeReference.ONE_WORKER_SECONDS / RUNTIME_REFERENCE_SECONDS - 1) / 15;
			double prior = total() / (1 + weight * transfer * extra);
			return new Schedule(estimate, sampling, setup, evolution, publication, regular, prior);
		}
	}

	/** The last commit leaves a separate routing, join-reference and packing interval.
	 * Its duration does not scale with the number or observed pace of the epochs.
	 * The fixed shares are the cold intercepts' part of sampling and of the stored form at 16 workers;
	 * writeShare is the part of publication before writing, and workerExtra is 16 / workers - 1. */
	record RegularTiming(double first, double subsequent, double transition, double fixedSamplingShare,
			double fixedPublicationShare, double writeShare, double workerExtra) {
		// fc41114b/8abbc2e4 quiet runs (14, 42, 29): shares of the sampling interval at SAMPLING,
		// at CENSUS and after the first census band, each a land part plus a fixed part.
		static final double PLANNING_SHARE = 0.11;
		// Writing's part of writing plus verification, 0.716 to 0.736 in all five runs.
		static final double OUTPUT_WRITE_SHARE = 0.72;

		double committed(double epochs) {
			return Math.min(1, epochs) * first + Math.max(0, epochs - 1) * subsequent;
		}

		double censusStart() { return 0.185 + fixedSamplingShare * (0.487 - 0.185); }
		double firstBand() { return 0.205 + fixedSamplingShare * (0.791 - 0.205); }
		double verifyShare() { return writeShare + (1 - writeShare) * OUTPUT_WRITE_SHARE; }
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

	// Single-island BALANCED climate, 30 epochs, 8 GiB, quiet CPUs 0-15, prepare entry to READY:
	// fc41114b EstShip (seed 14) and 8abbc2e4 QuietEs (42, 29) at 16 workers; seed 42 again at
	// 8 and 4 workers (11 and 6 visible CPUs). Each interval is a least-squares line in millions
	// of units with a cold intercept: census follows the frame, routing the lattice nodes, the
	// final survey the land area. Phase shares grow with 16 / workers - 1, fitted to seed 42.
	private static Schedule regular(Workload work, int epochs, RunoffProfile runoff, int workers, FluvialQuality quality) {
		double frame = work.frameColumns() / 1_000_000;
		double nodes = work.lattice().nodes() / 1_000_000.0;
		boolean known = work.coarseLandPoints().isPresent();
		double land = known ? boundedLandColumns(work) / 1_000_000 : frame * REGULAR_LAND_FRACTION;
		double extra = 16.0 / Math.clamp(workers, 1, 16) - 1;
		var sampling = new Phase(7.2013, 0.011138 * frame, 0.371, extra);
		var conditioning = new Phase(3.8443, 0.300456 * nodes, 0.070, extra);
		var first = new Phase(1.6057, 0.292727 * nodes, 0.116, extra);
		var subsequent = new Phase(0.0825, 0.074364 * nodes, 0.363, extra);
		var transition = new Phase(1.2582, 0.016050 * frame, 0.321, extra);
		// NETWORK through the complete stored form, then writing and verification, which do not use the workers.
		var stored = new Phase(3.3977, 0.022971 * land, 0.335, extra);
		var output = new Phase(0.7228, 0.006071 * land, 0, extra);
		double publication = stored.seconds() + output.seconds();
		double later = Math.max(0, epochs - 1);
		double setup = sampling.seconds() + conditioning.seconds();
		var rounds = new RegularTiming(first.seconds(), subsequent.seconds(), transition.seconds(),
			sampling.fixedShare(), stored.fixedShare(), stored.seconds() / publication, extra);
		double evolution = rounds.committed(epochs) + rounds.transition();
		double central = setup + evolution + publication;
		double reference = sampling.measured() + conditioning.measured() + first.measured() + later * subsequent.measured()
			+ transition.measured() + stored.measured() + output.measured();
		// No island starts faster than the cold intercepts at this worker count.
		double cold = sampling.cold() + conditioning.cold() + first.cold() + later * subsequent.cold()
			+ transition.cold() + stored.cold() + output.cold();
		// The largest residual of the three totals was 4%; round it up to 10%, or 25% outside the
		// calibrated profile. A busy machine added up to 42% (QuietDs against QuietEs, same night).
		// Below four workers the worker term itself is extrapolated: widen by the span beyond
		// the four-worker forecast. The central time is linear in the worker term.
		boolean calibrated = known && epochs == 30 && quality == FluvialQuality.BALANCED
			&& runoff == RunoffProfile.CLIMATE_REDISTRIBUTED_V1 && frame >= REGULAR_FRAMES_MCOLUMNS[0]
			&& frame <= REGULAR_FRAMES_MCOLUMNS[1];
		double model = calibrated ? 0.10 : 0.25;
		double span = extra > 3 ? (central - reference) * (extra - 3) / extra : 0;
		var range = new WallSeconds(Math.min(central, Math.max(cold, (central - span) * (1 - model))), central,
			central * (1 + model + BUSY_MACHINE_MARGIN) + span);
		// A supplied native proof count is not work performed by RegularDrainage.
		var basis = known ? SurfaceBasis.COARSE_LAND_AREA : SurfaceBasis.REFERENCE_LAND_FRACTION;
		return new Schedule(new Estimate(work, epochs, runoff, basis, 0, range),
			sampling.seconds(), setup, evolution, publication, rounds, central);
	}

	/** One interval at 16 workers, a cold intercept plus a scaled part, slowed by fewer workers. */
	private record Phase(double measuredCold, double scaled, double share, double extra) {
		double measured() { return measuredCold + scaled; }
		double factor() { return 1 + share * extra; }
		double seconds() { return measured() * factor(); }
		double cold() { return measuredCold * factor(); }
		double fixedShare() { return measuredCold / measured(); }
	}

	// The calibrated frames (seeds 14 and 29), their pooled land fraction, and the busy-machine allowance.
	private static final double[] REGULAR_FRAMES_MCOLUMNS = {153.379009, 2035.572865};
	private static final double REGULAR_LAND_FRACTION = (1274 + 11_039 + 12_323) * 65_536 / (153.379009e6 + 1382.179585e6 + 2035.572865e6);
	private static final double BUSY_MACHINE_MARGIN = 0.45;

	// Runtime reference: 7,297 x 7,105 columns at spacing 8, coarse land from 17.2M raw land columns,
	// DETAILED, one worker, 48.76 s (measured before the 0.0.9 performance work, the only one-worker sample).
	private static final Workload RUNTIME_REFERENCE = new Workload(new PreparationLattice(0, 0, 8, 913, 889, true),
		OptionalLong.of(262), 256, OptionalLong.empty());
	private static final double RUNTIME_REFERENCE_SECONDS = 48.76;

	private static final class RuntimeReference {
		static final double ONE_WORKER_SECONDS = regular(RUNTIME_REFERENCE, 30, RunoffProfile.CLIMATE_REDISTRIBUTED_V1, 1,
			FluvialQuality.DETAILED).total();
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
