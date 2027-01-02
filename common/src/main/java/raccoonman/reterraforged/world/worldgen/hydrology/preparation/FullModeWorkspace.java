package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeMemoryForecast.Input;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeMemoryForecast.Peak;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection.Occupancy;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolverColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan;

/** Per-island reservations on the same basis as the fixed lease checks. The live
 * projection may deduct material from that lease, never the reverse. */
final class FullModeWorkspace {
	private static final int HEIGHT_SLOTS = 16_384;
	/** Heap bytes of the pages alone when the largest height pool is full. */
	static final long HEIGHT_PAGE_BYTES = RawHeightPages.Capacity.pageBytes(HEIGHT_SLOTS);

	/** Pages that the directory of the height file can name. The file's least size holds as many sparse ones. */
	private static final int HEIGHT_DIRECTORY = 400_000;
	/** On a landmass of 1,000 km² the file then still has nine in ten of the evicted heights that are asked for again. */
	private static final long AMPLE_HEIGHT_FILE_BYTES = 512L << 20;

	/** Of the land of a QUICK solve, one node of so many lies in a lake. A step that meets more counts them and asks. */
	private static final int QUICK_LAKES_SHARE = 32;

	private FullModeWorkspace() {}

	/** Optional space left after all required grants, including any coexisting
	 * frame and arc cache. Keep history only if the whole measured pool fits. */
	static @Nullable RawHeightPages.Capacity heightPages(long heapRoom, long diskRoom, boolean measured) {
		long disk = Math.min(diskRoom, (long) HEIGHT_DIRECTORY * HeightPageCodec.SPARSE_BYTES);
		if (disk < HeightPageCodec.DENSE_BYTES) disk = 0;
		for (int slots = HEIGHT_SLOTS; slots > 0; slots /= 2) {
			for (long limit = disk; ; limit = 0) {
				long ample = limit == 0 ? 0 : Math.max(limit, Math.min(diskRoom, AMPLE_HEIGHT_FILE_BYTES));
				var pool = new RawHeightPages.Capacity(slots, slots, 0, limit, ample, limit == 0 ? 0 : HEIGHT_DIRECTORY);
				if (pool.heapBytes(false) <= heapRoom) {
					if (!measured) return pool;
					var traced = new RawHeightPages.Capacity(slots, slots, 65_536, limit, ample, pool.directorySlots());
					return traced.heapBytes(true) <= heapRoom ? traced : pool;
				}
				if (limit == 0) break;
			}
		}
		return null;
	}

	/** Payload, not an object bound. Count actual active plus idle instances.
	 * Debit only uncovered bytes against an existing renderer grant. */
	static long filterExtra(int side, int drops, int batches, int building, long overhead, long covered) {
		if (side < 1 || drops < 0 || batches < 0 || building < 0 || building > drops || covered < 0) {
			throw new IllegalArgumentException("Invalid renderer counts");
		}
		if (overhead < 0) return IslandPeak.UNKNOWN;
		long packed = Math.addExact(Math.multiplyExact(17L, (long) side * side), side + 10_440L);
		long total = Math.addExact(Math.multiplyExact(packed, drops), 73_600L * batches);
		total = Math.addExact(total, Math.addExact(392L * building, overhead));
		return Math.max(0L, total - covered);
	}

	/** Copy and sampling are serial. Climate apron slots are already inside
	 * the later driver allowance. The coarse envelope can cover both peaks. */
	static long groundExtra(long oldNodes, long newNodes, int slots, boolean aligned, long overhead, long coarse) {
		if (oldNodes < 0 || newNodes < 0 || slots < 0 || coarse < 0) throw new IllegalArgumentException("Invalid grid");
		if (overhead < 0) return IslandPeak.UNKNOWN;
		long growth = Math.multiplyExact(13L, Math.addExact(oldNodes, newNodes));
		long sampling = Math.addExact(Math.multiplyExact(13L, newNodes),
			Math.addExact((aligned ? 77_184L : 253_061L) * slots, overhead));
		return Math.max(0L, Math.max(growth, sampling) - coarse);
	}

	// StitchedJoinInputs.extent includes one extra column on both sides.
	// The low edge therefore starts in tile -1 relative to the lattice origin.
	static final int JOIN_STRIDE = 512;

	static long joinBytes(PreparationLattice grid, int workers, ErosionParameters parameters, long tileBytes) {
		int x = joinTiles(grid.width(), grid.spacing());
		int z = joinTiles(grid.height(), grid.spacing());
		var plan = SpillWorkspacePlan.forGrid(JOIN_STRIDE, x, z, workers, false, localJoins(), tracedJoins());
		if (!sharesJoins(parameters)) return plan.footprint().totalBytes();
		plan = c4Join(plan, grid);
		return plan.footprint().totalBytes() - sharedJoinWorkers(plan, tileBytes, parameters.sediment);
	}

	/**
	 * What the joins add to the window of the network behind the last epoch when one of {@code share} panels differs, with one worker.
	 *
	 * @param bank bytes of that window that nobody uses at that time
	 */
	static long expectedJoinBytes(PreparationLattice grid, int workers, ErosionParameters parameters, long tileBytes, int share, long bank) {
		int x = joinTiles(grid.width(), grid.spacing());
		int z = joinTiles(grid.height(), grid.spacing());
		// Without the local proof every panel is read.
		if (!localJoins()) return joinBytes(grid, workers, parameters, tileBytes);
		var plan = SpillWorkspacePlan.locally(JOIN_STRIDE, x, z, workers, Math.ceilDiv(Math.multiplyExact(x, z), share), tracedJoins());
		if (!sharesJoins(parameters)) return plan.footprint().totalBytes();
		long tiles = sharedJoinWorkers(plan, tileBytes, parameters.sediment);
		return plan.footprint().totalBytes() - tiles - sharedJoinStorage(plan, tiles, bank);
	}

	private static boolean localJoins() { return "local".equals(System.getProperty("rtf.fluvial.seams", "local")); }

	private static boolean tracedJoins() {
		return Boolean.getBoolean("bench.t2Features") && Boolean.getBoolean("rtf.fluvial.publicationMetrics");
	}

	private static boolean sharesJoins(ErosionParameters parameters) {
		return parameters.epochFlow && parameters.uplift() && parameters.stepSchedule.isEmpty();
	}

	/** Queue, proof and trace have their own grants. The released window can
	 * cover only the unshared worker balance, levels, forests and directory. */
	static long sharedJoinStorage(SpillWorkspacePlan plan, long tiles, long released) {
		long forests = Math.addExact(plan.oldPanels(), plan.mutable());
		long levels = Math.addExact(plan.oldLevels(), plan.newLevels());
		return Math.min(released, Math.addExact(Math.addExact(forests, levels), plan.workers() - tiles));
	}

	/** The resumed provider still funds the filtered placement tiles. Trial
	 * views have closed and the final survey has not opened. Only worker scratch can
	 * share this window. Coastal support and retained output remain live. */
	static long sharedJoinWorkers(SpillWorkspacePlan plan, long tileBytes, boolean sediment) {
		return Math.min(plan.workers(), Math.multiplyExact(tileBytes, sediment ? 2L : 1L));
	}

	private static int joinTiles(int nodes, int spacing) {
		return Math.toIntExact((1L + (long) nodes * spacing) / JOIN_STRIDE + 2);
	}

	// Build, probe and recovery submit at most one task per distinct panel
	// per batch. Proof slots, unlike scratch and raw frames, are eager.
	static SpillWorkspacePlan c4Join(SpillWorkspacePlan plan, PreparationLattice grid) {
		int x = joinTiles(grid.width(), grid.spacing());
		int z = joinTiles(grid.height(), grid.spacing());
		var full = c4Join(plan, JOIN_STRIDE);
		var limit = SpillWorkspacePlan.forGrid(JOIN_STRIDE, x, z, Math.multiplyExact(x, z), false, false, false);
		if (limit.oldPanels() != plan.oldPanels() || limit.workers() >= plan.workers()) return full;
		long workers = c4Join(limit, JOIN_STRIDE).workers();
		return new SpillWorkspacePlan(full.oldLevels(), full.newLevels(), full.oldPanels(), full.mutable(),
			workers, full.queue(), full.proof(), full.trace());
	}

	/** Only for native C4 with typed treads and no raise-cap route walk.
	 * The generic F10 plan also funds eight route panels. Keep both complete
	 * forests even when a previous certification read very few panels. */
	static SpillWorkspacePlan c4Join(SpillWorkspacePlan plan, int stride) {
		long cells = Math.multiplyExact(stride + 1L, stride + 1L);
		long panel = 256 + 6 * BlockCompositionAssembly.Lease.array(Math.multiplyExact(4, cells))
			+ 2 * BlockCompositionAssembly.Lease.array(cells);
		long workers = Math.subtractExact(plan.workers(), Math.multiplyExact(8, panel));
		if (workers <= 0) throw new IllegalArgumentException("Missing join workers");
		return new SpillWorkspacePlan(plan.oldLevels(), plan.newLevels(), plan.oldPanels(), plan.mutable(),
			workers, plan.queue(), plan.proof(), plan.trace());
	}

	/** Two panel forests. A shared heap is legal only after the previous
	 * search drains. Directories, retained old panels, workers and I/O are extra. */
	static long spillBytes(long panels, long ports, boolean parallel, boolean parents, boolean separateKeys, long extra) {
		if (panels < 0 || ports < 0 || extra < 0) return IslandPeak.UNKNOWN;
		int perPort = (parents ? 40 : parallel ? 24 : 16) + (separateKeys ? 8 : 0);
		return Math.addExact(extra, Math.addExact(Math.multiplyExact(81_920L, panels), Math.multiplyExact(perPort, ports)));
	}

	/** The lane capacity excludes the cursor. A wide pass can reuse normal
	 * scratch only after the workers and their readers have drained. */
	static long dryBytes(long shared, int lanes, long normal, long wide, long cursor, boolean drained) {
		if (shared < 0 || lanes < 1 || normal < 0 || wide < 0 || cursor <= 0) return IslandPeak.UNKNOWN;
		long batch = Math.multiplyExact(lanes, Math.addExact(normal, cursor));
		long expanded = Math.addExact(wide, cursor);
		return Math.addExact(shared, drained ? Math.max(batch, expanded) : Math.addExact(batch, expanded));
	}

	// ValleyGradeProjection.Workspace.LIMIT and Memo.MAX_BYTES. Both packs
	// share the memo and release their pages before the exact survey starts.
	// The number of connected panels is unknown before the first routing.
	private static final long PAGE = 1L << 20;
	private static final long VALLEY_MEMO = 32 * PAGE;
	private static final long VALLEY_LIMIT = 384 * PAGE;
	static final long VALLEY_PACK_BYTES = VALLEY_LIMIT + VALLEY_MEMO;

	// Start advice models one expanding component, not the hard ceiling for
	// every island. The proof keeps the ceiling; every actual extra page still
	// goes through the island lease. Mirror ValleySection and ValleyComponent.
	static long valleyEstimate(int spacing) {
		long side = Math.max(16L * spacing, Math.min(48L * spacing, 768L)) + 1;
		long workspace = 32768 + 1024 + 16 * side * side + PAGE;
		// Coarse and exact tile caches, the inner rim and retained dense windows.
		workspace += 2048 + 512L * (256 * 8 + 64 + 8);
		workspace += 2048 + 4096L * (256 * 12 + 64 + 8);
		long rim = 2 * Math.min(4L * spacing, 384) + 1;
		workspace += 2048 + 32 * rim * rim + 40 * PAGE;
		// At each radius a 17-byte window and a shared 20-byte flood per cell.
		for (long radius = Math.min(12L * spacing, 384); ; radius = Math.min(384, radius * 2)) {
			long edge = 2 * radius + 1;
			workspace += 2048 + (17 + 20) * edge * edge;
			if (radius == 384) break;
		}
		return VALLEY_MEMO + Math.min(VALLEY_LIMIT, Math.ceilDiv(workspace, PAGE) * PAGE);
	}

	/** Static coverage and the current pending projection use the same coarse balance.
	 * Rills occupy a separate bank and cannot hide excess material or validation. */
	record Coarse(long capacity, long extra, long deferred, long liveLimit) {
		static Coarse of(long budget, long resident, long increment, boolean staged) {
			long need = Math.addExact(resident, increment);
			long capacity = Math.max(budget, need);
			return new Coarse(capacity, capacity - budget, staged ? capacity - need : 0L, increment);
		}
	}

	record Bound(long first, long held, long working, long index, long publication, long survey, long replay,
		AdaptiveMemoryProjection.Bound flow, long extraValidation, AdaptiveDrainage.GraphSize graph) {
		Bound(long first, long held, long working, long index, long publication, long survey, long replay,
				AdaptiveMemoryProjection.Bound flow, long extraValidation) {
			this(first, held, working, index, publication, survey, replay, flow, extraValidation, null);
		}
		Bound(long first, long held, long working, long index, long publication, long survey, long replay,
				AdaptiveMemoryProjection.Bound flow) {
			this(first, held, working, index, publication, survey, replay, flow, 0);
		}
		long increment() {
			return Math.max(this.working, Math.max(Math.addExact(this.index, this.extraValidation), this.publication));
		}
	}

	/** Exact graph handoff. The compiled totals include the live backing and codec.
	 * No disk estimate from the Start advice enters a binding decision. */
	static Bound bound(AdaptiveDrainage.GraphSize graph, PreparationLattice lattice, long provider, long controls,
		NativeAdaptivePlacementBase.Layout layout, long tileBytes, boolean moving, boolean belt) {
		int interior = (lattice.width() - 2) * (lattice.height() - 2);
		// The graph of the regular engine has a node for each lattice node that drains or takes drainage.
		int reach = EvolutionEngine.regularSelected() ? graph.active() : lattice.nodes();
		var flow = AdaptiveMemoryProjection.afterGraph(graph, lattice.nodes(), reach, interior, moving, belt);
		long first = provider + graph.retainedBytes();
		long held = graph.retainedPayload() + controls + graph.initialMaterial() + (long) SolverColumns.SETTLED * lattice.nodes();
		boolean hybrid = PublicationMode.selected() == PublicationMode.HYBRID;
		long survey = NativePublicationSurvey.boundedBytes(layout, tileBytes, hybrid);
		if (hybrid) {
			// As in BlockCompositionAssembly.project, the frozen frame contains eleven ints
			// per leaf. Ignore any runs here, so the writer has at least the actual room.
			// Every consumed coordinate is owned and survives exactly once in the union.
			long room = Math.max(0L, AdaptiveFacts.aprioriEncodedBytes() - 44L * graph.leaves() - 60);
			long union = Math.min(graph.owned(), room / 47);
			survey += hybridParts(layout.blocks().size(), union, union, room);
		}
		// The fixed coarse budget contains only its own unused balance.
		// Use the same complete balance even while material is suspended in a graph call.
		// A belt refresh can leave its last fixed index charge on the lease until the
		// survey handoff. Do not spend that increment twice, even after its private retirement.
		long rebound = flow.retained() + flow.corridor();
		long live = Math.addExact((long) (SolverColumns.INPUT + SolverColumns.SETTLED) * lattice.nodes(), graph.initialMaterial());
		// Epochs that are counted ask for all of this themselves.
		long excess = EvolutionEngine.regularSelected() ? 0L : Coarse.of((long) SolveBackends.BYTES_PER_NODE * lattice.nodes(), live,
			flow.validation(), true).extra();
		return new Bound(first, held, flow.working(), rebound, rebound + survey, survey, flow.replay(), flow, excess, graph);
	}

	// The ordinary material input stays charged by OutputBytes while the union is packed.
	private static long hybridParts(int side, long consumed, long union, long body) {
		return hybridBytes(side) + PublicationColumns.storageBound(consumed) + PublicationColumns.mergeBound(union, body);
	}

	/** What the hybrid survey has beside its pages and tables, for tiles of {@code side} blocks. */
	static long hybridBytes(int side) {
		return HybridPublication.workspaceBytes() + (CourseRules.enabled() ? CoastColumns.bytes(side) : 0);
	}

	record Stages(long initial, long sampling, long hierarchy, long flow, long proposal, long validation,
		long packing, long joins, long publication, long validationIncrement, long mandatorySurvey, Occupancy occupancy) {
		Peak peak() {
			long peak = Math.max(Math.max(initial, sampling), Math.max(hierarchy, flow));
			peak = Math.max(peak, Math.max(Math.max(proposal, validation), Math.max(Math.max(packing, joins), publication)));
			// Every cold start must pass the initial fixed check, even before sampling. Only a FULL solve of production names a routing.
			return new Peak(peak, peak - initial, this.flow == 0L ? peak : Math.max(initial, this.flow));
		}
	}

	static Stages estimate(Input input) {
		var plan = input.plan();
		var lattice = plan.maximumLattice();
		long initial = plan.initialHeapBytes();
		long fixed = Math.max(plan.heapBytes(lattice.nodes()), plan.growthHeapBytes(input.lattice(), lattice));
		if (plan.profile().isFast()) return new Stages(initial, Math.max(fixed, quick(input, lattice)), 0, 0, 0, 0, 0, 0, 0, 0, 0, null);
		if (input.forcing() != ErosionForcing.PRODUCTION) return new Stages(initial, fixed, 0, 0, 0, 0, 0, 0, 0, 0, 0, null);
		long columns = (1L + lattice.maxX() - lattice.originX()) * (1L + lattice.maxZ() - lattice.originZ());
		var limits = plan.nativeLimits(lattice, columns, input.quality().nodeBudget());
		if (EvolutionEngine.regularSelected()) {
			return RegularForecast.stages(input, lattice, limits, LandCounts.of(plan.descriptor(), lattice, limits.profile()), fixed);
		}
		var demand = occupancy(input, lattice, limits, plan.descriptor().coarseLandMask().length);
		return project(input, lattice, limits, demand, fixed);
	}

	/** The largest request of a QUICK solve on this lattice, with the land that the mask promises. */
	static long quick(Input input, PreparationLattice lattice) {
		var plan = input.plan();
		int nodes = lattice.nodes(), land = LandCounts.reach(plan.descriptor(), lattice);
		long solve = FastPreparation.peakBytes(nodes, land, land / QUICK_LAKES_SHARE, input.settings().valleyWidth(), lattice.spacing(),
			input.regions());
		return plan.heapBytes(nodes) - plan.coarseBytes(nodes) + solve
			+ (input.settings().runoffProfile() == RunoffProfile.LEGACY ? 0L : NativeAdaptivePreparation.climateWorkspace(lattice));
	}

	/** The stage of the sampling as a whole, and what the graph of a solve is built from as long as its coverage is not counted. */
	record Shared(long sampling, long provider) {}

	static Shared shared(Input input, PreparationLattice lattice, NativeAdaptiveDrainage.Limits limits,
			long fixed, boolean sediment) {
		var placement = input.placement();
		long provider = NativeAdaptivePreparation.workspaceBytes(lattice, limits, placement.tileBytes(), placement.coastalBytes(), sediment);
		boolean climate = input.settings().runoffProfile() != RunoffProfile.LEGACY;
		long sampling = fixed + provider + NativeAdaptivePreparation.samplingPhase(lattice, limits, input.workers())
			+ (climate ? NativeAdaptivePreparation.climateWorkspace(lattice) : 0);
		if (climate) {
			var bounds = ClimateRunoffControls.ControlBounds.enclosing(lattice.originX(), lattice.originZ(),
				lattice.spacing(), lattice.width(), lattice.height());
			provider += NativeAdaptivePreparation.runoffWorkspace(lattice, 4L * bounds.width() * bounds.height(), input.regions());
		}
		return new Shared(sampling, provider);
	}

	static Stages project(Input input, PreparationLattice lattice, NativeAdaptiveDrainage.Limits limits,
		Occupancy demand, long fixed) {
		int nodes = lattice.nodes();
		var parameters = SolveBackends.erosion(input.settings(), input.forcing(), input.overrides(), 0, 0, input.workers(), true);
		var placement = input.placement();
		long tile = placement.tileBytes();
		var common = shared(input, lattice, limits, fixed, parameters.sediment);
		long provider = common.provider();
		boolean wide = limits.columnLimit() > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT;
		int page = AdaptiveMemoryProjection.pageSize(demand.leaves());
		boolean backed = demand.leaves() >= NativeAdaptiveArcStorage.MIN_LEAVES;
		long frames = wide ? TerrainScratch.ROOT_BYTES / 2 : TerrainScratch.ISLAND_BYTES;
		long pages = backed ? NativeAdaptiveArcStorage.backedPages(page, TerrainScratch.ROOT_BYTES - frames) : 0;
		var frame = NativeAdaptiveDrainage.frame(lattice, limits);
		var graph = AdaptiveMemoryProjection.project(frame, limits.profile(),
			limits.initialNodeLimit(), limits.nodeLimit(), nodes, demand, pages, backed ? NativeAdaptiveArcStorage.workspaceBytes(page) : 0,
			parameters.beltPlaneMax > 0 ? 0 : nodes);
		long coarse = input.plan().coarseBytes(nodes);
		long suspended = fixed + provider - coarse - tile * (parameters.sediment ? 2 : 1)
			+ AdaptiveMemoryProjection.suspendedMaterial(nodes, parameters, wide, coarse);
		long handback = fixed + provider + graph.retained();
		// The validation and pit increment consumes the already reserved coarse balance.
		// A second material solve and a Q4 restart run serially with the previous flow released.
		long active = demand.active();
		long exact = Math.min(limits.columnLimit(), Math.ceilDiv(2 * active, 3));
		long plannedTiles = Math.min(exact, Math.ceilDiv(active, 1024L));
		boolean hybrid = PublicationMode.selected() == PublicationMode.HYBRID;
		long survey = NativePublicationSurvey.requiredBytes(placement.layout(), tile, plannedTiles, exact,
			graph.replay(), BlockCompositionAssembly.dryBufferBytes(), hybrid);
		if (hybrid) {
			// Start has no material rows yet. Model one section row (47 + 24 bytes)
			// and one additional plain placement per estimated exact site. The binding
			// projection above uses the complete frame allowance for all spans instead.
			long added = Math.min(exact, limits.columnLimit() - exact);
			survey += hybridParts(placement.layout().blocks().size(), exact, exact + added, 71 * exact + 47 * added);
		}
		// The most recent belt index survives validation and still overlaps both packing passes.
		long indexed = Math.addExact(handback, graph.corridor());
		long packing = parameters.epochFlow && parameters.uplift() ? Math.addExact(indexed, valleyEstimate(lattice.spacing())) : 0;
		return new Stages(input.plan().initialHeapBytes(), common.sampling(), suspended + graph.hierarchy(),
			suspended + graph.solving(), handback, indexed, packing, indexed + joinBytes(lattice, input.workers(), parameters, tile), handback + survey,
			graph.validation(), survey, demand);
	}

	// The known land mask is sampled at the identity spacing. A coarse count describes
	// occupancy, not the terrain-dependent answer to a block-level pass proof.
	static Occupancy occupancy(Input input, PreparationLattice lattice, NativeAdaptiveDrainage.Limits limits, int landPoints) {
		var identity = input.plan().descriptor();
		long land = Math.min(limits.columnLimit(), (long) landPoints
			* identity.coarseSpacing() * identity.coarseSpacing());
		var profile = limits.profile();
		long roots = NativeAdaptivePreparation.tierCells(lattice, profile.coarse());
		long area = Math.ceilDiv(land, (long) profile.thalweg() * profile.thalweg());
		long cells = Math.max(roots, area);
		long bound = Math.min(limits.columnLimit(), limits.nodeLimit());
		// BALANCED native receipts: 1.35–1.36 leaves per equivalent land cell,
		// including clipped and terminal supports. Include the coarse root fringe.
		int leaves = (int) Math.min(bound, roots + Math.ceilDiv(3 * cells, 2));
		int active = (int) Math.min(leaves, roots + Math.ceilDiv(9 * cells, 8));
		int visits = (int) Math.min(limits.nodeLimit(), leaves + roots + NativeAdaptivePreparation.tierCells(lattice, profile.middle())
			+ NativeAdaptivePreparation.tierCells(lattice, profile.thalweg()));
		int edges = (int) Math.min(Integer.MAX_VALUE - 8L, 8 * cells);
		int ports = Math.ceilDiv(active, 4);
		// Native terminals have exactly +0.0 runoff. Other sources supply exceptional
		// terminal pages explicitly. Budget unshared pass values even in the packed path.
		long density = input.settings().round6().densityTicks();
		return new Occupancy(visits, leaves, active, edges, ports, Math.ceilDiv(active, 32), edges, ports, 0,
			Math.ceilDiv(density * active, 6400L), Math.ceilDiv(density * active, 200L));
	}
}
