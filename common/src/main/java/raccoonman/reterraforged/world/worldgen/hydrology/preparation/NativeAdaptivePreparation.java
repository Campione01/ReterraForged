package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.FluvialStageKeys;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveCorridorPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveEpochInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveWorkingSurface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FineCorridor;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceMaterial;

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
	private final @Nullable TerrainScratch scratch;
	private @Nullable NativeAdaptiveTerrain terrain;
	private @Nullable NativeAdaptiveDrainage domain;
	private PublicationMemory publicationMemory = bytes -> false;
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
		this.limits = limits;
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
		return workspaceBytes(this.lattice, this.limits, NativeAdaptivePlacementBase.workspaceBytes(this.context, this.placementLayout),
			input.erosion.sediment);
	}

	static long workspaceBytes(PreparationLattice lattice, NativeAdaptiveDrainage.Limits limits, long placement, boolean sediment) {
		long views = sediment ? Math.multiplyExact(2L, placement) : placement;
		long workspace = Math.addExact(NativeAdaptiveDrainage.estimatedBytes(lattice, limits, false),
			Math.addExact(NativeAdaptiveDriverControls.workspaceBytes(lattice), views));
		return Math.addExact(workspace, (long) lattice.nodes() * Float.BYTES);
	}

	static long runoffWorkspace(PreparationLattice lattice, long climateControls) {
		// The producer's filter rows have drained. A Q4 retry reuses the immutable controls.
		return climateControls == 0 ? 0 : climateControls + (long) lattice.nodes() * Float.BYTES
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
		long workspace = this.workspaceBytes(input) + runoffWorkspace(this.lattice, climateControls);
		var terrain = this.terrain = new NativeAdaptiveTerrain(this.context.generator.getHeightmap(), this.descriptor, this.owner,
			input.control, input.erosion.threads, input.threadFactory, this.scratch);
		var controls = NativeAdaptiveDriverControls.build(this.lattice, terrain, this.worldSeed, this.presetFingerprint, input.control);
		var prepared = input.withDriverControls(controls);
		var working = new EpochProjection(prepared, this.limits.columnLimit());
		long tiles = NativeAdaptivePlacementBase.tileWorkspaceBytes(this.context, this.placementLayout) * (input.erosion.sediment ? 2L : 1L);
		var graph = graphWorkspace(this.reserveGraph, tiles, climateControls + NativeAdaptiveDriverControls.retainedFloatBytes(this.lattice),
			() -> input.climateRunoff != null && working.state != null && working.state.runoff != working.state.rain
				? (long) Float.BYTES * working.state.runoff.length : 0L,
			working::residentMaterial, validating -> working.deferredBytes(tiles, this.rillWorkspace, validating));
		var layout = NativeAdaptiveDrainage.create(prepared, this.lattice, terrain, this.limits,
			NativeAdaptiveDrainage.sampledTerminals(prepared, this.lattice), working, null, null, workspace, graph);
		var domain = this.domain = (NativeAdaptiveDrainage) layout.domain().source();
		domain.useArcScratch(this.scratch);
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
		var adaptive = new AdaptiveEpochInput(layout.domainKey(), layout.domain(), layout.surface(), corridors, layout.channelArea(),
			(reader, state, control) -> this.shore(reader, state, domain, control),
			(form, state, control) -> {
				// Publication no longer needs the proposal. A possible Q4 retry still needs
				// the certified raw boundaries and the original immutable arc pages.
				working.release();
				if (!prepared.erosion.sediment) domain.clearBaseProofs();
				return this.finish(form, state, domain, control);
			});
		var configured = prepared.withAdaptiveEpoch(adaptive);
		this.publicationMemory.erosion(prepared.erosion, this.placementLayout.blocks().total());
		if (!configured.erosion.sediment) return configured;
		var gate = new NativeQ4Placement(this.context.levels, false, this.publicationMemory::q4Bytes);
		if (this.prices != null) gate.pricing(this.prices::event);
		int apron = this.placementLayout.blocks().total();
		return configured.withQ4Placement(gate, (reader, epochWindow, control) ->
			this.q4Placement(reader, domain, epochWindow, control), apron, new HydrologyInput.Q4Retry() {
				@Override public void run() {
					working.release();
					publicationMemory.discardAttempt();
				}
				@Override public void close() {
					working.release();
					domain.clearBaseProofs();
				}
			});
	}

	static AdaptiveDrainage.StagedAdmission graphWorkspace(GraphBudget target, long placementTiles,
		long retainedControls, LongSupplier sampledRunoff, LongSupplier residentMaterial, java.util.function.ToLongFunction<Boolean> deferred) {
		// Filtered tile views close before the synchronous graph calls. Restore their full
		// allowance before handing control back to the material/placement solver.
		return (total, resident, material, allocation, increment, index) -> {
			boolean resume = allocation == AdaptiveDrainage.Allocation.RESUME;
			target.admit(resume ? total : total - placementTiles, resident + retainedControls + sampledRunoff.getAsLong(),
				material + (resume ? residentMaterial.getAsLong() : 0L), allocation,
				resume ? deferred.applyAsLong(increment != Long.MAX_VALUE) : 0L, increment, index);
		};
	}

	@Override
	public void close() {
		try (var trace = this.prices) {
			if (this.domain != null) this.domain.releaseArcStorage();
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
		return FluvialStageKeys.filteredOwnerBase(terrain, owner, this.placementLayout.blocks().size(), this.placementLayout.borderChunks());
	}

	private LakeShoreRefinement shore(FluvialReader reader, ErosionState state, AdaptiveDrainage.Source domain, SolveControl control) {
		if (PublicationMode.selected() == PublicationMode.HYBRID) {
			try (var exact = this.publication(reader, domain, control, "SHORE_BATCH")) {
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
		try (var reader = FluvialReader.open(form, BlockCompositionAssembly.Lease.of(this.publicationMemory));
			 var exact = this.publication(reader, domain, control, "FINAL")) {
			// The four retired topology columns cannot overlap another topology until
			// after close. Drop this credit with the held layers before a possible Q4 retry.
			exact.retainedMaterial(ErosionSolver.publicationMaterial(state));
			if (PublicationMode.selected() == PublicationMode.HYBRID) exact.enableHybrid(this.context, reader);
			var composed = BlockCompositionAssembly.compile(form, state, exact, quantizer, control);
			composed.reportSafety(state, control);
			if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
				System.err.println("RTF_FACTS columns=" + composed.facts().columns().size() + " shortfalls="
					+ composed.safetyShortfalls() + " retainedGroups=" + composed.safetyFallbackGroups()
					+ " retainedColumns=" + composed.safetyFallbackColumns());
			}
			exact.stage("MATERIAL");
			var facts = exact.descriptions(composed.facts(), quantizer);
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
			form.withBlockFacts(facts);
			BlockCompositionAssembly.settle(composed, state);
			return facts;
		}
	}

	private NativePublicationSurvey publication(FluvialReader reader, AdaptiveDrainage.Source domain, SolveControl control,
			String view) {
		return new NativePublicationSurvey(this.context, this.placementOverlay(reader), this.placementLayout, domain,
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
		var view = NativeQ4Placement.view(this.context.generator.getHeightmap(), placement, reader, baseline);
		if (timing == null) return view;
		var trace = PublicationMode.selected() == PublicationMode.HYBRID
			? new ExactDemand(BlockCompositionAssembly.Lease.of(this.publicationMemory), "Q4", this.placementLayout.blocks(), timing)
			: null;
		placement.observe(trace);
		return new Q4PlacementGate.FilteredBase() {
			@Override public double height(int x, int z) { return view.height(x, z); }
			@Override public boolean sample(int x, int z, BlockSample out) { return view.sample(x, z, out); }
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
		private final long packingMasks;
		private final long graphOnlyProofBytes;
		private ErosionState state;
		private AdaptiveWorkingSurface surface;
		private Round6Contracts.Topology previousTopology;

		EpochProjection(HydrologyInput input, long columns) {
			this.input = input;
			// HydrologySolver already reports these arrays on wide frames. The same four
			// packing masks and optional rock bytes stay reachable on ordinary native frames.
			var p = input.erosion;
			this.packingMasks = columns > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT ? 0L
				: (4L + (p.hillslopeRhoMax > 0 ? 1 : 0)) * input.nodeKind.length;
			this.graphOnlyProofBytes = NativeAdaptiveDrainage.proofBudget(columns) / 2;
		}

		long deferredBytes(long placementTiles, long rillWorkspace, boolean validating) {
			if (this.packingMasks == 0) return 0;
			// The next Proposal creates its sample directory before graph admission. Keep its
			// entire half-budget. The changed-proof cache grows only inside an admitted graph.
			// Validation includes its own pit estimate. Rills cannot start until network
			// admission, when their workspace and placement tiles are mutually exclusive.
			boolean terminal = !validating && this.previousTopology != null
				&& this.previousTopology.key().epoch() == this.input.erosion.steps;
			return this.graphOnlyProofBytes + (terminal ? Math.min(placementTiles, rillWorkspace) : rillWorkspace);
		}

		// The solver supplies the actual transaction bank at validation and proposal boundaries.
		long residentMaterial() {
			if (this.packingMasks == 0 || this.state == null) return this.packingMasks;
			return this.packingMasks + (this.state.bandBase == null ? 0 : this.state.bandBase.length);
		}

		void release() {
			// The surface owns the rejected epoch's topology, including its large material and Flow arrays.
			this.surface = null;
			this.state = null;
			this.previousTopology = null;
		}

		@Override
		public NativeAdaptiveDrainage.WorkingSurface bind(ErosionState state, Round6Contracts.Topology topology) {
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
