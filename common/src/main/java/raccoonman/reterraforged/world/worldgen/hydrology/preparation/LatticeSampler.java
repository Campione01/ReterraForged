package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.function.LongPredicate;

import raccoonman.reterraforged.concurrent.Resource;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.BoundaryMode;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;

final class LatticeSampler {
	private static final int BAND_ROWS = 8;
	private static final int DRIVER_SPACING = ClimateRunoffControls.STEP;
	private static final int GROUND_BYTES_PER_NODE = Float.BYTES + Byte.BYTES + Long.BYTES;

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
		private long coverageNanos;

		SamplingMetrics() { this(null); }
		SamplingMetrics(ClimateProducer climate) { this.climate = climate; }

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
		Objects.requireNonNull(preflight);
		LatticeGrowth growth = lattice.enclosed() ? new LatticeGrowth(lattice, coarseSpacing, nodeBudget) : null;
		return sampleLattice(heightmap, lattice, coarseLand, coarseSpacing, anchorX, anchorZ, scheduler, cancelled, progress,
			alreadyOwned, growth, preflight, null);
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
		float water = heightmap.levels().water;
		int units = heightmap.levels().worldHeight;
		float seaLevel = (float) FluvialRepository.Identity.seaLevelBlocks(heightmap.levels());
		var originalDrivers = DriverGrid.of(original);
		SamplingProgress reports = new SamplingProgress(progress, (long) original.nodes() + originalDrivers.nodes());
		progress.accept(0.0);

		long coverageStart = metrics == null ? 0L : System.nanoTime();
		Ground ground;
		try {
			ground = sampleGround(heightmap, original, coarseLand, coarseSpacing, anchorX, anchorZ, bands,
				cancelled, reports, alreadyOwned, water, units, seaLevel, growth, preflight, geometry);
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
		bands.forRows(driverHeight, (from, to) -> {
			var sample = new FluvialDriverSampler.Sample();
			try (var resource = Cell.getResource()) {
				Cell cell = resource.get();
				for (int j = from; j < to; j++) {
					checkCancelled(cancelled);
					int z = (int) (drivers.originZ() + (long) j * DRIVER_SPACING);
					for (int i = 0; i < driverWidth; i++) {
						int x = (int) (drivers.originX() + (long) i * DRIVER_SPACING);
						FluvialDriverSampler.sample(heightmap, cell, x, z, sample);
						int n = j * driverWidth + i;
						coarseErodibility[n] = Drivers.erodibility(sample.terrainClass());
						coarseRain[n] = Drivers.rain(sample.moisture(), Drivers.MOISTURE_LOW, Drivers.MOISTURE_HIGH);
						if (staged != null) staged.store(n, sample, cell.biome, units, heightmap.levels().waterY);
					}
				}
			}
			reports.sampled((long) (to - from) * driverWidth);
		});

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

	private static Ground sampleGround(Heightmap heightmap, PreparationLattice lattice, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, Bands bands, BooleanSupplier cancelled, SamplingProgress reports,
		LongPredicate alreadyOwned, float water, int units, float seaLevel, LatticeGrowth growth, GrowthPreflight preflight, LandmassOwnership geometry)
		throws FluvialPreparationRefusedException {
		GroundBuffers ground = new GroundBuffers(lattice);
		sampleStrip(heightmap, ground, null, bands, cancelled, reports, water, units, geometry);
		if (geometry != null) clipLand(ground, null, geometry, cancelled);
		if (growth == null) {
			return new Ground(lattice, ground.elevation(), NodeKindBuilder.build(lattice, ground.elevation(), ground.candidates(),
				ground.riverMaps(), coarseLand, coarseSpacing, anchorX, anchorZ, seaLevel, cancelled, alreadyOwned), 0);
		}

		var contact = new NodeKindBuilder.BorderContact();
		int landNodes = NodeKindBuilder.initialFlood(lattice, ground.candidates(), coarseLand, coarseSpacing, anchorX, anchorZ, cancelled, contact);
		if (geometry != null) {
			landNodes += NodeKindBuilder.completePartition(lattice, ground.candidates(), cancelled, contact);
			checkCanonicalExtent(contact, lattice, geometry.seedBounds());
		}
		int clearance = NodeKindBuilder.clearanceNodes(lattice.spacing());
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
			sampleStrip(heightmap, ground, old, bands, cancelled, reports, water, units, geometry);
			if (geometry != null) clipLand(ground, old, geometry, cancelled);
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
				if (candidates[n] == DIRECT_LAND) candidates[n] = NodeKindBuilder.CANDIDATE;
				else if (candidates[n] == NodeKindBuilder.CANDIDATE && !geometry.land(lattice.blockX(i), z)) candidates[n] = 0;
			}
		}
	}

	private static final byte DIRECT_LAND = 3;

	private static void sampleStrip(Heightmap heightmap, GroundBuffers ground, Footprint old, Bands bands,
		BooleanSupplier cancelled, SamplingProgress reports, float water, int units, LandmassOwnership geometry) {
		PreparationLattice lattice = ground.lattice();
		int width = lattice.width();
		float shallowOcean = heightmap.controlPoints().shallowOcean;
		boolean coastal = heightmap.coastalProfile() != null;
		bands.forRows(lattice.height(), (from, to) -> {
			try (var resource = coastal ? Resource.<Cell>empty() : Cell.getResource()) {
				Cell cell = coastal ? new Cell.GeometrySample() : resource.get();
				var witness = new raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler.Sample();
				long count = 0;
				for (int j = from; j < to; j++) {
					checkCancelled(cancelled);
					if (old != null && old.width() == width && old.containsRow(j)) continue;
					int z = lattice.blockZ(j);
					boolean horizontalStrips = old != null && old.containsRow(j);
					for (int i = 0; i < width; ) {
						if (horizontalStrips && i == old.x()) {
							i += old.width();
							continue;
						}
						int x = lattice.blockX(i);
						int n = j * width + i++;
						heightmap.applyLatticeTerrain(cell.reset(), x, z);
						float base = cell.height * units;
						if (!Float.isFinite(base)) throw new IllegalStateException("Non-finite terrain elevation at " + x + ", " + z);
						ground.elevation()[n] = base;
						if (cell.continentEdge > shallowOcean && cell.height > water) {
							byte direct = geometry == null ? 0 : geometry.directLand(x, z, witness);
							ground.candidates()[n] = direct > 0 ? DIRECT_LAND : direct < 0 ? 0 : NodeKindBuilder.CANDIDATE;
							ground.riverMaps()[n] = HydrologyDomainDescriptor.pack(cell.continentX, cell.continentZ);
						}
					}
					count += width - (horizontalStrips ? old.width() : 0);
				}
				if (count != 0) reports.sampled(count);
			}
		});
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
