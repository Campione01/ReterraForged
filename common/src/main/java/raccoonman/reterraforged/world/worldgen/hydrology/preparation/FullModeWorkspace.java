package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeMemoryForecast.Input;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeMemoryForecast.Peak;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection.Occupancy;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

/** Per-island reservations on the same basis as the fixed lease checks. The live
 * projection may deduct material from that lease, never the reverse. */
final class FullModeWorkspace {
	private FullModeWorkspace() {}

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
		long survey = NativePublicationSurvey.boundedBytes(layout, tileBytes);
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

	record Stages(long initial, long sampling, long hierarchy, long flow, long proposal, long validation,
		long publication, long validationIncrement, long mandatorySurvey, Occupancy occupancy) {
		Peak peak() {
			long peak = Math.max(Math.max(initial, sampling), Math.max(hierarchy, flow));
			peak = Math.max(peak, Math.max(Math.max(proposal, validation), publication));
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
			return new Stages(initial, fixed, 0, 0, 0, 0, 0, 0, 0, null);
		}
		long columns = (1L + lattice.maxX() - lattice.originX()) * (1L + lattice.maxZ() - lattice.originZ());
		var limits = plan.nativeLimits(lattice, columns, input.quality().nodeBudget());
		var demand = occupancy(input, lattice, limits, plan.descriptor().coarseLandMask().length);
		return project(input, lattice, limits, demand, fixed);
	}

	static Stages project(Input input, PreparationLattice lattice, NativeAdaptiveDrainage.Limits limits,
		Occupancy demand, long fixed) {
		int nodes = lattice.nodes();
		var parameters = SolveBackends.erosion(input.settings(), input.forcing(), input.overrides(), 0, 0, input.workers(), true);
		var placement = input.placement();
		long tile = placement.tileBytes(), single = tile + placement.coastalBytes();
		long provider = NativeAdaptivePreparation.workspaceBytes(lattice, limits, single, parameters.sediment);
		boolean climate = input.settings().runoffProfile() != RunoffProfile.LEGACY;
		long sampling = fixed + provider + NativeAdaptivePreparation.samplingPhase(lattice, limits, input.workers())
			+ (climate ? NativeAdaptivePreparation.climateWorkspace(lattice) : 0);
		if (climate) {
			var controls = ClimateRunoffControls.ControlBounds.enclosing(lattice.originX(), lattice.originZ(),
				lattice.spacing(), lattice.width(), lattice.height());
			provider += NativeAdaptivePreparation.runoffWorkspace(lattice, 4L * controls.width() * controls.height());
		}
		boolean wide = limits.columnLimit() > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT;
		int page = AdaptiveMemoryProjection.pageSize(demand.leaves());
		boolean backed = demand.leaves() >= NativeAdaptiveArcStorage.MIN_LEAVES;
		long frames = wide ? TerrainScratch.ROOT_BYTES / 2 : TerrainScratch.ISLAND_BYTES;
		long pages = backed ? NativeAdaptiveArcStorage.backedPages(page, TerrainScratch.ROOT_BYTES - frames) : 0;
		var graph = AdaptiveMemoryProjection.project(NativeAdaptiveDrainage.frame(lattice, limits), limits.profile(),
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
		long survey = NativePublicationSurvey.requiredBytes(placement.layout(), tile, plannedTiles, exact,
			graph.replay(), BlockCompositionAssembly.dryBufferBytes());
		return new Stages(input.plan().initialHeapBytes(), sampling, suspended + graph.hierarchy(),
			suspended + graph.solving(), handback, handback + graph.corridor(), handback + survey,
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
