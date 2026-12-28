package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.function.IntUnaryOperator;
import java.util.function.LongPredicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandHeights;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.BoundaryMode;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;

final class LatticeSampler {
	private static final int BAND_ROWS = 8;
	private static final int SIDE = 16, SIZE = SIDE * SIDE;
	private static final int DRIVER_SPACING = ClimateRunoffControls.STEP;
	private static final int GROUND_BYTES_PER_NODE = Float.BYTES + Byte.BYTES + Long.BYTES;
	// A stored page spares the census the few lattice columns inside it. Once pages leave the pool's memory, each
	// one costs a file write under the pool's lock, and every worker waits for it. A pool of any size keeps at most this many.
	static final int KEPT_PAGES = 4_096;
	/**
	 * Tiles that one worker of a new JVM samples before all others start. When all meet this code at once, they fill the compiler's
	 * queue together and interpret the lane loops that wait at its end, which costs more than the sampling itself.
	 */
	static final int TILES_AHEAD = 24;
	/**
	 * After them a quarter of the workers goes on for this long. The compiler still has a full queue, and all workers together would take
	 * processors from it and sample many times as much in slow code meanwhile.
	 */
	private static final long FEW_WORKERS_NANOS = 1_500_000_000L;
	/** Whether this JVM has sampled a large lattice with its ownership paths. It decides the order of the tiles, never a value. */
	static volatile boolean warm;

	private LatticeSampler() {
	}

	record Sampled(float[] baseElevation, byte[] nodeKind, byte[] owned, float[] erodibility, float[] rain,
		long[] riverContinents, int landNodes, float seaLevel, int unitsPerNormalized, BoundaryMode boundaryMode) {
		Sampled(float[] baseElevation, byte[] nodeKind, byte[] owned, float[] erodibility, float[] rain,
			long[] riverContinents, int landNodes, float seaLevel, int unitsPerNormalized) {
			this(baseElevation, nodeKind, owned, erodibility, rain, riverContinents, landNodes, seaLevel, unitsPerNormalized, BoundaryMode.LEGACY_CUT);
		}
	}

	record SampledLattice(PreparationLattice lattice, Sampled sampled, int growthSteps, ClimateRunoffControls climate) {
		SampledLattice(PreparationLattice lattice, Sampled sampled, int growthSteps) {
			this(lattice, sampled, growthSteps, null);
		}
	}

	@FunctionalInterface
	interface ClimateProducer {
		ClimateRunoffControls build(Heightmap heightmap, PreparationLattice lattice, LatticeClimateSamples samples);
	}

	static final class SamplingMetrics {
		private final ClimateProducer climate;
		private final @Nullable RawHeightPages.Access pages;
		private long coverageNanos;

		SamplingMetrics() { this(null); }
		SamplingMetrics(ClimateProducer climate) { this(climate, null); }

		/** The caller owns the grant and the epoch across growth. Sampling only
		 * borrows pages; after return the owner may hand the same pool to census.
		 * A lattice over more than {@link #KEPT_PAGES} pages leaves the pool untouched. */
		SamplingMetrics(ClimateProducer climate, @Nullable RawHeightPages.Access pages) {
			this.climate = climate;
			this.pages = pages;
		}

		long coverageNanos() { return this.coverageNanos; }
	}

	@FunctionalInterface
	interface GrowthPreflight {
		/** Exact old/new primitive array payloads. The flood queue is not live at this point. */
		void check(PreparationLattice current, PreparationLattice next, long reclaimableGroundBytes, long addedResizeBytes)
			throws FluvialPreparationRefusedException;
	}

	static Sampled sample(GeneratorContext context, PreparationLattice lattice, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress,
		LongPredicate alreadyOwned) throws FluvialPreparationRefusedException {
		return sampleLattice(baseHeightmap(context), lattice, coarseLand, coarseSpacing, anchorX, anchorZ,
			scheduler, cancelled, progress, alreadyOwned, null, null, null).sampled();
	}

	static SampledLattice sampleGrowing(GeneratorContext context, PreparationLattice lattice, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress,
		LongPredicate alreadyOwned, int nodeBudget, GrowthPreflight preflight) throws FluvialPreparationRefusedException {
		return sampleGrowing(baseHeightmap(context), lattice, coarseLand, coarseSpacing, anchorX, anchorZ,
			scheduler, cancelled, progress, alreadyOwned, nodeBudget, preflight);
	}

	static SampledLattice sampleGrowing(GeneratorContext context, PreparationLattice lattice, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress,
		LongPredicate alreadyOwned, int nodeBudget, GrowthPreflight preflight, LiveSolveControl control)
		throws FluvialPreparationRefusedException {
		return sampleLattice(baseHeightmap(context), lattice, coarseLand, coarseSpacing, anchorX, anchorZ, scheduler, cancelled,
			progress, alreadyOwned, lattice.enclosed() ? new LatticeGrowth(lattice, coarseSpacing, nodeBudget) : null, preflight, null, control);
	}

	static SampledLattice sampleGrowing(Heightmap heightmap, PreparationLattice lattice, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress,
		LongPredicate alreadyOwned, int nodeBudget, GrowthPreflight preflight) throws FluvialPreparationRefusedException {
		return sampleGrowing(heightmap, lattice, coarseLand, coarseSpacing, anchorX, anchorZ, scheduler, cancelled,
			progress, alreadyOwned, nodeBudget, preflight, null);
	}

	static SampledLattice sampleGrowing(Heightmap heightmap, PreparationLattice lattice, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress,
		LongPredicate alreadyOwned, int nodeBudget, GrowthPreflight preflight, SamplingMetrics metrics) throws FluvialPreparationRefusedException {
		Objects.requireNonNull(preflight);
		LatticeGrowth growth = lattice.enclosed() ? new LatticeGrowth(lattice, coarseSpacing, nodeBudget) : null;
		return sampleLattice(heightmap, lattice, coarseLand, coarseSpacing, anchorX, anchorZ, scheduler, cancelled, progress,
			alreadyOwned, growth, preflight, null, null, metrics);
	}

	static SampledLattice sampleCanonicalGrowing(GeneratorContext context, PreparationLattice lattice, HydrologyDomainDescriptor descriptor,
		HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress, int nodeBudget, GrowthPreflight preflight)
		throws FluvialPreparationRefusedException {
		return sampleCanonicalGrowing(context, lattice, descriptor, scheduler, cancelled, progress, nodeBudget, preflight, null, false);
	}

	static SampledLattice sampleCanonicalGrowing(GeneratorContext context, PreparationLattice lattice, HydrologyDomainDescriptor descriptor,
		HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress, int nodeBudget, GrowthPreflight preflight,
		LiveSolveControl control, boolean retryBudget) throws FluvialPreparationRefusedException {
		return sampleCanonical(baseHeightmap(context), lattice, descriptor, scheduler, cancelled, progress, nodeBudget, preflight, control, retryBudget);
	}

	static SampledLattice sampleCanonicalGrowing(GeneratorContext context, PreparationLattice lattice, HydrologyDomainDescriptor descriptor,
		HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress, int nodeBudget, GrowthPreflight preflight,
		LiveSolveControl control, boolean retryBudget, LandmassOwnership preparedGeometry, SamplingMetrics metrics)
		throws FluvialPreparationRefusedException {
		return sampleCanonicalGrowing(baseHeightmap(context), lattice, descriptor, scheduler, cancelled, progress, nodeBudget, preflight,
			control, retryBudget, preparedGeometry, metrics);
	}

	static SampledLattice sampleCanonical(GeneratorContext context, PreparationLattice lattice, HydrologyDomainDescriptor descriptor,
		HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress) throws FluvialPreparationRefusedException {
		return sampleCanonical(context, lattice, descriptor, scheduler, cancelled, progress, null);
	}

	static SampledLattice sampleCanonical(GeneratorContext context, PreparationLattice lattice, HydrologyDomainDescriptor descriptor,
		HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress, LiveSolveControl control)
		throws FluvialPreparationRefusedException {
		int nodeBudget = Math.max(lattice.nodes(), context.preset.fluvialErosion().quality.nodeBudget());
		return sampleCanonical(baseHeightmap(context), lattice, descriptor, scheduler, cancelled, progress, nodeBudget,
			(current, next, reclaimable, added) -> {}, control, false);
	}

	static SampledLattice sampleCanonical(Heightmap heightmap, PreparationLattice lattice, HydrologyDomainDescriptor descriptor,
		HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress, int nodeBudget, GrowthPreflight preflight,
		LiveSolveControl control, boolean retryBudget)
		throws FluvialPreparationRefusedException {
		if (!lattice.enclosed()) throw new IllegalArgumentException("Canonical landmass preparation cannot use a cut lattice");
		var geometry = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(heightmap), cancelled, control);
		geometry.prepare();
		HydrologyBounds seeds = geometry.seedBounds();
		if (!covers(lattice, seeds)) {
			var candidate = PreparationLattice.coverageCandidate(seeds, nodeBudget, lattice.spacing());
			if (candidate.isEmpty()) {
				throw new LatticeGrowth.BudgetExceeded();
			}
			PreparationLattice previous = lattice;
			lattice = candidate.get();
			preflight.check(previous, lattice, 0, (long) lattice.nodes() * GROUND_BYTES_PER_NODE);
		}
		return sampleCanonicalGrowing(heightmap, lattice, descriptor, scheduler, cancelled, progress, nodeBudget, preflight,
			control, retryBudget, geometry, null);
	}

	static SampledLattice sampleCanonicalGrowing(Heightmap heightmap, PreparationLattice lattice, HydrologyDomainDescriptor descriptor,
		HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress, int nodeBudget, GrowthPreflight preflight,
		LiveSolveControl control, boolean retryBudget, LandmassOwnership preparedGeometry, SamplingMetrics metrics)
		throws FluvialPreparationRefusedException {
		if (!lattice.enclosed()) throw new IllegalArgumentException("Canonical landmass preparation cannot use a cut lattice");
		Objects.requireNonNull(preparedGeometry);
		if (!covers(lattice, preparedGeometry.seedBounds())) throw new IllegalArgumentException("Canonical lattice must contain every owned seed");
		return sampleLattice(heightmap, lattice, descriptor.coarseLandMask(), descriptor.coarseSpacing(), descriptor.canonicalAnchorX(),
			descriptor.canonicalAnchorZ(), scheduler, cancelled, progress, ignored -> false,
			LatticeGrowth.canonical(lattice, nodeBudget, retryBudget), Objects.requireNonNull(preflight), preparedGeometry, control, metrics);
	}

	private static boolean covers(PreparationLattice grid, HydrologyBounds bounds) {
		return grid.originX() <= bounds.minX() && grid.originZ() <= bounds.minZ() && grid.maxX() >= bounds.maxX() && grid.maxZ() >= bounds.maxZ();
	}

	private static Heightmap baseHeightmap(GeneratorContext context) {
		if (context.fluvialOverlay() != null) throw new IllegalArgumentException("Preparation requires a generator context with no fluvial overlay");
		return context.generator.getHeightmap();
	}

	private static SampledLattice sampleLattice(Heightmap heightmap, PreparationLattice original, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress,
		LongPredicate alreadyOwned, LatticeGrowth growth, GrowthPreflight preflight, LandmassOwnership geometry) throws FluvialPreparationRefusedException {
		return sampleLattice(heightmap, original, coarseLand, coarseSpacing, anchorX, anchorZ, scheduler, cancelled, progress,
			alreadyOwned, growth, preflight, geometry, null);
	}

	private static SampledLattice sampleLattice(Heightmap heightmap, PreparationLattice original, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress,
		LongPredicate alreadyOwned, LatticeGrowth growth, GrowthPreflight preflight, LandmassOwnership geometry, LiveSolveControl control)
		throws FluvialPreparationRefusedException {
		return sampleLattice(heightmap, original, coarseLand, coarseSpacing, anchorX, anchorZ, scheduler, cancelled, progress,
			alreadyOwned, growth, preflight, geometry, control, null);
	}

	private static SampledLattice sampleLattice(Heightmap heightmap, PreparationLattice original, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, HydrologyScheduler scheduler, BooleanSupplier cancelled, DoubleConsumer progress,
		LongPredicate alreadyOwned, LatticeGrowth growth, GrowthPreflight preflight, LandmassOwnership geometry, LiveSolveControl control,
		SamplingMetrics metrics)
		throws FluvialPreparationRefusedException {
		try (var parallel = control == null ? null : new SharedRowBatches(scheduler.workers(), control)) {
			Bands bands = parallel == null ? (rows, task) -> scheduler.forBands(rows, BAND_ROWS, cancelled, task::run) : parallel::forRows;
			return sampleWithBands(heightmap, original, coarseLand, coarseSpacing, anchorX, anchorZ, bands, cancelled, progress,
				alreadyOwned, growth, preflight, geometry, metrics);
		}
	}

	@FunctionalInterface
	private interface Bands { void forRows(int rows, RowParallel.RowTask task); }

	private static SampledLattice sampleWithBands(Heightmap heightmap, PreparationLattice original, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, Bands bands, BooleanSupplier cancelled, DoubleConsumer progress,
		LongPredicate alreadyOwned, LatticeGrowth growth, GrowthPreflight preflight, LandmassOwnership geometry, SamplingMetrics metrics)
		throws FluvialPreparationRefusedException {
		Objects.requireNonNull(alreadyOwned);
		checkCancelled(cancelled);
		FluvialDriverSampler.requireFrozenTerrainTable();
		int units = heightmap.levels().worldHeight;
		var pages = metrics == null ? null : metrics.pages;
		if (pages != null) {
			pages.requireRaw();
			if (pages.source.revision().identity().terrain().scaleBits() != Double.doubleToRawLongBits(units)) {
				throw new IllegalArgumentException("Different height scale");
			}
		}
		float seaLevel = (float) FluvialRepository.Identity.seaLevelBlocks(heightmap.levels());
		var originalDrivers = DriverGrid.of(original);
		SamplingProgress reports = new SamplingProgress(progress, (long) original.nodes() + originalDrivers.nodes());
		progress.accept(0.0);

		long coverageStart = metrics == null ? 0L : System.nanoTime();
		Ground ground;
		try {
			ground = sampleGround(heightmap, original, coarseLand, coarseSpacing, anchorX, anchorZ, bands,
				cancelled, reports, alreadyOwned, seaLevel, growth, preflight, geometry, pages);
		} finally {
			if (metrics != null) metrics.coverageNanos += System.nanoTime() - coverageStart;
		}
		PreparationLattice lattice = ground.lattice();
		var drivers = ground.growthSteps() == 0 ? originalDrivers : DriverGrid.of(lattice);
		int driverWidth = drivers.width();
		int driverHeight = drivers.height();
		float[] coarseErodibility = new float[drivers.nodes()];
		float[] coarseRain = new float[drivers.nodes()];
		var staged = metrics == null || metrics.climate == null ? null : LatticeClimateSamples.forLattice(lattice, driverWidth, driverHeight);
		sampleDrivers(heightmap, drivers, bands, cancelled, reports, coarseErodibility, coarseRain, staged);

		var climate = staged == null ? null : metrics.climate.build(heightmap, lattice, staged);
		int[] nearestX = new int[lattice.width()];
		for (int i = 0; i < nearestX.length; i++) nearestX[i] = driverIndex(lattice.blockX(i), drivers.originX(), driverWidth);
		float[] erodibility = staged == null ? new float[lattice.nodes()] : staged.erodibility;
		float[] rain = new float[lattice.nodes()];
		bands.forRows(lattice.height(), (from, to) -> {
			for (int j = from; j < to; j++) {
				checkCancelled(cancelled);
				int driverRow = driverIndex(lattice.blockZ(j), drivers.originZ(), driverHeight) * driverWidth;
				int row = j * lattice.width();
				for (int i = 0; i < lattice.width(); i++) {
					int driver = driverRow + nearestX[i];
					erodibility[row + i] = coarseErodibility[driver];
					rain[row + i] = coarseRain[driver];
				}
			}
		});
		checkCancelled(cancelled);
		progress.accept(1.0);
		var kinds = ground.kinds();
		var sampled = new Sampled(ground.elevation(), kinds.nodeKind(), kinds.owned(), erodibility, rain,
			kinds.riverContinents(), kinds.landNodes(), seaLevel, units, geometry == null ? BoundaryMode.LEGACY_CUT : BoundaryMode.OWNED_DIVIDE);
		return new SampledLattice(lattice, sampled, ground.growthSteps(), climate);
	}

	private static void sampleDrivers(Heightmap map, DriverGrid drivers, Bands bands, BooleanSupplier cancelled,
		SamplingProgress reports, float[] erodibility, float[] rain, LatticeClimateSamples staged) {
		var available = new ConcurrentLinkedQueue<FluvialDriverSampler.Batch>();
		int across = Math.ceilDiv(drivers.width(), SIDE);
		bands.forRows(across * Math.ceilDiv(drivers.height(), SIDE), (from, to) -> {
			var batch = available.poll();
			if (batch == null) batch = new FluvialDriverSampler.Batch(map);
			int count = 0;
			try {
				for (int tile = from; tile < to; tile++) {
					checkCancelled(cancelled);
					int left = tile % across * SIDE, top = tile / across * SIDE;
					int width = Math.min(SIDE, drivers.width() - left), height = Math.min(SIDE, drivers.height() - top);
					int x = (int) (drivers.originX() + (long) left * DRIVER_SPACING);
					int z = (int) (drivers.originZ() + (long) top * DRIVER_SPACING);
					batch.grid(x, z, DRIVER_SPACING, width, height, top * drivers.width() + left, drivers.width(),
						erodibility, rain, staged);
					count += width * height;
				}
			} finally {
				batch.reset();
				available.offer(batch);
			}
			reports.sampled(count);
		});
	}

	private static Ground sampleGround(Heightmap heightmap, PreparationLattice lattice, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, Bands bands, BooleanSupplier cancelled, SamplingProgress reports,
		LongPredicate alreadyOwned, float seaLevel, LatticeGrowth growth, GrowthPreflight preflight, LandmassOwnership geometry,
		@Nullable RawHeightPages.Access pages)
		throws FluvialPreparationRefusedException {
		GroundBuffers ground = new GroundBuffers(lattice);
		sampleStrip(heightmap, ground, null, bands, cancelled, reports, geometry, pages);
		if (growth == null) {
			return new Ground(lattice, ground.elevation(), NodeKindBuilder.build(lattice, ground.elevation(), ground.candidates(),
				ground.riverMaps(), coarseLand, coarseSpacing, anchorX, anchorZ, seaLevel, cancelled, alreadyOwned), 0);
		}

		var contact = new NodeKindBuilder.BorderContact();
		int clearance = NodeKindBuilder.clearanceNodes(lattice.spacing());
		int landNodes = geometry == null ? -1 : NodeKindBuilder.connectClear(lattice, ground.candidates(), clearance, cancelled, contact);
		if (landNodes < 0) {
			landNodes = NodeKindBuilder.initialFlood(lattice, ground.candidates(), coarseLand, coarseSpacing, anchorX, anchorZ, cancelled, contact);
			if (geometry != null) landNodes += NodeKindBuilder.completePartition(lattice, ground.candidates(), cancelled, contact);
		}
		if (geometry != null) checkCanonicalExtent(contact, lattice, geometry.seedBounds());
		contact.requireClearance(lattice, clearance);
		int growthSteps = 0;
		while (contact.hit()) {
			checkCancelled(cancelled);
			PreparationLattice current = ground.lattice();
			PreparationLattice next = growth.next(contact);
			preflight.check(current, next, (long) current.nodes() * GROUND_BYTES_PER_NODE, (long) next.nodes() * GROUND_BYTES_PER_NODE);
			checkCancelled(cancelled);
			Footprint old = Footprint.of(current, next);
			reports.replan((long) next.nodes() - current.nodes() + DriverGrid.of(next).nodes());
			ground = ground.resize(next, old, cancelled);
			sampleStrip(heightmap, ground, old, bands, cancelled, reports, geometry, pages);
			contact.shift(old.x(), old.z());
			landNodes += NodeKindBuilder.continueFlood(next, ground.candidates(), old.x(), old.z(), old.width(), old.height(), cancelled, contact);
			if (geometry != null) {
				landNodes += NodeKindBuilder.completePartition(next, ground.candidates(), cancelled, contact, old.x(), old.z(), old.width(), old.height());
				checkCanonicalExtent(contact, next, geometry.seedBounds());
			}
			contact.requireClearance(next, clearance);
			growthSteps++;
		}
		var kinds = NodeKindBuilder.classify(ground.lattice(), ground.elevation(), ground.candidates(), ground.riverMaps(),
			seaLevel, cancelled, alreadyOwned, landNodes, geometry);
		return new Ground(ground.lattice(), ground.elevation(), kinds, growthSteps);
	}

	private static void checkCanonicalExtent(NodeKindBuilder.BorderContact contact, PreparationLattice lattice, HydrologyBounds seeds) {
		contact.requireCanonicalExtent(lattice, seeds, CanonicalLandmassResolver.Limits.PRODUCTION);
	}

	private static void clipLand(GroundBuffers ground, Footprint old, LandmassOwnership geometry, BooleanSupplier cancelled) {
		PreparationLattice lattice = ground.lattice();
		byte[] candidates = ground.candidates();
		for (int j = 0; j < lattice.height(); j++) {
			checkCancelled(cancelled);
			boolean partial = old != null && old.containsRow(j);
			if (partial && old.width() == lattice.width()) continue;
			int z = lattice.blockZ(j);
			for (int i = 0; i < lattice.width(); i++) {
				if (partial && i == old.x()) {
					i += old.width() - 1;
					continue;
				}
				int n = j * lattice.width() + i;
				if (candidates[n] != 0) candidates[n] = AlignedOwnershipSampler.commit(geometry, lattice.blockX(i), z, candidates[n]);
			}
		}
	}

	private static void sampleStrip(Heightmap map, GroundBuffers ground, Footprint old, Bands bands,
		BooleanSupplier cancelled, SamplingProgress reports, LandmassOwnership geometry, @Nullable RawHeightPages.Access pages) {
		var grid = ground.lattice();
		var kept = keepsHeights(grid, pages) ? pages : null;
		int across = Math.ceilDiv(grid.width(), SIDE), down = Math.ceilDiv(grid.height(), SIDE);
		boolean paths = geometry != null && geometry.uses(map) && !AlignedOwnershipSampler.alignedGrid(grid);
		boolean large = paths && down >= TILES_AHEAD && across * down >= 20 * TILES_AHEAD;
		var available = new ConcurrentLinkedQueue<GroundSlot>();
		var invalid = new AtomicInteger(Integer.MAX_VALUE);
		int tiles = across * down;
		// Changed only by this thread, and never while workers sample.
		var taken = new BitSet(tiles);
		TileRange sampling = (from, to, order) -> {
			GroundSlot slot = available.poll();
			if (slot == null) slot = new GroundSlot(map, geometry, cancelled);
			int count = 0;
			try {
				for (int place = from; place < to; place++) {
					int tile = order.applyAsInt(place);
					if (taken.get(tile)) continue;
					checkCancelled(cancelled);
					int left = tile % across * SIDE, top = tile / across * SIDE;
					count += slot.sample(ground, old, left, top, kept, invalid);
				}
			} finally {
				slot.terrain.reset();
				available.offer(slot);
			}
			if (count != 0) reports.sampled(count);
		};
		if (large && !warm) {
			// One dispatch per tile, as the first ones take tens of milliseconds and a pause waits for them.
			for (int tile : tilesAhead(across, down)) {
				bands.forRows(1, (from, to) -> sampling.sample(from, to, place -> tile));
				taken.set(tile);
			}
			sampleWithFew(bands, sampling, tiles, taken);
		}
		bands.forRows(tiles, (from, to) -> sampling.sample(from, to, place -> place));
		if (large) warm = true;
		int first = invalid.get();
		if (first != Integer.MAX_VALUE) {
			throw new IllegalStateException("Non-finite terrain elevation at " + grid.blockX(first % grid.width()) + ", "
				+ grid.blockZ(first / grid.width()));
		}
		if (geometry != null && !(geometry.uses(map) && AlignedOwnershipSampler.alignedGrid(grid))) {
			clipLand(ground, old, geometry, cancelled);
		}
	}

	/** Samples the tiles at some places of an order, but for those already taken. */
	@FunctionalInterface
	private interface TileRange { void sample(int from, int to, IntUnaryOperator order); }

	/** Rounds that hold work for a quarter of the workers, each over the whole island, so that land and sea are compiled together. */
	private static void sampleWithFew(Bands bands, TileRange sampling, int tiles, BitSet taken) {
		int round = BAND_ROWS * Math.ceilDiv(HydrologyWorkers.capacity(), 4);
		// Without a common divisor each place has a tile of its own.
		int stride = (int) (0.6180339887498949 * tiles);
		while (greatestCommonDivisor(stride, tiles) != 1) stride++;
		long step = stride, start = System.nanoTime();
		for (int first = 0; first + round <= tiles && System.nanoTime() - start < FEW_WORKERS_NANOS; first += round) {
			int begin = first;
			IntUnaryOperator order = place -> (int) ((begin + place) * step % tiles);
			bands.forRows(round, (from, to) -> sampling.sample(from, to, order));
			for (int place = 0; place < round; place++) taken.set(order.applyAsInt(place));
		}
	}

	private static int greatestCommonDivisor(int a, int b) { return b == 0 ? a : greatestCommonDivisor(b, a % b); }

	/** Ascending, one in each of as many row bands, at columns spread over the whole width. */
	private static int[] tilesAhead(int across, int down) {
		int[] tiles = new int[TILES_AHEAD];
		for (int i = 0; i < tiles.length; i++) {
			tiles[i] = (2 * i + 1) * down / (2 * tiles.length) * across + (int) (i * 0.6180339887498949 % 1.0 * across);
		}
		return tiles;
	}

	/** Whether the lattice's heights go into the page pool: when every page they touch fits into its memory at once, up to
	 * KEPT_PAGES. Never without a pool. */
	static boolean keepsHeights(PreparationLattice grid, @Nullable RawHeightPages.Access pages) {
		if (pages == null) return false;
		int edge = RawHeightKey.EDGE;
		long across = Math.floorDiv(grid.maxX(), edge) - (long) Math.floorDiv(grid.originX(), edge) + 1;
		long down = Math.floorDiv(grid.maxZ(), edge) - (long) Math.floorDiv(grid.originZ(), edge) + 1;
		return across * down <= Math.min(KEPT_PAGES, pages.residentPages());
	}

	/** Scratch lives for one strip dispatch. A tile never includes the previous footprint on growth. */
	private static final class GroundSlot implements RawHeightPages.Evaluator {
		private final TerrainBatch terrain;
		private final AlignedOwnershipSampler ownership;
		private final LandHeights.Reader discovered;
		private final Cell[] cells = new Cell[SIZE];
		private final float[] xs = new float[SIZE], zs = new float[SIZE];
		private final int[] sites = new int[SIZE];
		private final long[] addresses = new long[SIZE];
		private final int units;
		private final float shallow, water;
		private int lane;

		GroundSlot(Heightmap map, LandmassOwnership geometry, BooleanSupplier cancelled) {
			this.terrain = map.terrainBatch(SIZE);
			this.ownership = geometry != null && geometry.uses(map)
				? new AlignedOwnershipSampler(map, geometry, this.terrain, cancelled) : null;
			var heights = this.ownership == null ? null : geometry.landBits().heights();
			this.discovered = heights == null ? null : heights.reader();
			this.units = map.levels().worldHeight;
			this.water = map.levels().water;
			this.shallow = map.controlPoints().shallowOcean;
			Arrays.setAll(this.cells, i -> map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample());
		}

		@Override public float evaluate(int x, int z) {
			return this.cells[this.lane].height;
		}

		int sample(GroundBuffers ground, Footprint old, int left, int top, RawHeightPages.Access pages, AtomicInteger invalid) {
			var grid = ground.lattice();
			int n = 0, missing = 0;
			var known = pages == null ? this.discovered : null;
			int right = left + Math.min(SIDE, grid.width() - left);
			int bottom = top + Math.min(SIDE, grid.height() - top);
			for (int j = top; j < bottom; j++) {
				boolean partial = old != null && old.containsRow(j);
				for (int i = left; i < right; i++) {
					if (partial && i >= old.x() && i < old.x() + old.width()) continue;
					int x = grid.blockX(i), z = grid.blockZ(j), site = j * grid.width() + i;
					this.sites[n++] = site;
					if (known != null) {
						float height = known.height(x, z);
						if (height != 0 && Float.isFinite(height * this.units)) {
							ground.elevation()[site] = height * this.units;
							ground.candidates()[site] = NodeKindBuilder.CANDIDATE;
							ground.riverMaps()[site] = known.riverMap();
							continue;
						}
						// The page pin list is idle. Keep the ownership strip in its original order.
						this.addresses[missing] = site;
					}
					this.cells[missing].reset();
					this.xs[missing] = x;
					this.zs[missing++] = z;
				}
			}
			if (n == 0) return 0;
			// Raw height pages alone cannot supply continent membership or the river map key.
			if (missing != 0) this.terrain.lattice(this.cells, this.xs, this.zs, missing);
			int pagesUsed = 0;
			if (pages != null) {
				for (int i = 0; i < n; i++) {
					int site = this.sites[i];
					long address = RawHeightKey.address(grid.blockX(site % grid.width()), grid.blockZ(site / grid.width()));
					if (pagesUsed == 0 || this.addresses[pagesUsed - 1] != address) this.addresses[pagesUsed++] = address;
				}
			}
			try (var held = pages == null ? null : pages.pin(Arrays.copyOf(this.addresses, pagesUsed))) {
				for (int i = 0; i < missing; i++) {
					int site = known == null ? this.sites[i] : (int) this.addresses[i];
					Cell cell = this.cells[i];
					if (!Float.isFinite(cell.height * this.units)) {
						invalid.accumulateAndGet(site, Math::min);
						continue;
					}
					float raw = cell.height;
					if (pages != null) {
						int x = grid.blockX(site % grid.width()), z = grid.blockZ(site / grid.width());
						this.lane = i;
						raw = held == null ? pages.raw(x, z, true, this) : held.raw(x, z, true, this);
						if (Float.floatToRawIntBits(raw) != Float.floatToRawIntBits(cell.height)) {
							throw new IllegalStateException("Raw height mismatch at " + x + ", " + z);
						}
					}
					ground.elevation()[site] = raw * this.units;
					if (cell.continentEdge > this.shallow && raw > this.water) {
						ground.candidates()[site] = NodeKindBuilder.CANDIDATE;
						ground.riverMaps()[site] = HydrologyDomainDescriptor.pack(cell.continentX, cell.continentZ);
					}
				}
			}
			if (this.ownership != null) this.ownership.resolve(grid, this.sites, n, ground.candidates());
			return n;
		}
	}

	private static int driverSize(int min, int max) {
		return (int) (((long) max - min) / DRIVER_SPACING + 1);
	}

	private static int driverIndex(int block, int first, int size) {
		long index = Math.floorDiv((long) block - first + DRIVER_SPACING / 2, DRIVER_SPACING);
		return (int) Math.clamp(index, 0, size - 1);
	}

	static void checkCancelled(BooleanSupplier cancelled) {
		if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
			throw new CancellationException("Fluvial sampling was cancelled");
		}
	}

	private record Ground(PreparationLattice lattice, float[] elevation, NodeKindBuilder.Result kinds, int growthSteps) {
	}

	private record Footprint(int x, int z, int width, int height) {
		static Footprint of(PreparationLattice current, PreparationLattice next) {
			return new Footprint((int) (((long) current.originX() - next.originX()) / next.spacing()),
				(int) (((long) current.originZ() - next.originZ()) / next.spacing()), current.width(), current.height());
		}

		boolean containsRow(int row) { return row >= this.z && row < this.z + this.height; }
	}

	private record GroundBuffers(PreparationLattice lattice, float[] elevation, byte[] candidates, long[] riverMaps) {
		GroundBuffers(PreparationLattice lattice) {
			this(lattice, new float[lattice.nodes()], new byte[lattice.nodes()], new long[lattice.nodes()]);
		}

		GroundBuffers resize(PreparationLattice next, Footprint old, BooleanSupplier cancelled) {
			var result = new GroundBuffers(next);
			for (int j = 0; j < old.height(); j++) {
				checkCancelled(cancelled);
				int from = j * old.width();
				int to = (j + old.z()) * next.width() + old.x();
				System.arraycopy(this.elevation, from, result.elevation, to, old.width());
				System.arraycopy(this.candidates, from, result.candidates, to, old.width());
				System.arraycopy(this.riverMaps, from, result.riverMaps, to, old.width());
			}
			return result;
		}
	}

	private record DriverGrid(int originX, int originZ, int width, int height) {
		static DriverGrid of(PreparationLattice lattice) {
			int x = lattice.originX(), z = lattice.originZ();
			return new DriverGrid(x, z, driverSize(x, lattice.maxX()), driverSize(z, lattice.maxZ()));
		}

		int nodes() { return Math.multiplyExact(this.width, this.height); }
	}

	private static final class SamplingProgress {
		private final DoubleConsumer consumer;
		private long total;
		private long completed;
		private double fraction;
		private double start;

		SamplingProgress(DoubleConsumer consumer, long total) {
			this.consumer = consumer;
			this.total = total;
		}

		synchronized void sampled(long nodes) {
			this.completed += nodes;
			this.fraction = Math.max(this.fraction, this.start + (0.95 - this.start) * this.completed / this.total);
			this.consumer.accept(this.fraction);
		}

		synchronized void replan(long remaining) {
			this.start = this.fraction;
			this.completed = 0;
			this.total = remaining;
		}
	}
}
