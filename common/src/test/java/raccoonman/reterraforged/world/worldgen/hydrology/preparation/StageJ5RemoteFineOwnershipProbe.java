package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Manual coverage-limit witness; Decision 5's area, channel and seam gates are measured separately. */
public final class StageJ5RemoteFineOwnershipProbe {
	private static final int SEED = 42;
	private static final int QUERY_X = 896, QUERY_Z = 8;
	private static final int B_X = 1536, B_Z = 768;
	private static final int BUDGET = FluvialQuality.DRAFT.nodeBudget();
	private static final BooleanSupplier RUNNING = () -> false;

	private StageJ5RemoteFineOwnershipProbe() {}

	public static void main(String[] args) throws Exception {
		if (args.length != 0) throw new IllegalArgumentException("StageJ5RemoteFineOwnershipProbe takes no arguments");
		System.out.println("COVERAGE LIMIT WITNESS: identity and computed coverage differ; other Decision 5 gates are separate");
		TestContexts.bootstrapMinecraft();
		probe(false);
		probe(true);
		System.out.println("COVERAGE LIMIT WITNESS: reproduced in both synthetic cases; not a complete Decision 5 acceptance");
	}

	private static void probe(boolean withB) throws FluvialPreparationRefusedException {
		String label = withB ? "A+remote+B" : "A+remote";
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, 3, 0, 2, null);
		var original = context.generator;
		try {
			var template = original.getHeightmap();
			var fixture = new Heightmap((cell, xf, zf) -> {
				int x = (int) xf, z = (int) zf;
				boolean onLand = land(x, z, withB);
				cell.continentEdge = onLand ? 1f : 0f;
				cell.continentCellX = 0;
				cell.continentCellZ = 0;
				cell.continentX = 0;
				cell.continentZ = 0;
				cell.height = template.levels().water + (onLand ? .05f + Math.floorMod(x + z, 7) / 1024f : -.02f);
				cell.terrain = TerrainType.FLATS;
			}, (cell, x, z) -> {}, template.continent(), template.climate(), template.levels(), template.controlPoints(),
				1f, template.beachNoise(), template.fakeWaterBiomeResolver());
			var filters = new WorldFilters(context);
			try {
				context.generator = new TileGenerator(fixture, filters, 3, 0, 2, null);
				var terrain = TerrainSurfaceSampler.heightmap(fixture);
				var exact = new TerrainSurfaceSampler.Sample();
				terrain.sample(QUERY_X, QUERY_Z, exact);
				require(exact.land(), "Exact terrain query must be LAND");
				var fingerprint = IslandDomainFingerprint.from(preset);
				var a = resolve(terrain, fingerprint, 0, 0);
				var query = resolve(terrain, fingerprint, QUERY_X, QUERY_Z);
				boolean equal = a.id().equals(query.id()) && a.contentHash() == query.contentHash()
					&& a.landBounds().equals(query.landBounds()) && a.samplingBounds().equals(query.samplingBounds())
					&& Arrays.equals(a.coarseLandMask(), query.coarseLandMask());
				boolean nearestA = new LandmassOwnership(a, terrain, RUNNING).land(QUERY_X, QUERY_Z);
				System.out.printf("%s query=(%d,%d) terrainLand=%s ownerA=%s sameDescriptor=%s A=%s queryId=%s ABounds=%s queryBounds=%s%n",
					label, QUERY_X, QUERY_Z, exact.land(), nearestA, equal, a.id().value(), query.id().value(), a.samplingBounds(), query.samplingBounds());
				require(equal && nearestA && Arrays.equals(a.coarseLandMask(), new long[] {HydrologyDomainDescriptor.pack(0, 0)}),
					"The remote query must resolve to A's one-site descriptor");
				require(a.samplingBounds().equals(new HydrologyBounds(-768, -768, 768, 768)), "Unexpected A descriptor box");
				var sampledA = sample(context, query);
				require(sampledA.lattice().equals(new PreparationLattice(-768, -768, 8, 193, 193, true)), "Unexpected A lattice");
				measure(label, "A-from-query-descriptor", query, sampledA, context, 0, 0, -1);

				if (withB) {
					var b = resolve(terrain, fingerprint, B_X, B_Z);
					require(!a.id().equals(b.id()) && Arrays.equals(b.coarseLandMask(), new long[] {HydrologyDomainDescriptor.pack(6, 3)}),
						"B must have its own one-site descriptor");
					boolean nearestB = new LandmassOwnership(b, terrain, RUNNING).land(QUERY_X, QUERY_Z);
					System.out.printf("%s B=%s BBounds=%s queryOwnerB=%s%n", label, b.id().value(), b.samplingBounds(), nearestB);
					require(!nearestB, "The remote point must remain geometrically assigned to A, not B");
					var sampledB = sample(context, b);
					require(sampledB.lattice().equals(new PreparationLattice(768, 0, 8, 193, 193, true)), "Unexpected B lattice");
					measure(label, "B", b, sampledB, context, B_X, B_Z, HydrologyInput.FOREIGN_LAND);
				}
			} finally {
				// Both generators share the template continent; only the original closes it.
				context.generator = original;
				filters.close();
			}
		} finally {
			context.close();
		}
	}

	private static HydrologyDomainDescriptor resolve(TerrainSurfaceSampler terrain, IslandDomainFingerprint fingerprint, int x, int z) {
		return new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(SEED, fingerprint, x, z, terrain)).orElseThrow();
	}

	private static LatticeSampler.SampledLattice sample(GeneratorContext context, HydrologyDomainDescriptor descriptor)
		throws FluvialPreparationRefusedException {
		var initial = PreparationLattice.plan(descriptor.samplingBounds(), descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), BUDGET);
		var scheduler = HydrologyScheduler.production(1);
		try {
			return LatticeSampler.sampleCanonicalGrowing(context, initial, descriptor, scheduler, RUNNING, ignored -> {}, BUDGET,
				(old, next, reclaimable, added) -> require(FluvialPreparationService.requiredHeap(next.nodes()) <= Runtime.getRuntime().maxMemory(),
					"Synthetic growth exceeds JVM heap"));
		} finally {
			scheduler.closeAndAwait();
		}
	}

	private static void measure(String label, String island, HydrologyDomainDescriptor descriptor, LatticeSampler.SampledLattice result,
		GeneratorContext context, int ownX, int ownZ, int expectedKind) {
		var grid = result.lattice();
		int index = exactNode(grid, QUERY_X, QUERY_Z);
		var sampled = result.sampled();
		int kind = index < 0 ? -1 : sampled.nodeKind()[index];
		int inputOwned = index < 0 ? -1 : sampled.owned()[index];
		String kindText = kind < 0 ? "NOT_SAMPLED" : kind == HydrologyInput.FOREIGN_LAND ? "FOREIGN_LAND" : Integer.toString(kind);
		System.out.printf("%s %s id=%s finalBox=(%d,%d)..(%d,%d) spacing=%d growth=%d queryInputKind=%s queryInputOwned=%s%n",
			label, island, descriptor.id().value(), grid.originX(), grid.originZ(), grid.maxX(), grid.maxZ(), grid.spacing(), result.growthSteps(),
			kindText, index < 0 ? "NOT_SAMPLED" : Integer.toString(inputOwned));
		require(result.growthSteps() == 0 && kind == expectedKind && (index < 0 || inputOwned == 0), "Unexpected actual canonical sampling: " + island);

		var settings = context.preset.fluvialErosion();
		var input = SolveBackends.input(grid, sampled, settings, FluvialInputFingerprint.solverSeed(SEED, settings.evolutionSeed), 1, SolveControl.NONE, null);
		var solved = HydrologySolver.solve(input);
		var reader = solved.reader();
		boolean queryOwned = reader.owned(QUERY_X, QUERY_Z), centerOwned = reader.owned(ownX, ownZ);
		System.out.printf("%s %s solverEmpty=%s solverReason=%s excluded=%d centerReaderOwned=%s queryOutputReaderOwned=%s hash=%s%n",
			label, island, solved.empty, solved.emptyReason, solved.excludedNodes, centerOwned, queryOwned, solved.contentHash);
		require(!solved.empty && solved.excludedNodes == 0 && centerOwned && !queryOwned,
			"Need a non-empty solve owning its center but not the diagnostic query: " + island);
	}

	private static int exactNode(PreparationLattice lattice, int x, int z) {
		int dx = x - lattice.originX(), dz = z - lattice.originZ(), spacing = lattice.spacing();
		if (dx < 0 || dz < 0 || x > lattice.maxX() || z > lattice.maxZ() || dx % spacing != 0 || dz % spacing != 0) return -1;
		return dz / spacing * lattice.width() + dx / spacing;
	}

	private static boolean land(int x, int z, boolean withB) {
		return Math.abs(x) <= 16 && Math.abs(z) <= 16 || x >= 888 && x <= 904 && z >= 0 && z <= 16
			|| withB && Math.abs(x - B_X) <= 16 && Math.abs(z - B_Z) <= 16;
	}

	private static void require(boolean expected, String message) {
		if (!expected) throw new AssertionError(message);
	}
}
