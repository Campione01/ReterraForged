package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.FluvialStageKeys;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveCorridorPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveEpochInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveWorkingSurface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FineCorridor;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceMaterial;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

/** Binds the admitted canonical domain to the actual solver and native filtered placement. */
final class NativeAdaptivePreparation implements SolveBackends.AdaptiveEpochFactory, AutoCloseable {
	private final GeneratorContext context;
	private final HydrologyDomainDescriptor descriptor;
	private final CanonicalLandmassResolver.Scope owner;
	private final PreparationLattice lattice;
	private final LatticeSampler.Sampled sampled;
	private final NativeAdaptiveDrainage.Limits limits;
	private final long worldSeed;
	private final ArtifactFingerprint presetFingerprint;
	private final LongConsumer reserve;
	@FunctionalInterface
	interface GraphBudget {
		void admit(long bytes, long resident, long material, AdaptiveDrainage.Allocation allocation, long deferred, long increment,
			AdaptiveDrainage.IndexCost index);

		default void admit(long bytes, long resident, long material, AdaptiveDrainage.Allocation allocation, long deferred, long increment) {
			admit(bytes, resident, material, allocation, deferred, increment, AdaptiveDrainage.IndexCost.NONE);
		}
	}

	private final GraphBudget reserveGraph;
	private final long rillWorkspace;
	private final NativeAdaptivePlacementBase.Layout placementLayout;
	private final String filterVersion;
	private final @Nullable TerrainScratch scratch;
	private @Nullable NativeAdaptiveTerrain terrain;
	private @Nullable NativeAdaptiveDrainage domain;
	private PublicationMemory publicationMemory = bytes -> false;
	private @Nullable CensusInput censusInput;
	private Consumer<SurveyReceipt> pageSink;
	private WorkspacePlan.WorkKey pageWork;
	private Consumer<PreparationMetrics> metrics;
	private long attempt;
	/** Tiles that placementOwned certified without a look at their blocks. */
	private final LongAdder tilesOwnedByNodes = new LongAdder();

	/** Optional coordinator intervals. The census subphases and the page owner's invoices
	 * describe the same work and must not be added to these enclosing intervals. */
	void metrics(Consumer<PreparationMetrics> sink) { this.metrics = sink; }

	/** E7 may attach the work key used by its pool invoice. Only E7 drains RAW.
	 * F11 owns retained/rebuilt events. Evidence is not a numeric height request. */
	record SurveyReceipt(NativePublicationSurvey.PageEvents events, @Nullable NativeFiniteEvidence.Counts finite,
			long directoryBytes, long evidenceBytes) {}

	void pageMetrics(WorkspacePlan.WorkKey work, Consumer<SurveyReceipt> sink) {
		this.pageWork = Objects.requireNonNull(work);
		this.pageSink = Objects.requireNonNull(sink);
	}

	private @Nullable Interval observePages(NativePublicationSurvey exact, @Nullable PublicationPages pages,
			SolveControl control) {
		if (pages == null || (this.pageSink == null && this.metrics == null
				&& !Boolean.getBoolean("rtf.fluvial.publicationMetrics"))) return null;
		var source = pages.filtered().source;
		var identity = source.revision().identity();
		var context = source.context();
		long generation = source.pageGeneration();
		// Standalone diagnostics are local to this island, never joined to an E7 request.
		var key = this.pageWork != null ? this.pageWork : new WorkspacePlan.WorkKey(
			"survey/" + this.descriptor.id().value(), generation, identity, context.ownerKey(), 1, false);
		if (!key.identity().equals(identity) || !key.ownerKey().equals(context.ownerKey())) {
			throw new IllegalArgumentException("Different publication metrics owner");
		}
		String phase = context.stage().name();
		long thread = Thread.currentThread().threadId();
		long start = System.nanoTime();
		exact.observePages();
		return () -> {
			var timing = new PreparationMetrics.Timing(thread, Thread.currentThread().threadId(),
				System.nanoTime() - start, -1, -1, -1);
			var sample = new PreparationMetrics.WorkSample(key, phase + "/" + generation, generation, phase,
				"NativePublicationSurvey", 0, timing, control.cancelled(), null);
			var receipt = new SurveyReceipt(exact.drainPages(sample), exact.finiteCounts(),
				pages.directoryBytes, pages.evidenceBytes);
			if (this.pageSink != null) this.pageSink.accept(receipt);
			else System.err.println("RTF_PUBLICATION_PAGES " + receipt);
		};
	}

	private interface Interval extends AutoCloseable {
		@Override void close();
	}

	private @Nullable Interval observe(String phase, int workers) {
		var sink = this.metrics;
		if (sink == null) return null;
		var clock = java.lang.management.ManagementFactory.getThreadMXBean();
		long start = System.nanoTime();
		long cpu = clock.isCurrentThreadCpuTimeSupported() ? clock.getCurrentThreadCpuTime() : -1;
		return () -> {
			long end = cpu < 0 ? -1 : clock.getCurrentThreadCpuTime();
			String ownerKey = this.censusInput == null ? this.descriptor.id().value()
				: this.censusInput.access.source.context().ownerKey();
			sink.accept(new PreparationMetrics(ownerKey, this.attempt, phase, System.nanoTime() - start,
				cpu < 0 || end < cpu ? -1 : end - cpu, -1, 1, workers));
		};
	}

	/** The sampling coordinator owns the pool, the handoff and the final release after rills. */
	record CensusInput(LatticeSampler.SampledLattice completed, RawHeightPages pages, RawHeightPages.Access access) {
		CensusInput {
			Objects.requireNonNull(completed);
			Objects.requireNonNull(pages);
			access.requireRaw();
			if (access.source.unit() != SurfaceView.Unit.NORMALIZED_FLOAT) {
				throw new IllegalArgumentException("Census needs normalized lattice heights");
			}
		}
	}

	void censusInput(LatticeSampler.SampledLattice completed, RawHeightPages pages, RawHeightPages.Access access) {
		if (this.terrain != null || this.censusInput != null || !completed.lattice().equals(this.lattice)
				|| completed.sampled() != this.sampled) {
			throw new IllegalArgumentException("Expected the final sampling attempt before admission");
		}
		this.censusInput = new CensusInput(completed, pages, access);
		this.attempt = access.source.revision().identity().attempt();
	}

	TerrainBlockSource.Options frames(PreparationLattice grid, LatticeSampler.Sampled values, TerrainBlockSource.Options frames) {
		if (this.censusInput == null) return frames;
		var raw = this.censusInput.access();
		raw.requireRaw();
		if (!grid.equals(this.lattice) || values != this.sampled || frames.pages() != null && frames.pages() != raw) {
			throw new IllegalArgumentException("Mismatched terrain and census inputs");
		}
		return frames.pages() == null ? frames.withPages(raw) : frames;
	}

	/** Derived keys are local to one immutable overlay and one survey invocation.
	 * The RAW lease belongs to the outer owner and remains valid through the rill pass. */
	static final class PublicationPages implements AutoCloseable {
		private final NativeAdaptiveDrainage domain;
		private final FluvialOverlay overlay;
		private final ChangeSet.Lease lease;
		private final RawHeightPages.Access filtered;
		private final RawHeightPages.Access base;
		private final NativeAdaptivePlacementBase.Layout layout;
		private long directoryBytes;
		private long evidenceBytes;

		PublicationPages(CensusInput incoming, NativeAdaptiveDrainage domain, FluvialOverlay overlay,
				NativeAdaptivePlacementBase.Layout layout, SurfaceView.Stage stage) {
			this(incoming, domain, overlay, layout, stage, FiniteProofKey.filterVersion());
		}

		PublicationPages(CensusInput incoming, NativeAdaptiveDrainage domain, FluvialOverlay overlay,
				NativeAdaptivePlacementBase.Layout layout, SurfaceView.Stage stage, String filterVersion) {
			incoming.access.requireRaw();
			long generation = domain.nextPublicationGeneration();
			this.layout = layout;
			this.domain = domain;
			this.overlay = overlay;
			var raw = incoming.access.source;
			var rev = raw.revision();
			this.lease = new ChangeSet.Lease(rev);
			var prior = raw.context();
			// No overlay reuse between SHORE, FINAL or a recomposed Q4 attempt.
			var context = new SurfaceView.Context(stage, prior.ownerKey(), prior.overlayHash() + "/" + generation,
				stage == SurfaceView.Stage.FINAL || !filterVersion.equals(FiniteProofKey.filterVersion()) ? filterVersion : prior.filterVersion(),
				layout.toString(), layout.blocks().border(), PublicationMode.selected().name(),
				generation, prior.markerVersion(), prior.datumBits());
			this.filtered = incoming.pages.bind(this.lease, new SurfaceView.Key(rev, SurfaceView.Layer.FILTERED,
				SurfaceView.Unit.NORMALIZED_FLOAT, context, generation));
			this.base = incoming.pages.bind(this.lease, new SurfaceView.Key(rev, SurfaceView.Layer.PUBLICATION_BASE,
				SurfaceView.Unit.BLOCKS_DOUBLE, context, generation));
			domain.publicationPages(this);
		}

		RawHeightPages.Access filtered() { return this.filtered; }
		RawHeightPages.Access publicationBase() { return this.base; }

		PublicationHeightCache shore(HeightRetentionPlan plan, FluvialOverlay view, NativeAdaptivePlacementBase.Layout layout) {
			if (this.overlay != view) throw new IllegalArgumentException("Different frozen shore overlay");
			return new PublicationHeightCache(this.filtered, plan, view, layout);
		}

		// F1 budgets metadata here. The raw owner already paid for the slots and the
		// survey paid for the renderer. Use at most one native cache window of hints.
		static int directoryLimit(NativeAdaptivePlacementBase.Layout layout) {
			int n = Math.ceilDiv(layout.blocks().size(), RawHeightKey.EDGE);
			return layout.cacheTiles() * n * n;
		}

		static long directoryBudget(NativeAdaptivePlacementBase.Layout layout) {
			return 512L + 384L * directoryLimit(layout);
		}

		static long evidenceBudget(NativeAdaptivePlacementBase.Layout layout) {
			return NativePublicationSurvey.finiteEvidenceBytes(layout, layout.cacheTiles());
		}

		private @Nullable HeightRetentionPlan directory(PublicationMemory memory) {
			long bytes = directoryBudget(this.layout);
			if (!memory.reserve(bytes, false)) return null;
			this.directoryBytes = bytes;
			return new HeightRetentionPlan(directoryLimit(this.layout));
		}

		// Mark potential shore seeds up to the page grant. No exact samples, ownership decisions,
		// spill tests or visits here. Missing hints simply stay on the survey path.
		void bindShore(NativePublicationSurvey exact, PublicationMemory memory, StoredForm.Header header,
				ErosionState state, SolveControl control) {
			if (state.lakeCount == 0) return;
			var plan = directory(memory);
			if (plan == null) return;
			int w = header.width;
			var lakes = state.lakeId;
			rows: for (int row = 1; row < header.height - 1; row++) {
				control.check();
				for (int col = 1; col < w - 1; col++) {
					int i = row * w + col;
					if (lakes.get(i) >= 0 || (lakes.get(i - 1) < 0 && lakes.get(i + 1) < 0
							&& lakes.get(i - w) < 0 && lakes.get(i + w) < 0)) continue;
					int x = (int) (header.originX + col * header.spacing);
					int z = (int) (header.originZ + row * header.spacing);
					if (!plan.requireFiltered(this.filtered.source, x, z)) break rows;
				}
			}
			exact.bindShore(shore(plan.freeze(), this.overlay, this.layout));
		}

		void bindFinal(NativePublicationSurvey exact, PublicationMemory memory, StoredForm form) {
			long evidence = evidenceBudget(this.layout);
			if (memory.reserve(evidence, false)) {
				this.evidenceBytes = evidence;
				exact.bindFinite(filtered(), this.domain.ownershipFingerprint(), this.layout.cacheTiles());
			}
			var plan = directory(memory);
			if (plan == null) return;
			var shore = form.adaptiveFacts().lakeShore();
			boolean room = true;
			if (shore != null) {
				for (var column : shore.columns()) {
					room = plan.requirePublicationBase(this.base.source, column.x(), column.z());
					if (!room) break;
				}
			}
			var vectors = form.vectors;
			for (int i = 0; room && i < vectors.x.length; i++) {
				room = plan.requirePublicationBase(this.base.source, Math.round(vectors.x[i]), Math.round(vectors.z[i]));
			}
			exact.bindFinalBase(publicationBase(), plan.freeze(), this::base, this::retainBase);
		}

		/** Only the survey owns numeric consumption. It supplies the already accepted block value. */
		boolean retainBase(HeightRetentionPlan plan, int x, int z, double blocks) {
			this.base.check();
			if (!Double.isFinite(blocks) || !plan.wants(this.base.source, x, z)) return false;
			try (var pin = this.base.pin(RawHeightKey.address(x, z))) {
				if (pin == null) return false;
				var column = new AdaptiveDrainage.Bounds(x, z, x + 1, z + 1);
				var producer = new SurfaceView(this.lease, this.base.source, column,
					(bx, bz) -> Double.doubleToRawLongBits(blocks));
				return pin.retain(plan, producer, x, z);
			}
		}

		double base(int x, int z) {
			try (var pin = this.base.pin(RawHeightKey.address(x, z))) {
				if (pin == null) return Double.NaN;
				var values = pin.view(x, z);
				var key = values.key();
				return values.valid(key, x, z) ? Double.longBitsToDouble(values.bitsAt(key, x, z)) : Double.NaN;
			}
		}

		@Override public void close() {
			this.domain.publicationPages(null);
			this.lease.close();
		}
	}

	private @Nullable PublicationPages openPages(RealisticFluvialOverlay overlay, SurfaceView.Stage stage) {
		return this.censusInput == null ? null : new PublicationPages(this.censusInput, this.domain, overlay,
			this.placementLayout, stage, this.filterVersion);
	}

	private UnitPriceTrace prices;
	private java.util.function.BiConsumer<FullModeWorkspace.Bound, BlockCompositionAssembly.OutputDomain> binding;

	void bindPeak(java.util.function.BiConsumer<FullModeWorkspace.Bound, BlockCompositionAssembly.OutputDomain> binding) { this.binding = binding; }

	void publicationMemory(PublicationMemory memory) { this.publicationMemory = memory; }

	/** The census is banded. Its total is not an array length or an outlet address. */
	static long censusColumns(PreparationLattice lattice) throws FluvialPreparationRefusedException {
		long width = (long) lattice.maxX() - lattice.originX() + 1;
		long depth = (long) lattice.maxZ() - lattice.originZ() + 1;
		if (!fitsCensus(width, depth) || lattice.originX() == Integer.MIN_VALUE || lattice.originZ() == Integer.MIN_VALUE
			|| lattice.maxX() == Integer.MAX_VALUE || lattice.maxZ() == Integer.MAX_VALUE) {
			throw FluvialPreparationRefusedException.fullModeTooLarge();
		}
		return width * depth;
	}

	static boolean fitsCensus(long width, long depth) {
		return width <= NativeAdaptiveDrainage.MAX_AXIS && depth <= NativeAdaptiveDrainage.MAX_AXIS;
	}

	NativeAdaptivePreparation(GeneratorContext context, HydrologyDomainDescriptor descriptor, CanonicalLandmassResolver.Scope owner,
		PreparationLattice lattice, LatticeSampler.Sampled sampled, NativeAdaptiveDrainage.Limits limits, long worldSeed,
		ArtifactFingerprint presetFingerprint, LongConsumer reserve, GraphBudget reserveGraph, long rillWorkspace,
		@Nullable TerrainScratch scratch)
		throws FluvialPreparationRefusedException {
		this.context = context;
		this.descriptor = descriptor;
		this.owner = owner;
		this.lattice = lattice;
		this.sampled = sampled;
		this.worldSeed = worldSeed;
		this.presetFingerprint = presetFingerprint;
		this.reserve = reserve;
		this.reserveGraph = reserveGraph;
		this.rillWorkspace = rillWorkspace;
		this.scratch = scratch;
		this.placementLayout = NativeAdaptivePlacementBase.serverLayout(context);
		this.filterVersion = FiniteProofKey.filterVersion(context.preset.filters());
		this.limits = limits;
		if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
			this.metrics = row -> System.err.println("RTF_PREPARATION_COST " + row);
		}
	}

	static NativeAdaptiveDrainage.Limits limits(PreparationLattice lattice, long columns, boolean detailed,
		int initialNativeNodes, long epochColumnLimit) {
		var profile = detailed ? new AdaptiveDrainage.Profile(128, 32, 4) : new AdaptiveDrainage.Profile(256, 64, 8);
		// Each aligned box can be visited once at each tier. Actual leaf pages, locator slots and
		// graph storage are admitted as allocated; the coarse grid's spacing budget has already been applied.
		long visits = columns + tierCells(lattice, profile.coarse()) + tierCells(lattice, profile.middle())
			+ tierCells(lattice, profile.thalweg());
		int visitLimit = Math.max(initialNativeNodes, (int) Math.min(visits, Integer.MAX_VALUE));
		// New wide domains can require more evaluations than the measured single-island
		// allowance. Budget one frame of work, not one frame of resident storage.
		long evaluations = columns > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT ? Math.max(columns, epochColumnLimit) : epochColumnLimit;
		return new NativeAdaptiveDrainage.Limits(profile, visitLimit, columns, evaluations, initialNativeNodes);
	}

	static long tierCells(PreparationLattice lattice, int step) {
		long width = (long) Math.floorDiv(lattice.maxX(), step) - Math.floorDiv(lattice.originX(), step) + 1;
		long depth = (long) Math.floorDiv(lattice.maxZ(), step) - Math.floorDiv(lattice.originZ(), step) + 1;
		return width * depth;
	}

	@Override
	public void admit(HydrologyInput input) {
		this.reserve.accept(Math.addExact(this.workspaceBytes(input), samplingPhase(this.lattice, this.limits, input.erosion.threads)));
	}

	static long samplingPhase(PreparationLattice lattice, NativeAdaptiveDrainage.Limits limits, int workers) {
		long census = NativeAdaptiveDrainage.samplingBytes(lattice, limits, workers);
		// Both engines sample the same bands. Only the native engine builds the
		// adaptive hierarchy. RegularDrainage admits its census and arena separately.
		return EvolutionEngine.regularSelected() ? census : Math.max(census, NativeAdaptiveDrainage.minimumGraphBytes(lattice, limits));
	}

	private long workspaceBytes(HydrologyInput input) {
		return workspaceBytes(this.lattice, this.limits, NativeAdaptivePlacementBase.tileWorkspaceBytes(this.context, this.placementLayout),
			NativeAdaptivePlacementBase.coastalWorkspaceBytes(this.context), input.erosion.sediment);
	}

	/** @param tileBytes of one placement view. With sediment a trial opens two of them at once, over the same coast. */
	static long workspaceBytes(PreparationLattice lattice, NativeAdaptiveDrainage.Limits limits, long tileBytes, long coastalBytes, boolean sediment) {
		long views = Math.addExact(coastalBytes, sediment ? Math.multiplyExact(2L, tileBytes) : tileBytes);
		return Math.addExact(NativeAdaptiveDrainage.estimatedBytes(lattice, limits, false),
			Math.addExact(NativeAdaptiveDriverControls.workspaceBytes(lattice), views));
	}

	/** The controls of the climate and what a solve samples from them: a runoff column of its own instead of the rain. */
	static long runoffWorkspace(PreparationLattice lattice, long climateControls, HeapRegions regions) {
		// The producer's filter rows have drained. A Q4 retry reuses the immutable controls.
		return climateControls == 0 ? 0 : climateControls + regions.bytes((long) lattice.nodes() * Float.BYTES)
			+ (long) lattice.width() * (Integer.BYTES + Double.BYTES) + 4096L;
	}

	@Override
	public HydrologyInput prepare(HydrologyInput input) {
		if (UnitPriceTrace.enabled(System.getProperty(UnitPriceTrace.OPTION))) {
			String identity = this.worldSeed + "\t" + this.descriptor.id().value() + "\t" + this.presetFingerprint.value()
				+ "\t" + this.descriptor.algorithmVersion();
			this.prices = UnitPriceTrace.open(BlockCompositionAssembly.Lease.of(this.publicationMemory), identity,
				this.placementLayout, input.erosion.threads);
		}
		long climateControls = input.climateRunoff == null ? 0L : input.climateRunoff.retainedPayloadBytes();
		var regions = ErosionSolver.regions(input.control);
		long workspace = this.workspaceBytes(input) + runoffWorkspace(this.lattice, climateControls, regions);
		var terrain = this.terrain = new NativeAdaptiveTerrain(this.context.generator.getHeightmap(), this.descriptor, this.owner,
			input.control, input.erosion.threads, input.threadFactory, this.scratch);
		// The caller prepared the owner scope over this very heightmap.
		terrain.ownerTerrain(TerrainSurfaceSampler.heightmap(terrain.heightmap()),
			samplingPhase(this.lattice, this.limits, input.erosion.threads));
		var controls = NativeAdaptiveDriverControls.build(this.lattice, terrain, this.worldSeed, this.presetFingerprint, input.control);
		var prepared = input.withDriverControls(controls);
		var working = new EpochProjection(prepared, this.limits.columnLimit());
		long tiles = NativeAdaptivePlacementBase.tileWorkspaceBytes(this.context, this.placementLayout) * (input.erosion.sediment ? 2L : 1L);
		var graph = graphWorkspace(this.reserveGraph, tiles, climateControls + NativeAdaptiveDriverControls.retainedFloatBytes(this.lattice),
			() -> input.climateRunoff != null && working.state != null && working.state.runoff != working.state.rain
				? regions.bytes((long) Float.BYTES * working.state.runoff.length) : 0L,
			validating -> working.deferredBytes(tiles, this.rillWorkspace, validating));
		AdaptiveEpochInput layout;
		try (var interval = this.observe("CENSUS", input.erosion.threads)) {
			layout = NativeAdaptiveDrainage.create(prepared, this.lattice, terrain, this.limits,
				NativeAdaptiveDrainage.sampledTerminals(prepared, this.lattice), working, null, null, workspace, graph, this.censusInput);
		}
		var domain = this.domain = (NativeAdaptiveDrainage) layout.domain().source();
		domain.useArcScratch(this.scratch);
		this.parkHeights(input.control);
		if (this.binding != null) {
			long held = climateControls + NativeAdaptiveDriverControls.retainedFloatBytes(this.lattice);
			long tileBytes = NativeAdaptivePlacementBase.tileWorkspaceBytes(this.context, this.placementLayout);
			domain.onGraph(this.lattice, size -> this.binding.accept(FullModeWorkspace.bound(size, this.lattice,
				workspace - domain.unusedCoverageBytes(), held, this.placementLayout, tileBytes,
				prepared.erosion.uplift() && prepared.network.planform != null && prepared.network.planform.active(),
				prepared.erosion.beltPlaneMax > 0), new BlockCompositionAssembly.OutputDomain(size.leaves(),
					domain.unattachedRuns(), size.owned(), this.lattice.nodes(), this.limits.profile().coarse())));
		}
		// A D8 edge spans at most the sum of the two supporting cells on either axis.
		int sectionLimit = this.limits.profile().coarse() / 2;
		var corridors = new AdaptiveCorridorPreparation(prepared.network,
			(flow, state, from, to) -> working.corridor(domain, flow, state, from, prepared.network.c4Hydraulics),
			sectionLimit, input.control);
		var adaptive = new AdaptiveEpochInput(layout.domainKey(), layout.domain(), working.untilPack(layout.surface()), corridors, layout.channelArea(),
			(reader, state, control) -> this.shore(reader, state, domain, control),
			(form, state, control) -> {
				// Publication no longer needs the proposal. A possible Q4 retry still needs
				// the certified raw boundaries and the original immutable arc pages.
				working.release();
				if (!prepared.erosion.sediment) domain.clearBaseProofs();
				return this.finish(form, state, domain, control);
			});
		var configured = prepared.withAdaptiveEpoch(adaptive.withCoverage(
			new NativeCoverageProbes(terrain.heightmap(), prepared, this.lattice, domain, layout.domain().bounds())));
		this.publicationMemory.erosion(prepared.erosion, this.placementLayout.blocks().total());
		if (!configured.erosion.sediment) return configured;
		var gate = new NativeQ4Placement(this.context.levels, false, this.publicationMemory::q4Bytes);
		if (this.prices != null) gate.pricing(this.prices::event);
		int apron = this.placementLayout.blocks().total();
		return configured.withQ4Placement(gate, (reader, epochWindow, control) ->
			this.q4Placement(reader, domain, epochWindow, control), apron, new HydrologyInput.Q4Retry() {
				@Override public void run() {
					working.release();
					attempt++;
					domain.publishedSupport(null);
					publicationMemory.discardAttempt();
					parkHeights(input.control);
				}
				@Override public void close() {
					working.release();
					domain.clearBaseProofs();
				}
			});
	}

	/** No raw height is read between the census and the first joint relief behind the last epoch, where the heap is at its fullest. */
	private void parkHeights(SolveControl control) {
		if (this.censusInput != null) this.censusInput.pages().park(control::check);
	}

	static AdaptiveDrainage.StagedAdmission graphWorkspace(GraphBudget target, long placementTiles,
		long retainedControls, LongSupplier sampledRunoff, java.util.function.ToLongFunction<Boolean> deferred) {
		// Filtered tile views close before the synchronous graph calls. Restore their full
		// allowance before handing control back to the material/placement solver.
		return (total, resident, material, allocation, increment, index) -> {
			boolean resume = allocation == AdaptiveDrainage.Allocation.RESUME;
			target.admit(resume ? total : total - placementTiles, resident + retainedControls + sampledRunoff.getAsLong(),
				material, allocation,
				resume ? deferred.applyAsLong(increment != Long.MAX_VALUE) : 0L, increment, index);
		};
	}

	@Override
	public void close() {
		try (var trace = this.prices) {
			if (this.domain != null) {
				this.domain.publishedSupport(null);
				this.domain.releaseArcStorage();
			}
		} finally {
			if (this.terrain != null) this.terrain.close();
		}
	}

	static long climateWorkspace(PreparationLattice lattice) {
		int spacing = ClimateRunoffControls.STEP;
		long columns = Math.ceilDiv((long) lattice.maxX() - lattice.originX(), spacing) + 2;
		long rows = Math.ceilDiv((long) lattice.maxZ() - lattice.originZ(), spacing) + 2;
		// Complete climate apron, filter rows, and the retained runoff values on the actual solve lattice.
		return Math.multiplyExact((long) lattice.nodes(), Float.BYTES) + 48L * (columns + 27L) * (rows + 10L);
	}

	ArtifactFingerprint filteredIdentity(ArtifactFingerprint terrain, ArtifactFingerprint owner) {
		var base = FluvialStageKeys.filteredOwnerBase(terrain, owner, this.placementLayout.blocks().size(), this.placementLayout.borderChunks());
		return this.filterVersion.equals(FiniteProofKey.filterVersion()) ? base
			: ArtifactFingerprint.hashUtf8(base.value() + "/" + this.filterVersion);
	}

	private LakeShoreRefinement shore(FluvialReader reader, ErosionState state, AdaptiveDrainage.Source domain, SolveControl control) {
		try (var interval = this.observe("SHORE", this.terrain.parallel().threads())) {
			return this.recoverShore(reader, state, domain, control);
		}
	}

	private LakeShoreRefinement recoverShore(FluvialReader reader, ErosionState state, AdaptiveDrainage.Source domain, SolveControl control) {
		if (PublicationMode.selected() == PublicationMode.HYBRID) {
			var overlay = this.placementOverlay(reader);
			try (var pages = this.openPages(overlay, SurfaceView.Stage.SHORE);
				 var exact = this.publication(reader, overlay, domain, control, "SHORE_BATCH");
				 var events = this.observePages(exact, pages, control)) {
				if (pages != null) pages.bindShore(exact, this.publicationMemory, reader.header(), state, control);
				exact.certifiedOwnership();
				var result = AdaptiveLakeShore.recover(reader, state, exact.shoreline(), this.limits.columnLimit(), control);
				if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) this.reportShore(result);
				return result;
			}
		}
		var timing = measure("SHORE");
		try (var placement = this.filtered(reader, domain, control)) {
			var result = AdaptiveLakeShore.recover(reader, state, (bx, bz) -> this.ownedHeight(domain, placement, bx, bz),
				this.limits.columnLimit(), control);
			if (timing != null) {
				report(timing, placement);
				this.reportShore(result);
			}
			return result;
		}
	}

	private void reportShore(LakeShoreRefinement result) {
		int side = this.placementLayout.blocks().size();
		System.err.println("RTF_SHORE columns=" + result.size());
		int lastX = Integer.MIN_VALUE, lastZ = Integer.MIN_VALUE;
		for (var column : result.columns()) {
			int x = Math.floorDiv(column.x(), side), z = Math.floorDiv(column.z(), side);
			if (x != lastX || z != lastZ) System.err.println("RTF_SHORE_RETAINED " + x + " " + z);
			lastX = x;
			lastZ = z;
		}
	}

	private static @Nullable PublicationCounters measure(String phase) {
		if (!Boolean.getBoolean("rtf.fluvial.publicationMetrics")) return null;
		var timing = new PublicationCounters();
		timing.stage(phase);
		return timing;
	}

	private static void report(PublicationCounters timing, NativeAdaptivePlacementBase placement) {
		timing.phase.generated = placement.tileGenerations();
		timing.stage(null);
		System.err.println("RTF_PLACEMENT " + timing.json());
	}

	private BlockFacts finish(StoredForm form, ErosionState state, AdaptiveDrainage.Source domain,
		SolveControl control) {
		var quantizer = new NativeQ4Placement(this.context.levels);
		this.publicationMemory.frozenForm(form);
		try (var interval = this.observe("FINAL", this.terrain.parallel().threads());
			 var reader = FluvialReader.open(form, BlockCompositionAssembly.Lease.of(this.publicationMemory))) {
			var overlay = this.placementOverlay(reader);
			try (var pages = this.openPages(overlay, SurfaceView.Stage.FINAL);
				 var exact = this.publication(reader, overlay, domain, control, "FINAL");
				 var events = this.observePages(exact, pages, control)) {
				// Handoff drops the preceding scratch credit. Grant evidence and base
				// independently after this barrier and before any PLAN job can run.
				exact.retainedMaterial(ErosionSolver.publicationMaterial(state));
				if (pages != null) pages.bindFinal(exact, this.publicationMemory, form);
				exact.certifiedOwnership();
				return this.compose(form, state, control, quantizer, exact, reader);
			}
		}
	}

	/** Synchronous observation only. The material input can already have been retired.
	 * Borrow the checked output and the original reservations only for this call. */
	interface SettlementWitness {
		void beforeSettlement(BlockCompositionAssembly.FinalSurface surface, ErosionState state);
		void afterSettlement(ErosionState state, double rounding);
	}

	static void settle(StoredForm form, BlockFacts facts, BlockCompositionAssembly.Result composed,
			ErosionState state, PublicationMemory memory) {
		var checked = form.withBlockFacts(facts);
		if (memory instanceof SettlementWitness witness) {
			witness.beforeSettlement(BlockCompositionAssembly.finalSurface(composed, checked, facts), state);
		}
		double rounding = BlockCompositionAssembly.settle(composed, state);
		if (memory instanceof SettlementWitness witness) witness.afterSettlement(state, rounding);
	}

	private BlockFacts compose(StoredForm form, ErosionState state, SolveControl control, NativeQ4Placement quantizer,
			NativePublicationSurvey exact, FluvialReader reader) {
		if (PublicationMode.selected() == PublicationMode.HYBRID) exact.enableHybrid(this.context, reader, CourseRules.enabled());
		var composed = BlockCompositionAssembly.compile(form, state, exact, quantizer, control);
		composed.reportSafety(state, control);
		if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
			System.err.println("RTF_FACTS columns=" + composed.facts().columns().size() + " shortfalls="
				+ composed.safetyShortfalls() + " retainedGroups=" + composed.safetyFallbackGroups()
				+ " retainedColumns=" + composed.safetyFallbackColumns());
			System.err.println("RTF_NODE_TILES certified=" + this.tilesOwnedByNodes);
		}
		exact.stage("MATERIAL");
		var facts = form.header.read.riverTable && form.header.read.riverSurface
			? exact.finish(composed.facts(), quantizer) : exact.descriptions(composed.facts(), quantizer);
		if (facts == null) {
			facts = BlockFacts.of(SurfaceMaterial.finish(form, state, composed.facts().columns(), exact, quantizer, control));
			var freeze = exact.hybrid() ? measure("FREEZE") : null;
			facts = exact.finish(facts, quantizer);
			if (freeze != null) {
				freeze.stage(null);
				System.err.println("RTF_MATERIAL_FREEZE " + freeze.json());
			}
		} else if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
			System.err.println("RTF_MATERIAL fused");
		}
		exact.stage("SETTLE");
		// Validate the complete form before retiring any reserved material.
		settle(form, facts, composed, state, this.publicationMemory);
		this.domain.publishedSupport(form.adaptiveFacts().coverage());
		return facts;
	}

	private NativePublicationSurvey publication(FluvialReader reader, RealisticFluvialOverlay overlay,
			AdaptiveDrainage.Source domain, SolveControl control, String view) {
		return new NativePublicationSurvey(this.context, overlay, this.placementLayout, domain,
			tile -> this.placementOwned(domain, reader, tile, control), this.terrain.parallel(), control, this.publicationMemory,
			this.prices == null ? null : this.prices.view(view));
	}

	private double ownedHeight(AdaptiveDrainage.Source domain, NativeAdaptivePlacementBase placement, int x, int z) {
		var site = domain.exactSample(x, z);
		return site != null && site.kind() == AdaptiveDrainage.Kind.OWNED ? placement.height(x, z) : Double.NaN;
	}

	private Q4PlacementGate.FilteredBase q4Placement(FluvialReader reader, AdaptiveDrainage.Source domain,
		boolean epochWindow, SolveControl control) {
		var timing = epochWindow ? null : measure("Q4_FINAL");
		var baseline = this.placementOverlay(reader);
		var placement = new NativeAdaptivePlacementBase(this.context, baseline, this.placementLayout, control,
			tile -> (!epochWindow || epochReaderCovers(reader, tile)) && this.placementOwned(domain, reader, tile, control),
			this.prices == null ? null : this.prices.view(epochWindow ? "Q4_TRIAL" : "Q4_FINAL"));
		var view = NativeQ4Placement.view(this.context.generator.getHeightmap(), placement, reader, baseline, epochWindow, this.terrain.parallel());
		if (timing == null) return view;
		var trace = PublicationMode.selected() == PublicationMode.HYBRID
			? new ExactDemand(BlockCompositionAssembly.Lease.of(this.publicationMemory), "Q4", this.placementLayout.blocks(), timing)
			: null;
		placement.observe(trace);
		return new Q4PlacementGate.FilteredBase() {
			@Override public double height(int x, int z) { return view.height(x, z); }
			@Override public boolean sample(int x, int z, BlockSample out) { return view.sample(x, z, out); }
			@Override public boolean covers(int minX, int minZ, int maxX, int maxZ) { return view.covers(minX, minZ, maxX, maxZ); }
			@Override public void scan(int minX, int minZ, int maxX, int maxZ) { view.scan(minX, minZ, maxX, maxZ); }
			@Override public void scan(Set<Q4PlacementGate.Column> columns, int reach) { view.scan(columns, reach); }
			@Override public void close() {
				view.close();
				if (trace != null) trace.close();
				report(timing, placement);
			}
		};
	}

	private static boolean epochReaderCovers(FluvialReader reader, AdaptiveDrainage.Bounds tile) {
		var header = reader.header();
		// Mark reads the lake's climate neighbours and the reader's cubic lattice apron.
		double margin = 2.0 * header.spacing + FluvialMarks.LAKE_RIVER_CLIMATE_MARGIN
			+ Math.max(header.read.lakeShoreReach, header.read.waterSearch);
		return tile.x0() - margin >= header.originX && tile.z0() - margin >= header.originZ
			&& tile.x1() - 1 + margin <= header.originX + (header.width - 1) * header.spacing
			&& tile.z1() - 1 + margin <= header.originZ + (header.height - 1) * header.spacing;
	}

	private NativeAdaptivePlacementBase filtered(FluvialReader reader, AdaptiveDrainage.Source domain, SolveControl control) {
		boolean metrics = Boolean.getBoolean("rtf.fluvial.publicationMetrics");
		var blocks = this.placementLayout.blocks();
		return new NativeAdaptivePlacementBase(this.context, this.placementOverlay(reader), this.placementLayout, control,
			tile -> {
				if (!this.placementOwned(domain, reader, tile, control)) return false;
				if (metrics) System.err.println("RTF_SHORE_LOAD " + (tile.x0() + blocks.border()) / blocks.size()
					+ " " + (tile.z0() + blocks.border()) / blocks.size());
				return true;
			}, this.prices == null ? null : this.prices.view("SHORE"));
	}

	private RealisticFluvialOverlay placementOverlay(FluvialReader reader) {
		int x = this.lattice.originX(), z = this.lattice.originZ();
		var island = new RealisticFluvialOverlay.Island(reader, x, z, this.lattice.maxX(), this.lattice.maxZ(),
			this.sampled.riverContinents());
		return new RealisticFluvialOverlay(List.of(island), this.sampled.unitsPerNormalized());
	}

	private boolean placementOwned(AdaptiveDrainage.Source domain, FluvialReader reader, AdaptiveDrainage.Bounds tile,
		SolveControl control) {
		if (tile.x0() < this.lattice.originX() || tile.z0() < this.lattice.originZ()
			|| tile.x1() - 1 > this.lattice.maxX() || tile.z1() - 1 > this.lattice.maxZ()
			|| domain.coverage(tile).owned() != tile.area()) return false;
		if (reader.ownsNodes(tile.x0(), tile.z0(), tile.x1(), tile.z1(), control::check)) {
			this.tilesOwnedByNodes.increment();
			return true;
		}
		// Certify the runtime ownership decisions on the actual filter apron, including stored mask holes.
		for (int z = tile.z0(); z < tile.z1(); z++) {
			control.check();
			for (int x = tile.x0(); x < tile.x1(); x++) {
				if (!reader.owned(x, z)) return false;
			}
		}
		return true;
	}

	static final class EpochProjection implements NativeAdaptiveDrainage.EpochProjection {
		private final HydrologyInput input;
		private final boolean wide;
		private final long graphOnlyProofBytes;
		private ErosionState state;
		private AdaptiveWorkingSurface surface;
		private Round6Contracts.Topology previousTopology;
		private boolean routedTerminal;

		EpochProjection(HydrologyInput input, long columns) {
			this.input = input;
			this.wide = columns > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT;
			this.graphOnlyProofBytes = NativeAdaptiveDrainage.proofBudget(columns) / 2;
		}

		long deferredBytes(long placementTiles, long rillWorkspace, boolean validating) {
			if (this.wide) return 0;
			// The next Proposal creates its sample directory before graph admission. Keep its
			// entire half-budget. The changed-proof cache grows only inside an admitted graph.
			// Validation includes its own pit estimate. Rills cannot start until network
			// admission, when their workspace and placement tiles are mutually exclusive.
			boolean terminal = !validating && (this.routedTerminal || this.previousTopology != null
				&& this.previousTopology.key().epoch() == this.input.erosion.steps);
			return this.graphOnlyProofBytes + (terminal ? Math.min(placementTiles, rillWorkspace) : rillWorkspace);
		}

		AdaptiveEpochInput.EpochSurface untilPack(AdaptiveEpochInput.EpochSurface nativeSurface) {
			return new AdaptiveEpochInput.EpochSurface() {
				@Override public AdaptiveDrainage.Surface bind(ErosionState state, Round6Contracts.Topology topology) {
					return nativeSurface.bind(state, topology);
				}

				@Override public void endRouting() {
					// Keep the runoff charge and terminal overlap, not the topology behind the last projection.
					routedTerminal = previousTopology != null && previousTopology.key().epoch() == input.erosion.steps;
					surface = null;
					previousTopology = null;
				}
			};
		}

		void release() {
			// The surface owns the rejected epoch's topology, including its large material and Flow arrays.
			this.surface = null;
			this.state = null;
			this.previousTopology = null;
			this.routedTerminal = false;
		}

		@Override
		public NativeAdaptiveDrainage.WorkingSurface bind(ErosionState state, Round6Contracts.Topology topology) {
			this.routedTerminal = false;
			this.previousTopology = topology;
			this.state = state;
			var current = new AdaptiveWorkingSurface(this.input, state, topology);
			this.surface = current;
			return new NativeAdaptiveDrainage.WorkingSurface() {
				@Override public AdaptiveWorkingSurface nativeProjection() { return current; }

				@Override
				public AdaptiveDrainage.Sample sample(int x, int z, float raw, double runoff) {
					return current.sample(x, z, raw, runoff);
				}

				@Override
				public boolean changes(AdaptiveDrainage.Bounds support) { return current.changes(support); }

				@Override
				public float baselineElevation(float raw) { return current.baselineElevation(raw); }

				@Override
				public float terminalElevation(int x, int z, Round6Contracts.Terminal terminal, float raw) {
					return terminal == Round6Contracts.Terminal.SEA ? raw : current.terminalElevation(x, z, terminal);
				}
			};
		}

		FineCorridor.Field corridor(AdaptiveDrainage.Source domain, AdaptiveDrainage.Snapshot flow, ErosionState state,
			int from, boolean surveyedBanks) {
			if (this.state != state || this.surface == null) throw new IllegalStateException("corridor lacks its current working surface");
			var current = this.surface;
			return NativeAdaptiveCorridorSupport.create(domain, flow, from, (x, z) -> {
				long basin = current.corridorBasin(x, z);
				return basin < 0 ? null : new NativeAdaptiveCorridorSupport.Column(basin, true);
			}, (x, z) -> ground(current, domain, x, z), this.input.control, surveyedBanks);
		}

		private static double ground(AdaptiveWorkingSurface surface, AdaptiveDrainage.Source domain, double x, double z) {
			int left = (int) Math.floor(x), right = (int) Math.ceil(x);
			int top = (int) Math.floor(z), bottom = (int) Math.ceil(z);
			double a = ground(surface, domain, left, top);
			double b = left == right ? a : ground(surface, domain, right, top);
			double c = top == bottom ? a : ground(surface, domain, left, bottom);
			double d = top == bottom ? b : left == right ? c : ground(surface, domain, right, bottom);
			double sx = x - left, sz = z - top;
			return ((1.0 - sx) * a + sx * b) * (1.0 - sz) + ((1.0 - sx) * c + sx * d) * sz;
		}

		private static double ground(AdaptiveWorkingSurface surface, AdaptiveDrainage.Source domain, int x, int z) {
			var site = domain.exactSample(x, z);
			return site == null || site.kind() != AdaptiveDrainage.Kind.OWNED ? Double.NaN
				: surface.ground(x, z, site.base().elevation());
		}
	}
}
