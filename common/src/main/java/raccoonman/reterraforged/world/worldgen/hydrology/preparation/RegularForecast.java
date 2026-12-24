package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeMemoryForecast.Input;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeWorkspace.Stages;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegularMemoryProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolverColumns;

/**
 * The largest request that the account of a landmass will make when the regular engine solves it, stage by stage and before any terrain is
 * sampled. Every term is one that {@link LandmassPreparation.HeapAllowance} charges, for the largest lattice that the growth of the frame
 * allows and for the land that the mask promises. What only the terrain decides has an allowance, here or in
 * {@link RegularMemoryProjection}. The step that meets more counts it and asks before it allocates.
 */
final class RegularForecast {
	/** Of the runs of single blocks that a coverage can hold, one of so many is needed. The largest recorded share was one of 21. */
	private static final int COVERAGE_SHARE = 8;
	/** Of the panels of the joins, one of so many differs between the two surfaces. No recorded one did since they are compared locally. */
	private static final int PANELS_SHARE = 8;
	/** Blocks of land for each column in the tables of the publication. Four recorded landmasses had 163 to 213. */
	private static final int BLOCKS_PER_COLUMN = 128;
	/** Bytes of such a column in all tables together, whose rows lie in the scratch file. The same landmasses needed 57 at most. */
	private static final int TABLE_BYTES_PER_COLUMN = 64;
	/**
	 * Heap bytes of the search for the land region of a neighbour. The census can ask for one at each point that its own landmass does not
	 * have. Three recorded landmasses asked for 72 to 132 MB.
	 */
	private static final long NEIGHBOUR_SEARCH_BYTES = 128L << 20;
	/** Columns that the survey plans on one tile. */
	private static final int COLUMNS_PER_TILE = 768;

	private RegularForecast() {}

	/** @param sampling bytes of the solver and its surroundings while the lattice is sampled, with the frames before and after its growth */
	static Stages stages(Input input, PreparationLattice lattice, NativeAdaptiveDrainage.Limits limits, RegularMemoryProjection.Land land,
			long sampling) {
		int n = lattice.nodes(), spacing = lattice.spacing(), saddlePages = SaddleStorage.memoryPages(n);
		var plan = input.plan();
		var params = SolveBackends.erosion(input.settings(), input.forcing(), input.overrides(), 0, 0, input.workers(), true);
		var layout = input.placement().layout();
		long tile = input.placement().tileBytes();
		var frame = NativeAdaptiveDrainage.frame(lattice, limits);
		var shared = FullModeWorkspace.shared(input, lattice, limits, sampling, params.sediment);
		var solve = RegularMemoryProjection.estimate(lattice.width(), lattice.height(), spacing, NativeAdaptiveDriverControls.SPACING, input.workers(),
			land, saddlePages, params.beltPlaneMax > 0, input.regions());

		// The census has counted the coverage before the graph is built.
		long surroundings = plan.outsideHeapBytes() + shared.provider() - NativeAdaptiveCoverage.expectedUnusedBytes(frame, COVERAGE_SHARE);
		var regions = input.regions();
		long arrays = SolverColumns.input(n, regions), columns = arrays + SolverColumns.settled(n, regions);
		// The solver never holds less than what it has asked for before the sampling.
		long floor = plan.coarseBytes(n), base = surroundings + plan.heldRills(n);
		long saddleFile = SaddleStorage.boundedHeapBytes(n) - EpochDrainage.saddlePeakBytes(n, saddlePages);
		var epoch = solve.epochs().epochs();
		long flow = base + solve.routing() + Math.max(floor, columns + saddleFile + solve.epochs().bootstrap().total());
		long proposal = base + solve.routing() + Math.max(floor, columns + saddleFile + epoch.total());
		// Inside a graph call the index stands beside what the epoch has saved by then, and not beside its flood and saddles.
		long validation = base + solve.routing() + solve.corridor() + columns + saddleFile + epoch.live() + epoch.rollback() + epoch.previous()
			+ epoch.snapshot();

		long resident = columns + solve.waiting();
		long window = Math.max(floor, resident + solve.network().peak());
		long closing = base + solve.routes() + window;
		long packing = closing + (params.epochFlow && params.uplift() ? FullModeWorkspace.valleyEstimate(spacing) : 0L);
		long bank = window - resident - solve.network().joins() - solve.network().heritage();
		long joins = closing + FullModeWorkspace.expectedJoinBytes(lattice, input.workers(), params, tile, PANELS_SHARE, bank);

		long blocks = Math.min(limits.columnLimit(), (long) land.reach() * spacing * spacing);
		long rows = Math.ceilDiv(blocks, BLOCKS_PER_COLUMN);
		// Beside its rows the survey reads as many columns of their neighbours.
		long read = Math.min(blocks, 2 * rows);
		boolean hybrid = PublicationMode.selected() == PublicationMode.HYBRID;
		long survey = NativePublicationSurvey.requiredBytes(layout, tile, Math.min(read, Math.ceilDiv(rows, COLUMNS_PER_TILE)), read, 0L,
			BlockCompositionAssembly.dryBufferBytes(), hybrid);
		if (hybrid) survey += FullModeWorkspace.shoreBytes(frame, layout.blocks().size());
		long tables = TABLE_BYTES_PER_COLUMN * rows;
		// The graph has gone. The rills are planned behind the survey, beside the tables.
		long publication = surroundings + arrays + SolverColumns.published(n, regions) + solve.published() + tables
			+ Math.max(survey, plan.rillWorkspace(n, regions));
		return new Stages(plan.initialHeapBytes(), shared.sampling() + NEIGHBOUR_SEARCH_BYTES, 0L, flow, proposal, validation, packing, joins, publication,
			epoch.increment(), survey + tables, null);
	}
}
