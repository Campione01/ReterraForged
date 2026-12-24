package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeMemoryForecast.Input;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeMemoryForecast.Peak;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection.Occupancy;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegularMemoryProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan;

/** Per-island reservations on the same basis as the fixed lease checks. The live
 * projection may deduct material from that lease, never the reverse. */
final class FullModeWorkspace {
	private static final int HEIGHT_SLOTS = 16_384;
	/** Heap bytes of the pages alone when the largest height pool is full. */
	static final long HEIGHT_PAGE_BYTES = RawHeightPages.Capacity.pageBytes(HEIGHT_SLOTS);

	private FullModeWorkspace() {}

	/** Optional space left after all required grants, including any coexisting
	 * frame and arc cache. Keep history only if the whole measured pool fits. */
	static @Nullable RawHeightPages.Capacity heightPages(long heapRoom, long diskRoom, boolean measured) {
		long disk = Math.min(diskRoom, 400_000L * HeightPageCodec.SPARSE_BYTES);
		if (disk < HeightPageCodec.DENSE_BYTES) disk = 0;
		for (int slots = HEIGHT_SLOTS; slots > 0; slots /= 2) {
			for (long limit = disk; ; limit = 0) {
				var pool = new RawHeightPages.Capacity(slots, slots, 0, limit, limit == 0 ? 0 : 400_000);
				if (pool.heapBytes(false) <= heapRoom) {
					if (!measured) return pool;
					var traced = new RawHeightPages.Capacity(slots, slots, 65_536, limit, pool.directorySlots());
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
		return joinBytes(grid, workers, parameters, tileBytes, 0);
	}

	private static long joinBytes(PreparationLattice grid, int workers, ErosionParameters parameters, long tileBytes,
			long released) {
		int x = joinTiles(grid.width(), grid.spacing());
		int z = joinTiles(grid.height(), grid.spacing());
		boolean local = "local".equals(System.getProperty("rtf.fluvial.seams", "local"));
		boolean trace = Boolean.getBoolean("bench.t2Features") && Boolean.getBoolean("rtf.fluvial.publicationMetrics");
		var plan = SpillWorkspacePlan.forGrid(JOIN_STRIDE, x, z, workers, false, local, trace);
		if (!parameters.epochFlow || !parameters.uplift() || !parameters.stepSchedule.isEmpty()) {
			return plan.footprint().totalBytes();
		}
		plan = c4Join(plan, grid);
		long tiles = sharedJoinWorkers(plan, tileBytes, parameters.sediment);
		return plan.footprint().totalBytes() - tiles - sharedJoinStorage(plan, tiles, released);
	}

	/** Queue, proof and trace have their own grants. The released window can
	 * cover only the unshared worker balance, levels, forests and directory. */
	static long sharedJoinStorage(SpillWorkspacePlan plan, long tiles, long released) {
		long forests = Math.addExact(plan.oldPanels(), plan.mutable());
		long levels = Math.addExact(plan.oldLevels(), plan.newLevels());
		return Math.min(released, Math.addExact(Math.addExact(forests, levels), plan.workers() - tiles));
	}

	/** The resumed provider still funds the filtered placement tiles. Trial
	 * views have closed and shore has not opened. Only worker scratch can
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
		var flow = AdaptiveMemoryProjection.afterGraph(graph, lattice.nodes(), interior, moving, belt);
		long first = provider + graph.retainedBytes();
		long held = graph.retainedPayload() + controls + graph.initialMaterial() + 55L * lattice.nodes();
		boolean hybrid = PublicationMode.selected() == PublicationMode.HYBRID;
		long survey = NativePublicationSurvey.boundedBytes(layout, tileBytes, hybrid);
		if (hybrid) {
			// As in BlockCompositionAssembly.project, the frozen frame contains eleven ints
			// per leaf. Ignore any runs here, so the writer has at least the actual room.
			// Every consumed coordinate is owned and survives exactly once in the union.
			long room = Math.max(0L, AdaptiveFacts.aprioriEncodedBytes() - 44L * graph.leaves() - 60);
			long union = Math.min(graph.owned(), room / 47);
			survey += hybridParts(graph.frame(), layout.blocks().size(), union, union, room);
		}
		// The fixed coarse budget contains only its own unused balance.
		// Use the same complete balance even while material is suspended in a graph call.
		// A belt refresh can leave its last fixed index charge on the lease until the
		// survey handoff. Do not spend that increment twice, even after its private retirement.
		long rebound = flow.retained() + flow.corridor();
		long live = Math.addExact(69L * lattice.nodes(), graph.initialMaterial());
		long excess = Coarse.of((long) SolveBackends.BYTES_PER_NODE * lattice.nodes(), live,
			flow.validation(), true).extra();
		return new Bound(first, held, flow.working(), rebound, rebound + survey, survey, flow.replay(), flow, excess, graph);
	}

	// Shore points are owned, and FluvialReader accepts lake strips of at most eight blocks.
	// The ordinary material input stays charged by OutputBytes while the union is packed.
	private static long hybridParts(AdaptiveDrainage.Bounds frame, int side, long consumed, long union, long body) {
		int words = HybridPublication.ShoreGrid.enclosing(frame, 8, side).words();
		return HybridPublication.workspaceBytes(words) + PublicationColumns.storageBound(consumed)
			+ PublicationColumns.mergeBound(union, body);
	}

	record Stages(long initial, long sampling, long hierarchy, long flow, long proposal, long validation,
		long packing, long joins, long publication, long validationIncrement, long mandatorySurvey, Occupancy occupancy) {
		Peak peak() {
			long peak = Math.max(Math.max(initial, sampling), Math.max(hierarchy, flow));
			peak = Math.max(peak, Math.max(Math.max(proposal, validation), Math.max(Math.max(packing, joins), publication)));
			// Every cold start must pass the initial fixed check, even before sampling.
			return new Peak(peak, peak - initial);
		}
	}

	static Stages estimate(Input input) {
		var plan = input.plan();
		var lattice = plan.maximumLattice();
		long initial = plan.initialHeapBytes();
		long fixed = Math.max(plan.heapBytes(lattice.nodes()), plan.growthHeapBytes(input.lattice(), lattice));
		if (plan.profile().isFast() || input.forcing() != ErosionForcing.PRODUCTION) {
			return new Stages(initial, fixed, 0, 0, 0, 0, 0, 0, 0, 0, 0, null);
		}
		long columns = (1L + lattice.maxX() - lattice.originX()) * (1L + lattice.maxZ() - lattice.originZ());
		var limits = plan.nativeLimits(lattice, columns, input.quality().nodeBudget());
		int points = plan.descriptor().coarseLandMask().length;
		if (EvolutionEngine.regularSelected()) return regular(input, lattice, limits, points, fixed);
		var demand = occupancy(input, lattice, limits, points);
		return project(input, lattice, limits, demand, fixed);
	}

	private record Shared(long sampling, long provider) {}

	private static Shared shared(Input input, PreparationLattice lattice, NativeAdaptiveDrainage.Limits limits,
			long fixed, boolean sediment) {
		var placement = input.placement();
		long provider = NativeAdaptivePreparation.workspaceBytes(lattice, limits,
			placement.tileBytes() + placement.coastalBytes(), sediment);
		boolean climate = input.settings().runoffProfile() != RunoffProfile.LEGACY;
		long sampling = fixed + provider + NativeAdaptivePreparation.samplingPhase(lattice, limits, input.workers())
			+ (climate ? NativeAdaptivePreparation.climateWorkspace(lattice) : 0);
		if (climate) {
			var bounds = ClimateRunoffControls.ControlBounds.enclosing(lattice.originX(), lattice.originZ(),
				lattice.spacing(), lattice.width(), lattice.height());
			provider += NativeAdaptivePreparation.runoffWorkspace(lattice, 4L * bounds.width() * bounds.height());
		}
		return new Shared(sampling, provider);
	}

	// Regular routing has one resident solver grid, not the native leaf hierarchy,
	// directed arc pages and adaptive pass tables. Keep the full growth envelope.
	static Stages regular(Input input, PreparationLattice lattice, NativeAdaptiveDrainage.Limits limits,
			int points, long fixed) {
		int n = lattice.nodes(), spacing = lattice.spacing();
		var params = SolveBackends.erosion(input.settings(), input.forcing(), input.overrides(), 0, 0, input.workers(), true);
		var placement = input.placement();
		long tile = placement.tileBytes();
		var common = shared(input, lattice, limits, fixed, params.sediment);

		// Final 14/42/29: the excess over land area / cell area, expressed in
		// blocks of terminal perimeter per 256-grid sample, was 91.8/95.8/75.5.
		int step = input.plan().descriptor().coarseSpacing();
		long area = Math.min(limits.columnLimit(), (long) points * step * step);
		int land = (int) Math.min(n, Math.ceilDiv(area, (long) spacing * spacing));
		int fringe = (int) Math.min(n, Math.ceilDiv(96L * points, spacing));
		var grid = RegularMemoryProjection.estimate(lattice.width(), lattice.height(), spacing,
			input.workers(), land, fringe, params.beltPlaneMax > 0);
		long handback = fixed + common.provider() + grid.routing();
		long coarse = input.plan().coarseBytes(n);
		// At first handback the three receipts hold 73.625 B/node of loop and
		// material data plus the 69 B/node persistent bank and five packing masks.
		// The admitted stack is already inside validation. Keep the saddle and flood overlap.
		long bootstrap = grid.validation() + SaddleStorage.boundedHeapBytes(n) + AdaptiveMemoryProjection.floodBytes(n);
		long validation = handback + Math.max(0, (69L + 74 + 5) * n + bootstrap - coarse);
		long proposal = handback + grid.corridor();
		// resumeCoarse drops the transaction index before joinReference starts.
		long packing = params.epochFlow && params.uplift() ? handback + valleyEstimate(spacing) : 0;
		// The coarse estimate already contains the transaction and flood.
		// They close before joins. Start estimates their share here; only the
		// measured final proposal can establish it for the actual grant.
		// Wide inputs have no staged network handoff, but still reserve rills
		// until the publication solve returns and the planner starts.
		long released = limits.columnLimit() > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT
			? input.plan().rillWorkspace(n)
			: Math.min(coarse, AdaptiveMemoryProjection.rollbackArrays(n) + AdaptiveMemoryProjection.floodBytes(n));
		long joins = handback + joinBytes(lattice, input.workers(), params, tile, released);

		// The 3 products contain one exact row per 163..213 owned blocks.
		// Include placement neighbours, two live tables, and one mandatory renderer.
		long rows = Math.ceilDiv(area, 160);
		long consumed = Math.min(area, 2 * rows);
		long tiles = Math.min(consumed, Math.ceilDiv(rows, 768));
		boolean hybrid = PublicationMode.selected() == PublicationMode.HYBRID;
		long survey = NativePublicationSurvey.requiredBytes(placement.layout(), tile, tiles, consumed, 0,
			BlockCompositionAssembly.dryBufferBytes(), hybrid);
		if (hybrid) {
			long added = Math.min(area - rows, consumed);
			survey += hybridParts(NativeAdaptiveDrainage.frame(lattice, limits), placement.layout().blocks().size(),
				consumed, rows + added, 71 * rows + 47 * added);
		}
		// The coarse bank is released at exact handoff. Retain the input and
		// permanent columns (69), material after topology retirement (37), and
		// the frozen raster and reference columns (16). The original table
		// overlaps its union writer. Extra lanes and replay are discretionary.
		long publication = handback - coarse + (69L + 37 + 16) * n
			+ PublicationColumns.mergeBound(rows, 100 * rows) + survey;
		return new Stages(input.plan().initialHeapBytes(), common.sampling(), 0, handback, proposal, validation,
			packing, joins, publication, bootstrap, survey, null);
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
			survey += hybridParts(frame, placement.layout().blocks().size(), exact, exact + added, 71 * exact + 47 * added);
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
