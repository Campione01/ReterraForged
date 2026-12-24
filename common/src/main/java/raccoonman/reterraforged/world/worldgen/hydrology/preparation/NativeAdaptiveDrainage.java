package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.LongConsumer;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePasses.Proof;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeCensusMetrics.Phase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveArcStorage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveCoverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveEpochInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveSamplingRows;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveSurfaceBatch;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveWorkingSurface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Exact native coverage and bounded interface proofs for the solve-local adaptive hierarchy. */
final class NativeAdaptiveDrainage implements AdaptiveDrainage.Source, AdaptiveSamplingRows {
	static final int MAX_AXIS = 1 << 19;
	static final int LINEAR_PIN_LIMIT = Integer.MAX_VALUE - 8;
	private static final int MAX_EXPLICIT_PINS = 1 << 18, DRIVER_SPACING = 64;
	private static final long PROOF_CACHE_BYTES = 48L << 20;
	static final long DEFAULT_EPOCH_COLUMNS = 96_000_000L;

	/** The frame counts distinct columns; a working surface also pays for repeated exact evaluations. */
	record Limits(AdaptiveDrainage.Profile profile, int nodeLimit, long columnLimit, long epochColumnLimit, int initialNodeLimit,
		int linearPinLimit) {
		Limits(AdaptiveDrainage.Profile profile, int nodeLimit, long columnLimit) {
			this(profile, nodeLimit, columnLimit, DEFAULT_EPOCH_COLUMNS);
		}

		Limits(AdaptiveDrainage.Profile profile, int nodeLimit, long columnLimit, long epochColumnLimit) {
			this(profile, nodeLimit, columnLimit, epochColumnLimit, nodeLimit);
		}

		Limits(AdaptiveDrainage.Profile profile, int nodeLimit, long columnLimit, long epochColumnLimit, int initialNodeLimit) {
			this(profile, nodeLimit, columnLimit, epochColumnLimit, initialNodeLimit, LINEAR_PIN_LIMIT);
		}

		Limits {
			Objects.requireNonNull(profile);
			if (initialNodeLimit < 1 || initialNodeLimit > nodeLimit || columnLimit < 1 || epochColumnLimit < 1)
				throw new IllegalArgumentException("invalid native adaptive budget");
		}

		long chargeEpoch(long used, long columns) {
			if (columns > this.epochColumnLimit - used) {
				throw new Refusal(Reason.NODE_LIMIT, "native epoch exceeds " + this.epochColumnLimit + " exact column evaluations");
			}
			return used + columns;
		}
	}

	record Outlet(Terminal terminal, long id, float elevation) {
		Outlet {
			if (terminal == null || terminal == Terminal.NONE || id < 0 || !Float.isFinite(elevation)) {
				throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "invalid registered native outlet");
			}
		}
	}

	@FunctionalInterface
	interface Boundary {
		/** A registered terminal at this exact coordinate, or null. */
		Outlet at(int x, int z, NativeAdaptiveTerrain.Column column);
	}

	@FunctionalInterface
	interface EpochProjection {
		WorkingSurface bind(ErosionState state, Round6Contracts.Topology topology);
	}

	@FunctionalInterface
	interface WorkingSurface {
		Sample sample(int x, int z, float exactRawHeight, double runoff);

		/** Only this concrete epoch kernel is pure and preserves every original runoff weight. */
		default AdaptiveWorkingSurface nativeProjection() { return null; }

		/** The common finite, nondecreasing elevation function on locally unmodified owned columns. */
		default float baselineElevation(float exactRawHeight) { return exactRawHeight; }

		/** False certifies the baseline elevation function and unchanged runoff at every owned point in support. */
		default boolean changes(Bounds support) { return true; }

		default float terminalElevation(int x, int z, Terminal terminal, float raw) { return raw; }
	}

	/** Heap bytes for each of the two caches of support proofs. The regular engine routes on its grid and never asks for a proof. */
	static long proofBudget(long columns) { return EvolutionEngine.regularSelected() ? 0L : Math.min(PROOF_CACHE_BYTES, columns * 228L); }

	/** Provider workspace only. The native owner scope and sampled graph have their own admission. */
	static long estimatedBytes(PreparationLattice lattice, Limits limits) {
		return estimatedBytes(lattice, limits, true);
	}

	static long estimatedBytes(PreparationLattice lattice, Limits limits, boolean explicitBoundary) {
		Bounds frame = frame(lattice, limits);
		long columns = frame.area();
		long width = (long) frame.x1() - frame.x0(), depth = (long) frame.z1() - frame.z0();
		long legacyDrivers = Math.ceilDiv(width, DRIVER_SPACING) * Math.ceilDiv(depth, DRIVER_SPACING);
		long explicitPins = explicitBoundary ? Math.min(columns, MAX_EXPLICIT_PINS) : 0;
		long proofBytes = proofBudget(columns);
		long localArea = (long) limits.profile().coarse() * limits.profile().coarse();
		// The three resident flood arrays use 12 bytes/column. The existing fourth word/column
		// accommodates the <=24 KiB ordered replay packet even at the 128-wide profile.
		// The raw frame window, codec buffer and bounded frame index can persist into the adaptive graph.
		return NativeAdaptiveCoverage.estimatedBytes(frame) + (2L << 20) + NativeAdaptiveTerrain.NEIGHBOR_BYTES + NativeAdaptiveSea.estimatedBytes()
			+ 2L * proofBytes + 16L * localArea + 4L * legacyDrivers + 112L * explicitPins + (8L << 20);
	}

	static long samplingBytes(PreparationLattice lattice, Limits limits) {
		return NativeAdaptiveTerrain.censusWorkspace(frame(lattice, limits));
	}

	static long samplingBytes(PreparationLattice lattice, Limits limits, int workers) {
		return NativeAdaptiveTerrain.censusWorkspace(frame(lattice, limits), workers);
	}

	/** The hierarchy must visit every intersecting coarse support, even when it needs no refinement. */
	static long minimumGraphBytes(PreparationLattice lattice, Limits limits) {
		return AdaptiveDrainage.minimumSamplingBytes(frame(lattice, limits), limits.profile(), limits.initialNodeLimit());
	}

	static AdaptiveEpochInput create(HydrologyInput input, PreparationLattice lattice, NativeAdaptiveTerrain terrain,
		Limits limits, Boundary boundary, EpochProjection projection, AdaptiveEpochInput.CorridorCandidates corridors,
		AdaptiveEpochInput.ShoreFacts shore, long providerWorkspace, LongConsumer reserve) {
		return create(input, lattice, terrain, limits, boundary, projection, corridors, shore, providerWorkspace, reserve, null);
	}

	static AdaptiveEpochInput create(HydrologyInput input, PreparationLattice lattice, NativeAdaptiveTerrain terrain,
		Limits limits, Boundary boundary, EpochProjection projection, AdaptiveEpochInput.CorridorCandidates corridors,
		AdaptiveEpochInput.ShoreFacts shore, long providerWorkspace, LongConsumer reserve,
		NativeAdaptivePreparation.CensusInput incoming) {
		if (projection == null) throw new Refusal(Reason.MISSING_SURFACE, "exact native epoch projection is required");
		if (boundary == null) throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "native outlet authority is required");
		if (input.boundaryMode != HydrologyInput.BoundaryMode.OWNED_DIVIDE
			|| input.originX != lattice.originX() || input.originZ != lattice.originZ() || input.spacing != lattice.spacing()
			|| input.width != lattice.width() || input.height != lattice.height()) {
			throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "native adaptive input needs its enclosed canonical lattice");
		}
		Bounds bounds = frame(lattice, limits);
		var source = new NativeAdaptiveDrainage(input, terrain, bounds, lattice, limits, boundary, incoming);
		long residentProvider = providerWorkspace - source.coverage.unusedCapacityBytes();
		var graph = withProvider(reserve, residentProvider, limits.columnLimit() <= LINEAR_PIN_LIMIT);
		var domain = new AdaptiveDrainage.Domain(bounds, limits.profile(), source, limits.nodeLimit(), graph);
		return new AdaptiveEpochInput(terrain.domainKey(), domain, (state, topology) -> source.bind(projection.bind(state, topology)),
			corridors, input.network.areaChannel, shore);
	}

	static AdaptiveDrainage.AllocationAdmission withProvider(LongConsumer reserve, long provider, boolean stageCoarse) {
		if (reserve instanceof AdaptiveDrainage.StagedAdmission staged) {
			return new AdaptiveDrainage.StagedAdmission() {
				@Override public boolean stageCoarse() { return stageCoarse; }

				@Override public void admitStage(long total, long resident, long material, AdaptiveDrainage.Allocation allocation,
					long increment, AdaptiveDrainage.IndexCost index) {
					staged.admitStage(Math.addExact(provider, total), resident, material, allocation, increment, index);
				}
			};
		}
		return (total, resident, material, allocation) ->
			AdaptiveDrainage.AllocationAdmission.forward(reserve, Math.addExact(provider, total), resident, material, allocation);
	}

	static Bounds frame(PreparationLattice lattice, Limits limits) {
		if (!lattice.enclosed()) {
			throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "native adaptive input needs an enclosed canonical lattice");
		}
		try {
			Bounds frame = new Bounds(lattice.originX(), lattice.originZ(), Math.addExact(lattice.maxX(), 1), Math.addExact(lattice.maxZ(), 1));
			if (!NativeAdaptivePreparation.fitsCensus((long) frame.x1() - frame.x0(), (long) frame.z1() - frame.z0())
				|| frame.x0() == Integer.MIN_VALUE || frame.z0() == Integer.MIN_VALUE) {
				throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "native block frame exceeds supported axes");
			}
			if (frame.area() > limits.columnLimit()) {
				throw new Refusal(Reason.NODE_LIMIT, "exact native census exceeds " + limits.columnLimit() + " columns");
			}
			return frame;
		} catch (ArithmeticException overflow) {
			throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "native block frame exceeds supported coordinates or area");
		}
	}

	/** Native SEA pins keep their existing topology slot and sea level. */
	static Boundary sampledSeaTerminals(HydrologyInput input, PreparationLattice lattice) {
		return new SampledBoundary(input, lattice, false);
	}

	/** Native receiving divides additionally keep their exact registered terrain columns. */
	static Boundary sampledTerminals(HydrologyInput input, PreparationLattice lattice) {
		return new SampledBoundary(input, lattice, true);
	}

	private record SampledBoundary(HydrologyInput input, PreparationLattice lattice, boolean fixedLand) implements Boundary {
		int slot(int x, int z) {
			long j = (long) z - this.lattice.originZ(), i = (long) x - this.lattice.originX();
			int spacing = this.lattice.spacing();
			if (j < 0 || j % spacing != 0 || j / spacing >= this.lattice.height()
				|| i < 0 || i % spacing != 0 || i / spacing >= this.lattice.width()) return -1;
			return (int) (j / spacing) * this.lattice.width() + (int) (i / spacing);
		}

		Terminal terminal(int slot, Kind kind) {
			if (slot < 0) return Terminal.NONE;
			return switch (this.input.nodeKind[slot]) {
				case HydrologyInput.OCEAN -> kind == Kind.SEA ? Terminal.SEA : Terminal.NONE;
				case HydrologyInput.FOREIGN_LAND -> this.fixedLand && kind == Kind.FOREIGN ? Terminal.FOREIGN_FIXED : Terminal.NONE;
				case HydrologyInput.UNOWNED_LAND -> this.fixedLand && kind == Kind.FOREIGN ? Terminal.UNOWNED_FIXED : Terminal.NONE;
				default -> Terminal.NONE;
			};
		}

		Outlet outlet(int slot, Terminal terminal) {
			float height = terminal == Terminal.SEA ? (float) this.input.seaLevel : this.input.baseElevation[slot];
			return new Outlet(terminal, slot, height);
		}

		void checkBase(int slot, Terminal terminal, double base, int x, int z) {
			if (terminal != Terminal.SEA && terminal != Terminal.NONE
				&& Float.floatToRawIntBits((float) base) != Float.floatToRawIntBits(this.input.baseElevation[slot])) {
				throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "native fixed outlet disagrees with exact terrain at " + x + ", " + z);
			}
		}

		@Override
		public Outlet at(int x, int z, NativeAdaptiveTerrain.Column column) {
			int slot = this.slot(x, z);
			Terminal terminal = this.terminal(slot, column.kind());
			this.checkBase(slot, terminal, column.base(), x, z);
			return terminal == Terminal.NONE ? null : this.outlet(slot, terminal);
		}
	}

	private record Contact(int x, int z, int pin) {}

	private final Bounds bounds;
	private final int width;
	private final float seaLevel;
	private final SolveControl control;
	private final NativeAdaptiveTerrain terrain;
	private final int coarse, thalweg;
	private final Limits limits;
	private final NativeAdaptiveCoverage coverage;
	private final NativeCensusMetrics censusMetrics;
	private final NativeAdaptivePasses passes;
	private final NativeAdaptiveSea sea;
	private final NativeAdaptivePasses.Height runoff;
	private final SampledBoundary sampledBoundary;
	private final boolean gridPins;
	private final Long2IntOpenHashMap explicitPins = new Long2IntOpenHashMap();
	private final ArrayList<Outlet> explicitOutlets = new ArrayList<>();
	private final long proofBudget;
	private final NativeAdaptiveProofIndex rawBoundaries;
	private final ProofCache<Proof> baseProofs;
	private TerrainScratch arcScratch;
	private NativeAdaptiveArcStorage arcs;
	private AdaptiveDrainage.MaterialGrid materialGrid;
	private java.util.function.Consumer<AdaptiveDrainage.GraphSize> binding;
	private boolean hasPins;
	private AdaptiveCoverage publishedSupport;
	private NativeAdaptivePreparation.PublicationPages publicationPages;
	private long publicationGeneration;
	private String ownedRunsKey;

	private NativeAdaptiveDrainage(HydrologyInput input, NativeAdaptiveTerrain terrain, Bounds bounds, PreparationLattice lattice,
		Limits limits, Boundary boundary, NativeAdaptivePreparation.CensusInput incoming) {
		this.bounds = bounds;
		this.width = bounds.x1() - bounds.x0();
		this.gridPins = bounds.area() > limits.linearPinLimit();
		this.seaLevel = (float) input.seaLevel;
		this.control = input.control;
		this.terrain = terrain;
		this.limits = limits;
		this.coarse = limits.profile().coarse();
		this.thalweg = limits.profile().thalweg();
		this.sampledBoundary = boundary instanceof SampledBoundary sampled ? sampled : null;
		this.runoff = this.runoff(input);
		// The sampling owner has joined all readers and handed the pool to CENSUS.
		// This borrow is shared with TerrainBlockSource through the last rill read.
		var census = incoming == null ? terrain.census(bounds, lattice, input.baseElevation)
			: terrain.census(bounds, incoming.completed(), incoming.access());
		this.censusMetrics = census.metrics;
		this.coverage = new NativeAdaptiveCoverage(bounds, this.control, NativeAdaptiveTerrain.bandRows(bounds), terrain.parallel(), census.metrics, (fromZ, toZ) -> {
			census.sampleBand(fromZ, toZ, this.sampledBoundary != null);
			if (this.sampledBoundary == null) {
				// A custom boundary is an ordered callback on every original column, including owned guards.
				census.metrics.measure(Phase.EXPLICIT_BOUNDARY, () -> {
					for (int z = fromZ; z < toZ; z++) {
						for (int x = bounds.x0(); x < bounds.x1(); x++) {
							if (((x - bounds.x0()) & 4095) == 0) this.control.check();
							if (this.explicitKind(x, z, census, boundary) == Kind.GUARD) census.guard(x, z);
						}
					}
				});
			}
			return new NativeAdaptiveCoverage.EncodedBand() {
				@Override public void encode(int z, NativeAdaptiveCoverage.RowRuns row) { census.encodeRow(z, row); }
				@Override public void accept(int z, int x0, int x1, Kind kind) {
					if (kind == Kind.OWNED || kind == Kind.GUARD) census.ownedRun(x0, x1);
					if (sampledBoundary != null) acceptSampledRun(z, x0, x1, kind, census);
				}
				@Override public void finish() { census.rememberBand(); }
			};
		});
		var logger = org.apache.logging.log4j.LogManager.getLogger("ReTerraForged");
		logger.info("Native coverage: {} columns, {}", bounds.area(), this.censusMetrics);
		logger.info("Native census phase nanoseconds (wall/process/coordinator): {}", this.censusMetrics.timings());
		if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
			System.err.println("RTF_CENSUS mode=" + CensusMode.ACTIVE + " columns=" + bounds.area()
				+ " " + this.censusMetrics + " " + this.censusMetrics.timings());
		}
		if (!this.hasPins) throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "native exact domain contains no registered outlet");
		this.passes = new NativeAdaptivePasses(this.coarse, this.coverage, this.control);
		this.sea = new NativeAdaptiveSea(bounds, this.coverage, this::directSeaPin, this.control, lattice.spacing());
		this.proofBudget = proofBudget(bounds.area());
		this.rawBoundaries = new NativeAdaptiveProofIndex(bounds, limits.profile(), this.proofBudget / 2, false);
		this.baseProofs = new ProofCache<>(this.proofBudget - this.rawBoundaries.capacity());
	}

	NativeCensusMetrics censusMetrics() { return this.censusMetrics; }

	NativeAdaptivePreparation.PublicationPages publicationPages() { return this.publicationPages; }

	long nextPublicationGeneration() {
		if (this.publicationPages != null) throw new IllegalStateException("Previous publication survey still active");
		return ++this.publicationGeneration;
	}

	void publicationPages(NativeAdaptivePreparation.PublicationPages pages) { this.publicationPages = pages; }

	// A reattempt discards the old support, even if its leaf counts and bounds were identical.
	void publishedSupport(AdaptiveCoverage support) { this.publishedSupport = support; }

	NativeAdaptiveCoverage censusFor(AdaptiveCoverage support) {
		if (support == null || support != this.publishedSupport) {
			throw new IllegalStateException("Coverage does not belong to this live publication");
		}
		return this.coverage;
	}

	private void acceptSampledRun(int z, int x0, int x1, Kind kind, NativeAdaptiveTerrain.Census census) {
		if (kind == Kind.OWNED) {
			if (z == this.bounds.z0() || z == this.bounds.z1() - 1 || x0 == this.bounds.x0()) throw unclosed(x0, z);
			if (x1 == this.bounds.x1()) throw unclosed(x1 - 1, z);
			return;
		}
		if (kind == Kind.SEA ? this.hasPins : kind != Kind.FOREIGN || !this.sampledBoundary.fixedLand()) return;
		var lattice = this.sampledBoundary.lattice();
		int spacing = lattice.spacing();
		if (((long) z - lattice.originZ()) % spacing != 0) return;
		long first = (long) x0 + Math.floorMod((long) lattice.originX() - x0, spacing);
		for (long x = first; x < x1; x += spacing) {
			int slot = this.sampledBoundary.slot((int) x, z);
			Terminal terminal = this.sampledBoundary.terminal(slot, kind);
			census.metrics.sampledPinSlots++;
			if (terminal == Terminal.NONE) continue;
			this.hasPins = true;
			if (terminal == Terminal.SEA) return;
			this.sampledBoundary.checkBase(slot, terminal, census.baseAt((int) x, z), (int) x, z);
		}
	}

	private static Refusal unclosed(int x, int z) {
		return new Refusal(Reason.UNCERTIFIED_COVERAGE, "unclosed native owned support at " + x + ", " + z);
	}

	private Kind explicitKind(int x, int z, NativeAdaptiveTerrain.Census census, Boundary boundary) {
		Kind kind = census.kindAt(x, z);
		if (kind == Kind.OWNED && (x == this.bounds.x0() || x == this.bounds.x1() - 1 || z == this.bounds.z0() || z == this.bounds.z1() - 1)) {
			throw unclosed(x, z);
		}
		double base = census.baseAt(x, z);
		census.metrics.explicitCalls++;
		Outlet outlet = boundary.at(x, z, new NativeAdaptiveTerrain.Column(base, kind));
		if (outlet == null) return kind;
		if (this.explicitPins.size() == MAX_EXPLICIT_PINS) {
			throw new Refusal(Reason.NODE_LIMIT, "native exact boundary exceeds " + MAX_EXPLICIT_PINS + " explicit pins");
		}
		Kind registered = switch (outlet.terminal()) {
			case SEA -> kind == Kind.SEA && outlet.elevation() == this.seaLevel ? Kind.SEA : null;
			case AUTHORIZED_PARTITION -> kind == Kind.OWNED && sameBits(outlet.elevation(), (float) base) ? Kind.GUARD : null;
			case FOREIGN_FIXED, UNOWNED_FIXED -> kind == Kind.FOREIGN && sameBits(outlet.elevation(), (float) base) ? Kind.FOREIGN : null;
			case NONE -> null;
		};
		if (registered == null) {
			throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "outlet conflicts with exact native terrain at " + x + ", " + z);
		}
		// Explicit pins can be off the lattice. Give each registered column its own
		// positive token in census order, even if two outlets share the same public ID.
		this.explicitOutlets.add(outlet);
		this.explicitPins.put(this.columnKey(x, z), this.explicitOutlets.size());
		this.hasPins = true;
		return registered;
	}

	private static boolean sameBits(float first, float second) {
		return Float.floatToRawIntBits(first) == Float.floatToRawIntBits(second);
	}

	private NativeAdaptivePasses.Height runoff(HydrologyInput input) {
		if (input.climateRunoff != null) return new NativeOwnedRoot.ClimateRunoff(input.climateRunoff);
		if (input.driverControls != null) return input.driverControls.grid().runoffSampler()::at;
		int depth = this.bounds.z1() - this.bounds.z0();
		int driverWidth = Math.ceilDiv(this.width, DRIVER_SPACING), driverDepth = Math.ceilDiv(depth, DRIVER_SPACING);
		float[] rain = new float[Math.multiplyExact(driverWidth, driverDepth)];
		var sample = new FluvialDriverSampler.Sample();
		try (var resource = Cell.getResource()) {
			Cell cell = resource.get();
			for (int j = 0; j < driverDepth; j++) {
				this.control.check();
				int z = this.bounds.z0() + j * DRIVER_SPACING;
				for (int i = 0; i < driverWidth; i++) {
					FluvialDriverSampler.sample(this.terrain.heightmap(), cell, this.bounds.x0() + i * DRIVER_SPACING, z, sample);
					rain[j * driverWidth + i] = Drivers.rain(sample.moisture(), Drivers.MOISTURE_LOW, Drivers.MOISTURE_HIGH);
				}
			}
		}
		return (x, z) -> rain[driverAt(z - this.bounds.z0(), driverDepth) * driverWidth + driverAt(x - this.bounds.x0(), driverWidth)];
	}

	private static int driverAt(int block, int count) {
		return Math.min((block + DRIVER_SPACING / 2) / DRIVER_SPACING, count - 1);
	}

	private int directSeaPin(int x, int z) {
		return this.directPin(x, z, Kind.SEA);
	}

	private int directPin(int x, int z, Kind kind) {
		if (this.sampledBoundary != null) {
			if (kind != Kind.SEA && (kind != Kind.FOREIGN || !this.sampledBoundary.fixedLand())) return 0;
			int slot = this.sampledBoundary.slot(x, z);
			if (this.sampledBoundary.terminal(slot, kind) == Terminal.NONE) return 0;
			// Only lattice points can be registered. Both encodings preserve row order,
			// equality and the sea flood's zero and negative sentinels.
			return this.gridPins ? slot + 1 : 1 + (z - this.bounds.z0()) * this.width + (x - this.bounds.x0());
		}
		return this.explicitPins.get(this.columnKey(x, z));
	}

	private int contactPin(int x, int z, Kind kind) {
		if (kind == Kind.SEA) return this.sea.pinAt(x, z);
		int pin = this.directPin(x, z, kind);
		return pin != 0 && this.coverage.touchesOwned(x, z) ? pin : 0;
	}

	private Outlet outlet(int pin, Kind kind) {
		if (this.sampledBoundary == null) return this.explicitOutlets.get(pin - 1);
		int slot = this.gridPins ? pin - 1 : this.sampledBoundary.slot(
			this.bounds.x0() + (pin - 1) % this.width, this.bounds.z0() + (pin - 1) / this.width);
		Terminal terminal = this.sampledBoundary.terminal(slot, kind);
		if (terminal == Terminal.NONE) throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "native proof lost its registered slot");
		return this.sampledBoundary.outlet(slot, terminal);
	}

	private long columnKey(int x, int z) {
		return (long) (z - this.bounds.z0()) * this.width + (x - this.bounds.x0());
	}

	/** Retire the certificates and arc lease only after the last solve using this geometry. */
	void clearBaseProofs() {
		this.baseProofs.clear();
		this.rawBoundaries.clear();
		this.releaseArcStorage();
	}

	void useArcScratch(TerrainScratch scratch) { this.arcScratch = scratch; }

	void onGraph(PreparationLattice grid, java.util.function.Consumer<AdaptiveDrainage.GraphSize> bind) {
		this.materialGrid = new AdaptiveDrainage.MaterialGrid(grid.originX(), grid.originZ(), grid.width(), grid.height(), grid.spacing());
		this.binding = bind;
	}

	int unattachedRuns() { return this.coverage.unattachedRuns(); }

	long unusedCoverageBytes() { return this.coverage.unusedCapacityBytes(); }
	@Override public AdaptiveDrainage.MaterialGrid materialGrid() { return this.materialGrid; }

	@Override public void graphReady(AdaptiveDrainage.GraphSize size) {
		if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) System.err.println("RTF_GRAPH " + size);
		if (this.binding != null) this.binding.accept(size);
	}

	@Override
	public AdaptiveArcStorage arcStorage(int leafCount, int pageSize) {
		if (this.arcScratch == null || this.arcs != null || leafCount < NativeAdaptiveArcStorage.MIN_LEAVES) return null;
		return this.arcs = new NativeAdaptiveArcStorage(this.arcScratch, pageSize);
	}

	void releaseArcStorage() {
		if (this.arcs != null) {
			try {
				this.arcs.close();
			} finally {
				this.arcs = null;
			}
		}
	}

	@Override
	public Coverage coverage(Bounds support) { return this.coverage.coverage(support); }

	@Override public RowParallel samplingRows() { return this.terrain.parallel(); }

	@Override public int initialSamplingLimit(int nodeLimit) { return this.limits.initialNodeLimit(); }

	@Override public void samplingRuns(Bounds box, AdaptiveSamplingRows.RunVisitor visitor) {
		for (int z = box.z0(); z < box.z1(); z++) {
			int run = this.coverage.runAt(box.x0(), z);
			for (int x = box.x0(); x < box.x1(); run++) {
				int end = Math.min(box.x1(), this.coverage.end(run));
				visitor.accept(z, x, end, this.coverage.kind(run));
				x = end;
			}
		}
	}

	@Override public long ownedRootBytes(AdaptiveDrainage.Profile profile) { return NativeOwnedRoot.bytes(profile); }

	@Override public AdaptiveSamplingRows.OwnedRoot stageOwnedRoot(Bounds root, AdaptiveDrainage.Profile profile) {
		return NativeOwnedRoot.stage(root, profile, this.bounds, this.coverage, this.terrain::prefill, this.terrain,
			this.runoff, this.control, (box, proof) -> {
				if (this.baseProofs.get(box) == null) {
					if (proof.rawBoundary()) this.rawBoundaries.putRaw(box, proof);
					this.baseProofs.put(box, proof);
				}
			});
	}

	@Override
	public String ownershipFingerprint() {
		// The census runs are immutable. FINAL retries do not need another pass over them.
		if (this.ownedRunsKey == null) this.ownedRunsKey = this.coverage.fingerprint();
		return this.ownedRunsKey;
	}

	@Override
	public Site exactSample(int x, int z) {
		if (!this.bounds.contains(x, z)) return null;
		Kind kind = this.coverage.kindAt(x, z);
		int pin = this.directPin(x, z, kind);
		if (pin == 0 && kind == Kind.SEA) pin = this.sea.pinAt(x, z);
		return this.site(x, z, kind, pin);
	}

	private Site site(int x, int z, Kind kind, int pin) {
		Outlet terminal = pin == 0 ? null : this.outlet(pin, kind);
		if (terminal != null) {
			return new Site(x, z, new Sample(terminal.elevation(), 0.0), kind, terminal.terminal(), terminal.id());
		}
		float weight = kind == Kind.OWNED ? this.runoff.at(x, z) : 0f;
		if (!(weight >= 0) || !Float.isFinite(weight)) {
			throw new Refusal(Reason.INVALID_ACCOUNTING, "invalid native runoff at " + x + ", " + z);
		}
		return new Site(x, z, new Sample(this.terrain.base(x, z), weight), kind, Terminal.NONE, Round6Contracts.NO_KEY);
	}

	@Override
	public boolean needsRefinement(Bounds support, int spacing, Coverage area) {
		if (area.owned() != support.area() || spacing <= this.thalweg) return false;
		if (this.competingOutlets(support)) return true;
		Proof proof = this.baseProof(support, area, null);
		// An owned boundary column below its exact rooted pass witnesses a sensitive internal saddle.
		return proof == null || proof.raisedBoundary();
	}

	@Override
	public Site leafSite(Bounds support, Coverage area) {
		long owned = area.owned();
		Contact terminal = owned == support.area() ? null : this.findTerminal(support, owned != 0);
		if (owned == 0) {
			if (terminal == null) {
				int x = support.centerX(), z = support.centerZ();
				return this.site(x, z, this.coverage.kindAt(x, z), 0);
			}
			if (terminal.pin() < 0) return null;
			return this.site(terminal.x(), terminal.z(), this.coverage.kindAt(terminal.x(), terminal.z()), terminal.pin());
		}
		if (terminal != null || this.competingOutlets(support)) return null;
		Proof proof = this.baseProof(support, area, null);
		if (proof == null) return null;
		return new Site(proof.x(), proof.z(), proof.sample(), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
	}

	private Contact findTerminal(Bounds support, boolean inspectInterior) {
		Contact result = null;
		int width = support.x1() - support.x0();
		for (int z = support.z0(); z < support.z1(); z++) {
			int step = inspectInterior || z == support.z0() || z == support.z1() - 1 ? 1 : Math.max(1, width - 1);
			for (int offset = 0; offset < width; offset += step) {
				int x = support.x0() + offset;
				int pin = this.contactPin(x, z, this.coverage.kindAt(x, z));
				if (pin == 0) continue;
				if (result == null) result = new Contact(x, z, pin);
				else if (result.pin() != pin) return new Contact(x, z, -1);
			}
		}
		return result;
	}

	private boolean competingOutlets(Bounds support) {
		if (support.area() == 1) return false;
		int first = 0, width = support.x1() - support.x0();
		for (int z = support.z0(); z < support.z1(); z++) {
			int step = z == support.z0() || z == support.z1() - 1 ? 1 : Math.max(1, width - 1);
			for (int offset = 0; offset < width; offset += step) {
				int x = support.x0() + offset;
				if (this.coverage.kindAt(x, z) != Kind.OWNED) continue;
				for (int dir = 0; dir < 8; dir++) {
					int nx = x + Lattice.DX[dir], nz = z + Lattice.DZ[dir];
					if (support.contains(nx, nz) || !this.bounds.contains(nx, nz)) continue;
					int pin = this.contactPin(nx, nz, this.coverage.kindAt(nx, nz));
					if (pin == 0) continue;
					if (first != 0 && first != pin) return true;
					first = pin;
				}
			}
		}
		return false;
	}

	@Override public boolean allowsBlockFallback(Bounds support, Coverage area) { return true; }

	private Proof baseProof(Bounds bounds, Coverage area, Site representative) {
		return this.baseProof(bounds, area, representative, null);
	}

	private Proof baseProof(Bounds bounds, Coverage area, Site representative, LongConsumer charge) {
		boolean singleton = area.owned() == 1 && bounds.area() == 1;
		if (singleton && representative != null) return Proof.singleton(representative);
		Proof proof = this.baseProofs.get(bounds);
		if (proof != null) return proof;
		boolean whollyOwned = area.owned() == bounds.area();
		if (representative != null && whollyOwned && !Float.isNaN(this.rawBoundaries.get(bounds, representative.x(), representative.z()))) {
			if (charge != null) charge.accept(NativeAdaptivePasses.rawBoundaryReads(bounds, representative));
			proof = this.passes.restoreRawBoundary(bounds, representative, this.terrain::base);
		} else {
			if (charge != null) charge.accept(area.owned());
			if (whollyOwned) this.terrain.prefill(bounds);
			proof = this.passes.prove(bounds, area.owned(), (x, z) -> new Sample(this.terrain.base(x, z), this.runoff.at(x, z)), representative);
			if (proof != null && whollyOwned && proof.rawBoundary()) this.rawBoundaries.putRaw(bounds, proof);
		}
		if (proof != null && !singleton) this.baseProofs.put(bounds, proof);
		return proof;
	}

	@Override
	public Crossing crossing(Leaf from, Leaf to) { return this.crossing(from, to, null); }

	private Crossing crossing(Leaf from, Leaf to, Proposal proposal) {
		Bounds a = from.bounds(), b = to.bounds();
		boolean fixed = to.site().terminal() != Terminal.NONE;
		if (from.coverage().owned() == 0 || !fixed && to.coverage().owned() == 0) return null;
		Proof left = proposal == null ? this.baseProof(a, from.coverage(), from.site()) : proposal.proof(from);
		Proof right = fixed ? null : proposal == null ? this.baseProof(b, to.coverage(), to.site()) : proposal.proof(to);
		boolean baselineFrom = proposal != null && !proposal.surface.changes(a);
		boolean baselineTo = proposal != null && !fixed && !proposal.surface.changes(b);
		if (left == null || !fixed && right == null) {
			throw new Refusal(Reason.UNCERTIFIED_LEAF, "admitted native support lost its local minimax proof");
		}
		int pin = fixed ? this.contactPin(to.site().x(), to.site().z(), to.site().kind()) : 0;
		if (fixed && pin == 0) throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "native contact lost its fixed pin");
		float fixedHeight = !fixed || proposal == null ? to.site().base().elevation() : proposal.fixedElevation(to.site());
		return this.select(a, b, left, right, baselineFrom, baselineTo, proposal, pin, fixedHeight);
	}

	/** Non-terminal contacts only read the two completed profiles. Fixed pin discovery stays on the coordinator. */
	private Crossing select(Bounds a, Bounds b, Proof left, Proof right, boolean baselineFrom, boolean baselineTo,
		Proposal proposal, int pin, float fixedHeight) {
		int x0 = (int) Math.max(a.x0(), (long) b.x0() - 1), x1 = Math.min(a.x1() - 1, b.x1());
		int z0 = (int) Math.max(a.z0(), (long) b.z0() - 1), z1 = Math.min(a.z1() - 1, b.z1());
		float best = Float.POSITIVE_INFINITY;
		int fromX = 0, fromZ = 0, toX = 0, toZ = 0;
		int oneColumn = x0 == x1 ? NativeAdaptivePasses.directions(x0, b.x0(), b.x1() - 1,
			NativeAdaptivePasses.WEST, NativeAdaptivePasses.EAST) : 0xff;
		for (int z = z0; z <= z1; z++) {
			int rowDirections = oneColumn & NativeAdaptivePasses.directions(z, b.z0(), b.z1() - 1,
				NativeAdaptivePasses.NORTH, NativeAdaptivePasses.SOUTH);
			for (int x = x0; x <= x1; x++) {
				float first = left.at(a, x, z);
				if (!Float.isFinite(first)) continue;
				if (baselineFrom) first = proposal.baseline(first);
				int directions = x0 == x1 ? rowDirections : rowDirections & NativeAdaptivePasses.directions(x, b.x0(),
					b.x1() - 1, NativeAdaptivePasses.WEST, NativeAdaptivePasses.EAST);
				// Keep exact D8 tie order on singleton, clipped, diagonal and side contacts.
				for (; directions != 0; directions &= directions - 1) {
					int dir = Integer.numberOfTrailingZeros(directions);
					int nx = x + Lattice.DX[dir], nz = z + Lattice.DZ[dir];
					float second;
					if (pin != 0) {
						if (this.contactPin(nx, nz, this.coverage.kindAt(nx, nz)) != pin) continue;
						second = fixedHeight;
					} else {
						second = right.at(b, nx, nz);
						if (!Float.isFinite(second)) continue;
						if (baselineTo) second = proposal.baseline(second);
					}
					float pass = Math.max(first, second);
					if (!Float.isFinite(pass) || pass >= best) continue;
					best = pass;
					fromX = x;
					fromZ = z;
					toX = nx;
					toZ = nz;
				}
			}
		}
		return Float.isFinite(best) ? new Crossing(fromX, fromZ, toX, toZ, best, false) : null;
	}

	private AdaptiveDrainage.Surface bind(WorkingSurface surface) {
		if (surface == null) throw new Refusal(Reason.MISSING_SURFACE, "native working surface is unavailable");
		return new Proposal(surface);
	}

	record ProofCounts(long exactColumns, long intervalProofs, long rootSamples, long certifiedColumnsSkipped, long stagedFloods,
		long classifiedSlots, long numericPasses, long detailedPasses) {}

	static ProofCounts proofCounts(AdaptiveDrainage.Surface surface) {
		if (!(surface instanceof NativeAdaptiveDrainage.Proposal p)) throw new IllegalArgumentException("native epoch surface required");
		return new ProofCounts(p.checkedColumns, p.intervalProofs, p.rootSamples, p.certifiedColumnsSkipped, p.stagedFloods,
			p.classifiedSlots, p.numericPasses, p.detailedPasses);
	}

	private final class Proposal implements AdaptiveSurfaceBatch.Stable {
		private final WorkingSurface surface;
		private final AdaptiveWorkingSurface view;
		private final NativeAdaptiveProofIndex samples;
		private final ProofCache<NativeAdaptivePasses.Value> changedProofs;
		private long checkedColumns;
		private long intervalProofs, rootSamples, certifiedColumnsSkipped, stagedFloods;
		private long classifiedSlots, numericPasses, detailedPasses;

		private Proposal(WorkingSurface surface) {
			this.surface = surface;
			this.view = surface.nativeProjection();
			this.samples = new NativeAdaptiveProofIndex(bounds, limits.profile(), proofBudget / 2, true);
			this.changedProofs = new ProofCache<>(proofBudget - this.samples.capacity());
		}

		@Override
		public Sample sample(Leaf leaf) {
			if (this.surface.changes(leaf.bounds())) return this.proofSample(leaf);
			Sample base = leaf.site().base();
			return new Sample(this.baseline(base.elevation()), base.runoff());
		}

		private Sample proofSample(Leaf leaf) {
			if (this.view == null && !this.surface.changes(leaf.bounds())) return this.rawProof(leaf).sample();
			Sample known = this.samples.workingSample(leaf);
			if (known != null) return known;
			var retained = this.changedProofs.get(leaf.bounds());
			if (retained != null) return retained.result().sample();
			if (this.view != null && this.canSampleRoot(leaf)) {
				this.chargeRoot(leaf);
				Sample sample = this.rootSample(leaf);
				this.samples.rememberSample(leaf, sample);
				return sample;
			}
			return this.changedProof(leaf).sample();
		}

		@Override
		public Sample terminal(Leaf leaf) {
			var site = leaf.site();
			if (site.terminal() == Terminal.SEA) return site.base();
			int pin = contactPin(site.x(), site.z(), site.kind());
			if (pin == 0) throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "native terminal lost its registered column");
			return new Sample(this.fixedElevation(site), 0.0);
		}

		@Override
		public Crossing crossing(Leaf from, Leaf to, Crossing base) {
			boolean fixed = to.site().terminal() != Terminal.NONE;
			float fixedHeight = to.site().base().elevation();
			if (!this.surface.changes(from.bounds())
				&& (fixed ? this.sameBaseGate(fixedHeight, to) : !this.surface.changes(to.bounds()))) {
				// A common monotone function commutes with each path maximum and the least-contact minimum.
				return new Crossing(base.fromX(), base.fromZ(), base.toX(), base.toZ(), this.baseline(base.elevation()), false);
			}
			return NativeAdaptiveDrainage.this.crossing(from, to, this);
		}

		private boolean sameBaseGate(float raw, Leaf terminal) {
			// The original unchanged-surface contract preserves the certified crossing's zero sign.
			return this.baseline(raw) == this.terminal(terminal).elevation();
		}

		private float fixedElevation(Site site) {
			if (site.terminal() == Terminal.SEA) return site.base().elevation();
			// Only SEA can relay a remote pin. Every other terminal is registered at this exact site.
			float elevation = this.surface.terminalElevation(site.x(), site.z(), site.terminal(), site.base().elevation());
			if (!Float.isFinite(elevation)) throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "nonfinite native fixed outlet at " + site);
			return elevation;
		}

		private float baseline(float height) {
			float elevation = this.surface.baselineElevation(height);
			if (!Float.isFinite(elevation)) throw new Refusal(Reason.MISSING_SURFACE, "nonfinite native epoch baseline");
			return elevation;
		}

		@Override public float baselineElevation(float raw) { return this.baseline(raw); }
		@Override public boolean changes(Bounds support) { return this.view.changes(support); }
		@Override public void recordReads(int slots, int numeric, int detailed) {
			this.classifiedSlots += slots;
			this.numericPasses += numeric;
			this.detailedPasses += detailed;
		}

		@Override public Crossing classifiedCrossing(Leaf a, Leaf b, Crossing certified, int mask) {
			if (mask < 0) return this.crossing(a, b, certified);
			boolean rawA = (mask & 1) != 0, rawB = (mask & 2) != 0, fixed = b.site().terminal() != Terminal.NONE;
			if (rawA && (fixed ? this.sameBaseGate(b.site().base().elevation(), b) : rawB)) {
				return new Crossing(certified.fromX(), certified.fromZ(), certified.toX(), certified.toZ(), this.baseline(certified.elevation()), false);
			}
			Proof left = rawA ? this.rawProof(a) : this.changedProof(a);
			Proof right = fixed ? null : rawB ? this.rawProof(b) : this.changedProof(b);
			if (left == null || !fixed && right == null) throw new Refusal(Reason.UNCERTIFIED_LEAF, "admitted native support lost its local minimax proof");
			int pin = fixed ? contactPin(b.site().x(), b.site().z(), b.site().kind()) : 0;
			if (fixed && pin == 0) throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "native contact lost its fixed pin");
			return select(a.bounds(), b.bounds(), left, right, rawA, rawB, this, pin, fixed ? this.fixedElevation(b.site()) : 0f);
		}

		@Override public Sample classifiedSample(Leaf leaf, int mask) {
			if (leaf.site().terminal() != Terminal.NONE) return this.terminal(leaf);
			if (mask < 0) return this.sample(leaf);
			if ((mask & 1) == 0) return this.proofSample(leaf);
			Sample raw = leaf.site().base();
			return new Sample(this.baseline(raw.elevation()), raw.runoff());
		}

		private Proof proof(Leaf leaf) {
			return this.surface.changes(leaf.bounds()) ? this.changedProof(leaf) : this.rawProof(leaf);
		}

		private Proof rawProof(Leaf leaf) {
			return baseProof(leaf.bounds(), leaf.coverage(), leaf.site(), this::charge);
		}

		private Proof changedProof(Leaf leaf) {
			return this.changed(leaf, null).result();
		}

		private boolean canSampleRoot(Leaf leaf) {
			return rawBoundaries.grade(leaf.bounds(), leaf.site().x(), leaf.site().z()) > 0
				&& !Double.isNaN(this.view.requiredRawRise(leaf.bounds(), NativeAdaptivePasses.RAW_LIMIT));
		}

		private Sample rootSample(Leaf leaf) {
			Site site = leaf.site();
			float height = NativeProofBatch.height(this.view, site.x(), site.z(), site.base().elevation());
			return new Sample(height, site.base().runoff());
		}

		private NativeAdaptivePasses.Value changed(Leaf leaf, NativeProofBatch batch) {
			Bounds support = leaf.bounds();
			NativeAdaptivePasses.Value value = this.changedProofs.get(support);
			if (value != null) return value;
			Site site = leaf.site();
			int grade = this.view == null ? 0 : rawBoundaries.grade(support, site.x(), site.z());
			if (grade >= 2 && NativeAdaptivePasses.rayRise(grade) > this.view.requiredRawRise(support, NativeAdaptivePasses.RAW_LIMIT)) {
				// Every column has its original D8 ray to this root. The exact peripheral value is both
				// a path upper bound and the unavoidable destination lower bound, including zero signs.
				long columns = 1L + NativeAdaptivePasses.rawBoundaryReads(support, site);
				this.charge(columns);
				this.intervalProofs++;
				this.certifiedColumnsSkipped += leaf.coverage().owned() - columns;
				var root = new Site(site.x(), site.z(), this.rootSample(leaf), site.kind(), site.terminal(), site.outletId());
				value = passes.restoreRawBoundary(support, root,
					(x, z) -> NativeProofBatch.height(this.view, x, z, terrain.base(x, z)));
			} else {
				this.charge(leaf.coverage().owned());
				if (support.area() == 1) {
					value = this.view != null ? new Proof(site.x(), site.z(), this.rootSample(leaf), null, false, true, 0)
						: passes.prove(support, 1, (x, z) -> this.surface.sample(x, z, site.base().elevation(), runoff.at(x, z)), site);
				} else if (batch != null) {
					value = batch.stage(leaf, coverage, terrain::prefill, terrain, control);
					this.stagedFloods++;
				} else {
					if (leaf.coverage().owned() == support.area()) terrain.prefill(support);
					value = passes.prove(support, leaf.coverage().owned(),
						(x, z) -> this.surface.sample(x, z, terrain.base(x, z), runoff.at(x, z)), site);
				}
			}
			if (value == null) throw new Refusal(Reason.UNCERTIFIED_LEAF, "native proposed support is disconnected at " + support);
			if (batch == null) this.samples.rememberSample(leaf, value.result().sample());
			else batch.remember(leaf, value);
			this.changedProofs.put(support, value);
			return value;
		}

		@Override public boolean supportsBatches() { return this.view != null; }

		@Override public boolean scratchShortage(RuntimeException failure) {
			return LandmassPreparation.scopedRefusal(failure) != null;
		}

		@Override public long batchBytes(int requests) {
			// Each active edge may temporarily pin both evicted LRU entries. The remaining per-row
			// allowance includes the input records, access memo, pending job and ordered publication.
			long cells = Math.min(NativeProofBatch.MAX_COLUMNS, 2L * requests * coarse * coarse);
			return 4096 + 12L * cells + requests * (1536L + 2L * (224L + 4L * (4 * coarse - 4)));
		}

		@Override public void crossings(RowParallel rows, Leaf[] from, Leaf[] to, Crossing[] base,
			Crossing[] result, RuntimeException[] errors, int count) {
			this.classifiedCrossings(rows, from, to, base, result, errors, count, null);
		}

		@Override public void classifiedCrossings(RowParallel rows, Leaf[] from, Leaf[] to, Crossing[] base,
			Crossing[] result, RuntimeException[] errors, int count, byte[] masks) {
			if (count == 0) return;
			var work = new NativeProofBatch(this.view, rows, this.samples::rememberSample);
			var left = new NativeAdaptivePasses.Value[count];
			var right = new NativeAdaptivePasses.Value[count];
			byte[] baseline = new byte[count];
			int staged = 0, scans = 0, contactPoints = 0;
			for (; staged < count; staged++) {
				int i = staged;
				try {
					Leaf a = from[i], b = to[i];
					boolean fixed = b.site().terminal() != Terminal.NONE;
					int mask = masks == null ? -1 : masks[i];
					boolean rawA = mask < 0 ? !this.view.changes(a.bounds()) : (mask & 1) != 0;
					boolean rawB = !fixed && (mask < 0 ? !this.view.changes(b.bounds()) : (mask & 2) != 0);
					if (rawA && (fixed ? this.sameBaseGate(b.site().base().elevation(), b) : rawB)) {
						var old = base[i];
						result[i] = new Crossing(old.fromX(), old.fromZ(), old.toX(), old.toZ(), this.baseline(old.elevation()), false);
						continue;
					}
					left[i] = rawA ? this.rawProof(a) : this.changed(a, work);
					if (left[i] == null) throw new Refusal(Reason.UNCERTIFIED_LEAF, "admitted native support lost its local minimax proof");
					if (fixed) {
						work.finish();
						Proof first = left[i].result();
						int pin = contactPin(b.site().x(), b.site().z(), b.site().kind());
						if (pin == 0) throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "native contact lost its fixed pin");
						result[i] = select(a.bounds(), b.bounds(), first, null, rawA, false, this, pin, this.fixedElevation(b.site()));
					} else {
						right[i] = rawB ? this.rawProof(b) : this.changed(b, work);
						if (right[i] == null) throw new Refusal(Reason.UNCERTIFIED_LEAF, "admitted native support lost its local minimax proof");
						baseline[i] = (byte) ((rawA ? 1 : 0) | (rawB ? 2 : 0));
						scans++;
						Bounds aa = a.bounds(), bb = b.bounds();
						contactPoints += (Math.min(aa.x1() - 1, bb.x1()) - Math.max(aa.x0(), bb.x0() - 1) + 1)
							* (Math.min(aa.z1() - 1, bb.z1()) - Math.max(aa.z0(), bb.z0() - 1) + 1);
					}
				} catch (RuntimeException failure) {
					errors[i] = failure;
					break;
				}
			}
			work.publish();
			// If preparing the right side failed, an earlier failure of its left proof still wins.
			if (staged < count && left[staged] != null) {
				try { left[staged].result(); } catch (RuntimeException earlier) { errors[staged] = earlier; }
			}
			if (scans == 0) return;
			NativeProofBatch.parallel(rows, staged, Math.min(scans, contactPoints / 512), i -> {
				if (right[i] == null) return;
				try {
					result[i] = select(from[i].bounds(), to[i].bounds(), left[i].result(), right[i].result(),
						(baseline[i] & 1) != 0, (baseline[i] & 2) != 0, this, 0, 0);
				} catch (RuntimeException failure) {
					errors[i] = failure;
				}
			});
		}

		@Override public void samples(RowParallel rows, Leaf[] leaves, Sample[] result, RuntimeException[] errors, int count) {
			this.classifiedSamples(rows, leaves, result, errors, count, null);
		}

		@Override public void classifiedSamples(RowParallel rows, Leaf[] leaves, Sample[] result, RuntimeException[] errors, int count, byte[] masks) {
			if (count == 0) return;
			var work = new NativeProofBatch(this.view, rows, null);
			var held = new NativeAdaptivePasses.Value[count];
			boolean[] roots = new boolean[count];
			boolean[] remember = new boolean[count];
			int staged = 0, requested = 0, rootWork = 0;
			for (; staged < count; staged++) {
				int i = staged;
				try {
					Leaf leaf = leaves[i];
					if (leaf.site().terminal() != Terminal.NONE) {
						result[i] = this.terminal(leaf);
					} else if (masks == null || masks[i] < 0 ? !this.view.changes(leaf.bounds()) : (masks[i] & 1) != 0) {
						Sample base = leaf.site().base();
						result[i] = new Sample(this.baseline(base.elevation()), base.runoff());
					} else if ((result[i] = this.samples.workingSample(leaf)) == null) {
						held[i] = this.changedProofs.get(leaf.bounds());
						if (held[i] == null) {
							remember[i] = true;
							if (this.canSampleRoot(leaf)) {
								this.chargeRoot(leaf);
								roots[i] = true;
								rootWork++;
							} else {
								held[i] = this.changed(leaf, work);
							}
						}
						requested++;
					}
				} catch (RuntimeException failure) {
					errors[i] = failure;
					break;
				}
			}
			work.finish();
			if (requested == 0) return;
			NativeProofBatch.parallel(rows, staged, rootWork / 256, i -> {
				try {
					if (roots[i]) result[i] = this.rootSample(leaves[i]);
					else if (held[i] != null) result[i] = held[i].result().sample();
				} catch (RuntimeException failure) {
					errors[i] = failure;
				}
			});
			for (int i = 0; i < staged && errors[i] == null; i++) {
				if (remember[i]) this.samples.rememberSample(leaves[i], result[i]);
			}
		}

		private void charge(long columns) {
			this.checkedColumns = limits.chargeEpoch(this.checkedColumns, columns);
		}

		private void chargeRoot(Leaf leaf) {
			this.charge(1);
			this.rootSamples++;
			this.certifiedColumnsSkipped += leaf.coverage().owned() - 1;
		}
	}

	private static final class ProofCache<T extends NativeAdaptivePasses.Value> {
		// Only the coordinator touches links. Batches keep the immutable value, never its cache entry.
		private static final class Entry<T> {
			Bounds bounds;
			T proof;
			int hash;
			Entry<T> older, newer, next;
		}

		private final long capacity;
		private long bytes;
		private int count;
		private Entry<T> oldest, newest;
		private Entry<T>[] table = table(16);

		ProofCache(long capacity) { this.capacity = capacity; }

		@SuppressWarnings("unchecked")
		private static <T> Entry<T>[] table(int size) { return (Entry<T>[]) new Entry<?>[size]; }

		private static int hash(Bounds b) {
			// On a fixed-size grid the record hash folds (x,z) and (x+1,z-31) together.
			int axes = b.x0() * 0x9e3779b9 ^ Integer.rotateLeft(b.z0() * 0x85ebca6b, 16);
			int mixed = axes + 31 * (b.x1() - b.x0()) + b.z1() - b.z0();
			return mixed ^ (mixed >>> 16);
		}

		T get(Bounds bounds) {
			Entry<T> last = this.newest;
			if (last == null) return null;
			if (bounds == last.bounds) return last.proof;
			// A forward and reverse contact normally read A,B,B,A. The second hit must still promote A.
			Entry<T> hit = last.older;
			if (hit == null || hit.bounds != bounds) {
				int hash = hash(bounds);
				hit = this.table[hash & (this.table.length - 1)];
				while (hit != null && (hit.hash != hash || !bounds.equals(hit.bounds))) hit = hit.next;
				if (hit == null) return null;
				if (hit == last) return hit.proof;
			}
			if (hit.older == null) this.oldest = hit.newer;
			else hit.older.newer = hit.newer;
			hit.newer.older = hit.older;
			hit.newer = null;
			hit.older = last;
			last.newer = hit;
			this.newest = hit;
			return hit.proof;
		}

		void clear() {
			Arrays.fill(this.table, null);
			this.bytes = 0;
			this.count = 0;
			this.oldest = this.newest = null;
		}

		private Entry<T> evict() {
			Entry<T> entry = this.oldest;
			int bucket = entry.hash & (this.table.length - 1);
			Entry<T> previous = this.table[bucket];
			if (previous == entry) this.table[bucket] = entry.next;
			else {
				while (previous.next != entry) previous = previous.next;
				previous.next = entry.next;
			}
			this.oldest = entry.newer;
			if (this.oldest == null) this.newest = null;
			else this.oldest.older = null;
			this.bytes -= entry.proof.estimatedBytes();
			this.count--;
			return entry;
		}

		private void index(Entry<T> entry) {
			int bucket = entry.hash & (this.table.length - 1);
			entry.next = this.table[bucket];
			this.table[bucket] = entry;
		}

		/** Insert a proof only after a miss, preserving the same byte charge and access order. */
		void put(Bounds bounds, T proof) {
			long size = proof.estimatedBytes();
			if (size > this.capacity) return;
			Entry<T> entry = null;
			while (this.bytes + size > this.capacity) entry = this.evict();
			if (this.count >= this.table.length * 3 / 4) {
				this.table = table(this.table.length * 2);
				for (Entry<T> e = this.oldest; e != null; e = e.newer) this.index(e);
			}
			if (entry == null) entry = new Entry<>();
			entry.bounds = bounds;
			entry.proof = proof;
			entry.hash = hash(bounds);
			entry.older = this.newest;
			entry.newer = null;
			if (this.newest == null) this.oldest = entry;
			else this.newest.newer = entry;
			this.newest = entry;
			this.index(entry);
			this.count++;
			this.bytes += size;
		}
	}
}
